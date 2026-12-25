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
    }
}
