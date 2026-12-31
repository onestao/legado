package io.legado.app.ui.book.read

import io.legado.app.R
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.menuicon.MenuIconScale
import io.legado.app.ui.widget.compose.menuicon.menuIconTargetPixels
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuIconPolicyTest {
    @Test fun legacyDayNightCustomOverrideAndFallbackOrder() {
        val night=ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.NIGHT_THEME)
            .copy(iconPath="/day.svg",nightIconPath="/night.png")
        assertEquals("/day.svg",readerMenuIconPath(night,"/unused.png",false))
        assertEquals("/night.png",readerMenuIconPath(night,"/unused.png",true))
        assertEquals("/day.svg",readerMenuIconPath(night.copy(nightIconPath=""),null,true))
        val stock=ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SEARCH)
        assertNull(readerMenuIconPath(stock,"/unused.png",true))
        assertEquals("/explicit.svg",readerMenuIconPath(stock.copy(iconPath="/explicit.svg",nightIconPath="/ignored.png"),null,true))
        val custom=ReadMenuButtonConfig.ButtonRef(type=ReadMenuButtonConfig.TYPE_CUSTOM,id="1",iconPath="/explicit.png")
        assertEquals("/explicit.png",readerMenuIconPath(custom,"/metadata.svg",false))
        assertEquals("/metadata.svg",readerMenuIconPath(custom.copy(iconPath=" "),"/metadata.svg",true))
        assertNull(readerMenuIconPath(custom.copy(iconPath="")," ",true))
    }

    @Test fun editedSamePathRequestCannotReusePreviousUiReceipt() {
        val previous=ReaderMenuIconRequest("/same.png",10)
        assertNotEquals(previous,ReaderMenuIconRequest("/same.png",11))
        assertNotEquals(previous,ReaderMenuIconRequest("/other.png",10))
        assertEquals(previous,ReaderMenuIconRequest("/same.png",10))
    }

    @Test fun actualUncheckedSelectorVectorsArePreserved() {
        assertEquals(R.drawable.ic_bottom_ai_e,readerMenuComposeFallbackRes(R.drawable.ic_bottom_ai))
        assertEquals(R.drawable.ic_bottom_person_e,readerMenuComposeFallbackRes(R.drawable.ic_bottom_person))
        assertEquals(R.drawable.ic_search,readerMenuComposeFallbackRes(R.drawable.ic_search))
    }

    @Test fun actualSharedDecodePolicyAndExtentsReplaceTheRetiredSampler() {
        // Wide/invalid raster decode bounds are exercised by ReaderMenuComposeIconDecodeTest.
        for (density in listOf(1f, 3f, 4.5f)) {
            val actionPx = menuIconTargetPixels(22.dp, 22.dp, density)
            val previewPx = menuIconTargetPixels(74.dp, 102.dp, density)
            assertEquals((22 * density).toInt(), actionPx.width)
            assertEquals(actionPx.width, actionPx.height)
            assertEquals((74 * density).toInt(), previewPx.width)
            assertEquals((102 * density).toInt(), previewPx.height)
            assertTrue(previewPx.height > actionPx.height)
        }
        assertFalse(MenuIconScale.Inside.decodeFills)
        assertFalse(MenuIconScale.Inside.decodeExact)
        assertTrue(MenuIconScale.Crop.decodeFills)
        assertTrue(MenuIconScale.Crop.decodeExact)
        assertTrue(runCatching { menuIconTargetPixels(22.dp, 22.dp, 0f) }.isFailure)
        assertTrue(runCatching { menuIconTargetPixels(74.dp, 102.dp, 100f) }.isFailure)
    }
}
