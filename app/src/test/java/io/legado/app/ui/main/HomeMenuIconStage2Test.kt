package io.legado.app.ui.main

import io.legado.app.help.config.NavigationMenuIconIco
import io.legado.app.help.config.matchesActiveNavigationIconOwner
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import androidx.compose.ui.geometry.Rect
import io.legado.app.R
import io.legado.app.ui.config.matchesNavigationIconPickerResult
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultPhase
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultState
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HomeMenuIconStage2Test {
    @Test fun warmAndDuplicateResultsDoNotInvalidateRecording() {
        val empty = emptyMap<Int,MenuIconResultState>()
        val warm = MenuIconResultState("warm",MenuIconResultPhase.StaticSuccess,true)
        val warmState = updateHomeDockIconResult(empty,1,warm)
        assertEquals(warm,warmState[1])
        assertTrue(warmState.filterValues { !it.warm }.isEmpty())
        assertSame(warmState,updateHomeDockIconResult(warmState,1,warm))
        val cold = MenuIconResultState("current",MenuIconResultPhase.StaticSuccess)
        val recorded = updateHomeDockIconResult(empty,1,cold)
        assertEquals(cold,recorded[1])
        assertSame(recorded,updateHomeDockIconResult(recorded,1,cold))
        assertSame(recorded,updateHomeDockIconResult(recorded,1,MenuIconResultState("old",MenuIconResultPhase.Disposed)))
        assertTrue(updateHomeDockIconResult(recorded,1,MenuIconResultState("current",MenuIconResultPhase.Disposed)).isEmpty())
    }

    @Test fun animatedAndErrorAreDistinctRecordingTransitions() {
        val animated = MenuIconResultState("animated",MenuIconResultPhase.AnimatedSuccess)
        val active = updateHomeDockIconResult(emptyMap(),2,animated)
        assertEquals(animated,active[2])
        val error = MenuIconResultState("animated",MenuIconResultPhase.Error)
        assertEquals(error,updateHomeDockIconResult(active,2,error)[2])
    }

    @Test fun selectedUsesFilledStockAndDistinctNormalFallback() {
        val normal=MenuIconLocalAsset("/icons/normal.png","n")
        val selected=MenuIconLocalAsset("/icons/selected.png","s")
        val spec=homeMenuIconSpec("bookshelf",mapOf(
            io.legado.app.help.config.NavigationBarIconConfig.iconAssetKey("bookshelf",false) to normal,
            io.legado.app.help.config.NavigationBarIconConfig.iconAssetKey("bookshelf",true) to selected))
        assertEquals(R.drawable.ic_bottom_books_e,spec.normalRes)
        assertEquals(R.drawable.ic_bottom_books_s,spec.selectedRes)
        val stock=mapOf(
            "bookshelf" to (R.drawable.ic_bottom_books_e to R.drawable.ic_bottom_books_s),
            "discovery" to (R.drawable.ic_bottom_explore_e to R.drawable.ic_bottom_explore_s),
            "rss" to (R.drawable.ic_bottom_rss_feed_e to R.drawable.ic_bottom_rss_feed_s),
            "readRecord" to (R.drawable.ic_bottom_read_record_e to R.drawable.ic_bottom_read_record_s),
            "my" to (R.drawable.ic_bottom_person_e to R.drawable.ic_bottom_person_s))
        stock.forEach { (key,expected) ->
            val value=homeMenuIconSpec(key,emptyMap())
            assertEquals(expected,value.normalRes to value.selectedRes)
            assertNotEquals(value.normalRes,value.selectedRes)
        }
        assertEquals(listOf(selected,normal),spec.candidates(true))
        assertEquals(listOf(normal),HomeMenuIconSpec(spec.normalRes,spec.selectedRes,normal,normal).candidates(true))
        assertEquals(listOf(normal),HomeMenuIconSpec(spec.normalRes,spec.selectedRes,normal,selected).candidates(false))
    }

    @Test fun actualIconMaskExcludesBadgeWithoutAffectingLabelsOrNeighbour() {
        val icon=Rect(10f,10f,30f,30f)
        val badge=Rect(22f,4f,38f,18f)
        val result=subtractHomeDockRect(icon,badge)
        assertEquals(336f,result.sumOf { (it.width*it.height).toDouble() }.toFloat(),0f)
        assertTrue(result.all { !it.overlaps(badge) && icon.intersect(it)==it })
        assertEquals(listOf(icon),subtractHomeDockRect(icon,Rect(40f,40f,44f,44f)))
        assertTrue(subtractHomeDockRect(icon,icon).isEmpty())
    }

    @Test fun candidateRemainsExcludedUntilActualStockDrawInSameRecord() {
        val candidates=setOf(1,3)
        // Loading, cache hit, cold success and pending error don't decide
        // which raster has actually been recorded.
        assertEquals(candidates,homeDockConservativeOriginalIds(candidates,emptySet()))
        assertEquals(setOf(3),homeDockConservativeOriginalIds(candidates,setOf(1)))
        assertEquals(candidates,homeDockConservativeOriginalIds(candidates,setOf(2)))
        // A new record resets the witness rather than reusing an old fallback.
        assertEquals(candidates,homeDockConservativeOriginalIds(candidates,emptySet()))
    }

    @Test fun refreshRetainsOnlyExactManagedReceiptsNeverLegacy() {
        val managed=MenuIconLocalAsset("/managed/menu-icon-123.png","sha256:123:")
        val legacy=MenuIconLocalAsset("/legacy/current.png","old")
        val all=mapOf("managed" to managed,"legacy" to legacy)
        assertEquals(mapOf("managed" to managed),retainedHomeMenuIconAssets(all,setOf("managed"),true))
        assertTrue(retainedHomeMenuIconAssets(all,setOf("managed"),false).isEmpty())
    }

    @Test fun pickerRequiresExactEchoAndDoesNotAcceptForeignResult() {
        val expected="current"
        val match=::matchesNavigationIconPickerResult
        assertTrue(match(expected,expected,true))
        assertFalse(match(expected,"old",true))
        assertFalse(match(expected,"old",false))
        assertFalse(match(expected,null,true))
        assertTrue(match(expected,null,false)) // sole quarantined outstanding cancellation
    }

    @Test fun hiddenStockAndVisibleWarmCandidateHaveDifferentRecordingKey() {
        val candidates=setOf(7)
        val hidden=homeDockGlyphAdmission(false,candidates)
        val shown=homeDockGlyphAdmission(true,candidates)
        assertNotEquals(hidden,shown)
        assertEquals(emptySet<Int>(),hidden.second)
        assertEquals(candidates,shown.second)
        assertEquals(shown,homeDockGlyphAdmission(true,candidates))
        assertNotEquals(shown,homeDockGlyphAdmission(true,emptySet()))
    }

    @Test fun activeCommitRefreshDependsOnOwnerNotOtherPackageGeneration() {
        val match=::matchesActiveNavigationIconOwner
        assertTrue(match("same","same"))
        assertFalse(match("selected-after-commit","old"))
        assertFalse(match("",""))
    }

    private fun ico(): ByteArray {
        val png = byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
        val b=ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0).putShort(1).putShort(2)
        fun entry(size:Int,offset:Int) {
            b.put(size.toByte()).put(size.toByte()).put(0).put(0)
                .putShort(1).putShort(32).putInt(9).putInt(offset)
        }
        entry(16,38);entry(32,47)
        b.put(png).put(1);b.put(png).put(2)
        return b.array()
    }

    @Test fun extractsLargestEmbeddedPngWithoutPixelDecoding() {
        val bytes=ico()
        assertTrue(NavigationMenuIconIco.isContainerHeader(bytes))
        assertArrayEquals(bytes.copyOfRange(47,56),NavigationMenuIconIco.extract(bytes.inputStream()))
    }

    @Test fun rejectsTruncatedAndOutOfBoundsIco() {
        val bytes=ico()
        assertTrue(runCatching { NavigationMenuIconIco.extract(bytes.copyOf(55)) }.isFailure)
        val corrupt=bytes.copyOf().apply { this[18]=0 }
        assertTrue(runCatching { NavigationMenuIconIco.extract(corrupt) }.isFailure)
    }
}
