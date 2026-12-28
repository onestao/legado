package io.legado.app.ui.book.character

import android.content.Context
import io.legado.app.data.appDb
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechSelection
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.ui.book.read.config.isExactCharacterCatalogRoute

/** Actual saved book must match the immutable explicit-role scope at both checks. */
internal fun requireCurrentExplicitRoleBookScope(bookUrl: String, bookKey: String, roleBookKey: String) {
    val book = appDb.bookDao.getBook(bookUrl)
    check(book != null && bookKey.isNotBlank() &&
        book.characterBookKey() == bookKey && roleBookKey == bookKey) {
        "书籍资料已变化，请重新打开角色"
    }
}

/** Existing local catalog guard is captured before fresh membership lookup.
 * No synthesis, login execution, API call or plugin SDK call inside Room. */
internal fun prepareExplicitCharacterRoute(context: Context, routeJson: String): () -> Unit {
    val route = SpeechRoute.fromJson(routeJson)
    require(route.isConfigured && route.source == SpeechRoute.SOURCE_MANUAL &&
        route.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)) {
        "请选择有效音色"
    }
    val referenceGuard = SpeechSelection.prepareCatalogMemberWrite(route)
    val http = appDb.httpTTSDao.all
    val freshGroups = SpeechVoiceCatalogRepository.allGroups(context, http,
        includeArchived = false, includeDisabledPlugins = false)
    check(isExactCharacterCatalogRoute(route, freshGroups)) { "音色目录已变化，请重新选择" }
    val availability = SpeechRouteAvailability.evaluate(route, http.associateBy { it.id })
    check(availability.playable) { availability.detail.ifBlank { "该音色暂不可用" } }
    val loginSource = if (route.engineType == SpeechRoute.ENGINE_HTTP)
        http.singleOrNull { it.id == route.engineValue.toLongOrNull() }
            ?: error("HTTP 音源不存在") else null
    // Existing local encrypted cache reader; only a boolean is retained.
    fun requireLocalLogin() {
        if (loginSource != null && !loginSource.loginUrl.isNullOrBlank()) {
            check(!loginSource.getLoginInfo().isNullOrBlank()) { "请先登录该音源，再选择音色" }
        }
    }
    requireLocalLogin()
    return {
        referenceGuard()
        requireLocalLogin()
    }
}

