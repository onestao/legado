package io.legado.app.help.storage

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VerifiedBackupPublicationTest {
    @get:Rule val temp = TemporaryFolder()
    private val active = { Unit }
    private fun zip(file: File, text: String): File {
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("config.xml"))
            it.write(text.toByteArray())
            it.closeEntry()
        }
        return file
    }
    private fun sha(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun atomic(stage: File, target: File) {
        Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    @Test fun verifiedAtomicReplacementOnlyAfterCompleteNewArchive() {
        val dir = temp.newFolder("destination")
        val old = zip(File(dir, "backup.zip"), "old")
        val oldSha = sha(old)
        val source = zip(temp.newFile("new.zip"), "new")
        val proof = VerifiedBackupPublication.verifyZip(source, active)
        val result = VerifiedBackupPublication.publishFile(source, proof, dir, old.name, active) { stage, target ->
            assertEquals(oldSha, sha(target))
            assertEquals(proof.sha256, sha(stage))
            atomic(stage, target)
        }
        assertEquals("backup.zip", result.fileName)
        assertFalse(result.retainedPrevious)
        assertEquals(proof.sha256, sha(old))
        assertArrayEquals(arrayOf("backup.zip"), dir.list())
    }

    @Test fun ioFailureCancellationAndBadVerificationPreserveExactPreviousZip() {
        val dir = temp.newFolder("prior")
        val old = zip(File(dir, "backup.zip"), "old")
        val oldSha = sha(old)
        val source = zip(temp.newFile("new.zip"), "new")
        val proof = VerifiedBackupPublication.verifyZip(source, active)
        assertThrows(IOException::class.java) {
            VerifiedBackupPublication.publishFile(source, proof, dir, old.name, active) { _, _ -> throw IOException("rename failed") }
        }
        assertEquals(oldSha, sha(old))
        assertThrows(CancellationException::class.java) {
            VerifiedBackupPublication.publishFile(source, proof, dir, old.name, {
                if (dir.listFiles()!!.any { it.name.endsWith(".part") }) throw CancellationException()
            }, ::atomic)
        }
        assertEquals(oldSha, sha(old))
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedBackupPublication.publishFile(source, proof.copy(sha256 = "0".repeat(64)), dir, old.name, active, ::atomic)
        }
        assertEquals(oldSha, sha(old))
        assertArrayEquals(arrayOf("backup.zip"), dir.list())
        val invalid = temp.newFile("bad.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertThrows(IOException::class.java) { VerifiedBackupPublication.verifyZip(invalid, active) }
        assertEquals(oldSha, sha(old))
    }

    @Test fun corruptedZipCrcCannotBecomeVerifiedCandidate() {
        val data = byteArrayOf(1, 3, 5, 7)
        val file = temp.newFile("stored.zip")
        val crc = java.util.zip.CRC32().apply { update(data) }
        ZipOutputStream(file.outputStream()).use { output ->
            val entry = ZipEntry("config.xml").apply {
                method = ZipEntry.STORED; size = data.size.toLong(); compressedSize = size; this.crc = crc.value
            }
            output.putNextEntry(entry); output.write(data); output.closeEntry()
        }
        val bytes = file.readBytes()
        val start = 30 + "config.xml".length // no extra fields for this stored fixture
        assertArrayEquals(data, bytes.copyOfRange(start, start + data.size))
        bytes[start] = 42
        file.writeBytes(bytes)
        assertThrows(IllegalArgumentException::class.java) { VerifiedBackupPublication.verifyZip(file, active) }
    }

    private class FileDocuments(private val root: File) : VerifiedBackupPublication.Documents {
        val entries = linkedMapOf<String, String>()
        val opened = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        var failList = false
        var returnOldId = false
        var truncation = false
        var failDelete = false
        private var count = 0
        fun add(name: String, file: File): String {
            val id = "id" + ++count
            entries[id] = name
            file.copyTo(File(root, id))
            return id
        }
        fun path(id: String) = File(root, id)
        override fun list(): List<VerifiedBackupPublication.Document> {
            if (failList) throw IOException("permission/list")
            return entries.map { VerifiedBackupPublication.Document(it.key, it.value) }
        }
        override fun create(fileName: String): String {
            if (returnOldId) return entries.keys.first()
            val id = "id" + ++count
            entries[id] = fileName
            check(File(root, id).createNewFile())
            return id
        }
        override fun openWrite(id: String): OutputStream {
            opened.add(id)
            val output = File(root, id).outputStream()
            return if (!truncation) output else object : OutputStream() {
                override fun write(b: Int) { /* deliberately lost bytes */ }
                override fun write(b: ByteArray, off: Int, len: Int) { if (len > 0) output.write(b, off, 1) }
                override fun close() = output.close()
            }
        }
        override fun openRead(id: String): InputStream = File(root, id).inputStream()
        override fun delete(id: String): Boolean {
            deleted.add(id)
            if (failDelete) return false
            entries.remove(id)
            return File(root, id).delete()
        }
    }

    @Test fun safFirstNewAndRepeatedLatestActuallyPreserveOldAndReportDifferentNames() {
        val provider = FileDocuments(temp.newFolder("documents"))
        val first = zip(temp.newFile("one.zip"), "one")
        val p1 = VerifiedBackupPublication.verifyZip(first, active)
        val initial = VerifiedBackupPublication.publishDocument(first, p1, provider, "backup.zip", "backup2026-12-25.zip", active)
        assertEquals("backup.zip", initial.fileName)
        assertFalse(initial.retainedPrevious)
        val firstId = provider.entries.keys.first()
        val firstSha = sha(provider.path(firstId))
        val second = zip(temp.newFile("two.zip"), "two")
        val p2 = VerifiedBackupPublication.verifyZip(second, active)
        val next = VerifiedBackupPublication.publishDocument(second, p2, provider, "backup.zip", "backup2026-12-25.zip", active)
        assertTrue(next.retainedPrevious)
        assertTrue(next.fileName.startsWith("backup2026-12-25-"))
        assertEquals(firstSha, sha(provider.path(firstId)))
        val nextId = provider.entries.entries.single { it.value == next.fileName }.key
        assertEquals(p2.sha256, sha(provider.path(nextId)))
        val again = VerifiedBackupPublication.publishDocument(second, p2, provider, "backup.zip", "backup2026-12-25.zip", active)
        assertNotEquals(next.fileName, again.fileName)
        assertEquals(3, provider.entries.size)
        assertEquals(1, provider.opened.count { it == firstId })
        assertTrue(provider.deleted.isEmpty())
    }

    @Test fun safListFailureAliasAndTruncationNeverTouchOldId() {
        val provider = FileDocuments(temp.newFolder("provider-faults"))
        val oldFile = zip(temp.newFile("old.zip"), "old")
        val oldId = provider.add("backup.zip", oldFile)
        val oldSha = sha(provider.path(oldId))
        val source = zip(temp.newFile("new.zip"), "new")
        val proof = VerifiedBackupPublication.verifyZip(source, active)
        val publish = { VerifiedBackupPublication.publishDocument(source, proof, provider, "backup.zip", "backup2026-12-25.zip", active) }
        provider.failList = true
        assertThrows(IOException::class.java) { publish() }
        provider.failList = false
        provider.returnOldId = true
        assertThrows(IllegalArgumentException::class.java) { publish() }
        provider.returnOldId = false
        provider.truncation = true
        assertThrows(IllegalArgumentException::class.java) { publish() }
        assertEquals(oldSha, sha(provider.path(oldId)))
        assertFalse(oldId in provider.opened)
        assertFalse(oldId in provider.deleted)
        assertEquals(1, provider.entries.size)
    }

    @Test fun safCleanupRefusalReportsIncompleteCandidateNotSuccess() {
        val provider = FileDocuments(temp.newFolder("delete-refusal"))
        val old = zip(temp.newFile("kept.zip"), "old")
        val id = provider.add("backup.zip", old)
        val oldHash = sha(provider.path(id))
        val source = zip(temp.newFile("failed-new.zip"), "new")
        val proof = VerifiedBackupPublication.verifyZip(source, active)
        provider.truncation = true
        provider.failDelete = true
        val failure = assertThrows(IOException::class.java) {
            VerifiedBackupPublication.publishDocument(source, proof, provider, "backup.zip", "backup2026-12-25.zip", active)
        }
        assertTrue(failure.message!!.contains("请勿还原"))
        assertEquals(oldHash, sha(provider.path(id)))
        assertFalse(id in provider.deleted)
        assertEquals(2, provider.entries.size)
    }

    @Test fun safCancelDuringNewWriteKeepsPriorExactBytes() {
        val provider = FileDocuments(temp.newFolder("cancel-saf"))
        val old = zip(temp.newFile("old-cancel.zip"), "old")
        val prior = provider.add("backup.zip", old)
        val priorHash = sha(provider.path(prior))
        val source = zip(temp.newFile("new-cancel.zip"), "new")
        val proof = VerifiedBackupPublication.verifyZip(source, active)
        assertThrows(CancellationException::class.java) {
            VerifiedBackupPublication.publishDocument(source, proof, provider, "backup.zip", "backup2026-12-25.zip",
                { if (provider.opened.isNotEmpty()) throw CancellationException() })
        }
        assertEquals(priorHash, sha(provider.path(prior)))
        assertFalse(prior in provider.opened)
        assertFalse(prior in provider.deleted)
        assertEquals(setOf(prior), provider.entries.keys)
    }

    @Test fun ownedStaleCleanupWillNotFollowASymlinkOutOfItsWorkspace() {
        val files = temp.newFolder("sandbox")
        val outside = temp.newFile("outside-archive.zip").apply { writeText("foreign file") }
        val owner = OwnedBackupWorkspace.begin(files)
        val link = File(owner.payload, "link")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertFalse(owner.close())
        assertEquals("foreign file", outside.readText())
        assertTrue(Files.isSymbolicLink(link.toPath()))
        link.delete()
        assertEquals(1, OwnedBackupWorkspace.cleanupAbandoned(files))
        assertEquals("foreign file", outside.readText())
    }

    @Test fun ownedGenerationCleanupCannotDeletePreviousArchivesOrUnknownScratch() {
        val files = temp.newFolder("private")
        val external = temp.newFolder("external")
        val old = zip(File(external, "backup.zip"), "retained")
        val oldSha = sha(old)
        val restore = File(files, "restore-preview-v2").apply { mkdir() }
        val restoreArtifact = File(restore, "archive.zip").apply { writeText("restore") }
        val first = OwnedBackupWorkspace.begin(files)
        val second = OwnedBackupWorkspace.begin(files)
        first.archive.writeText("first")
        second.archive.writeText("second")
        val unknown = File(first.directory.parentFile, "job-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa").apply { mkdir() }
        File(unknown, "unknown").writeText("unowned")
        assertNotEquals(first.directory, second.directory)
        assertTrue(first.close())
        assertFalse(first.close())
        assertEquals("second", second.archive.readText())
        assertEquals(1, OwnedBackupWorkspace.cleanupAbandoned(files))
        assertFalse(second.directory.exists())
        assertEquals(0, OwnedBackupWorkspace.cleanupAbandoned(files))
        assertEquals("unowned", File(unknown, "unknown").readText())
        assertEquals(oldSha, sha(old))
        assertEquals("restore", restoreArtifact.readText())
    }

    @Test fun mutexSerializesStartupCleanupAfterOwnerFinishes() = runBlocking {
        // Pure concurrency harness for the actual helper; real Backup/App native scheduling
        // remains an integration test. No claim this is Android runtime.
        val files = temp.newFolder("serialized")
        val mutex = Mutex()
        val started = CompletableDeferred<OwnedBackupWorkspace>()
        val finish = CompletableDeferred<Unit>()
        val generation = async {
            mutex.withLock {
                val owner = OwnedBackupWorkspace.begin(files)
                owner.archive.writeText("in use")
                started.complete(owner)
                try { finish.await(); assertEquals("in use", owner.archive.readText()) }
                finally { assertTrue(owner.close()) }
            }
        }
        val owner = started.await()
        val cleanup = async { mutex.withLock { OwnedBackupWorkspace.cleanupAbandoned(files) } }
        kotlinx.coroutines.yield()
        assertFalse(cleanup.isCompleted)
        assertTrue(owner.archive.isFile)
        finish.complete(Unit)
        generation.await()
        assertEquals(0, cleanup.await())
        assertFalse(owner.directory.exists())
    }
}
