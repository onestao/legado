package io.legado.app.ui.main.foreground

import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundMaterialOwnershipTest {
    @Test fun declarationAndDuplicateFalseDoNotMutateIncumbent() {
        var incumbent = "native"
        var suppressions = 0
        val owner = ForegroundMaterialOwnership(
            capture = { incumbent },
            suppress = { suppressions++; incumbent = "none" },
            restore = { incumbent = it },
        )
        owner.setOwned(false)
        owner.setOwned(false)
        assertEquals(0, suppressions)
        assertEquals("native", incumbent)
    }

    @Test fun actualAdoptionSuppressesOnceAndRestoresExactPriorSurface() {
        var incumbent = "native-day"
        var suppressions = 0
        var restores = 0
        val owner = ForegroundMaterialOwnership(
            capture = { incumbent },
            suppress = { suppressions++; incumbent = "none" },
            restore = { restores++; incumbent = it },
        )
        owner.setOwned(true)
        owner.setOwned(true)
        assertEquals("none", incumbent)
        assertEquals(1, suppressions)
        owner.setOwned(false)
        owner.setOwned(false)
        assertEquals("native-day", incumbent)
        assertEquals(1, restores)
        incumbent = "native-night"
        owner.setOwned(true)
        owner.setOwned(false)
        assertEquals("native-night", incumbent)
        assertEquals(2, restores)
    }
}
