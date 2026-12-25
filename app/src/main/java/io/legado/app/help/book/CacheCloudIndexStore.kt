package io.legado.app.help.book

import io.legado.app.data.entities.Book
import io.legado.app.utils.externalFiles
import io.legado.app.help.config.AtomicByteFileStore
import splitties.init.appCtx
import java.io.File

data class CacheCloudIndex(
    val version: Int = 1,
    val items: List<CacheCloudIndexItem> = emptyList()
)

data class CacheCloudIndexItem(
    val cacheKey: String = "",
    val groupKey: String = "",
    val sourceKey: String = "",
    val mode: String = "",
    val bookUrl: String = "",
    val origin: String = "",
    val originName: String = "",
    val name: String = "",
    val author: String = "",
    val coverUrl: String? = null,
    val intro: String? = null,
    val latestChapterTitle: String? = null,
    val type: Int = 0,
    val totalChapterCount: Int = 0,
    val cachedChapterCount: Int = 0,
    val zipFileName: String = "",
    val updatedAt: Long = 0L
)

object CacheCloudIndexStore {

    private const val REMOTE_FILE_NAME = "cache_index.json"
    private const val LOCAL_FILE_PREFIX = "cache_index_local_"


    fun remoteFileName(): String = REMOTE_FILE_NAME

    fun readLocal(storageKey: String): List<CacheCloudIndexItem> =
        runCatching { readLocalStrict(storageKey) }.getOrDefault(emptyList())

    internal fun readLocalStrict(storageKey:String):List<CacheCloudIndexItem> {
        val file=localFile(storageKey)
        AtomicByteFileStore(file).recoverInterruptedCommit()
        if(!file.exists())return emptyList()
        require(file.isFile&&file.absoluteFile==file.canonicalFile&&file.length() in 1..CacheIndexCodec.MAX_BYTES)
        return CacheIndexCodec.decode(file.readBytes()).items
    }

    internal fun writeLocal(items:List<CacheCloudIndexItem>,storageKey:String,guard:()->Unit={}){
        guard()
        val file=localFile(storageKey)
        val index=CacheCloudIndex(items=items.sortedByDescending{it.updatedAt})
        val bytes=CacheIndexCodec.encode(index)
        guard()
        AtomicByteFileStore(file).writeVerified(bytes){staged->
            guard()
            val matched=staged.length()==bytes.size.toLong()&&CacheIndexCodec.decode(staged.readBytes())==index
            guard()
            matched
        }
    }

    private fun localFile(storageKey: String): File {
        require(storageKey.matches(Regex("cache-v2:[0-9a-f]{64}")))
        val digest=storageKey.removePrefix("cache-v2:")
        val dir=File(appCtx.externalFiles.canonicalFile,"cachePackages")
        require(dir.absoluteFile==dir.canonicalFile)
        val file=File(dir,"$LOCAL_FILE_PREFIX$digest.json")
        require(listOf(file,File(dir,".${file.name}.staging"),File(dir,".${file.name}.backup")).all{
            it.absoluteFile==it.canonicalFile
        })
        return file
    }
}

fun Book.cacheGroupKey(mode: String): String {
    return listOf(mode, name.trim(), getRealAuthor().trim()).joinToString(separator = "\u001F")
}

fun Book.cacheSourceKey(): String {
    return listOf(origin.ifBlank { originName }, bookUrl).joinToString(separator = "\u001F")
}

fun Book.cacheRemoteKey(mode: String): String {
    return listOf(mode, cacheSourceKey()).joinToString(separator = "\u001F")
}

fun Book.cacheSourceName(): String {
    return when {
        isLocal -> appCtx.getString(io.legado.app.R.string.local)
        originName.isNotBlank() -> originName
        origin.isNotBlank() -> origin
        else -> appCtx.getString(io.legado.app.R.string.unknown)
    }
}
