package io.legado.app.ui.widget.compose.menuicon

import android.webkit.MimeTypeMap
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.FetchResult
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath

/** Exact existing snapshotFile receipt schema; never accept a path-only or
 * caller-invented cache identity for a cold local icon fetch. */
private val menuIconReceiptFormat=Regex("sha256:([0-9a-f]{64}):(-?[0-9]+):([0-9]+)")

/** Copy once, into the actual decode input, verifying the bytes and length of
 * the original receipt. Bounded streaming (32 KiB scratch), not a pixel decoder. */
internal suspend fun copyVerifiedMenuIconReceipt(input:InputStream,output:OutputStream,revision:String) {
    val match=menuIconReceiptFormat.matchEntire(revision) ?: throw IOException("Invalid menu icon receipt")
    val length=match.groupValues[3].toLongOrNull()?.takeIf { it in 1..MenuIconAssetStore.MAX_BYTES }
        ?: throw IOException("Invalid menu icon receipt length")
    val expected=match.groupValues[1]
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(32*1024)
    var total=0L
    while(true) {
        currentCoroutineContext().ensureActive()
        val count=input.read(buffer)
        if(count<0)break
        if(count==0 || count.toLong()>length-total)throw IOException("Menu icon receipt length changed")
        digest.update(buffer,0,count)
        output.write(buffer,0,count)
        total+=count
    }
    currentCoroutineContext().ensureActive()
    if(total!=length || digest.digest().joinToString("") { "%02x".format(it) }!=expected)
        throw IOException("Menu icon receipt content changed")
}

/** Private transient file, not a cache. Coil closes ImageSource on success,
 * decode failure and cancellation; some decoders also close twice. A returned
 * AnimatedImageDrawable owns its opened file stream (Android ImageDecoder),
 * so unlinking the unique pathname cannot change already-owned encoded bytes. */
private class VerifiedMenuIconInput(val file:File,private val release:()->Unit):Closeable {
    private val closed=AtomicBoolean(false)
    override fun close() {
        if(closed.compareAndSet(false,true)) {
            try { file.delete() } finally { release() }
        }
    }
}

/** For the dedicated icon loader only. Explicit request memoryCacheKey keeps
 * Coil's ordinary fast cache-hit path unchanged. A cold miss sees exactly the
 * SHA-verified snapshot bytes or fails closed; no fallback to original File. */
internal class VerifiedMenuIconFetcher(
    private val asset:MenuIconLocalAsset,
    private val options:Options,
):Fetcher {
    override suspend fun fetch():FetchResult {
        var input:VerifiedMenuIconInput?=null
        var handedOff=false
        try {
            val result=withContext(Dispatchers.IO) {
                slots.acquire()
                val file=try {
                    File.createTempFile(TEMP_PREFIX,".part",options.context.cacheDir)
                } catch(error:Throwable) {
                    slots.release()
                    throw error
                }
                val snapshot=VerifiedMenuIconInput(file,slots::release)
                input=snapshot
                // The pathname can change before or during this read. The
                // exact copied bytes are authoritative, not stat metadata.
                File(asset.path).inputStream().use { source ->
                    file.outputStream().use { out -> copyVerifiedMenuIconReceipt(source,out,asset.revision) }
                }
                currentCoroutineContext().ensureActive()
                val extension=File(asset.path).extension.lowercase(Locale.ROOT)
                val mime=when(extension) {
                    "svg" -> "image/svg+xml"
                    "bmp" -> "image/bmp"
                    "ico" -> "image/x-ico"
                    else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                }
                SourceFetchResult(
                    source=ImageSource(file.absolutePath.toPath(),FileSystem.SYSTEM,closeable=snapshot),
                    mimeType=mime,
                    dataSource=DataSource.DISK,
                )
            }
            handedOff=true
            return result
        } finally {
            // withContext has prompt cancellation on return. If the result
            // never reaches Coil's engine, this invocation still owns cleanup.
            if(!handedOff)input?.close()
        }
    }

    class Factory:Fetcher.Factory<MenuIconLocalAsset> {
        override fun create(data:MenuIconLocalAsset,options:Options,imageLoader:ImageLoader):Fetcher =
            VerifiedMenuIconFetcher(data,options)
    }

    companion object {
        // At most two in-flight named snapshot files (16 MiB each). Native
        // animated drawables can own the unlinked file descriptor afterwards;
        // their lifetime is not part of this semaphore. No encoded image
        // array is allocated by this fetcher; normal decoder limits still apply.
        internal const val TEMP_PREFIX=".menu-icon-fetch-"
        private val slots=Semaphore(2)
    }
}
