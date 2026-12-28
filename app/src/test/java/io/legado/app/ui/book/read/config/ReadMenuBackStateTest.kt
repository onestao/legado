package io.legado.app.ui.book.read.config

import org.junit.Test

class ReadMenuBackStateTest {
    private fun state() = ReadMenuBackState()

    @Test fun quietRequiresReadyFrameAndNoTransientOwner() {
        val s = state()
        check(s.quiet(true, false, false, false, false, false, false))
        check(!s.quiet(false, false, false, false, false, false, false))
        for (i in 0..5) {
            val flags = BooleanArray(6)
            flags[i] = true
            check(!s.quiet(true, flags[0], flags[1], flags[2], flags[3], flags[4], flags[5]))
        }
    }

    @Test fun backPrioritizesChildAndBusyOverRoot() {
        val s = state()
        check(s.exit(true, true, true, true, true, true) == ReadMenuExit.HIDE_IME)
        check(s.exit(false, true, true, true, true, true) == ReadMenuExit.DISMISS_DIALOG)
        check(s.exit(false, true, true, true, false, true) == ReadMenuExit.DISMISS_OVERFLOW)
        check(s.exit(false, false, true, false, false, false) == ReadMenuExit.WAIT)
        check(s.exit(false, false, false, true, false, true) == ReadMenuExit.WAIT)
        check(s.exit(false, false, false, false, false, true) == ReadMenuExit.SETTLE_DRAG)
        check(s.exit(false, false, false, false, false, false) == ReadMenuExit.FINISH)
    }

    @Test fun activeWorkTokenCannotBeClearedByLateCallback() {
        val s = state()
        val first = checkNotNull(s.beginWork())
        check(s.beginWork() == null)
        check(s.exit(false, false, false, false, false, false) == ReadMenuExit.CANCEL_WORK)
        check(s.exit(false, false, false, true, false, false) == ReadMenuExit.WAIT)
        check(s.endWork(first))
        val second = checkNotNull(s.beginWork())
        check(!s.endWork(first))
        check(s.ownsWork(second))
        check(s.endWork(second))
        check(!s.working)
    }

    data class Ref(val id: String, val title: String = "", val icon: String = "")

    @Test fun frozenOrderSurvivesMutationOfOriginalAndLatestOtherRow() {
        val a = Ref("builtin")
        val b = Ref("custom", "title", "existing.png")
        val opening = mutableListOf(a, b)
        val target = ReadMenuRowTarget(0, opening)
        opening.clear()
        check(target.expected == listOf(a, b))
        val newOther = listOf(Ref("other"), Ref("new"))
        check(target.merge(listOf(a, b), newOther, listOf(b, a)) == (listOf(b, a) to newOther))
        check(target.isReordering(listOf(b, a)))
    }

    @Test fun staleSameIdIconTitleAndRemovedRefDoNotWrite() {
        val a = Ref("a")
        val b = Ref("b", "original", "old.png")
        val target = ReadMenuRowTarget(1, listOf(a, b))
        val replacement = listOf(a, b.copy(icon = "selected.png"))
        check(target.merge(emptyList(), listOf(a,b.copy(icon = "other.png")), replacement) == null)
        check(target.merge(emptyList(), listOf(a,b.copy(title = "changed")), replacement) == null)
        check(target.merge(emptyList(), listOf(a), replacement) == null)
        check(target.merge(emptyList(), listOf(a,b), replacement) == (emptyList<Ref>() to replacement))
    }

    @Test fun dragDoesNotDropOrAddDuplicateRefs() {
        val target = ReadMenuRowTarget(0, listOf("a","b","b"))
        check(target.isReordering(listOf("b","a","b")))
        check(!target.isReordering(listOf("a","a","b")))
        check(!target.isReordering(listOf("a","b")))
        check(!target.isReordering(listOf("a","b","b","c")))
    }

    @Test fun replacementActivityCannotEnterDuringConfirmedLocalCommit() {
        val gate = ReadMenuCommitGate()
        val first = Any()
        val second = Any()
        val changes = mutableListOf<Boolean>()
        val observer: () -> Unit = { changes.add(gate.busy) }
        gate.addListener(observer)
        check(gate.acquire(first))
        check(!gate.acquire(second))
        check(!gate.release(second))
        check(gate.busy)
        check(gate.release(first))
        check(gate.acquire(second))
        check(!gate.release(first))
        gate.removeListener(observer)
        check(gate.release(second))
        check(changes == listOf(true,false,true))
    }

    @Test fun brokenObserverCannotLeakCommitOwner() {
        val gate = ReadMenuCommitGate()
        gate.addListener { error("synthetic detached view") }
        val token = Any()
        check(gate.acquire(token))
        check(gate.release(token))
        check(!gate.busy)
    }

