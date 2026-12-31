package io.legado.app.lib.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

private class ProgressWire(val original: Request, val guard: () -> Unit) {
    val sent = AtomicBoolean(false)
    fun before(request: Request) {
        if (request.url != original.url || request.method != original.method ||
            listOf("Authorization","If-Match","If-None-Match","x-amz-content-sha256","x-amz-date","x-amz-security-token").any {
                request.headers(it) != original.headers(it)
            } || !sent.compareAndSet(false, true)) throw IOException("Progress request changed or repeated")
        guard()
    }
}
private class S3ProgressTooLarge : IOException("Progress payload exceeds limit")
private class S3ProgressInvalid : IOException("Invalid progress response")

private fun progressHttpFailure(code: Int): DefaultProgressFailure = when(code) {
    401,403,407 -> DefaultProgressFailure.AUTHORIZATION
    in 300..399,405,501 -> DefaultProgressFailure.UNSUPPORTED
    else -> DefaultProgressFailure.HTTP
}
private fun progressBytes(response: Response, max: Long, guard: () -> Unit): ByteArray {
    if (response.header("Content-Encoding")?.equals("identity", true) == false) throw S3ProgressInvalid()
    val expected = response.body.contentLength()
    if (expected > max) throw S3ProgressTooLarge()
    val source = response.body.source()
    if (source.request(max+1)) throw S3ProgressTooLarge()
    guard()
    return source.readByteArray().also { if (expected >= 0 && it.size.toLong() != expected) throw S3ProgressInvalid() }
}
private fun isMissingProgressObject(response: Response, guard: () -> Unit): Boolean {
    val bytes = progressBytes(response,8192L,guard)
    return try {
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING,true)
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
        f.setFeature("http://xml.org/sax/features/external-general-entities",false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities",false)
        f.isExpandEntityReferences = false
        val doc = f.newDocumentBuilder().apply { setErrorHandler(org.xml.sax.helpers.DefaultHandler()) }.parse(bytes.inputStream())
        val root = doc.documentElement ?: return false
        if (root.localName != "Error" || doc.doctype != null) return false
        val children = (0 until root.childNodes.length).map { root.childNodes.item(it) }.filterIsInstance<org.w3c.dom.Element>()
        val code = children.singleOrNull { it.localName == "Code" } ?: return false
        (0 until code.childNodes.length).none { code.childNodes.item(it) is org.w3c.dom.Element } && code.textContent == "NoSuchKey"
    } catch (_: Exception) { false }
}

