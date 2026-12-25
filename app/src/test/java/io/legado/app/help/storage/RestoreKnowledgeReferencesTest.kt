package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.utils.GSON
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RestoreKnowledgeReferencesTest {
    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
        .allowMainThreadQueries().build()
    @Test fun actualTwoRoomRolesGroupsUndoRespectStableIdentityAndOrphanNamespaces() {
        val original=db();val target=db()
        val root=createTempDirectory("mapped-knowledge").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        try {
            MockWebServer().use { a -> MockWebServer().use { b ->
                val origin=BookSource(bookSourceUrl=a.url("/source").toString(),bookSourceName="Fixture")
                val book=Book(bookUrl=a.url("/book").toString(),origin=origin.bookSourceUrl,name="Book",author="Author")
                val scope=BookIdentity.key(book)
                val http=HttpTTS(id=11,name="Original",url=a.url("/tts").toString(),
                    speakersJson="""[{"speakerName":"Voice","toneID":"voice"}]""")
                original.bookSourceDao.insert(origin);target.bookSourceDao.insert(origin)
                original.bookDao.insert(book);target.bookDao.insert(book)
                original.httpTTSDao.insert(http)
                target.httpTTSDao.insert(http.copy(id=92,name="Equivalent"),http.copy(url=b.url("/tts").toString()))
                fun route(id:Long)=GSON.toJson(mapOf("engineType" to "http","engineValue" to id.toString(),"toneID" to "voice"))
                val sourceA=BookCharacter(bookUrl=scope,name="A",entityUuid=BookCharacter.newEntityUuid(),speechRouteJson=route(11))
                sourceA.id=original.bookCharacterDao.insertCharacter(sourceA)
                val sourceB=BookCharacter(bookUrl=scope,name="B",entityUuid=BookCharacter.newEntityUuid(),
                    speechRouteJson=route(11),roleLevel=BookCharacter.ROLE_IMPORTANT,
                    roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_IMPORTED)
                sourceB.id=original.bookCharacterDao.insertCharacter(sourceB)
                original.bookCharacterDao.insertKnowledgeRelation(BookCharacterRelation(bookUrl=scope,
                    fromCharacterId=sourceA.id,toCharacterId=sourceB.id,relationName="friend"))
                val userA=sourceA.copy(id=0).withManualVoiceRoute("").copy(roleLevel=BookCharacter.ROLE_MAIN,
                    roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
                userA.id=target.bookCharacterDao.insertCharacter(userA.copy(
                    voiceBindingPolicy=BookCharacter.VOICE_BINDING_LEGACY,
                    roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN))
                val other=BookCharacter(bookUrl=scope,name="Other",entityUuid=BookCharacter.newEntityUuid())
                other.id=target.bookCharacterDao.insertCharacter(other)
                // Existing dangling character_3 may never be rebound to a new row.
                val oldLocalOrphan=other.id+1
                val localGroup=target.readAloudSpeakerGroupDao.insertGroup(ReadAloudSpeakerGroup(name="Conflict",createdAt=100))
                val localGroupOrphan=localGroup+1
                val prefs=mutableMapOf<String,Any?>(
                    PreferKey.aiChatCompanionList to """[{"id":"character_$oldLocalOrphan","type":"character","characterId":"$oldLocalOrphan","name":"Orphan"}]""",
                    PreferKey.ttsSpeakerGroupExpandedIds to """[$localGroupOrphan]""")
                // Actual store creates an independently undoable new role.
                val sourceStore=KnowledgeStore(original)
                val solo=BookCharacter(bookUrl=scope,name="Solo",entityUuid=BookCharacter.newEntityUuid(),
                    voiceBindingPolicy=BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,
                    roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
                val batch=sourceStore.commit(sourceStore.plan("Solo",scope,listOf(sourceStore.roleChange(scope,solo))))
                assertTrue(batch.applied)
                val roleMetaId=KnowledgeStore.stableRecordId(KnowledgeStore.ROLE_META,scope,sourceB.entityUuid,"fixture")
                original.knowledgeDao.put(KnowledgeStore.record(KnowledgeStore.ROLE_META,scope,roleMetaId,
                    io.legado.app.help.knowledge.KnowledgeRoleMetadata(scope,sourceB.name,
                        io.legado.app.help.knowledge.KnowledgeRole(name=sourceB.name),"fixture","",sourceB.entityUuid)))
                val relationMetaId=KnowledgeStore.stableRecordId(KnowledgeStore.RELATION_META,scope,sourceA.entityUuid,sourceB.entityUuid,"friend","fixture")
                original.knowledgeDao.put(KnowledgeStore.record(KnowledgeStore.RELATION_META,scope,relationMetaId,
                    io.legado.app.help.knowledge.KnowledgeRelationMetadata(scope,sourceA.name,sourceB.name,
                        io.legado.app.help.knowledge.KnowledgeRelation(from=sourceA.name,to=sourceB.name,name="friend"),
                        "fixture","",sourceA.entityUuid,sourceB.entityUuid)))
                val oldVoiceKey="http|11|voice|"
                val hint=io.legado.app.help.knowledge.KnowledgeVoiceHint(engine="Original",voiceId="voice",displayName="Voice",mode="online")
                val tagsId=io.legado.app.help.knowledge.KnowledgeVoiceCatalog.manualTagId(oldVoiceKey,hint)
                original.knowledgeDao.put(KnowledgeStore.record(KnowledgeStore.VOICE_TAGS,KnowledgeStore.GLOBAL_SCOPE,tagsId,
                    io.legado.app.help.knowledge.KnowledgeManualVoiceTags(oldVoiceKey,hint,listOf("fixture tag"))))
                val external=io.legado.app.help.knowledge.KnowledgeVoiceHint(engine="External catalogue",voiceId="external voice")
                val review=io.legado.app.help.knowledge.KnowledgeVoiceReview(voice=external,quality="fixture quality",metrics=mapOf("fixture" to "reference"))
                val reviewId=KnowledgeStore.stableRecordId(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE,
                    oldVoiceKey,"fixture",external.engine,external.voiceId,external.displayName)
                original.knowledgeDao.put(KnowledgeStore.record(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE,reviewId,
                    io.legado.app.help.knowledge.KnowledgeVoiceLink(oldVoiceKey,hint,review,"fixture",10L)))
                val newGroup=ReadAloudSpeakerGroup(name="NewGroup",createdAt=200)
                val groupId=original.readAloudSpeakerGroupDao.insertGroup(newGroup)
                original.readAloudSpeakerGroupDao.insertItems(listOf(ReadAloudSpeakerGroupItem(groupId=groupId,
                    engineType="http",engineValue="11",engineName="Original",speakerName="Voice",toneID="voice")))
                original.readAloudSpeakerGroupDao.insertGroup(ReadAloudSpeakerGroup(name="Conflict",createdAt=300))
                fun write(name:String,value:Any)=File(dir,name).writeText(GSON.toJson(value))
                write("bookshelf.json",original.bookDao.all);write(RestoreSourceApproval.BOOK_FILE,original.bookSourceDao.all)
                write(RestoreIdentityPlan.HTTP_FILE,original.httpTTSDao.all)
                RestoreIdentityPlan.exportEvidence(dir,encrypt,decrypt)
                write(Backup.bookCharactersFileName,original.bookCharacterDao.allCharacters())
                write(Backup.bookCharacterRelationsFileName,original.bookCharacterDao.allRelations())
                write(Backup.knowledgeRecordsFileName,original.knowledgeDao.all())
                val groups=sourceStore.groupsWithIdentityForBackup()
                write(Backup.knowledgeSpeakerGroupsFileName,groups.map{it.second})
                RestoreKnowledgeReferences.exportGroupIdentity(dir,groups,encrypt,decrypt)
                val preview=RestoreSourceApproval.preview(target,dir,q,"a".repeat(64),prefs,decrypt)
                val mapped=RestoreSourceApproval.apply(target,dir,q,preview,emptySet(),prefs,encrypt,decrypt)
                // A real user edit after source confirmation but before role
                // write wins; the mapper re-reads actual rows in its transaction.
                target.bookCharacterDao.updateCharacter(userA)
                val result=RestoreKnowledgeReferences.restore(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                    emptyMap(),{prefs},encrypt,decrypt)
                assertEquals(userA,target.bookCharacterDao.getCharacter(userA.id))
                assertEquals(other,target.bookCharacterDao.getCharacter(other.id))
                assertNull(target.bookCharacterDao.getCharacter(oldLocalOrphan))
                val restoredB=checkNotNull(target.bookCharacterDao.getCharacterByUuid(sourceB.entityUuid))
                assertEquals("92",org.json.JSONObject(restoredB.speechRouteJson).getString("engineValue"))
                assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_IMPORTED,restoredB.roleLevelSource)
                val edge=target.bookCharacterDao.getRelation(scope,userA.id,restoredB.id,"friend")
                assertNotNull(edge)
                assertNotNull(target.knowledgeDao.get(roleMetaId))
                assertNotNull(target.knowledgeDao.get(relationMetaId))
                val newVoiceKey="http|92|voice|"
                val newHint=hint.copy(engine="Equivalent")
                val newTagsId=io.legado.app.help.knowledge.KnowledgeVoiceCatalog.manualTagId(newVoiceKey,newHint)
                val restoredTags=GSON.fromJson(target.knowledgeDao.get(newTagsId)?.payload,
                    io.legado.app.help.knowledge.KnowledgeManualVoiceTags::class.java)
                assertEquals(newVoiceKey,restoredTags.localKey)
                assertEquals(listOf("fixture tag"),restoredTags.tags)
                assertNull(target.knowledgeDao.get(tagsId))
                val mappedReviewId=KnowledgeStore.stableRecordId(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE,
                    newVoiceKey,"fixture",external.engine,external.voiceId,external.displayName)
                val restoredReview=GSON.fromJson(target.knowledgeDao.get(mappedReviewId)?.payload,
                    io.legado.app.help.knowledge.KnowledgeVoiceLink::class.java)
                assertEquals(newVoiceKey,restoredReview.localKey)
                assertEquals(external,restoredReview.review.voice)
                assertEquals(review.metrics,restoredReview.review.metrics)
                val restoredSolo=checkNotNull(target.bookCharacterDao.getCharacterByUuid(solo.entityUuid))
                assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,restoredSolo.voiceBindingPolicy)
                val targetGroup=result.groups.getValue(groupId)
                assertNotEquals(localGroupOrphan,targetGroup)
                assertEquals("92",target.readAloudSpeakerGroupDao.itemsByGroup(targetGroup).single().engineValue)
                assertEquals("Conflict",target.readAloudSpeakerGroupDao.groups().single{it.id==localGroup}.name)
                assertTrue("old local conflict retained",Backup.bookCharactersFileName in result.pending)
                assertTrue(Backup.knowledgeSpeakerGroupsFileName in result.pending)
                val (expanded,complete)=RestoreKnowledgeReferences.expandedGroups("[$groupId]",prefs[PreferKey.ttsSpeakerGroupExpandedIds],result)
                assertTrue(complete)
                val expandedValues=org.json.JSONArray(expanded)
                assertTrue((0 until expandedValues.length()).map{expandedValues.getLong(it)}.containsAll(listOf(localGroupOrphan,targetGroup)))
                // Imported undo is actually executable only against its own new row.
                val targetStore=KnowledgeStore(target)
                val restoredBatch=targetStore.history(scope).single{it.id==batch.batchId}
                assertTrue(targetStore.undoConflicts(restoredBatch).isEmpty())
                assertTrue(targetStore.undo(batch.batchId,scope).applied)
                assertNull(target.bookCharacterDao.getCharacterByUuid(solo.entityUuid))
                // Same archive retry cannot undo a user's later deletion, even
                // after deadline-zero receipt rows are deliberately removed.
                target.readAloudSpeakerGroupDao.deleteItemsByGroup(targetGroup)
                target.readAloudSpeakerGroupDao.deleteGroup(targetGroup)
                val retry=RestoreKnowledgeReferences.restore(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                    emptyMap(),{prefs},encrypt,decrypt)
                assertTrue(Backup.bookCharactersFileName in retry.pending)
                assertTrue(Backup.knowledgeSpeakerGroupsFileName in retry.pending)
                assertNull(target.bookCharacterDao.getCharacterByUuid(solo.entityUuid))
                assertTrue(target.readAloudSpeakerGroupDao.groups().none{it.name=="NewGroup"})
                val prefix="restore.identity.knowledge.v1.${mapped.archiveDigest}."
                val durable=File(q,"restore-knowledge-map-v1.${mapped.archiveDigest}.pending")
                assertTrue(durable.isFile)
                assertTrue(target.cacheDao.restoreKnowledgeReceipts(prefix).isNotEmpty())
                target.cacheDao.clearDeadline(Long.MAX_VALUE)
                assertTrue(target.cacheDao.restoreKnowledgeReceipts(prefix).isNotEmpty())
                target.cacheDao.restoreKnowledgeReceipts(prefix).forEach{target.cacheDao.delete(it.key)}
                val absent=RestoreKnowledgeReferences.restore(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                    emptyMap(),{prefs},encrypt,decrypt)
                assertTrue(Backup.bookCharactersFileName in absent.pending)
                assertNull(target.bookCharacterDao.getCharacterByUuid(solo.entityUuid))
                assertTrue(target.readAloudSpeakerGroupDao.groups().none{it.name=="NewGroup"})
                // Durable marker contains no role names or raw route data.
                assertFalse(durable.readText().contains("NewGroup"))
                // A repeated archive cannot overwrite independently edited A.
                assertEquals(userA,target.bookCharacterDao.getCharacter(userA.id))
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            } }
        } finally{original.close();target.close();root.deleteRecursively()}
    }

    @Test fun oldDisabledPluginPrefsCannotInvalidateLocallySelectedEngineSpeakerOrTrust() {
        val original=db();val target=db();val root=createTempDirectory("restore-plugin-protection").toFile()
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        try {
            val owner="fixture.pkg";val code="fixture_engine";val tone="voice"
            val cert="ab".repeat(32)
            val engine=TtsVoicePackEngine(code,sourcePluginId=owner,configJson="""{"fixture":"same"}""")
            val speaker=TtsVoicePackSpeaker("speaker",code,tone,"Voice")
            original.ttsPluginDao.upsertEngine(engine);target.ttsPluginDao.upsertEngine(engine)
            original.ttsPluginDao.upsertSpeakers(listOf(speaker));target.ttsPluginDao.upsertSpeakers(listOf(speaker))
            original.ttsPluginDao.upsertTrust(TtsPluginTrust(owner,true,cert))
            target.ttsPluginDao.upsertTrust(TtsPluginTrust(owner,true,cert))
            val route=GSON.toJson(mapOf("engineType" to "plugin","engineValue" to code,"toneID" to tone))
            val manual=BookCharacter(bookUrl="fixture",name="Manual",entityUuid=BookCharacter.newEntityUuid(),speechRouteJson=route)
            manual.id=target.bookCharacterDao.insertCharacter(manual)
            val local=mapOf(PreferKey.ttsEngine to route,PreferKey.ttsPluginSpeakerPolicy to "{}",
                PreferKey.ttsDisabledPluginEngines to "[]")
            ExtendedFeatureBackup.exportAll(original,root,encrypt,decrypt)
            val pluginMap=ExtendedFeatureBackup.restoreAll(target,root,File(root,"q"),decrypt,encrypt,mapOf(owner to cert),local).pluginIdentities
            assertTrue(code in pluginMap.engineCodes)
            val incoming=mapOf(PreferKey.ttsDisabledPluginEngines to """["$owner|$code"]""",
                PreferKey.ttsPluginSpeakerPolicy to """{"$code":{"$tone":"REMOVED"}}""")
            val plan=RestoreMappedReferences.planPreferences(target,incoming,local,RestoreIdentityPlan.HttpMapping(),
                pluginMap,mapOf(owner to cert),emptySet())
            assertTrue(plan.updates.isEmpty())
            assertTrue(plan.deferred.containsAll(incoming.keys))
            assertEquals(manual,target.bookCharacterDao.getCharacter(manual.id))
            // Old trust-disabled snapshot must not revoke current actual signer.
            original.ttsPluginDao.upsertTrust(TtsPluginTrust(owner,false,cert))
            ExtendedFeatureBackup.exportAll(original,root,encrypt,decrypt)
            val report=ExtendedFeatureBackup.restoreAll(target,root,File(root,"q"),decrypt,encrypt,mapOf(owner to cert),local)
            assertTrue(target.ttsPluginDao.getTrust(owner)!!.enabled)
            assertFalse(report.complete)
            assertEquals(manual,target.bookCharacterDao.getCharacter(manual.id))
        } finally{original.close();target.close();root.deleteRecursively()}
    }
    @Test fun exhaustedNumericIdsAndReceiptWriteFailureNeverPartiallyInsert() {
        val original=db();val target=db();val root=createTempDirectory("restore-knowledge-rollback").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        try {
            val source=BookSource(bookSourceUrl="fixture://source",bookSourceName="Fixture")
            val book=Book(bookUrl="fixture://book",origin=source.bookSourceUrl,name="Book",author="Author")
            val scope=BookIdentity.key(book)
            original.bookSourceDao.insert(source);target.bookSourceDao.insert(source)
            original.bookDao.insert(book);target.bookDao.insert(book)
            val role=BookCharacter(bookUrl=scope,name="New",entityUuid=BookCharacter.newEntityUuid())
            role.id=original.bookCharacterDao.insertCharacter(role)
            val keep=BookCharacter(bookUrl=scope,name="Keep",entityUuid=BookCharacter.newEntityUuid())
            keep.id=target.bookCharacterDao.insertCharacter(keep)
            fun write(name:String,value:Any)=File(dir,name).writeText(GSON.toJson(value))
            write("bookshelf.json",original.bookDao.all);write(RestoreSourceApproval.BOOK_FILE,original.bookSourceDao.all)
            write(Backup.bookCharactersFileName,original.bookCharacterDao.allCharacters())
            val prefs=emptyMap<String,Any?>()
            val preview=RestoreSourceApproval.preview(target,dir,q,"d".repeat(64),prefs,decrypt)
            val mapped=RestoreSourceApproval.apply(target,dir,q,preview,emptySet(),prefs,encrypt,decrypt)
            // Real sqlite_sequence exhaustion cannot wrap into another character.
            target.openHelper.writableDatabase.execSQL("UPDATE sqlite_sequence SET seq=9223372036854775807 WHERE name='book_characters'")
            val exhausted=RestoreKnowledgeReferences.restore(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                emptyMap(),{prefs},encrypt,decrypt)
            assertTrue(Backup.bookCharactersFileName in exhausted.pending)
            assertEquals(listOf(keep),target.bookCharacterDao.allCharacters())
            // Force a receipt encryption verification failure; transaction must roll back.
            target.openHelper.writableDatabase.execSQL("UPDATE sqlite_sequence SET seq=1 WHERE name='book_characters'")
            val failed=RestoreKnowledgeReferences.restore(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                emptyMap(),{prefs},{it},{it})
            assertTrue(Backup.bookCharactersFileName in failed.pending)
            assertEquals(listOf(keep),target.bookCharacterDao.allCharacters())
            assertTrue(target.cacheDao.restoreKnowledgeReceipts("restore.identity.knowledge.v1.${mapped.archiveDigest}.").isEmpty())
        } finally{original.close();target.close();root.deleteRecursively()}
    }

}
