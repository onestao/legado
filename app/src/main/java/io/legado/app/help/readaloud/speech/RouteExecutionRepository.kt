package io.legado.app.help.readaloud.speech

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import io.legado.app.BuildConfig
import io.legado.app.data.routeexecution.RouteExecutionAttempt
import io.legado.app.data.routeexecution.RouteExecutionAuthority
import io.legado.app.data.routeexecution.RouteExecutionBucket
import io.legado.app.data.routeexecution.RouteExecutionDatabase
import io.legado.app.data.routeexecution.RouteExecutionFamily
import io.legado.app.data.routeexecution.RouteExecutionReceipt
import io.legado.app.data.routeexecution.RouteExecutionRoute
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * Durable, device-private synthetic execution contract. No real provider,
 * account, price, credential, network client or user role is authorized here.
 * Only the owned DEBUG fixture can open this database. No automatic recovery
 * or TTL, and no production feature switch. Main Room and role CAS untouched.
 */
internal class RouteExecutionRepository private constructor(
    private val context: Context,
    private val owner: RouteFixtureAuthority,
    private val db: RouteExecutionDatabase
) : AutoCloseable {
    private val dao = db.executionDao()
    private val ownerDigest = digest(owner.ownerToken)
    private val permits = ConcurrentHashMap<String, RouteSendPermit>()

    companion object {
        const val OWNER_FILE = "route-execution-fixture-owner"
        private const val NOT_SENT = "NOT_SENT"
        private const val MAY_HAVE_SENT = "MAY_HAVE_SENT"
        private const val PENDING = "PENDING_RECONCILIATION"
        private const val TERMINAL = "VERIFIED_TERMINAL"
        private const val NON_EXECUTED = "VERIFIED_NON_EXECUTED"
        private const val MAX_FIXTURE_UNITS = 1000L
        private val HASH = Regex("[0-9a-f]{64}")
        private val OWNER = Regex("[0-9a-f]{48}")

        private fun digest(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }

        private fun owns(context: Context, authority: RouteFixtureAuthority): Boolean {
            if (!BuildConfig.DEBUG || context.packageName != "io.legado.app.tts.test" ||
                authority.fingerprint != Build.FINGERPRINT || !OWNER.matches(authority.ownerToken)) return false
            return runCatching {
                val root = context.dataDir.canonicalFile
                val file = File(root, OWNER_FILE)
                file.isFile && file.canonicalFile.parentFile == root &&
                    file.canonicalFile.name == OWNER_FILE && file.length() == 48L &&
                    file.readText(Charsets.US_ASCII) == authority.ownerToken
            }.getOrDefault(false)
        }

        /** The emulator, offline state and installed exact pair also require
         * the external fixture host's independent proof. No UI or preference
         * may open this database. This gate authorizes synthetic inputs ONLY. */
        fun openFixture(context: Context, authority: RouteFixtureAuthority): RouteExecutionRepository {
            val app = context.applicationContext
            check(owns(app, authority)) { "Owned synthetic fixture required" }
            val database = Room.databaseBuilder(app, RouteExecutionDatabase::class.java,
                RouteExecutionDatabase.DATABASE_NAME).build()
            return RouteExecutionRepository(app, authority, database)
        }
    }

    private fun owned(): Boolean = owns(context, owner)
    private fun validHash(value: String): Boolean = HASH.matches(value)
    private fun validRevision(value: Long): Boolean = value >= 0 && value < Long.MAX_VALUE - 4
    private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))

    private suspend fun <T> transact(denied: (String) -> T, body: suspend () -> T): T {
        if (!owned()) return denied("FIXTURE_OWNERSHIP_REQUIRED")
        return try {
            db.withTransaction {
                if (!owned()) denied("FIXTURE_OWNERSHIP_REQUIRED") else body()
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            // All unexpected SQL/invariant failures roll back; never return a send lease.
            denied("ATOMIC_TRANSACTION_REJECTED")
        }
    }

    private suspend fun authorityRow(): RouteExecutionAuthority? =
        dao.authority()?.takeIf { it.ownerDigest == ownerDigest }

    /** Initial synthetic fixture terms only. No reseeding/reset over history. */
    suspend fun seedFixture(terms: RouteFixtureTerms): Boolean {
        val routes = terms.routes.toList()
        val buckets = terms.buckets.toList()
        if (!validRevision(terms.authorityRevision) || routes.size !in 1..32 || buckets.size !in 1..32 ||
            routes.map { it.routeKey }.distinct().size != routes.size ||
            buckets.map { it.bucketKey }.distinct().size != buckets.size ||
            buckets.any { !validHash(it.bucketKey) || !validRevision(it.termsRevision) ||
                it.remainingUnits !in 1..MAX_FIXTURE_UNITS } ||
            routes.any { route -> !validHash(route.routeKey) || !validHash(route.bucketKey) ||
                !validRevision(route.configRevision) ||
                buckets.none { it.bucketKey == route.bucketKey && it.termsRevision == route.termsRevision } }) return false
        return transact({ false }) {
            if (dao.authority() != null || dao.allAttempts().isNotEmpty() || dao.allFamilies().isNotEmpty() ||
                dao.allReceipts().isNotEmpty() || dao.allRoutes().isNotEmpty() || dao.allBuckets().isNotEmpty()) return@transact false
            dao.insertAuthority(RouteExecutionAuthority(ownerDigest = ownerDigest,
                revision = terms.authorityRevision, enabled = true))
            dao.insertBuckets(buckets.map { RouteExecutionBucket(it.bucketKey, it.termsRevision, 0L, it.remainingUnits, false) })
            dao.insertRoutes(routes.map { RouteExecutionRoute(it.routeKey, it.bucketKey, it.configRevision, it.termsRevision, false) })
            true
        }
    }

    /** Synthetic revocation CAS: does not clear attempts, holds or blocks. */
    suspend fun setFixtureEnabled(expectedRevision: Long, enabled: Boolean): Boolean = transact({ false }) {
        val a = authorityRow() ?: return@transact false
        if (a.revision != expectedRevision || !validRevision(expectedRevision)) return@transact false
        dao.setEnabled(ownerDigest, expectedRevision, enabled) == 1
    }

    private fun validSpec(s: RouteDispatchSpec): Boolean =
        listOf(s.familyKey, s.physicalId, s.requestId, s.routeKey, s.bucketKey).all(::validHash) &&
            listOf(s.generation, s.configRevision, s.authorityRevision, s.termsRevision,
                s.expectedBalanceRevision).all(::validRevision) && s.units in 1..MAX_FIXTURE_UNITS

    private fun sameSpec(row: RouteExecutionAttempt, spec: RouteDispatchSpec): Boolean =
        row.physicalId == spec.physicalId && row.requestId == spec.requestId &&
            row.familyKey == spec.familyKey && row.generation == spec.generation &&
            row.routeKey == spec.routeKey && row.configRevision == spec.configRevision &&
            row.authorityRevision == spec.authorityRevision && row.bucketKey == spec.bucketKey &&
            row.termsRevision == spec.termsRevision && row.expectedBalanceRevision == spec.expectedBalanceRevision &&
            row.reservedUnits == spec.units && row.explicitRetry == spec.explicitRetry

    suspend fun reserve(spec: RouteDispatchSpec): RouteReserveResult {
        if (!validSpec(spec)) return RouteReserveResult.Denied("MALFORMED_SYNTHETIC_SPEC")
        val result = transact<RouteReserveResult>({ RouteReserveResult.Denied(it) }) {
            val a = authorityRow() ?: return@transact RouteReserveResult.Denied("AUTHORITY_MISSING")
            val prior = dao.attempt(spec.physicalId)
            val sameRequest = dao.attemptForRequest(spec.requestId)
            if (prior != null || sameRequest != null) {
                return@transact if (prior != null && sameRequest == prior && sameSpec(prior, spec))
                    RouteReserveResult.Existing(prior) else RouteReserveResult.Denied("PHYSICAL_REQUEST_CONFLICT")
            }
            if (!a.enabled || a.revision != spec.authorityRevision)
                return@transact RouteReserveResult.Denied("AUTHORITY_CHANGED")
            val route = dao.route(spec.routeKey) ?: return@transact RouteReserveResult.Denied("ROUTE_MISSING")
            val bucket = dao.bucket(spec.bucketKey) ?: return@transact RouteReserveResult.Denied("BUCKET_MISSING")
            if (route.configRevision != spec.configRevision || route.bucketKey != spec.bucketKey ||
                route.termsRevision != spec.termsRevision || bucket.termsRevision != spec.termsRevision)
                return@transact RouteReserveResult.Denied("ROUTE_BUCKET_TERMS_CHANGED")
            if (route.blocked || bucket.blocked) return@transact RouteReserveResult.Denied("RATE_LIMIT_REQUIRES_REVIEW")
            if (bucket.balanceRevision != spec.expectedBalanceRevision || !validRevision(bucket.balanceRevision) ||
                bucket.remainingUnits < spec.units || bucket.remainingUnits > MAX_FIXTURE_UNITS)
                return@transact RouteReserveResult.Denied("STALE_OR_INSUFFICIENT_UNITS")
            val f = dao.family(spec.familyKey)
            if (f != null) {
                if (f.activePhysicalId != null) return@transact RouteReserveResult.Denied("LOGICAL_FAMILY_UNRESOLVED")
                if (spec.generation < f.generation || !validRevision(f.revision))
                    return@transact RouteReserveResult.Denied("STALE_FAMILY_GENERATION")
                if (spec.generation == f.generation) {
                    if (f.lastTerminalState != NON_EXECUTED || !spec.explicitRetry)
                        return@transact RouteReserveResult.Denied("LOGICAL_GENERATION_ALREADY_CLOSED")
                }
            }
            check(dao.reserveUnits(bucket.bucketKey, bucket.termsRevision, bucket.balanceRevision, spec.units) == 1)
            if (f == null) dao.insertFamily(RouteExecutionFamily(spec.familyKey, spec.generation, spec.physicalId, null, 0L))
            else check(dao.claimFamily(f.familyKey, f.revision, spec.generation, spec.physicalId) == 1)
            val row = RouteExecutionAttempt(spec.physicalId, spec.requestId, spec.familyKey, spec.generation, spec.routeKey,
                spec.configRevision, spec.authorityRevision, spec.bucketKey, spec.termsRevision, spec.expectedBalanceRevision,
                spec.units, spec.explicitRetry, NOT_SENT, 0L, Process.myPid(), SystemClock.elapsedRealtime(),
                null, null, null, null)
            dao.insertAttempt(row)
            RouteReserveResult.Granted(row, RouteSendPermit(row.physicalId))
        }
        // Only the first committed reservation receives a process-local capability.
        // A cancellation/crash before this map update leaves an explicit NOT_SENT.
        if (result is RouteReserveResult.Granted) permits[result.record.physicalId] = result.permit
        return result
    }

    /** The authority/route check and one-time CAS share one transaction.
     * A revocation ordered before that CAS rejects the lease. Revocation
     * after the durable CAS is NOT a guarantee that an already authorized
     * caller will not send. The fixture holds such work until exact receipt. */
    suspend fun markMayHaveSent(permit: RouteSendPermit): RouteDispatchResult {
        val result = transact<RouteDispatchResult>({ RouteDispatchResult.Denied(it) }) {
            val a = authorityRow() ?: return@transact RouteDispatchResult.Denied("AUTHORITY_MISSING")
            val row = dao.attempt(permit.physicalId) ?: return@transact RouteDispatchResult.Denied("ATTEMPT_MISSING")
            if (row.state != NOT_SENT) return@transact RouteDispatchResult.Existing(row)
            if (permits[permit.physicalId] !== permit || row.preparedProcessId != Process.myPid())
                return@transact RouteDispatchResult.Denied("SEND_PERMIT_REQUIRED")
            if (!a.enabled || a.revision != row.authorityRevision)
                return@transact RouteDispatchResult.Denied("AUTHORITY_CHANGED_BEFORE_SEND")
            val route = dao.route(row.routeKey) ?: return@transact RouteDispatchResult.Denied("ROUTE_MISSING")
            val bucket = dao.bucket(row.bucketKey) ?: return@transact RouteDispatchResult.Denied("BUCKET_MISSING")
            val f = dao.family(row.familyKey) ?: return@transact RouteDispatchResult.Denied("FAMILY_MISSING")
            if (route.blocked || bucket.blocked || route.configRevision != row.configRevision ||
                route.bucketKey != row.bucketKey || route.termsRevision != row.termsRevision ||
                bucket.termsRevision != row.termsRevision || f.activePhysicalId != row.physicalId ||
                f.generation != row.generation)
                return@transact RouteDispatchResult.Denied("SEND_LEASE_INVALIDATED")
            check(dao.markSent(row.physicalId, row.revision, Process.myPid(), SystemClock.elapsedRealtime()) == 1)
            RouteDispatchResult.Changed(checkNotNull(dao.attempt(row.physicalId)), dispatchAuthorized = true)
        }
        if (result is RouteDispatchResult.Changed && result.dispatchAuthorized) permits.remove(permit.physicalId, permit)
        return result
    }

    suspend fun markUncertain(physicalId: String): RouteDispatchResult = transact({ RouteDispatchResult.Denied(it) }) {
        if (authorityRow() == null) return@transact RouteDispatchResult.Denied("AUTHORITY_MISSING")
        val row = dao.attempt(physicalId) ?: return@transact RouteDispatchResult.Denied("ATTEMPT_MISSING")
        if (row.state in setOf(PENDING, TERMINAL, NON_EXECUTED)) return@transact RouteDispatchResult.Existing(row)
        if (row.state != MAY_HAVE_SENT) return@transact RouteDispatchResult.Denied("NOT_SENT_USE_EXPLICIT_ABORT")
        check(dao.markPending(physicalId, row.revision) == 1)
        RouteDispatchResult.Changed(checkNotNull(dao.attempt(physicalId)))
    }

    /** Synthetic 429 only: derive known scope from the exact historical
     * attempt, never from caller-supplied account or bucket name. Block has
     * no TTL/recovery or backend probe in this first durable implementation. */
    suspend fun rateLimit(physicalId: String, knownBucket: Boolean): RouteDispatchResult =
        transact({ RouteDispatchResult.Denied(it) }) {
            if (authorityRow() == null) return@transact RouteDispatchResult.Denied("AUTHORITY_MISSING")
            val row = dao.attempt(physicalId) ?: return@transact RouteDispatchResult.Denied("ATTEMPT_MISSING")
            val scope = if (knownBucket) "BUCKET" else "ROUTE"
            if (row.rateLimitScope != null) return@transact if (row.rateLimitScope == scope)
                RouteDispatchResult.Existing(row) else RouteDispatchResult.Denied("RATE_REPORT_CONFLICT")
            if (row.state !in setOf(MAY_HAVE_SENT, PENDING) || row.sentProcessId == null)
                return@transact RouteDispatchResult.Denied("NOT_A_SENT_ATTEMPT")
            if (knownBucket) {
                val b = dao.bucket(row.bucketKey) ?: return@transact RouteDispatchResult.Denied("BUCKET_MISSING")
                if (b.termsRevision != row.termsRevision) return@transact RouteDispatchResult.Denied("BUCKET_CHANGED")
                if (!b.blocked) check(dao.blockBucket(b.bucketKey, b.termsRevision) == 1)
            } else {
                val r = dao.route(row.routeKey) ?: return@transact RouteDispatchResult.Denied("ROUTE_MISSING")
                if (r.configRevision != row.configRevision) return@transact RouteDispatchResult.Denied("ROUTE_CHANGED")
                if (!r.blocked) check(dao.blockRoute(r.routeKey, r.configRevision) == 1)
            }
            check(dao.markRateLimited(physicalId, row.revision, scope) == 1)
            RouteDispatchResult.Changed(checkNotNull(dao.attempt(physicalId)))
        }

    private fun receiptRow(r: RouteFixtureReceipt): RouteExecutionReceipt =
        RouteExecutionReceipt(r.receiptId, r.physicalId, r.requestId, r.routeKey, r.bucketKey,
            r.configRevision, r.termsRevision, r.actualUnits, r.kind.name)

    /** Explicit database proof: NOT_SENT is the only state before the durable
     * CAS that mints a send lease. An abort transaction racing markMayHaveSent
     * can win only before that CAS, even from a newly reopened DB instance. */
    suspend fun abortBeforeSend(physicalId: String): RouteDispatchResult {
        val result = transact<RouteDispatchResult>({ RouteDispatchResult.Denied(it) }) {
            if (authorityRow() == null) return@transact RouteDispatchResult.Denied("AUTHORITY_MISSING")
            val row = dao.attempt(physicalId) ?: return@transact RouteDispatchResult.Denied("ATTEMPT_MISSING")
            if (row.state == NON_EXECUTED) return@transact RouteDispatchResult.Existing(row)
            if (row.state != NOT_SENT || row.sentProcessId != null || row.sentElapsedMs != null)
                return@transact RouteDispatchResult.Denied("NOT_PROVEN_UNSENT")
            val receipt = RouteExecutionReceipt(digest("fixture-local-unsent:" + row.physicalId), row.physicalId,
                row.requestId, row.routeKey, row.bucketKey, row.configRevision, row.termsRevision, 0L,
                RouteReceiptKind.VERIFIED_NON_EXECUTED.name)
            finishExact(row, receipt)
        }
        if (result is RouteDispatchResult.Changed) permits.remove(physicalId)
        return result
    }

    /** Fixture-authorized historical receipt, not real billing evidence.
     * Usage/nonexecution must be exact and zero-cost by this contract. */
    suspend fun settle(receipt: RouteFixtureReceipt): RouteDispatchResult =
        transact({ RouteDispatchResult.Denied(it) }) {
            if (authorityRow() == null) return@transact RouteDispatchResult.Denied("AUTHORITY_MISSING")
            if (!validHash(receipt.receiptId)) return@transact RouteDispatchResult.Denied("MALFORMED_RECEIPT")
            val row = dao.attempt(receipt.physicalId) ?: return@transact RouteDispatchResult.Denied("ATTEMPT_MISSING")
            val actual = receiptRow(receipt)
            if (row.terminalReceiptId != null) return@transact if (dao.receipt(row.terminalReceiptId) == actual)
                RouteDispatchResult.Existing(row) else RouteDispatchResult.Denied("TERMINAL_RECEIPT_CONFLICT")
            if (row.state !in setOf(MAY_HAVE_SENT, PENDING) || row.sentProcessId == null)
                return@transact RouteDispatchResult.Denied("NOT_A_SENT_ATTEMPT")
            finishExact(row, actual)
        }

    /** Called only within the enclosing transaction. Any failed CAS or
     * insert rolls back both release and terminal state. No TTL or retries. */
    private suspend fun finishExact(row: RouteExecutionAttempt, receipt: RouteExecutionReceipt): RouteDispatchResult {
        if (receipt.physicalId != row.physicalId || receipt.requestId != row.requestId ||
            receipt.routeKey != row.routeKey || receipt.bucketKey != row.bucketKey ||
            receipt.configRevision != row.configRevision || receipt.termsRevision != row.termsRevision ||
            receipt.actualUnits !in 0..row.reservedUnits ||
            (receipt.kind == RouteReceiptKind.VERIFIED_NON_EXECUTED.name && receipt.actualUnits != 0L))
            return RouteDispatchResult.Denied("RECEIPT_IDENTITY_OR_UNITS_MISMATCH")
        if (dao.receipt(receipt.receiptId) != null || dao.receiptForAttempt(row.physicalId) != null)
            return RouteDispatchResult.Denied("RECEIPT_ALREADY_USED")
        val b = dao.bucket(row.bucketKey) ?: return RouteDispatchResult.Denied("BUCKET_MISSING")
        val f = dao.family(row.familyKey) ?: return RouteDispatchResult.Denied("FAMILY_MISSING")
        if (b.termsRevision != row.termsRevision || f.activePhysicalId != row.physicalId || f.generation != row.generation)
            return RouteDispatchResult.Denied("HISTORICAL_HOLD_MISMATCH")
        val restored = runCatching { Math.addExact(b.remainingUnits, row.reservedUnits - receipt.actualUnits) }.getOrNull()
            ?: return RouteDispatchResult.Denied("BALANCE_OVERFLOW")
        if (restored !in 0..MAX_FIXTURE_UNITS) return RouteDispatchResult.Denied("BALANCE_OUTSIDE_FIXTURE")
        val terminal = if (receipt.kind == RouteReceiptKind.VERIFIED_NON_EXECUTED.name) NON_EXECUTED else TERMINAL
        check(dao.settleUnits(b.bucketKey, b.termsRevision, b.balanceRevision, restored) == 1)
        dao.insertReceipt(receipt)
        check(dao.finish(row.physicalId, row.revision, row.state, terminal, receipt.receiptId) == 1)
        check(dao.releaseFamily(f.familyKey, f.generation, row.physicalId, f.revision, terminal) == 1)
        return RouteDispatchResult.Changed(checkNotNull(dao.attempt(row.physicalId)))
    }

    suspend fun snapshot(): RouteExecutionSnapshot {
        check(owned()) { "Owned synthetic fixture required" }
        return db.withTransaction {
            check(owned()) { "Owned synthetic fixture required" }
            val a = dao.authority()
            check(a == null || a.ownerDigest == ownerDigest) { "Fixture authority mismatch" }
            RouteExecutionSnapshot(a, immutable(dao.allBuckets()), immutable(dao.allRoutes()),
                immutable(dao.allAttempts()), immutable(dao.allFamilies()), immutable(dao.allReceipts()))
        }
    }

    override fun close() {
        permits.clear()
        db.close()
    }
}
