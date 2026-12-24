package io.legado.app.ui.widget.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.ThemeStorePrefKeys
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignColorSchemes
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
import java.io.File
import java.time.Duration

/** Actual shared dialog frame and native theme; no substitute rendered design. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeThemeVisualRolesTest {
    @Test fun materialExistingThemeAndModal() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 28, 20)
    @Config(qualifiers = "w390dp-h844dp-night-mdpi")
    @Test fun miuixExistingThemeAndModal() = verify(UiDesignEngine.MIUIX, true, 24, 16)

    @Config(qualifiers = "w280dp-h680dp-mdpi")
    @Test fun materialNarrowLarge() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,28,20,280,680,14)
    @Config(qualifiers = "w280dp-h680dp-night-mdpi")
    @Test fun miuixNarrowLarge() = verify(UiDesignEngine.MIUIX,true,24,16,280,680,14)

    private fun verify(engine: UiDesignEngine, night: Boolean, modalDp: Int, actionDp: Int,
        width: Int=390,height:Int=844, fontScale:Int=10) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity).apply { id = View.generateViewId() }
        root.addView(host, FrameLayout.LayoutParams(-1,-1))
        activity.setContentView(root)
        val oldDesign = UiDesignPreferences.read(activity)
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val themePrefs = ThemeStore.prefs(activity)
        val accentKey = ThemeStorePrefKeys.KEY_ACCENT_COLOR
        val themeKeys=setOf(accentKey, ThemeStorePrefKeys.KEY_BACKGROUND_COLOR,
            ThemeStorePrefKeys.KEY_BOTTOM_BACKGROUND, ThemeStorePrefKeys.KEY_TEXT_COLOR_PRIMARY,
            ThemeStorePrefKeys.KEY_TEXT_COLOR_SECONDARY)
        val savedTheme=themePrefs.all.filterKeys{it in themeKeys}
        val accent = 0xffad2825.toInt()
        var dialog: AppDialogStyle? = null
        var menu: AppDialogStyle? = null
        var nativeContainer=Color.Unspecified
        var secondaryContainer = Color.Unspecified
        var primaryContainer = Color.Unspecified
        var primary = Color.Unspecified
        var background = Color.Unspecified
        var oldCorner = 1f
        val enabled=mutableStateOf(true)
        var switches=0
        var confirms=0
        try {
            AppConfig.isEInkMode = false
            AppConfig.themeMode = if (night) "2" else "1"
            oldCorner = AppConfig.uiCornerScale
            AppConfig.uiCornerScale = 1f
            themePrefs.edit().putInt(accentKey, accent)
                .putInt(ThemeStorePrefKeys.KEY_BACKGROUND_COLOR, if(night)0xff171719.toInt() else 0xfff7f6f9.toInt())
                .putInt(ThemeStorePrefKeys.KEY_BOTTOM_BACKGROUND, if(night)0xff171719.toInt() else 0xfff7f6f9.toInt())
                .putInt(ThemeStorePrefKeys.KEY_TEXT_COLOR_PRIMARY, if(night)0xfff8f7fa.toInt() else 0xff19191d.toInt())
                .putInt(ThemeStorePrefKeys.KEY_TEXT_COLOR_SECONDARY, if(night)0xffc4c3ca.toInt() else 0xff62616b.toInt())
                .commit()
            UiDesignPreferences.write(activity, UiDesignSettings(engine=engine, colorMode=UiDesignColorMode.EXISTING, uiFontScale=fontScale))
            host.setContent { LegadoComposeTheme {
                val scheme = MaterialTheme.colorScheme
                val style = rememberAppDialogStyle()
                val menuStyle = rememberAppDialogStyle(AppDialogSurfaceRole.Menu)
                SideEffect { dialog = style; menu=menuStyle; nativeContainer=scheme.surfaceContainer; secondaryContainer=scheme.secondaryContainer
                    primaryContainer=scheme.primaryContainer; primary=scheme.primary; background=scheme.background }
                Box(Modifier.fillMaxSize().background(scheme.background), contentAlignment=Alignment.Center) {
                    AppDialogFrame(title="插件与引擎设置", message="管理已添加的语音引擎",
                        content={ AppDialogSwitchRow("启用", enabled.value, { enabled.value=it;switches++ }) },
                        actions={
                            LegadoMiuixActionButton("取消",style.toMiuixPalette(), {})
                            LegadoMiuixActionButton("确定",style.toMiuixPalette(), { confirms++ }, primary=true)
                        })
                }
            } }
            fun settle() { repeat(30) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                root.layout(0,0,width,height)
            } }
            settle()
            val style = checkNotNull(dialog)
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(dir).mkdirs()
                File(dir,"actual-shared-dialog-${engine.name}-${if(night)"dark" else "light"}.png").outputStream().use{
                    bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
                }
                bitmap.recycle()
            }
            val reference = UiDesignColorSchemes.seed(accent,night,"TONAL_SPOT")
            println("Actual $engine modal=${style.panelRadius} action=${style.actionRadius} primary=${primary.toArgb()} secondaryContainer=${secondaryContainer.toArgb()} background=${background.toArgb()}")
            assertEquals(modalDp.dp,style.panelRadius)
            assertEquals(actionDp.dp,style.actionRadius)
            assertEquals(16.dp, checkNotNull(menu).panelRadius)
            assertEquals(nativeContainer.toArgb(),style.surface.toArgb())
            assertNotEquals("Native modal must have a visible surface hierarchy",background.toArgb(),style.surface.toArgb())
            assertEquals(night, background.luminance()<.2f)
            assertEquals(reference.secondaryContainer,secondaryContainer)
            assertEquals(reference.primaryContainer,primaryContainer)
            assertEquals(accent,ThemeStore.originalAccentColor(activity))
            assertTrue(primary != Color.Unspecified && background != Color.Unspecified)
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun button(label:String)=checkNotNull(nodes().firstOrNull{ n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true &&
                    n.config.getOrNull(SemanticsActions.OnClick)!=null
            }) { "No live button "+label }
            val cancel=button("取消")
            val confirm=button("确定")
            println("Native actions physical visual gap="+(confirm.boundsInRoot.left-cancel.boundsInRoot.right)+
                " touch cancel="+cancel.touchBoundsInRoot+" confirm="+confirm.touchBoundsInRoot)
            assertTrue("Dialog actions must not be touching",confirm.boundsInRoot.left-cancel.boundsInRoot.right>=7f)
            assertTrue(cancel.touchBoundsInRoot.height>=47f && confirm.touchBoundsInRoot.height>=47f)
            assertTrue(cancel.touchBoundsInRoot.width>=47f && confirm.touchBoundsInRoot.width>=47f)
            assertTrue(cancel.touchBoundsInRoot.right<=confirm.touchBoundsInRoot.left+1f)
            assertTrue(confirm.touchBoundsInRoot.right<=width+.01f)
            assertTrue(checkNotNull(confirm.config.getOrNull(SemanticsActions.OnClick)?.action)())
            settle()
            assertEquals(1,confirms)
            val switch=checkNotNull(nodes().firstOrNull{n->n.config.getOrNull(SemanticsProperties.Role)==Role.Switch &&
                n.config.getOrNull(SemanticsActions.OnClick)!=null})
            assertTrue(checkNotNull(switch.config.getOrNull(SemanticsActions.OnClick)?.action)())
            settle()
            assertEquals(1,switches)
            assertFalse(enabled.value)
            AppConfig.uiCornerScale = .75f
            // Root theme and style reobserve the persisted theme revision.
            ThemeStore.markChanged(activity)
            settle()
            assertEquals(modalDp * .75f, checkNotNull(dialog).panelRadius.value, .01f)
            assertEquals(actionDp * .75f, checkNotNull(dialog).actionRadius.value, .01f)
        } finally {
            host.disposeComposition()
            controller.pause().stop().destroy()
            AppConfig.uiCornerScale = oldCorner
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            UiDesignPreferences.write(activity, oldDesign)
            themePrefs.edit().also { edit -> themeKeys.forEach { edit.remove(it) }
                savedTheme.forEach { (key,value) -> if(value is Int) edit.putInt(key,value) } }.commit()
        }
    }

    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)repeat(view.childCount){i->findRoot(view.getChildAt(i))?.let{return it}}
        return null
    }
}
