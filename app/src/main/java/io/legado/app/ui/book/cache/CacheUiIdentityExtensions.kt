package io.legado.app.ui.book.cache

import io.legado.app.help.AppCloudStorage
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.S3ContainerScope

internal fun CacheBookItem.uiIdentity(): CacheUiIdentity =
    CacheUiIdentity(mode.name, groupKey, sourceKey, cacheKey)


// The selected container ID is part of cacheStorageKey. Location fields also catch
// an in-place edit of the same S3 ID (without retaining credentials).
internal fun currentCacheStorageIdentity(): CacheStorageIdentity {
    val storageKey = AppCloudStorage.cacheStorageKey()
    val container = if (AppCloudStorage.type == CloudStorageType.S3) {
        AppCloudStorage.selectedContainer(S3ContainerScope.CACHE)
    } else null
    return CacheStorageIdentity(storageKey, container?.endpoint, container?.bucket, container?.prefix)
}
