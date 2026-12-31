package io.legado.app.lib.cloud

import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSink
import okio.Sink
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object S3Signer {

    private val dateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT)
        .withZone(ZoneOffset.UTC)
    private val dateFormatter = DateTimeFormatter
        .ofPattern("yyyyMMdd", Locale.ROOT)
        .withZone(ZoneOffset.UTC)

    fun sign(builder: Request.Builder, config: S3Config, method: String, url: HttpUrl, payloadHash: String) =
        sign(builder,config,method,url,payloadHash,false)

    private fun sign(builder: Request.Builder, config: S3Config, method: String, url: HttpUrl, payloadHash: String, ifAbsent:Boolean, ifMatch:String?=null) {
        val now = Instant.now()
        val amzDate = dateTimeFormatter.format(now)
        val date = dateFormatter.format(now)
        val host = url.host + when {
            url.port == 80 && url.scheme == "http" -> ""
            url.port == 443 && url.scheme == "https" -> ""
            else -> ":${url.port}"
        }
        val token = config.sessionToken?.takeIf { it.isNotBlank() }
        val headerMap = linkedMapOf("host" to host)
        require(!ifAbsent || ifMatch == null)
        if (ifMatch != null) { require(isStrongProgressETag(ifMatch)); headerMap["if-match"] = ifMatch }
        if(ifAbsent) headerMap["if-none-match"]="*"
        headerMap["x-amz-content-sha256"]=payloadHash
        headerMap["x-amz-date"]=amzDate
        token?.let { headerMap["x-amz-security-token"] = it }
        val signedHeaders = headerMap.keys.joinToString(";")
        val canonicalHeaders = headerMap.entries.joinToString("") { "${it.key}:${it.value.trim()}\n" }
        val canonicalRequest = listOf(
            method.uppercase(Locale.ROOT),
            canonicalUri(url),
            canonicalQuery(url),
            canonicalHeaders,
            signedHeaders,
            payloadHash
        ).joinToString("\n")
        val credentialScope = "$date/${config.normalizedRegion}/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            credentialScope,
            sha256Hex(canonicalRequest.toByteArray())
        ).joinToString("\n")
        val signature = hmacSha256Hex(signingKey(config.secretKey, date, config.normalizedRegion), stringToSign)
        val authorization = "AWS4-HMAC-SHA256 Credential=${config.accessKey}/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"
        headerMap.forEach { (name, value) -> builder.header(name, value) }
        builder.header("Authorization", authorization)
    }

    /** Digest-only helper for a replayable RequestBody. Discard bytes as
     * they arrive; a failed/unknown hash never becomes UNSIGNED-PAYLOAD. */
    fun payloadHash(request: Request): String = payloadHash(request) {}

    internal fun payloadHash(request: Request, guard: () -> Unit): String {
        guard()
        val body = request.body ?: return sha256Hex(ByteArray(0))
        require(!body.isDuplex() && !body.isOneShot()) { "S3 digest requires a replayable body" }
        val expected = body.contentLength()
        require(expected >= 0) { "S3 body length unknown" }
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteArray(64 * 1024)
        var count = 0L
        object : Sink {
            override fun write(source: Buffer, byteCount: Long) {
                if (byteCount > expected - count) throw IOException("S3 body length changed")
                var remaining = byteCount
                while (remaining > 0) {
                    guard()
                    val n = source.read(chunk, 0, minOf(remaining, chunk.size.toLong()).toInt())
                    if (n <= 0) throw IOException("S3 body incomplete")
                    digest.update(chunk, 0, n)
                    remaining -= n
                    count += n
                }
            }
            override fun flush() { guard() }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer().use { sink ->
            body.writeTo(sink)
            sink.flush()
        }
        guard()
        if (count != expected) throw IOException("S3 body incomplete")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The only production PUT signer: the request body and hash both belong
     * to one sealed snapshot. No independently supplied payload hash. */
    internal fun signPrepared(
        builder: Request.Builder, config: S3Config, url: HttpUrl,
        payload: S3PreparedPayload, contentType: MediaType?, guard: () -> Unit, ifAbsent:Boolean=false
    ) {
        guard()
        builder.put(object : RequestBody() {
            override fun contentType() = contentType
            override fun contentLength() = payload.size
            override fun writeTo(sink: BufferedSink) {
                payload.writeTo(sink.outputStream(), guard)
            }
        })
        sign(builder, config, "PUT", url, payload.digest,ifAbsent)
        guard()
    }

    /** This small DEFAULT-only request signs the actual immutable bytes and
     * both sides of the conditional precondition; ordinary prepared PUT unchanged. */
    internal fun signProgress(builder: Request.Builder, config: S3Config, url: HttpUrl,
        bytes: ByteArray, expected: DefaultProgressVersion, guard: () -> Unit) {
        require(bytes.isNotEmpty() && bytes.size.toLong() <= DEFAULT_PROGRESS_MAX_BYTES)
        guard()
        val payload = bytes.copyOf()
        builder.put(object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = payload.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                var offset = 0
                while (offset < payload.size) {
                    guard()
                    val length = minOf(8192, payload.size - offset)
                    sink.write(payload, offset, length)
                    offset += length
                }
                guard()
            }
        })
        sign(builder, config, "PUT", url, sha256Hex(payload),
            expected == DefaultProgressVersion.Absent, (expected as? DefaultProgressVersion.Match)?.eTag)
        guard()
    }

    fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun canonicalUri(url: HttpUrl): String {
        val path = url.encodedPath
        return if (path.isBlank()) "/" else path
    }

    private fun canonicalQuery(url: HttpUrl): String {
        val params = mutableListOf<Pair<String, String>>()
        for (i in 0 until url.querySize) {
            params += url.queryParameterName(i).encodeAwsQuery() to (url.queryParameterValue(i) ?: "").encodeAwsQuery()
        }
        return params.sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
            .joinToString("&") { "${it.first}=${it.second}" }
    }

    private fun signingKey(secretKey: String, date: String, region: String): ByteArray {
        val kDate = hmacSha256(("AWS4$secretKey").toByteArray(), date)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, "s3")
        return hmacSha256(kService, "aws4_request")
    }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray())
    }

    private fun hmacSha256Hex(key: ByteArray, data: String): String {
        return hmacSha256(key, data).joinToString("") { "%02x".format(it) }
    }

    private fun String.encodeAwsPath(): String {
        return URLEncoder.encode(this, "UTF-8")
            .replace("+", "%20")
            .replace("%7E", "~")
    }

    private fun String.encodeAwsQuery(): String {
        return URLEncoder.encode(this, "UTF-8")
            .replace("+", "%20")
            .replace("%7E", "~")
    }
}

