package io.legado.app.help.storage

import android.app.Application
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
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

/** Actual full writer and legacy dependency activation gate. Missing media
 * deliberately has no synthetic audio bytes, so native demuxer is not bypassed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBgmBackupOwnershipTest {
    @Test fun fullWriterMissingAssetPreservesPreviousAndNoRestoreActivation(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        val prefs=app.defaultSharedPreferences
        assertTrue(prefs.edit().clear().putBoolean(PreferKey.onlyLatestBackup,true)
            .putBoolean(PreferKey.aiReadAloudBgmEnabled,true).commit())
        val out=File(app.cacheDir,"bgm-old-complete").apply{mkdirs()}
        fun <T> io(label:String,block:suspend()->T):T{
            val job=FutureTask{runBlocking{block()}}
            val worker=Thread(job,"bgm-writer-worker").apply{isDaemon=true;start()}
            try{
                repeat(900){
                    if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
                }
                error("Fixture timed out: $label")
            }finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        var seededTrackId:Long?=null
        try{
            io("prior complete"){ProtectedZipFixture.write(app,out.absolutePath)}
            val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
            val bytes=zip.readBytes()
            assertTrue(prefs.edit().putBoolean(PreferKey.aiReadAloudBgmEnabled,false).commit())
            val original=io("preview prior archive"){ProtectedZipFixture.prepare(app,zip)}
            io("restore no audio approval"){Restore.commitPrepared(original,emptySet())}
            assertFalse(prefs.getBoolean(PreferKey.aiReadAloudBgmEnabled,false))
            seededTrackId=io("seed missing actual track"){
                appDb.readAloudBgmDao.insertTrack(ReadAloudBgmTrack(name="Absent fixture",assetType="bgm",
                    fileName="missing.wav",filePath=File(app.filesDir,"readAloudAudio/bgm/missing.wav").absolutePath,
                    checksum="a".repeat(32),enabled=true))
            }
            val failure=io("refuse incomplete full"){
                runCatching{ProtectedZipFixture.write(app,out.absolutePath)}.exceptionOrNull()
            }
            assertTrue("Actual full writer must refuse missing required assets",failure is BackupAssetsPending)
            assertTrue(failure?.message.orEmpty().contains("朗读配乐或音效资源待核验"))
            assertArrayEquals(bytes,zip.readBytes())
            assertEquals(1,out.listFiles()?.count{it.extension=="zip"})
            assertFalse(prefs.getBoolean(PreferKey.aiReadAloudBgmEnabled,false))
        }finally{
            seededTrackId?.let{id->io("cleanup own track"){appDb.readAloudBgmDao.deleteTracks(listOf(id))}}
            out.deleteRecursively()
        }
    }
}
