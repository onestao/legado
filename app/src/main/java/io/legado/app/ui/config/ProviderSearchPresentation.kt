package io.legado.app.ui.config
/** Local list projection only; never match credentials or send network requests. */
internal fun providerSearchMatches(query: String, vararg visibleFields: String): Boolean =
    query.trim().isEmpty() || visibleFields.any { it.contains(query.trim(), ignoreCase = true) }