    @Test fun oldHelperCannotClearSameHolderAfterRebind() {
        val epoch = ReadMenuDragEpoch()
        val old = epoch.beginHelper()
        check(epoch.owns(old))
        epoch.invalidate()
        check(epoch.rebindPending)
        check(!epoch.owns(old))
        val current = epoch.beginHelper()
        check(!epoch.rebindPending)
        check(epoch.owns(current))
        check(!epoch.owns(old))
        epoch.invalidate()
        check(!epoch.owns(current))
    }

    @Test fun fileResultRequiresExactEchoEvenAfterRecreation() {
        val saved = "nonce-of-original-launch"
        check(matchesReadMenuFileResult(true, saved, saved))
        check(!matchesReadMenuFileResult(true, saved, "another-activity"))
        check(!matchesReadMenuFileResult(true, saved, null))
        check(!matchesReadMenuFileResult(true, "", ""))
        check(matchesReadMenuFileResult(false, saved, null))
    }

    private val oldNonce = "f08e26fe-b5e2-4daf-bb3f-76b7187b7abd"
    private val nextNonce = "2fb84a6d-17c7-4750-bef0-d056ab2cc613"
    private val otherNonce = "1d0b5a46-3ffb-4172-87f0-822dcb830167"

    @Test fun activeFileEchoTruthTableIncludesRejectedUriAndNonOkResults() {
        // HandleFileContract may return null URI while retaining value. The
        // positive/negative table is independent of any supplied resultCode.
        val echoes = listOf(null, "", " ", "\t", oldNonce, nextNonce, oldNonce.uppercase(), " "+oldNonce)
        for (hasUri in listOf(false, true)) {
            for (echo in echoes) {
                val expected = echo == oldNonce || (!hasUri && echo.isNullOrEmpty())
                check(matchesReadMenuFileResult(hasUri, oldNonce, echo) == expected) {
                    "hasUri=$hasUri echo=$echo expected=$expected"
                }
            }
        }
        check(!matchesReadMenuFileResult(false, "", null))
        check(!matchesReadMenuFileResult(false, " ", " "))
        check(!matchesReadMenuFileResult(false, nextNonce, oldNonce))
        check(!matchesReadMenuFileResult(true, nextNonce, oldNonce))
    }

    @Test fun quarantinedFileCannotDrainWithForeignEchoEvenWhenUriRejected() {
        val q = ReadMenuExternalQuarantine<String>()
        check(q.abandon("ICON", oldNonce))
        check(!q.abandon("ICON", nextNonce))
        for (hasUri in listOf(false, true)) {
            for (foreign in listOf(nextNonce, " ", oldNonce.uppercase())) {
                check(!q.releaseIfMatches("ICON", true, hasUri, foreign))
                check(q.contains("ICON"))
            }
        }
        check(q.releaseIfMatches("ICON", true, false, oldNonce))
        check(!q.contains("ICON"))
        check(!q.releaseIfMatches("ICON", true, false, oldNonce))
        check(q.abandon("ICON", nextNonce))
        check(!q.releaseIfMatches("ICON", true, false, oldNonce))
        check(!q.releaseIfMatches("ICON", true, true, oldNonce))
        check(q.snapshot()["ICON"] == nextNonce)
        check(q.releaseIfMatches("ICON", true, true, nextNonce))
    }

    @Test fun restoredKindNonceRoundtripAndOtherKindIsolation() {
        val q = ReadMenuExternalQuarantine<String>()
        check(q.abandon("ICON", oldNonce))
        check(q.abandon("IMPORT", otherNonce))
        val restored = ReadMenuExternalQuarantine<String>()
        q.snapshot().forEach { (kind,nonce) -> restored.restore(kind,nonce) }
        check(restored.snapshot() == q.snapshot())
        check(!restored.releaseIfMatches("IMPORT", true, false, oldNonce))
        check(!restored.releaseIfMatches("EXPORT", false, false, null))
        check(restored.contains("ICON"))
        check(restored.contains("IMPORT"))
        check(restored.releaseIfMatches("ICON", true, false, ""))
        check(!restored.contains("ICON"))
        check(restored.contains("IMPORT"))
        check(!restored.releaseIfMatches("IMPORT", true, true, null))
        check(restored.releaseIfMatches("IMPORT", true, true, otherNonce))
        check(restored.snapshot().isEmpty())
    }

