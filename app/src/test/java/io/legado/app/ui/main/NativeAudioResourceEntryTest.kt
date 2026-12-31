package io.legado.app.ui.main

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.readAloudResourceAction
import io.legado.app.ui.book.read.config.openReadAloudAiProviders
import io.legado.app.ui.book.read.config.ReadAloudConfigDialog
import io.legado.app.ui.book.read.config.ReadAloudConfigGroup
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.main.my.*
import io.legado.app.ui.widget.compose.LegadoComposeTheme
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioResourceEntryTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun actualMyGroupedSearchOpensOneHubHome() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val frame = FrameLayout(activity)
        val view = ComposeView(activity)
        frame.addView(view, FrameLayout.LayoutParams(420,720))
        activity.setContentView(frame)
        val query = mutableStateOf("")
        val presentation = MyPagePresentation("")
        val actualRow = audioManagementMyRow(activity)
        try {
            view.setContent { LegadoComposeTheme {
                MySettingsScreen(listOf(MySettingsSectionModel("Audio", listOf(actualRow))),
                    emptyList(), query.value, "", presentation, true, 1L, MyWebServiceUiState(false,""), MyWebServiceUiState(false,""),
                    {},{}, {}, {}, {}, {key,_ ->
                        assertEquals(actualRow.key,key)
                        openMyAudioResources(activity)
                    })
            }}
            fun settle() { repeat(12) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                frame.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                frame.layout(0,0,420,720)
            }}
            settle()
            for (alias in listOf("朗读引擎管理","插件","配乐","多角色")) {
                presentation.changeQuery(alias)
                query.value = alias
                settle()
                val row = checkNotNull(findRoot(view)).semanticsOwner.getAllSemanticsNodes(true)
                    .filter { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:"+actualRow.key }
                assertEquals(1,row.size)
                assertTrue(row.single().boundsInRoot.width>0)
                assertTrue(checkNotNull(row.single().config.getOrNull(SemanticsActions.OnClick)?.action)())
                val intent = shadowOf(activity).nextStartedActivity
                assertEquals(AudioResourceManagementActivity::class.java.name,intent.component?.className)
                assertFalse(intent.extras?.keySet()?.isEmpty() ?: true)
                assertTrue(intent.extras?.keySet()?.any { intent.extras?.get(it).toString()=="HOME" }==true)
            }
        } finally {
            view.disposeComposition()
            owner.pause().stop().destroy()
        }
    }
    @Test fun productionPreferenceRowAndProviderActionsUseTheRealDestinations() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        try {
            for(section in listOf(AudioResourceManagementActivity.Section.ENGINES,
                AudioResourceManagementActivity.Section.PLUGINS,
                AudioResourceManagementActivity.Section.VOICES,
                AudioResourceManagementActivity.Section.BGM)) {
                val row=readAloudResourceAction(activity,"key","title",null,section)
                assertTrue(row.enabled)
                row.onClick()
                val intent=shadowOf(activity).nextStartedActivity
                assertEquals(AudioResourceManagementActivity::class.java.name,intent.component?.className)
                assertTrue(intent.extras?.keySet()?.any { intent.extras?.get(it).toString()==section.name }==true)
            }
            openReadAloudAiProviders(activity)
            val ai=shadowOf(activity).nextStartedActivity
            assertEquals(ConfigActivity::class.java.name, ai.component?.className)
            assertEquals(ConfigTag.AI_CONFIG,ai.getStringExtra("configTag"))
            assertEquals("aiManageProviders",ai.getStringExtra("targetKey"))
        } finally { owner.pause().stop().destroy() }
    }
    @Test fun preferenceGroupFactorySuppliesTheSameNamedTabForTheReturnRoute() {
        for (group in ReadAloudConfigGroup.entries) {
            val restored = ReadAloudConfigDialog.forAudioPreferenceGroup(group.name)
            assertEquals(group.name, restored.arguments?.getString("readAloudSelectedGroup"))
        }
        val unknown = ReadAloudConfigDialog.forAudioPreferenceGroup("not-a-group")
        assertEquals(ReadAloudConfigGroup.Base.name, unknown.arguments?.getString("readAloudSelectedGroup"))
        val absent = ReadAloudConfigDialog.forAudioPreferenceGroup(null)
        assertEquals(ReadAloudConfigGroup.Base.name, absent.arguments?.getString("readAloudSelectedGroup"))
    }
    private fun findRoot(view: View): ViewRootForTest? {
        if(view is ViewRootForTest) return view
        if(view is ViewGroup) for(i in 0 until view.childCount)
            findRoot(view.getChildAt(i))?.let { return it }
        return null
    }
}
