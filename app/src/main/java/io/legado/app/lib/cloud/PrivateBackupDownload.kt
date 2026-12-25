package io.legado.app.lib.cloud

import android.content.SharedPreferences
import io.legado.app.help.storage.BackupArchivePolicy
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import splitties.init.appCtx
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resumeWithException

/** Consume the response while cancellation and routing listeners are installed,
 * including slow/truncated bodies. No remote response body in exception text. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> consumePrivateBackupResponse(
    call: Call, guard: () -> Unit, consume: (Response) -> T
): T {
    val context = currentCoroutineContext()
    val prefs = appCtx.defaultSharedPreferences
    fun verify() { context.ensureActive(); guard() }
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (runCatching { verify() }.isFailure) call.cancel()
    }
    prefs.registerOnSharedPreferenceChangeListener(listener)
    try {
        verify()
        val result = suspendCancellableCoroutine<T> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            if(OfflinePrivateDavFixture.isActive())runCatching{
                OfflinePrivateDavFixture.transport(call.request(),OfflineDavTracePoint.CALL_ENQUEUE)
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if(OfflinePrivateDavFixture.isActive())runCatching{
                        OfflinePrivateDavFixture.transport(call.request(),OfflineDavTracePoint.CALL_FAILURE,error=e)
                    }
                    if (continuation.isActive) continuation.resumeWithException(IOException("云备份请求失败"))
                }
                override fun onResponse(call: Call, response: Response) {
                    if(OfflinePrivateDavFixture.isActive())runCatching{
                        OfflinePrivateDavFixture.transport(call.request(),OfflineDavTracePoint.CALL_RESPONSE,response.code.toLong())
                    }
                    try {
                        val value = response.use { verify(); consume(it).also { verify() } }
                        if (continuation.isActive) continuation.resume(value) { _, _, _ -> }
                    } catch (error: Throwable) {
                        if(OfflinePrivateDavFixture.isActive())runCatching{
                            OfflinePrivateDavFixture.transport(call.request(),OfflineDavTracePoint.CALL_CONSUME_FAILED,error=error)
                        }
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }
        verify()
        return result
    } finally {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}

internal fun checkPrivateBackupStatus(response: Response, expected: Int) {
    if (response.code != expected) throw PrivateBackupHttpException(response.code)
}

internal fun Response.readBoundedBackupListing(maxBytes: Long = 16L * 1024 * 1024): String {
    require(body.contentLength() <= maxBytes) { "云备份目录过大" }
    val source = body.source()
    require(!source.request(maxBytes + 1)) { "云备份目录过大" }
    return source.readUtf8()
}

internal fun backupHttpTime(raw: String?): Long? =
    raw?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() }

internal fun copyPrivateBackupResponse(
    response: Response, target: File, expectedSize: Long, expectedETag: String?,
    expectedTime: Long, expectedVersion: String?, guard: () -> Unit,
    policy: BackupArchivePolicy = BackupArchivePolicy()
) {
    checkPrivateBackupStatus(response, 200)
    require(response.header("Content-Encoding").let { it == null || it.equals("identity", true) }) { "云备份编码不受支持" }
    require(expectedSize in 1..policy.maxArchiveBytes) { "云备份大小不受支持" }
    val rawLength = response.header("Content-Length")
    val headerLength = rawLength?.toLongOrNull()
    require(rawLength == null || headerLength == expectedSize) { "云备份大小已变化" }
    require(expectedETag == null || response.header("ETag") == expectedETag) { "云备份标识已变化，请重新选择" }
    require(expectedVersion == null || response.header("x-amz-version-id") == expectedVersion) { "云备份版本已变化" }
    val actualTime = backupHttpTime(response.header("Last-Modified"))
    // S3 list timestamps can have milliseconds, HTTP dates have seconds.
    require(expectedTime <= 0 || actualTime != null && actualTime / 1000 == expectedTime / 1000) { "云备份修改时间已变化" }
    val parent = requireNotNull(target.parentFile)
    check(parent.isDirectory && !target.exists()) { "云备份临时目标无效" }
    require(parent.usableSpace >= policy.reservedFreeBytes &&
        expectedSize <= parent.usableSpace - policy.reservedFreeBytes) { "存储空间不足" }
    val temporary = File.createTempFile("download-", ".part", parent)
    var published = false
    try {
        var count = 0L
        temporary.outputStream().buffered().use { output ->
            val input = response.body.byteStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                guard()
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                require(n.toLong() <= expectedSize - count) { "云备份大小超过预览" }
                require(parent.usableSpace >= policy.reservedFreeBytes + n) { "存储空间不足" }
                output.write(buf, 0, n)
                count += n
            }
        }
        guard()
        require(count == expectedSize && temporary.length() == count) { "云备份下载不完整" }
        check(!target.exists()) { "云备份临时目标已存在" }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        published = true
        guard()
    } catch (error: Throwable) {
        if (published) target.delete()
        throw error
    } finally {
        temporary.delete()
    }
}
