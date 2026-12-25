package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RestoreAiPrivateStateTest {
    @Test fun actualRoomMarkerConsentConflictAndDeletedPreferenceNeverResurrect() {
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        val original=Room.inMemoryDatabaseBuilder(app,AppDatabase::class.java).allowMainThreadQueries().build()
        val target=Room.inMemoryDatabaseBuilder(app,AppDatabase::class.java).allowMainThreadQueries().build()
        val root=createTempDirectory("private-ai").toFile()
        val arc=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        val digest="a".repeat(64)
        val key=PreferKey.aiSystemPrompt
        val secret="private synthetic prompt & <>"
        val local=linkedMapOf<String,Any?>()
        val source=RestoreSourceApproval.Result(RestoreIdentityPlan.HttpMapping(),emptySet(),emptySet(),
            emptySet(),emptySet(),emptySet(),emptyMap(),emptyMap(),emptySet(),true,digest)
        val knowledge=RestoreKnowledgeReferences.Result(emptySet(),emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
        fun restore(approved:Boolean,busy:Boolean=false,failCommit:Boolean=false):RestoreAiPrivateState.Result =
            RestoreAiPrivateState.restore(target,arc,q,source,knowledge,ExtendedFeatureBackup.PluginIdentityMap(),
                emptyMap(),local.toMap(),approved,encrypt,decrypt,{local.toMap()},
                {expected,updates->
                    if(failCommit||expected.any{(k,v)->local[k]!=v})false else {local.putAll(updates);true}
                },{busy})
        try {
            val originalPrefs=mapOf(key to secret)
            RestoreAiPrivateState.export(arc,originalPrefs,encrypt,decrypt)
            assertTrue(RestoreAiPrivateState.preview(arc,digest,decrypt).valid)
            assertTrue(RestoreAiPrivateState.preview(arc,digest,decrypt).present)
            assertTrue(restore(false).pendingFiles.isNotEmpty());assertTrue(local.isEmpty())
            assertTrue(restore(true,true).pendingFiles.isNotEmpty());assertTrue(local.isEmpty())
            BackupPreferenceXml.write(File(arc,"config.xml"),mapOf(key to "legacy conflict"))
            assertFalse(RestoreAiPrivateState.preview(arc,digest,decrypt).valid)
            assertTrue(restore(true).pendingFiles.isNotEmpty());assertTrue(local.isEmpty())
            File(arc,"config.xml").delete()
            val result=restore(true)
            assertTrue(result.pendingFiles.isEmpty());assertEquals(secret,local[key])
            val prefix="restore.identity.ai-state.v1.$digest."
            assertTrue(target.cacheDao.restoreKnowledgeReceipts(prefix).isNotEmpty())
            assertTrue(original.cacheDao.restoreKnowledgeReceipts(prefix).isEmpty())
            assertTrue(File(q,"restore-ai-state-map-v1.$digest.pending").isFile)
            assertFalse(File(q,"restore-ai-state-map-v1.$digest.pending").readText().contains(secret))
            local.remove(key)
            assertTrue(restore(true).pendingFiles.isNotEmpty());assertFalse(local.containsKey(key))
            val other=source.copy(archiveDigest="b".repeat(64))
            val failed=RestoreAiPrivateState.restore(target,arc,q,other,knowledge,
                ExtendedFeatureBackup.PluginIdentityMap(),emptyMap(),local.toMap(),true,encrypt,decrypt,
                {local.toMap()},{_,_->false},{false})
            assertTrue(failed.pendingFiles.isNotEmpty());assertFalse(local.containsKey(key))
            assertTrue(File(q,"restore-ai-state-map-v1.${other.archiveDigest}.pending").isFile)
            assertTrue(target.cacheDao.restoreKnowledgeReceipts("restore.identity.ai-state.v1.${other.archiveDigest}.").isEmpty())
            val blocked=RestoreAiPrivateState.restore(target,arc,q,other,knowledge,
                ExtendedFeatureBackup.PluginIdentityMap(),emptyMap(),local.toMap(),true,encrypt,decrypt,
                {local.toMap()},{_,updates->local.putAll(updates);true},{false})
            assertTrue(blocked.pendingFiles.isNotEmpty());assertFalse(local.containsKey(key))
        } finally {original.close();target.close();root.deleteRecursively()}
    }
}
