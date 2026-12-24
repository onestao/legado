package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingActionSpec
import java.time.Duration
import io.legado.app.help.config.AppConfig
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioResourceHostRoutingTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(1, 2, 3, 4)))
        @Suppress("DEPRECATION")
        val observed = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures
        assertTrue("Synthetic test fixture must expose nonofficial signature to AppConst", !observed.isNullOrEmpty())
    }

    private fun content(activity: AudioResourceManagementActivity) =
        checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.audioResourceContent))

    private fun verify(activity: AudioResourceManagementActivity, type: Class<*>) {
        activity.supportFragmentManager.executePendingTransactions()
        val fragment = content(activity)
        assertEquals(type, fragment.javaClass)
        assertTrue(fragment.isAdded)
        assertNotNull(fragment.view)
        assertSame(activity.findViewById<android.view.View>(R.id.audioResourceContent),
            fragment.requireView().parent)
        if (fragment is DialogFragment) {
            assertFalse("embedded fragment must not open its old full-screen dialog", fragment.showsDialog)
            assertNull(fragment.dialog)
        }
        assertEquals(1, activity.supportFragmentManager.fragments.count { it.id == R.id.audioResourceContent })
    }

    @Test fun nativeRootPeerRoutesAndBackReuseSameActivity() {
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        val oldDefault = AppConfig.ttsEngine
        try {
            verify(activity, AudioResourceHomeFragment::class.java)
            for ((section, type) in listOf(
                AudioResourceManagementActivity.Section.ENGINES to SpeakEngineDialog::class.java,
                AudioResourceManagementActivity.Section.PLUGINS to TtsPluginManageDialogFragment::class.java,
                AudioResourceManagementActivity.Section.VOICES to AudioVoiceDirectoryFragment::class.java)) {
                AudioResourceManagementActivity.start(activity, section)
                verify(activity, type)
                val first = content(activity)
                AudioResourceManagementActivity.start(activity, section)
                assertSame(first, content(activity))
                assertNull("same-host route must not launch another hub", shadowOf(activity).nextStartedActivity)
                // Same production back callback as toolbar. Plugin internal detail back remains in its own dispatcher.
                activity.returnFromSection(first)
                verify(activity, AudioResourceHomeFragment::class.java)
                activity.returnFromSection(first) // stale callback is harmless
                assertFalse(activity.isFinishing)
                assertEquals(oldDefault, AppConfig.ttsEngine)
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun deepLinkIsSingleEmbeddedDestinationAndRestoresOnRecreation() {
        val reader = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val oldDefault = AppConfig.ttsEngine
        try {
            AudioResourceManagementActivity.start(reader.get(), AudioResourceManagementActivity.Section.ENGINES)
            val intent = checkNotNull(shadowOf(reader.get()).nextStartedActivity)
            assertEquals(AudioResourceManagementActivity::class.java.name,intent.component?.className)
            val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java,intent).setup()
            try {
                verify(owner.get(), SpeakEngineDialog::class.java)
                owner.recreate()
                val restored = owner.get()
                verify(restored, SpeakEngineDialog::class.java)
                restored.onBackPressedDispatcher.onBackPressed()
                assertTrue(restored.isFinishing)
                assertEquals(oldDefault, AppConfig.ttsEngine)
                assertNull(shadowOf(reader.get()).nextStartedActivity)
            } finally { owner.pause().stop().destroy() }
        } finally { reader.pause().stop().destroy() }
    }

    @Test fun nativePreferenceSectionsAreEmbeddedAndBackReturnsFromSubpage() {
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        val oldDefault = AppConfig.ttsEngine
        try {
            fun page(fragment: ReadAloudConfigDialog.ReadAloudPreferenceFragment): SettingPageSpec =
                fragment.javaClass.getDeclaredMethod("buildPageSpec").apply { isAccessible = true }
                    .invoke(fragment) as SettingPageSpec
            for (section in listOf(AudioResourceManagementActivity.Section.PREFERENCES,
                AudioResourceManagementActivity.Section.ROLE, AudioResourceManagementActivity.Section.MIX)) {
                AudioResourceManagementActivity.start(activity, section)
                verify(activity, ReadAloudConfigDialog.ReadAloudPreferenceFragment::class.java)
                val first = content(activity) as ReadAloudConfigDialog.ReadAloudPreferenceFragment
                assertFalse(activity.supportFragmentManager.fragments.any { it is ReadAloudConfigDialog })
                val items = page(first).sections.flatMap { it.items }
                val keys = items.map { it.key }.toSet()
                assertEquals(items.size, keys.size)
                assertFalse(keys.any { it in setOf("readAloudSpeakerManage", "aiReadAloudBgmManage",
                    "ttsPluginManage", PreferKey.ttsEngine) })
                when (section) {
                    AudioResourceManagementActivity.Section.PREFERENCES -> {
                        assertTrue(PreferKey.ttsFollowSys in keys)
                        assertTrue(PreferKey.ignoreAudioFocus in keys)
                        assertTrue("sysTtsConfig" in keys)
                    }
                    AudioResourceManagementActivity.Section.ROLE -> {
                        assertTrue(PreferKey.aiReadAloudRoleEnabled in keys)
                        assertTrue("aiReadAloudModelRouting" in keys)
                        assertFalse(PreferKey.aiReadAloudBgmEnabled in keys)
                        (items.single { it.key == "aiReadAloudModelRouting" } as SettingActionSpec).onClick()
                        assertEquals(ReadAloudSettingsSubpage.ModelRouting, first.subpage)
                        activity.returnFromSection(first)
                        assertSame(first, content(activity))
                        assertNull(first.subpage)
                    }
                    AudioResourceManagementActivity.Section.MIX -> {
                        assertTrue(PreferKey.aiReadAloudBgmEnabled in keys)
                        assertTrue(PreferKey.aiReadAloudBgmVolume in keys)
                        assertTrue(PreferKey.readAloudSpeakerLoudnessEnabled in keys)
                        assertFalse(PreferKey.aiReadAloudRoleEnabled in keys)
                    }
                    else -> error("Unexpected section")
                }
                activity.returnFromSection(first)
                verify(activity, AudioResourceHomeFragment::class.java)
                assertFalse(activity.isFinishing)
                assertEquals(oldDefault, AppConfig.ttsEngine)
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun legacyPreferenceEntryForwardsWithoutCreatingSecondWindow() {
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        try {
            val mgr = activity.supportFragmentManager
            val tag = ReadAloudConfigDialog::class.simpleName
            val old = ReadAloudConfigDialog.forAudioPreferenceGroup(ReadAloudConfigGroup.AiRole.name)
            old.showNow(mgr, tag)
            assertFalse(old.showsDialog)
            assertNull(old.dialog)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            mgr.executePendingTransactions()
            verify(activity, ReadAloudConfigDialog.ReadAloudPreferenceFragment::class.java)
            assertNull(mgr.findFragmentByTag(tag))
            activity.returnFromSection(content(activity))
            verify(activity, AudioResourceHomeFragment::class.java)
        } finally { owner.pause().stop().destroy() }
    }
}
