package io.legado.app.help.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtectedAppearanceJournalProofTest {
    @get:Rule val tmp=TemporaryFolder()
    @Test fun exactOldOwnedPostAndThirdStateAreDifferentFromWritePermission() {
        val file=File(tmp.newFolder().canonicalFile,"shareReadConfig.json")
        val old="{\"textSize\":20}";val after="{\"textSize\":26}";val newer="{\"textSize\":31}"
        file.writeText(old)
        val pre=ProtectedAppearanceJournalProof.proof(file)
        val entry=ProtectedAppearanceJournalProof.Entry(file.name,pre,
            ProtectedAppearanceJournalProof.digest(old),after=ProtectedAppearanceJournalProof.digest(after))
        assertTrue(ProtectedAppearanceJournalProof.valid(listOf(entry),true))
        assertEquals(ProtectedAppearanceJournalProof.Recovery.NO_WRITE,
            ProtectedAppearanceJournalProof.recovery(entry,ProtectedAppearanceJournalProof.proof(file)))
        file.writeText(after)
        assertEquals(ProtectedAppearanceJournalProof.Recovery.ROLLBACK_OWNED_POST,
            ProtectedAppearanceJournalProof.recovery(entry,ProtectedAppearanceJournalProof.proof(file)))
        ProtectedAppearanceJournalProof.restoreOwnedPost(file,entry,old.toByteArray())
        assertEquals(old,file.readText())
        file.writeText(newer)
        assertThrows(IllegalStateException::class.java){
            ProtectedAppearanceJournalProof.restoreOwnedPost(file,entry,old.toByteArray())
        }
        assertEquals(ProtectedAppearanceJournalProof.Recovery.CONFLICT,
            ProtectedAppearanceJournalProof.recovery(entry,ProtectedAppearanceJournalProof.proof(file)))
        assertEquals(newer,file.readText())
        assertEquals(ProtectedAppearanceJournalProof.Recovery.CONFLICT,
            ProtectedAppearanceJournalProof.recovery(entry,null))
    }

    @Test fun missingOriginalMustRetainExactPreLiveAndNoUnknownAtomicSideFiles() {
        val root=tmp.newFolder().canonicalFile
        val file=File(root,"epubShareReadConfig.json");val live="""{"textSize":27}"""
        val absent=ProtectedAppearanceJournalProof.proof(file)
        assertEquals(ProtectedAppearanceJournalProof.ABSENT,absent)
        val pre=ProtectedAppearanceJournalProof.Entry(file.name,absent,
            ProtectedAppearanceJournalProof.digest(live),absentBeforeLiveJson=live)
        assertTrue(ProtectedAppearanceJournalProof.valid(listOf(pre),false))
        assertFalse(ProtectedAppearanceJournalProof.valid(listOf(pre.copy(absentBeforeLiveJson="{}")),false))
        assertFalse(ProtectedAppearanceJournalProof.valid(listOf(pre.copy(owner="config.xml")),false))
        assertFalse(ProtectedAppearanceJournalProof.valid(listOf(pre,pre),false))
        val stashed=File(root,".${file.name}.backup").apply{writeText(live)}
        assertThrows(IllegalArgumentException::class.java){ProtectedAppearanceJournalProof.proof(file)}
        assertFalse(file.exists());assertEquals(live,stashed.readText())
        assertTrue(stashed.delete())
        val after="""{"textSize":31}"""
        val armed=pre.copy(after=ProtectedAppearanceJournalProof.digest(after))
        file.writeText(after)
        ProtectedAppearanceJournalProof.restoreOwnedPost(file,armed,null)
        assertFalse(file.exists())
        val other=File(root,"other").apply{writeText(live)}
        Files.createSymbolicLink(file.toPath(),other.toPath())
        assertThrows(IllegalArgumentException::class.java){ProtectedAppearanceJournalProof.proof(file)}
        assertEquals(live,other.readText())

        // Model Android's app-private filesDir alias exactly. The historic
        // typed entry spelling provably fails the existing strict hash proof;
        // only the trusted parent is resolved, never arbitrary snapshot paths.
        val parent=tmp.newFolder("actual-files").canonicalFile
        val alias=File(tmp.root,"files-alias")
        Files.createSymbolicLink(alias.toPath(),parent.toPath())
        val typedRoot=protectedAppearancePublishedJournalRoot(alias)
        assertEquals(File(parent,"restore_journal"),typedRoot)
        val typedSnapshot=File(typedRoot,"snapshot/0").apply{check(parentFile!!.mkdirs());writeText(live)}
        val aliasedRoot=File(alias,"restore_journal")
        val aliasedSnapshot=File(aliasedRoot,"snapshot/0")
        val beforeHash=ProtectedAppearanceJournalProof.digest(live)
        assertEquals(typedSnapshot,aliasedSnapshot.canonicalFile)
        assertThrows(IllegalArgumentException::class.java){
            ProtectedAppearanceJournalProof.snapshotProof(aliasedSnapshot,true)
        }
        assertEquals(beforeHash,ProtectedAppearanceJournalProof.snapshotProof(typedSnapshot,true))
        val gen="generation"
        val preparing=File(parent,".restore_journal.preparing-$gen").apply{check(mkdir())}
        File(preparing,"state.json").writeText("state")
        File(preparing,"snapshot/0").apply{check(parentFile!!.mkdirs());writeText(live)}
        val typedEntry=RestoreJournal.Entry(File(parent,"shareReadConfig.json").path,
            typedSnapshot.path,false,true)
        val proof=ProtectedAppearanceJournalProof.Entry("shareReadConfig.json",beforeHash,beforeHash)
        val typedState=RestoreJournal.State(status="appearance_prewrite",generation=gen,
            entries=arrayListOf(typedEntry),protectedAppearance=listOf(proof))
        assertTrue(restoreJournalPreparingStateIsComplete(preparing,typedRoot,typedState))
        val aliasPreparing=File(alias,preparing.name)
        assertTrue(restoreJournalPreparingCandidateSafe(alias,aliasPreparing))
        val foreign=tmp.newFolder("foreign-preparing")
        val foreignState=File(foreign,"state.json").apply{writeText("foreign")}
        val redirected=File(alias,".restore_journal.preparing-redirect")
        Files.createSymbolicLink(redirected.toPath(),foreign.toPath())
        assertFalse(restoreJournalPreparingCandidateSafe(alias,redirected))
        Files.delete(redirected.toPath())
        val candidateState=File(preparing,"state.json")
        check(candidateState.delete())
        Files.createSymbolicLink(candidateState.toPath(),foreignState.toPath())
        assertFalse(restoreJournalPreparingCandidateSafe(alias,aliasPreparing))
        Files.delete(candidateState.toPath());candidateState.writeText("state")
        for(sidecar in listOf(".state.json.staging",".state.json.backup")){
            val redirect=File(preparing,sidecar)
            Files.createSymbolicLink(redirect.toPath(),foreignState.toPath())
            assertFalse(restoreJournalPreparingCandidateSafe(alias,aliasPreparing))
            Files.delete(redirect.toPath())
        }
        assertEquals("foreign",foreignState.readText())
        val outside=File(foreign,".restore_journal.preparing-outside").apply{check(mkdir())}
        assertFalse(restoreJournalPreparingCandidateSafe(alias,outside))
        assertTrue(restoreJournalPreparingCandidateSafe(alias,aliasPreparing))
        val aliasEntry=typedEntry.copy(snapshotPath=aliasedSnapshot.path)
        assertFalse(restoreJournalPreparingStateIsComplete(preparing,typedRoot,typedState.copy(entries=arrayListOf(aliasEntry))))
        // Legacy generic recovery remains compatible with its own historical alias.
        assertTrue(restoreJournalPreparingStateIsComplete(preparing,aliasedRoot,typedState.copy(
            status="applying",entries=arrayListOf(aliasEntry),protectedAppearance=null)))
        check(typedSnapshot.delete());check(typedSnapshot.parentFile!!.delete())
        val unrelated=tmp.newFolder("unrelated").canonicalFile
        Files.createSymbolicLink(typedSnapshot.parentFile!!.toPath(),unrelated.toPath())
        assertThrows(IllegalArgumentException::class.java){protectedAppearancePublishedJournalRoot(alias)}
        Files.delete(typedSnapshot.parentFile!!.toPath())
        Files.delete(alias.toPath())
    }
}
