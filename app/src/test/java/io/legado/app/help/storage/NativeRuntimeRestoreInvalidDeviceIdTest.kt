package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import android.provider.Settings
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.CacheManager
import io.legado.app.help.config.LocalConfig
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

/** Actual protected archive/runtime archive and native ordinary restore with
 * synthetic invalid local device ID. No fake local AES or key padding. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRuntimeRestoreInvalidDeviceIdTest {
    @Test fun invalidDeviceKeyUnselectedRuntimeDoesNotBlockOrdinaryRestoreAndSelectedStaysPending(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        assertTrue(Settings.System.putString(app.contentResolver,Settings.Secure.ANDROID_ID,"bad"))
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        assertEquals("bad",io.legado.app.constant.AppConst.androidId)
        val prefs=app.defaultSharedPreferences
        val oldTime=LocalConfig.lastBackup
        val out=File(app.cacheDir.canonicalFile,"invalid-runtime-key-fixture").apply{mkdirs()}
        fun <T> io(label:String,block:suspend()->T):T{
            val job=FutureTask{runBlocking{block()}}
            val worker=Thread(job,"invalid-runtime-key-fixture").apply{isDaemon=true;start()}
            try{repeat(900){
                if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
            };error("Fixture timeout: $label")}
            finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        val id=101918L
        try{MockWebServer().use{server->
            val source=HttpTTS(id=id,name="Synthetic",url=server.url("/tts").toString())
            val runtimeKey="sourceVariable_${source.getKey()}"
            prefs.edit().clear().putStringSet("fixture.runtime.ordinary",setOf("a","b")).commit()
            io("seed archive variable only"){
                appDb.httpTTSDao.insert(source)
                source.putVariable("synthetic-runtime-secret")
                assertEquals("synthetic-runtime-secret",source.getVariable())
                ProtectedZipFixture.write(app,out.absolutePath)
            }
            val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
            ProtectedZipFixture.inner(zip){archive->
                val encoded=archive.getInputStream(checkNotNull(archive.getEntry(RestoreExecutableRules.RUNTIME_V2)))
                    .bufferedReader().use{it.readText()}
                assertFalse(encoded.contains("synthetic-runtime-secret"))
                assertTrue(ProtectedZipFixture.decrypt(encoded).contains("synthetic-runtime-secret"))
            }
            io("remove target runtime"){CacheManager.delete(runtimeKey);assertEquals("",source.getVariable())}
            prefs.edit().putStringSet("fixture.runtime.ordinary",setOf("old")).commit()
            val prepared=io("initial preview"){ProtectedZipFixture.prepare(app,zip)}
            assertTrue(prepared.executable.runtimePresent&&prepared.executable.runtimeValid)
            assertFalse(io("ordinary commit without runtime consent"){Restore.commitPrepared(prepared,emptySet())})
            assertEquals(setOf("a","b"),prefs.getStringSet("fixture.runtime.ordinary",null))
            io("unselected runtime stayed absent"){
                assertEquals("",source.getVariable());assertNull(appDb.cacheDao.get(runtimeKey))
            }
            val continuation=io("same original runtime preview"){ProtectedZipFixture.preparePending(app,zip)}
            val outcome=io("explicit runtime selection with invalid key"){
                Restore.commitPendingSections(continuation,setOf(continuation.executable.runtimeToken))
            }
            assertFalse(outcome.runtimeComplete)
            assertTrue(outcome.pendingReasons.any{it.contains("运行期")})
            io("invalid key cannot write even nonlogin data"){
                assertEquals("",source.getVariable());assertNull(appDb.cacheDao.get(runtimeKey))
                assertTrue(Restore.pendingArchives(app).any{it.id==continuation.preview.archiveDigest})
                assertTrue(Restore.discardPending(app,continuation.preview.archiveDigest))
            }
            // Fresh original with independently selected script definitions
            // and runtime data: invalid key must not write paragraph variables
            // even though inert, explicitly approved definitions may import.
            val secondDir=File(out,"second").apply{check(mkdir())}
            val rule=io.legado.app.data.entities.ParagraphRule(id=94155,name="Invalid key fixture rule",script="noop()")
            io("second archive with runtime-bound paragraph variable"){
                appDb.paragraphRuleDao.insert(rule)
                appDb.paragraphRuleDao.putVar(io.legado.app.data.entities.ParagraphRuleVar(rule.id,"token","synthetic-para-secret"))
                source.putVariable("synthetic-runtime-secret-second")
                ProtectedZipFixture.write(app,secondDir.absolutePath)
                appDb.paragraphRuleDao.deleteWithRelations(rule)
                CacheManager.delete(runtimeKey)
            }
            val second=checkNotNull(secondDir.listFiles()?.singleOrNull{it.extension=="zip"})
            val selected=io("second original authorized preview"){ProtectedZipFixture.prepare(app,second)}
            assertTrue(selected.executable.executablePresent&&selected.executable.executableValid&&selected.executable.runtimeValid)
            assertFalse(io("explicit initial runtime and definition consent with invalid key"){
                Restore.commitPrepared(selected,setOf(selected.executable.executableToken,selected.executable.runtimeToken))
            })
            io("definitions independent, runtime variables absent"){
                val restored=appDb.paragraphRuleDao.all().single{it.name==rule.name}
                assertNull(appDb.paragraphRuleDao.varValue(restored.id,"token"))
                assertEquals("",source.getVariable())
                assertNull(appDb.cacheDao.get(runtimeKey))
                assertTrue(Restore.pendingArchives(app).any{it.id==selected.preview.archiveDigest})
                assertTrue(Restore.discardPending(app,selected.preview.archiveDigest))
                appDb.paragraphRuleDao.deleteWithRelations(restored)
            }
            assertEquals(0,server.requestCount)
            assertTrue(zip.isFile);assertTrue(second.isFile)
        }}finally{
            io("cleanup synthetic"){appDb.httpTTSDao.get(id)?.let{source->
                CacheManager.delete("sourceVariable_${source.getKey()}");appDb.httpTTSDao.delete(source)}}
            prefs.edit().clear().commit();LocalConfig.lastBackup=oldTime;out.deleteRecursively()
        }
    }
}
