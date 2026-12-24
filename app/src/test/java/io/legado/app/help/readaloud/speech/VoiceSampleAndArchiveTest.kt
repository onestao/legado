package io.legado.app.help.readaloud.speech

import android.app.Application
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.speech.VoiceSamplePlayerTestSupport.testPreview
import io.legado.app.ui.book.read.config.VoiceSamplePlayer
import io.legado.app.ui.book.read.config.selectPreviewRouteForHttpGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

private object VoiceSamplePlayerTestSupport {
    fun testPreview(name: String = "普通源") = HttpTTS(
        id = 500L,
        name = name,
        url = "https://tts.example.invalid/synth?key=secret-token"
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class VoiceSampleAndArchiveTest {

    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage

    @Before
    fun setUp() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        TtsEngineMetadataStore.resetForTest(storage)
    }

    @After
    fun tearDown() {
        VoiceSamplePlayer.resetForTest()
    }

    @Test
    fun defaultVoiceHttpEnginePreviewsAndRecordsAvailableOnlyAfterPlaybackStarts() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val src = testPreview()
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = src.id.toString(), speakerName = src.name)
        var probeDuringFetch: HttpTtsProbeRecord? = null
        var paused = 0
        var resumed = 0

        VoiceSamplePlayer.configureForTest(
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(
                    httpTts: HttpTTS,
                    route: SpeechRoute,
                    speakText: String,
                    speakSpeed: Int,
                    targetFile: File,
                    maxBytes: Int
                ) {
                    probeDuringFetch = TtsEngineMetadataStore.probeRecordFor(src)
                    targetFile.writeBytes(byteArrayOf(1, 2, 3, 4))
                }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(
                    context: android.content.Context,
                    file: File,
                    playbackSpeed: Float,
                    onPlaying: () -> Unit
                ) {
                    assertTrue(file.exists() && file.length() > 0L)
                    onPlaying()
                }
            },
            httpSourceLookup = { if (it == src.id) src else null },
            pauseReadAloud = {
                paused++
                42L
            },
            resumeReadAloud = { token ->
                if (token == 42L) resumed++
            }
        )

        VoiceSamplePlayer.play(ctx, route)
        assertNull("Must not record AVAILABLE before decoding/playing", probeDuringFetch)
        val rec = TtsEngineMetadataStore.probeRecordFor(src)
        assertNotNull(rec)
        assertEquals(HttpTtsProbeStatus.AVAILABLE, rec!!.status)
        assertEquals(1, paused)
        assertEquals(1, resumed)
    }

    @Test
    fun undecodableAudioAndHttpErrorsClassifyWithoutAutoArchivingOrLeakingSecrets() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val src = testPreview()
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = src.id.toString())

        VoiceSamplePlayer.configureForTest(
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(
                    httpTts: HttpTTS,
                    route: SpeechRoute,
                    speakText: String,
                    speakSpeed: Int,
                    targetFile: File,
                    maxBytes: Int
                ) {
                    targetFile.writeBytes(byteArrayOf(0x00, 0x01))
                }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(
                    context: android.content.Context,
                    file: File,
                    playbackSpeed: Float,
                    onPlaying: () -> Unit
                ) {
                    throw AudioDecodeException("bad audio stream")
                }
            },
            httpSourceLookup = { src }
        )

        assertTrue(runCatching { VoiceSamplePlayer.play(ctx, route) }.isFailure)
        assertEquals(HttpTtsProbeStatus.UNAVAILABLE, TtsEngineMetadataStore.probeRecordFor(src)?.status)
        assertFalse("Must never auto-archive on probe failure", TtsEngineMetadataStore.isHttpArchived(src.id))

        val sanitized = HttpTtsSingleRequestExecutor.sanitizeReason(
            "401 Bearer sk-secret-123 https://api.invalid/tts?apiKey=xyz&token=abc"
        )
        assertFalse(sanitized.contains("sk-secret-123"))
        assertFalse(sanitized.contains("apiKey=xyz"))
        assertFalse(sanitized.contains("token=abc"))
    }

    @Test
    fun cancelledPreviewDoesNotRecordFailureAndRapidSwitchPreventsStaleOverwrite() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val srcA = HttpTTS(id = 601L, name = "A源", url = "https://a.invalid")
        val srcB = HttpTTS(id = 602L, name = "B源", url = "https://b.invalid")
        val aStarted = CompletableDeferred<Unit>()
        val aGate = CompletableDeferred<Unit>()

        VoiceSamplePlayer.configureForTest(
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(
                    httpTts: HttpTTS,
                    route: SpeechRoute,
                    speakText: String,
                    speakSpeed: Int,
                    targetFile: File,
                    maxBytes: Int
                ) {
                    if (httpTts.id == srcA.id) {
                        aStarted.complete(Unit)
                        aGate.await()
                    }
                    targetFile.writeBytes(byteArrayOf(1, 2, 3))
                }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(
                    context: android.content.Context,
                    file: File,
                    playbackSpeed: Float,
                    onPlaying: () -> Unit
                ) {
                    onPlaying()
                }
            },
            httpSourceLookup = { id ->
                when (id) {
                    srcA.id -> srcA
                    srcB.id -> srcB
                    else -> null
                }
            }
        )

        val jobA = launch {
            try {
                VoiceSamplePlayer.play(ctx, SpeechRoute(SpeechRoute.ENGINE_HTTP, srcA.id.toString()))
            } catch (_: CancellationException) {
            }
        }
        aStarted.await()
        // Switch immediately to B
        VoiceSamplePlayer.play(ctx, SpeechRoute(SpeechRoute.ENGINE_HTTP, srcB.id.toString()))
        aGate.complete(Unit)
        jobA.join()

        assertNull("Cancelled preview A must not record failure", TtsEngineMetadataStore.probeRecordFor(srcA))
        assertEquals(HttpTtsProbeStatus.AVAILABLE, TtsEngineMetadataStore.probeRecordFor(srcB)?.status)
    }

    @Test
    fun archiveHidesSourceFromCatalogAndRestoreReturnsToOriginalOrUngrouped() {
        val src = HttpTTS(id = 701L, name = "归档源", url = "https://x.invalid")
        val group = TtsEngineMetadataStore.createHttpGroup("新闻组").getOrThrow()
        TtsEngineMetadataStore.moveHttpSourcesToGroup(listOf(src), group.id) { src }

        TtsEngineMetadataStore.archiveHttpSources(listOf(src), explicitReason = "超时") { src }.getOrThrow()
        assertTrue(TtsEngineMetadataStore.isHttpArchived(src.id))
        assertTrue(SpeechVoiceCatalogRepository.httpGroups(listOf(src), includeArchived = false).isEmpty())
        assertEquals(1, SpeechVoiceCatalogRepository.httpGroups(listOf(src), includeArchived = true).size)

        // Restore while original group still exists -> back to 新闻组.
        val restored1 = TtsEngineMetadataStore.restoreArchivedHttpSource(src.id).getOrThrow()
        assertEquals(group.id, restored1.restoredGroupId)
        assertEquals("新闻组", restored1.restoredGroupName)
        assertEquals(group.id, TtsEngineMetadataStore.httpGroupIdOf(src.id))

        // Archive again, delete original group, restore -> back to ungrouped.
        TtsEngineMetadataStore.archiveHttpSources(listOf(src)) { src }.getOrThrow()
        TtsEngineMetadataStore.deleteHttpGroup(group.id)
        val restored2 = TtsEngineMetadataStore.restoreArchivedHttpSource(src.id).getOrThrow()
        assertNull(restored2.restoredGroupId)
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(src.id))
    }

    @Test
    fun multiVoicePreviewPrefersCurrentValidVoiceOrFallsBackToFirstValid() {
        val group = SpeechVoiceEngineGroup(
            key = "http:88",
            title = "多音色",
            subtitle = "",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "88",
            options = listOf(
                SpeechVoiceOption("k1", SpeechRoute.ENGINE_HTTP, "88", "多音色", "甲", "t1", explicitSpeaker = true),
                SpeechVoiceOption("k2", SpeechRoute.ENGINE_HTTP, "88", "多音色", "乙", "t2", explicitSpeaker = true)
            )
        )
        val current = SpeechRoute(SpeechRoute.ENGINE_HTTP, "88", "乙", "t2")
        assertEquals("t2", selectPreviewRouteForHttpGroup(group, current).toneID)
        assertEquals("t1", selectPreviewRouteForHttpGroup(group, SpeechRoute()).toneID)
    }
}
