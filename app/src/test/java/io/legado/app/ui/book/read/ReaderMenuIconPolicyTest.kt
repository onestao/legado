package io.legado.app.ui.book.read

import io.legado.app.R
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

    @Test fun longestAxisBoundIncludesTallWideAndExtremeInput() {
        assertEquals(1,readerMenuIconSample(96,96,96))
        assertEquals(1,readerMenuIconSample(191,17,96))
        assertEquals(2,readerMenuIconSample(192,20,96))
        for((w,h) in listOf(1024 to 16,16 to 1024,4000 to 3000,Int.MAX_VALUE to 1,1 to Int.MAX_VALUE)) {
            val s=checkNotNull(readerMenuIconSample(w,h,96))
            assertTrue(s>0&&(s and (s-1))==0)
            assertTrue(maxOf(w,h).toLong()/s<192)
        }
        assertNull(readerMenuIconSample(0,100,96))
        assertNull(readerMenuIconSample(100,100,0))
        assertNull(readerMenuIconSample(100,100,513))
    }
}
