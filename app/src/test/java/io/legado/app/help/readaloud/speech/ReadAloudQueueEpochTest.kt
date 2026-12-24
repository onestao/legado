package io.legado.app.help.readaloud.speech

import org.junit.Assert.*
import org.junit.Test

class ReadAloudQueueEpochTest {
    @Test fun staleAAndBAreRejectedEvenWhenTheNewRateIsAAgain() {
        val owner = ReadAloudQueueEpoch()
        val a = owner.next()
        val b = owner.next()
        val aAgain = owner.next()
        assertFalse(owner.isCurrent(a))
        assertFalse(owner.isCurrent(b))
        assertTrue(owner.isCurrent(aAgain))
        assertNotEquals(a,aAgain)
        owner.next()
        assertFalse(owner.isCurrent(aAgain))
    }

    @Test fun futureRateWindowRetainsOnlyTheCurrentCueSoEarlierSeekCannotReuseOldMedia() {
        val window = ReadAloudQueueEpoch.retainedWindow(2, 4, 6, 9)!!
        val oldMedia = mutableListOf(2,3,4,5,6,7)
        repeat(window.removeBefore) { oldMedia.removeAt(0) }
        oldMedia.subList(window.removeAfterStart,oldMedia.size).clear()
        assertEquals(listOf(4), oldMedia)
        assertEquals(5,window.nextCue)
        assertFalse(3 in oldMedia) // explicit backward seek must take the missing-media rebuild path
        assertNull(ReadAloudQueueEpoch.retainedWindow(-1,null,0,9))
    }

    @Test fun temporaryQueueExhaustionIsNotChapterCompletion() {
        assertEquals(1, ReadAloudQueueEpoch.nextUnfinishedCue(0,3))
        assertEquals(2, ReadAloudQueueEpoch.nextUnfinishedCue(1,3))
        assertNull(ReadAloudQueueEpoch.nextUnfinishedCue(2,3))
        assertNull(ReadAloudQueueEpoch.nextUnfinishedCue(null,3))
        assertNull(ReadAloudQueueEpoch.nextUnfinishedCue(-1,3))
    }
}
