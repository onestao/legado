package io.legado.app.ui.widget

import androidx.compose.ui.unit.IntSize
import io.legado.app.R
import org.junit.Assert.*
import org.junit.Test

class MainTopBarGlyphPolicyTest {
    @Test fun stockLoginUsesTheActualUnselectedSelectorVector() {
        assertEquals(R.drawable.ic_bottom_person_e, mainTopBarComposeGlyphRes(R.drawable.ic_bottom_person))
        for (icon in listOf(R.drawable.ic_more_vert, R.drawable.ic_search, R.drawable.ic_sort,
            R.drawable.ic_star, R.drawable.ic_refresh_black_24dp, R.drawable.ic_expand_more,
            R.drawable.ic_arrow_drop_down)) {
            assertEquals(icon, mainTopBarComposeGlyphRes(icon))
        }
    }

    @Test fun originalNativePaddingDefinesTheExactArtworkPixelExtent() {
        assertEquals(IntSize(18,18), mainTopBarArtworkExtent(34,34,8,8,8,8))
        assertEquals(IntSize(20,20), mainTopBarArtworkExtent(36,36,8,8,8,8))
        assertEquals(IntSize(17,17), mainTopBarArtworkExtent(17,17,0,0,0,0))
        assertEquals(IntSize(18,18), mainTopBarArtworkExtent(18,18,0,0,0,0))
        assertEquals(IntSize(39,40), mainTopBarArtworkExtent(73,75,17,17,17,18))
        assertEquals(IntSize(0,0), mainTopBarArtworkExtent(4,3,4,3,4,3))
    }
}
