package io.legado.app.help.storage

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.cloud.S3ContainerScope
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx

/** No actual network, configured credentials, exports or existing archive reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class NativeAutomaticBackupIntentTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val prefs get()=app.defaultSharedPreferences
    @Before fun setup(){
        app.injectAsAppCtx()
        assertTrue(prefs.edit().clear().putString(PreferKey.cloudStorageType,"WEBDAV").commit())
        DefaultWebDavAuthority.setAccount("https://a.invalid/dav/","fixture-a","fixture-secret-a")
        DefaultWebDavAuthority.setDirectory("fixture")
        BackupProtectionState.chooseAutomaticBasic(app,true)
    }
    @Test fun actualDelayedEntryRejectsSameUrlDifferentAccountBeforeExport(){
        val intent=AutomaticBackupIntent.capture(app)
        DefaultWebDavAuthority.setAccount("https://a.invalid/dav/","fixture-b","fixture-secret-b")
        assertFalse(intent.isCurrent(app))
        assertNull(runBlocking { Backup.runAutomaticBackupIfDue(app,intent=intent) })
        var markedLate=false
        assertFalse(runCatching{intent.markClockIfCurrent(app){markedLate=true}}.isSuccess)
        assertFalse(markedLate)
    }
    @Test fun explicitPauseResumeAndDavAbaInvalidateSameRawValues(){
        val ticket=AutomaticBackupIntent.capture(app)
        BackupProtectionState.pauseAutomatic(app)
        BackupProtectionState.chooseAutomaticBasic(app,true)
        assertFalse(ticket.isCurrent(app))
        val next=AutomaticBackupIntent.capture(app)
        DefaultWebDavAuthority.setDirectory("other")
        DefaultWebDavAuthority.setDirectory("fixture")
        assertFalse(next.isCurrent(app))
        var marked=false
        AutomaticBackupIntent.capture(app).markClockIfCurrent(app){marked=true}
        assertTrue(marked)
    }
    @Test fun explicitBackendAndCommonSettingAbaCannotRebindQueuedIntent(){
        val old=AutomaticBackupIntent.capture(app)
        BackupConfigurationOwner.editSetting(PreferKey.cloudStorageType){
            prefs.edit().putString(PreferKey.cloudStorageType,"S3").commit()
        }
        BackupConfigurationOwner.editSetting(PreferKey.cloudStorageType){
            prefs.edit().putString(PreferKey.cloudStorageType,"WEBDAV").commit()
        }
        assertFalse(old.isCurrent(app))
        val current=AutomaticBackupIntent.capture(app)
        BackupConfigurationOwner.editSetting(PreferKey.backupPath){prefs.edit().putString(PreferKey.backupPath,"/fixture").commit()}
        BackupConfigurationOwner.editSetting(PreferKey.backupPath){prefs.edit().remove(PreferKey.backupPath).commit()}
        assertFalse(current.isCurrent(app))
    }
    @Test fun malformedBackendAndExplicitEmptyS3CannotCapture(){
        for(raw in listOf(""," ","bad")){
            prefs.edit().putString(PreferKey.cloudStorageType,raw).commit()
            assertFalse(runCatching{AutomaticBackupIntent.capture(app)}.isSuccess)
        }
        prefs.edit().putString(PreferKey.cloudStorageType,"S3")
            .putString(PreferKey.s3Containers,"[]")
            .putString(PreferKey.s3Endpoint,"https://legacy.invalid")
            .putString(PreferKey.s3Bucket,"fixture")
            .putString(PreferKey.s3AccessKey,"fixture")
            .putString(PreferKey.s3SecretKey,"fixture").commit()
        assertFalse(runCatching{AutomaticBackupIntent.capture(app)}.isSuccess)
        assertEquals("[]",prefs.getString(PreferKey.s3Containers,null))
    }
    private fun configuredLegacyS3(){
        assertTrue(prefs.edit().putString(PreferKey.cloudStorageType,"S3")
            .putString(PreferKey.s3Endpoint,"https://legacy.invalid")
            .putString(PreferKey.s3Bucket,"fixture")
            .putString(PreferKey.s3AccessKey,"fixture")
            .putString(PreferKey.s3SecretKey,"fixture").commit())
    }

    private fun rejectRawS3(catalog:String,selectors:String?=null){
        assertTrue(prefs.edit().putString(PreferKey.s3Containers,catalog)
            .putString(PreferKey.s3ContainerSelections,selectors).commit())
        assertFalse(runCatching{AutomaticBackupIntent.capture(app)}.isSuccess)
        // No normalization, synthesized ID or legacy fallback on failure.
        assertEquals(catalog,prefs.getString(PreferKey.s3Containers,null))
        assertEquals(selectors,prefs.getString(PreferKey.s3ContainerSelections,null))
    }

    @Test fun actualGsonRawIdentityAdmissionRejectsMalformedCatalogBeforeCoercion(){
        configuredLegacyS3()
        // All are raw preference JSON passed through the actual scheduling
        // admission, not a fake codec or re-serialized model.
        val route="\"endpoint\":\"https://a.invalid\",\"bucket\":\"fixture\",\"accessKey\":\"fixture\",\"secretKey\":\"fixture\""
        for(raw in listOf(
            """[{$route,"enabled":true}]""",
            """[{$route,"id":123,"enabled":true}]""",
            """[{$route,"id":"A","id":"B","enabled":true}]""",
            """[{$route,"id":"A","enabled":"true"}]""",
            """[{"enabled":true}]""",
            """[{"id":null,"enabled":true}]""",
            """[{"id":"","enabled":true}]""",
            """[{"id":"  ","enabled":true}]""",
            """[{"id":123,"enabled":true}]""",
            """[{"id":{"synthetic":1},"enabled":true}]""",
            """[{"id":["A"],"enabled":true}]""",
            """[{"id":"A","id":"B","enabled":true}]""",
            """[{"id":"A","\u0069d":"B","enabled":true}]""",
            """[{"id":"A","enabled":true,"enabled":false}]""",
            """[{"id":"A","enabled":true},{"id":"A","enabled":false}]""",
            """[{"id":"A"}]""",
            """[{"id":"A","enabled":null}]""",
            """[{"id":"A","enabled":"true"}]""",
            """[{"id":"A","enabled":1}]""",
            """[{"id":"A","enabled":true,"unknown":{"x":1,"x":2}}]""",
            """[{"id":"A","enabled":true}] true""",
            """[{"id":"A","enabled":true,}]""",
            """[null]""",
            "[]",""
        ))rejectRawS3(raw)
    }

    @Test fun actualGsonRawSelectorAdmissionRejectsMalformedOrDisabledEffectiveChoice(){
        configuredLegacyS3()
        val enabled=S3Container(id="A",endpoint="https://a.invalid",bucket="fixture",
            accessKey="fixture",secretKey="fixture")
        val disabled=enabled.copy(id="B",enabled=false)
        S3ContainerManager.saveContainers(listOf(enabled,disabled))
        val catalog=checkNotNull(prefs.getString(PreferKey.s3Containers,null))
        for(raw in listOf(
            """{"backup":"A","backup":"B"}""",
            """{"backup":"A","\u0062ackup":"B"}""",
            """{"backup":123}""",
            """{"backup":null}""",
            """{"backup":""}""",
            """{"backup":" "}""",
            """{"backup":{"id":"A"}}""",
            """{"backup":["A"]}""",
            """{"backup":"B"}""",
            """{"default":"B"}""",
            """{"backup":"missing"}""",
            """{"backup":"A","cache":false}""",
            """{"backup":"A"} true""",
            """{"backup":"A",}""",
            "[]",""
        ))rejectRawS3(catalog,raw)
        assertTrue(prefs.edit().putString(PreferKey.s3ContainerSelections,"""{"default":"A"}""").commit())
        val byDefault=AutomaticBackupIntent.capture(app)
        assertTrue(byDefault.isCurrent(app))
        assertEquals("A",S3ContainerManager.selectedContainer(S3ContainerScope.MAIN_BACKUP)?.id)
        assertTrue(prefs.edit().putString(PreferKey.s3ContainerSelections,"""{"backup":"A"}""").commit())
        assertTrue(AutomaticBackupIntent.capture(app).isCurrent(app))
        assertEquals(catalog,prefs.getString(PreferKey.s3Containers,null))
    }

    @Test fun actualLegacyAbsentCatalogMigratesOnlyExactExistingDefault(){
        configuredLegacyS3()
        assertTrue(prefs.edit().remove(PreferKey.s3Containers)
            .putString(PreferKey.s3ContainerSelections,"""{"default":"default"}""").commit())
        assertFalse(prefs.contains(PreferKey.s3Containers))
        val migrated=AutomaticBackupIntent.capture(app)
        assertTrue(migrated.isCurrent(app))
        assertEquals(S3Container.LEGACY_DEFAULT_ID,
            S3ContainerManager.selectedContainer(S3ContainerScope.MAIN_BACKUP)?.id)
        val catalog=checkNotNull(prefs.getString(PreferKey.s3Containers,null))
        assertTrue(AutomaticBackupIntent.capture(app).isCurrent(app))
        assertEquals(catalog,prefs.getString(PreferKey.s3Containers,null))
    }

    @Test fun backendDirectoryOutputNameOrPathChangeCannotRebindQueuedIntent(){
        val first=AutomaticBackupIntent.capture(app)
        assertTrue(prefs.edit().putString(PreferKey.backupPath,"/fixture-not-used").commit())
        assertFalse(first.isCurrent(app))
        val next=AutomaticBackupIntent.capture(app)
        assertTrue(prefs.edit().putString(PreferKey.cloudStorageType,"S3").commit())
        assertFalse(next.isCurrent(app))
    }
    @Test fun simulatedOwnS3AccountingRequiresReceiptAndRejectsLaterOwnerEdit(){
        val a=S3Container(id="A",endpoint="https://a.invalid",bucket="fixture",accessKey="fixture",secretKey="fixture")
        val b=a.copy(id="B",endpoint="https://b.invalid")
        assertTrue(prefs.edit().putString(PreferKey.cloudStorageType,"S3").commit())
        S3ContainerManager.saveContainers(listOf(a,b))
        S3ContainerManager.select("backup",a.id)
        val intent=AutomaticBackupIntent.capture(app)
        var premature=false
        assertFalse(runCatching{intent.markClockIfCurrent(app){premature=true}}.isSuccess)
        assertFalse(premature)
        S3ContainerManager.finishUploadIfCurrent(guard={intent.requireCurrent(app)},full=emptyList(),
            uploaded=b,delta=10,switchedScope=S3ContainerScope.MAIN_BACKUP,
            afterAccounting={intent.recordS3Accounting(app)})
        var marked=false
        intent.markClockIfCurrent(app){marked=true}
        assertTrue(marked)
        S3ContainerManager.select("backup",a.id)
        S3ContainerManager.select("backup",b.id)
        var markedLate=false
        assertFalse(runCatching{intent.markClockIfCurrent(app){markedLate=true}}.isSuccess)
        assertFalse(markedLate)
    }
}
