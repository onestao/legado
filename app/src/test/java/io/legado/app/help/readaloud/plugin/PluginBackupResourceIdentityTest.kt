package io.legado.app.help.readaloud.plugin

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.help.readaloud.speech.SpeechRoute
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.legado.app.help.storage.BackupArchiveExtractor
import io.legado.app.help.storage.Restore
import io.legado.app.utils.GSON
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class PluginBackupResourceIdentityTest {
    @Test fun savedRoutesSurviveMissingResourcesAndSameNameDoesNotRestoreIdentity() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val root = createTempDirectory("plugin_restore_fixture").toFile()
        try {
            val old = "cloud_demo_1000abcd"
            val sibling = "cloud_demo_2000abcd"
            val pack = "demo_pack_saved"
            val bookUrl = "https://fixture.invalid/book"
            val sourceRoute = SpeechRoute(engineType = "plugin", engineValue = old,
                speakerName = "同名", toneID = "voice").toJson()
            val packRoute = SpeechRoute(engineType = "plugin", engineValue = pack,
                speakerName = "同名", toneID = "voice").toJson()
            val book = Book(bookUrl = bookUrl, origin = "https://fixture.invalid",
                name = "恢复测试", durChapterIndex = 4, durChapterPos = 183)
            book.setTtsEngine(sourceRoute)
            val roles = listOf(BookCharacter(id = 7, bookUrl = bookUrl,
                name = "角色", speechRouteJson = packRoute))
            val groups = listOf(KnowledgeStore.VoiceGroupSnapshot(ReadAloudSpeakerGroup(name = "配音组"),
                listOf(ReadAloudSpeakerGroupItem(engineType = "plugin",
                    engineValue = old, speakerName = "同名", toneID = "voice"))))
            // Actual legacy ZIP layout. Fresh in-memory profile; exercise production extractor,
            // bookshelf JSON parser and KnowledgeStore restore transaction, not Android UI/prefs.
            val zip = File(root, "backup.zip")
            ZipOutputStream(zip.outputStream()).use { output ->
                mapOf("bookshelf.json" to GSON.toJson(listOf(book)),
                    "bookCharacters.json" to GSON.toJson(roles),
                    "knowledgeSpeakerGroups.json" to GSON.toJson(groups)).forEach { (name, json) ->
                    output.putNextEntry(ZipEntry(name))
                    output.write(json.toByteArray(Charsets.UTF_8))
                    output.closeEntry()
                }
            }
            val extracted = File(root, "extracted")
            BackupArchiveExtractor.extract(zip, extracted, usableSpace = 2L * 1024 * 1024 * 1024)
            Restore.forEachBookBackup(File(extracted, "bookshelf.json"), onError = { _, ex -> throw ex }) { _, row ->
                db.bookDao.insert(row)
            }
            val restoredRoles = GSON.fromJson(File(extracted, "bookCharacters.json").readText(),
                Array<BookCharacter>::class.java).toList()
            val restoredGroups = GSON.fromJson(File(extracted, "knowledgeSpeakerGroups.json").readText(),
                Array<KnowledgeStore.VoiceGroupSnapshot>::class.java).toList()
            val store = KnowledgeStore(db)
            store.restoreBackup(restoredRoles, emptyList(), emptyList(), restoredGroups)
            val dao = db.ttsPluginDao
            fun unavailable(code: String, canonical: String, offline: Boolean = false, dir: File? = null) =
                PluginRouteResources.failure(code, canonical, dao.getEngine(code), dir, offline) {
                    File(it, "model.fixture").isFile
                }
            // Even a trusted/loaded provider accepting both custom codes is not local resource evidence.
            assertNull(unavailable("cloud_demo", "cloud_demo"))
            assertNotNull(unavailable(old, "cloud_demo"))
            assertNotNull(unavailable(pack, "pack_router", true))
            dao.upsertEngine(TtsVoicePackEngine(engineCode = sibling, name = "同名",
                engineType = "plugin_instance"))
            assertNull(unavailable(sibling, "cloud_demo"))
            assertNotNull(unavailable(old, "cloud_demo"))
            dao.upsertEngine(TtsVoicePackEngine(engineCode = old, name = "同名",
                engineType = "plugin_instance"))
            assertNull(unavailable(old, "cloud_demo"))
            val packDir = File(root, pack).apply { mkdirs() }
            dao.upsertEngine(TtsVoicePackEngine(engineCode = pack, name = "同名",
                isOffline = true, packPath = packDir.absolutePath))
            assertNotNull(unavailable(pack, "pack_router", true, packDir))
            File(packDir, "model.fixture").writeText("non-audio synthetic fixture")
            assertNull(unavailable(pack, "pack_router", true, packDir))
            packDir.deleteRecursively()
            assertNotNull(unavailable(pack, "pack_router", true, packDir))
            assertEquals(sourceRoute, db.bookDao.all.single().getTtsEngine())
            assertEquals(4, db.bookDao.all.single().durChapterIndex)
            assertEquals(183, db.bookDao.all.single().durChapterPos)
            assertEquals(packRoute, db.bookCharacterDao.getCharacter(bookUrl, "角色")?.speechRouteJson)
            assertEquals(old, store.groupsForBackup().single().items.single().engineValue)
            assertTrue(dao.allTrust().isEmpty())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }
}
