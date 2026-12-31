package io.legado.app.ui.main.bookshelf

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.constraintlayout.widget.ConstraintLayout
import io.legado.app.R
import io.legado.app.ui.main.MainPageRenderAdmission
import io.legado.app.ui.main.bookshelf.style2.ShelfTitleMaterialOwnership
import io.legado.app.ui.widget.MainTopBarView
import io.legado.app.ui.widget.TitleBar
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.After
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

/** Actual authored resource/layout + same native header controls. D1 registration
 * itself never transfers, so do not claim D2 reparent/material/device proof here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ShelfForegroundAnchorNativeTest {
    private var restoreSignature: (() -> Unit)? = null

    @Suppress("DEPRECATION")
    @Before fun requireRealResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        // A real installed package has a signature. Robolectric's unsigned
        // manifest-free fixture must provide it before AppConst initializes
        // through the real TitleBar elevation/theme path.
        val pkg = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        if (pkg.signatures.isNullOrEmpty()) {
            val original = pkg.signatures
            restoreSignature = { pkg.signatures = original }
            pkg.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        }
        assertFalse(app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES)
            .signatures.isNullOrEmpty())
    }

    @After fun restoreTestPackageSignature() {
        restoreSignature?.invoke()
        restoreSignature = null
    }

    private fun render(root: ViewGroup) {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 320, 640)
        }
    }

    @Test fun shelfOneActualCombinedHeaderAndGroupRailOwnSameMeasuredInset() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Light)
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_bookshelf1, null) as ConstraintLayout
        val anchor = root.findViewById<FrameLayout>(R.id.bookshelf_header_anchor)
        val foreground = root.findViewById<ViewGroup>(R.id.bookshelf_header_foreground)
        val bar = root.findViewById<MainTopBarView>(R.id.top_bar)
        val rail = root.findViewById<FrameLayout>(R.id.bookshelf_group_rail)
        val pager = root.findViewById<View>(R.id.view_pager_bookshelf)
        bar.setMainPageRenderLease(requireNotNull(MainPageRenderAdmission().next(null, true, true)))
        bar.setMode(MainTopBarView.Mode.BOOKSHELF)
        var clicks = 0
        bar.moreButton.setOnClickListener { clicks++ }
        activity.setContentView(root)
        try {
            render(root)
            assertSame(root, anchor.parent)
            assertEquals(1, anchor.childCount)
            assertSame(foreground, anchor.getChildAt(0))
            assertSame(foreground, bar.parent)
            assertSame(foreground, rail.parent)
            assertEquals(320, anchor.width)
            assertTrue(bar.height > 0)
            assertEquals(bar.height, foreground.height)
            val lp = pager.layoutParams as ConstraintLayout.LayoutParams
            assertEquals(anchor.id, lp.topToBottom)
            assertEquals(anchor.bottom + lp.topMargin, pager.top)
            val atRest = anchor.height
            // A real measured child of the incumbent group rail, not an
            // estimate of what the production Compose group's height might be.
            rail.addView(View(activity), FrameLayout.LayoutParams(320, 47))
            rail.visibility = View.VISIBLE
            render(root)
            assertEquals(bar.height + rail.height, foreground.height)
            assertEquals(atRest + 47, anchor.height)
            assertEquals(bar.bottom, rail.top)
            assertEquals(anchor.bottom + lp.topMargin, pager.top)
            assertTrue(bar.moreButton.performClick())
            assertEquals(1, clicks)
            rail.visibility = View.GONE
            render(root)
            assertEquals(atRest, anchor.height)
            assertEquals(anchor.bottom + lp.topMargin, pager.top)
            assertSame(bar, root.findViewById<MainTopBarView>(R.id.top_bar))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun shelfTwoActualTitleSurfaceOnlyOwnershipRestoresSameToolbarAndBounds() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Light)
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_bookshelf2, null) as ConstraintLayout
        val anchor = root.findViewById<FrameLayout>(R.id.bookshelf_header_anchor)
        val title = root.findViewById<TitleBar>(R.id.title_bar)
        val refresh = root.findViewById<View>(R.id.refresh_layout)
        val empty = root.findViewById<View>(R.id.tv_empty_msg)
        val background = ColorDrawable(Color.rgb(18, 43, 76)).apply { alpha = 143 }
        title.background = background
        title.elevation = 2.5f
        title.translationZ = 1.5f
        title.title = "Real title"
        val toolbar = title.toolbar
        activity.setContentView(root)
        val surface = ShelfTitleMaterialOwnership(title)
        try {
            render(root)
            assertSame(root, anchor.parent)
            assertEquals(1, anchor.childCount)
            assertSame(title, anchor.getChildAt(0))
            assertEquals(320, anchor.width)
            assertTrue(title.height > 0)
            assertEquals(title.height, anchor.height)
            assertEquals(anchor.id, (refresh.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
            assertEquals(anchor.id, (empty.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
            assertEquals(anchor.bottom, refresh.top)
            val oldHeight = title.height
            surface.setMaterialOwned(false) // no adoption; incumbent unchanged
            assertSame(background, title.background)
            surface.setMaterialOwned(true)
            surface.setMaterialOwned(true)
            render(root)
            assertNull(title.background)
            assertEquals(0f, title.elevation, 0f)
            assertEquals(0f, title.translationZ, 0f)
            assertSame(toolbar, title.toolbar)
            assertEquals("Real title", title.title)
            assertEquals(oldHeight, title.height)
            assertEquals(anchor.bottom, refresh.top)
            surface.setMaterialOwned(false)
            surface.setMaterialOwned(false)
            assertSame(background, title.background)
            assertEquals(143, checkNotNull(title.background).alpha)
            assertEquals(2.5f, title.elevation, 0f)
            assertEquals(1.5f, title.translationZ, 0f)
            assertSame(toolbar, title.toolbar)
            assertSame(title, anchor.getChildAt(0))
        } finally {
            surface.setMaterialOwned(false)
            controller.pause().stop().destroy()
        }
    }
}
