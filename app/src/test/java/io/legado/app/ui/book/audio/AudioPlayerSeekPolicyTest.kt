package io.legado.app.ui.book.audio
import org.junit.Test
import org.junit.Assert.*

class AudioPlayerSeekPolicyTest {
    @Test fun mediaMillisNeverCueIndexAndBoundsAreSafe() {
        assertEquals(50501,audioSeekMillis(.5f,101001))
        assertEquals(0,audioSeekMillis(-1f,1000))
        assertEquals(1000,audioSeekMillis(9f,1000))
        assertEquals(0,audioSeekMillis(Float.NaN,1000))
        assertEquals(0,audioSeekMillis(.5f,-1))
        assertEquals(Int.MAX_VALUE,audioSeekMillis(1f,Int.MAX_VALUE))
        // All valid boundaries remain commands; mode-specific behavior belongs
        // to AudioPlay, not the UI gate. Invalid identities cannot hit random/mod0.
        assertTrue(audioTransportAvailable(true,"book","chapter",0,1,1))
        assertTrue(audioTransportAvailable(true,"book","chapter",25,26,26))
        assertTrue(audioTransportAvailable(true,"book","chapter",2,26,3))
        assertFalse(audioTransportAvailable(false,"book","chapter",0,1,1))
        assertFalse(audioTransportAvailable(true,"","chapter",0,1,1))
        assertFalse(audioTransportAvailable(true,"book","",0,1,1))
        assertFalse(audioTransportAvailable(true,"book","chapter",0,0,0))
        assertFalse(audioTransportAvailable(true,"book","chapter",0,0,1))
        assertFalse(audioTransportAvailable(true,"book","chapter",0,1,0))
        assertFalse(audioTransportAvailable(true,"book","chapter",-1,1,1))
        assertFalse(audioTransportAvailable(true,"book","chapter",3,26,3))
        assertFalse(audioTransportAvailable(true,"book","chapter",3,3,26))

    }
    @Test fun rangeUsesOneBasedInputAndActualBookBoundary() {
        assertEquals(0..25,audioCacheChapterRange("1","26",26))
        assertEquals(12..12,audioCacheChapterRange("13","13",26))
        for((s,e) in listOf("0" to "2","3" to "2","n" to "4","1" to "27","" to "2","1" to "99999999999"))
            assertNull(audioCacheChapterRange(s,e,26))
        assertNull(audioCacheChapterRange("1","1",0))
    }
}
