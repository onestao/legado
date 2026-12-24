package io.legado.app.ui.book.read.config

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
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
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioResourceHomeTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun materialNativeDestinations() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixNativeDestinationsDark() = verify(UiDesignEngine.MIUIX, true)
    private fun verify(engine: UiDesignEngine, night: Boolean) {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val oldMode = AppConfig.themeMode; val oldInk = AppConfig.isEInkMode
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + PreferKey.themeMode
        val saved = prefs.all.filterKeys { it in keys }
        val oldDefault = AppConfig.ttsEngine
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(360,720))
        activity.setContentView(root)
        val calls = mutableListOf<AudioResourceManagementActivity.Section>()
        try {
            val mode = if (night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
                engine = engine, colorMode = UiDesignColorMode.SEED, seedArgb = 0xff6750a4.toInt(), glass = false, uiFontScale = 10))
            host.setContent { LegadoComposeTheme { AudioResourceHome({}, { calls.add(it) }) } }
            fun settle() {
                repeat(12) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                    root.layout(0,0,360,720)
                }
            }
            settle()
            fun frame() = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also {
                root.draw(Canvas(it))
            }
            val tag = "audio-destination:" + AudioResourceManagementActivity.Section.ENGINES.name
            fun firstRowBounds() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                .first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }.boundsInRoot
            val plainBounds = firstRowBounds()
            // Validate the actual initial scroll position, before any ScrollToIndex.
            // The prior end-of-traversal capture was intentionally scrolled and
            // therefore is not representative of this first screen.
            fun textBounds(resId: Int) = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                .first { node -> node.config.getOrNull(SemanticsProperties.Text)?.any {
                    it.text == activity.getString(resId)
                } == true }.boundsInRoot
            val toolbarTitle = textBounds(io.legado.app.R.string.audio_resource_management)
            val firstHeading = textBounds(io.legado.app.R.string.audio_resource_group_resources)
            val density = activity.resources.displayMetrics.density
            assertTrue("Initial section heading must be completely visible: toolbar=$toolbarTitle heading=$firstHeading",
                firstHeading.top >= toolbarTitle.bottom &&
                    firstHeading.height >= 12f * density &&
                    firstHeading.bottom <= root.height.toFloat())
            assertTrue("First native destination must appear below its header",
                plainBounds.top >= firstHeading.bottom)
            println("INITIAL $engine toolbar=$toolbarTitle heading=$firstHeading firstRow=$plainBounds viewport=${root.width}x${root.height} density=$density")
            val plain = frame()
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val out = File(dir).apply { mkdirs() }
                File(out, "audio-home-" + engine.name + (if (night) "-dark-initial.png" else "-light-initial.png"))
                    .outputStream().use { assertTrue(plain.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(glass = true))
            settle()
            val material = frame()
            try {
                val row = firstRowBounds()
                assertEquals("Glass must not move ordinary native list rows", plainBounds, row)
                // User approved true glass on floating/overlay controls only, not on
                // normal lists. Compare actual row interior pixels across the toggle;
                // D's dedicated GPU/overlay tests own glass material appearance.
                fun delta(a: Int, b: Int): Int = listOf(0, 8, 16).maxOf {
                    kotlin.math.abs(((a ushr it) and 255) - ((b ushr it) and 255))
                }
                var changed = 0
                for (fraction in listOf(.35f, .55f, .75f)) {
                    val x = (row.left + row.width * fraction).toInt()
                    for (y in listOf((row.top + 6).toInt(), (row.top + 10).toInt(), (row.bottom - 6).toInt(), (row.bottom - 10).toInt())) {
                        if (x in 0 until plain.width && y in 0 until plain.height &&
                            delta(plain.getPixel(x,y), material.getPixel(x,y)) >= 8) changed++
                    }
                }
                assertEquals("Enabling overlay glass must not dye ordinary native settings rows", 0, changed)
                System.getProperty("native.qa.preview.dir")?.let { dir ->
                    val out = File(dir).apply { mkdirs() }
                    listOf("off" to plain, "on" to material).forEach { (label, bitmap) ->
                        File(out, "audio-home-glass-" + engine.name + "-" + label + ".png").outputStream().use {
                            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                        }
                    }
                }
            } finally { plain.recycle(); material.recycle() }
            val sections = audioResourceDestinationGroups.flatMap { (_, destinations) -> destinations.map { it.section } }
            assertEquals(AudioResourceManagementActivity.Section.entries.filter {
                it != AudioResourceManagementActivity.Section.HOME
            }.toSet(), sections.toSet())
            assertEquals(sections.size, sections.distinct().size)
            fun nodes() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            for ((groupIndex, group) in audioResourceDestinationGroups.withIndex()) {
                val scroll = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == "audio-settings-list" }
                assertTrue(checkNotNull(scroll.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)(groupIndex))
                settle()
                for (destination in group.second) {
                    val section = destination.section
                    val node = nodes().firstOrNull {
                        it.config.getOrNull(SemanticsProperties.TestTag) == "audio-destination:" + section.name
                    } ?: error("Missing real row " + section)
                    val minTarget = 48f * activity.resources.displayMetrics.density
                assertTrue("Real navigation row must be at least 48dp: $section",
                    node.boundsInRoot.width >= minTarget && node.boundsInRoot.height >= minTarget)
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
                    settle()
                }
            }
            assertEquals(sections, calls)
            assertEquals(oldDefault, AppConfig.ttsEngine)
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val out = File(dir).apply { mkdirs() }
                val bmp = Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                try {
                    root.draw(Canvas(bmp))
                    File(out,"audio-home-" + engine.name + (if(night) "-dark-after-navigation.png" else "-light-after-navigation.png"))
                        .outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
                } finally { bmp.recycle() }
            }
        } finally {
            host.disposeComposition()
            owner.pause().stop().destroy()
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                saved.forEach { (k,v) -> when(v) {
                    is String -> edit.putString(k,v); is Int -> edit.putInt(k,v)
                    is Boolean -> edit.putBoolean(k,v); is Long -> edit.putLong(k,v)
                    is Float -> edit.putFloat(k,v)
                    is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }
    private fun findRoot(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findRoot(v.getChildAt(i))?.let { return it }
        return null
    }
}
