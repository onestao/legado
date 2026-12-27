package io.legado.app.help.knowledge

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class KnowledgeStoreTest {
    private lateinit var db: AppDatabase
    private lateinit var store: KnowledgeStore
    private val book = "work:author/book"

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        store = KnowledgeStore(db)
    }
    @After fun close() = db.close()

    @Test fun undoPreservesOldRoleAndRouteAcrossStoreReopen() {
        val original = BookCharacter(bookUrl = book, name = "Existing", speechRouteJson = """{"toneID":"old"}""")
        db.bookCharacterDao.insertKnowledgeCharacter(original)
        val local = db.bookCharacterDao.getCharacter(book, "Existing")!!
        val changed = local.copy(biography = "added profile", updatedAt = local.updatedAt + 1)
        val added = BookCharacter(bookUrl = book, name = "New")
        val edge = BookCharacterRelation(bookUrl = book, relationName = "friend")
        val plan = store.plan("import", book, listOf(store.roleChange(book, changed, local),
            store.roleChange(book, added), store.relationChange(book, "Existing", "New", edge)))
        val result = store.commit(plan)
        assertTrue(result.applied)
        assertEquals(2, db.bookCharacterDao.characters(book).size)
        assertEquals(1, db.bookCharacterDao.relations(book).size)
        assertEquals(local.speechRouteJson, db.bookCharacterDao.getCharacter(book, local.name)?.speechRouteJson)
        val reopened = KnowledgeStore(db)
        assertEquals(1, reopened.history(book).size)
        assertTrue(reopened.undo(result.batchId, book).applied)
        assertEquals(listOf(local), db.bookCharacterDao.characters(book))
        assertTrue(db.bookCharacterDao.relations(book).isEmpty())
        assertFalse(reopened.undo(result.batchId, book).applied)
    }

    @Test fun explicitReferenceGuardOrdersDeletionAndImportWithoutChangingAnotherBook() {
        val dao = db.ttsPluginDao
        val roleDao = db.bookCharacterDao
        val wanted = io.legado.app.data.entities.TtsVoicePackEngine(engineCode="pack-a", name="Same")
        val sibling = wanted.copy(engineCode="pack-b")
        dao.upsertEngine(wanted)
        dao.upsertEngine(sibling)
        val binding = io.legado.app.help.readaloud.speech.SpeechRoute(engineType="plugin",engineValue="pack-a",toneID="same").toJson()
        val other = io.legado.app.help.readaloud.speech.SpeechRoute(engineType="plugin",engineValue="pack-b",toneID="same").toJson()
        val bookB="book-b"
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl=bookB,name="Role",speechRouteJson=other))
        val role=BookCharacter(bookUrl=book,name="Role",speechRouteJson=binding)
        val plan=store.plan("add",book,listOf(store.roleChange(book,role)))
        val snapshot=dao.getEngine(wanted.engineCode)
        val snapshotSpeakers=dao.speakersByEngine(wanted.engineCode)
        val guard={ check(io.legado.app.help.readaloud.speech.SpeechSelection.pluginRowsUnchangedAtCommit(
            db,wanted.engineCode,snapshot,snapshotSpeakers)) }
        // Delete won the transaction ordering. The confirmed plan's new reference must not be published.
        db.runInTransaction{dao.deleteEngine(wanted.engineCode)}
        assertFalse(store.commit(plan,guard).applied)
        assertNull(roleDao.getCharacter(book,"Role"))
        assertTrue(store.history(book).isEmpty())
        assertEquals(other,roleDao.getCharacter(bookB,"Role")!!.speechRouteJson)
        // Selection-first ordering. Real policy refuses the subsequent deletion.
        dao.upsertEngine(wanted)
        val applied=store.commit(plan,guard)
        assertTrue(applied.applied)
        val error=runCatching {
            db.runInTransaction {
                io.legado.app.help.readaloud.plugin.PluginEngineReferencePolicy.deleteIfUnreferenced({
                    io.legado.app.help.readaloud.plugin.PluginEngineReferencePolicy.inspect(
                        wanted.engineCode, roleDao.allCharacters().asSequence().map{
                            io.legado.app.help.readaloud.speech.SpeechRoute.fromJson(it.speechRouteJson)
                        },emptySequence(), emptySequence(),
                        io.legado.app.help.readaloud.speech.SpeechRoute(),
                        io.legado.app.help.readaloud.speech.SpeechRoute(),null
                    )
                }) { dao.deleteEngine(wanted.engineCode) }
            }
        }.exceptionOrNull()
        assertTrue(error is io.legado.app.help.readaloud.plugin.PluginEngineInUseException)
        assertNotNull(dao.getEngine(wanted.engineCode))
        assertEquals(binding,roleDao.getCharacter(book,"Role")!!.speechRouteJson)
        assertEquals(other,roleDao.getCharacter(bookB,"Role")!!.speechRouteJson)
    }

    @Test fun concurrentEditRejectsPlanWithNoHistory() {
        db.bookCharacterDao.insertKnowledgeCharacter(BookCharacter(bookUrl = book, name = "A"))
        val current = db.bookCharacterDao.getCharacter(book, "A")!!
        val plan = store.plan("fill", book, listOf(store.roleChange(book, current.copy(biography = "new"), current)))
        db.bookCharacterDao.updateCharacter(current.copy(biography = "manual"))
        assertFalse(store.commit(plan).applied)
        assertEquals("manual", db.bookCharacterDao.getCharacter(book, "A")!!.biography)
        assertTrue(store.history(book).isEmpty())
    }

    @Test fun undoDoesNotCascadeLaterRelationship() {
        val originalId = db.bookCharacterDao.insertKnowledgeCharacter(BookCharacter(bookUrl = book, name = "A"))
        val added = BookCharacter(bookUrl = book, name = "B")
        val result = store.commit(store.plan("add", book, listOf(store.roleChange(book, added))))
        assertTrue(result.applied)
        val addedId = db.bookCharacterDao.getCharacter(book, "B")!!.id
        db.bookCharacterDao.insertKnowledgeRelation(BookCharacterRelation(bookUrl = book,
            fromCharacterId = originalId, toCharacterId = addedId, relationName = "later"))
        assertFalse(store.undo(result.batchId, book).applied)
        assertNotNull(db.bookCharacterDao.getCharacter(book, "B"))
        assertEquals(1, db.bookCharacterDao.relations(book).size)
        assertEquals(0L, store.history(book).single().undoneAt)
    }

    @Test fun stableIdentityCannotOverwriteRecreatedNameAndRelation() {
        val dao = db.bookCharacterDao
        val a = BookCharacter(bookUrl = book, name = "A", entityUuid = BookCharacter.newEntityUuid())
        val b = BookCharacter(bookUrl = book, name = "B", entityUuid = BookCharacter.newEntityUuid())
        val change = store.roleChange(book, a)
        val result = store.commit(store.plan("import", book, listOf(change, store.roleChange(book,b),
            store.relationChange(book,"A","B",BookCharacterRelation(bookUrl=book,relationName="friend"),
                fromEntityUuid=a.entityUuid,toEntityUuid=b.entityUuid))))
        assertTrue(result.applied)
        val localA = dao.getCharacterByUuid(a.entityUuid)!!
        dao.deleteCharacter(localA)
        val replacementId = dao.insertCharacter(localA.copy(id=0L,entityUuid="",speechRouteJson="manual replacement"))
        val replacement = dao.getCharacter(replacementId)!!
        assertNotEquals(a.entityUuid,replacement.entityUuid)
        assertFalse(store.undo(result.batchId,book).applied)
        assertEquals("manual replacement",dao.getCharacter(replacementId)!!.speechRouteJson)
        assertNotNull(dao.getCharacterByUuid(b.entityUuid))
    }

    @Test fun sameNameInsertCannotReplaceRoleOrCascadeItsExistingEdge() {
        val dao = db.bookCharacterDao
        val a = dao.insertCharacter(BookCharacter(bookUrl=book,name="A",speechRouteJson="manual route"))
        val b = dao.insertCharacter(BookCharacter(bookUrl=book,name="B"))
        dao.insertKnowledgeRelation(BookCharacterRelation(bookUrl=book,fromCharacterId=a,toCharacterId=b,relationName="friend"))
        assertTrue(runCatching { dao.insertCharacter(BookCharacter(bookUrl=book,name="A")) }.isFailure)
        assertEquals("manual route",dao.getCharacter(a)!!.speechRouteJson)
        assertEquals(1,dao.relations(book).size)
    }

    @Test fun backupUuidRemapsBothRelationEndpointsAndHistoryAcrossDevices() {
        val a = BookCharacter(bookUrl=book,name="A",entityUuid=BookCharacter.newEntityUuid(),speechRouteJson="route")
        val b = BookCharacter(bookUrl=book,name="B",entityUuid=BookCharacter.newEntityUuid())
        val applied = store.commit(store.plan("import",book,listOf(store.roleChange(book,a),store.roleChange(book,b),
            store.relationChange(book,"A","B",BookCharacterRelation(bookUrl=book,relationName="friend"),
                fromEntityUuid=a.entityUuid,toEntityUuid=b.entityUuid))))
        assertTrue(applied.applied)
        val other=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val otherDao=other.bookCharacterDao
            otherDao.insertCharacter(BookCharacter(bookUrl="other",name="unrelated"))
            val restored=KnowledgeStore(other)
            restored.restoreBackup(db.bookCharacterDao.allCharacters(),db.bookCharacterDao.allRelations(),db.knowledgeDao.all())
            val localA=otherDao.getCharacterByUuid(a.entityUuid)!!
            val localB=otherDao.getCharacterByUuid(b.entityUuid)!!
            assertNotEquals(db.bookCharacterDao.getCharacterByUuid(a.entityUuid)!!.id,localA.id)
            assertEquals("route",localA.speechRouteJson)
            assertEquals(localA.id,otherDao.relations(book).single().fromCharacterId)
            assertEquals(localB.id,otherDao.relations(book).single().toCharacterId)
            assertTrue(restored.undo(applied.batchId,book).applied)
            assertTrue(otherDao.characters(book).isEmpty())
            assertEquals(1,otherDao.characters("other").size)
        } finally { other.close() }
    }

    @Test fun restoreConflictAndMalformedEdgeCannotPartiallyChangeExistingData() {
        val dao=db.bookCharacterDao
        val id=dao.insertCharacter(BookCharacter(bookUrl=book,name="A",speechRouteJson="manual"))
        val before=dao.getCharacter(id)!!
        val new=BookCharacter(id=1,bookUrl=book,name="B",entityUuid=BookCharacter.newEntityUuid())
        val wrong=BookCharacter(id=2,bookUrl=book,name="A",entityUuid=BookCharacter.newEntityUuid())
        assertTrue(runCatching { store.restoreBackup(listOf(new,wrong),emptyList(),emptyList()) }.isFailure)
        assertEquals(listOf(before),dao.characters(book))
        val invalid=BookCharacterRelation(bookUrl=book,fromCharacterId=1,toCharacterId=999,relationName="invalid")
        assertTrue(runCatching { store.restoreBackup(listOf(new),listOf(invalid),emptyList()) }.isFailure)
        assertEquals(listOf(before),dao.characters(book))
        store.restoreBackup(listOf(before.copy(id=90,entityUuid="",speechRouteJson="")),emptyList(),emptyList())
        assertEquals(before.entityUuid,dao.getCharacter(id)!!.entityUuid)
        assertEquals("manual",dao.getCharacter(id)!!.speechRouteJson)
    }

    @Test fun recordAndBatchBackupCanBeRestoredAndUndone() {
        val profile = KnowledgeStore.record(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE,
            KnowledgeStore.stableRecordId(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE, "voice"),
            KnowledgeVoiceReview(voice = KnowledgeVoiceHint(engine = "test", voiceId = "one")))
        val saved = store.commit(store.plan("voice import", KnowledgeStore.GLOBAL_SCOPE, listOf(store.recordChange(profile))))
        assertTrue(saved.applied)
        val backup = db.knowledgeDao.all()
        val other = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val restored = KnowledgeStore(other)
            restored.restoreRecords(backup)
            assertEquals(profile, restored.recordById(profile.id))
            assertTrue(restored.undo(saved.batchId, KnowledgeStore.GLOBAL_SCOPE).applied)
            assertNull(restored.recordById(profile.id))
        } finally { other.close() }
    }

    @Test fun invalidBackupDoesNotPartiallyRestore() {
        val good = KnowledgeStore.record(KnowledgeStore.CONDITION, KnowledgeStore.GLOBAL_SCOPE, "condition:one", "test")
        val bad = good.copy(id = "condition:two", payload = "{broken")
        assertTrue(runCatching { store.restoreRecords(listOf(good, bad)) }.isFailure)
        assertTrue(db.knowledgeDao.all().isEmpty())
    }

    @Test fun conditionsCanBeRestoredThenUndoneWithoutChangingOtherRecords() {
        val global = KnowledgeStore.GLOBAL_SCOPE
        val id = KnowledgeStore.stableRecordId(KnowledgeStore.CONDITION, global, "VOICE_REVIEWS")
        val old = KnowledgeStore.record(KnowledgeStore.CONDITION, global, id, "保留已有音色")
        db.knowledgeDao.put(old)
        val updated = old.copy(payload = "\"避免音色重复\"", updatedAt=old.updatedAt + 1)
        val applied = store.commit(store.plan("附加条件",global,listOf(store.recordChange(updated,old))))
        assertTrue(applied.applied)
        val other = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val restored = KnowledgeStore(other)
            restored.restoreRecords(db.knowledgeDao.all())
            assertEquals(updated,restored.recordById(id))
            assertTrue(restored.undo(applied.batchId,global).applied)
            assertEquals(old,restored.recordById(id))
        } finally { other.close() }
    }

    @Test fun restoredRoleHistoryUsesStableNamesNotDatabaseIds() {
        val original = BookCharacter(bookUrl = book, name = "A", speechRouteJson = """{"toneID":"original"}""")
        db.bookCharacterDao.insertKnowledgeCharacter(original)
        val before = db.bookCharacterDao.getCharacter(book, "A")!!
        val result = store.commit(store.plan("replace voice", book, listOf(
            store.roleChange(book, before.copy(speechRouteJson = """{"toneID":"replacement"}"""), before))))
        assertTrue(result.applied)
        val other = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            other.bookCharacterDao.insertKnowledgeCharacter(BookCharacter(bookUrl = "another", name = "Unrelated"))
            val copy = db.bookCharacterDao.getCharacter(book, "A")!!.copy(id = 0L)
            other.bookCharacterDao.insertKnowledgeCharacter(copy)
            assertNotEquals(before.id, other.bookCharacterDao.getCharacter(book, "A")!!.id)
            val restored = KnowledgeStore(other)
            restored.restoreRecords(db.knowledgeDao.all())
            assertTrue(restored.undo(result.batchId, book).applied)
            assertEquals(before.speechRouteJson, other.bookCharacterDao.getCharacter(book, "A")!!.speechRouteJson)
            assertNotNull(other.bookCharacterDao.getCharacter("another", "Unrelated"))
        } finally { other.close() }
    }

    @Test fun speakerGroupChangesAreReversibleAndBackedUp() {
        val group = io.legado.app.data.entities.ReadAloudSpeakerGroup(name = "青年")
        val item = io.legado.app.data.entities.ReadAloudSpeakerGroupItem(engineType = "http",
            engineValue = "123", speakerName = "A", toneID = "one")
        val snapshot = KnowledgeStore.VoiceGroupSnapshot(group, listOf(item))
        val saved = store.commit(store.plan("group voices", KnowledgeStore.GLOBAL_SCOPE, listOf(store.groupChange(snapshot))))
        assertTrue(saved.applied)
        assertEquals(1, store.groupsForBackup().size)
        val other = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val restored = KnowledgeStore(other)
            restored.restoreRecords(db.knowledgeDao.all(), store.groupsForBackup())
            assertEquals("one", restored.groupSnapshot("青年")!!.items.single().toneID)
            assertTrue(restored.undo(saved.batchId, KnowledgeStore.GLOBAL_SCOPE).applied)
            assertNull(restored.groupSnapshot("青年"))
        } finally { other.close() }
    }

    @Test fun duplicateLegacyGroupNamesRestoreWithoutOverwritingOrMultiplying() {
        val group = io.legado.app.data.entities.ReadAloudSpeakerGroup(name="同名组",createdAt=0,updatedAt=10)
        val item = io.legado.app.data.entities.ReadAloudSpeakerGroupItem(engineType="plugin",engineValue="voice",
            toneID="a",speakerName="甲",createdAt=0,updatedAt=10)
        val snapshots = listOf(KnowledgeStore.VoiceGroupSnapshot(group,listOf(item)),
            KnowledgeStore.VoiceGroupSnapshot(group.copy(sortOrder=1),listOf(item.copy(toneID="b",speakerName="乙"))))
        val record = KnowledgeStore.record(KnowledgeStore.CONDITION,KnowledgeStore.GLOBAL_SCOPE,"condition:duplicate","保留")
        store.restoreRecords(listOf(record),snapshots)
        store.restoreRecords(listOf(record),snapshots)
        assertEquals(2,db.readAloudSpeakerGroupDao.groups().size)
        assertEquals(setOf("a","b"),db.readAloudSpeakerGroupDao.items().map { it.toneID }.toSet())
        assertEquals(record,store.recordById(record.id))
        assertTrue(runCatching { store.groupSnapshot("同名组") }.isFailure)
    }

    @Test fun manualTagsDoNotReplaceExternalVoiceReviewAndAreReversible() {
        val global=KnowledgeStore.GLOBAL_SCOPE
        val identity=KnowledgeVoiceHint(engine="sample",voiceId="v")
        val external=KnowledgeStore.record(KnowledgeStore.VOICE_REVIEW,global,"voice_review:sample",
            KnowledgeVoiceLink("local",identity,KnowledgeVoiceReview(identity,metrics=mapOf("F0" to "200Hz")),"示例",1))
        db.knowledgeDao.put(external)
        val tags=KnowledgeStore.record(KnowledgeStore.VOICE_TAGS,global,"voice_tags:sample",
            KnowledgeManualVoiceTags("local",identity,listOf("旁白")))
        val saved=store.commit(store.plan("人工标签",global,listOf(store.recordChange(tags))))
        assertTrue(saved.applied)
        assertEquals(external,store.recordById(external.id))
        assertTrue(store.undo(saved.batchId,global).applied)
        assertNull(store.recordById(tags.id))
        assertEquals(external,store.recordById(external.id))
    }
    @Test fun autoFillFullBookLeaseRejectsUnselectedOccupancyChangeAndUndoRestoresBlank() {
        val roleDao=db.bookCharacterDao
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl=book,name="Blank"))
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl=book,name="Manual default",
            voiceBindingPolicy=BookCharacter.VOICE_BINDING_MANUAL_DEFAULT))
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl=book,name="Unknown",speechRouteJson="unrecognized legacy"))
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl=book,name="Existing",
            speechRouteJson="""{"engineType":"http","engineValue":"1","toneID":"old"}"""))
        roleDao.insertKnowledgeCharacter(BookCharacter(bookUrl="another",name="Other"))
        val initial=roleDao.characters(book)
        val blank=initial.single { it.name=="Blank" }
        val occupied=initial.single { it.name=="Existing" }
        val proposed=blank.copy(speechRouteJson=io.legado.app.help.readaloud.speech.SpeechRoute(
            engineType="http",engineValue="1",toneID="new",source="auto").toJson(),updatedAt=blank.updatedAt+1)
        val plan=store.plan("automatic fill",book,listOf(store.roleChange(book,proposed,blank)))
        val global=KnowledgeStore.GLOBAL_SCOPE
        val tagIdentity=KnowledgeVoiceHint(engine="sample",voiceId="v")
        val tag=KnowledgeStore.record(KnowledgeStore.VOICE_TAGS,global,"voice_tags:casting-sample",
            KnowledgeManualVoiceTags("local",tagIdentity,listOf("旁白")))
        db.knowledgeDao.put(tag)
        val metadata=store.records(KnowledgeStore.VOICE_TAGS,global).sortedBy{it.id}
        val guard={
            KnowledgeVoiceWorkflow.requireSameCastingRows(initial,roleDao.characters(book))
            KnowledgeVoiceWorkflow.requireSameCastingMetadata(metadata,store.records(KnowledgeStore.VOICE_TAGS,global))
        }
        roleDao.updateCharacter(occupied.copy(speechRouteJson=proposed.speechRouteJson,updatedAt=occupied.updatedAt+1))
        assertFalse(store.commit(plan,guard).applied)
        assertEquals(blank,roleDao.getCharacter(blank.id))
        assertTrue(store.history(book).isEmpty())
        roleDao.updateCharacter(occupied)
        db.knowledgeDao.put(KnowledgeStore.record(KnowledgeStore.VOICE_TAGS,global,tag.id,
            KnowledgeManualVoiceTags("local",tagIdentity,listOf("主角"))))
        assertFalse(store.commit(plan,guard).applied)
        assertEquals(initial,roleDao.characters(book))
        assertTrue(store.history(book).isEmpty())
        db.knowledgeDao.put(tag)
        val result=store.commit(plan,guard)
        assertTrue(result.applied)
        assertEquals(proposed,roleDao.getCharacter(blank.id))
        assertEquals(initial.filterNot{it.id==blank.id},roleDao.characters(book).filterNot{it.id==blank.id})
        assertTrue(roleDao.characters("another").single().speechRouteJson.isBlank())
        assertTrue(KnowledgeStore(db).undo(result.batchId,book).applied)
        assertEquals(initial,roleDao.characters(book))
    }

}
