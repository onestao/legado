package io.legado.app.ui.book.read

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.databinding.ActivitySearchContentBinding
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import splitties.init.injectAsAppCtx
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Native scrolling interaction in the actual FastScrollRecyclerView used by in-book search. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h540dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReadingSearchScrollTest {
    @Before fun requireRealNativeResources() {
        assumeTrue("Native QA requires -PnativeQaResources=true",
            System.getProperty("native.qa.resources.enabled") == "true")
    }
    @Test fun verticalFingerGestureMovesRealReadingSearchListAndCanReturnToTop() {
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        // Robolectric's installed fixture has no APK certificate. Supply only synthetic
        // nonofficial signature bytes before TitleBar loads AppConst's real fingerprint.
        // This mutates the test sandbox package, not production signature verification.
        @Suppress("DEPRECATION")
        val fixture=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(fixture.signatures.isNullOrEmpty()) fixture.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        val observed=app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures
        assertTrue("Synthetic fixture must provide a signature to AppConst",!observed.isNullOrEmpty())
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        activity.setTheme(R.style.AppTheme_Light)
        // The production XML supplies FastScroller's required constructor attributes
        // and actual ConstraintLayout adjacency rather than a synthetic detached View.
        val binding = ActivitySearchContentBinding.inflate(activity.layoutInflater)
        val root = binding.root
        val list = binding.recyclerView
        binding.tvSearchEmptyPrompt.visibility = View.INVISIBLE
        binding.fbStop.visibility = View.INVISIBLE
        val manager = LinearLayoutManager(activity)
        list.layoutManager = manager
        list.setFastScrollEnabled(true)
        list.setHideScrollbar(false)
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = 120
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
                object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64)
                    setTextColor(Color.BLACK)
                    setBackgroundColor(Color.WHITE)
                }) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                (holder.itemView as TextView).text = "Chapter result ${position + 1} · synthetic reading fixture"
            }
        }
        activity.setContentView(root)
        try {
            fun settle() {
                repeat(8) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 360, 540)
                }
            }
            settle()
            assertEquals(0, manager.findFirstVisibleItemPosition())
            assertTrue("Production result viewport must be measurable",list.width>0 && list.height>150)
            val before = render(root)
            try {
                val downTime = SystemClock.uptimeMillis()
                val samples = listOf(MotionEvent.ACTION_DOWN to .86f, MotionEvent.ACTION_MOVE to .75f,
                    MotionEvent.ACTION_MOVE to .56f, MotionEvent.ACTION_MOVE to .36f,
                    MotionEvent.ACTION_MOVE to .16f, MotionEvent.ACTION_UP to .16f)
                val x=list.left+list.width*.40f
                for ((index, pair) in samples.withIndex()) {
                    val y=list.top+list.height*pair.second
                    val event = MotionEvent.obtain(downTime, downTime + index * 45L, pair.first, x, y, 0)
                    try { root.dispatchTouchEvent(event) } finally { event.recycle() }
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45))
                }
                list.stopScroll()
                settle()
                assertTrue("Real touch gesture should scroll actual RecyclerView", manager.findFirstVisibleItemPosition() > 0)
                val after = render(root)
                try {
                    assertTrue("Native search result frame changed", !before.sameAs(after))
                    val output=System.getProperty("native.qa.preview.dir")?.let(::File)
                    output?.mkdirs()
                    output?.let { dir ->
                        File(dir,"reading-search-synthetic-before.png").outputStream().use { assertTrue(before.compress(Bitmap.CompressFormat.PNG,100,it)) }
                        File(dir,"reading-search-synthetic-after-scroll.png").outputStream().use { assertTrue(after.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    }
                } finally { after.recycle() }
                list.scrollToPosition(0)
                settle()
                assertEquals(0, manager.findFirstVisibleItemPosition())
            } finally { before.recycle() }
        } finally { owner.pause().stop().destroy() }
    }

    private fun render(root: View): Bitmap = Bitmap.createBitmap(360, 540, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply { drawColor(Color.WHITE); root.draw(this) }
    }
}
