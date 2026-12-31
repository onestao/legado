package io.legado.app.help.readaloud.speech

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GuardedReadAloudCueTest {
    @Test fun exactOwnerRejectsEpochGenerationSessionChapterAndTextChanges() {
        val chapter = Any()
        val epoch = Any()
        val owner = GuardedReadAloudCue(8, 12, chapter, 4, "same", epoch)
        assertTrue(owner.owns(8, 12, chapter, 4, "same", epoch))
        assertFalse(owner.owns(9, 12, chapter, 4, "same", epoch))
        assertFalse(owner.owns(8, 13, chapter, 4, "same", epoch))
        assertFalse(owner.owns(8, 12, Any(), 4, "same", epoch))
        assertFalse(owner.owns(8, 12, chapter, 5, "same", epoch))
        assertFalse(owner.owns(8, 12, chapter, 4, "new", epoch))
        assertFalse(owner.owns(8, 12, chapter, 4, "same", Any()))
    }

    @Test fun narratorReceiptDoesNotInheritPrimaryAndCompletionIsOnce() {
        val b = GuardedMediaReceipt()
        val a = GuardedMediaReceipt()
        b.markOpened()
        assertFalse(b.mayFinishMaterialized())
        assertFalse(a.markStarted()) // opening B does not authorize A
        a.markOpened()
        assertTrue(a.markStarted())
        assertTrue(a.mayFinishMaterialized())
        assertFalse(b.completeOnce())
        assertTrue(a.completeOnce())
        assertTrue(a.hasCompleted())
        assertFalse(a.completeOnce())
        assertFalse(a.mayFinishMaterialized())
    }

    @Test fun unconfirmedAttemptCannotBeReplayedOrOverlappedAfterRebuild() {
        val ledger = GuardedLogicalCueAttempts()
        assertTrue(ledger.claim("book", "chapter", 1, 20, 10))
        assertFalse(ledger.claim("book", "chapter", 1, 20, 10))
        assertFalse(ledger.claim("book", "chapter", 1, 25, 10))
        assertFalse(ledger.claim("book", "chapter", 1, 10, 15))
        assertTrue(ledger.claim("book", "chapter", 1, 30, 10))
        assertTrue(ledger.claim("book", "chapter", 2, 20, 10))
        assertFalse(ledger.claim("book", "chapter", 1, -1, 8))
        assertFalse(ledger.claim("book", "chapter", 1, Int.MAX_VALUE - 2, 8))
    }

    private fun wav(bits: Int, bytes: ByteArray, format: Int = 1, align: Int = bits / 8): ByteArray {
        val rate = 16_000
        val pad = bytes.size % 2
        return ByteBuffer.allocate(44 + bytes.size + pad).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes.size + pad)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(format.toShort())
            .putShort(1).putInt(rate).putInt(rate * align).putShort(align.toShort())
            .putShort(bits.toShort()).put("data".toByteArray()).putInt(bytes.size).put(bytes)
            .array()
    }

    private inline fun withFile(bytes: ByteArray, block: (File) -> Unit) {
        val file = File.createTempFile("pcm-fixture-", ".wav")
        try { file.writeBytes(bytes); block(file) } finally { file.delete() }
    }

    @Test fun localPcmAcceptsProvenUnsigned8AndSigned16AndSameDescriptorRewinds() {
        for (audio in listOf(wav(8, byteArrayOf(128.toByte(), 140.toByte(), 128.toByte())),
                wav(16, byteArrayOf(0, 0, 2, 0, 0, 0)))) {
            withFile(audio) { file ->
                assertTrue(VerifiedLocalPcmWav.valid(file))
                VerifiedLocalPcmWav.open(file).use { assertArrayEquals(audio, it.readBytes()) }
            }
        }
    }

    @Test fun localPcmRejectsHeaderOnlySilenceCorruptionAndUnsupportedFormat() {
        val valid = wav(16, byteArrayOf(1, 0, 0, 0))
        for (bad in listOf(wav(16, ByteArray(0)), wav(16, ByteArray(16)),
                wav(8, ByteArray(7) { 128.toByte() }), wav(16, byteArrayOf(1, 0), format = 3),
                wav(16, byteArrayOf(1, 0), align = 1), valid.copyOf(valid.size - 1), byteArrayOf(1, 2, 3))) {
            withFile(bad) { file -> assertFalse(VerifiedLocalPcmWav.valid(file)) }
        }
    }

    @Test fun oldMediaIdAndNullPeriodNeverMarkNewOwner() {
        val old = GuardedMediaReceipt()
        val new = GuardedMediaReceipt()
        val oldPeriod = Any()
        val newPeriod = Any()
        assertNotEquals(old.mediaId, new.mediaId)
        assertFalse(new.ownsEvent(old.mediaId, oldPeriod, new.mediaId, newPeriod))
        assertFalse(new.ownsEvent(new.mediaId, null, new.mediaId, newPeriod))
        assertFalse(new.ownsEvent(new.mediaId, oldPeriod, new.mediaId, newPeriod))
        assertFalse(new.ownsEvent(new.mediaId, newPeriod, old.mediaId, newPeriod))
        assertTrue(new.ownsEvent(new.mediaId, newPeriod, new.mediaId, newPeriod))
        assertFalse(new.wasStarted()) // ownership alone is not opened/playing evidence
    }

    @Test fun missingPeriodMayOnlyPauseVerifiedLiveUnconfirmedTerminal() {
        val old = GuardedMediaReceipt()
        val live = GuardedMediaReceipt()
        assertFalse(live.ownsEvent(live.mediaId, null, live.mediaId, null))
        // A stale callback, nonterminal actual state or retired owner cannot pause new media.
        assertFalse(live.mayPauseUnconfirmed(old.mediaId, true, true))
        assertFalse(live.mayPauseUnconfirmed(live.mediaId, false, true))
        assertFalse(live.mayPauseUnconfirmed(live.mediaId, true, false))
        assertTrue(live.mayPauseUnconfirmed(live.mediaId, true, true))
        assertFalse(live.hasCompleted())
        assertFalse(live.completeOnce()) // no implicit completion from unconfirmed pause
        live.markOpened()
        assertTrue(live.markStarted())
        assertTrue(live.completeOnce())
        assertFalse(live.mayPauseUnconfirmed(live.mediaId, true, true))
    }

    @Test fun bodyCancellationBeforeOrAfterExactCallAttachmentIsOnce() {
        val before = GuardedBodyCancellation()
        val count = AtomicInteger()
        before.revoke()
        before.attach { count.incrementAndGet() }
        before.revoke()
        assertTrue(before.isRevoked())
        assertEquals(1, count.get())
        val after = GuardedBodyCancellation()
        after.attach { count.incrementAndGet() }
        after.revoke()
        after.revoke()
        assertTrue(after.isRevoked())
        assertEquals(2, count.get())
    }

    @Test fun duplicateCallCannotReplaceFirstOwnedSocket() {
        val lease = GuardedBodyCancellation()
        val first = AtomicInteger()
        val duplicate = AtomicInteger()
        lease.attach { first.incrementAndGet() }
        try {
            lease.attach { duplicate.incrementAndGet() }
            fail("second call must fail closed")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(1, duplicate.get())
            assertEquals(0, first.get())
        }
        lease.revoke()
        assertEquals(1, first.get())
        assertEquals(1, duplicate.get())
    }

    @Test fun revocationUnblocksOwnedBlockingBodyWithoutAnotherDispatch() {
        val lease = GuardedBodyCancellation()
        val entered = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val dispatches = AtomicInteger()
        lease.attach { canceled.countDown() }
        val worker = Thread {
            dispatches.incrementAndGet()
            entered.countDown()
            canceled.await(2, TimeUnit.SECONDS)
            finished.countDown()
        }
        try {
            worker.start()
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertFalse(finished.await(30, TimeUnit.MILLISECONDS))
            lease.revoke()
            assertTrue(finished.await(1, TimeUnit.SECONDS))
            assertEquals(1, dispatches.get())
        } finally {
            lease.revoke()
            worker.join(2000)
        }
    }

    @Test fun invalidNonemptyPcmCanBeReplacedByVerifiedAtomicOutput() = runBlocking {
        val old = byteArrayOf(1, 2, 3, 4)
        val good = wav(16, byteArrayOf(1, 0, 0, 0))
        withFile(old) { file ->
            var produced = 0
            assertTrue(VerifiedLocalPcmWav.writeFenced(file, { action -> action() }) { temp ->
                produced++
                temp.writeBytes(good)
                true
            })
            assertEquals(1, produced)
            assertArrayEquals(good, file.readBytes())
            assertTrue(VerifiedLocalPcmWav.writeFenced(file, { action -> action() }) { produced++; false })
            assertEquals(1, produced)
        }
    }

    @Test fun staleOrInvalidReplacementDoesNotDeleteExistingArtifact() = runBlocking {
        val old = byteArrayOf(1, 2, 3, 4)
        val good = wav(16, byteArrayOf(1, 0, 0, 0))
        withFile(old) { file ->
            assertFalse(VerifiedLocalPcmWav.writeFenced(file, { false }) { temp ->
                temp.writeBytes(good)
                true
            })
            assertArrayEquals(old, file.readBytes())
            var checks = 0
            assertFalse(VerifiedLocalPcmWav.writeFenced(file, { action -> if (++checks == 1) action() else false }) { temp ->
                temp.writeBytes(good)
                true
            })
            assertEquals(2, checks)
            assertArrayEquals(old, file.readBytes())
            assertFalse(VerifiedLocalPcmWav.writeFenced(file, { action -> action() }) { temp ->
                temp.writeBytes(wav(16, ByteArray(4)))
                true
            })
            assertArrayEquals(old, file.readBytes())
        }
    }

}
