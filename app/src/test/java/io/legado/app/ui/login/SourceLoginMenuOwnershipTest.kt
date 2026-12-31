package io.legado.app.ui.login

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceLoginMenuOwnershipTest {

    @Test fun onlyReadyExactFormOwnerCanDispatch() {
        val owner = Any()
        assertTrue(sourceLoginHeaderCanDispatch(true, owner, owner))
        assertFalse(sourceLoginHeaderCanDispatch(false, owner, owner))
        assertFalse(sourceLoginHeaderCanDispatch(true, owner, null))
    }

    @Test fun equalButDifferentSourceCannotDispatchOldForm() {
        val old = listOf("synthetic")
        val replacement = listOf("synthetic")
        assertTrue(old == replacement)
        assertFalse(sourceLoginHeaderCanDispatch(true, old, replacement))
    }

}
