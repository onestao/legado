package io.legado.app.ui.widget.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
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

/** Actual DialogFragment and actual shared input used by HTTP import/BGM editors.
 * Synthetic URLs only: do not issue a live request or access the user's history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,
    qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioInputMigrationTest {
    @Test fun materialFilteredHistoryAndCancel() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixFilteredHistoryAndCancel() = verify(UiDesignEngine.MIUIX)

    private fun verify(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity=controller.get()
        assertEquals("应用",activity.getString(R.string.theme_apply))
        val old=UiDesignPreferences.read(activity)
        val oldMode=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val manager=activity.supportFragmentManager
        val repeated="https://example.invalid/same"
        val different="https://example.invalid/other"
        val deleted=mutableListOf<String>()
        val accepted=mutableListOf<String>()
        try {
            AppConfig.isEInkMode=false
            AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
            UiDesignPreferences.write(activity,UiDesignSettings(engine=engine,
                colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt(),uiFontScale=10))
            fun open():ComposeSuggestionTextInputDialog {
                val dialog=ComposeSuggestionTextInputDialog.createFiltered(
                    title="导入在线音源",hint="url",suggestions=listOf(different,repeated,repeated),
                    positiveText="确定",negativeText="取消",
                    onPositive={accepted+=it},onSuggestionDeleted={deleted+=it})
                dialog.show(manager,"history")
                manager.executePendingTransactions()
                return dialog
            }
            fun settle(dialog: ComposeDialogFragment) {
                repeat(24) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    dialog.dialog?.window?.decorView?.let { root ->
                        root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(700,View.MeasureSpec.AT_MOST))
                        root.layout(0,0,root.measuredWidth,root.measuredHeight)
                    }
                    manager.executePendingTransactions()
                }
            }
            fun nodes(dialog: ComposeDialogFragment, merged:Boolean=true):List<SemanticsNode> =
                checkNotNull(findRoot(dialog.requireDialog().window!!.decorView)).semanticsOwner.getAllSemanticsNodes(merged)
            fun field(dialog:ComposeDialogFragment) = checkNotNull(nodes(dialog).firstOrNull {
                SemanticsActions.SetText in it.config
            })
            fun type(dialog:ComposeDialogFragment,value:String) {
                val f=field(dialog)
                f.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
                assertTrue(checkNotNull(f.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(value)))
                settle(dialog)
            }
            fun labels(dialog:ComposeDialogFragment,label:String)=nodes(dialog,false).filter{
                it.config.getOrNull(SemanticsProperties.Text)?.any{ text->text.text==label }==true
            }
            fun click(node: SemanticsNode)=assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            fun action(dialog:ComposeDialogFragment,label:String)=checkNotNull(nodes(dialog).firstOrNull{
                it.config.getOrNull(SemanticsProperties.Text)?.any{ text->text.text==label }==true &&
                    SemanticsActions.OnClick in it.config
            })
            var dialog=open()
            settle(dialog)
            type(dialog,"HTTPS://example.invalid/sa")
            assertEquals(2,labels(dialog,repeated).size)
            assertTrue(labels(dialog,different).isEmpty())
            assertEquals(true,field(dialog).config.getOrNull(SemanticsProperties.Focused))
            capture(dialog,"filtered-"+engine.name)
            val deleteLabel=activity.getString(R.string.delete)
            click(action(dialog,deleteLabel))
            settle(dialog)
            assertEquals(listOf(repeated),deleted)
            assertEquals(1,labels(dialog,repeated).size)
            assertTrue(accepted.isEmpty())
            click(action(dialog,repeated))
            settle(dialog)
            click(action(dialog,"确定"))
            manager.executePendingTransactions()
            assertEquals(listOf(repeated),accepted)
            dialog=open()
            settle(dialog)
            type(dialog,"https://example.invalid/cancelled")
            click(action(dialog,"取消"))
            manager.executePendingTransactions()
            assertEquals(listOf(repeated),accepted)
            assertEquals(listOf(repeated),deleted)

            var saved=""
            val group=ComposeTextInputDialog.create(
                title="编辑分组",hint="分组名称",initialValue="原分组",maxLines=1,
                positiveText="确定",negativeText="取消",validateInput={it.isNotBlank()},
                onPositive={saved=it.trim()})
            group.show(manager,"group");manager.executePendingTransactions();settle(group)
            type(group,"  ")
            click(action(group,"确定"));settle(group)
            assertEquals("",saved)
            type(group," 新分组 ");click(action(group,"确定"));manager.executePendingTransactions()
            assertEquals("新分组",saved)
            val tags=ComposeTextInputDialog.create(title="编辑标签",hint="标签用逗号分隔",
                initialValue="旧标签",positiveText="确定",negativeText="取消",
                onPositive={saved=it.split(',', '，').map(String::trim).filter(String::isNotBlank).distinct().joinToString(",")})
            tags.show(manager,"tags");manager.executePendingTransactions();settle(tags)
            type(tags,"日常， 战斗,日常 ");click(action(tags,"确定"));manager.executePendingTransactions()
            assertEquals("日常,战斗",saved)
        } finally {
            controller.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk;UiDesignPreferences.write(activity,old)
        }
    }
    private fun capture(dialog: ComposeDialogFragment,name:String) {
        val dir=System.getProperty("native.qa.preview.dir")?:return
        val root=dialog.requireDialog().window!!.decorView
        val b=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
        root.draw(Canvas(b));File(dir).mkdirs()
        File(dir,"$name.png").outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
        b.recycle()
    }
    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)for(i in 0 until view.childCount)findRoot(view.getChildAt(i))?.let{return it}
        return null
    }
}
