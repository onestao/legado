package io.legado.app.help.readaloud.speech

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.HttpTTS
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class HttpTtsGroupingUndoTest {
    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage
    private val store = TtsEngineMetadataStore

    private fun source(id: Long) = HttpTTS(
        id = id,
        name = "可独立命名音色$id",
        url = "https://example.invalid/speech?voice=voice$id&api_key=synthetic",
        header = "{\"Authorization\":\"synthetic\"}",
        loginUrl = "https://example.invalid/login",
        jsLib = "syntheticScript",
        enabledCookieJar = true,
        speakersJson = "[{\"toneID\":\"voice$id\",\"speakerName\":\"测试\"}]"
    )

    @Before
    fun reset() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        store.resetForTest(storage)
    }

    @Test
    fun moveFromMixedFoldersAndUndoPreservesEveryOriginalSourceAndRoute() {
        val a = source(101)
        val b = source(102)
        val c = source(103)
        val rows = mapOf(a.id to a, b.id to b, c.id to c)
        val snapshots = rows.mapValues { it.value.copy() }
        val group1 = store.moveHttpSourcesToNewGroup(listOf(a), "服务一", rows::get).getOrThrow()
        val group2 = store.moveHttpSourcesToNewGroup(listOf(b), "服务二", rows::get).getOrThrow()
        val prior = store.httpGroupMembership()
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = a.id.toString(), toneID = "voice101")
        store.saveProbeResult(a, route, HttpTtsProbeStatus.AVAILABLE, "ok")
        val probe = store.probeRecordFor(a)
        val newGroup = store.moveHttpSourcesToNewGroup(rows.values.toList(), "共同服务", rows::get).getOrThrow()
        assertEquals(setOf(newGroup.id), store.httpGroupMembership().values.toSet())
        assertTrue(store.canUndoHttpGroupingChange())
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertEquals(prior, store.httpGroupMembership())
        assertEquals(listOf(group1.id, group2.id), store.httpCustomGroups().map { it.id })
        assertNull(store.httpGroupIdOf(c.id))
        rows.forEach { (id, row) -> assertEquals(snapshots[id], row) }
        assertEquals("httpTts:101", a.getKey())
        assertEquals("101", route.engineValue)
        assertEquals("voice101", route.toneID)
        assertEquals(probe, store.probeRecordFor(a))
        assertFalse(store.canUndoHttpGroupingChange())
        assertTrue(store.undoLastHttpGroupingChange(rows::get).isFailure)
    }

    @Test
    fun createRenameMoveAndDeleteUseLatestActualEditNotNoOp() {
        val a = source(201)
        val rows = mapOf(a.id to a)
        val group = store.createHttpGroup("服务一").getOrThrow()
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertTrue(store.httpCustomGroups().isEmpty())
        assertFalse(store.canUndoHttpGroupingChange())

        val liveGroup = store.moveHttpSourcesToNewGroup(listOf(a), group.name, rows::get).getOrThrow()
        store.renameHttpGroup(liveGroup.id, "新的服务名").getOrThrow()
        store.renameHttpGroup(liveGroup.id, "新的服务名").getOrThrow() // no-op
        store.moveHttpSourcesToGroup(listOf(a), liveGroup.id, rows::get).getOrThrow() // no-op
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertEquals("服务一", store.httpCustomGroups().single().name)
        assertEquals(liveGroup.id, store.httpGroupIdOf(a.id))

        store.moveHttpSourcesToGroup(listOf(a), null, rows::get).getOrThrow()
        assertNull(store.httpGroupIdOf(a.id))
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertEquals(liveGroup.id, store.httpGroupIdOf(a.id))

        assertTrue(store.deleteHttpGroup(liveGroup.id))
        assertTrue(store.httpCustomGroups().isEmpty())
        assertNull(store.httpGroupIdOf(a.id))
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertEquals(liveGroup.id, store.httpGroupIdOf(a.id))
    }

    @Test
    fun archiveStateAndLoginAndSourceNotChangedByUndoGroupDeletion() {
        val a = source(301)
        val rows = mapOf(a.id to a)
        val group = store.moveHttpSourcesToNewGroup(listOf(a), "服务一", rows::get).getOrThrow()
        store.archiveHttpSources(listOf(a), "测试归档", rows::get).getOrThrow()
        assertFalse(store.canUndoHttpGroupingChange())
        val archiveBefore = store.archivedHttpRecords()
        assertTrue(store.deleteHttpGroup(group.id))
        store.undoLastHttpGroupingChange(rows::get).getOrThrow()
        assertEquals(archiveBefore, store.archivedHttpRecords())
        assertTrue(store.isHttpArchived(a.id))
        assertEquals(group.id, store.restoreArchivedHttpSource(a.id).getOrThrow().restoredGroupId)
        assertFalse(store.canUndoHttpGroupingChange())
        assertEquals(source(a.id).url, a.url)
        assertEquals(source(a.id).loginUrl, a.loginUrl)
        assertEquals(source(a.id).header, a.header)
        assertTrue(a.enabledCookieJar == true)
    }

    @Test
    fun missingDeletedAndReimportedSourcesCannotBeResurrectedByUndo() {
        val a = source(401)
        val b = source(402)
        val rows = mutableMapOf(a.id to a, b.id to b)
        store.moveHttpSourcesToNewGroup(listOf(a, b), "共同服务", rows::get).getOrThrow()
        store.moveHttpSourcesToGroup(listOf(a, b), null, rows::get).getOrThrow()
        rows.remove(a.id) // simulate removal before lifecycle callback reaches the store
        assertTrue(store.undoLastHttpGroupingChange(rows::get).isFailure)
        assertTrue(store.httpGroupMembership().isEmpty())
        assertFalse(store.canUndoHttpGroupingChange())
        rows[a.id] = a
        val group = store.httpCustomGroups().single()
        store.moveHttpSourcesToGroup(listOf(a), group.id, rows::get).getOrThrow()
        store.onHttpTtsDeleted(listOf(a.id))
        rows[a.id] = a.copy(url = "https://another.invalid")
        store.onHttpTtsNewlyCreated(listOf(a.id))
        assertFalse(store.canUndoHttpGroupingChange())
        assertTrue(store.undoLastHttpGroupingChange(rows::get).isFailure)
        assertNull(store.httpGroupIdOf(a.id))
    }

    @Test
    fun persistedGroupingPreferencesRestoreAndRetireSessionUndoWithoutOtherData() {
        val a = source(501)
        val rows = mapOf(a.id to a)
        val group = store.moveHttpSourcesToNewGroup(listOf(a), "旧格式兼容", rows::get).getOrThrow()
        // The application's existing preference backup copies both String keys.
        val keys = listOf(PreferKey.ttsHttpCustomGroups, PreferKey.ttsHttpGroupMembership)
        val backup = keys.associateWith { requireNotNull(storage.getString(it)) }
        assertTrue(backup.values.none { it.contains("synthetic") })
        val otherDevice = TtsEngineMetadataStore.InMemoryStorage()
        otherDevice.putStrings(backup)
        store.useStorageForTest(otherDevice)
        assertEquals(group.id, store.httpGroupIdOf(a.id))
        assertFalse(store.canUndoHttpGroupingChange())

        // Restoring over a running app must also refresh consumers and drop undo,
        // including the case where restored metadata exactly matches the last edit.
        store.renameHttpGroup(group.id, "当前修改").getOrThrow()
        val beforeVersion = store.version.value
        store.onHttpGroupingPreferencesRestored()
        otherDevice.putStrings(backup)
        store.onHttpGroupingPreferencesRestored()
        assertTrue(store.version.value > beforeVersion)
        assertEquals("旧格式兼容", store.httpCustomGroups().single().name)
        assertEquals(group.id, store.httpGroupIdOf(a.id))
        assertFalse(store.canUndoHttpGroupingChange())
        assertTrue(store.undoLastHttpGroupingChange(rows::get).isFailure)
    }

    @Test
    fun staleRecommendationCannotMoveExistingGroupedArchivedOrEditedSources() {
        val a = source(701)
        val b = source(702)
        val rows = mutableMapOf(a.id to a, b.id to b)
        val existing = store.moveHttpSourcesToNewGroup(listOf(a), "已整理服务", rows::get).getOrThrow()
        assertTrue(store.moveHttpSourcesToNewGroup(listOf(a, b), "推荐一", true, rows::get).isFailure)
        assertEquals(existing.id, store.httpGroupIdOf(a.id))
        assertNull(store.httpGroupIdOf(b.id))
        store.moveHttpSourcesToGroup(listOf(a), null, rows::get).getOrThrow()
        store.archiveHttpSources(listOf(b), "失效", rows::get).getOrThrow()
        assertTrue(store.moveHttpSourcesToNewGroup(listOf(a, b), "推荐二", true, rows::get).isFailure)
        store.restoreArchivedHttpSource(b.id).getOrThrow()
        rows[a.id] = a.copy(url = "https://another.invalid")
        assertTrue(store.moveHttpSourcesToNewGroup(listOf(a, b), "推荐三", true, rows::get).isFailure)
        assertTrue(store.moveHttpSourcesToGroup(listOf(a), existing.id, rows::get).isFailure)
        assertTrue(store.httpGroupMembership().isEmpty())
        assertEquals(listOf(existing), store.httpCustomGroups())
        val accepted = store.moveHttpSourcesToNewGroup(rows.values.toList(), "已审核推荐", true, rows::get)
            .getOrThrow()
        assertEquals(setOf(accepted.id), store.httpGroupMembership().values.toSet())
    }

    @Test
    fun externalChangesAreNeverOverwrittenEvenWithoutRestoreNotification() {
        val a = source(601)
        val rows = mapOf(a.id to a)
        store.moveHttpSourcesToNewGroup(listOf(a), "初始分组", rows::get).getOrThrow()
        storage.putString(PreferKey.ttsHttpGroupMembership, "{}")
        assertFalse(store.canUndoHttpGroupingChange())
        assertTrue(store.undoLastHttpGroupingChange(rows::get).isFailure)
        assertTrue(store.httpGroupMembership().isEmpty())
        assertEquals("初始分组", store.httpCustomGroups().single().name)
    }
}
