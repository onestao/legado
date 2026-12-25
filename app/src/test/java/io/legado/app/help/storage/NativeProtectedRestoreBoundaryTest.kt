package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual writer, owned stage, real Room and prefs; synthetic secrets and loopback only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeProtectedRestoreBoundaryTest {
    private fun <T> io(label:String,block:suspend()->T):T {
        val job=FutureTask{runBlocking{block()}}
        val worker=Thread(job,"protected-restore-fixture").apply{isDaemon=true;start()}
        try{
            repeat(1200){
                if(job.isDone)return try{job.get(2,TimeUnit.SECONDS)}catch(e:ExecutionException){throw checkNotNull(e.cause)}
                shadowOf(Looper.getMainLooper()).runOneTask()
                Thread.sleep(20)
            }
            error("Restore fixture timed out: $label")
        }finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
    }

    private fun app():Application {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        return app
    }

    @Test fun actualPasswordRetryAndApprovedRowsNeverActivateForeignCredentials() {
        val app=app();val prefs=app.defaultSharedPreferences
        val out=File(app.cacheDir,"owned-protected-restore-fixture").apply{mkdirs()}
        val oldPass=LocalConfig.password
        val oldTime=LocalConfig.lastBackup
        val archivePassword="Synthetic archive credential 竹".toCharArray()
        val id=675432L
        var importedId:Long?=null
        try{
            MockWebServer().use{a->MockWebServer().use{b->
                val source=HttpTTS(id=id,name="Archived synthetic",url=a.url("/tts").toString(),header="{\"Authorization\":\"fake-old-tts\"}")
                val local=source.copy(name="Local synthetic",url=b.url("/tts").toString(),header="{\"Authorization\":\"fake-local-tts\"}")
                LocalConfig.password="old-device-private-key"
                prefs.edit().clear().putString(PreferKey.webDavUrl,a.url("/dav").toString())
                    .putString(PreferKey.webDavPassword,"archived-fake-dav-password")
                    .putString(PreferKey.aiApiKey,"archived-fake-ai-key")
                    .putString(PreferKey.aiBaseUrl,a.url("/ai").toString())
                    .putString(PreferKey.aiSystemPrompt,"archived private prompt")
                    .putStringSet("fixture.restore.set",setOf("one","中文"))
                    .putBoolean(PreferKey.onlyLatestBackup,true).commit()
                io("seed archived source"){appDb.httpTTSDao.insert(source)}
                val outcome=io("actual protected writer"){
                    Backup.backupLocked(app,out.absolutePath,BackupProtection.Full.authorized(archivePassword),uploadCloud=false)
                }
                val file=File(out,outcome.fileName)
                assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(file))
                LocalConfig.password="new-device-local-key"
                prefs.edit().putString(PreferKey.webDavUrl,b.url("/dav").toString())
                    .putString(PreferKey.webDavPassword,"new-local-dav-password")
                    .putString(PreferKey.aiApiKey,"new-local-ai-key")
                    .putString(PreferKey.aiBaseUrl,b.url("/ai").toString())
                    .remove(PreferKey.aiSystemPrompt).remove("fixture.restore.set").commit()
                io("seed target collision"){appDb.httpTTSDao.insert(local)}
                var fetchCount=0
                val fetched=io("fetch exact bytes once"){
                    Restore.fetchArchive(app,true){target->fetchCount++;file.copyTo(target)}
                }
                val wrong="incorrect".toCharArray()
                assertThrows(Restore.ArchivePasswordRejected::class.java){io("wrong password"){Restore.prepareFetched(fetched,wrong)}}
                assertTrue(wrong.all{it=='\u0000'})
                assertEquals(1,fetchCount)
                assertTrue(fetched.directory.isDirectory)
                assertFalse(File(fetched.directory,"extracted").exists())
                io("preview no writes"){assertEquals(local,appDb.httpTTSDao.get(id))}
                assertFalse(prefs.contains("fixture.restore.set"))
                val supplied=archivePassword.copyOf()
                val preview=io("same fetch authentication"){Restore.prepareFetched(fetched,supplied)}
                assertTrue(supplied.all{it=='\u0000'});assertEquals(1,fetchCount)
                assertFalse(preview.allowRemoteAssets)
                assertTrue(preview.pendingReview.contains("连接与账户配置待单独确认"))
                val selected=preview.preview.rows.single{it.kind==RestoreSourceApproval.Kind.HTTP}
                assertEquals(RestoreSourceApproval.State.APPROVAL,selected.state)
                val complete=io("actual approved source and private data"){
                    Restore.commitPrepared(preview,setOf(selected.token,preview.aiPrivate.token))
                }
                assertFalse(complete) // connection settings and managed appearance are pending.
                assertFalse(fetched.directory.exists())
                assertEquals(1,fetchCount)
                assertEquals("new-device-local-key",LocalConfig.password)
                assertEquals("new-local-dav-password",prefs.getString(PreferKey.webDavPassword,null))
                assertEquals("new-local-ai-key",prefs.getString(PreferKey.aiApiKey,null))
                assertEquals(b.url("/dav").toString(),prefs.getString(PreferKey.webDavUrl,null))
                assertEquals(setOf("one","中文"),prefs.getStringSet("fixture.restore.set",null))
                assertEquals("archived private prompt",prefs.getString(PreferKey.aiSystemPrompt,null))
                io("actual remapped Room source"){
                    assertEquals(local,appDb.httpTTSDao.get(id))
                    val imported=appDb.httpTTSDao.all.single{it.id!=id && it.url==source.url}
                    importedId=imported.id
                    assertEquals(source.header,imported.header)
                }
                val pending=io("durable private pending list"){Restore.pendingArchives(app)}.single()
                assertEquals(CompatibleProtectedBackupZip.Format.Protected,pending.format)
                assertEquals(Restore.PendingArchiveState.READY,pending.state)
                val continued=io("reopen same retained bytes"){Restore.fetchPending(app,pending.id)}
                assertTrue(continued.isContinuation)
                val next=io("reauthenticate pending"){Restore.prepareFetched(continued,archivePassword.copyOf())}
                assertTrue(next.isContinuation)
                assertFalse(next.aiPrivate.present)
                assertThrows(IllegalArgumentException::class.java){
                    io("whole restore replay refused"){Restore.commitPrepared(next,emptySet())}
                }
                io("cancel pending preview"){Restore.discardPrepared(next)}
                assertEquals(1,io("retention survives preview cancellation"){Restore.pendingArchives(app)}.size)
                assertTrue(io("explicit pending discard"){Restore.discardPending(app,pending.id)})
                assertTrue(file.isFile)
                io("discard leaves real imported and local source"){
                    assertEquals(local,appDb.httpTTSDao.get(id))
                    assertNotNull(appDb.httpTTSDao.get(checkNotNull(importedId)))
                }
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            }}
        }finally{
            archivePassword.fill('\u0000')
            io("cleanup fixture"){appDb.httpTTSDao.get(id)?.let{appDb.httpTTSDao.delete(it)}
                importedId?.let{appDb.httpTTSDao.get(it)}?.let{appDb.httpTTSDao.delete(it)}}
            prefs.edit().clear().commit();LocalConfig.password=oldPass;LocalConfig.lastBackup=oldTime
            out.deleteRecursively()
        }
    }

    @Test fun basicAndLegacyOrdinarySettingsRetainPopulatedCredentialsAndData() {
        val app=app();val prefs=app.defaultSharedPreferences
        val out=File(app.cacheDir,"basic-legacy-restore-fixture").apply{mkdirs()}
        val oldTime=LocalConfig.lastBackup
        val oldPassword=LocalConfig.password
        val local=HttpTTS(id=998876L,name="Keep local",url="https://fixture.invalid/tts")
        // Robolectric does not provide AndroidKeyStore. Explicit immutable
        // operation owner uses the actual retention codec/receipt implementation
        // with one isolated synthetic JCE key, never the production fallback.
        val fixtureKey=javax.crypto.KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        val pendingOwner=RestorePendingArchives.Store{fixtureKey}
        assertTrue(pendingOwner.list(app).isEmpty())
        try{
            prefs.edit().clear().putString(PreferKey.webDavPassword,"keep-credential")
                .putString(PreferKey.aiApiKey,"keep-ai").putString("fixture.other","keep unrelated")
                .putString(PreferKey.themeMode,"0").commit()
            io("seed local"){appDb.httpTTSDao.insert(local)}
            LocalConfig.lastBackup=123L
            val basic=CompatibleProtectedBackupZip.sealBasic(out,mapOf("themeMode" to "2"))
            basic.use{archive->
                val fetched=io("basic fetch"){Restore.fetchLocal(app,Uri.fromFile(archive.file))}
                val prepared=io("basic preview"){Restore.prepareFetched(fetched)}
                assertEquals(mapOf("themeMode" to "2"),prepared.basicProjection)
                assertEquals("0",prefs.getString(PreferKey.themeMode,null))
                assertTrue(io("basic commit"){Restore.commitPrepared(prepared,emptySet())})
                assertEquals("2",prefs.getString(PreferKey.themeMode,null))
            }
            assertEquals(123L,LocalConfig.lastBackup)
            val legacy=File(out,"historical.zip")
            val config=File(out,"config.xml")
            // Actual old preference XML compatibility, with a distinct legitimately short
            // historical archive password and no new strong-password policy on reading.
            ArchiveTransferCipher.fromPassword(charArrayOf('x')).use{cipher->
                BackupPreferenceXml.write(config,mapOf(PreferKey.themeMode to "1","fixture.legacy" to setOf("a","b"),
                    PreferKey.webDavPassword to cipher.encrypt("foreign-legacy-password"),PreferKey.aiApiKey to "foreign-legacy-ai"))
            }
            ZipOutputStream(legacy.outputStream()).use{zip->zip.putNextEntry(ZipEntry("config.xml"));config.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
            LocalConfig.password="different-local-password"
            val fetched=io("legacy fetch"){Restore.fetchLocal(app,Uri.fromFile(legacy))}
            val prepared=io("legacy preview"){Restore.prepareFetched(fetched,charArrayOf('x'))}
            assertEquals(CompatibleProtectedBackupZip.Format.LegacyZip,prepared.format)
            assertFalse(io("legacy partial"){Restore.commitPreparedWithOwner(prepared,emptySet(),pendingOwner)})
            assertEquals("1",prefs.getString(PreferKey.themeMode,null))
            assertEquals(setOf("a","b"),prefs.getStringSet("fixture.legacy",null))
            assertEquals("keep-credential",prefs.getString(PreferKey.webDavPassword,null))
            assertEquals("keep-ai",prefs.getString(PreferKey.aiApiKey,null))
            assertEquals("keep unrelated",prefs.getString("fixture.other",null))
            assertEquals("different-local-password",LocalConfig.password)
            io("verify populated local"){assertEquals(local,appDb.httpTTSDao.get(local.id))}
            val emptyLegacy=File(out,"empty-password-historical.zip")
            ArchiveTransferCipher.fromPassword(charArrayOf()).use{cipher->
                BackupPreferenceXml.write(config,mapOf("fixture.empty.legacy" to true,
                    PreferKey.webDavPassword to cipher.encrypt("foreign-empty-legacy-password")))
            }
            ZipOutputStream(emptyLegacy.outputStream()).use{zip->zip.putNextEntry(ZipEntry("config.xml"))
                config.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
            val empty=io("explicit empty old password"){Restore.prepareFetched(Restore.fetchLocal(app,Uri.fromFile(emptyLegacy)),charArrayOf())}
            assertEquals(CompatibleProtectedBackupZip.Format.LegacyZip,empty.format)
            // Previous unresolved config.pending may prevent saving a second same-name
            // pending section; original archive must survive and local credential never change.
            assertFalse(io("empty historical commit"){Restore.commitPreparedWithOwner(empty,emptySet(),pendingOwner)})
            assertTrue(prefs.getBoolean("fixture.empty.legacy",false))
            assertEquals("keep-credential",prefs.getString(PreferKey.webDavPassword,null))
            assertTrue(emptyLegacy.isFile)
            val tasks=pendingOwner.list(app)
            assertEquals(2,tasks.size)
            assertTrue(tasks.all{it.state==RestorePendingArchives.State.READY})
            listOf(legacy,emptyLegacy).forEach { original ->
                val digest=java.security.MessageDigest.getInstance("SHA-256").digest(original.readBytes())
                    .joinToString(""){"%02x".format(it)}
                val reopened=File(out,"reopened-$digest.zip")
                pendingOwner.reopen(app,digest,reopened){}
                assertArrayEquals(original.readBytes(),reopened.readBytes())
            }
        }finally{
            pendingOwner.list(app).forEach{pendingOwner.discard(app,it.id)}
            io("cleanup"){appDb.httpTTSDao.delete(local)}
            prefs.edit().clear().commit();LocalConfig.lastBackup=oldTime;LocalConfig.password=oldPassword;out.deleteRecursively()
        }
    }
}
