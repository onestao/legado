package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.externalFiles
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.model.AutoTaskRule
import io.legado.app.service.AutoTaskService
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
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** True local archive->extract->restore path. All input is synthetic; two
 * loopback gateways merely count requests, and no upload or playback is invoked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRestoreIdentityZipTest {
    @Test fun originalZipCollisionAndMetadataNeverActivateWrongRoutesOrTasks() {
        check(System.getProperty("native.qa.resources.enabled") == "true")
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs=app.defaultSharedPreferences
        val out=File(app.cacheDir.canonicalFile,"synthetic-identity-backup").apply { mkdirs() }
        // This is the deliberately historical raw archive fixture. Robolectric
        // lacks AndroidKeyStore; use actual encrypted per-operation Store with
        // one synthetic key, never a replacement of the production provider.
        val fixtureKey=javax.crypto.KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        val pendingOwner=RestorePendingArchives.Store{fixtureKey}
        assertTrue(pendingOwner.list(app).isEmpty())
        fun <T> background(label:String, block:suspend ()->T):T {
            println("IDENTITY-ZIP $label begin");System.out.flush()
            val job=FutureTask { runBlocking { block() } }
            val worker=Thread(job,"identity-backup-fixture").apply{isDaemon=true;start()}
            try {
                repeat(600) { i ->
                    if(job.isDone) return job.get(2,TimeUnit.SECONDS).also { println("IDENTITY-ZIP $label end");System.out.flush() }
                    if(i%50==0){println("IDENTITY-ZIP $label pump $i");System.out.flush()}
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    Thread.sleep(20)
                }
                throw AssertionError("Synthetic local fixture timed out: $label")
            } finally { if(!job.isDone){job.cancel(true);worker.interrupt()} }
        }
        try {
            MockWebServer().use { a -> MockWebServer().use { b ->
                val source=HttpTTS(id=211,name="old",url=a.url("/speech").toString(),header="{\"Auth\":\"source-only\"}")
                val unknown=source.copy(id=212,url=a.url("/other").toString())
                val local=source.copy(name="keep",url=b.url("/speech").toString(),header="{\"Auth\":\"target-only\"}")
                val equivalent=source.copy(id=999,name="local equivalent")
                val exactBook=Book(bookUrl="https://fixture.invalid/book1",origin="https://fixture.invalid/source",name="New exact").apply { setTtsEngine("211") }
                val unknownBook=Book(bookUrl="https://fixture.invalid/book2",origin="https://fixture.invalid/source",name="New unknown").apply { setTtsEngine("212") }
                val localBook=Book(bookUrl="https://fixture.invalid/book3",origin="https://fixture.invalid/source",name="Existing").apply { setTtsEngine("211") }
                val imported=BookCharacter(bookUrl=localBook.bookUrl,name="Imported character",speechRouteJson="{\"engineValue\":\"211\"}")
                val importedTask=AutoTaskRule(id="fixture-task",name="Do not run",script="java.ajax('"+a.url("/task")+"')")
                val pluginPkg="io.legado.fixture.notinstalled"
                // Actual existing local file outside the managed theme directory:
                // its mere existence is not authorization to import the pointer.
                val foreignFile=File(app.cacheDir,"foreign.png").apply{writeText("different local file")}
                val localBg=File(app.externalFiles,"bg/keep.png").apply{parentFile!!.mkdirs();writeText("fixture local background")}
                ReadBookConfig.selectLayout(false)
                ReadBookConfig.configList[0].apply {
                    bgType=2;bgStr=a.url("/foreign-reader-background").toString();textSize=27
                }
                ReadBookConfig.configList[1].apply {
                    bgType=2;bgStr=foreignFile.absolutePath;textSize=25
                }
                ReadBookConfig.saveLayoutFiles()
                prefs.edit().clear().putString(PreferKey.ttsEngine,"211")
                    .putBoolean(PreferKey.autoTaskService,true)
                    .putString(PreferKey.ttsHttpGroupMembership,"{\"foreign\":[211]}")
                    .putString(PreferKey.ttsPluginSpeakerPolicy,"{}")
                    .putString(PreferKey.readMenuButtonLayout,"{\"foreign\":1}")
                    .putString(PreferKey.cloudStorageType,"webdav")
                    .putString(PreferKey.webDavUrl,b.url("/dav/").toString())
                    .putString(PreferKey.webDavAccount,"synthetic-account")
                    .putString(PreferKey.webDavPassword,"synthetic-password")
                    .putString(PreferKey.bgImage,a.url("/missing-theme-image").toString())
                    .putString(PreferKey.bgImageN,foreignFile.absolutePath)
                    .putString(PreferKey.dThemeName,"fixture-missing-theme")
                    .putString(PreferKey.dThemeDirName,"fixture-missing-theme")
                    .putString(PreferKey.topBarPackageDay,"fixture-missing-top")
                    .putString(PreferKey.navigationBarPackageDay,"fixture-missing-bottom")
                    .putStringSet("fixture_set",setOf("alpha","beta")).commit()
                background("seed source") {
                    appDb.httpTTSDao.insert(source,unknown)
                    appDb.bookSourceDao.insert(io.legado.app.data.entities.BookSource(
                        bookSourceUrl="https://fixture.invalid/source",bookSourceName="Synthetic"))
                    source.putVariable("original-runtime")
                    unknown.putVariable("unresolved-runtime")
                    appDb.bookDao.insert(exactBook,unknownBook,localBook)
                    imported.id=appDb.bookCharacterDao.insertCharacter(imported)
                    appDb.autoTaskRuleDao.insert(importedTask)
                    appDb.ttsPluginDao.upsertTrust(TtsPluginTrust(pluginPkg,true,"ab".repeat(32)))
                }
                val unsafeLayouts=ReadBookConfig.backupLayoutFiles()
                val unsafeKeys=listOf(PreferKey.bgImage,PreferKey.bgImageN,PreferKey.dThemeName,PreferKey.dThemeDirName,
                    PreferKey.topBarPackageDay,PreferKey.navigationBarPackageDay)
                val unsafePrefs=prefs.all.filterKeys{it in unsafeKeys}
                // The new complete writer must reject the original unproven refs.
                val refused=runCatching{background("unsafe full refused"){ProtectedZipFixture.write(app,out.absolutePath)}}.exceptionOrNull()
                assertTrue(refused is java.util.concurrent.ExecutionException && refused.cause is BackupAssetsPending ||
                    refused is BackupAssetsPending)
                assertTrue(out.listFiles().orEmpty().none{it.extension=="zip"})
                // Build a legitimate protected archive with safe layouts, then reconstruct
                // only a synthetic historical test fixture with the original unsafe options.
                ReadBookConfig.configList[0].apply{bgType=0;bgStr="#EEEEEE"}
                ReadBookConfig.configList[1].apply{bgType=0;bgStr="#EEEEEE"}
                ReadBookConfig.saveLayoutFiles()
                prefs.edit().also{edit->unsafeKeys.forEach{edit.remove(it)}}.commit()
                background("backup"){ProtectedZipFixture.write(app,out.absolutePath)}
                val sealed=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
                val config=File(out,"fixture-legacy-config.xml")
                ProtectedZipFixture.inner(sealed){inner->inner.getInputStream(checkNotNull(inner.getEntry("config.xml"))).use{input->config.outputStream().use{input.copyTo(it)}}}
                BackupPreferenceXml.write(config,BackupPreferenceXml.read(config)+unsafePrefs)
                val zip=File(out,"historical-identity.zip")
                ProtectedZipFixture.historical(sealed,zip,unsafeLayouts.mapValues{it.value.toByteArray(Charsets.UTF_8)}+("config.xml" to config.readBytes()))
                val legacyOriginal=File(out,"historical-original")
                BackupArchiveExtractor.extract(zip,legacyOriginal)
                ZipFile(zip).use { archive ->
                    val proof=checkNotNull(archive.getEntry(RestoreIdentityPlan.EVIDENCE_FILE))
                    assertFalse(archive.getInputStream(proof).bufferedReader().use{it.readText()}.contains("source-only"))
                    assertNull(archive.getEntry(RestoreExecutableRules.OLD_RUNTIME))
                    assertNotNull(archive.getEntry(RestoreExecutableRules.RUNTIME_V2))
                }
                val timestamp=LocalConfig.lastBackup
                prefs.edit().putString(PreferKey.ttsEngine,"211").putBoolean(PreferKey.autoTaskService,false)
                    .putString(PreferKey.ttsHttpGroupMembership,"{\"local\":[211]}")
                    .putString(PreferKey.ttsPluginSpeakerPolicy,"{\"local\":\"DISABLED\"}")
                    .putString(PreferKey.readMenuButtonLayout,"{\"local\":1}")
                    .remove(PreferKey.bgImage).remove(PreferKey.bgImageN)
                    .remove(PreferKey.dThemeName).remove(PreferKey.dThemeDirName)
                    .remove(PreferKey.topBarPackageDay).remove(PreferKey.navigationBarPackageDay)
                    .putStringSet("fixture_set",setOf("changed")).commit()
                ReadBookConfig.selectLayout(false)
                ReadBookConfig.configList[0].apply {
                    bgType=2;bgStr=localBg.absolutePath;textSize=16
                }
                ReadBookConfig.configList[1].apply {
                    bgType=0;bgStr="#123456";textSize=16
                }
                ReadBookConfig.saveLayoutFiles()
                background("target") {
                    appDb.httpTTSDao.delete(source,unknown)
                    appDb.httpTTSDao.insert(local,equivalent)
                    local.putVariable("keep-runtime")
                    appDb.bookDao.delete(exactBook,unknownBook)
                    appDb.bookDao.update(localBook.apply{setTtsEngine("999")})
                    appDb.bookCharacterDao.deleteCharacter(imported)
                    appDb.autoTaskRuleDao.delete(importedTask.id)
                    appDb.ttsPluginDao.deleteTrust(pluginPkg)
                }
                // Ignore any earlier setup intents; restore must not start tasks or playback.
                val shadow=shadowOf(app)
                while(shadow.nextStartedService != null) { /* drain */ }
                val beforeProviders=TtsPluginManager.allProviders(includeDisabled=true)
                val complete=background("restore") {
                    val prepared=ProtectedZipFixture.prepare(app,zip)
                    try{Restore.commitPreparedWithOwner(prepared,emptySet(),pendingOwner)}
                    finally{Restore.discardPrepared(prepared)}
                }
                assertFalse(complete)
                assertEquals(timestamp,LocalConfig.lastBackup)
                assertEquals("211",prefs.getString(PreferKey.ttsEngine,null))
                assertEquals("{\"local\":[211]}",prefs.getString(PreferKey.ttsHttpGroupMembership,null))
                assertEquals("{\"local\":\"DISABLED\"}",prefs.getString(PreferKey.ttsPluginSpeakerPolicy,null))
                assertEquals("{\"local\":1}",prefs.getString(PreferKey.readMenuButtonLayout,null))
                assertFalse(prefs.getBoolean(PreferKey.autoTaskService,true))
                // No missing imported pointer is applied even transiently.
                assertNull(prefs.getString(PreferKey.bgImage,null))
                assertNull(prefs.getString(PreferKey.bgImageN,null))
                ReadBookConfig.selectLayout(false)
                assertEquals(2,ReadBookConfig.configList[0].bgType)
                assertEquals(localBg.canonicalPath,ReadBookConfig.configList[0].bgStr)
                assertEquals(27,ReadBookConfig.configList[0].textSize)
                assertEquals(0,ReadBookConfig.configList[1].bgType)
                assertEquals("#123456",ReadBookConfig.configList[1].bgStr)
                assertEquals(25,ReadBookConfig.configList[1].textSize)
                assertNull(prefs.getString(PreferKey.dThemeName,null))
                assertNull(prefs.getString(PreferKey.dThemeDirName,null))
                assertNull(prefs.getString(PreferKey.topBarPackageDay,null))
                assertNull(prefs.getString(PreferKey.navigationBarPackageDay,null))
                assertEquals(setOf("alpha","beta"),prefs.getStringSet("fixture_set",null))
                background("verify") {
                    assertEquals(local,appDb.httpTTSDao.get(211))
                    assertEquals(equivalent,appDb.httpTTSDao.get(999))
                    assertNull(appDb.httpTTSDao.get(212))
                    assertEquals("keep-runtime",local.getVariable())
                    assertEquals("",equivalent.getVariable()) // noninteractive restore grants no runtime consent
                    assertEquals("999",appDb.bookDao.getBook(exactBook.bookUrl)?.getTtsEngine())
                    assertEquals("999",appDb.bookDao.getBook(localBook.bookUrl)?.getTtsEngine())
                    assertNull(appDb.bookDao.getBook(unknownBook.bookUrl))
                    assertTrue(appDb.bookCharacterDao.allCharacters().none { it.name=="Imported character" })
                    assertNull(appDb.autoTaskRuleDao.get(importedTask.id))
                    assertFalse(appDb.ttsPluginDao.getTrust(pluginPkg)!!.enabled)
                }
                assertEquals(beforeProviders,TtsPluginManager.allProviders(includeDisabled=true))
                val starts=generateSequence { shadow.nextStartedService }.toList()
                assertFalse(starts.any{it.component?.className==AutoTaskService::class.java.name ||
                    it.component?.className.orEmpty().contains("ReadAloud",ignoreCase=true)})
                val dir=File(app.filesDir,"restore-quarantine")
                listOf(RestoreIdentityPlan.HTTP_FILE,RestoreIdentityPlan.EVIDENCE_FILE,"bookshelf.json",
                    "bookCharacters.json","autoTask.json","config.xml",RestoreExecutableRules.RUNTIME_V2,ReadBookConfig.configFileName).forEach { name ->
                    val pending=File(dir,"$name.pending")
                    assertTrue("missing pending $name",pending.isFile)
                    assertFalse(pending.readText().contains("source-only"))
                    val original=File(legacyOriginal,name).readText()
                    assertEquals(original,BackupAES().decryptStr(pending.readText().split("\n",limit=3)[2]))
                }
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
                // A second original ZIP contains a truncated reader list. The
                // current valid reader file and both actual style slots survive.
                val beforeFile=File(ReadBookConfig.configFilePath).readText()
                val invalidZip=File(out,"malformed-reader.zip")
                ZipOutputStream(invalidZip.outputStream()).use { zipOut ->
                    zipOut.putNextEntry(ZipEntry(ReadBookConfig.configFileName))
                    zipOut.write("[]".toByteArray());zipOut.closeEntry()
                }
                val invalidComplete=background("malformed reader restore") {
                    val prepared=Restore.prepareLocal(app,android.net.Uri.fromFile(invalidZip))
                    try{Restore.commitPreparedWithOwner(prepared,emptySet(),pendingOwner)}finally{Restore.discardPrepared(prepared)}
                }
                assertFalse(invalidComplete)
                val retained=pendingOwner.list(app)
                assertEquals(2,retained.size)
                assertTrue(retained.all{it.state==RestorePendingArchives.State.READY})
                listOf(zip,invalidZip).forEach{original->
                    val id=java.security.MessageDigest.getInstance("SHA-256").digest(original.readBytes())
                        .joinToString(""){"%02x".format(it)}
                    val reopened=File(out,"reopened-$id.zip")
                    pendingOwner.reopen(app,id,reopened){}
                    assertArrayEquals(original.readBytes(),reopened.readBytes())
                }
                assertEquals(beforeFile,File(ReadBookConfig.configFilePath).readText())
                assertEquals(localBg.canonicalPath,ReadBookConfig.configList[0].bgStr)
                assertEquals(27,ReadBookConfig.configList[0].textSize)
                assertEquals("#123456",ReadBookConfig.configList[1].bgStr)
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            } }
        } finally {
            pendingOwner.list(app).forEach{pendingOwner.discard(app,it.id)}
            out.deleteRecursively()
        }
    }
}
