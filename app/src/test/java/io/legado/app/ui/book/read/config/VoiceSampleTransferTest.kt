package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Context
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** Regression for the actual shared preview singleton; fake local IO only, no network/audio playback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class VoiceSampleTransferTest {
    @Before fun setup() { TtsEngineMetadataStore.resetForTest(TtsEngineMetadataStore.InMemoryStorage()) }
    @After fun cleanup() { VoiceSamplePlayer.resetForTest() }

    @Test fun rapidTransferNeverPlaysLateAOrResumesFormalReadingBetweenPreviews() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val a = HttpTTS(id = 9011L, name = "A", url = "https://a.invalid")
        val b = HttpTTS(id = 9012L, name = "B", url = "https://b.invalid")
        val aStarted = CompletableDeferred<Unit>()
        val bStarted = CompletableDeferred<Unit>()
        val aGate = CompletableDeferred<Unit>()
        val bGate = CompletableDeferred<Unit>()
        val paused = AtomicInteger()
        val resumed = AtomicInteger()
        val played = Collections.synchronizedList(mutableListOf<Int>())
        VoiceSamplePlayer.configureForTest(
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(httpTts: HttpTTS, route: SpeechRoute, speakText: String,
                                                 speakSpeed: Int, targetFile: File, maxBytes: Int) {
                    if (httpTts.id == a.id) {
                        aStarted.complete(Unit)
                        // Model a provider/transport that finishes late despite cancellation.
                        withContext(NonCancellable) { aGate.await(); targetFile.writeBytes(byteArrayOf(1)) }
                    } else {
                        bStarted.complete(Unit)
                        bGate.await()
                        targetFile.writeBytes(byteArrayOf(2))
                    }
                }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(context: Context, file: File, playbackSpeed: Float, onPlaying: () -> Unit) {
                    played.add(file.readBytes().single().toInt())
                    onPlaying()
                }
            },
            httpSourceLookup = { id -> if (id == a.id) a else if (id == b.id) b else null },
            pauseReadAloud = { paused.incrementAndGet(); 73L },
            resumeReadAloud = { token -> if (token == 73L) resumed.incrementAndGet() }
        )
        fun route(src: HttpTTS) = SpeechRoute(SpeechRoute.ENGINE_HTTP, src.id.toString())
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            try { VoiceSamplePlayer.play(context, route(a)) } catch (_: CancellationException) {}
        }
        aStarted.await()
        val second = launch(start = CoroutineStart.UNDISPATCHED) { VoiceSamplePlayer.play(context, route(b)) }
        try {
            bStarted.await()
            assertEquals(1, paused.get())
            assertEquals(0, resumed.get())
            aGate.complete(Unit)
            first.join()
            assertTrue("Late A must never start playback", played.isEmpty())
            assertEquals("A cannot resume formal reading during B", 0, resumed.get())
            bGate.complete(Unit)
            second.join()
            assertEquals(listOf(2), played.toList())
            assertEquals(1, paused.get())
            assertEquals(1, resumed.get())
        } finally {
            aGate.complete(Unit); bGate.complete(Unit)
            first.cancel(); second.cancel()
        }
    }
}
