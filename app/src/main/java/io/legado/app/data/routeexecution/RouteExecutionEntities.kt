package io.legado.app.data.routeexecution

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Device-private synthetic execution receipts. Only opaque hashes, revisions,
 * counts and bounded state labels: never provider configuration, URLs or text. */
@Entity(tableName = "route_execution_authority")
data class RouteExecutionAuthority(
    @PrimaryKey val id: Int = 1,
    val ownerDigest: String,
    val revision: Long,
    val enabled: Boolean
)

@Entity(tableName = "route_execution_buckets")
data class RouteExecutionBucket(
    @PrimaryKey val bucketKey: String,
    val termsRevision: Long,
    val balanceRevision: Long,
    val remainingUnits: Long,
    val blocked: Boolean
)

@Entity(tableName = "route_execution_routes")
data class RouteExecutionRoute(
    @PrimaryKey val routeKey: String,
    val bucketKey: String,
    val configRevision: Long,
    val termsRevision: Long,
    val blocked: Boolean
)

@Entity(tableName = "route_execution_families")
data class RouteExecutionFamily(
    @PrimaryKey val familyKey: String,
    val generation: Long,
    val activePhysicalId: String?,
    val lastTerminalState: String?,
    val revision: Long
)

@Entity(
    tableName = "route_execution_attempts",
    indices = [Index(value = ["requestId"], unique = true), Index(value = ["familyKey"])]
)
data class RouteExecutionAttempt(
    @PrimaryKey val physicalId: String,
    val requestId: String,
    val familyKey: String,
    val generation: Long,
    val routeKey: String,
    val configRevision: Long,
    val authorityRevision: Long,
    val bucketKey: String,
    val termsRevision: Long,
    val expectedBalanceRevision: Long,
    val reservedUnits: Long,
    val explicitRetry: Boolean,
    val state: String,
    val revision: Long,
    val preparedProcessId: Int,
    val preparedElapsedMs: Long,
    val sentProcessId: Int?,
    val sentElapsedMs: Long?,
    val rateLimitScope: String?,
    val terminalReceiptId: String?
)

@Entity(
    tableName = "route_execution_receipts",
    indices = [Index(value = ["physicalId"], unique = true)]
)
data class RouteExecutionReceipt(
    @PrimaryKey val receiptId: String,
    val physicalId: String,
    val requestId: String,
    val routeKey: String,
    val bucketKey: String,
    val configRevision: Long,
    val termsRevision: Long,
    val actualUnits: Long,
    val kind: String
)
