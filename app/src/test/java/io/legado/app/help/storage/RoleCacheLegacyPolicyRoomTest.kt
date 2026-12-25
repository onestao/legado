package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.readaloud.speech.CharacterCastingBatch
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.utils.GSON
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** Historical actual role JSON (schema117 UUID present, policy fields absent).
 * Real mapper/Room, close/reopen and current automatic casting policy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RoleCacheLegacyPolicyRoomTest {
    @Test fun legacyUnknownBlankDoesNotOverwriteSameUuidExplicitDefaultAfterReopen(){
        val context=RuntimeEnvironment.getApplication()
        val name="legacy-role-policy-${UUID.randomUUID()}"
        fun open()=Room.databaseBuilder(context,AppDatabase::class.java,name).allowMainThreadQueries().build()
        val root=File(context.cacheDir,"legacy-role-policy-${UUID.randomUUID()}").apply{mkdirs()}
        val dir=File(root,"archive").apply{mkdir()};val q=File(root,"quarantine")
        val source=BookSource(bookSourceUrl="https://fixture.invalid/source",bookSourceName="Synthetic")
        val book=Book(bookUrl="https://fixture.invalid/book",origin=source.bookSourceUrl,name="Work",author="Author")
        val scope=BookIdentity.key(book)
        val legacy=BookCharacter(id=91,bookUrl=scope,name="Legacy blank",entityUuid=BookCharacter.newEntityUuid(),
            roleLevel=BookCharacter.ROLE_NORMAL,roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN)
        val freshUnknown=BookCharacter(id=92,bookUrl=scope,name="Unknown new",entityUuid=BookCharacter.newEntityUuid())
        val local=legacy.copy(id=201).withManualVoiceRoute("").copy(
            roleLevel=BookCharacter.ROLE_MAIN,roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
        val archiveKey="fixture historical archive password".toCharArray()
        val localKey="fixture current receipt password".toCharArray()
        try{
            ArchiveTransferCipher.fromPassword(archiveKey).use{archive->
                ArchiveTransferCipher.fromPassword(localKey).use{receipt->
                    File(dir,"bookshelf.json").writeText(GSON.toJson(listOf(book)))
                    File(dir,RestoreSourceApproval.BOOK_FILE).writeText(GSON.toJson(listOf(source)))
                    val raw=GSON.toJsonTree(listOf(legacy,freshUnknown)).asJsonArray
                    raw.forEach{it.asJsonObject.remove("voiceBindingPolicy");it.asJsonObject.remove("roleLevelSource")}
                    File(dir,Backup.bookCharactersFileName).writeText(GSON.toJson(raw))
                    val target=open()
                    try{
                        target.bookSourceDao.insert(source);target.bookDao.insert(book)
                        assertEquals(local.id,target.bookCharacterDao.insertCharacter(local))
                        val preview=RestoreSourceApproval.previewWithArchive(target,dir,q,"c".repeat(64),emptyMap<String,Any>(),
                            archive::decrypt,receipt::decrypt)
                        val mapped=RestoreSourceApproval.applyWithArchive(target,dir,q,preview,emptySet(),emptyMap<String,Any>(),
                            archive::decrypt,receipt::encrypt,receipt::decrypt)
                        val result=RestoreKnowledgeReferences.restoreWithArchive(target,dir,q,mapped,ExtendedFeatureBackup.PluginIdentityMap(),
                            emptyMap(),{emptyMap<String,Any>()},archive::decrypt,receipt::encrypt,receipt::decrypt)
                        assertNotNull(result.roles[legacy.id])
                        assertEquals(local,target.bookCharacterDao.getCharacterByUuid(legacy.entityUuid))
                        val unassigned=checkNotNull(target.bookCharacterDao.getCharacterByUuid(freshUnknown.entityUuid))
                        assertEquals(BookCharacter.VOICE_BINDING_LEGACY,unassigned.voiceBindingPolicy)
                        assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN,unassigned.roleLevelSource)
                    }finally{target.close()}
                    val reopened=open()
                    try{
                        val explicit=checkNotNull(reopened.bookCharacterDao.getCharacterByUuid(legacy.entityUuid))
                        val unknown=checkNotNull(reopened.bookCharacterDao.getCharacterByUuid(freshUnknown.entityUuid))
                        assertEquals(local,explicit);assertFalse(explicit.mayAutoAssignVoice())
                        assertTrue(unknown.mayAutoAssignVoice())
                        val plan=CharacterCastingBatch.plan(scope,reopened.bookCharacterDao.characters(scope),10){
                            SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue="1",toneID="fixture")
                        }
                        assertEquals(listOf(unknown.id),plan.entries.map{it.character.id})
                    }finally{reopened.close()}
                }
            }
        }finally{archiveKey.fill('\u0000');localKey.fill('\u0000');context.deleteDatabase(name);root.deleteRecursively()}
    }
}
