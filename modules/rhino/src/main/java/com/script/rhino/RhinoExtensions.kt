package com.script.rhino

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.mozilla.javascript.Context
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

val rhinoContext: RhinoContext
    get() = Context.getCurrentContext() as RhinoContext

val rhinoContextOrNull: RhinoContext?
    get() = Context.getCurrentContext() as? RhinoContext

@Suppress("LEAKED_IN_PLACE_LAMBDA", "WRONG_INVOCATION_KIND")
@OptIn(ExperimentalContracts::class)
inline fun <T> suspendContinuation(crossinline block: suspend CoroutineScope.() -> T): T {
    contract {
        callsInPlace(block, InvocationKind.EXACTLY_ONCE)
    }
    val cx = Context.enter()
    try {
        val pending = cx.captureContinuation()
        pending.applicationState = suspend {
            supervisorScope {
                block()
            }
        }
        throw pending
    } catch (e: IllegalStateException) {
        return runBlocking { block() }
    } finally {
        Context.exit()
    }
}

inline fun <T> runScriptWithContext(context: CoroutineContext, block: () -> T): T {
    // An already-active plain Rhino Context belongs to another entry/factory. Do not
    // replace it or increment its enter count before rejecting the incompatible scope.
    val active = Context.getCurrentContext()
    check(active == null || active is RhinoContext) { "Incompatible active Rhino context" }
    // App startup registers wrappers asynchronously. Initialize the actual engine's
    // global factory before the first enter, even when the coroutine is first to use JS.
    RhinoScriptEngine
    val entered = Context.enter()
    try {
        check(entered is RhinoContext) { "Rhino context factory did not provide RhinoContext" }
        val previousCoroutineContext = entered.coroutineContext
        entered.coroutineContext = context.minusKey(ContinuationInterceptor)
        try {
            return block()
        } finally {
            entered.coroutineContext = previousCoroutineContext
        }
    } finally {
        Context.exit()
    }
}

suspend inline fun <T> runScriptWithContext(block: () -> T): T =
    runScriptWithContext(currentCoroutineContext(), block)
