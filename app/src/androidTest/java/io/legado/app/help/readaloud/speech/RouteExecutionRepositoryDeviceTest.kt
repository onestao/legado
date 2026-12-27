package io.legado.app.help.readaloud.speech

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.BuildConfig
import io.legado.app.R
import org.xmlpull.v1.XmlPullParser
import io.legado.app.data.routeexecution.RouteExecutionDatabase
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real SQLite/Room transactions in the disposable owned fixture only.
 * No main DB, user role, provider, URL, external request or actual billing. */
@RunWith(AndroidJUnit4::class)
class RouteExecutionRepositoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private fun hash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun authority(): RouteFixtureAuthority {
        val token = checkNotNull(args.getString("route_execution_owner"))
        val fingerprint = checkNotNull(args.getString("route_execution_fingerprint"))
        check(BuildConfig.DEBUG && fingerprint == Build.FINGERPRINT && context.packageName == "io.legado.app.tts.test")
        check(token.matches(Regex("[0-9a-f]{48}")))
        val parent = context.dataDir.canonicalFile
        val file = File(parent, RouteExecutionRepository.OWNER_FILE)
        check(file.isFile && file.canonicalFile.parentFile == parent &&
            file.canonicalFile.name == RouteExecutionRepository.OWNER_FILE && file.readText() == token)
        return RouteFixtureAuthority(token, fingerprint)
    }

    private suspend fun fixture(block: suspend (RouteExecutionRepository, RouteExecutionRepository) -> Unit) {
        val owner = authority()
        val name = RouteExecutionDatabase.DATABASE_NAME
        val base = context.getDatabasePath(name)
        check(listOf("", "-wal", "-shm", "-journal").none { File(base.path + it).exists() })
        val first = RouteExecutionRepository.openFixture(context, owner)
        var second: RouteExecutionRepository? = null
        try {
            val other = RouteExecutionRepository.openFixture(context, owner)
            second = other
            block(first, other)
        } finally {
            second?.close()
            first.close()
            check(authority() == owner)
            if (base.exists()) check(context.deleteDatabase(name))
            check(listOf("", "-wal", "-shm", "-journal").none { File(base.path + it).exists() })
        }
    }

    private fun assertBackupExclusions() {
        val required = setOf("root" to RouteExecutionRepository.OWNER_FILE) +
            listOf("", "-wal", "-shm", "-journal").map {
                "database" to (RouteExecutionDatabase.DATABASE_NAME + it)
            }
        fun readScopes(resource: Int): Map<String, Set<Pair<String, String>>> {
            val parser = context.resources.getXml(resource)
            try {
                val scopes = linkedMapOf<String, MutableSet<Pair<String, String>>>()
                var scope: String? = null
                while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG) {
                        when (parser.name) {
                            "full-backup-content", "cloud-backup", "device-transfer" -> {
                                val name = checkNotNull(parser.name)
                                scope = name
                                check(scopes.put(name, linkedSetOf()) == null)
                            }
                            "exclude" -> {
                                val domain = checkNotNull(parser.getAttributeValue(null, "domain"))
                                val path = checkNotNull(parser.getAttributeValue(null, "path"))
                                scopes.getValue(checkNotNull(scope)).add(domain to path)
                            }
                        }
                    } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == scope) {
                        scope = null
                    }
                    parser.next()
                }
                return scopes
            } finally { parser.close() }
        }
        val legacy = readScopes(R.xml.backup_rules)
        val modern = readScopes(R.xml.data_extraction_rules)
        assertEquals(setOf("full-backup-content"), legacy.keys)
        assertEquals(setOf("cloud-backup", "device-transfer"), modern.keys)
        (legacy.values + modern.values).forEach { assertTrue(it.containsAll(required)) }
    }

    private val shared = hash("fixture-shared")
    private val independent = hash("fixture-independent")
    private val routeA = hash("fixture-route-a")
    private val routeB = hash("fixture-route-b")
    private val routeC = hash("fixture-route-c")
    private val routeD = hash("fixture-route-d")

    private fun terms(sharedUnits: Long, independentUnits: Long = 3) = RouteFixtureTerms(1L,
        listOf(RouteFixtureRoute(routeA, shared, 1L, 1L), RouteFixtureRoute(routeB, shared, 1L, 1L),
            RouteFixtureRoute(routeC, independent, 1L, 1L), RouteFixtureRoute(routeD, independent, 1L, 1L)),
        listOf(RouteFixtureBucket(shared, 1L, sharedUnits), RouteFixtureBucket(independent, 1L, independentUnits)))

    private fun spec(id: String, route: String, bucket: String, balanceRevision: Long = 0L,
        authorityRevision: Long = 1L, family: String = id, generation: Long = 1L,
        retry: Boolean = false) = RouteDispatchSpec(hash("family-$family"), generation, hash("physical-$id"),
        hash("request-$id"), route, 1L, authorityRevision, bucket, 1L, balanceRevision, 1L, retry)

    private fun receipt(row: io.legado.app.data.routeexecution.RouteExecutionAttempt, units: Long,
        kind: RouteReceiptKind = RouteReceiptKind.VERIFIED_USAGE) = RouteFixtureReceipt(
        hash("receipt-" + row.physicalId), row.physicalId, row.requestId, row.routeKey, row.bucketKey,
        row.configRevision, row.termsRevision, units, kind)

    @Test fun actualTwoRoomInstancesReserveOnceRevokeAndUnsentAbort() = runBlocking(Dispatchers.IO) {
        assertBackupExclusions()
        val owner = authority()
        assertTrue(runCatching {
            RouteExecutionRepository.openFixture(context, owner.copy(fingerprint = owner.fingerprint + "-wrong")).close()
        }.isFailure)
        val wrongToken = (if (owner.ownerToken[0] == '0') "1" else "0") + owner.ownerToken.substring(1)
        assertTrue(runCatching {
            RouteExecutionRepository.openFixture(context, owner.copy(ownerToken = wrongToken)).close()
        }.isFailure)
        fixture { first, second ->
            assertTrue(first.seedFixture(terms(1L)))
            assertFalse(second.seedFixture(terms(100L)))
            val a = spec("race-a", routeA, shared)
            val b = spec("race-b", routeB, shared)
            val results = coroutineScope {
                listOf(async { first.reserve(a) }, async { second.reserve(b) }).awaitAll()
            }
            assertEquals(1, results.count { it is RouteReserveResult.Granted })
            val index = results.indexOfFirst { it is RouteReserveResult.Granted }
            val winner = results[index] as RouteReserveResult.Granted
            val won = if (index == 0) first else second
            val lost = if (index == 0) second else first
            val original = if (index == 0) a else b
            assertTrue(lost.reserve(original) is RouteReserveResult.Existing)
            val beforeCollision = first.snapshot()
            assertTrue(lost.reserve(original.copy(requestId = hash("collision-request"))) is RouteReserveResult.Denied)
            assertTrue(lost.reserve(original.copy(physicalId = hash("collision-physical"))) is RouteReserveResult.Denied)
            assertEquals(beforeCollision, first.snapshot())
            assertTrue(lost.markMayHaveSent(winner.permit) is RouteDispatchResult.Denied)
            assertEquals(0L, first.snapshot().buckets.single { it.bucketKey == shared }.remainingUnits)
            assertTrue(lost.setFixtureEnabled(1L, false))
            assertTrue(won.markMayHaveSent(winner.permit) is RouteDispatchResult.Denied)
            assertTrue(lost.abortBeforeSend(winner.record.physicalId) is RouteDispatchResult.Changed)
            assertTrue(won.abortBeforeSend(winner.record.physicalId) is RouteDispatchResult.Existing)
            assertTrue(first.setFixtureEnabled(2L, true))
            val balance = first.snapshot().buckets.single { it.bucketKey == shared }
            assertEquals(1L, balance.remainingUnits)
            val familyName = if (index == 0) "race-a" else "race-b"
            assertTrue(first.reserve(spec("no-retry", routeA, shared, balance.balanceRevision, 3L, familyName)) is RouteReserveResult.Denied)
            val fresh = first.reserve(spec("retry", routeB, shared, balance.balanceRevision, 3L, familyName, retry = true))
                as RouteReserveResult.Granted
            val sent = coroutineScope {
                listOf(async { first.markMayHaveSent(fresh.permit) }, async { first.markMayHaveSent(fresh.permit) }).awaitAll()
            }
            assertEquals(1, sent.count { it is RouteDispatchResult.Changed && it.dispatchAuthorized })
            assertEquals(1, sent.count { it is RouteDispatchResult.Existing })
            assertTrue(second.markUncertain(fresh.record.physicalId) is RouteDispatchResult.Changed)
            assertTrue(first.abortBeforeSend(fresh.record.physicalId) is RouteDispatchResult.Denied)
            val pending = first.snapshot()
            assertEquals(0L, pending.buckets.single { it.bucketKey == shared }.remainingUnits)
            assertEquals("PENDING_RECONCILIATION", pending.attempts.single { it.physicalId == fresh.record.physicalId }.state)
            assertTrue(second.reserve(spec("other-attempt", routeC, independent, authorityRevision = 3L,
                family = familyName, generation = 2L, retry = true)) is RouteReserveResult.Denied)
            val proof = receipt(fresh.record, 0L, RouteReceiptKind.VERIFIED_NON_EXECUTED)
            assertTrue(second.settle(proof) is RouteDispatchResult.Changed)
            assertTrue(first.settle(proof) is RouteDispatchResult.Existing)
            assertEquals(1L, first.snapshot().buckets.single { it.bucketKey == shared }.remainingUnits)
        }
    }

    @Test fun actualKnownBucketBlocksAliasesAndHistoricalSettlement() = runBlocking(Dispatchers.IO) {
        fixture { first, second ->
            assertTrue(first.seedFixture(terms(3L)))
            val a = first.reserve(spec("a429", routeA, shared)) as RouteReserveResult.Granted
            assertTrue((first.markMayHaveSent(a.permit) as RouteDispatchResult.Changed).dispatchAuthorized)
            assertTrue(first.rateLimit(a.record.physicalId, true) is RouteDispatchResult.Changed)
            assertTrue(second.rateLimit(a.record.physicalId, true) is RouteDispatchResult.Existing)
            assertTrue(second.rateLimit(a.record.physicalId, false) is RouteDispatchResult.Denied)
            val sharedState = second.snapshot().buckets.single { it.bucketKey == shared }
            assertTrue(sharedState.blocked)
            assertEquals(2L, sharedState.remainingUnits)
            assertTrue(second.reserve(spec("alias", routeB, shared, sharedState.balanceRevision)) is RouteReserveResult.Denied)
            val c = second.reserve(spec("c429", routeC, independent)) as RouteReserveResult.Granted
            assertTrue((second.markMayHaveSent(c.permit) as RouteDispatchResult.Changed).dispatchAuthorized)
            assertTrue(first.rateLimit(c.record.physicalId, false) is RouteDispatchResult.Changed)
            val independentState = first.snapshot().buckets.single { it.bucketKey == independent }
            assertFalse(independentState.blocked)
            assertTrue(first.reserve(spec("same-route", routeC, independent, independentState.balanceRevision)) is RouteReserveResult.Denied)
            val d = first.reserve(spec("other-route", routeD, independent, independentState.balanceRevision)) as RouteReserveResult.Granted
            assertTrue(first.abortBeforeSend(d.record.physicalId) is RouteDispatchResult.Changed)
            assertTrue(first.setFixtureEnabled(1L, false))
            assertTrue(second.settle(receipt(a.record, 1L)) is RouteDispatchResult.Changed)
            assertTrue(first.settle(receipt(a.record, 1L)) is RouteDispatchResult.Existing)
            assertTrue(first.settle(receipt(a.record, 0L)) is RouteDispatchResult.Denied)
            val end = first.snapshot()
            assertEquals(2L, end.buckets.single { it.bucketKey == shared }.remainingUnits)
            assertTrue(end.buckets.single { it.bucketKey == shared }.blocked)
            assertEquals("PENDING_RECONCILIATION", end.attempts.single { it.physicalId == c.record.physicalId }.state)
        }
    }
}
