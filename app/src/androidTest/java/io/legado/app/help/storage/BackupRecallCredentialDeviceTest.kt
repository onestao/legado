package io.legado.app.help.storage

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.help.config.LocalConfig
import io.legado.app.ui.config.BackupConfigFragment
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only a fresh disposable offline emulator may establish this synthetic PIN.
 * No injected result/grant, real user password, screenshot or plaintext output. */
@RunWith(AndroidJUnit4::class)
class BackupRecallCredentialDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val pin="739482" // fixture-only; not a user credential
    private val marker="/data/local/tmp/legado-backup-recall-fixture"
    private val keyguard get()=ctx.getSystemService(KeyguardManager::class.java)
    /** UiAutomation starts an executable directly (Runtime.exec), not a
     * shell parser. Use a real shell's stdin and a bounded exact exit receipt.
     * All commands are fixed synthetic fixture operations, never user input.
     * Suppress output of the commands; never log a PIN or passphrase. */
    private fun shell(command:String):Boolean {
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask<Boolean>{
            val script="($command) >/dev/null 2>&1\n" +
                "status=\$?\nprintf 'LGC_EXIT=%s\\n' \"\$status\"\nexit \"\$status\"\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{
                it.write(script.toByteArray(Charsets.UTF_8))
                it.flush()
            }
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{input->
                val bytes=ByteArray(64)
                var length=0
                while(length<bytes.size){
                    val count=input.read(bytes,length,bytes.size-length)
                    if(count<0)break
                    if(count==0)continue
                    length+=count
                }
                length<bytes.size&&String(bytes,0,length,Charsets.UTF_8)=="LGC_EXIT=0\n"
            }
        }
        return try{
            Thread(task,"backup-recall-fixture-shell").apply{isDaemon=true}.start()
            task.get(20,TimeUnit.SECONDS)
        }catch(_:TimeoutException){
            task.cancel(true)
            false
        }finally{
            // Close both directions even on error or timeout. CI additionally
            // bounds instrumentation and verifies fixture-owned lock cleanup.
            pipes.forEach{runCatching{it.close()}}
        }
    }
    private fun offline():Boolean = shell(
        "airplane=\$(settings get global airplane_mode_on) || exit 11; " +
        "route4=\$(ip -4 route show default) || exit 12; " +
        "route6=\$(ip -6 route show default) || exit 13; " +
        "test \"\$airplane\" = 1 && test -z \"\$route4\" && test -z \"\$route6\"")
    private fun await(label:String,condition:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<deadline){
            if(condition())return
            SystemClock.sleep(100)
        }
        fail("Actual backup recall did not reach $label")
    }
    private fun first(node:AccessibilityNodeInfo?,match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo?{
        if(node==null)return null
        if(node.isVisibleToUser&&match(node))return node
        for(i in 0 until node.childCount)first(node.getChild(i),match)?.let{return it}
        return null
    }
    /** Disposable-fixture diagnostics only. Never print node text or content
     * descriptions, credential input, passphrase or encrypted storage. */
    private fun activeWindowReceipt():String {
        val root=inst.uiAutomation.rootInActiveWindow
        val windows=runCatching{inst.uiAutomation.windows.take(8).joinToString(","){w->
            val node=w.root
            "type=${w.type}/active=${w.isActive}/focused=${w.isFocused}/pkg=${node?.packageName}/class=${node?.className}"
        }}.getOrDefault("unavailable")
        return "activePkg=${root?.packageName} activeClass=${root?.className} windows=$windows"
    }
    private fun receipt(stage:String) {
        Log.i("LegadoBackupRecallFixture","stage=$stage ${activeWindowReceipt()}")
    }
    private fun awaitVisibleCredentialReady(){
        val ready=ctx.getString(R.string.backup_auto_credential_ready)
        val title=ctx.getString(R.string.backup_auto_credential)
        var lastScroll=0L
        try{
            await("visible credential-ready settings"){
                val root=inst.uiAutomation.rootInActiveWindow
                fun visibleLabel(label:String)=first(root){n->listOf(n.text,n.contentDescription).any{
                    it?.toString()?.contains(label)==true
                }}!=null
                val found=visibleLabel(ready)
                // Don't scroll the actual row out of view while its check runs.
                if(!found&&!visibleLabel(title)&&SystemClock.uptimeMillis()-lastScroll>=650){
                    lastScroll=SystemClock.uptimeMillis()
                    first(root){it.isScrollable}?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
                found
            }
            receipt("credential_ready_visible")
        }finally{receipt("credential_ready_await_finished")}
    }
    private fun click(label:String,scroll:Boolean=false,stage:String="action"){
        var clicked=false
        await("settings action"){
            val root=inst.uiAutomation.rootInActiveWindow
            var action=first(root){n->listOf(n.text,n.contentDescription).any{
                val value=it?.toString().orEmpty()
                value==label||value.startsWith(label+"\n")||value.startsWith(label+",")
            }}
            while(action!=null){
                if(action.isEnabled&&action.isClickable){
                    clicked=action.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if(clicked){receipt(stage+"_clicked");break}
                }
                action=action.parent
            }
            if(!clicked&&scroll)first(root){it.isScrollable}
                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            clicked
        }
    }
    @Test fun actualScreenCredentialCancelSuccessAndSecureReveal(){
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("backup_recall_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT>=33&&
            (Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        check(shell("true")&&!shell("false")){"Fixture shell exit status unavailable"}
        check(offline()){"Fixture must be offline with successful route probes"}
        val kg=checkNotNull(keyguard)
        assertFalse("Refuse non-fixture device credential",kg.isDeviceSecure)
        assertTrue("No prior fixture marker",shell("test ! -e $marker"))
        val prefs=ctx.getSharedPreferences(BackupProtectionState.PREFS,Context.MODE_PRIVATE)
        val alias="legado.backup.password.v1"
        fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        assertTrue(prefs.all.isEmpty())
        assertFalse(store().containsAlias(alias))
        val password="synthetic backup recall fixture passphrase".toCharArray()
        val helpKey="backupHelpVersion"
        val oldHelp=LocalConfig.getInt(helpKey,0)
        val hadHelp=LocalConfig.contains(helpKey)
        val fullClock=LocalConfig.lastBackup
        val basicClock=BackupProtectionState.lastBasicBackup(ctx)
        var ownsMarker=false
        try{
            assertTrue(shell("umask 077; printf owned > $marker"))
            ownsMarker=true
            assertTrue("Synthetic device PIN established",shell("locksettings set-pin $pin"))
            await("secure synthetic device"){kg.isDeviceSecure}
            assertTrue("Verify only synthetic PIN",shell("locksettings verify --old $pin"))
            val confirm=checkNotNull(kg.createConfirmDeviceCredentialIntent(null,null))
            val resolved=checkNotNull(confirm.resolveActivityInfo(ctx.packageManager,PackageManager.MATCH_DEFAULT_ONLY))
            val systemFlags=ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            assertTrue("Credential UI is system-owned",(resolved.applicationInfo.flags and systemFlags)!=0)
            val osPackage=resolved.packageName
            val expectedPackage=confirm.component?.packageName?:confirm.`package`
            assertTrue("Keyguard intent pins the same trusted system package",
                expectedPackage!=null&&expectedPackage==osPackage)
            assertNotEquals(ctx.packageName,osPackage)
            Log.i("LegadoBackupRecallFixture","stage=trusted_resolver package=$osPackage component=${resolved.name}")
            BackupProtectionState.configureNewPassword(ctx,password,password.copyOf(),activateAutomatic=false)
            assertTrue(LocalConfig.edit().putInt(helpKey,1).commit())
            val encrypted=checkNotNull(prefs.getString("password_v1",null))
            val intent=Intent(ctx,ConfigActivity::class.java).putExtra("configTag",ConfigTag.BACKUP_CONFIG)
                .putExtra("targetKey","automaticBackupEnabled").putExtra("settingsSearchOrigin",true)
            ActivityScenario.launch<ConfigActivity>(intent).use{scenario->
                fun fragment(activity:ConfigActivity)=
                    activity.supportFragmentManager.findFragmentById(R.id.configFrameLayout) as BackupConfigFragment
                fun reveal():Boolean{
                    var visible=false
                    scenario.onActivity{activity->
                        val child=fragment(activity).childFragmentManager.findFragmentByTag("saved-backup-reveal")
                        visible=(child as? DialogFragment)?.dialog?.isShowing==true
                    }
                    return visible
                }
                fun request(){
                    awaitVisibleCredentialReady()
                    click(ctx.getString(R.string.backup_auto_credential),true,"credential_menu")
                    click(ctx.getString(R.string.backup_reveal_title),stage="recall_option")
                    var previous:String?=null
                    var changes=0
                    try{
                        await("OS screen credential UI"){
                            val window=activeWindowReceipt()
                            if(window!=previous&&changes<12){
                                previous=window;changes++
                                Log.i("LegadoBackupRecallFixture","stage=await_os_window expected=$osPackage $window")
                            }
                            inst.uiAutomation.rootInActiveWindow?.packageName?.toString()==osPackage
                        }
                    }finally{receipt("os_window_await_finished")}
                    // No app acknowledgement or injected credential result.
                }
                request()
                assertTrue("Real system cancellation",shell("input keyevent ${KeyEvent.KEYCODE_BACK}"))
                await("app after cancel"){inst.uiAutomation.rootInActiveWindow?.packageName?.toString()==ctx.packageName}
                assertFalse("Canceled OS challenge cannot reveal",reveal())
                request()
                // System-provided PIN entry, only after confirming the actual
                // OS package and the focused editable password/PIN field.
                await("focused OS credential input"){
                    val root=inst.uiAutomation.rootInActiveWindow
                    if(root?.packageName?.toString()!=osPackage)false
                    else {
                        val field=first(root){it.isEditable&&it.isPassword&&it.isEnabled}
                        if(field!=null&&!field.isFocused)field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        field?.isFocused==true
                    }
                }
                assertTrue("Credential input still OS-owned",
                    inst.uiAutomation.rootInActiveWindow?.packageName?.toString()==osPackage)
                assertTrue("Enter fixture PIN",shell("input text $pin"))
                assertTrue("Submit system PIN",shell("input keyevent ${KeyEvent.KEYCODE_ENTER}"))
                await("app after genuine OS authentication"){inst.uiAutomation.rootInActiveWindow?.packageName?.toString()==ctx.packageName}
                await("secure reveal dialog"){reveal()}
                scenario.onActivity{activity->
                    val child=fragment(activity).childFragmentManager.findFragmentByTag("saved-backup-reveal") as DialogFragment
                    val flags=checkNotNull(child.dialog?.window?.attributes).flags
                    assertTrue("Secure dialog excludes screen capture",(flags and WindowManager.LayoutParams.FLAG_SECURE)!=0)
                }
                await("hidden plaintext accessibility label"){
                    first(inst.uiAutomation.rootInActiveWindow){
                        it.contentDescription?.toString()==ctx.getString(R.string.backup_reveal_hidden_accessibility)
                    }!=null
                }
                assertTrue("Backup passphrase must not be in accessibility text",
                    first(inst.uiAutomation.rootInActiveWindow){n->
                        listOf(n.text,n.contentDescription).any{it?.toString()?.contains(String(password))==true}
                    }==null)
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertFalse("Backgrounded reveal stays closed",reveal())
            }
            assertEquals(fullClock,LocalConfig.lastBackup)
            assertEquals(basicClock,BackupProtectionState.lastBasicBackup(ctx))
            assertEquals(BackupProtectionState.AutomaticMode.PAUSED,BackupProtectionState.automaticMode(ctx))
            assertTrue("Only previously encrypted credential remains",prefs.getString("password_v1",null)==encrypted)
            assertTrue("Network remains offline",offline())
        }finally{
            password.fill('\u0000')
            prefs.edit().clear().commit()
            if(store().containsAlias(alias))store().deleteEntry(alias)
            LocalConfig.edit().also{if(hadHelp)it.putInt(helpKey,oldHelp)else it.remove(helpKey)}.commit()
            if(ownsMarker){
                // Never clear a lock we cannot prove is the exact fixture credential.
                if(kg.isDeviceSecure){
                    assertTrue("Verify fixture lock before cleanup",shell("locksettings verify --old $pin"))
                    assertTrue("Clear only fixture lock",shell("locksettings clear --old $pin"))
                }
                await("insecure fixture restored"){!kg.isDeviceSecure}
                assertTrue(shell("printf cleared > $marker"))
            }
        }
    }
}
