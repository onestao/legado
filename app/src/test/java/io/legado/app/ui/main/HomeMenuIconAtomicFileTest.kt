package io.legado.app.ui.main

import android.app.Application
import android.app.Activity
import android.content.Intent
import android.net.Uri
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.config.matchesNavigationIconPickerResult
import org.robolectric.RuntimeEnvironment
import android.util.AtomicFile
import io.legado.app.help.config.readNavigationAtomicText
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[24,28], application=Application::class)
class HomeMenuIconAtomicFileTest {
    @Rule @JvmField val temp=TemporaryFolder()

    @Test fun absentBaseAndLegacyBackupRecoveredByActualPlatformReader() {
        val file=File(temp.root,"navigation.json")
        assertNull(readNavigationAtomicText(file))
        File(file.path+".bak").writeText("old exact config")
        assertEquals("old exact config",readNavigationAtomicText(file))
        assertEquals("old exact config",file.readText())
    }

    @Test fun interruptedLegacyWriteRecoversPriorNotPartialBase() {
        val base=File(temp.root,"navigation.json").apply { writeText("before") }
        val atomic=AtomicFile(base)
        val unfinished=atomic.startWrite()
        unfinished.write("partial".toByteArray())
        unfinished.close() // process died before finishWrite/failWrite
        assertEquals("before",readNavigationAtomicText(base))
        assertEquals("before",base.readText())
    }
    @Test fun actualHandleFileContractCarriesEchoedNonceEvenIfRequestCodeChanges() {
        val contract=HandleFileContract()
        val context=RuntimeEnvironment.getApplication()
        val first="first-picker"
        val second="second-picker"
        val launch=contract.createIntent(context) { mode=HandleFileContract.FILE; requestCode=7; value=first }
        assertEquals(first,launch.getStringExtra("value"))
        // The contract mutates its requestCode on a subsequent launch.
        val later=contract.createIntent(context) { mode=HandleFileContract.FILE; requestCode=8; value=second }
        assertEquals(second,later.getStringExtra("value"))
        // HandleFileActivity.onResult echoes its own launch Intent value;
        // exercise the real parser rather than a synthetic requestCode match.
        val uri=Uri.parse("content://synthetic.example/icons/icon.png")
        val returned=Intent().setData(uri).putExtra("value",launch.getStringExtra("value"))
        val result=contract.parseResult(Activity.RESULT_OK,returned)
        assertEquals(uri,result.uri)
        assertEquals(8,result.requestCode)
        assertEquals(first,result.value)
        assertTrue(matchesNavigationIconPickerResult(first,result.value,result.uri!=null))
        assertFalse(matchesNavigationIconPickerResult(second,result.value,result.uri!=null))
    }
}
