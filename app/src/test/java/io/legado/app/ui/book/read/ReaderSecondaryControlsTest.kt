package io.legado.app.ui.book.read

import io.legado.app.ui.book.audio.audioPopupSpeed
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSecondaryControlsTest {
    @Test fun emptySearchIsNotNavigable() { assertEquals(-1,clampSearchMenuIndex(0,0)); assertEquals(-1,clampSearchMenuIndex(0,-1)) }
    @Test fun searchNavigationClampsBothEnds() { assertEquals(0,clampSearchMenuIndex(-1,3)); assertEquals(2,clampSearchMenuIndex(3,3)); assertEquals(1,clampSearchMenuIndex(1,3)) }
    @Test fun mangaUsesCountMinusOneAndHandlesEmpty() { assertEquals(0,clampMangaMenuPage(7,0));assertEquals(0,clampMangaMenuPage(5,Int.MIN_VALUE));assertEquals(2,clampMangaMenuPage(3,3));assertEquals(0,clampMangaMenuPage(-1,3)) }
    @Test fun audioRetainsTenthRoundingAndSafeBounds() { assertEquals(.5f,audioPopupSpeed(0),.001f); assertEquals(1.2f,audioPopupSpeed(115),.001f);assertEquals(1.1f,audioPopupSpeed(114),.001f); assertEquals(3f,audioPopupSpeed(310),.001f) }
}
