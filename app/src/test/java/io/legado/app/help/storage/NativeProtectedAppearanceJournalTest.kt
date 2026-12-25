package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AtomicTextFileStore
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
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

/** Actual journal files, actual owner objects and actual verified file store;
 * restart fixture discards only volatile journal ownership, not durable state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeProtectedAppearanceJournalTest {
    private fun forgetProcessOwner() {
        val field=RestoreJournal::class.java.getDeclaredField("activeRestoreGeneration").apply{isAccessible=true}
        field.set(RestoreJournal,null)
    }
    private fun fixture(block:(Application,File,File)->Unit) {
        assertEquals("true",System.getProperty("native.qa.resources.enabled"))
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val journal=File(app.filesDir,"restore_journal")
        assertFalse(journal.exists())
        val native=File(app.filesDir.canonicalFile,ReadBookConfig.shareConfigFileName)
        val epub=File(app.filesDir.canonicalFile,ReadBookConfig.epubShareConfigFileName)
        assertEquals(File(ReadBookConfig.shareConfigFilePath).canonicalFile,native)
        assertEquals(File(ReadBookConfig.epubShareConfigFilePath).canonicalFile,epub)
        val old=mapOf(native to native.takeIf{it.isFile}?.readBytes(),epub to epub.takeIf{it.isFile}?.readBytes())
        val originalMode=ReadBookConfig.usingEpubLayout
        try {
            for((file,size) in listOf(native to 20,epub to 21))file.writeText(GSON.toJson(ReadBookConfig.Config(textSize=size)))
            ReadBookConfig.initShareConfig()
            block(app,native,epub)
        } finally {
            // Isolated fixture only. Preserve/inspect conflict before deleting own
            // synthetic journal; never use this cleanup in production.
            forgetProcessOwner();journal.deleteRecursively()
            old.forEach{(file,bytes)->bytes?.let(file::writeBytes)?:file.delete()}
            ReadBookConfig.initShareConfig();ReadBookConfig.selectLayout(originalMode)
        }
    }
    private fun choose(file:File,size:Int):ReadBookConfig.ProtectedTypographySelection {
        val source=GSON.toJson(ReadBookConfig.Config(textSize=size))
        val preview=ReadBookConfig.previewProtectedSharedTypography(file.name,source)
        assertFalse(preview.blocked)
        return ReadBookConfig.ProtectedTypographySelection(file.name,source,preview,setOf("textSize"),
            if(preview.fields.single{it.name=="textSize"}.state==ProtectedSharedStyle.State.CONFLICT)setOf("textSize")else emptySet())
    }
    private fun begin(vararg files:File)=RestoreJournal.beginProtectedAppearance(files.toList(),
        ReadBookConfig.backupLayoutFiles().filterKeys{key->files.any{it.name==key}})
    private fun setLocal(file:File,size:Int,flush:Boolean=true) {
        ReadBookConfig.selectLayout(file.name==ReadBookConfig.epubShareConfigFileName)
        ReadBookConfig.shareConfig=ReadBookConfig.Config(textSize=size)
        if(flush)AtomicTextFileStore(file).writeVerified(GSON.toJson(ReadBookConfig.shareConfig)){it==GSON.toJson(ReadBookConfig.shareConfig)}
    }

    @Test fun actualStaleSecondOwnerBeforeArmAndCrashPrewriteNeverRollBackNewerSave()=fixture{_,native,epub->
        val first=choose(native,25);val second=choose(epub,29)
        val original=native.readBytes()
        val generation=begin(native,epub)
        setLocal(epub,33)
        val newer=epub.readBytes()
        // All owner projections must pass before the first real write.
        assertFalse(ReadBookConfig.commitProtectedSharedTypography(generation,listOf(first,second)))
        RestoreJournal.rollbackNow("fixture no typed write",generation)
        assertArrayEquals(original,native.readBytes());assertArrayEquals(newer,epub.readBytes())
        assertFalse(RestoreJournal.hasProtectedAppearanceJournal())
        val crashBefore=begin(epub)
        setLocal(epub,36)
        val late=epub.readBytes()
        RestoreJournal.markCrash();forgetProcessOwner()
        RestoreJournal.recoverIfNeeded("fixture restart after actual prewrite")
        assertArrayEquals(late,epub.readBytes())
        assertFalse(RestoreJournal.hasProtectedAppearanceJournal())
        ReadBookConfig.selectLayout(true);assertEquals(36,ReadBookConfig.shareConfig.textSize)
        assertNotNull(crashBefore)
    }

    @Test fun actualArmedPartialWriteCrashRestoresOnlyOwnedBytesThenThirdStateAndUnsavedLiveProtected()=fixture{_,native,epub->
        val nativeOld=native.readBytes();val epubOld=epub.readBytes()
        val before=ReadBookConfig.backupLayoutFiles().filterKeys{it==native.name||it==epub.name}
        val nextNative=GSON.toJson(ReadBookConfig.Config(textSize=25))
        val nextEpub=GSON.toJson(ReadBookConfig.Config(textSize=29))
        val generation=RestoreJournal.beginProtectedAppearance(listOf(native,epub),before)
        // Durable real armed state then exactly one actual verified store write.
        RestoreJournal.armProtectedAppearance(generation,before,mapOf(native.name to nextNative,epub.name to nextEpub))
        AtomicTextFileStore(native).writeVerified(nextNative){it==nextNative}
        ReadBookConfig.initShareConfig()
        RestoreJournal.markCrash();forgetProcessOwner()
        RestoreJournal.recoverIfNeeded("fixture restart after first owned write")
        assertArrayEquals(nativeOld,native.readBytes());assertArrayEquals(epubOld,epub.readBytes())
        assertFalse(RestoreJournal.hasProtectedAppearanceJournal())
        ReadBookConfig.selectLayout(false);assertEquals(20,ReadBookConfig.shareConfig.textSize)
        val selected=choose(native,25)
        val commit=begin(native)
        assertTrue(ReadBookConfig.commitProtectedSharedTypography(commit,listOf(selected)))
        setLocal(native,34) // a real later ordinary save, not part of restoration.
        val newer=native.readBytes()
        setLocal(epub,38,flush=false)
        RestoreJournal.markCrash();forgetProcessOwner()
        RestoreJournal.recoverIfNeeded("fixture crash after later manual save")
        assertArrayEquals(newer,native.readBytes());assertArrayEquals(epubOld,epub.readBytes())
        assertTrue(RestoreJournal.hasProtectedAppearanceJournal())
        assertTrue(RestoreJournal.hasProtectedAppearanceConflict())
        assertNull(RestoreJournal.markStableIfPending())
        ReadBookConfig.selectLayout(false);assertEquals(34,ReadBookConfig.shareConfig.textSize)
        ReadBookConfig.selectLayout(true);assertEquals(38,ReadBookConfig.shareConfig.textSize)
    }

    @Test fun actualUnsavedLiveOwnerAfterCommitCannotBeClobberedByCrashRollback()=fixture{_,native,_->
        val generation=begin(native)
        assertTrue(ReadBookConfig.commitProtectedSharedTypography(generation,listOf(choose(native,25))))
        val post=native.readBytes()
        setLocal(native,37,flush=false)
        RestoreJournal.markCrash();forgetProcessOwner()
        RestoreJournal.recoverIfNeeded("fixture crash while live edit is newer")
        assertArrayEquals(post,native.readBytes())
        ReadBookConfig.selectLayout(false);assertEquals(37,ReadBookConfig.shareConfig.textSize)
        assertTrue(RestoreJournal.hasProtectedAppearanceJournal())
        assertTrue(RestoreJournal.hasProtectedAppearanceConflict())
        assertNull(RestoreJournal.markStableIfPending())
    }

    @Test fun actualFontDiskUnknownAndMissingOwnerRollbackNeverInventNewDefault()=fixture{_,native,_->
        val local=GSON.toJson(ReadBookConfig.shareConfig)
        ReadBookConfig.selectLayout(false)
        val valid=ReadBookConfig.previewProtectedSharedFont(native.name)
        assertFalse(valid.blocked)
        val unknown=native.readText().dropLast(1)+",\"futureField\":true}"
        native.writeText(unknown)
        assertTrue(ReadBookConfig.previewProtectedSharedFont(native.name).blocked)
        assertEquals(unknown,native.readText())
        native.writeText(GSON.toJson(ReadBookConfig.shareConfig))
        assertTrue(native.delete())
        val absent=choose(native,32)
        val generation=begin(native)
        assertTrue(ReadBookConfig.commitProtectedSharedTypography(generation,listOf(absent)))
        assertTrue(native.isFile)
        RestoreJournal.markCrash();forgetProcessOwner()
        RestoreJournal.recoverIfNeeded("fixture restore originally missing owner")
        assertFalse(native.exists())
        ReadBookConfig.selectLayout(false);assertEquals(20,ReadBookConfig.shareConfig.textSize)
        assertFalse(RestoreJournal.hasProtectedAppearanceJournal())
        assertTrue(local.isNotEmpty())
    }

    @Test fun actualStartupTypedConflictAndBusyPostponeRepairWithoutMarkerOrLocalWrite()=fixture{app,native,_->
        val prefs=app.defaultSharedPreferences
        val marker=prefs.all[PreferKey.readerDataRepairVersion]
        prefs.edit().putInt(PreferKey.readerDataRepairVersion,0).commit()
        try {
            val generation=begin(native)
            assertTrue(ReadBookConfig.commitProtectedSharedTypography(generation,listOf(choose(native,25))))
            setLocal(native,39)
            val newer=native.readBytes()
            RestoreJournal.markCrash();forgetProcessOwner()
            // Actual same mutex, nested tryLock returns without blocking.
            AppearanceRestoreOwnership.tryStartupOperation {
                val busy=checkNotNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
                assertFalse(busy.repairAllowed);assertNull(busy.stableGeneration)
                assertEquals(0,prefs.getInt(PreferKey.readerDataRepairVersion,-1))
            }
            val result=checkNotNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
            assertFalse(result.repairAllowed);assertNull(result.stableGeneration)
            // App uses this result before invoking real ReaderDataRepair.
            if(result.repairAllowed)ReaderDataRepair.repairOnAppStart()
            assertEquals(0,prefs.getInt(PreferKey.readerDataRepairVersion,-1))
            assertArrayEquals(newer,native.readBytes())
            ReadBookConfig.selectLayout(false);assertEquals(39,ReadBookConfig.shareConfig.textSize)
            assertTrue(RestoreJournal.hasProtectedAppearanceConflict())
        } finally {
            if(marker is Int)prefs.edit().putInt(PreferKey.readerDataRepairVersion,marker).commit()
            else prefs.edit().remove(PreferKey.readerDataRepairVersion).commit()
        }
    }

    @Test fun actualStartupRecoversTypedBeforeRepairAndOnlyReleasesStableGeneration()=fixture{_,native,_->
        assertNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
        val old=native.readBytes()
        val prewrite=begin(native)
        setLocal(native,30)
        val newer=native.readBytes()
        forgetProcessOwner()
        val abandoned=checkNotNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
        assertTrue(abandoned.repairAllowed);assertNull(abandoned.stableGeneration)
        assertArrayEquals(newer,native.readBytes())
        assertNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
        val stable=begin(native)
        assertTrue(ReadBookConfig.commitProtectedSharedTypography(stable,listOf(choose(native,31))))
        val post=native.readBytes()
        forgetProcessOwner()
        val validated=checkNotNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
        assertTrue(validated.repairAllowed);assertEquals(stable,validated.stableGeneration)
        assertNotEquals(prewrite,validated.stableGeneration)
        assertArrayEquals(post,native.readBytes())
        assertFalse(old.contentEquals(post))
        assertNull(RestoreJournal.recoverProtectedAppearanceBeforeRepair())
    }

}
