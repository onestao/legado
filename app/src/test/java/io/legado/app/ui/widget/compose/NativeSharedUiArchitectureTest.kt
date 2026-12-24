package io.legado.app.ui.widget.compose

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.compose.CompactRowPosition
import io.legado.app.ui.config.compose.NativeFullPageSettingRow
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Real shared components and actual semantic callbacks; no mocked renderer or callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeSharedUiArchitectureTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialNativeActions360() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, 360, false)
    @Test fun miuixNativeActions360() = verify(UiDesignEngine.MIUIX, 360, true)
    @Test fun materialNativeActionsNarrowLarge() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, 280, false, 14)
    @Test fun miuixNativeActionsNarrowLarge() = verify(UiDesignEngine.MIUIX, 280, true, 14)

    private fun verify(engine: UiDesignEngine, width: Int, night: Boolean, scale: Int = 10) {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + PreferKey.themeMode
        val saved = prefs.all.filterKeys { it in keys }
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val root = FrameLayout(activity)
        val host = ComposeView(activity).apply { id = View.generateViewId() }
        root.addView(host, FrameLayout.LayoutParams(width, -1))
        activity.setContentView(root)
        val calls = mutableListOf<String>()
        val selection = mutableStateOf(false)
        val enabledSwitch = mutableStateOf(false)
        val settingSwitch = mutableStateOf(false)
        val choice = mutableStateOf(false)
        val sliderValue = mutableStateOf(.2f)
        try {
            AppConfig.isEInkMode = false
            AppConfig.themeMode = if (night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode, AppConfig.themeMode).commit()
            UiDesignPreferences.write(activity, UiDesignSettings(engine = engine,
                colorMode = UiDesignColorMode.SEED, glass = true, uiFontScale = scale))
            host.setContent { LegadoComposeTheme {
                val palette = rememberAppManagementPalette()
                AppNativeSectionSurface(palette.settings, modifier = Modifier.testTag("section"),
                    drawPanelImage = false) {
                    AppManagementCard(palette, modifier = Modifier.testTag("card"), drawPanelImage = false,
                        onClick = { calls += "card" }, onLongClick = { calls += "long" }) { Text("Card") }
                    AppManagementCard(palette, modifier = Modifier.testTag("disabled"), drawPanelImage = false,
                        enabled = false, onClick = { calls += "wrong" }) { Text("Disabled") }
                    AppManagementListRow("Source", palette, modifier = Modifier.testTag("management"),
                        subtitle = "Details", selected = selection.value,
                        onToggleSelection = { selection.value = !selection.value; calls += "select" },
                        switchChecked = enabledSwitch.value,
                        onSwitchChange = { enabledSwitch.value = it; calls += "switch" },
                        onClick = { calls += "source" }, onEdit = { calls += "edit" }, drawPanelImage = false)
                    LegadoMiuixChoiceRow("Choice", choice.value, palette.miuix,
                        onClick = { choice.value = !choice.value; calls += "choice" },
                        modifier = Modifier.testTag("choice"), compact = true)
                    Box(Modifier.fillMaxWidth().testTag("settingAction")) {
                        NativeFullPageSettingRow(SettingActionSpec(key = "action", title = "Action",
                            onClick = {}, onLongClick = { calls += "settingLong" }),
                            palette.settings, CompactRowPosition(true, false), appUsesMiuix(),
                            drawPanelImage = false, onItemClick = { calls += "setting" })
                    }
                    Box(Modifier.fillMaxWidth().testTag("settingSwitch")) {
                        NativeFullPageSettingRow(SettingSwitchSpec(key = "toggle", title = "Toggle",
                            checked = settingSwitch.value, onCheckedChange = { settingSwitch.value = it; calls += "settingSwitch" }),
                            palette.settings, CompactRowPosition(false, true), appUsesMiuix(),
                            drawPanelImage = false, onItemClick = { fail("Switch must not open row") })
                    }
                    LegadoMiuixSlider(value = sliderValue.value, onValueChange = { sliderValue.value = it; calls += "rate" },
                        palette = palette.miuix, modifier = Modifier.testTag("slider"),
                        valueRange = 0f..1f, steps = 4, onValueChangeFinished = { calls += "finish" })
                }
            } }
            fun settle() {
                repeat(16) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, 900)
                }
            }
            fun nodes() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun tagged(tag: String) = checkNotNull(nodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == tag
            }) { "Missing real component $tag" }
            fun inside(tag: String, predicate: (SemanticsNode) -> Boolean): SemanticsNode {
                val bounds = tagged(tag).boundsInRoot
                return checkNotNull(nodes().filter { n ->
                    val b = n.boundsInRoot
                    b.width > 0 && b.height > 0 && contained(b, bounds) && predicate(n)
                }.maxByOrNull { it.boundsInRoot.width * it.boundsInRoot.height }) { "No actual action inside $tag" }
            }
            fun click(node: SemanticsNode) {
                val f = checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)
                assertTrue(f()); settle()
            }
            fun longClick(node: SemanticsNode) {
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnLongClick)?.action)())
                settle()
            }
            settle()
            val row = inside("card") { it.config.getOrNull(SemanticsActions.OnLongClick) != null }
            assertTrue(row.boundsInRoot.height / activity.resources.displayMetrics.density >= 47f)
            click(row)
            longClick(inside("card") { it.config.getOrNull(SemanticsActions.OnLongClick) != null })
            assertTrue(inside("disabled") { it.config.contains(SemanticsProperties.Disabled) }.config.contains(SemanticsProperties.Disabled))
            val check = inside("management") { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox }
            assertTrue("Checkbox actual clickable bounds ${check.boundsInRoot}", check.boundsInRoot.width / activity.resources.displayMetrics.density >= 47f)
            click(check)
            click(inside("management") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch })
            click(inside("management") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.edit)) == true &&
                it.config.getOrNull(SemanticsActions.OnClick) != null })
            assertTrue(selection.value && enabledSwitch.value)
            click(inside("choice") { it.config.getOrNull(SemanticsActions.OnClick) != null })
            assertTrue(choice.value)
            click(inside("settingAction") { it.config.getOrNull(SemanticsActions.OnClick) != null })
            longClick(inside("settingAction") { it.config.getOrNull(SemanticsActions.OnLongClick) != null })
            click(inside("settingSwitch") { it.config.getOrNull(SemanticsActions.OnClick) != null })
            assertTrue(settingSwitch.value)
            val progress = inside("slider") { it.config.getOrNull(SemanticsActions.SetProgress) != null }
            assertTrue(checkNotNull(progress.config.getOrNull(SemanticsActions.SetProgress)?.action)(.8f))
            settle()
            assertEquals(.8f, sliderValue.value, .001f)
            assertEquals(listOf("card", "long", "select", "switch", "edit", "choice",
                "setting", "settingLong", "settingSwitch", "rate", "finish"), calls)
            println("Actual native shared rows: engine=$engine width=$width scale=$scale card=${row.boundsInRoot.height} selection=${check.boundsInRoot.width} callbacks=$calls")
        } finally {
            host.disposeComposition()
            owner.pause().stop().destroy()
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { e ->
                keys.forEach { e.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is String -> e.putString(key, value)
                    is Int -> e.putInt(key, value)
                    is Boolean -> e.putBoolean(key, value)
                    else -> Unit
                } }
            }.commit()
        }
    }

    private fun contained(child: Rect, parent: Rect): Boolean =
        child.left >= parent.left - 2 && child.right <= parent.right + 2 &&
            child.top >= parent.top - 2 && child.bottom <= parent.bottom + 2

    private fun findRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) repeat(view.childCount) { index -> findRoot(view.getChildAt(index))?.let { return it } }
        return null
    }
}
