package io.legado.app.ui.main.explore

import io.legado.app.data.entities.rule.ExploreKind

/** Immutable editor transaction; navigation and async results are scoped by identity, not widget id. */
internal data class DiscoverySuiteEditorSession(
    val owner: Long,
    val originalSuite: DiscoverySuite,
    val original: DiscoverySuiteWidget?,
    val initialTitle: String,
    val initialType: String,
    val creationId: String? = null,
    val title: String = initialTitle,
    val type: String = initialType,
    val targets: List<DiscoverySuiteWidgetTarget> = original?.targets.orEmpty(),
    val selectedSourceUrl: String = original?.targets?.firstOrNull()?.sourceUrl.orEmpty(),
    val sourceQuery: String = "",
    val selectedEvidence: Map<DiscoverySuiteWidgetTarget, String> = emptyMap()
) {
    val suiteId: String get() = originalSuite.id

    val dirty: Boolean
        get() = title != initialTitle || type != initialType || targets != original?.targets.orEmpty()

    fun backDecision(activeOwner: Long?, pending: DiscoveryEditorDiscardRequest?, saving: Boolean): DiscoveryEditorBackDecision =
        when {
            activeOwner != owner || saving || pending != null -> DiscoveryEditorBackDecision.Ignore
            dirty -> DiscoveryEditorBackDecision.Confirm
            else -> DiscoveryEditorBackDecision.Close
        }

    fun canResolveDiscard(activeOwner: Long?, pending: DiscoveryEditorDiscardRequest?, expected: DiscoveryEditorDiscardRequest): Boolean =
        activeOwner == owner && expected.owner == owner && pending === expected

    fun matches(suite: DiscoverySuite?): Boolean =
        suite != null && suite.id == suiteId && if (original == null) {
            suite == originalSuite
        } else {
            suite.widgets.firstOrNull { it.id == original.id } == original
        }

    fun withType(newType: String): DiscoverySuiteEditorSession {
        val next = when (newType) {
            DiscoverySuiteWidgetType.HorizontalBooks.value -> targets.take(1)
            DiscoverySuiteWidgetType.RankButtons.value, DiscoverySuiteWidgetType.RankedList.value -> targets.take(9)
            else -> targets
        }
        return copy(type = newType, targets = next, selectedEvidence = selectedEvidence.filterKeys { it in next })
    }

    fun fallbackSource(availableUrls: List<String>): String? =
        availableUrls.firstOrNull()?.takeIf { selectedSourceUrl !in availableUrls }

    fun newSourceFingerprints(): Map<String, String?> =
        targets.filterNot { it in original?.targets.orEmpty() }.groupBy { it.sourceUrl }
            .mapValues { (_, added) -> added.map { selectedEvidence[it] }.distinct().singleOrNull() }

    fun toggleResolved(
        kind: ExploreKind,
        target: DiscoverySuiteWidgetTarget,
        fingerprint: String
    ): DiscoverySuiteEditorSession {
        val url = kind.discoverySelectableUrl() ?: return this
        if (target.tagUrl != url) return this
        return toggle(target, fingerprint)
    }

    fun toggle(target: DiscoverySuiteWidgetTarget, fingerprint: String): DiscoverySuiteEditorSession {
        val existing = targets.any { it.sourceUrl == target.sourceUrl && it.tagUrl == target.tagUrl }
        if (!existing && targets.any { it.selectionKey() == target.selectionKey() }) return this
        val next = when {
            existing -> targets.filterNot { it.sourceUrl == target.sourceUrl && it.tagUrl == target.tagUrl }
            type == DiscoverySuiteWidgetType.HorizontalBooks.value -> listOf(target)
            type in setOf(DiscoverySuiteWidgetType.RankButtons.value, DiscoverySuiteWidgetType.RankedList.value) &&
                targets.size >= 9 -> targets
            targets.size >= 30 -> targets
            else -> targets + target
        }
        val proof = if (!existing && target in next) selectedEvidence + (target to fingerprint) else selectedEvidence
        return copy(targets = next, selectedEvidence = proof.filterKeys { it in next })
    }
}

/**
 * The shared resolver's catch emits ExploreKind("ERROR:" + localizedMessage, stackTraceToString()).
 * Its diagnostic has all optional fields at constructor defaults. Match both that exact
 * envelope and ordinary JVM Throwable rendering; an ERROR title alone can be a real Tag.
 */
internal fun ExploreKind.isDiscoveryResolverError(): Boolean {
    if (type != ExploreKind.Type.url || !title.startsWith("ERROR:") ||
        action != null || chars != null || default != null || viewName != null || style != null
    ) return false
    val trace = url?.replace("\r\n", "\n")?.replace('\r', '\n') ?: return false
    val message = title.removePrefix("ERROR:").replace("\r\n", "\n").replace('\r', '\n')
    val className = trace.substringBefore('\n').substringBefore(": ")
    if (!throwableClassName.matches(className)) return false
    val messageHeader = "$className: $message\n"
    val nullHeader = "$className\n"
    val body = when {
        trace.startsWith(messageHeader) -> trace.removePrefix(messageHeader)
        message == "null" && trace.startsWith(nullHeader) -> trace.removePrefix(nullHeader)
        else -> return false
    }
    return body.lineSequence().any { throwableFrame.matches(it) }
}

internal fun ExploreKind.discoverySelectableUrl(): String? {
    if (type != ExploreKind.Type.url || isDiscoveryResolverError()) return null
    return url?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
}

internal data class DiscoveryResolverKinds(val kinds: List<ExploreKind>, val failed: Boolean)

internal fun List<ExploreKind>.withoutDiscoveryResolverDiagnostics(): DiscoveryResolverKinds {
    val (diagnostics, usable) = partition { it.isDiscoveryResolverError() }
    return DiscoveryResolverKinds(usable, diagnostics.isNotEmpty())
}

internal fun admitsDiscoveryTagCatalog(resolverFailed: Boolean, hasTags: Boolean): Boolean =
    !resolverFailed || hasTags

private val throwableClassName = Regex("""(?:[\p{L}_$][\p{L}\p{N}_$]*\.)*[\p{L}_$][\p{L}\p{N}_$]*""")
private val throwableFrame = Regex("""\t+at [^\s(]+\([^\r\n()]*\)""")

internal class DiscoveryEditorDiscardRequest(val owner: Long)

internal enum class DiscoveryEditorBackDecision { Ignore, Confirm, Close }

internal fun DiscoverySuiteWidgetTarget.selectionKey(): String = "$sourceUrl\n$tagUrl"

/** Each Activity instance/screen epoch owns its requests. Never accept by URL alone. */
internal class DiscoverySuiteTagEpoch {
    private val requests = mutableMapOf<String, Any>()

    fun begin(url: String): Any? {
        if (url in requests) return null
        return Any().also { requests[url] = it }
    }

    fun owns(url: String, token: Any): Boolean = requests[url] === token

    fun finish(url: String, token: Any): Boolean {
        if (requests[url] !== token) return false
        requests.remove(url)
        return true
    }
}
