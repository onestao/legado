package io.legado.app.help.readaloud.speech

import io.legado.app.data.routeexecution.RouteExecutionAttempt
import io.legado.app.data.routeexecution.RouteExecutionAuthority
import io.legado.app.data.routeexecution.RouteExecutionBucket
import io.legado.app.data.routeexecution.RouteExecutionFamily
import io.legado.app.data.routeexecution.RouteExecutionReceipt
import io.legado.app.data.routeexecution.RouteExecutionRoute

/** Closed synthetic-only contract. Route/bucket/operation identities are opaque
 * SHA-256-shaped fixture values; no real provider evidence or monetary units. */
internal data class RouteFixtureAuthority(val ownerToken: String, val fingerprint: String)
internal data class RouteFixtureBucket(val bucketKey: String, val termsRevision: Long, val remainingUnits: Long)
internal data class RouteFixtureRoute(val routeKey: String, val bucketKey: String, val configRevision: Long, val termsRevision: Long)
internal data class RouteFixtureTerms(
    val authorityRevision: Long,
    val routes: List<RouteFixtureRoute>,
    val buckets: List<RouteFixtureBucket>
)
internal data class RouteDispatchSpec(
    val familyKey: String,
    val generation: Long,
    val physicalId: String,
    val requestId: String,
    val routeKey: String,
    val configRevision: Long,
    val authorityRevision: Long,
    val bucketKey: String,
    val termsRevision: Long,
    val expectedBalanceRevision: Long,
    val units: Long = 1,
    val explicitRetry: Boolean = false
)

internal class RouteSendPermit internal constructor(internal val physicalId: String)

internal sealed interface RouteReserveResult {
    data class Granted(val record: RouteExecutionAttempt, val permit: RouteSendPermit) : RouteReserveResult
    data class Existing(val record: RouteExecutionAttempt) : RouteReserveResult
    data class Denied(val reason: String) : RouteReserveResult
}
internal sealed interface RouteDispatchResult {
    data class Changed(val record: RouteExecutionAttempt, val dispatchAuthorized: Boolean = false) : RouteDispatchResult
    data class Existing(val record: RouteExecutionAttempt) : RouteDispatchResult
    data class Denied(val reason: String) : RouteDispatchResult
}
internal enum class RouteReceiptKind { VERIFIED_USAGE, VERIFIED_NON_EXECUTED }
internal data class RouteFixtureReceipt(
    val receiptId: String,
    val physicalId: String,
    val requestId: String,
    val routeKey: String,
    val bucketKey: String,
    val configRevision: Long,
    val termsRevision: Long,
    val actualUnits: Long,
    val kind: RouteReceiptKind
)
internal data class RouteExecutionSnapshot(
    val authority: RouteExecutionAuthority?,
    val buckets: List<RouteExecutionBucket>,
    val routes: List<RouteExecutionRoute>,
    val attempts: List<RouteExecutionAttempt>,
    val families: List<RouteExecutionFamily>,
    val receipts: List<RouteExecutionReceipt>
)
