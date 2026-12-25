package io.legado.app.ui.main.explore

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.FragmentActivity
import androidx.activity.ComponentDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.help.source.exploreKinds
import io.legado.app.help.source.clearExploreKindsCache
import io.legado.app.data.entities.rule.ExploreKind
import io.legado.app.databinding.FragmentExploreBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
import io.legado.app.ui.widget.RoundedTagBarView
import io.legado.app.utils.GSON
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import splitties.init.injectAsAppCtx
import java.io.File
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

/**
 * Real ExploreFragment, its legacy top bar/RecyclerView, Room source and
 * native dialog. Fixture has only select controls, no discover/search/login
 * URLs or network JS. No live source or user credentials are involved.
 */
/** Local synthetic source rendezvous: the test explicitly releases each actual IO action. */
object NativeDiscoveryAsyncFixture {
    class Gate {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
    }
    @Volatile private var gate = Gate()
    fun reset(): Gate = Gate().also { gate = it }
    @JvmStatic fun awaitRelease() {
        val active = gate
        active.started.countDown()
        check(active.release.await(12, TimeUnit.SECONDS)) { "Fixture did not release source IO" }
    }
    fun releaseCurrent() = gate.release.countDown()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDiscoveryGlobalSelectTest {
    @Test fun materialLightActualSelectors() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 844, 10)
    @Test fun miuixLightActualSelectors() = verify(UiDesignEngine.MIUIX, false, 390, 844, 10)
    @Config(qualifiers = "zh-rCN-w320dp-h720dp-night-mdpi")
    @Test fun materialDarkNarrowActualSelectors() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE, true, 320, 720, 12)
    @Config(qualifiers = "zh-rCN-w320dp-h720dp-night-mdpi")
    @Test fun miuixDarkNarrowActualSelectors() =
        verify(UiDesignEngine.MIUIX, true, 320, 720, 12)

    private fun verify(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, fontScale: Int) {
        assertEquals("Dedicated native QA requires -PnativeQaResources=true", "true",
            System.getProperty("native.qa.resources.enabled"))
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,
            PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        assertEquals("取消", app.getString(R.string.cancel))

        val oldDesign = UiDesignPreferences.read(app)
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val oldDiscoveryMode = AppConfig.discoveryPageMode
        val oldSource = AppConfig.modernDiscoverySourceUrl
        AppConfig.themeMode = if (dark) "2" else "1"
        AppConfig.isEInkMode = false
        val oldDialogAlpha = AppConfig.dialogAlpha
        AppConfig.dialogAlpha = 100
        UiDesignPreferences.write(app, UiDesignSettings(engine=engine, colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(), uiFontScale=fontScale))
        AppConfig.discoveryPageMode = AppConfig.DISCOVERY_PAGE_MODE_MODERN
        assertEquals(dark, AppConfig.isNightTheme)

        val sourceKey = "https://native-discovery-fixture.invalid"
        val secondKey = "https://native-discovery-second.invalid"
        val labels = listOf("线路","模式","频道")
        val options = listOf(
            List(9) { "线路${it + 1}" },
            listOf("阅读","听书"),
            listOf("推荐","新书","热门","完结")
        )
        val kinds = labels.mapIndexed { index, label ->
            val count = "fixture-calls-$index"
            // Local deterministic source action, no network. Prove the original
            // action runs once before the page reloads each changed selection.
            val pause = if (index == 0)
                "if (String(infoMap.get('fixture-delay-action')) === '1') { Packages.io.legado.app.ui.main.explore.NativeDiscoveryAsyncFixture.awaitRelease(); };" else ""
            val action = pause + "infoMap.put('$count', String(Number(infoMap.get('$count') || 0) + 1));"
            ExploreKind(title=label, type=ExploreKind.Type.select, action=action,
                chars=options[index].toTypedArray<String?>(), default=options[index][0])
        }
        assertTrue(kinds.all { it.url == null })
        val source = BookSource(bookSourceUrl=sourceKey, bookSourceName="Native selector fixture",
            exploreUrl=GSON.toJson(kinds))
        val secondKinds= listOf(ExploreKind(title="备用线",type=ExploreKind.Type.select,
            action="infoMap.put('fixture-b-calls', '1');",chars=arrayOf<String?>("乙一","乙二"),default="乙一"))
        val second=BookSource(bookSourceUrl=secondKey,bookSourceName="Native second fixture",exploreUrl=
            "@js: if (String(infoMap.get('fixture-delay-kinds')) === '1') { Packages.io.legado.app.ui.main.explore.NativeDiscoveryAsyncFixture.awaitRelease(); }; " +
                GSON.toJson(GSON.toJson(secondKinds)))
        assertTrue(secondKinds.all { it.url == null })
        fun <T> worker(block: () -> T): T {
            val task = FutureTask<T> { block() }
            Thread(task).start()
            return task.get(20, TimeUnit.SECONDS)
        }
        worker { appDb.bookSourceDao.insert(source); appDb.bookSourceDao.insert(second) }
        AppConfig.modernDiscoverySourceUrl = sourceKey

        val oldFramePaused=ShadowChoreographer.isPaused()
        val oldFrameDelay=ShadowChoreographer.getFrameDelay()
        var primaryFailure:Throwable?=null
        var cleanupFailure:Throwable?=null
        fun cleanup(action:()->Unit) {
            try { action() } catch(error:Throwable) {
                val previous=primaryFailure ?: cleanupFailure
                if(previous==null) cleanupFailure=error
                else if(previous!==error) runCatching { previous.addSuppressed(error) }
            }
        }
        try {
        // Query the real Room flow independently: no UI assignment or rule-cache prewarm.
        val actualRows=worker { runBlocking { withTimeout(8_000L) { appDb.bookSourceDao.flowExplore().first() } } }
        assertTrue("Actual enabled selector-only source in Room flow",
            actualRows.any { it.bookSourceUrl==sourceKey && it.enabledExplore && it.hasExploreUrl })
        assertTrue("Actual enabled second source in Room flow",
            actualRows.any { it.bookSourceUrl==secondKey && it.enabledExplore && it.hasExploreUrl })
        println("DISCOVERY-NATIVE ${engine.name} dark=$dark DAO verified fixture rows; count=${actualRows.size}")
        System.out.flush()

        // Explicit frame clock, as in the native reader motion probe. Production
        // animations and actual layout/semantics remain enabled.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        // Real production Fragment; the host has the same Android resources
        // without MainActivity's unrelated start-up services.
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        val root = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(root)
        val fragment = ExploreFragment(1)
        val frame = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val previews = File(System.getProperty("native.qa.preview.dir") ?: "build/reports/native-discovery-select").apply { mkdirs() }
        var modalPending = false
        fun dialog() = fragment.childFragmentManager.fragments.filterIsInstance<ComposeChoiceListDialog>()
            .lastOrNull { it.dialog?.isShowing == true }
        fun dialogView() = dialog()?.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)
        fun composeOwner() = dialogView()?.let(::findComposeRoot)
        fun nodes(merged:Boolean=true) = composeOwner()?.semanticsOwner?.getAllSemanticsNodes(merged).orEmpty()
        fun textOf(node: androidx.compose.ui.semantics.SemanticsNode) =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun labelNode(text:String) = nodes(false).firstOrNull { text in textOf(it) &&
            it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0 }
        fun actionNode(text:String) = nodes().firstOrNull {
            text in textOf(it) && SemanticsActions.OnClick in it.config &&
                it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0
        }
        var diagnosticBar:RecyclerView?=null
        var descendantTraversals=0
        var dialogAttempt=0
        var lastOpenedDialog:WeakReference<ComposeChoiceListDialog>?=null
        var lastOpenedDecor:WeakReference<View>?=null
        var lastOpenedId:Int?=null
        val diagnosticFields=listOf("usingModernDiscovery","discoveryModeLoaded","discoverSources",
            "selectedDiscoverSourcePart","selectedDiscoverSource","discoverAllTagItems","discoverSelectItems",
            "discoverSourceVersion","discoverKindsRequestVersion").associateWith { name ->
            ExploreFragment::class.java.getDeclaredField(name).apply { isAccessible=true }
        }
        fun field(name:String)=diagnosticFields.getValue(name).get(fragment)
        fun count(name:String)=(field(name) as? Collection<*>)?.size ?: -1
        var selectionEvidence:(()->String)?=null
        fun checkpoint(step:String, iteration:Int=-1, startedNanos:Long=System.nanoTime()) {
            val runtime=Runtime.getRuntime()
            val usedMiB=(runtime.totalMemory()-runtime.freeMemory())/(1024*1024)
            val part=field("selectedDiscoverSourcePart") as? BookSourcePart
            val selected=field("selectedDiscoverSource") as? BookSource
            val elapsed=(System.nanoTime()-startedNanos)/1_000_000
            println("DISCOVERY-NATIVE ${engine.name} dark=$dark $step i=$iteration elapsedMs=$elapsed heapMiB=$usedMiB " +
                "modern=${field("usingModernDiscovery")} loaded=${field("discoveryModeLoaded")} " +
                "lifecycle=${fragment.lifecycle.currentState}/${fragment.view?.let { fragment.viewLifecycleOwner.lifecycle.currentState }} " +
                "sources=${count("discoverSources")} partA=${part?.bookSourceUrl==sourceKey} partB=${part?.bookSourceUrl==secondKey} " +
                "fullA=${selected?.bookSourceUrl==sourceKey} fullB=${selected?.bookSourceUrl==secondKey} " +
                "global=${count("discoverAllTagItems")} selects=${count("discoverSelectItems")} adapter=${diagnosticBar?.adapter?.itemCount} " +
                "owner=${field("discoverSourceVersion")}/${field("discoverKindsRequestVersion")} " +
                "root=${root.width}x${root.height}/${root.isAttachedToWindow} layout=${root.isLayoutRequested} " +
                "attempt=$dialogAttempt dialogShowing=${dialog()!=null} currentDialogId=${dialog()?.let { System.identityHashCode(it) }} " +
                "decorAttached=${dialogView()!=null} bodyAttached=${dialog()?.view?.isAttachedToWindow} " +
                "previousDialogId=$lastOpenedId previousShowing=${lastOpenedDialog?.get()?.dialog?.isShowing} " +
                "previousDecorAttached=${lastOpenedDecor?.get()?.isAttachedToWindow} " +
                "choiceFragments=${fragment.childFragmentManager.fragments.count { it is ComposeChoiceListDialog }} " +
                "uptimeMs=${SystemClock.uptimeMillis()} nextVsyncMs=${ShadowChoreographer.getNextVsyncTime()}" +
                (selectionEvidence?.let { diagnostic -> " " + runCatching { diagnostic() }.getOrElse {
                    "selectionDiagnosticUnavailable=${it.javaClass.simpleName}"
                } } ?: ""))
            System.out.flush()
        }

        var previousDialogView:View?=null
        fun drawCurrent() {
            if(root.isAttachedToWindow && root.width>0 && root.height>0) {
                frame.eraseColor(Color.TRANSPARENT)
                root.draw(canvas)
            }
            dialogView()?.takeIf { it.width>0 && it.height>0 }?.let { view ->
                frame.eraseColor(Color.TRANSPARENT)
                view.draw(canvas)
            }
        }

        /**
         * The real attached RecyclerView can request layout while this paused test host
         * has no scheduled ViewRoot traversal (root.isLayoutRequested == false).
         * Mark only the real dirty descendant's ancestor path, then run the host's actual
         * measure/layout below. Never assign adapter data, force-bind a holder, invent
         * visible text, unsuppress a layout, or advance the fixture's time budget.
         */
        fun prepareDescendantTraversal():Boolean {
            val bar=diagnosticBar ?: return false
            if(!bar.isAttachedToWindow||!bar.isShown||bar.isComputingLayout||bar.isLayoutSuppressed||
                !(bar.isLayoutRequested||bar.hasPendingAdapterUpdates()))return false
            val ancestors=ArrayList<View>()
            var current:View?=bar
            while(current!=null&&ancestors.size<64) {
                ancestors.add(current)
                if(current===root)break
                current=current.parent as? View
            }
            if(ancestors.lastOrNull()!==root)return false
            ancestors.forEach(View::forceLayout)
            descendantTraversals++
            return true
        }

        fun pump(iteration:Int, label:String, startedNanos:Long) {
            val checkpointFrame=iteration==0 || iteration%64==0
            if(checkpointFrame) checkpoint("$label before-idle",iteration,startedNanos)
            Snapshot.sendApplyNotifications()
            val looper = shadowOf(Looper.getMainLooper())
            // Paused Choreographer delivers VSYNC on clock advancement, not
            // necessarily via a queued Looper message. runOneTask() alone may
            // repeatedly do nothing when the showing dialog awaits its first traversal.
            // Keep the single-task modal schedule, advance only the remaining time
            // of the same 16ms frame; no synthetic window attachment.
            if(modalPending || dialog()!=null) {
                val frameStart=SystemClock.uptimeMillis()
                looper.runOneTask()
                val elapsed=(SystemClock.uptimeMillis()-frameStart).coerceAtLeast(0L)
                if(elapsed<16L) ShadowSystemClock.advanceBy(Duration.ofMillis(16L-elapsed))
            } else looper.idleFor(Duration.ofMillis(16))
            if(checkpointFrame) checkpoint("$label after-idle",iteration,startedNanos)
            activity.supportFragmentManager.executePendingTransactions()
            fragment.childFragmentManager.executePendingTransactions()
            val oldWidth=root.width
            val oldHeight=root.height
            val descendantRequested=prepareDescendantTraversal()
            val relayout=root.isLayoutRequested || descendantRequested || oldWidth!=width || oldHeight!=height
            if(relayout) {
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                root.layout(0,0,width,height)
            }
            val visibleDialog=dialogView()
            val dialogChanged=visibleDialog !== previousDialogView
            previousDialogView=visibleDialog
            var dialogGeometryChanged=false
            visibleDialog?.let { view ->
                val candidate = dialog()?.dialog?.window?.attributes?.width ?: -1
                val dialogWidth = if(candidate>0) candidate.coerceAtMost(width) else (width*0.88f).toInt()
                val oldDialogWidth=view.width
                val oldDialogHeight=view.height
                if(dialogChanged || view.isLayoutRequested || oldDialogWidth!=dialogWidth || oldDialogHeight<=0) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(dialogWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height-40, View.MeasureSpec.AT_MOST))
                    view.layout(0,0,view.measuredWidth,view.measuredHeight)
                    dialogGeometryChanged=oldDialogWidth!=view.width || oldDialogHeight!=view.height
                }
            }
            if(checkpointFrame) {
                checkpoint("$label after-layout",iteration,startedNanos)
                println("DISCOVERY-TRAVERSAL realAncestorLayouts=$descendantTraversals " +
                    "barLayout=${diagnosticBar?.isLayoutRequested} pending=${diagnosticBar?.hasPendingAdapterUpdates()} " +
                    "suppressed=${diagnosticBar?.isLayoutSuppressed}")
                System.out.flush()
            }
            // Real draw on attach/geometry changes and periodic frames. Do not
            // force a full bitmap draw repeatedly against an unchanged root.
            val descendantSettled=descendantRequested&&diagnosticBar?.hasPendingAdapterUpdates()==false
            if(oldWidth!=root.width || oldHeight!=root.height || dialogGeometryChanged || dialogChanged ||
                descendantSettled || checkpointFrame) drawCurrent()
            Snapshot.sendApplyNotifications()
            if(checkpointFrame) checkpoint("$label after-draw",iteration,startedNanos)
        }

        fun await(name:String, condition:()->Boolean) {
            val start=System.nanoTime()
            checkpoint("BEGIN $name",startedNanos=start)
            repeat(650) { iteration ->
                pump(iteration,name,start)
                if(condition()) {
                    assertTrue("Actual root attached for $name",root.isAttachedToWindow && root.width>0 && root.height>0)
                    // Every successful gate has a real final frame; all contrast
                    // pixels and original screenshots still come from actual views.
                    drawCurrent()
                    modalPending=false
                    checkpoint("PASS $name",iteration,start)
                    return
                }
                Thread.sleep(4)
            }
            checkpoint("FAIL $name",650,start)
            // Observation only, once on failure: no task advancement, no arguments,
            // private values, full memory dump or source/cache mutation.
            if(selectionEvidence!=null) {
                runCatching {
                    Thread.getAllStackTraces().entries
                        .filter { (thread,frames) -> thread!==Thread.currentThread() &&
                            (thread.name.startsWith("DefaultDispatcher-worker") ||
                                frames.any { it.className.startsWith("io.legado.app.help.source.") ||
                                    it.className.startsWith("io.legado.app.ui.main.explore.") ||
                                    it.className.startsWith("com.script.rhino.") }) }
                        .sortedBy { it.key.name }.take(8).forEach { (thread,frames) ->
                            println("DISCOVERY-SELECTION-STACK thread=${thread.name.take(60)} state=${thread.state} " +
                                frames.take(18).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" })
                        }
                    System.out.flush()
                }
            }
            val actualText=nodes(false).asSequence().flatMap { textOf(it).asSequence() }.take(16).joinToString(" | ") { it.take(80) }
            fail("Expected $name; dialog=${dialog()!=null}; actual text=$actualText")
        }
        fun checkPixels(label:String, name:String) {
            val compose = checkNotNull(composeOwner())
            val view = compose.view
            assertTrue(view.isAttachedToWindow && view.width>0 && view.height>0)
            val text=checkNotNull(labelNode(label))
            val bounds=text.boundsInRoot
            val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            try {
                // Actual rendered text pixels, not a palette-only calculation.
                image.eraseColor(if(dark) Color.BLACK else Color.WHITE)
                view.draw(Canvas(image))
                val x0=bounds.left.toInt().coerceIn(0,image.width-1)
                val x1=bounds.right.toInt().coerceIn(x0+1,image.width)
                val y0=bounds.top.toInt().coerceIn(0,image.height-1)
                val y1=bounds.bottom.toInt().coerceIn(y0+1,image.height)
                val colors=HashMap<Int,Int>()
                for(y in y0 until y1) for(x in x0 until x1) {
                    val pixel=image.getPixel(x,y)
                    if(Color.alpha(pixel)==255) colors[pixel]=(colors[pixel]?:0)+1
                }
                val background=checkNotNull(colors.maxByOrNull{it.value}).key
                val readable=colors.entries.filter { ColorUtils.calculateContrast(it.key,background)>=4.5 }
                    .sumOf{it.value}
                assertTrue("Actual label $label contrast pixels=$readable bounds=$bounds",readable>=5)
                assertEquals("Actual modal background light/dark",!dark,
                    ColorUtils.calculateLuminance(background)>0.5)
                File(previews,"$name.png").outputStream().use{
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            } finally { image.recycle() }
        }
        fun clickDialog(label:String) {
            modalPending=true
            val node=checkNotNull(actionNode(label))
            assertTrue(node.touchBoundsInRoot.height>=47f)
            assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
        }

        try {
            activity.supportFragmentManager.beginTransaction().add(root.id,fragment).commitNow()
            val binding=FragmentExploreBinding.bind(fragment.requireView())
            binding.topBar.setFiltersExpanded(true)
            val bar=binding.topBar.selectsBar.getChildAt(0) as RecyclerView
            diagnosticBar=bar
            await("all actual global selectors loaded") { bar.adapter?.itemCount==3 }
            binding.topBar.setFiltersExpanded(true)
            val map=checkNotNull(ExploreAdapter.exploreInfoMapList[sourceKey])
            val epochField=ExploreFragment::class.java.getDeclaredField("discoverKindsRequestVersion").apply { isAccessible=true }
            fun ownerEpoch()=epochField.getLong(fragment)
            val switchSource=ExploreFragment::class.java.getDeclaredMethod("selectDiscoverSource",BookSourcePart::class.java)
                .apply { isAccessible=true }
            var preparedVisibleSource:Pair<Int,String>?=null
            fun switchTo(key:String) {
                preparedVisibleSource=null
                // Invoke the actual SourceSelectDialog callback, not a test assignment of selected fields.
                val part=worker { checkNotNull(appDb.bookSourceDao.getBookSourcePart(key)) }
                switchSource.invoke(fragment,part)
                binding.topBar.setFiltersExpanded(true)
            }
            fun activeJobs()=checkNotNull(fragment.viewLifecycleOwner.lifecycleScope.coroutineContext[Job]).children.toSet()
            // Existing actual RoundedTagBarView state before RecyclerView's next layout.
            // Read only; never submit items or force a view update from this diagnostic.
            val actualTagItems=runCatching {
                RoundedTagBarView::class.java.getDeclaredField("items").apply { isAccessible=true }
            }.getOrNull()
            // The actual in-memory kinds map was already initialized by the loaded source.
            // Read existing values only (no getExploreKindsKey(), no DAO/cache requery).
            // Match our synthetic 3-label list without disclosing cache keys or other rules.
            val kindsCacheMethod=runCatching {
                Class.forName("io.legado.app.help.source.BookSourceExtensionsKt")
                    .getDeclaredMethod("getExploreKindsMap").apply { isAccessible=true }
            }.getOrNull()
            fun fixtureCachedKinds():List<Int>? = runCatching {
                val cache=kindsCacheMethod?.invoke(null) as? Map<*,*> ?: return@runCatching null
                cache.values.asSequence().take(64).filterIsInstance<List<*>>().filter { rows ->
                    rows.size==labels.size && rows.map { (it as? ExploreKind)?.title }==labels
                }.map { System.identityHashCode(it) }.take(4).toList()
            }.getOrNull()
            fun observeSelection(index:Int,initial:String,next:String):()->String {
                val started=System.nanoTime()
                val beforeJobs=activeJobs()
                val beforeCache=fixtureCachedKinds()
                val observed=linkedSetOf<Job>()
                val completed=ConcurrentLinkedQueue<String>()
                val label=labels[index]
                val countKey="fixture-calls-$index"
                val expectedText="$label: $next"
                val initialText="$label: $initial"
                fun classify(value:String?,first:String,second:String)=when(value) {
                    null -> "absent"
                    first -> "initial"
                    second -> "expected"
                    else -> "other(length=${value.length})"
                }
                return {
                    val children=activeJobs()
                    (children-beforeJobs).take(8).forEach { job ->
                        if(observed.size<8 && observed.add(job)) {
                            job.invokeOnCompletion { cause ->
                                completed.add("${System.identityHashCode(job)}:${cause?.javaClass?.simpleName ?: "success"}@" +
                                    "${(System.nanoTime()-started)/1_000_000}ms")
                            }
                        }
                    }
                    val holder=bar.findViewHolderForAdapterPosition(index)?.itemView as? TextView
                    val actualModel=(field("discoverSelectItems") as? List<*>)
                        ?.getOrNull(index) as? DiscoverTagItem
                    val item=runCatching { (actualTagItems?.get(binding.topBar.selectsBar) as? List<*>)
                        ?.getOrNull(index) as? RoundedTagBarView.Item }.getOrNull()
                    val currentCache=fixtureCachedKinds()
                    val actionCount=map[countKey]
                    val looper=shadowOf(Looper.getMainLooper())
                    "selection index=$index mapLabel=${classify(map[label],initial,next)} " +
                        "mapSameInstance=${ExploreAdapter.exploreInfoMapList[sourceKey]===map} " +
                        "actionCount=${when(actionCount){null->"absent";"1"->"one";"0"->"zero";else->actionCount.toIntOrNull()?.takeIf{it in 0..99}?.toString()?:"other(length=${actionCount.length})"}} " +
                        "cacheBefore=$beforeCache cacheNow=$currentCache " +
                        "modelMatches=${actualModel?.kind?.title==label} modelDefaultMatches=${actualModel?.kind?.default==initial} " +
                        "adapterText=${classify(item?.text?.toString(),initialText,expectedText)} " +
                        "holderText=${classify(holder?.text?.toString(),initialText,expectedText)} " +
                        "holderShown=${holder?.isShown} barLayout=${bar.isLayoutRequested} " +
                        "barPendingUpdates=${bar.hasPendingAdapterUpdates()} barComputingLayout=${bar.isComputingLayout} " +
                        "barChildren=${bar.childCount} modalPending=$modalPending looperIdle=${looper.isIdle()} " +
                        "lastQueueTimeMs=${looper.getLastScheduledTaskTime().toMillis()} " +
                        "jobsBefore=${beforeJobs.size} jobsCurrent=${children.size} newJobs=" +
                        observed.joinToString(",") { "${System.identityHashCode(it)}:${it.isActive}/${it.isCompleted}/${it.isCancelled}" } +
                        " completions=${completed.take(8).joinToString(",")}"
                }
            }
            fun open(index:Int, selected:String) {
                bar.scrollToPosition(index)
                await("visible real top selector $index") {
                    (bar.findViewHolderForAdapterPosition(index)?.itemView as? TextView)?.let{
                        it.isShown && it.text.toString()=="${labels[index]}: $selected"
                    }==true
                }
                modalPending=true
                dialogAttempt++
                checkpoint("OPEN attempt $dialogAttempt")
                val previousDialog=lastOpenedDialog?.get()
                assertTrue("Previous choice window is no longer shown",previousDialog?.dialog?.isShowing!=true)
                assertTrue(checkNotNull(bar.findViewHolderForAdapterPosition(index)).itemView.performClick())
                await("attached actual dialog ${labels[index]}") {
                    labelNode(labels[index])!=null && actionNode(options[index][0])!=null &&
                        actionNode(options[index][1])!=null
                }
                val currentDialog=checkNotNull(dialog())
                val currentDecor=checkNotNull(dialogView())
                assertTrue("Reopen must use a new real attached DialogFragment",currentDialog!==previousDialog)
                assertTrue("Actual previous choice remains dismissed",previousDialog?.dialog?.isShowing!=true)
                checkpoint("ATTACHED attempt $dialogAttempt")
                lastOpenedDialog=WeakReference(currentDialog)
                lastOpenedDecor=WeakReference(currentDecor)
                lastOpenedId=System.identityHashCode(currentDialog)
                assertEquals(true,actionNode(selected)?.config?.getOrNull(SemanticsProperties.Selected))
                val unselectedLabel=options[index].first { it!=selected }
                for((label,expected) in listOf(selected to true,unselectedLabel to false)) {
                    val actions=nodes().filter {
                        label in textOf(it) && SemanticsActions.OnClick in it.config &&
                            it.boundsInRoot.width>0 && it.boundsInRoot.height>0
                    }
                    assertEquals("Exactly one real action for $label",1,actions.size)
                    val action=actions.single()
                    assertEquals("Actual selectable action state for $label",expected,
                        action.config.getOrNull(SemanticsProperties.Selected))
                    assertEquals("Actual radio accessibility role for $label",Role.RadioButton,
                        action.config.getOrNull(SemanticsProperties.Role))
                    assertTrue("Actual selectable touch bounds for $label",action.touchBoundsInRoot.height>=47f)
                }
                assertTrue(checkNotNull(actionNode(options[index][0])).boundsInRoot.top <
                    checkNotNull(actionNode(options[index][1])).boundsInRoot.top)
                val selectedIndex=options[index].indexOf(selected)
                // Actual selected glyph contrast and a distinct unselected row,
                // not merely the selected semantics marker.
                checkPixels(selected,"${engine.name}-$dark-$index-selected-$selectedIndex")
                val unselected=options[index].first { it!=selected }
                checkPixels(unselected,"${engine.name}-$dark-$index-unselected-for-$selectedIndex")
            }
            labels.indices.forEach { index ->
                val initial=options[index][0]
                val next=options[index][1]
                val count="fixture-calls-$index"
                open(index,initial)
                clickDialog(app.getString(R.string.cancel))
                await("cancel closes $index"){dialogView()==null && fragment.childFragmentManager.fragments.none{it is ComposeChoiceListDialog}}
                assertEquals(initial,map[labels[index]])
                assertNull(map[count])
                open(index,initial)
                selectionEvidence=observeSelection(index,initial,next)
                clickDialog(next)
                checkpoint("actual selection callback returned $index")
                await("actual cache refresh/selection $index") {
                    dialogView()==null && map[labels[index]]==next && map[count]=="1" &&
                        (bar.findViewHolderForAdapterPosition(index)?.itemView as? TextView)?.let{
                            it.isAttachedToWindow&&it.isShown&&it.width>0&&it.height>0&&
                                it.text.toString()=="${labels[index]}: $next"
                        }==true
                }
                // Await just rendered the actual attached root with the real rebound
                // holder and no dialog; retain its pixels as independent visible evidence.
                File(previews,"${engine.name}-$dark-$index-actual-refreshed-chip.png").outputStream().use {
                    check(frame.compress(Bitmap.CompressFormat.PNG,100,it))
                }
                selectionEvidence=null
                open(index,next)
                clickDialog(app.getString(R.string.cancel))
                await("cancel reopened $index"){dialogView()==null && fragment.childFragmentManager.fragments.none{it is ComposeChoiceListDialog}}
                assertEquals(next,map[labels[index]])
                assertEquals("1",map[count])
                // Exercise the actual dialog's registered Android Back handler,
                // including cache identity and absence of a refresh generation.
                val cached=worker { runBlocking { source.exploreKinds() } }
                val beforeBack=ownerEpoch()
                open(index,next)
                (checkNotNull(dialog()?.dialog) as ComponentDialog).onBackPressedDispatcher.onBackPressed()
                await("system Back closes $index"){dialogView()==null && fragment.childFragmentManager.fragments.none{it is ComposeChoiceListDialog}}
                assertEquals(beforeBack,ownerEpoch())
                assertEquals(next,map[labels[index]])
                assertEquals("1",map[count])
                assertSame(cached,worker { runBlocking { source.exploreKinds() } })
            }

            fun startBlockedAction(selected:String,newValue:String): Pair<NativeDiscoveryAsyncFixture.Gate,List<Job>> {
                val gate=NativeDiscoveryAsyncFixture.reset()
                map["fixture-delay-action"]="1"
                open(0,selected)
                val before=activeJobs()
                clickDialog(newValue)
                await("old source action reaches deterministic IO latch") { gate.started.count==0L && dialogView()==null }
                val jobs=activeJobs().filter { it !in before && it.isActive }
                assertTrue("Actual committed action coroutine still waiting",jobs.isNotEmpty())
                map["fixture-delay-action"]="0"
                return gate to jobs
            }
            fun finishBlocked(gate:NativeDiscoveryAsyncFixture.Gate,jobs:List<Job>) {
                gate.release.countDown()
                await("actual prior IO/action coroutine completed") { jobs.all { it.isCompleted } }
            }
            fun visibleTag(index:Int,text:String) = (bar.findViewHolderForAdapterPosition(index)?.itemView as? TextView)
                ?.let { it.isShown && it.text.toString()==text }==true
            fun visibleSourceFirstTag(count:Int,text:String): Boolean {
                if(bar.adapter?.itemCount!=count)return false
                // One actual expansion/scroll per source selection, rather than
                // restarting the same filter animation on every await iteration.
                val request=count to text
                if(preparedVisibleSource!=request) {
                    binding.topBar.setFiltersExpanded(true)
                    bar.scrollToPosition(0)
                    preparedVisibleSource=request
                }
                return visibleTag(0,text)
            }

            // Same source, later explicit selection wins the UI reload generation.
            val (firstGate,firstJobs)=startBlockedAction(options[0][1],options[0][2])
            open(1,options[1][1]);clickDialog(options[1][0])
            await("newer same-source choice refreshed") { dialogView()==null && map["fixture-calls-1"]=="2" &&
                visibleTag(1,"模式: ${options[1][0]}") }
            val sameEpoch=ownerEpoch()
            finishBlocked(firstGate,firstJobs)
            assertEquals("old action still executed once in own map","2",map["fixture-calls-0"])
            assertEquals("older action must not initiate another reload",sameEpoch,ownerEpoch())
            assertEquals(options[1][0],map[labels[1]])

            // A committed action may complete on source A after the user switched to B.
            val (oldGate,oldJobs)=startBlockedAction(options[0][2],options[0][0])
            switchTo(secondKey)
            await("actual source B controls loaded") { visibleSourceFirstTag(1,"备用线: 乙一") }
            val secondMap=checkNotNull(ExploreAdapter.exploreInfoMapList[secondKey])
            val secondSnapshot=secondMap.toMap()
            val secondEpoch=ownerEpoch()
            finishBlocked(oldGate,oldJobs)
            assertEquals("3",map["fixture-calls-0"])
            assertEquals(secondEpoch,ownerEpoch())
            assertEquals(secondSnapshot,secondMap.toMap())
            assertTrue(visibleTag(0,"备用线: 乙一"))

            // Also cover the actual suspended source-kind read itself, not just the
            // action callback. Refresh B with a blocked explore rule, switch to A,
            // then complete the old B IO. Its result must not replace A's real tags.
            val kindsGate=NativeDiscoveryAsyncFixture.reset()
            secondMap["fixture-delay-kinds"]="1"
            val beforeKinds=activeJobs()
            val refresh=ExploreFragment::class.java.getDeclaredMethod("refreshModernDiscoverKinds").apply { isAccessible=true }
            refresh.invoke(fragment)
            await("source B actual kinds IO waiting") { kindsGate.started.count==0L }
            val kindJobs=activeJobs().filter { it !in beforeKinds && it.isActive }
            assertTrue(kindJobs.isNotEmpty())
            switchTo(sourceKey)
            await("source A restored while B kinds still suspended") {
                visibleSourceFirstTag(3,"线路: ${options[0][0]}")
            }
            val finalEpoch=ownerEpoch()
            val finalSnapshot=map.toMap()
            finishBlocked(kindsGate,kindJobs)
            assertEquals(finalEpoch,ownerEpoch())
            assertEquals(finalSnapshot,map.toMap())
            assertEquals(3,bar.adapter?.itemCount)
            assertTrue(visibleTag(0,"线路: ${options[0][0]}"))
        } catch(error:Throwable) {
            primaryFailure=error
            throw error
        } finally {
            cleanup { NativeDiscoveryAsyncFixture.releaseCurrent() }
            cleanup { frame.recycle() }
            cleanup { owner.pause().stop().destroy() }
        }
        } catch(error:Throwable) {
            if(primaryFailure==null) primaryFailure=error
            throw error
        } finally {
            cleanup { NativeDiscoveryAsyncFixture.releaseCurrent() }
            cleanup { ExploreAdapter.exploreInfoMapList.remove(sourceKey) }
            cleanup { ExploreAdapter.exploreInfoMapList.remove(secondKey) }
            cleanup {
                worker {
                    runBlocking { source.clearExploreKindsCache(); second.clearExploreKindsCache() }
                    appDb.bookSourceDao.delete(sourceKey); appDb.bookSourceDao.delete(secondKey)
                }
            }
            cleanup {
                AppConfig.modernDiscoverySourceUrl=oldSource
                AppConfig.discoveryPageMode=oldDiscoveryMode
                AppConfig.dialogAlpha=oldDialogAlpha
                AppConfig.themeMode=oldMode
                AppConfig.isEInkMode=oldInk
                UiDesignPreferences.write(app,oldDesign)
            }
            cleanup { ShadowChoreographer.setFrameDelay(oldFrameDelay) }
            cleanup { ShadowChoreographer.setPaused(oldFramePaused) }
            if(primaryFailure==null) cleanupFailure?.let { throw it }
        }
    }

    private fun findComposeRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup) for(i in 0 until view.childCount)
            findComposeRoot(view.getChildAt(i))?.let{return it}
        return null
    }
}
