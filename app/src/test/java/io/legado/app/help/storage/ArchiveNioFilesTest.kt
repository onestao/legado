package io.legado.app.help.storage

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ArchiveNioFilesTest {
    private fun withRoot(block:(File)->Unit) {
        val root=Files.createTempDirectory("verified-archive-files").toFile().canonicalFile
        try{block(root)}finally{root.deleteRecursively()}
    }
    @Test fun exactAtomicMovePreservesPreviousOnRejectedNonReplacementAndSyncsDirectory()=withRoot{root->
        val old=File(root,"target").apply{writeText("old")}
        val next=File(root,"source").apply{writeText("new")}
        assertThrows(IllegalArgumentException::class.java){ArchiveNioFiles.move(next,old)}
        assertEquals("old",old.readText());assertEquals("new",next.readText())
        ArchiveNioFiles.move(next,old,replace=true)
        assertFalse(next.exists()); assertEquals("new",old.readText())
        ArchiveNioFiles.syncDirectory(root)
        val stage=File(root,"stage").apply{mkdir();File(this,"payload").writeText("exact")}
        val target=File(root,"owner")
        ArchiveNioFiles.syncDirectory(stage)
        ArchiveNioFiles.move(stage,target)
        ArchiveNioFiles.syncDirectory(root)
        assertEquals("exact",File(target,"payload").readText())
        assertFalse(stage.exists())
    }
    @Test fun rejectsSymlinksAndCrossDirectoryWithoutMutatingPrevious()=withRoot{root->
        val old=File(root,"target").apply{writeText("old")}
        val next=File(root,"source").apply{writeText("new")}
        val alias=File(root,"alias")
        Files.createSymbolicLink(alias.toPath(),old.toPath())
        assertThrows(IllegalArgumentException::class.java){ArchiveNioFiles.move(next,alias,replace=true)}
        assertThrows(IllegalArgumentException::class.java){ArchiveNioFiles.move(alias,next,replace=true)}
        val other=File(root,"other").apply{mkdir()}
        assertThrows(IllegalArgumentException::class.java){ArchiveNioFiles.move(next,File(other,"nested"))}
        val dirAlias=File(root,"dir-alias")
        Files.createSymbolicLink(dirAlias.toPath(),other.toPath())
        assertThrows(IllegalArgumentException::class.java){ArchiveNioFiles.syncDirectory(dirAlias)}
        assertEquals("old",old.readText());assertEquals("new",next.readText())
    }
    @Test fun actualZipPublicationKeepsPreviousOnPrecommitErrorAndVerifiesFinalBytes()=withRoot{root->
        val source=File(root,"source.zip")
        ZipOutputStream(source.outputStream()).use { out->
            out.putNextEntry(ZipEntry("fixture"));out.write("synthetic".toByteArray());out.closeEntry()
        }
        val proof=VerifiedBackupPublication.verifyZip(source,{})
        val target=File(root,"backup.zip").apply{writeText("previous")}
        assertThrows(java.io.IOException::class.java) {
            VerifiedBackupPublication.publishFile(source,proof,root,"backup.zip",{}){_,_->throw java.io.IOException("precommit")}
        }
        assertEquals("previous",target.readText())
        // Simulate faulty filesystem callback after commit, preserving its distinct
        // uncertainty classification (not claiming previous archive retained).
        assertThrows(BackupPublicationUncertain::class.java) {
            VerifiedBackupPublication.publishFile(source,proof,root,"backup.zip",{}){stage,dest->
                ArchiveNioFiles.move(stage,dest,replace=true)
                dest.writeText("changed after commit")
            }
        }
        assertEquals("changed after commit",target.readText())
        assertThrows(BackupPublicationUncertain::class.java) {
            VerifiedBackupPublication.publishFile(source,proof,root,"backup.zip",{}){stage,dest->
                ArchiveNioFiles.move(stage,dest,replace=true)
                throw java.io.IOException("owner identity changed after syscall")
            }
        }
        assertArrayEquals(source.readBytes(),target.readBytes())
        val result=VerifiedBackupPublication.publishFile(source,proof,root,"backup.zip",{}){stage,dest->
            ArchiveNioFiles.move(stage,dest,replace=true)
        }
        assertEquals(proof,result.proof)
        assertArrayEquals(source.readBytes(),target.readBytes())
    }
    @Test fun diagnosticNeverEmbedsRawExceptionMessageOrCause() {
        val error=java.io.IOException("synthetic-sensitive-value")
        val failure=BackupGenerationFailed(BackupGenerationStage.EXTENDED,BackupFailureCategory.of(error))
        assertTrue(failure.message!!.contains("[EXTENDED/IO]"))
        assertFalse(failure.message!!.contains("synthetic-sensitive-value"))
        assertNull(failure.cause)
    }
}