    @Test fun malformedOrLegacyQuarantineDoesNotInventNonce() {
        val restored = ReadMenuExternalQuarantine<String>()
        restored.restore("ICON", null)
        restored.restore("IMPORT", "not-a-valid-saved-uuid")
        restored.restore("EXPORT", " ")
        check(restored.snapshot() == mapOf("ICON" to null, "IMPORT" to null, "EXPORT" to null))
        check(!restored.abandon("ICON", oldNonce))
        restored.restore("ICON", oldNonce) // do not overwrite an existing unknown owner
        check(restored.snapshot()["ICON"] == null)
        for (kind in listOf("ICON","IMPORT")) {
            check(!restored.releaseIfMatches(kind, true, false, oldNonce))
            check(!restored.releaseIfMatches(kind, true, true, oldNonce))
            check(!restored.releaseIfMatches(kind, true, true, null))
            check(restored.contains(kind))
            check(restored.releaseIfMatches(kind, true, false, null))
        }
        check(!restored.releaseIfMatches("EXPORT", false, true, oldNonce))
        check(restored.releaseIfMatches("EXPORT", false, true, null))
    }

    @Test fun savedNonceIsExactCanonicalUuidAndNeverTrimmedOrSynthesized() {
        check(savedReadMenuNonce(oldNonce) == oldNonce)
        for (invalid in listOf(null, "", " ", "1-1-1-1-1", "not-uuid", oldNonce.uppercase(), " "+oldNonce)) {
            check(savedReadMenuNonce(invalid) == null)
        }
    }

    @Test fun dedicatedNonEchoLaunchersRetainLegacyTerminalSemantics() {
        val q = ReadMenuExternalQuarantine<String>()
        check(q.abandon("EXPORT", oldNonce))
        check(q.abandon("EDIT", otherNonce))
        check(!q.releaseIfMatches("EXPORT", false, false, otherNonce))
        check(q.releaseIfMatches("EXPORT", false, true, null))
        check(q.contains("EDIT"))
        check(q.releaseIfMatches("EDIT", false, false, null))
        check(matchesReadMenuExternalResult(false, true, oldNonce, null))
        check(matchesReadMenuExternalResult(false, false, oldNonce, ""))
        check(!matchesReadMenuExternalResult(false, false, oldNonce, nextNonce))
    }


    @Test fun malformedOverlapCannotDrainWithAnySingleTerminalResult() {
        val q = ReadMenuExternalQuarantine<String>()
        check(q.abandon("ICON", oldNonce))
        // Another potentially outstanding same-kind owner was found while
        // restoring. Retain the old exact value, but do not drain either.
        q.lockUntilReopen("ICON")
        check(q.snapshot()["ICON"] == oldNonce)
        check(q.lockedSnapshot() == setOf("ICON"))
        for (uri in listOf(false,true)) {
            for (echo in listOf(null,"",oldNonce,nextNonce," ")) {
                check(!q.releaseIfMatches("ICON", true, uri, echo))
            }
        }
        check(!q.abandon("ICON", nextNonce))
        val restored = ReadMenuExternalQuarantine<String>()
        q.snapshot().forEach { (kind,nonce) -> restored.restore(kind,nonce) }
        q.lockedSnapshot().forEach(restored::lockUntilReopen)
        check(restored.contains("ICON"))
        check(!restored.releaseIfMatches("ICON", true, false, oldNonce))
        check(!restored.releaseIfMatches("ICON", true, false, null))
        check(restored.lockedSnapshot() == setOf("ICON"))
        check(restored.abandon("IMPORT", otherNonce))
        check(restored.releaseIfMatches("IMPORT", true, false, otherNonce))
    }

    @Test fun unidentifiedCorruptOwnerLocksEveryKindIncludingPriorExactOnes() {
        val q = ReadMenuExternalQuarantine<String>()
        check(q.abandon("ICON", oldNonce))
        val kinds = listOf("ICON","IMPORT","EDIT","EXPORT")
        kinds.forEach(q::lockUntilReopen)
        check(q.lockedSnapshot() == kinds.toSet())
        for (kind in kinds) {
            check(q.contains(kind))
            val file = kind == "ICON" || kind == "IMPORT"
            check(!q.releaseIfMatches(kind, file, false, null))
            check(!q.releaseIfMatches(kind, file, true, oldNonce))
        }
        check(q.snapshot().size == 4)
    }

    @Test fun missingOrMalformedSavedEditIdCannotBecomeNewEditorOwner() {
        check(savedReadMenuEditId(0L) == 0L)
        check(savedReadMenuEditId(123L) == 123L)
        for (invalid in listOf(null, -1L, Long.MIN_VALUE, 0, "0", 0.0, false)) {
            check(savedReadMenuEditId(invalid) == null)
        }
    }

}
