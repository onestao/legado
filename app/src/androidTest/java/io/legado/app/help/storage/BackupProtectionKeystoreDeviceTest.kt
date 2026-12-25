package io.legado.app.help.storage

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/** Requires an isolated test APK/emulator. Real Android Keystore, no simulated provider. */
@RunWith(AndroidJUnit4::class)
class BackupProtectionKeystoreDeviceTest {
    @Test fun realIndependentEncryptedCredentialAndMissingKeyFailClosed(){
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        check(instrumentation.targetContext.packageName.endsWith(".test")) {"Requires isolated application"}
        val ctx=instrumentation.targetContext
        check(ctx.applicationInfo.uid==android.os.Process.myUid())
        val prefs=ctx.getSharedPreferences(BackupProtectionState.PREFS,Context.MODE_PRIVATE)
        val alias="legado.backup.password.v1"
        fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        // Refuse to touch an existing saved credential/key. This fixture creates only its own.
        assertTrue(prefs.all.isEmpty())
        assertFalse(store().containsAlias(alias))
        val password="synthetic isolated 🌏 backup credential".toCharArray()
        try{
            assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.configuredFull(ctx)}
            assertThrows(BackupProtectionRequired::class.java){
                BackupProtectionState.configureNewPassword(ctx,password,"different confirmation".toCharArray())
            }
            assertFalse(store().containsAlias(alias))
            BackupProtectionState.configureNewPassword(ctx,password,password.copyOf())
            assertTrue(store().containsAlias(alias))
            val initial=prefs.getString("password_v1",null)!!
            assertFalse(initial.contains(String(password)))
            assertEquals(BackupProtectionState.AutomaticMode.FULL,BackupProtectionState.automaticMode(ctx))
            BackupProtectionState.configuredFull(ctx).use{full->
                val actual=full.takePassword()
                try{assertArrayEquals(password,actual)}finally{actual.fill('\u0000')}
            }
            // Real missing key on device transfer/invalidation is NOT permission to create a new password.
            store().deleteEntry(alias)
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.configuredFull(ctx)}
            assertFalse(store().containsAlias(alias))
            assertEquals(initial,prefs.getString("password_v1",null))
            BackupProtectionState.chooseAutomaticBasic(ctx,true)
            assertSame(BackupProtection.BasicExplicit,BackupProtectionState.automaticProtection(
                ctx,BackupProtectionState.AutomaticMode.BASIC_ONLY))
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.configuredFull(ctx)}
            assertEquals(initial,prefs.getString("password_v1",null))
        }finally{
            password.fill('\u0000')
            prefs.edit().clear().commit()
            if(store().containsAlias(alias))store().deleteEntry(alias)
        }
    }
}
