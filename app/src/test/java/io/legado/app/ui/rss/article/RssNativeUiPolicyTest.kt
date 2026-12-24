package io.legado.app.ui.rss.article

import org.junit.Assert.*
import org.junit.Test

class RssNativeUiPolicyTest {
    private val request=RssUiRequest("source",null,null,false)
    private val a="A" to "a"
    private val b="B" to "b"
    @Test fun restoresLogicalRouteAfterReorder() {
        assertEquals(0,rssTabSelection(request,listOf(b,a),RssUiSelection(request,1,b)))
        assertEquals(1,rssTabSelection(request,listOf(a,b,a),RssUiSelection(request,1,b)))
    }
    @Test fun duplicateRouteUsesOriginalMatchingSlot() {
        assertEquals(2,rssTabSelection(request,listOf(a,b,a),RssUiSelection(request,2,a)))
    }
    @Test fun newSearchOrSourceCannotReuseOldSelection() {
        assertEquals(0,rssTabSelection(request.copy(query="new"),listOf(a,b),RssUiSelection(request,1,b)))
        assertEquals(0,rssTabSelection(request.copy(source="other"),listOf(a,b),RssUiSelection(request,1,b)))
    }
    @Test fun handlesEmptyRemovedAndBadSavedIndex() {
        assertEquals(0,rssTabSelection(request,emptyList(),RssUiSelection(request,1,b)))
        assertEquals(0,rssTabSelection(request,listOf(a),RssUiSelection(request,1,b)))
        assertEquals(1,rssTabSelection(request,listOf(a,b),RssUiSelection(request,8,null)))
    }
    @Test fun sameSourceSearchRetainsExplicitSortButCrossSourceDoesNot() {
        assertEquals("old-sort",rssRetainedSortUrl("A","A","old-sort",null))
        assertNull(rssRetainedSortUrl("A","B","old-sort",null))
        assertEquals("new-sort",rssRetainedSortUrl("A","B","old-sort","new-sort"))
        assertEquals("new-sort",rssRetainedSortUrl("A","A","old-sort","new-sort"))
        assertEquals("",rssRetainedSortUrl("A","A","old-sort",""))
        assertNull(rssRetainedSortUrl(null,"B",null,null))
    }
    @Test fun lateImageCallbackCannotRevealRecycledArticle() {
        assertTrue(rssSameArticle("a","link","sort","image","a","link","sort","image"))
        assertFalse(rssSameArticle("b","link","sort","image","a","link","sort","image"))
        assertFalse(rssSameArticle("a","new","sort","image","a","link","sort","image"))
        assertFalse(rssSameArticle("a","link","sort",null,"a","link","sort","image"))
        assertFalse(rssSameArticle("a","link","other","image","a","link","sort","image"))
    }
}
