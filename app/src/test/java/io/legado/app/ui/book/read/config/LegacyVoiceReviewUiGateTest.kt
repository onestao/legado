package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test

class LegacyVoiceReviewUiGateTest {
    @Test fun retainedDismissCannotClearReplacement() {
        val gate = LegacyVoiceReviewUiGate<Any>()
        val old = Any(); assertTrue(gate.publish(gate.begin()!!, old))
        assertTrue(gate.consume(old))
        val next = Any(); assertTrue(gate.publish(gate.begin()!!, next))
        assertFalse(gate.isCurrent(old)); assertFalse(gate.consume(old))
        assertTrue(gate.isCurrent(next))
    }
    @Test fun confirmationClaimsOnlyOnce() {
        val gate = LegacyVoiceReviewUiGate<Any>()
        val receipt = Any(); assertTrue(gate.publish(gate.begin()!!, receipt))
        assertNull(gate.begin()); assertTrue(gate.consume(receipt))
        assertFalse(gate.consume(receipt)); assertFalse(gate.isCurrent(receipt))
    }
    @Test fun closedOwnerCannotPublishOrConfirmAndNewOwnerIsIndependent() {
        val old = LegacyVoiceReviewUiGate<Any>(); val request = old.begin()!!
        old.close(); val late = Any(); assertFalse(old.publish(request, late)); assertNull(old.begin())
        val replacement = LegacyVoiceReviewUiGate<Any>(); val value = Any()
        assertTrue(replacement.publish(replacement.begin()!!, value)); assertFalse(old.consume(value))
        assertTrue(replacement.isCurrent(value)); replacement.close(); assertFalse(replacement.consume(value))
    }
    @Test fun failedOldRequestCannotClearNewRequest() {
        val gate = LegacyVoiceReviewUiGate<Any>(); val failed = gate.begin()!!
        assertNull(gate.begin()); gate.failed(failed)
        val current = gate.begin()!!; gate.failed(failed)
        assertFalse(gate.publish(failed, Any())); assertTrue(gate.publish(current, Any()))
    }
    @Test fun structurallyEqualReceiptDoesNotOwnCurrent() {
        val gate = LegacyVoiceReviewUiGate<String>()
        val stored = String(charArrayOf('x')); val copied = String(charArrayOf('x'))
        assertEquals(stored, copied); assertNotSame(stored, copied)
        assertTrue(gate.publish(gate.begin()!!, stored)); assertFalse(gate.consume(copied)); assertTrue(gate.consume(stored))
    }
}
