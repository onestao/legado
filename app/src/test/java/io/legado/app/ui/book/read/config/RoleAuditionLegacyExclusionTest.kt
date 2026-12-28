package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Context
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Actual legacy singleton admission versus role reservation, synthetic IO only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class RoleAuditionLegacyExclusionTest {
    private val src = HttpTTS(id = 9134L, name = "fixture", url = "https://preview.invalid")
    private val route = SpeechRoute(SpeechRoute.ENGINE_HTTP, src.id.toString())
    @Before fun setup() { TtsEngineMetadataStore.resetForTest(TtsEngineMetadataStore.InMemoryStorage()) }
    @After fun cleanup() { VoiceSamplePlayer.resetForTest() }

    @Test fun roleReservationRejectsLegacyBeforePauseOrFetch() = runBlocking {
        var paused = 0
        var fetched = 0
        VoiceSamplePlayer.configureForTest(
            httpSourceLookup = { src },
            pauseReadAloud = { paused++; null },
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(httpTts: HttpTTS, route: SpeechRoute, speakText: String,
                    speakSpeed: Int, targetFile: File, maxBytes: Int) { fetched++ }
            }
        )
        val ticket = Any()
        assertTrue(VoiceSamplePlayer.reserveRoleAudition(ticket))
        try {
            val error = runCatching { VoiceSamplePlayer.play(RuntimeEnvironment.getApplication(), route) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals(0, paused)
            assertEquals(0, fetched)
        } finally { VoiceSamplePlayer.releaseRoleAudition(ticket) }
    }

    @Test fun legacySetupFailureCannotLeakReservationOrPauseToken() = runBlocking {
        val ctx = object : android.content.ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = error("synthetic cache directory unavailable")
        }
        var resumes = 0
        VoiceSamplePlayer.configureForTest(pauseReadAloud = { 93L }, resumeReadAloud = { if (it == 93L) resumes++ })
        assertTrue(runCatching { VoiceSamplePlayer.play(ctx, route) }.isFailure)
        assertEquals(1, resumes)
        val ticket = Any()
        assertTrue(VoiceSamplePlayer.reserveRoleAudition(ticket))
        VoiceSamplePlayer.releaseRoleAudition(ticket)
    }

    @Test fun roleCannotStartDuringCancelledLegacyPhysicalCleanup() = runBlocking {
        val playing = CompletableDeferred<Unit>()
        val cleanupEntered = CompletableDeferred<Unit>()
        val allowCleanup = CompletableDeferred<Unit>()
        val ticket = Any()
        VoiceSamplePlayer.configureForTest(
            httpSourceLookup = { src },
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(httpTts: HttpTTS, route: SpeechRoute, speakText: String,
                    speakSpeed: Int, targetFile: File, maxBytes: Int) { targetFile.writeBytes(byteArrayOf(1)) }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(context: Context, file: File, playbackSpeed: Float, onPlaying: () -> Unit) {
                    playing.complete(Unit)
                    try { awaitCancellation() } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.complete(Unit)
                            allowCleanup.await()
                        }
                    }
                }
            }
        )
        val legacy = launch { VoiceSamplePlayer.play(RuntimeEnvironment.getApplication(), route) }
        try {
            withTimeout(5_000L) { playing.await() }
            assertFalse(VoiceSamplePlayer.reserveRoleAudition(ticket))
            VoiceSamplePlayer.stopCurrent()
            withTimeout(5_000L) { cleanupEntered.await() }
            // activeJob is now null, but actual old backend has not released yet.
            assertFalse(VoiceSamplePlayer.reserveRoleAudition(ticket))
            allowCleanup.complete(Unit)
            legacy.join()
            assertTrue(VoiceSamplePlayer.reserveRoleAudition(ticket))
        } finally {
            allowCleanup.complete(Unit)
            legacy.cancelAndJoin()
            VoiceSamplePlayer.releaseRoleAudition(ticket)
        }
    }
}
