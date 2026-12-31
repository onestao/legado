package io.legado.app.ui.book.read

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.SvgUtils
import io.legado.app.utils.externalFiles
import io.legado.app.utils.normalizeFileName
import splitties.init.appCtx
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

object ReadMenuButtonIconHelper {

    fun drawable(
        context: Context,
        ref: ReadMenuButtonConfig.ButtonRef,
        @DrawableRes fallbackRes: Int,
        customButtonIconPath: String? = null,
        targetSize: Int = 96
    ): Drawable? {
        val path = readerMenuIconPath(ref, customButtonIconPath, AppConfig.isNightTheme)
        return loadDrawable(context, path, targetSize)
            ?: ContextCompat.getDrawable(context, fallbackRes)
    }

    fun saveIcon(context: Context, uri: Uri, oldPath: String? = null, targetSize: Int = 96): String {
        val dir = iconDir(context).apply { mkdirs() }
        val extension = uri.lastPathSegment
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.length in 2..5 }
            ?: "png"
        val name = "icon_${System.currentTimeMillis()}.$extension".normalizeFileName()
        val target = File(dir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        } ?: throw IllegalArgumentException("Icon file read failed")
        if (loadDrawable(context, target.absolutePath, targetSize) == null) {
            target.delete()
            throw IllegalArgumentException("Icon parse failed")
        }
        clearIcon(oldPath)
        return target.absolutePath
    }

    fun clearIcon(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            val iconDir = iconDir(appCtx).canonicalFile
            val target = file.canonicalFile
            if (target.parentFile == iconDir && target.exists() && target.isFile) {
                target.delete()
            }
        }
    }

    // No work until an actual visible Compose icon asks for a file.
    // The cache owns only bounded bitmap references; evictions must NOT recycle
    // images that an active Compose painter may still have in its display list.
    private data class ComposeIconKey(val path:String,val modified:Long,val bytes:Long,val target:Int,val revision:Long)
    private val composeDecodeSlots=Semaphore(2)
    private val composeCache=object:LruCache<ComposeIconKey,Bitmap>(2*1024*1024) {
        override fun sizeOf(key:ComposeIconKey,value:Bitmap)=value.allocationByteCount
    }
    private const val MAX_SVG_ICON_INPUT=16L*1024*1024

    /** Only the ordinary Compose reader requests this. Native editor callers
     * retain their existing drawable behavior and file semantics. The worker
     * checks file identity after decode, cancels publication on slot disposal
     * and caps output dimensions; never performs file work on the UI thread. */
    internal suspend fun composeBitmap(path:String,targetSize:Int=96,revision:Long=0L):Bitmap? =
        withContext(Dispatchers.IO) {
            composeDecodeSlots.withPermit {
                currentCoroutineContext().ensureActive()
                if(path.isBlank()||targetSize !in 1..512)return@withPermit null
                val file=runCatching{File(path).canonicalFile}.getOrNull()?:return@withPermit null
                if(!file.isFile)return@withPermit null
                val key=ComposeIconKey(file.path,file.lastModified(),file.length(),targetSize,revision)
                if(key.bytes<=0L)return@withPermit null
                composeCache.get(key)?.let{
                    if(file.isFile&&file.lastModified()==key.modified&&file.length()==key.bytes)return@withPermit it
                }
                val bitmap=try {
                    if(file.extension.equals("svg",ignoreCase=true)) {
                        if(key.bytes<=MAX_SVG_ICON_INPUT)SvgUtils.createBitmap(file.absolutePath,targetSize,targetSize) else null
                    } else {
                        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        BitmapFactory.decodeFile(file.absolutePath,bounds)
                        val sample=readerMenuIconSample(bounds.outWidth,bounds.outHeight,targetSize)
                        val raster=sample?.let{
                            BitmapFactory.decodeFile(file.absolutePath,BitmapFactory.Options().apply{
                                inSampleSize=it
                                inPreferredConfig=Bitmap.Config.ARGB_8888
                            })
                        }
                        raster?:if(key.bytes<=MAX_SVG_ICON_INPUT)SvgUtils.createBitmap(file.absolutePath,targetSize,targetSize) else null
                    }
                } catch(_:Exception){null} ?: return@withPermit null
                currentCoroutineContext().ensureActive()
                if(!file.isFile||file.lastModified()!=key.modified||file.length()!=key.bytes||
                    bitmap.width<=0||bitmap.height<=0||maxOf(bitmap.width,bitmap.height)>2*targetSize)
                    return@withPermit null
                composeCache.put(key,bitmap)
                bitmap
            }
        }

    private fun loadDrawable(context: Context, path: String?, targetSize: Int): Drawable? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.exists()) return null
        val bitmap = if (file.extension.equals("svg", ignoreCase = true)) {
            SvgUtils.createBitmap(file.absolutePath, targetSize, targetSize)
        } else {
            decodeBitmapFile(file, targetSize)
                ?: SvgUtils.createBitmap(file.absolutePath, targetSize, targetSize)
        } ?: return null
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun iconDir(context: Context): File {
        return File(context.externalFiles, "readMenuIcons")
    }

    private fun decodeBitmapFile(file: File, targetSize: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        val target = targetSize.coerceAtLeast(1)
        var sampleSize = 1
        var halfWidth = options.outWidth / 2
        var halfHeight = options.outHeight / 2
        while (halfWidth / sampleSize >= target && halfHeight / sampleSize >= target) {
            sampleSize *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
            }
        )
    }
}
