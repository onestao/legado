package io.legado.app.ui.book.read
import org.junit.Assert.*
import org.junit.Test
import io.legado.app.ui.book.read.ReaderManualOpticsGate.Mode
import io.legado.app.ui.book.read.ReaderManualOpticsGate.Evidence

class ReaderManualOpticsGateTest {
    private fun marker(mode:String,nonce:String="a".repeat(48)) = "LEGADO-R13-MANUAL-V1\n$mode\n$nonce\n".toByteArray(Charsets.US_ASCII)
    private val exact=Evidence(true,"io.legado.app.tts.test",35,280,true,true,true,true,true,true)
    @Test fun onlyExactMarkerProtocolAndModesAreAccepted() {
        assertEquals(81,marker("control-v1").size);assertEquals(80,marker("moving-v1").size)
        assertEquals(Mode.CONTROL,ReaderManualOpticsGate.parseMarker(marker("control-v1")))
        assertEquals(Mode.MOVING,ReaderManualOpticsGate.parseMarker(marker("moving-v1")))
        val invalid=listOf(null,ByteArray(0),marker("unknown-v1"),marker("MOVING-v1"),marker("moving-v1","A".repeat(48)),
            marker("moving-v1","g".repeat(48)),marker("moving-v1","a".repeat(47)),marker("moving-v1","a".repeat(49)),
            marker("moving-v1").copyOf(79),marker("moving-v1")+byteArrayOf(10),
            marker("moving-v1").also{it[it.lastIndex-1]=0xff.toByte()},
            marker("moving-v1").also{it[it.lastIndex]=13})
        invalid.forEach { assertNull(ReaderManualOpticsGate.parseMarker(it)) }
    }
    @Test fun onlyRegularPrivateSingleLinkExactOwnerAndBoundedLength() {
        val uid=10510
        assertTrue(ReaderManualOpticsGate.markerStatSafe(0x8180,uid,uid,1L,80L))
        assertTrue(ReaderManualOpticsGate.markerStatSafe(0x8180,uid,uid,1L,81L))
        for(m in listOf(0x81a4,0x81c0,0x8980,0xa180,0x4180,0x1180,0x2180))
            assertFalse(ReaderManualOpticsGate.markerStatSafe(m,uid,uid,1L,80L))
        assertFalse(ReaderManualOpticsGate.markerStatSafe(0x8180,uid+1,uid,1L,80L))
        for(n in listOf(0L,2L))assertFalse(ReaderManualOpticsGate.markerStatSafe(0x8180,uid,uid,n,80L))
        for(size in listOf(0L,79L,82L,Long.MAX_VALUE))assertFalse(ReaderManualOpticsGate.markerStatSafe(0x8180,uid,uid,1L,size))
    }
    @Test fun everyIdentityBookOfflineMarkerDigestAndIdleGateIsMandatory() {
        assertEquals(Mode.CONTROL,ReaderManualOpticsGate.decide(exact,marker("control-v1")))
        assertEquals(Mode.MOVING,ReaderManualOpticsGate.decide(exact,marker("moving-v1")))
        val denied=listOf(exact.copy(debug=false),exact.copy(packageName="io.legado.app"),exact.copy(sdk=34),exact.copy(sdk=36),
            exact.copy(density=560),exact.copy(sameUid=false),exact.copy(exactBook=false),exact.copy(offline=false),
            exact.copy(markerSafe=false),exact.copy(hashMatches=false),exact.copy(servicesIdle=false))
        denied.forEach { assertNull(ReaderManualOpticsGate.decide(it,marker("moving-v1"))) }
    }
    @Test fun absentMalformedAndUnapprovedModesNeverEnableEvenWhenOtherEvidenceExact() {
        assertNull(ReaderManualOpticsGate.decide(exact,null))
        assertNull(ReaderManualOpticsGate.decide(exact,ByteArray(0)))
        assertNull(ReaderManualOpticsGate.decide(exact,marker("enabled-v1")))
        assertNull(ReaderManualOpticsGate.decide(exact,marker("moving-v1","0")))
    }
}
