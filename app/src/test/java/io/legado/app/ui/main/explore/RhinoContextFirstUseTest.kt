package io.legado.app.ui.main.explore

import com.script.rhino.RhinoContext
import com.script.rhino.RhinoScriptEngine
import com.script.rhino.runScriptWithContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

/** Standalone genuine factory regression. Run this method in a fresh JVM for cold first-use;
 * actual Discovery tests exercise the same path in their fresh Application fixture. */
class RhinoContextFirstUseTest {
    @Test fun suspendFirstUseNestedContextsAndCancellation() {
        assertNull(Context.getCurrentContext())
        runBlocking {
            withContext(Dispatchers.IO) {
                val worker=Thread.currentThread()
                val expected = currentCoroutineContext().minusKey(ContinuationInterceptor)
                val calls = hashMapOf<String,String>()
                // No access to RhinoScriptEngine or App.initRhino before this first suspend wrapper.
                runScriptWithContext {
                    val outer = Context.getCurrentContext() as RhinoContext
                    assertSame(worker,Thread.currentThread())
                    assertSame(expected[kotlinx.coroutines.Job], outer.coroutineContext?.get(kotlinx.coroutines.Job))
                    RhinoScriptEngine.eval("infoMap.put('calls', String(Number(infoMap.get('calls') || 0) + 1));") {
                        put("infoMap",calls)
                    }
                    assertEquals("1",calls["calls"])
                    runScriptWithContext(EmptyCoroutineContext) {
                        assertSame(outer,Context.getCurrentContext())
                        assertEquals(EmptyCoroutineContext,outer.coroutineContext)
                    }
                    assertSame(expected[kotlinx.coroutines.Job],outer.coroutineContext?.get(kotlinx.coroutines.Job))
                    assertThrows(CancellationException::class.java) {
                        runScriptWithContext(EmptyCoroutineContext) { throw CancellationException("fixture cancel") }
                    }
                    assertSame(outer,Context.getCurrentContext())
                    assertSame(expected[kotlinx.coroutines.Job],outer.coroutineContext?.get(kotlinx.coroutines.Job))
                }
                assertNull(Context.getCurrentContext())
                try {
                    runScriptWithContext { throw CancellationException("fixture suspend cancel") }
                    fail("Cancellation must propagate")
                } catch (_: CancellationException) { }
                assertNull(Context.getCurrentContext())
                assertSame(worker,Thread.currentThread())
            }
        }
        // The explicit-context overload remains genuine and balances its entry.
        runScriptWithContext(EmptyCoroutineContext) {
            assertTrue(Context.getCurrentContext() is RhinoContext)
        }
        assertNull(Context.getCurrentContext())
        assertTrue(ContextFactory.hasExplicitGlobal())
        // Actual cancelled Job must propagate through the genuine script engine, not
        // execute the body or leave an entered context behind.
        val cancelled=Job().apply { cancel() }
        val untouched=hashMapOf<String,String>()
        assertThrows(CancellationException::class.java) {
            runScriptWithContext(cancelled) {
                RhinoScriptEngine.eval("infoMap.put('bad', '1');") { put("infoMap",untouched) }
            }
        }
        assertTrue(untouched.isEmpty())
        assertNull(Context.getCurrentContext())
        val appFactory=ContextFactory.getGlobal()
        // Different library's active plain context is not ours to replace, run, or exit.
        val plain = ContextFactory().enterContext()
        try {
            assertFalse(plain is RhinoContext)
            assertThrows(IllegalStateException::class.java) {
                runScriptWithContext(EmptyCoroutineContext) { fail("Must not run with foreign plain context") }
            }
            assertSame(plain,Context.getCurrentContext())
            runBlocking {
                try {
                    runScriptWithContext { fail("Must not run with foreign plain context") }
                    fail("Expected explicit foreign-context rejection")
                } catch (_: IllegalStateException) { }
                assertSame(plain,Context.getCurrentContext())
            }
        } finally { Context.exit() }
        assertNull(Context.getCurrentContext())
        assertSame(appFactory,ContextFactory.getGlobal())
    }
}
