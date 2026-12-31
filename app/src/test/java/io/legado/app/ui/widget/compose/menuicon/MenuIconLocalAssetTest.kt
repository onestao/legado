package io.legado.app.ui.widget.compose.menuicon

import coil3.size.Precision
import coil3.size.Scale
import org.junit.Assert.*
import org.junit.Test

class MenuIconLocalAssetTest {
    @Test fun rejectsRemoteUriRelativeAndEmptyPaths() {
        for (path in listOf("", "icon.svg", "https://example.invalid/icon.svg", "file:///tmp/icon.svg", "content://test/icon", "data:image/png;base64,xx", "/tmp/\u0000icon")) {
            try {
                MenuIconLocalAsset(path, "r1")
                fail("non-local path accepted")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals("/not-created/icon.svg", MenuIconLocalAsset("/not-created/icon.svg", "r1").path)
    }

    @Test fun requiresRevisionAndPositiveExactTarget() {
        for (revision in listOf("", " ", "r\u0000")) {
            try { MenuIconLocalAsset("/tmp/a", revision); fail("bad revision") }
            catch (_: IllegalArgumentException) { }
        }
        val asset = MenuIconLocalAsset("/tmp/a", "r1")
        for ((w,h) in listOf(0 to 48, 48 to 0, -1 to 48, 2049 to 48, 48 to 2049)) {
            try { menuIconMemoryKey(asset,w,h); fail("bad target") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun keySeparatesPathRevisionAndBothDimensions() {
        val a = MenuIconLocalAsset("/tmp/a:|x", "r:|1")
        val key = menuIconMemoryKey(a, 36, 48)
        assertEquals(key, menuIconMemoryKey(a.copy(), 36, 48, Scale.FIT))
        assertTrue(key.endsWith("|FIT|EXACT"))
        assertTrue(menuIconMemoryKey(a, 2048, 2048).endsWith("2048x2048|FIT|EXACT"))
        val others = setOf(
            menuIconMemoryKey(a.copy(path="/tmp/b:|x"),36,48),
            menuIconMemoryKey(a.copy(revision="r:|2"),36,48),
            menuIconMemoryKey(a,48,36), menuIconMemoryKey(a,36,49),
            menuIconMemoryKey(a,36,48,Scale.FILL),
            menuIconMemoryKey(a,36,48,Scale.FIT,Precision.INEXACT),
            menuIconMemoryKey(MenuIconLocalAsset("/tmp/a", "x|r:|1"),36,48)
        )
        assertFalse(key in others)
        assertEquals(7,others.size)
        assertTrue(menuIconMemoryKey(a, 36, 48, Scale.FILL).endsWith("|FILL|EXACT"))
        assertTrue(menuIconMemoryKey(a,36,48,Scale.FIT,Precision.INEXACT).endsWith("|FIT|INEXACT"))
    }
}
