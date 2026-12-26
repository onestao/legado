package io.legado.app.help.storage

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.fragment.app.DialogFragment
import androidx.test.core.app.ActivityScenario
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.BackupConfigFragment
import io.legado.app.utils.defaultSharedPreferences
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
            assertEquals(BackupProtectionState.AutomaticMode.BASIC_ONLY,BackupProtectionState.preferredAutomaticMode(ctx))
            verifyActualPausedSettings(ctx,prefs)
            assertFalse(store().containsAlias(alias))
            assertTrue(prefs.all.isEmpty())
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.configuredFull(ctx)}
            assertThrows(BackupProtectionRequired::class.java){
                BackupProtectionState.configureNewPassword(ctx,password,"different confirmation".toCharArray())
            }
            assertFalse(store().containsAlias(alias))
            val generated=BackupProtection.generatePassphrase()
            try{
                assertEquals(15,generated.size)
                assertTrue(BackupProtection.eligible(generated))
                assertTrue(generated.withIndex().all{ (index,char) ->
                    if(index==3||index==7||index==11)char=='-' else char in "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
                })
            }finally{generated.fill('\u0000')}
            BackupProtectionState.configureNewPassword(ctx,password,password.copyOf(),activateAutomatic=false)
            assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
            assertTrue(BackupProtectionState.fullCredentialReady(ctx))
            assertEquals(BackupProtectionState.AutomaticMode.BASIC_ONLY,BackupProtectionState.preferredAutomaticMode(ctx))
            BackupProtectionState.selectPausedMode(ctx,BackupProtectionState.AutomaticMode.BASIC_ONLY)
            assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
            assertEquals(BackupProtectionState.AutomaticMode.BASIC_ONLY,BackupProtectionState.preferredAutomaticMode(ctx))
            BackupProtectionState.selectPausedMode(ctx,BackupProtectionState.AutomaticMode.FULL)
            assertThrows(IllegalArgumentException::class.java){BackupProtectionState.resumeAutomaticFull(ctx,false)}
            BackupProtectionState.resumeAutomaticFull(ctx,true)
            assertEquals(BackupProtectionState.AutomaticMode.FULL,BackupProtectionState.automaticMode(ctx))
            BackupProtectionState.pauseAutomatic(ctx)
            assertTrue(BackupProtectionState.fullCredentialReady(ctx))
            assertEquals(BackupProtectionState.AutomaticMode.FULL,BackupProtectionState.preferredAutomaticMode(ctx))
            // Legacy paused install had a credential but no explicit type preference.
            assertTrue(prefs.edit().remove("automatic_preferred_mode").commit())
            assertEquals(BackupProtectionState.AutomaticMode.FULL,BackupProtectionState.preferredAutomaticMode(ctx))
            BackupProtectionState.configureNewPassword(ctx,password,password.copyOf())
            assertTrue(store().containsAlias(alias))
            val initial=prefs.getString("password_v1",null)!!
            assertFalse(initial.contains(String(password)))
            assertEquals(BackupProtectionState.AutomaticMode.FULL,BackupProtectionState.automaticMode(ctx))
            BackupProtectionState.configuredFull(ctx).use{full->
                val actual=full.takePassword()
                try{assertArrayEquals(password,actual)}finally{actual.fill('\u0000')}
            }
            // Synthetic result for the authorization contract plus real isolated
            // Keystore readback. This does NOT claim an actual device-lock challenge.
            val revealGate=BackupRevealRequestGate{100L}
            fun syntheticGrant():BackupRevealRequestGate.Grant{
                assertTrue(revealGate.begin())
                assertTrue(revealGate.acceptDeviceResult(android.app.Activity.RESULT_OK))
                return checkNotNull(revealGate.takeGrant())
            }
            val revealGrant=syntheticGrant()
            val revealed=BackupProtectionState.readForAuthenticatedReveal(ctx,revealGrant)
            try{assertArrayEquals(password,revealed)}finally{revealed.fill('\u0000')}
            assertThrows(BackupProtectionRequired::class.java){
                BackupProtectionState.readForAuthenticatedReveal(ctx,revealGrant)
            }
            // Real missing key on device transfer/invalidation is NOT permission to create a new password.
            store().deleteEntry(alias)
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.configuredFull(ctx)}
            assertFalse(BackupProtectionState.fullCredentialReady(ctx))
            assertThrows(BackupProtectionRequired::class.java){
                BackupProtectionState.readForAuthenticatedReveal(ctx,syntheticGrant())
            }
            BackupProtectionState.pauseAutomatic(ctx)
            assertThrows(BackupProtectionRequired::class.java){BackupProtectionState.resumeAutomaticFull(ctx,true)}
            assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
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

    /** Real ConfigActivity and accessibility actions; never enable automatic backup,
     * enter a credential, or select a destination. The caller owns empty test-only prefs. */
    private fun verifyActualPausedSettings(ctx:Context,prefs:SharedPreferences){
        val inst=InstrumentationRegistry.getInstrumentation()
        val devicePrefs=ctx.defaultSharedPreferences
        val engineKey=UiDesignPreferences.ENGINE
        val oldEngine=devicePrefs.getString(engineKey,null)
        val oldEink=AppConfig.isEInkMode
        val helpKey="backupHelpVersion"
        val hadHelp=LocalConfig.contains(helpKey)
        val oldHelp=LocalConfig.getInt(helpKey,0)
        val oldFullClock=LocalConfig.lastBackup
        val oldBasicClock=BackupProtectionState.lastBasicBackup(ctx)
        fun first(node:AccessibilityNodeInfo?,match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo?{
            if(node==null)return null
            if(node.isVisibleToUser&&match(node))return node
            for(index in 0 until node.childCount)first(node.getChild(index),match)?.let{return it}
            return null
        }
        fun action(label:String,allowScroll:Boolean=false):AccessibilityNodeInfo {
            fun labelMatches(text:CharSequence?)=text?.toString()?.let{
                it==label||it.startsWith(label+"\n")||it.startsWith(label+",")
            }==true
            val deadline=SystemClock.uptimeMillis()+15000L
            while(SystemClock.uptimeMillis()<deadline){
                val root=inst.uiAutomation.rootInActiveWindow
                val found=first(root){labelMatches(it.text)||labelMatches(it.contentDescription)}
                var current=found
                while(current!=null){
                    if(current.isVisibleToUser&&current.isEnabled&&(current.isClickable||current.isCheckable))return current
                    current=current.parent
                }
                if(allowScroll){
                    first(root){it.isScrollable&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}}
                        ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
                SystemClock.sleep(220)
            }
            throw AssertionError("Missing actual backup settings action: $label")
        }
        fun awaitSelection(mode:BackupProtectionState.AutomaticMode){
            val deadline=SystemClock.uptimeMillis()+10000L
            while(SystemClock.uptimeMillis()<deadline){
                assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
                if(BackupProtectionState.preferredAutomaticMode(ctx)==mode){
                    // Popup owns a 170 ms exit; observe the settled host before the next click.
                    SystemClock.sleep(250)
                    return
                }
                SystemClock.sleep(80)
            }
            fail("Paused type preference did not update")
        }
        try{
            assertTrue(LocalConfig.edit().putInt(helpKey,1).commit())
            inst.runOnMainSync{AppConfig.isEInkMode=false}
            for(engine in UiDesignEngine.entries){
                assertTrue(devicePrefs.edit().putString(engineKey,engine.name).commit())
                assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
                assertEquals(BackupProtectionState.AutomaticMode.BASIC_ONLY,BackupProtectionState.preferredAutomaticMode(ctx))
                val intent=Intent(ctx,ConfigActivity::class.java).putExtra("configTag",ConfigTag.BACKUP_CONFIG)
                    .putExtra("targetKey","automaticBackupEnabled")
                    .putExtra("settingsSearchOrigin",true)
                ActivityScenario.launch<ConfigActivity>(intent).use{scenario->
                    val labels=mutableListOf<String>()
                    scenario.onActivity{activity->
                        labels.addAll(listOf(R.string.backup_auto_switch,R.string.backup_auto_type,
                            R.string.backup_auto_credential,R.string.backup_auto_type_full,R.string.backup_auto_type_basic)
                            .map(activity::getString))
                    }
                    val toggle=action(labels[0],allowScroll=true)
                    // No automatic switch click or backup action is permitted in this fixture.
                    assertTrue(toggle.isEnabled)
                    assertTrue(action(labels[1],allowScroll=true).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    assertTrue(action(labels[3]).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    awaitSelection(BackupProtectionState.AutomaticMode.FULL)
                    assertTrue(action(labels[1]).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    assertTrue(action(labels[4]).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    awaitSelection(BackupProtectionState.AutomaticMode.BASIC_ONLY)
                    assertTrue(action(labels[2],allowScroll=true).isEnabled)
                    scenario.onActivity{activity->
                        val fragment=activity.supportFragmentManager.findFragmentById(R.id.configFrameLayout)
                        assertTrue(fragment is BackupConfigFragment)
                        assertTrue(activity.supportFragmentManager.fragments.none{it is DialogFragment&&it.dialog?.isShowing==true})
                        assertTrue(checkNotNull(fragment).childFragmentManager.fragments.none{it is DialogFragment&&it.dialog?.isShowing==true})
                    }
                }
                assertEquals(oldFullClock,LocalConfig.lastBackup)
                assertEquals(oldBasicClock,BackupProtectionState.lastBasicBackup(ctx))
                assertFalse(prefs.contains("password_v1"))
            }
        }finally{
            inst.runOnMainSync{AppConfig.isEInkMode=oldEink}
            assertTrue(devicePrefs.edit().also{if(oldEngine==null)it.remove(engineKey)else it.putString(engineKey,oldEngine)}.commit())
            assertTrue(LocalConfig.edit().also{if(hadHelp)it.putInt(helpKey,oldHelp)else it.remove(helpKey)}.commit())
            // The fixture began with no protected preferences. Remove only
            // its own two type/paused values, before the Keystore test.
            assertTrue(prefs.edit().remove("automatic_mode").remove("automatic_preferred_mode").commit())
        }
    }
}
