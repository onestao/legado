package io.legado.app.help.storage

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.RssSource
import io.legado.app.data.entities.Server
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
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
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual Backup caller/Room/exporter/owner/local publisher, only synthetic test data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeProtectedBackupWriterTest {
    private fun hash(file:File):ByteArray {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)}}
        return digest.digest()
    }
    // Bounded scan of all raw outer bytes incl public config; no whole archive allocation.
    private fun contains(file:File,token:String):Boolean{
        val pattern=token.toByteArray(Charsets.UTF_8)
        val buffer=ByteArray(65536+pattern.size)
        var keep=0
        file.inputStream().use{input->
            while(true){
                val n=input.read(buffer,keep,65536);if(n<0)return false
                val total=keep+n
                for(i in 0..(total-pattern.size)){
                    if(pattern.indices.all{j->buffer[i+j]==pattern[j]})return true
                }
                keep=minOf(pattern.size-1,total)
                System.arraycopy(buffer,total-keep,buffer,0,keep)
            }
        }
    }
    @Test fun actualFullAndBasicWriterPreserveOldArchiveAndNeverExposePrivateRowsOrAdvanceWrongClock(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs=app.defaultSharedPreferences
        val video=app.getSharedPreferences(VIDEO_PREF_NAME,Context.MODE_PRIVATE)
        val protectionPrefs=app.getSharedPreferences(BackupProtectionState.PREFS,Context.MODE_PRIVATE)
        val originalLocalPassword=LocalConfig.password
        val timestamp=LocalConfig.lastBackup
        val out=File(app.cacheDir,"protected-writer-fixture").apply{mkdirs()}
        val old=File(out,"backup.zip")
        ZipOutputStream(old.outputStream()).use{z->z.putNextEntry(ZipEntry("config.xml"));z.write("<map/>".toByteArray());z.closeEntry()}
        val oldHash=hash(old)
        fun <T> io(label:String,block:suspend()->T):T{
            val task=FutureTask{runBlocking{block()}}
            val worker=Thread(task,"protected-writer-fixture").apply{isDaemon=true;start()}
            try{
                repeat(1200){
                    if(task.isDone)return try{task.get(2,TimeUnit.SECONDS)}catch(e:ExecutionException){throw checkNotNull(e.cause)}
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    Thread.sleep(20)
                }
                error("Synthetic writer fixture timed out: $label")
            }finally{if(!task.isDone){task.cancel(true);worker.interrupt()}}
        }
        val password="synthetic full archive 🌏 credential".toCharArray()
        val secrets=listOf("FAKE_SOURCE_HEADER_832","FAKE_HTTP_TOKEN_721","FAKE_RSS_COOKIE_538",
            "FAKE_AI_PROMPT_409","FAKE_WEBDAV_SECRET_633","FAKE_SERVER_SECRET_551","FAKE_RULE_SCRIPT_256",
            "FAKE_MEMORY_SECRET_323","FAKE_VIDEO_PRIVATE_921","FAKE_LOCAL_PASSWORD_397")
        val bg=File(app.externalFiles,"backgroundImage/fixture-protected.png")
        var sourceKey:String?=null
        var rssKey:String?=null
        var seeded=false
        try{
            MockWebServer().use{server->
                protectionPrefs.edit().clear().commit()
                LocalConfig.password=secrets[9];LocalConfig.lastBackup=0
                prefs.edit().clear().putBoolean(PreferKey.onlyLatestBackup,true)
                    .putString(PreferKey.themeMode,"2").putInt(PreferKey.bookshelfLayout,0)
                    .putInt(PreferKey.bookshelfSort,4).putBoolean(PreferKey.hideStatusBar,true)
                    .putString(PreferKey.aiSystemPrompt,secrets[3])
                    .putString(PreferKey.webDavUrl,server.url("/private").toString())
                    .putString(PreferKey.webDavPassword,secrets[4])
                    .putStringSet("fixture_set",setOf("a","中文")).commit()
                video.edit().clear().putString("fixture_video",secrets[8]).commit()
                // Actual missing-password automatic and old manual caller, with cloud configured:
                // no workspace, target network request, old archive replacement or timestamp write.
                val work=File(app.filesDir,"backup-work-v1")
                val beforeWork=work.list()?.toSet().orEmpty()
                assertNull(io("paused auto"){Backup.runAutomaticBackupIfDue(app)})
                assertThrows(BackupProtectionRequired::class.java){
                    io("old manual missing password"){Backup.backupLocked(app,out.absolutePath,uploadCloud=true)}
                }
                assertThrows(BackupProtectionRequired::class.java){BackupProtection.Full.authorized("weak".toCharArray())}
                assertEquals(beforeWork,work.list()?.toSet().orEmpty())
                assertArrayEquals(oldHash,hash(old));assertEquals(0L,LocalConfig.lastBackup);assertEquals(0,server.requestCount)
                // Real managed appearance bytes must be included INSIDE protected inner.
                bg.parentFile!!.mkdirs()
                bg.writeBytes(File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes())
                prefs.edit().putString(PreferKey.bgImage,bg.absolutePath).commit()
                val rule=BookSource(bookSourceUrl=server.url("/book-source").toString(),bookSourceName="Fixture",
                    header="{\"Authorization\":\"${secrets[0]}\"}")
                val http=HttpTTS(id=556677,name="Fixture HTTP",url=server.url("/tts").toString(),
                    header="{\"Authorization\":\"${secrets[1]}\"}")
                val rss=RssSource(sourceUrl=server.url("/rss").toString(),sourceName="Fixture RSS",header=secrets[2])
                val script=ParagraphRule(id=556679,name="Fixture Rule",script=secrets[6])
                val serverRow=Server(id=556680,name="Fixture DAV",config="{\"password\":\"${secrets[5]}\"}")
                val memory=AiMemoryItem(memoryId="fixture-protected-writer",content=secrets[7]).let{
                    it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))}
                sourceKey=rule.bookSourceUrl;rssKey=rss.sourceUrl;seeded=true
                io("seed real room"){
                    appDb.bookSourceDao.insert(rule);appDb.httpTTSDao.insert(http);appDb.rssSourceDao.insert(rss)
                    appDb.paragraphRuleDao.insert(script);appDb.serverDao.insert(serverRow)
                    appDb.aiMemoryDao.upsertItemWithFts(memory)
                }
                var activeProof:ByteArray?=null
                val outcome=io("actual protected writer"){
                    Backup.backupLocked(app,out.absolutePath,BackupProtection.Full.authorized(password),uploadCloud=false,
                        onLocalPublished={
                            val sealed=File(Backup.zipFilePath)
                            assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(sealed))
                            activeProof=hash(sealed)
                        })
                }
                assertFalse(outcome.basicOnly)
                assertEquals("backup.zip",outcome.fileName)
                val fullHash=hash(old)
                assertArrayEquals(checkNotNull(activeProof),fullHash);assertFalse(oldHash.contentEquals(fullHash))
                assertThrows(IllegalStateException::class.java){Backup.zipFilePath}
                assertEquals(beforeWork,work.list()?.toSet().orEmpty())
                val fullTime=LocalConfig.lastBackup
                assertTrue(fullTime>0)
                for(secret in secrets)assertFalse(contains(old,secret))
                ZipFile(old).use{z->
                    assertEquals(listOf("config.xml",CompatibleProtectedBackupZip.partName(0)),z.entries().toList().map{it.name})
                    val public=BasicBackupProjection.decode(z.getInputStream(z.getEntry("config.xml")).readBytes())
                    assertEquals("2",public["themeMode"]);assertEquals(0,public["bookshelfLayout"])
                    assertFalse(public.containsKey(PreferKey.webDavPassword))
                }
                val stage=File(app.cacheDir,"protected-writer-unlock").apply{mkdirs()}
                assertThrows(java.io.IOException::class.java){CompatibleProtectedBackupZip.openVerified(old,stage,"wrong".toCharArray())}
                assertTrue(stage.list()!!.isEmpty())
                CompatibleProtectedBackupZip.openVerified(old,stage,password).use{opened->
                    val extracted=File(stage,"extracted")
                    BackupArchiveExtractor.extract(opened.file,extracted)
                    val config=BackupPreferenceXml.read(File(extracted,"config.xml"))
                    opened.verifyProjectionOf(config)
                    assertEquals(setOf("a","中文"),config["fixture_set"])
                    ArchiveTransferCipher.fromPassword(password).use{cipher->
                        assertEquals(secrets[4],cipher.decrypt(config[PreferKey.webDavPassword] as String))
                        assertTrue(cipher.decrypt(File(extracted,"servers.json").readText()).contains(secrets[5]))
                        assertTrue(cipher.decrypt(File(extracted,RestoreAiMemoryReferences.MEMORY_V1).readText()).contains(secrets[7]))
                        assertTrue(cipher.decrypt(File(extracted,RestoreExecutableRules.PARAGRAPH_V1).readText()).contains(secrets[6]))
                        assertTrue(File(extracted,RestoreIdentityPlan.HTTP_FILE).readText().contains(secrets[1]))
                        assertTrue(File(extracted,"bookSource.json").readText().contains(secrets[0]))
                        assertTrue(File(extracted,"rssSources.json").readText().contains(secrets[2]))
                        assertTrue(BackupPreferenceXml.read(File(extracted,"videoConfig.xml")).values.contains(secrets[8]))
                        val private=RestoreAiPrivateState.files.map{File(extracted,it)}.filter{it.isFile}
                        assertTrue(private.any{cipher.decrypt(it.readText()).contains(secrets[3])})
                    }
                    val appearance=File(extracted,ProtectedAppearanceAssets.DIRECTORY)
                    assertTrue(File(appearance,"manifest.json").isFile)
                    assertTrue(File(appearance,"blobs").listFiles()!!.any{hash(it).contentEquals(hash(bg))})
                    extracted.deleteRecursively()
                }
                assertTrue(stage.list()!!.isEmpty());assertArrayEquals(fullHash,hash(old))
                val basic=io("explicit local basic"){Backup.backupLocked(app,out.absolutePath,BackupProtection.BasicExplicit,uploadCloud=false)}
                assertTrue(basic.basicOnly);assertTrue(basic.fileName.startsWith("basic-backup-"))
                val basicFile=File(out,basic.fileName)
                assertEquals(CompatibleProtectedBackupZip.Format.BasicOnly,CompatibleProtectedBackupZip.detect(basicFile))
                for(secret in secrets)assertFalse(contains(basicFile,secret))
                assertArrayEquals(fullHash,hash(old));assertEquals(fullTime,LocalConfig.lastBackup)
                assertTrue(BackupProtectionState.lastBasicBackup(app)>0)
                // Explicitly unproven remote appearance must fail before publication or any cloud side effect.
                prefs.edit().putString(PreferKey.bgImage,server.url("/private-remote-background").toString()).commit()
                assertThrows(BackupAssetsPending::class.java){
                    io("partial appearance refused"){Backup.backupLocked(app,out.absolutePath,
                        BackupProtection.Full.authorized(password),uploadCloud=true)}
                }
                assertArrayEquals(fullHash,hash(old));assertEquals(fullTime,LocalConfig.lastBackup)
                assertEquals(0,server.requestCount)
                assertEquals(secrets[9],LocalConfig.password)
            }
        }finally{
            if(seeded)io("remove synthetic Room rows"){
                sourceKey?.let{appDb.bookSourceDao.delete(it)}
                rssKey?.let{appDb.rssSourceDao.delete(it)}
                appDb.httpTTSDao.get(556677)?.let{appDb.httpTTSDao.delete(it)}
                appDb.paragraphRuleDao.get(556679)?.let{appDb.paragraphRuleDao.deleteWithRelations(it)}
                appDb.serverDao.delete(556680)
                appDb.aiMemoryDao.deleteItem("fixture-protected-writer")
            }
            password.fill('\u0000');prefs.edit().clear().commit();video.edit().clear().commit()
            protectionPrefs.edit().clear().commit();LocalConfig.password=originalLocalPassword;LocalConfig.lastBackup=timestamp
            bg.delete();out.deleteRecursively()
        }
    }
}
