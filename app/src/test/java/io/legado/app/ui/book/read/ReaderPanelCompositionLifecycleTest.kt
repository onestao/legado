package io.legado.app.ui.book.read

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderPanelCompositionLifecycleTest {
    @Before fun requireNativeResources() {
        assumeTrue("Requires -PnativeQaResources=true",System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun hiddenLinearAndFrameHostsMountOnlyOnOpenAndReleaseExactlyOnce() {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val root=FrameLayout(activity)
        activity.setContentView(root)
        val hosts=listOf<ViewGroup>(LinearLayout(activity),FrameLayout(activity))
        try {
            for(host in hosts) {
                host.visibility=View.GONE
                root.addView(host,FrameLayout.LayoutParams(360,320))
                var mounted=0
                var disposed=0
                // Business state intentionally lives outside the composition lifetime.
                var businessCounter=7
                val composition=ReaderPanelComposition(host,{
                    if(host is LinearLayout) LinearLayout.LayoutParams(-1,-2)
                    else FrameLayout.LayoutParams(-1,-1)
                }) {
                    DisposableEffect(Unit) {
                        mounted++
                        onDispose { disposed++ }
                    }
                }
                fun settle() {
                    repeat(8) {
                        Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY))
                        root.layout(0,0,360,480)
                    }
                }
                settle();assertEquals(0,host.childCount);assertEquals(0,mounted)
                repeat(3) { n ->
                    host.visibility=View.VISIBLE
                    val child=composition.mount()
                    assertSame(child,composition.mount())
                    settle()
                    assertEquals(1,host.childCount)
                    assertTrue((child as ComposeView).hasComposition)
                    assertEquals(n+1,mounted)
                    businessCounter++
                    host.visibility=View.GONE
                    composition.unmount();composition.unmount()
                    settle()
                    assertEquals(0,host.childCount);assertNull(composition.view)
                    assertEquals(n+1,disposed)
                    assertEquals(8+n,businessCounter)
                }
                assertEquals(mounted,disposed)
                root.removeView(host)
            }
        } finally { owner.pause().stop().destroy() }
    }
}
