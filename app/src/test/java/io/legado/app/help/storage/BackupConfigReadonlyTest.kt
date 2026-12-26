package io.legado.app.help.storage
import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class BackupConfigReadonlyTest{
    @Test fun missingIgnoreFileIsNotCreatedByReadAndExplicitSaveStillWrites(){
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        val file=File(app.filesDir,"restoreIgnore.json")
        assertFalse(file.exists())
        assertFalse(BackupConfig.ignoreSourceRuntime)
        assertFalse(file.exists())
        BackupConfig.ignoreConfig["sourceRuntime"]=true
        assertTrue(BackupConfig.ignoreSourceRuntime)
        BackupConfig.saveIgnoreConfig()
        assertTrue(file.isFile);assertTrue(org.json.JSONObject(file.readText()).getBoolean("sourceRuntime"))
        BackupConfig.ignoreConfig["sourceRuntime"]=false
        BackupConfig.saveIgnoreConfig()
        assertFalse(org.json.JSONObject(file.readText()).getBoolean("sourceRuntime"))
    }
}
