package io.legado.app.data.routeexecution

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface RouteExecutionDao {
    @Query("SELECT * FROM route_execution_authority WHERE id = 1")
    suspend fun authority(): RouteExecutionAuthority?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuthority(row: RouteExecutionAuthority)

    @Query("UPDATE route_execution_authority SET revision = revision + 1, enabled = :enabled WHERE id = 1 AND ownerDigest = :owner AND revision = :revision AND revision < 9223372036854775807")
    suspend fun setEnabled(owner: String, revision: Long, enabled: Boolean): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBuckets(rows: List<RouteExecutionBucket>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRoutes(rows: List<RouteExecutionRoute>)

    @Query("SELECT * FROM route_execution_buckets WHERE bucketKey = :key")
    suspend fun bucket(key: String): RouteExecutionBucket?

    @Query("SELECT * FROM route_execution_routes WHERE routeKey = :key")
    suspend fun route(key: String): RouteExecutionRoute?

    @Query("UPDATE route_execution_buckets SET remainingUnits = remainingUnits - :units, balanceRevision = balanceRevision + 1 WHERE bucketKey = :key AND termsRevision = :terms AND balanceRevision = :revision AND balanceRevision < 9223372036854775807 AND blocked = 0 AND :units > 0 AND remainingUnits >= :units")
    suspend fun reserveUnits(key: String, terms: Long, revision: Long, units: Long): Int

    @Query("UPDATE route_execution_buckets SET remainingUnits = :remaining, balanceRevision = balanceRevision + 1 WHERE bucketKey = :key AND termsRevision = :terms AND balanceRevision = :revision AND balanceRevision < 9223372036854775807")
    suspend fun settleUnits(key: String, terms: Long, revision: Long, remaining: Long): Int

    @Query("UPDATE route_execution_buckets SET blocked = 1 WHERE bucketKey = :key AND termsRevision = :terms AND blocked = 0")
    suspend fun blockBucket(key: String, terms: Long): Int

    @Query("UPDATE route_execution_routes SET blocked = 1 WHERE routeKey = :key AND configRevision = :config AND blocked = 0")
    suspend fun blockRoute(key: String, config: Long): Int

    @Query("SELECT * FROM route_execution_families WHERE familyKey = :key")
    suspend fun family(key: String): RouteExecutionFamily?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFamily(row: RouteExecutionFamily)

    @Query("UPDATE route_execution_families SET generation = :generation, activePhysicalId = :physical, lastTerminalState = NULL, revision = revision + 1 WHERE familyKey = :key AND revision = :revision AND revision < 9223372036854775806 AND activePhysicalId IS NULL")
    suspend fun claimFamily(key: String, revision: Long, generation: Long, physical: String): Int

    @Query("UPDATE route_execution_families SET activePhysicalId = NULL, lastTerminalState = :terminal, revision = revision + 1 WHERE familyKey = :key AND generation = :generation AND activePhysicalId = :physical AND revision = :revision AND revision < 9223372036854775807")
    suspend fun releaseFamily(key: String, generation: Long, physical: String, revision: Long, terminal: String): Int

    @Query("SELECT * FROM route_execution_attempts WHERE physicalId = :physical")
    suspend fun attempt(physical: String): RouteExecutionAttempt?

    @Query("SELECT * FROM route_execution_attempts WHERE requestId = :request")
    suspend fun attemptForRequest(request: String): RouteExecutionAttempt?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttempt(row: RouteExecutionAttempt)

    @Query("UPDATE route_execution_attempts SET state = 'MAY_HAVE_SENT', revision = revision + 1, sentProcessId = :pid, sentElapsedMs = :elapsed WHERE physicalId = :physical AND revision = :revision AND revision < 9223372036854775807 AND state = 'NOT_SENT' AND sentProcessId IS NULL AND terminalReceiptId IS NULL")
    suspend fun markSent(physical: String, revision: Long, pid: Int, elapsed: Long): Int

    @Query("UPDATE route_execution_attempts SET state = 'PENDING_RECONCILIATION', revision = revision + 1 WHERE physicalId = :physical AND revision = :revision AND revision < 9223372036854775807 AND state = 'MAY_HAVE_SENT'")
    suspend fun markPending(physical: String, revision: Long): Int

    @Query("UPDATE route_execution_attempts SET state = 'PENDING_RECONCILIATION', revision = revision + 1, rateLimitScope = :scope WHERE physicalId = :physical AND revision = :revision AND revision < 9223372036854775807 AND state IN ('MAY_HAVE_SENT','PENDING_RECONCILIATION') AND rateLimitScope IS NULL")
    suspend fun markRateLimited(physical: String, revision: Long, scope: String): Int

    @Query("UPDATE route_execution_attempts SET state = :state, terminalReceiptId = :receipt, revision = revision + 1 WHERE physicalId = :physical AND revision = :revision AND revision < 9223372036854775807 AND state = :before AND terminalReceiptId IS NULL")
    suspend fun finish(physical: String, revision: Long, before: String, state: String, receipt: String): Int

    @Query("SELECT * FROM route_execution_receipts WHERE receiptId = :id")
    suspend fun receipt(id: String): RouteExecutionReceipt?

    @Query("SELECT * FROM route_execution_receipts WHERE physicalId = :physical")
    suspend fun receiptForAttempt(physical: String): RouteExecutionReceipt?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertReceipt(row: RouteExecutionReceipt)

    @Query("SELECT * FROM route_execution_buckets ORDER BY bucketKey")
    suspend fun allBuckets(): List<RouteExecutionBucket>
    @Query("SELECT * FROM route_execution_routes ORDER BY routeKey")
    suspend fun allRoutes(): List<RouteExecutionRoute>
    @Query("SELECT * FROM route_execution_families ORDER BY familyKey")
    suspend fun allFamilies(): List<RouteExecutionFamily>
    @Query("SELECT * FROM route_execution_attempts ORDER BY physicalId")
    suspend fun allAttempts(): List<RouteExecutionAttempt>
    @Query("SELECT * FROM route_execution_receipts ORDER BY receiptId")
    suspend fun allReceipts(): List<RouteExecutionReceipt>
}
