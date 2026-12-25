package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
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
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException

/** Actual protected writer, owned pending source, native shared style Config and B
 * installer callback. Synthetic archive / existing app-managed test asset only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeProtectedAppearanceContinuationTest {
    private fun <T> io(label:String,block:suspend()->T):T {
        val job=FutureTask{runBlocking{block()}}
        val worker=Thread(job,"appearance-continuation-fixture").apply{isDaemon=true;start()}
        try{repeat(1200){
            if(job.isDone)return try{job.get(2,TimeUnit.SECONDS)}catch(e:ExecutionException){throw checkNotNull(e.cause)}
            shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
        };error("Actual appearance fixture timed out: $label")}
        finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
    }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    @Test fun actualTypographyThenFontSeparateNativeAndEpubNoUnselectedReplacement() {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs=app.defaultSharedPreferences
        val out=File(app.cacheDir,"appearance-continuation-fixture").apply{mkdirs()}
        val fontRoot=File(app.externalFiles.canonicalFile,"font").apply{mkdirs()}
        val original=File(fontRoot,"fixture-shared-original.ttf")
        val bytes=File("src/main/assets/font/number.ttf").readBytes()
        val expectedSha=hash(bytes)
        val installed=File(fontRoot,"$expectedSha.ttf")
        check(!original.exists()&&!installed.exists())
        ReadBookConfig.selectLayout(false);val oldNative=ReadBookConfig.shareConfig.copy()
        ReadBookConfig.selectLayout(true);val oldEpub=ReadBookConfig.shareConfig.copy()
        try{
            prefs.edit().clear().putBoolean(PreferKey.onlyLatestBackup,true)
                .putBoolean(PreferKey.shareLayout,true).putBoolean(PreferKey.epubShareLayout,true)
                .putBoolean(PreferKey.syncBookProgress,true).putBoolean(PreferKey.syncBookProgressPlus,true).commit()
            original.writeBytes(bytes)
            ReadBookConfig.selectLayout(false);ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{
                textSize=25;lineSpacingExtra=19;paddingLeft=31;textFont=original.absolutePath
            }
            ReadBookConfig.selectLayout(true);ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{
                textSize=29;lineSpacingExtra=20;textFont=original.absolutePath
            }
            ReadBookConfig.saveLayoutFiles()
            val result=io("actual protected full"){ProtectedZipFixture.write(app,out.absolutePath)}
            val zip=File(out,result.fileName)
            assertTrue(original.delete())
            prefs.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false).commit()
            ReadBookConfig.selectLayout(false);ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{
                paddingLeft=24 // explicit local conflict, not a default value.
            }
            ReadBookConfig.selectLayout(true);ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{textSize=33}
            ReadBookConfig.saveLayoutFiles()
            val prepared=io("initial protected restore"){ProtectedZipFixture.prepare(app,zip)}
            assertFalse(io("initial safe-only"){Restore.commitPrepared(prepared,emptySet())})
            assertFalse(prefs.getBoolean(PreferKey.syncBookProgress,true));assertFalse(prefs.getBoolean(PreferKey.syncBookProgressPlus,true))
            val typ=io("authenticate retained shared style"){ProtectedZipFixture.preparePending(app,zip)}
            val textSize=typ.pendingSections.single{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName=="textSize"}
            val padding=typ.pendingSections.single{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName=="paddingLeft"}
            assertTrue(textSize.available);assertFalse(textSize.requiresOverwrite)
            assertTrue(padding.available&&padding.requiresOverwrite)
            val font=typ.pendingSections.single{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT}
            assertTrue(font.available)
            assertThrows(IllegalArgumentException::class.java){
                io("combined proof-changing scopes refused"){Restore.commitPendingSections(typ,setOf(textSize.token,font.token))}
            }
            val first=io("only selected ordinary text size"){Restore.commitPendingSections(typ,setOf(textSize.token))}
            assertEquals(1,first.appearanceFieldsApplied)
            assertTrue(Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT in first.applied)
            ReadBookConfig.selectLayout(false)
            assertEquals(25,ReadBookConfig.config.textSize);assertEquals(24,ReadBookConfig.config.paddingLeft)
            assertEquals(ReadBookConfig.Config().lineSpacingExtra,ReadBookConfig.config.lineSpacingExtra)
            assertTrue(ReadBookConfig.config.textFont.isBlank())
            assertFalse(installed.exists())
            ReadBookConfig.selectLayout(true)
            assertEquals(33,ReadBookConfig.config.textSize);assertTrue(ReadBookConfig.config.textFont.isBlank())

            val fontPreview=io("reauthenticate exact font plan after typography"){ProtectedZipFixture.preparePending(app,zip)}
            val nativeFont=fontPreview.pendingSections.single{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT}
            val epubFont=fontPreview.pendingSections.single{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_EPUB}
            assertTrue(nativeFont.available&&epubFont.available)
            val second=io("actual native font only"){Restore.commitPendingSections(fontPreview,setOf(nativeFont.token))}
            assertEquals(1,second.appearanceFieldsApplied)
            assertTrue(Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT in second.applied)
            assertTrue(installed.isFile);assertArrayEquals(bytes,installed.readBytes())
            ReadBookConfig.selectLayout(false)
            assertEquals(installed.absolutePath,ReadBookConfig.getExportConfig().textFont)
            assertEquals(25,ReadBookConfig.config.textSize);assertEquals(24,ReadBookConfig.config.paddingLeft)
            ReadBookConfig.selectLayout(true)
            assertTrue(ReadBookConfig.getExportConfig().textFont.isBlank());assertEquals(33,ReadBookConfig.config.textSize)
            val third=io("explicit manual conflict field"){ProtectedZipFixture.preparePending(app,zip)}
            assertTrue(third.pendingSections.none{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT})
            val conflict=third.pendingSections.single{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName=="paddingLeft"}
            assertTrue(conflict.available&&conflict.requiresOverwrite)
            assertEquals(1,io("explicit replace only padding"){Restore.commitPendingSections(third,setOf(conflict.token))}.appearanceFieldsApplied)
            ReadBookConfig.selectLayout(false);assertEquals(31,ReadBookConfig.config.paddingLeft)
            ReadBookConfig.selectLayout(true);assertEquals(33,ReadBookConfig.config.textSize)
            assertTrue(zip.isFile)
            val retained=io("original remains available"){Restore.pendingArchives(app)}.single()
            assertTrue(io("explicit discard"){Restore.discardPending(app,retained.id)})
            assertTrue(zip.isFile);assertTrue(installed.isFile)
        }finally{
            ReadBookConfig.selectLayout(false);ReadBookConfig.shareConfig=oldNative
            ReadBookConfig.selectLayout(true);ReadBookConfig.shareConfig=oldEpub
            ReadBookConfig.selectLayout(false);ReadBookConfig.saveLayoutFiles()
            prefs.edit().clear().commit();original.delete();out.deleteRecursively()
        }
    }
}
