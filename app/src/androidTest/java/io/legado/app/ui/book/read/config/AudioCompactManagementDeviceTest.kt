package io.legado.app.ui.book.read.config

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.lib.theme.LocalUiDesignSettings
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Fixture of the actual shared native action row, both UI engines and narrow / large font. */
@RunWith(AndroidJUnit4::class)
class AudioCompactManagementDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun nativeActionTargetsWrapAndRemainClickable() {
        val context = instrumentation.targetContext
        assertEquals("io.legado.app.tts.test", context.packageName)
        for (engine in UiDesignEngine.entries) for (large in listOf(false, true)) {
            val labels = listOf("配置", "+ 新建实例", "诊断", "刷新音色")
            val clicked = mutableListOf<Int>()
            ActivityScenario.launch<AudioResourceManagementActivity>(
                Intent(context, AudioResourceManagementActivity::class.java)
            ).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContentView(ComposeView(activity).apply {
                        setContent {
                            val density = LocalDensity.current.density
                            CompositionLocalProvider(
                                LocalUiDesignSettings provides UiDesignSettings(engine = engine),
                                LocalDensity provides Density(density, if (large) 1.5f else 1f)
                            ) {
                                LegadoComposeTheme {
                                    val palette = rememberAppManagementPalette().miuix
                                    Box(Modifier.width(if (large) 260.dp else 340.dp)) {
                                        AudioCompactActions {
                                            labels.forEachIndexed { index, label ->
                                                AudioCompactAction(label, palette) { clicked.add(index) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    })
                }
                val bounds = labels.map { label ->
                    val node = findAction(label)
                    Rect().also { node.getBoundsInScreen(it) }
                }
                val minPx = (48 * context.resources.displayMetrics.density).toInt() - 1
                bounds.forEach {
                    assertTrue("Target too small: $it / $engine / $large", it.height() >= minPx && it.width() >= minPx)
                }
                if (!large) {
                    assertEquals("Configure and New instance should share first row", bounds[0].top, bounds[1].top)
                }
                for (a in bounds.indices) for (b in a+1 until bounds.size) {
                    assertTrue("Action targets overlap", !Rect.intersects(bounds[a], bounds[b]))
                }
                labels.forEach { assertTrue(findAction(it).performAction(AccessibilityNodeInfo.ACTION_CLICK)) }
                instrumentation.waitForIdleSync()
                scenario.onActivity { assertEquals(labels.indices.toList(), clicked) }
            }
        }
    }

    private fun findAction(label: String): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) {
                var action: AccessibilityNodeInfo? = node
                while (action != null) {
                    if (action.isClickable && action.isEnabled) return action
                    action = action.parent
                }
            }
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        val deadline = SystemClock.uptimeMillis() + 15000L
        while (SystemClock.uptimeMillis() < deadline) {
            find(instrumentation.uiAutomation.rootInActiveWindow)?.let { return it }
            SystemClock.sleep(150)
        }
        throw AssertionError("Missing action: $label")
    }
}
