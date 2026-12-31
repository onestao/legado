package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.*
import java.lang.reflect.InvocationTargetException
import org.junit.Assert.*
import org.junit.Test

/** Executes the actual private byte-retry boundary with a synthetic provider; no Android,
 * network, credentials, playback, or provider library. Reflection keeps the boundary private. */
class HostProviderAttemptBoundaryTest {
    private val request = TtsSynthesisRequest("fixture", "engine", "tone", text = "synthetic")
    private fun provider(block: () -> TtsAudioData) = object : TtsEngineProvider {
        override val descriptor = TtsEngineDescriptor("engine", "Fixture")
        override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal) = block()
    }
    private fun execute(provider: TtsEngineProvider, signal: TtsCancellationSignal, max: Int,
        preflight: () -> Unit = {}, attempt: (() -> Unit)? = null): TtsAudioData {
        val method = TtsPluginManager::class.java.getDeclaredMethod("executeWithRetry",
            TtsEngineProvider::class.java, TtsSynthesisRequest::class.java, TtsCancellationSignal::class.java,
            Int::class.javaPrimitiveType, Function0::class.java, Function0::class.java)
        method.isAccessible = true
        return try { method.invoke(TtsPluginManager, provider, request, signal, max, preflight, attempt) as TtsAudioData }
        catch (e: InvocationTargetException) { throw e.targetException }
    }
    private fun output(): TtsAudioData = TtsAudioData.Encoded("audio/wav", byteArrayOf(1))
    @Test fun maxOneDoesNotRetryProviderEvenOnRetryableFailure() {
        var calls = 0
        var marks = 0
        val p = provider { calls++; throw TtsPluginException("synthetic", retryable = true) }
        try { execute(p, TtsCancellationSignal(), 1, attempt = { marks++ }); fail("expected failure") }
        catch (_: TtsPluginException) {}
        assertEquals(1, calls)
        assertEquals(1, marks)
    }
    @Test fun callbackIsNotPostSuccessGuardAndReceivesOneDispatch() {
        val events = mutableListOf<String>()
        val p = provider { events.add("dispatch"); output() }
        execute(p,TtsCancellationSignal(),1,preflight={ events.add("guard") },attempt={ events.add("attempt") })
        assertEquals(listOf("guard","attempt","dispatch","guard"),events)
    }
    @Test fun rejectedPreflightAndCancelledSignalNeverMarkOrDispatch() {
        var calls = 0
        var marks = 0
        val p = provider { calls++; output() }
        try { execute(p,TtsCancellationSignal(),1,preflight={ throw TtsPluginCancelledException() },attempt={ marks++ }); fail() }
        catch (_: TtsPluginCancelledException) {}
        val signal = TtsCancellationSignal().apply { cancel() }
        try { execute(p,signal,1,attempt={ marks++ }); fail() } catch (_: TtsPluginCancelledException) {}
        assertEquals(0,calls)
        assertEquals(0,marks)
    }
    @Test fun callbackVetoDoesNotDispatchOrRetryEvenWhenRetryableException() {
        var calls = 0
        var marks = 0
        val p = provider { calls++; output() }
        try {
            execute(p,TtsCancellationSignal(),3,attempt={ marks++; throw TtsPluginException("veto", retryable=true) })
            fail()
        } catch (_: TtsPluginException) {}
        assertEquals(0,calls)
        assertEquals(1,marks)
    }
}