private fun progressUrl(config:S3Config,path:String):HttpUrl {
    require(CloudTargetPolicy.target(config)!=null)
    val base=config.normalizedEndpoint.toHttpUrl()
    val b=if(config.usePathStyle)base.newBuilder().addPathSegment(config.normalizedBucket)
        else base.newBuilder().host("${config.normalizedBucket}.${base.host}")
    (config.normalizedPrefix+path.trimStart('/')).split('/').filter { it.isNotEmpty() }.forEach(b::addPathSegment)
    return b.build()
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun <T> progressCall(client:OkHttpClient,request:Request,verify:()->Unit,consume:(Response)->T):T {
    fun wireGuard() { try { verify() } catch (_:Exception) { throw IOException("Progress dispatch revoked") } }
    verify()
    val wire=ProgressWire(request,::wireGuard)
    val call=client.newCall(request.newBuilder().tag(ProgressWire::class.java,wire).build())
    val result=suspendCancellableCoroutine<T> { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        try {
            verify()
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException) {
                    if(continuation.isActive) continuation.resumeWithException(IOException("Progress request failed"))
                }
                override fun onResponse(call:Call,response:Response) {
                    try {
                        val value=response.use {
                            verify()
                            if(!wire.sent.get() || it.networkResponse==null || it.cacheResponse!=null ||
                                it.request.url!=request.url || it.request.method!=request.method || it.priorResponse!=null)
                                throw IOException("Progress response route unavailable")
                            consume(it).also { verify() }
                        }
                        if(continuation.isActive) continuation.resume(value){_,_,_->}
                    } catch(e:Exception) {
                        if(continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            })
        } catch(e:Exception) { if(continuation.isActive) continuation.resumeWithException(e) }
    }
    verify()
    return result
}

/** The base must be a new standard-verification client in production; HTTP is
 * supported only for the injected synthetic loopback test. No capacity fallback. */
internal fun createS3DefaultProgressTransport(base:OkHttpClient,config:S3Config,guard:()->Unit,
    allowWrite:()->Boolean):DefaultProgressTransport {
    config.requireValid()
    require(CloudTargetPolicy.target(config)!=null)
    val client=base.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).cache(null)
        .addNetworkInterceptor { chain ->
            val wire=chain.request().tag(ProgressWire::class.java) ?: throw IOException("Progress request owner missing")
            wire.before(chain.request())
            val response=chain.proceed(chain.request())
            try { wire.guard(); response } catch(e:Exception) { response.close(); throw e }
        }.build()
    return object:DefaultProgressTransport {
        private val mutex=Mutex()
        private var witness:Pair<String,DefaultProgressVersion>?=null
        private fun verifyOwner() {
            try { guard() } catch(e:CancellationException) { throw e } catch(_:Exception) { throw DefaultProgressRevokedException() }
        }
        private suspend fun failure(error:Exception):DefaultProgressFailure {
            currentCoroutineContext().ensureActive()
            try { verifyOwner() } catch(e:CancellationException) { throw e } catch(_:DefaultProgressRevokedException) {
                return DefaultProgressFailure.REVOKED
            }
            return when(error) {
                is DefaultProgressRevokedException -> DefaultProgressFailure.REVOKED
                is S3ProgressInvalid,is IllegalArgumentException -> DefaultProgressFailure.INVALID
                is S3ProgressTooLarge -> DefaultProgressFailure.TOO_LARGE
                else -> DefaultProgressFailure.NETWORK
            }
        }
        override suspend fun fetch(path:String):DefaultProgressRead=mutex.withLock {
            witness=null
            if(!isDefaultProgressPath(path)) return@withLock DefaultProgressRead.Failure(DefaultProgressFailure.INVALID)
            val context=currentCoroutineContext()
            fun verify(){context.ensureActive();verifyOwner()}
            try {
                verify()
                val url=progressUrl(config,path)
                val builder=Request.Builder().url(url).get().header("Accept-Encoding","identity")
                S3Signer.sign(builder,config,"GET",url,S3Signer.sha256Hex(ByteArray(0)))
                val result=progressCall(client,builder.build(),::verify){response ->
                    when(response.code) {
                        200 -> {
                            val tag=response.headers("ETag").singleOrNull()
                            if(tag==null||!isStrongProgressETag(tag)) DefaultProgressRead.Failure(DefaultProgressFailure.UNSUPPORTED)
                            else DefaultProgressRead.Found(progressBytes(response,DEFAULT_PROGRESS_MAX_BYTES,::verify),tag)
                        }
                        404 -> if(isMissingProgressObject(response,::verify))DefaultProgressRead.Absent
                            else DefaultProgressRead.Failure(DefaultProgressFailure.HTTP)
                        else -> DefaultProgressRead.Failure(progressHttpFailure(response.code))
                    }
                }
                verify()
                witness=when(result) {
                    is DefaultProgressRead.Found -> path to DefaultProgressVersion.Match(result.eTag)
                    DefaultProgressRead.Absent -> path to DefaultProgressVersion.Absent
                    is DefaultProgressRead.Failure -> null
                }
                result
            } catch(e:CancellationException){throw e} catch(e:Exception){DefaultProgressRead.Failure(failure(e))}
        }
        override suspend fun conditionalWrite(path:String,bytes:ByteArray,expected:DefaultProgressVersion):DefaultProgressWrite=mutex.withLock {
            val read=witness;witness=null
            if(!isDefaultProgressPath(path)||read!=(path to expected)||bytes.isEmpty())
                return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID)
            if(bytes.size.toLong()>DEFAULT_PROGRESS_MAX_BYTES)return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.TOO_LARGE)
            val context=currentCoroutineContext()
            fun verify(){context.ensureActive();verifyOwner()}
            fun bodyGuard(){try{verify()}catch(_:Exception){throw IOException("Progress write revoked")}}
            try {
                verify()
                if(!allowWrite())return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
                val url=progressUrl(config,path)
                val builder=Request.Builder().url(url).header("Accept-Encoding","identity")
                S3Signer.signProgress(builder,config,url,bytes,expected,::bodyGuard)
                val result=progressCall(client,builder.build(),::verify){response->
                    when(response.code){
                        200 -> if(response.headers("ETag").singleOrNull()?.let(::isStrongProgressETag)==true)DefaultProgressWrite.Ack
                            else DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
                        412 -> DefaultProgressWrite.Conflict
                        else -> DefaultProgressWrite.Failure(progressHttpFailure(response.code))
                    }
                }
                verify()
                result
            }catch(e:CancellationException){throw e}catch(e:Exception){DefaultProgressWrite.Failure(failure(e))}
        }
    }
}
