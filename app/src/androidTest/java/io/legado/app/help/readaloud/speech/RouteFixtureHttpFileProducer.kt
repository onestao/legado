package io.legado.app.help.readaloud.speech

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal enum class RouteFixtureHttpFileStatus {
    CACHE_HIT, SETTLED, RESERVE_EXISTING, RESERVE_DENIED, DISPATCH_DENIED
}

internal data class RouteFixtureHttpFileResult(
    val status: RouteFixtureHttpFileStatus,
    val bytes: Int = 0,
    val sha256: String? = null
)

/**
 * Disposable AndroidTest-only FILE adapter. No registration as real HTTP TTS,
 * no provider identifier/credentials/URL input, no paid or user material.
 * The real legacy FILE stream-copy primitive is shared; the synthetic one-shot
 * transport and durable authority are deliberately not wired to normal playback.
 */
internal object RouteFixtureHttpFileProducer {
    const val CACHE_DIRECTORY = "route-execution-fixture-cache"
    private val hex = Regex("[a-f0-9]{64}")

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun requireExactOwner(context: Context, authority: RouteFixtureAuthority) {
        HttpTtsSingleRequestExecutor.requireFixtureLoopbackOwner(context, authority)
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("route_execution_owner") == authority.ownerToken &&
            args.getString("route_execution_fingerprint") == authority.fingerprint)
    }

    private fun requireOwnedOffline(context: Context, authority: RouteFixtureAuthority) {
        requireExactOwner(context, authority)
        // Checked shell stdin, not shell interpolation of private values.
        val pipes = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommandRw("/system/bin/sh")
        val task = FutureTask(Callable {
            val script = "set -eu\n" +
                "a=\$(settings get global airplane_mode_on)\n" +
                "r4=\$(ip -4 route show default)\n" +
                "r6=\$(ip -6 route show default)\n" +
                "test \"\$a\" = 1\ntest -z \"\$r4\"\ntest -z \"\$r6\"\n" +
                "printf 'FIXTURE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {
                it.write(script.toByteArray(Charsets.UTF_8))
            }
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {
                val data = ByteArray(64)
                var offset = 0
                while (offset < data.size) {
                    val count = it.read(data, offset, data.size - offset)
                    if (count < 0) break
                    if (count > 0) offset += count
                }
                offset < data.size && String(data, 0, offset, Charsets.UTF_8) == "FIXTURE_OK\n"
            }
        })
        try {
            Thread(task, "route-file-offline").apply { isDaemon = true; start() }
            check(task.get(12, TimeUnit.SECONDS)) { "Fixture network not offline" }
        } finally {
            task.cancel(true)
            pipes.forEach { runCatching { it.close() } }
        }
        requireExactOwner(context, authority)
    }

    suspend fun write(
        context: Context,
        authority: RouteFixtureAuthority,
        repository: RouteExecutionRepository,
        spec: RouteDispatchSpec,
        receiptId: String,
        port: Int,
        expectedBytes: Int,
        expectedSha256: String
    ): RouteFixtureHttpFileResult {
        require(spec.familyKey.matches(hex) && spec.requestId.matches(hex) &&
            spec.physicalId.matches(hex) && spec.routeKey.matches(hex) &&
            spec.bucketKey.matches(hex) && receiptId.matches(hex) && expectedSha256.matches(hex))
        require(spec.generation >= 0L && spec.configRevision >= 0L &&
            spec.units == 1L && !spec.explicitRetry)
        require(port in 1024..65535 && expectedBytes in 44..2_000_000)
        currentCoroutineContext().ensureActive()
        requireOwnedOffline(context, authority)
        val cacheRoot = context.cacheDir.canonicalFile
        val scoped = File(cacheRoot, CACHE_DIRECTORY)
        check(scoped.canonicalFile == scoped.absoluteFile &&
            (!scoped.exists() || scoped.isDirectory))
        // Cache identity deliberately excludes physical attempt/balance
        // revision: one exact completed audio key is a hit with zero dispatch.
        val cacheKey = sha(listOf(authority.ownerToken, spec.familyKey,
            spec.generation.toString(), spec.requestId, spec.routeKey,
            spec.configRevision.toString(), expectedBytes.toString(), expectedSha256)
            .joinToString("\n").toByteArray(Charsets.US_ASCII))
        val target = File(scoped, "$cacheKey.wav")
        check(target.canonicalFile == target.absoluteFile)
        fun checkOwnedPath() {
            check(scoped.canonicalFile == scoped.absoluteFile &&
                target.canonicalFile == target.absoluteFile &&
                (!scoped.exists() || scoped.isDirectory))
        }
        fun mayCleanOwnedTemp(): Boolean = runCatching {
            requireExactOwner(context, authority)
            checkOwnedPath()
            true
        }.getOrDefault(false)
        fun requireOwnedPathOffline() {
            requireOwnedOffline(context, authority)
            checkOwnedPath()
        }
        var ownedAttempt = false
        var durableMarkAttempted = false
        var settled = false
        var cleanupAttempted = false
        var knownDispatchDenied = false
        var withheld: RouteFixtureHttpFileStatus? = null

        suspend fun retainOrAbort(primary: Throwable?) {
            if (!ownedAttempt || settled || cleanupAttempted) return
            cleanupAttempted = true
            // A marker changed to another owner: keep durable hold and do
            // not mutate/delete a foreign owner's fixture.
            if (!runCatching { requireExactOwner(context, authority); true }.getOrDefault(false)) return
            try {
                withContext(NonCancellable) {
                    // Only an owned reservation before any durable send mark
                    // can be released as provably unsent. If committing that
                    // mark is uncertain, retain conservatively.
                    if (!durableMarkAttempted || knownDispatchDenied) {
                        // Repo accepts this only for a still NOT_SENT exact row;
                        // an ambiguous/committed mark cannot be refunded here.
                        val aborted = repository.abortBeforeSend(spec.physicalId)
                        if (knownDispatchDenied && aborted !is RouteDispatchResult.Changed) {
                            repository.markUncertain(spec.physicalId)
                        }
                    } else {
                        repository.markUncertain(spec.physicalId)
                    }
                }
            } catch (_: Throwable) {
                if (primary != null) primary.addSuppressed(IOException("Fixture attempt cleanup unavailable"))
                else throw IOException("Fixture attempt cleanup unavailable")
            }
        }

        try {
            val complete = AtomicSpeakCache.writeStreamGuarded(target,
                beforePromote = { requireOwnedPathOffline() },
                mayDeleteOwnedTemp = { mayCleanOwnedTemp() }) {
                requireOwnedPathOffline()
                when (val reservation = repository.reserve(spec)) {
                    is RouteReserveResult.Existing -> {
                        withheld = RouteFixtureHttpFileStatus.RESERVE_EXISTING
                        return@writeStreamGuarded null
                    }
                    is RouteReserveResult.Denied -> {
                        withheld = RouteFixtureHttpFileStatus.RESERVE_DENIED
                        return@writeStreamGuarded null
                    }
                    is RouteReserveResult.Granted -> {
                        ownedAttempt = true
                        requireOwnedPathOffline()
                        currentCoroutineContext().ensureActive()
                        durableMarkAttempted = true
                        val sent = repository.markMayHaveSent(reservation.permit)
                        if (sent !is RouteDispatchResult.Changed || !sent.dispatchAuthorized) {
                            knownDispatchDenied = true
                            withheld = RouteFixtureHttpFileStatus.DISPATCH_DENIED
                            return@writeStreamGuarded null
                        }
                    }
                }
                // This path is reachable only from the exact cache-miss
                // producer after a one-time durable mark committed.
                currentCoroutineContext().ensureActive()
                requireOwnedPathOffline()
                val bytes = HttpTtsSingleRequestExecutor.executeFixtureLoopbackSingle(
                    context, authority, port, expectedBytes, expectedSha256
                )
                requireOwnedPathOffline()
                ByteArrayInputStream(bytes)
            }
            if (!complete) {
                val denied = withheld
                if (denied != null) {
                    retainOrAbort(null)
                    requireOwnedPathOffline()
                    return RouteFixtureHttpFileResult(denied)
                }
                throw IOException("Synthetic FILE write did not complete")
            }
            requireOwnedPathOffline()
            check(target.isFile && target.canonicalFile == target.absoluteFile &&
                target.length() == expectedBytes.toLong()) { "Synthetic FILE key length mismatch" }
            val actual = sha(target.readBytes())
            check(actual == expectedSha256) { "Synthetic FILE key digest mismatch" }
            requireOwnedPathOffline()
            if (!ownedAttempt) {
                // No reserve, mark, request or settlement occurs on an exact hit.
                return RouteFixtureHttpFileResult(RouteFixtureHttpFileStatus.CACHE_HIT, expectedBytes, actual)
            }
            check(durableMarkAttempted && withheld == null)
            val result = repository.settle(RouteFixtureReceipt(
                receiptId = receiptId,
                physicalId = spec.physicalId,
                requestId = spec.requestId,
                routeKey = spec.routeKey,
                bucketKey = spec.bucketKey,
                configRevision = spec.configRevision,
                termsRevision = spec.termsRevision,
                actualUnits = 1L,
                kind = RouteReceiptKind.VERIFIED_USAGE
            ))
            check(result is RouteDispatchResult.Changed &&
                result.record.state == "VERIFIED_TERMINAL") { "Synthetic FILE settlement unavailable" }
            settled = true
            requireOwnedPathOffline()
            return RouteFixtureHttpFileResult(RouteFixtureHttpFileStatus.SETTLED, expectedBytes, actual)
        } catch (failure: Throwable) {
            retainOrAbort(failure)
            throw failure
        }
    }
}
