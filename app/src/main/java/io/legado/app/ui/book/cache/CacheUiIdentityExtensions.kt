package io.legado.app.ui.book.cache

import io.legado.app.help.AppCloudStorage

internal fun CacheBookItem.uiIdentity(): CacheUiIdentity =
    CacheUiIdentity(mode.name, groupKey, sourceKey, cacheKey)


// The v2 mirror key includes the selected physical/account identity.
// Do not read a fresh logical S3 selection separately from that snapshot.
internal fun currentCacheStorageIdentity(): CacheStorageIdentity =
    CacheStorageIdentity(AppCloudStorage.cacheStorageKey())
