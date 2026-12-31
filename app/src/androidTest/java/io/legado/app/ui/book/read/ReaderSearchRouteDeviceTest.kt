package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.page.ReadView
import io.legado.app.ui.book.searchContent.SearchContentActivity
import io.legado.app.ui.book.searchContent.SearchContentAdapter
import io.legado.app.ui.book.searchContent.SearchContentViewModel
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.utils.FileDoc
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.ag2s.umdlib.domain.UmdBook
import me.ag2s.umdlib.umd.UmdReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.roundToInt

/**
 * Real native full-text search, real content and physically captured screen.
 * No injected pattern View, fake intent result, renderer-ready setter, network,
 * or timing-scale change. Run only on an owner-marked disposable API36 guest.
 * Screenshots are evidence, NOT the application backdrop.
 */
@RunWith(AndroidJUnit4::class)
class ReaderSearchRouteDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val handler=Handler(Looper.getMainLooper())
    private val query="星标签"
    private val high=UiGlassSurfaceSettings(UiGlassBlurStrength.HIGH,39)
    private val off=UiGlassSurfaceSettings(UiGlassBlurStrength.OFF,39)

    private fun <T> main(block:()->T):T {
        val task=FutureTask(Callable { block() })
        check(handler.post(task))
        return task.get(8,TimeUnit.SECONDS)
    }
    private fun await(label:String,condition:()->Boolean) {
        val end=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<end) {
            if(main(condition))return
            SystemClock.sleep(40)
        }
        fail("SEARCH_ROUTE_HOLD: $label")
    }
    private fun shell(command:String):String {
        val task=FutureTask(Callable {
            ParcelFileDescriptor.AutoCloseInputStream(
                inst.uiAutomation.executeShellCommand(command)).bufferedReader().use{it.readText().trim()}
        })
        Thread(task,"reader-search-shell").apply{isDaemon=true;start()}
        return task.get(8,TimeUnit.SECONDS)
    }
    private fun requireOwner() {
        val args=InstrumentationRegistry.getArguments()
        require(args.getString("reader_search_fixture")=="disposable-emulator-only")
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        val owner=checkNotNull(args.getString("reader_search_owner"))
        val marker=File(ctx.dataDir,"reader-search-route-owner")
        require(owner.matches(Regex("[a-f0-9]{48}"))&&ctx.applicationInfo.uid in 10000..19999&&
            marker.isFile&&!java.nio.file.Files.isSymbolicLink(marker.toPath())&&marker.length()==48L&&
            marker.canonicalFile.parentFile==ctx.dataDir.canonicalFile&&marker.readText(Charsets.US_ASCII)==owner)
        require(shell("settings get global airplane_mode_on")=="1")
        require(shell("settings get global wifi_on")=="0"&&shell("settings get global mobile_data")=="0")
        require(shell("ip -4 route show default").isEmpty()&&shell("ip -6 route show default").isEmpty())
        check(!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        check(ValueAnimator.areAnimatorsEnabled())
    }
    private fun bookUrls()=runBlocking { withTimeout(5000){appDb.bookDao.flowAll().first()} }.map{it.bookUrl}

    private val titles=listOf("第1章 石桥","第2章 林路","第3章 清风","第4章 云影","第5章 原野")
    private fun fixtureBodies():List<String> {
        // All matches are on the first real page: two same-page matches, then
        // two nonadjacent chapters (force real asynchronous chapter loading). Dense/sparse *real rendered glyph* patterns
        // create distinct underlays, not a synthetic overlay or bitmap source.
        val dense="田国墨体窗棱木纹青砖竹影云霞，城墙纸灯石阶溪流。\n"
        val sparse="一川一日。\n"
        return listOf(
            "前序$query，桥边有灯。\n第二句$query，仍在同页。\n"+dense.repeat(100),
            "中间无匹配的真实章节。\n"+dense.repeat(100),
            "清风$query，白云过窗。\n"+sparse.repeat(300),
            "另一个无匹配的实际章节。\n"+dense.repeat(100),
            "原野$query，木门开启。\n"+"山河石路月光轻舟晨雾青松，远方钟响。\n".repeat(120)
        )
    }
    private fun writeFixture(file:File,umd:Boolean) {
        val bodies=fixtureBodies()
        if(!umd) {
            file.writeText(titles.indices.joinToString("\n") { i -> titles[i]+"\n"+bodies[i] })
            return
        }
        // Existing actual UMD writer. The roundtrip parser must prove chapter
        // boundaries and literal content before the normal local import.
        val book=UmdBook()
        book.header.title="Synthetic Search Route UMD"
        book.header.author="Synthetic Fixture"
        for(i in bodies.indices)
            book.chapters.addChapter(titles[i],bodies[i].replace('\n','\u2029'))
        file.outputStream().use{book.buildUmd(it)}
        val parsed=file.inputStream().use{UmdReader().read(it)}
        assertEquals(titles.size,parsed.num)
        for(i in titles.indices) {
            assertEquals(titles[i],parsed.chapters.getTitle(i))
            assertEquals(bodies[i],parsed.chapters.getContentString(i))
        }
    }

    private fun lenses(v:View):List<StableLiquidGlassView> = when(v) {
        is StableLiquidGlassView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap{lenses(v.getChildAt(it))}
        else -> emptyList()
    }
    private fun roots(v:View):List<ViewRootForTest> = buildList {
        if(v is ViewRootForTest)add(v)
        else if(v is ViewGroup)for(i in 0 until v.childCount)addAll(roots(v.getChildAt(i)))
    }
    private fun action(menu:SearchMenu,label:String):()->Boolean {
        val nodes=roots(menu).flatMap{it.semanticsOwner.getAllSemanticsNodes(true)}
            .filter{label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()&&
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null&&
                it.config.getOrNull(SemanticsProperties.Disabled)==null&&it.boundsInWindow.width>0f}
        // Two equivalent controls (side + bottom). Use the actual bottom
        // action, not a fabricated search callback or private state write.
        return checkNotNull(nodes.maxByOrNull{it.boundsInWindow.top}?.config
            ?.getOrNull(SemanticsActions.OnClick)?.action){"Actual search control absent: $label"}
    }
    private fun interactive(menu:SearchMenu):Boolean=
        roots(menu).flatMap{it.semanticsOwner.getAllSemanticsNodes(true)}.any {
            ctx.getString(R.string.p6b_next_search_result) in
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null &&
                it.config.getOrNull(SemanticsProperties.Disabled)==null
        }
    private fun screenRect(v:View):Rect {
        val xy=IntArray(2);v.getLocationOnScreen(xy)
        return Rect(xy[0],xy[1],xy[0]+v.width,xy[1]+v.height)
    }
    private fun activitySearch():SearchContentActivity?=
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<SearchContentActivity>().singleOrNull()

    private fun realSearch(reader:ReadBookActivity):List<SearchResult> {
        // The normal menu/search entry point launches the real ActivityResult
        // contract. SearchContentActivity.initBook submits this query itself.
        main{reader.openSearchActivity(query)}
        await("actual SearchContentActivity resumed and real search completed"){
            val a=activitySearch()?:return@await false
            val recycler=a.findViewById<RecyclerView>(R.id.recycler_view)?:return@await false
            val adapter=recycler.adapter as? SearchContentAdapter?:return@await false
            adapter.itemCount==4 && a.findViewById<View>(R.id.fb_stop).visibility!=View.VISIBLE &&
                adapter.getItems().all{it.query==query}
        }
        val results=main {
            val a=checkNotNull(activitySearch())
            val list=(a.findViewById<RecyclerView>(R.id.recycler_view).adapter as SearchContentAdapter).getItems()
            assertEquals(4,list.size)
            assertEquals(listOf(2,1,1),list.groupBy{it.chapterIndex}.values.map{it.size})
            assertTrue(list[2].chapterIndex-list[1].chapterIndex>=2&&list[3].chapterIndex-list[2].chapterIndex>=2)
            assertEquals(0,list[0].resultCountWithinChapter)
            assertEquals(1,list[1].resultCountWithinChapter)
            list
        }
        await("actual first result item laid out"){
            val recycler=activitySearch()?.findViewById<RecyclerView>(R.id.recycler_view)?:return@await false
            recycler.findViewHolderForAdapterPosition(0)?.itemView?.isShown==true
        }
        main{
            val recycler=checkNotNull(activitySearch()).findViewById<RecyclerView>(R.id.recycler_view)
            assertTrue(checkNotNull(recycler.findViewHolderForAdapterPosition(0)).itemView.performClick())
        }
        return results
    }

    private fun currentPage(reader:ReadBookActivity,menu:SearchMenu,native:ReadView,result:SearchResult):Boolean {
        val chapter=ReadBook.curTextChapter?:return false
        val page=native.curPage
        return reader.hasWindowFocus()&&reader.isShowingSearchResult&&menu.selectedSearchResult==result&&
            !reader.isSelectingSearchResult&&chapter.isCompleted&&ReadBook.durChapterIndex==result.chapterIndex&&
            page.textPage.textChapter===chapter&&page.textPage.index==ReadBook.durPageIndex&&
            page.selectedStartPage()===page.textPage&&native.isTextSelected&&
            page.hasSelection()&&!page.hasNativeSelection()&&page.selectedText==query
    }
    private fun live(reader:ReadBookActivity,menu:SearchMenu,ordinary:ReadMenu,
        source:ReaderGlassContentLayout):StableLiquidGlassView? {
        if(!menu.isShown||ordinary.isShown||lenses(ordinary).any{it.nativeCapturePixels>0})return null
        val lease=reader.searchMaterialRoute()?:return null
        if(lease.first!==source||!lease.second())return null
        val lens=lenses(menu).singleOrNull()?:return null
        val receipt=lens.nativeCaptureDiagnostics?:return null
        val revision=source.glassContentRevision?:return null
        return lens.takeIf{it.isShown&&it.glassReady&&it.nativeCapturePixels>0&&
            it.nativeCapturePixels<=high.strength.capturePixels&&it.nativeCaptureCount>0&&
            receipt.producerRevision==revision&&receipt.recordedRevision==revision&&
            it.hasCurrentReaderOpeningRecording(source)}
    }

    // Display measurement only: small pixel samples remain after full PNG
    // storage. Absolute screen locations follow actual native lens rectangle.
    private class Sample(val width:Int,val height:Int,val pixels:IntArray) {
        fun luma(x:Int,y:Int):Double {
            val c=pixels[(y/STEP)*((width+STEP-1)/STEP)+x/STEP]
            return .2126*Color.red(c)+.7152*Color.green(c)+.0722*Color.blue(c)
        }
        companion object {
            const val STEP=3
            fun from(b:Bitmap):Sample {
                val p=IntArray(((b.width+STEP-1)/STEP)*((b.height+STEP-1)/STEP))
                var i=0
                for(y in 0 until b.height step STEP)for(x in 0 until b.width step STEP)p[i++]=b.getPixel(x,y)
                return Sample(b.width,b.height,p)
            }
        }
    }
    private fun screenshot(out:File,name:String):Sample {
        val b=checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            File(out,"$name.png").outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}
            return Sample.from(b)
        }finally{b.recycle()}
    }
    private fun delta(a:Sample,b:Sample,r:Rect):Double {
        check(a.width==b.width&&a.height==b.height&&Rect(0,0,a.width,a.height).contains(r))
        var d=0.0;var n=0
        for(y in r.top until r.bottom step Sample.STEP)for(x in r.left until r.right step Sample.STEP){
            d+=abs(a.luma(x,y)-b.luma(x,y));n++
        }
        check(n>0)
        return d/n
    }
    private fun region(rect:Rect,top:Double,bottom:Double)=Rect(
        rect.left+rect.width()/8,rect.top+(rect.height()*top).toInt(),
        rect.right-rect.width()/8,rect.top+(rect.height()*bottom).toInt())
    private fun bodyRegion(r:Rect)=Rect(r.left+r.width()/4,r.top+r.height()/4,
        r.right-r.width()/4,r.top+r.height()/2)
    private fun frameCommit(root:View) {
        val signal=CountDownLatch(1)
        main{
            check(root.isAttachedToWindow&&root.isHardwareAccelerated)
            root.viewTreeObserver.registerFrameCommitCallback{signal.countDown()}
            root.invalidate()
        }
        check(signal.await(5,TimeUnit.SECONDS)){"No actual hardware commit"}
    }
    /** Exact same STEP lattice and luma arithmetic as delta(raw,Sample.from(b),r),
     * without scanning the other ~230k sample points through per-pixel JNI.
     * Buffers and reference luma are allocated before the real animation. */
    private class TransitionBand(private val base:Sample,r:Rect) {
        private val step=Sample.STEP
        private val columns=(r.width()+step-1)/step
        private val rows=(r.height()+step-1)/step
        private val left=r.left/step*step
        private val top=r.top/step*step
        private val width=(columns-1)*step+1
        private val height=(rows-1)*step+1
        private val buffer=IntArray(width*height)
        private val reference=DoubleArray(columns*rows) { i ->
            base.luma(r.left+(i%columns)*step,r.top+(i/columns)*step)
        }
        init {
            check(columns>0&&rows>0&&Rect(0,0,base.width,base.height).contains(r))
        }
        fun delta(bitmap:Bitmap):Double {
            check(bitmap.width==base.width&&bitmap.height==base.height)
            bitmap.getPixels(buffer,0,width,left,top,width,height)
            var sum=0.0
            var i=0
            for(y in 0 until rows)for(x in 0 until columns) {
                val c=buffer[y*step*width+x*step]
                val luma=.2126*Color.red(c)+.7152*Color.green(c)+.0722*Color.blue(c)
                sum+=abs(reference[i++]-luma)
            }
            return sum/reference.size
        }
    }
    private data class FrameStamp(
        val at:Long,val revision:Long,val prepared:Boolean,
        val preDrawAt:Long,val deliveredAt:Long,
        val phase:String?,val fraction:Float?,val lensBounds:Rect?
    )
    private fun transition(out:File,name:String,reader:ReadBookActivity,menu:SearchMenu,ordinary:ReadMenu,
        source:ReaderGlassContentLayout,raw:Sample,settled:Sample,rail:Rect,body:Rect,action:()->Unit) {
        val top=region(rail,.10,.29)
        val lower=region(rail,.64,.87)
        val topFull=delta(raw,settled,top);val lowerFull=delta(raw,settled,lower)
        assertTrue("Real visible rail differs from raw in both bands",topFull>1.5&&lowerFull>1.5)
        val topBand=TransitionBand(raw,top)
        val lowerBand=TransitionBand(raw,lower)
        val bodyBand=TransitionBand(raw,body)
        val traces=mutableListOf<FrameStamp>()
        val firstIntermediate=CountDownLatch(1)
        val firstIntermediateAt=java.util.concurrent.atomic.AtomicLong(-1)
        val phaseAndFraction=Regex(""" phase=(HIDDEN|VISIBLE|CLOSING) fraction=([0-9.eE+\-]+|null) """)
        var active=true
        val listener=ViewTreeObserver.OnPreDrawListener {
            if(synchronized(traces){traces.size<150}) {
                // Read the existing actual animation owner, never change its
                // fraction or invalidate to create an artificial witness.
                val preDrawAt=SystemClock.uptimeMillis()
                val diagnostic=phaseAndFraction.find(menu.searchMaterialAdmissionDiagnostic())
                val phase=diagnostic?.groupValues?.get(1)
                val fraction=diagnostic?.groupValues?.get(2)?.toFloatOrNull()?.takeIf { it.isFinite()&&it in 0f..1f }
                val lensBounds=lenses(menu).singleOrNull()?.let(::screenRect)
                if(fraction!=null&&fraction>0f&&fraction<1f&&
                    firstIntermediateAt.compareAndSet(-1L,preDrawAt))firstIntermediate.countDown()
                reader.window.decorView.viewTreeObserver.registerFrameCommitCallback{
                    val at=SystemClock.uptimeMillis()
                    val deliver={
                        if(active) {
                            val revision=source.glassContentRevision?:-1L
                            val prepared=live(reader,menu,ordinary,source)!=null
                            synchronized(traces){if(traces.size<150)traces+=FrameStamp(at,revision,prepared,
                                preDrawAt,SystemClock.uptimeMillis(),phase,fraction,lensBounds)}
                        }
                        Unit
                    }
                    if(Looper.myLooper()==Looper.getMainLooper())deliver() else handler.post{deliver()}
                }
            }
            true
        }
        val armed=CountDownLatch(1)
        val actionDone=CountDownLatch(1)
        // Main action timestamps are published by actionDone. The sampler
        // does not race a pre-action screenshot against the action itself.
        val actionTimes=LongArray(2)
        data class Measurement(val from:Long,val to:Long,val measuredAt:Long,
            val top:Double,val bottom:Double,val body:Double,val qualifies:Boolean)
        data class Outcome(val measurements:List<Measurement>,val witness:Measurement?)
        val task=FutureTask(Callable {
            armed.countDown()
            check(actionDone.await(5,TimeUnit.SECONDS)){"No actual transition action"}
            val deadline=SystemClock.uptimeMillis()+1700L
            // A real opening may wait up to 200ms for native material before
            // the 220ms animation starts. Don't spend the fixed 18 captures
            // while waiting at fraction=0. Observe an intermediate preDraw
            // (or time out boundedly and still record real screen samples).
            firstIntermediate.await(500L,TimeUnit.MILLISECONDS)
            var witness:Measurement?=null
            val measurements=ArrayList<Measurement>(18)
            while(SystemClock.uptimeMillis()<deadline&&measurements.size<18&&witness==null&&
                !Thread.currentThread().isInterrupted) {
                val from=SystemClock.uptimeMillis()
                val bmp=checkNotNull(inst.uiAutomation.takeScreenshot())
                val to=SystemClock.uptimeMillis()
                try{
                    val t=topBand.delta(bmp)/topFull
                    val b=lowerBand.delta(bmp)/lowerFull
                    val bodyDelta=bodyBand.delta(bmp)
                    // Same physical partial-card witness, same thresholds and
                    // actual screenshot provenance. Each screenshot IPC and
                    // bulk ROI measurement is serial; only very fast captures
                    // are paced to avoid spending all 18 on the same frame.
                    val qualifies=t<.35&&b>.45&&bodyDelta<2.5
                    val sample=Measurement(from,to,SystemClock.uptimeMillis(),t,b,bodyDelta,qualifies)
                    measurements+=sample
                    if(qualifies) {
                        witness=sample
                        File(out,"$name-intermediate.png").outputStream().use{
                            assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))
                        }
                    }
                }finally{bmp.recycle()}
                if(witness==null) {
                    val wait=12L-(SystemClock.uptimeMillis()-from)
                    if(wait>0L)SystemClock.sleep(wait)
                }
            }
            Outcome(measurements,witness)
        })
        main{reader.window.decorView.viewTreeObserver.addOnPreDrawListener(listener)}
        try{
            Thread(task,"reader-search-transition").apply{isDaemon=true;start()}
            check(armed.await(2,TimeUnit.SECONDS))
            main{
                actionTimes[0]=SystemClock.uptimeMillis()
                try{action()}finally{
                    actionTimes[1]=SystemClock.uptimeMillis()
                    actionDone.countDown()
                }
            }
            val outcome=task.get(8,TimeUnit.SECONDS)
            val motion=outcome.witness
            val frames=main{synchronized(traces){traces.toList()}}
            val near=if(motion==null)emptyList() else frames.filter{
                it.at in (motion.from-50L)..(motion.to+32L)
            }
            // Persist bounded observations even on HOLD. Layout bounds remain
            // stationary under the draw transform; the derived offset is an
            // estimate from the real fraction, NOT stand-alone motion proof.
            fun rectJson(r:Rect)=JSONArray(listOf(r.left,r.top,r.right,r.bottom))
            val diagnostic=JSONObject()
                .put("sampler","bulk-step3-three-bands")
                .put("actionStartMs",actionTimes[0]).put("actionEndMs",actionTimes[1])
                .put("firstIntermediatePreDrawAtMs",firstIntermediateAt.get().takeIf{it>=0L}?:JSONObject.NULL)
                .put("settledRailBounds",rectJson(rail)).put("topBand",rectJson(top))
                .put("lowerBand",rectJson(lower)).put("bodyBand",rectJson(body))
                .put("topFullDelta",topFull).put("lowerFullDelta",lowerFull)
                .put("witnessFound",motion!=null)
                .put("captures",JSONArray(outcome.measurements.map { m ->
                    JSONObject().put("captureStartMs",m.from).put("captureEndMs",m.to)
                        .put("measuredAtMs",m.measuredAt).put("captureDurationMs",m.to-m.from)
                        .put("measurementDurationMs",m.measuredAt-m.to)
                        .put("topRatio",m.top).put("bottomRatio",m.bottom).put("bodyDelta",m.body)
                        .put("qualifies",m.qualifies)
                }))
                .put("committedFrames",JSONArray(frames.map { f ->
                    JSONObject().put("preDrawAtMs",f.preDrawAt).put("commitCallbackAtMs",f.at)
                        .put("deliveredAtMs",f.deliveredAt).put("phase",f.phase?:JSONObject.NULL)
                        .put("fraction",f.fraction?:JSONObject.NULL)
                        .put("lensLayoutBounds",f.lensBounds?.let(::rectJson)?:JSONObject.NULL)
                        .put("nominalOffsetPx",f.fraction?.let { value ->
                            f.lensBounds?.height()?.let{height -> ((1f-value)*height).roundToInt()}
                        }?:JSONObject.NULL)
                        .put("sourceRevision",f.revision).put("prepared",f.prepared)
                }))
                .put("nearbyPreparedCommits",near.size)
                .put("nearbyAllPrepared",near.isNotEmpty()&&near.all{it.prepared&&it.revision>=0})
                .put("revisions",JSONArray(near.map{it.revision}))
            if(motion!=null)diagnostic.put("topRatio",motion.top).put("bottomRatio",motion.bottom)
                .put("bodyDelta",motion.body).put("captureStartMs",motion.from).put("captureEndMs",motion.to)
            File(out,"$name-motion.json").writeText(diagnostic.toString(2))
            assertNotNull("Physical intermediate rail frame missing: $name",motion)
            // Commit-adjacent actual native currentness and screen motion
            // corroborate each other; an opaque fallback with a prior stale
            // ready frame does not satisfy this gate. Not a GPU timestamp.
            assertTrue("No uninterrupted current native recording near physical slide witness",
                near.isNotEmpty()&&near.all{it.prepared&&it.revision>=0})
        }finally{
            task.cancel(true)
            main{
                active=false
                reader.window.decorView.viewTreeObserver.takeIf{it.isAlive}?.removeOnPreDrawListener(listener)
            }
        }
    }

    private data class Optics(val raw:Sample,val glass:Sample,val solid:Sample,val rail:Rect)
    private fun proveOptics(a:Optics,b:Optics,out:File) {
        val roi=region(a.rail,.23,.81)
        assertTrue(roi.intersect(region(b.rail,.23,.81)))
        // Use only the common solid background in both chapters. This
        // excludes controls, labels, strokes and changing chapter title.
        val hist=IntArray(256)
        for(y in roi.top until roi.bottom step Sample.STEP)for(x in roi.left until roi.right step Sample.STEP)
            hist[a.solid.luma(x,y).toInt().coerceIn(0,255)]++
        val mode=hist.indices.maxBy{hist[it]}
        fun mask(x:Int,y:Int)=abs(a.solid.luma(x,y)-mode)<2.5&&abs(b.solid.luma(x,y)-mode)<2.5
        var count=0;var rawFine=0.0;var glassFine=0.0;var edges=0
        var sumRaw=0.0;var sumGlass=0.0;var dot=0.0;var rr=0.0;var gg=0.0;var cells=0
        val step=Sample.STEP
        val tile=(ctx.resources.displayMetrics.density*18).toInt().coerceAtLeast(24)
        for(y0 in roi.top until roi.bottom step tile)for(x0 in roi.left until roi.right step tile) {
            var r=0.0;var g=0.0;var n=0
            for(y in y0 until minOf(y0+tile,roi.bottom-step) step step)
                for(x in x0 until minOf(x0+tile,roi.right) step step) {
                    if(!mask(x,y))continue
                    val rd=a.raw.luma(x,y)-b.raw.luma(x,y)
                    val gd=a.glass.luma(x,y)-b.glass.luma(x,y)
                    r+=rd;g+=gd;n++;count++
                    if(mask(x,y+step)){
                        rawFine+=abs(rd-(a.raw.luma(x,y+step)-b.raw.luma(x,y+step)))
                        glassFine+=abs(gd-(a.glass.luma(x,y+step)-b.glass.luma(x,y+step)))
                        edges++
                    }
                }
            if(n>=16){
                r/=n;g/=n;sumRaw+=abs(r);sumGlass+=abs(g)
                dot+=r*g;rr+=r*r;gg+=g*g;cells++
            }
        }
        assertTrue("Adequate real readable region for optical discrimination",count>500&&edges>200&&cells>=6)
        val rd=sumRaw/cells;val gd=sumGlass/cells
        val rf=rawFine/edges;val gf=glassFine/edges
        val correlation=if(rr>0&&gg>0)dot/sqrt(rr*gg) else 0.0
        File(out,"raw-glass-solid.json").writeText(JSONObject().put("samples",count).put("cells",cells)
            .put("rawChapterDelta",rd).put("glassChapterDelta",gd)
            .put("rawFineEdge",rf).put("glassFineEdge",gf).put("signedSourceCorrelation",correlation).toString(2))
        // Both comparisons needed: a solid substitute has no source response,
        // while a raw hole retains the fine glyph edges. Strict failure is
        // HOLD, including an insufficiently distinguishable synthetic page.
        assertTrue("Raw fixture must actually distinguish chapters",rd>2.0&&rf>2.0)
        assertTrue("Live glass follows different actual source contents",gd>.35&&correlation>.25)
        assertTrue("Raw-hole rejection: actual fine source edges attenuated",gf<rf*.85)
        // Uniform alpha/tint also attenuates glyph edges, but by the same
        // proportion as broad source differences. Real blur must attenuate
        // fine edges more strongly than its preserved low-frequency signal.
        assertTrue("Tint-only rejection: fine response is selectively blurred",
            gf/rf<(gd/rd)*.75)
    }

    private fun validateBook(out:File,file:File,expectedUrl:String):String {
        requireOwner()
        check(bookUrls().isEmpty())
        val uri=Uri.fromFile(file)
        check(FileDoc.fromUri(uri,false).toString()==expectedUrl&&appDb.bookDao.getBook(expectedUrl)==null)
        try{
            val book=LocalBook.importFile(uri).also{check(it.bookUrl==expectedUrl)}
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(entry).use{scenario->
                lateinit var reader:ReadBookActivity;lateinit var menu:SearchMenu;lateinit var ordinary:ReadMenu
                lateinit var source:ReaderGlassContentLayout;lateinit var native:ReadView
                scenario.onActivity{
                    reader=it;menu=it.findViewById(R.id.search_menu);ordinary=it.findViewById(R.id.read_menu)
                    source=it.findViewById(R.id.read_content_container);native=it.findViewById(R.id.read_view)
                }
                await("native synthetic book actual current page"){
                    reader.hasWindowFocus()&&ReadBook.book?.bookUrl==book.bookUrl&&
                        ReadBook.curTextChapter?.isCompleted==true&&native.curPage.textPage.text.contains(query)&&
                        source.isShown&&native.isShown&&!native.isScroll&&!menu.isShown&&!ordinary.isShown
                }
                assertTrue(appDb.bookChapterDao.getChapterList(book.bookUrl).size>=5)
                val results=realSearch(reader)
                val receipts=JSONArray()
                val motionFailures=mutableListOf<String>()
                fun record(label:String,result:SearchResult,extra:JSONObject=JSONObject()) {
                    val row=main{
                        val page=native.curPage
                        val lens=lenses(menu).singleOrNull()
                        val diagnostics=lens?.nativeCaptureDiagnostics
                        JSONObject().put("label",label)
                            .put("chapter",ReadBook.durChapterIndex).put("page",ReadBook.durPageIndex)
                            .put("matchWithinChapter",result.resultCountWithinChapter)
                            .put("currentResult",menu.selectedSearchResult==result)
                            .put("selectedPageIsActual",page.selectedStartPage()===page.textPage)
                            .put("selectedTextExact",page.selectedText==query)
                            .put("selectionStart",JSONArray(listOf(page.selectStartPos.relativePagePos,
                                page.selectStartPos.lineIndex,page.selectStartPos.columnIndex)))
                            .put("currentLease",reader.searchMaterialRoute()?.second?.invoke()==true)
                            .put("sourceRevision",source.glassContentRevision?:JSONObject.NULL)
                            .put("recordedRevision",diagnostics?.recordedRevision?:JSONObject.NULL)
                            .put("nativePixels",lenses(menu).sumOf{it.nativeCapturePixels})
                            .put("nativeCaptures",lenses(menu).sumOf{it.nativeCaptureCount})
                            .put("extra",extra)
                    }
                    receipts.put(row)
                    File(out,"route-receipts.json").writeText(receipts.toString(2))
                }
                fun page(result:SearchResult)=await("exact selected search result on actual current page"){
                    currentPage(reader,menu,native,result)&&menu.isShown
                }
                fun lens(result:SearchResult):StableLiquidGlassView {
                    try {
                        page(result)
                        await("one actual current bottom native lens"){
                            currentPage(reader,menu,native,result)&&interactive(menu)&&live(reader,menu,ordinary,source)!=null
                        }
                    } catch(failure:AssertionError) {
                        // Collect BEFORE teardown and before changing any
                        // preference. No force bind, capture, or relaxed gate.
                        runCatching {
                            val evidence=main {
                                val lease=reader.searchMaterialRoute()
                                val policy=UiDesignPreferences.readGlassSurface(ctx,UiGlassSurface.READER_BOTTOM)
                                val activityManager=ctx.getSystemService(android.app.ActivityManager::class.java)
                                val lensRows=JSONArray()
                                fun captureLens(view:StableLiquidGlassView) {
                                    val d=view.nativeCaptureDiagnostics
                                    lensRows.put(JSONObject()
                                        .put("shown",view.isShown).put("attached",view.isAttachedToWindow)
                                        .put("hw",view.isHardwareAccelerated).put("bounds",screenRect(view).toShortString())
                                        .put("status",view.readerMenuCaptureStatus()).put("ready",view.glassReady)
                                        .put("pixels",view.nativeCapturePixels).put("captures",view.nativeCaptureCount)
                                        .put("producerRevision",d?.producerRevision?:JSONObject.NULL)
                                        .put("recordedRevision",d?.recordedRevision?:JSONObject.NULL)
                                        .put("actualCurrent",view.hasCurrentReaderOpeningRecording(source)))
                                }
                                lenses(menu).forEach(::captureLens)
                                JSONObject().put("currentPage",currentPage(reader,menu,native,result))
                                    .put("interactive",interactive(menu)).put("menuShown",menu.isShown)
                                    .put("ordinaryShown",ordinary.isShown)
                                    .put("ordinaryNativePixels",lenses(ordinary).sumOf{it.nativeCapturePixels})
                                    .put("hostReady",reader.searchMaterialHostReady())
                                    .put("lifecycle",reader.lifecycle.currentState.name)
                                    .put("focus",reader.hasWindowFocus())
                                    .put("selectionToken",reader.searchMaterialSelectionToken()?:JSONObject.NULL)
                                    .put("selectedExact",native.curPage.selectedText==query)
                                    .put("selectedStartActual",native.curPage.selectedStartPage()===native.curPage.textPage)
                                    .put("selectedChapter",ReadBook.durChapterIndex).put("selectedPage",ReadBook.durPageIndex)
                                    .put("leaseExists",lease!=null).put("leaseSourceMatches",lease?.first===source)
                                    .put("leaseCurrent",lease?.second?.invoke()==true)
                                    .put("sourceProof",reader.searchMaterialProofDiagnostic())
                                    .put("sourceBounds",screenRect(source).toShortString())
                                    .put("sourceAttached",source.isAttachedToWindow).put("sourceShown",source.isShown)
                                    .put("sourceHardware",source.isHardwareAccelerated)
                                    .put("sourceRevision",source.glassContentRevision?:JSONObject.NULL)
                                    .put("glassEnabled",UiDesignPreferences.read(ctx).glass)
                                    .put("hardwareAllowed",UiDesignPreferences.isGlassHardwareAllowed(ctx))
                                    .put("lowRam",activityManager?.isLowRamDevice?:JSONObject.NULL)
                                    .put("eInk",AppConfig.isEInkMode).put("strength",policy.strength.name)
                                    .put("opacity",policy.opacityPercent)
                                    .put("session",menu.searchMaterialAdmissionDiagnostic())
                                    .put("lenses",lensRows)
                            }
                            File(out,"lens-hold.json").writeText(evidence.toString(2))
                        }
                        runCatching { screenshot(out,"lens-hold") }
                        throw failure
                    }
                    return main{checkNotNull(live(reader,menu,ordinary,source))}
                }
                fun close(before:StableLiquidGlassView?=null) {
                    main{menu.runMenuOut()}
                    await("fully hidden source release"){
                        !menu.isShown&&lenses(menu).none{it.nativeCapturePixels>0||it.nativeCaptureCount>0}
                    }
                    // Check again after an actual root commit: no late
                    // hidden source callback can restart the removed renderer.
                    frameCommit(reader.window.decorView)
                    assertTrue(main{lenses(menu).none{it.nativeCapturePixels>0||it.nativeCaptureCount>0}})
                    if(before!=null)assertTrue(main{before.nativeCapturePixels==0&&before.nativeCaptureCount==0})
                }
                fun open()=main{reader.showActionMenu()}
                fun setting(value:UiGlassSurfaceSettings)=main{
                    UiDesignPreferences.writeGlassSurface(ctx,UiGlassSurface.READER_BOTTOM,value)
                    assertEquals(value,UiDesignPreferences.readGlassSurface(ctx,UiGlassSurface.READER_BOTTOM))
                }
                fun step(label:Int)=main{assertTrue(action(menu,ctx.getString(label)).invoke())}
                fun optical(result:SearchResult,label:String,move:Boolean):Optics {
                    val lens=lens(result)
                    record("$label-current-glass",result)
                    val rail=main{screenRect(lens)}
                    val area=main{screenRect(source)}
                    frameCommit(reader.window.decorView)
                    val glass=screenshot(out,"$label-glass")
                    assertTrue(main{live(reader,menu,ordinary,source)!=null&&currentPage(reader,menu,native,result)})
                    close(lens)
                    frameCommit(reader.window.decorView)
                    val raw=screenshot(out,"$label-raw")
                    assertTrue(main{screenRect(source)==area&&native.curPage.selectedText==query})
                    assertTrue("Uncovered body remains same between settled and raw",delta(raw,glass,bodyRegion(area))<2.5)
                    if(move){
                        try {
                            transition(out,"$label-open",reader,menu,ordinary,source,raw,glass,rail,bodyRegion(area)){
                                reader.showActionMenu()
                            }
                        }catch(e:Throwable){
                            if(e is VirtualMachineError||e is ThreadDeath||e is LinkageError)throw e
                            motionFailures+="$label-open: "+e.message
                            // If the screen capture missed animation, preserve
                            // the normal route instead of retrying the motion.
                            if(main{!menu.isShown})open()
                        }
                        val reopened=lens(result)
                        try{
                            transition(out,"$label-close",reader,menu,ordinary,source,raw,glass,rail,bodyRegion(area)){
                                menu.runMenuOut()
                            }
                        }catch(e:Throwable){
                            if(e is VirtualMachineError||e is ThreadDeath||e is LinkageError)throw e
                            motionFailures+="$label-close: "+e.message
                            if(main{menu.isShown})main{menu.runMenuOut()}
                        }
                        await("moving close releases source"){!menu.isShown&&lenses(menu).none{it.nativeCapturePixels>0}}
                        assertTrue(main{reopened.nativeCapturePixels==0&&reopened.nativeCaptureCount==0})
                    }
                    setting(off);open();page(result)
                    await("OFF ordinary visible search controls, no native allocation"){
                        lenses(menu).isEmpty()&&interactive(menu)
                    }
                    frameCommit(reader.window.decorView)
                    val solid=screenshot(out,"$label-off")
                    record("$label-off",result)
                    assertTrue("OFF visible surface is not a raw hole",delta(raw,solid,region(rail,.25,.75))>1.5)
                    close()
                    setting(high);open();lens(result)
                    return Optics(raw,glass,solid,rail)
                }

                // Initial Activity result must produce real selected native text.
                val a=optical(results[0],"first-chapter",true)
                val oldLease=main{checkNotNull(reader.searchMaterialRoute())}
                val firstStart=main{native.curPage.selectStartPos.copy()}
                val firstPage=main{native.curPage.textPage}
                val firstLens=main{checkNotNull(live(reader,menu,ordinary,source))}
                step(R.string.p6b_next_search_result)
                assertTrue(main{!oldLease.second()&&firstLens.nativeCapturePixels==0})
                lens(results[1])
                record("same-page-match",results[1],JSONObject().put("priorGenerationRejected",true))
                assertTrue("Same-page different actual matched selection",
                    main{native.curPage.selectStartPos!=firstStart&&native.curPage.textPage===firstPage})
                val sameLease=main{checkNotNull(reader.searchMaterialRoute())}
                step(R.string.p6b_next_search_result)
                assertTrue(main{!sameLease.second()})
                val b=optical(results[2],"second-chapter",false)
                try{proveOptics(a,b,out)}catch(e:AssertionError){
                    motionFailures+="raw/glass/off: "+e.message
                }

                // Actual rapid accessibility actions using the real onClick
                // callback. No fake search result or private generation write.
                val prior=main{checkNotNull(reader.searchMaterialRoute())}
                val priorLens=main{checkNotNull(live(reader,menu,ordinary,source))}
                main{
                    val next=action(menu,ctx.getString(R.string.p6b_next_search_result))
                    val previous=action(menu,ctx.getString(R.string.p6b_previous_search_result))
                    assertTrue(next())
                    assertTrue("Old material revoked synchronously before cross-chapter work",
                        !prior.second()&&priorLens.nativeCapturePixels==0)
                    assertNull("Pending latest destination cannot mint an old-page lease",reader.searchMaterialRoute())
                    assertTrue(previous())
                    assertTrue(next())
                    assertEquals(results[3],menu.selectedSearchResult)
                }
                val finalLens=lens(results[3])
                record("rapid-latest-cross-chapter",results[3],JSONObject()
                    .put("pendingLeaseWasNull",true).put("oldMaterialRevoked",true))
                val latest=main{checkNotNull(reader.searchMaterialRoute())}
                val stablePage=main{native.curPage.textPage}
                val until=SystemClock.uptimeMillis()+1000L
                while(SystemClock.uptimeMillis()<until){
                    assertTrue("Late callback must not steal actual page/selection or generation",main{
                        currentPage(reader,menu,native,results[3])&&native.curPage.textPage===stablePage&&
                            !prior.second()&&latest.second()
                    })
                    SystemClock.sleep(50)
                }
                record("late-callback-window-complete",results[3],JSONObject().put("stable1000ms",true))
                close(finalLens)
                setting(UiGlassSurfaceSettings(UiGlassBlurStrength.HIGH,100));open();page(results[3])
                await("100 percent opacity releases all lenses"){lenses(menu).isEmpty()&&interactive(menu)}
                frameCommit(reader.window.decorView);screenshot(out,"third-chapter-opacity100")
                record("opacity100",results[3])
                // OFF/100 still route through actual navigation and preserve controls.
                step(R.string.p6b_previous_search_result);page(results[2])
                assertTrue(main{lenses(menu).isEmpty()})
                record("opacity100-real-previous",results[2])
                close()
                main{reader.exitSearchMenu()}
                await("actual full-text search exit clears selection"){
                    !reader.isShowingSearchResult&&menu.selectedSearchResult==null&&menu.previousSearchResult==null
                }
                if(motionFailures.isNotEmpty())File(out,"movement-hold.txt").writeText(motionFailures.joinToString("\n"))
                assertTrue(motionFailures.joinToString("\n"),motionFailures.isEmpty())
            }
        }finally{
            // Only close any still-open search Activity for this synthetic URL.
            main{activitySearch()?.takeIf{it.intent.getStringExtra("bookUrl")==expectedUrl}?.finish()}
            appDb.bookDao.getBook(expectedUrl)?.let{
                check(it.bookUrl==expectedUrl)
                LocalBook.deleteBook(it,false)
                appDb.bookDao.delete(it)
            }
            check(appDb.bookDao.getBook(expectedUrl)==null)
        }
        return expectedUrl
    }

    @Test fun actualTxtAndUmdSearchRoutePhysicalOpticsAndStaleNavigation() {
        requireOwner()
        check(ReadBook.book==null&&bookUrls().isEmpty())
        val top=File(ctx.filesDir.canonicalFile,"visual-device-instrumentation")
        check(!java.nio.file.Files.isSymbolicLink(top.toPath())&&top.canonicalFile.parentFile==ctx.filesDir.canonicalFile)
        val out=File(top,"reader-search-route")
        check(!out.exists()&&!java.nio.file.Files.isSymbolicLink(out.toPath())&&out.mkdirs())
        val pref=ctx.defaultSharedPreferences
        val keys=listOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,PreferKey.themeMode)+UiDesignPreferences.glassSurfaceKeys
        val saved=pref.all.filterKeys{it in keys}
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val oldEngine=AppConfig.textReadEngine;val oldEink=AppConfig.isEInkMode;val oldTheme=AppConfig.themeMode
        val oldDesign=UiDesignPreferences.read(ctx);val oldBlur=UiDesignPreferences.readGlassBlur(ctx)
        val oldOpacity=UiDesignPreferences.readReaderGlassOpacity(ctx)
        val oldStatus=ReadBookConfig.hideStatusBar;val oldNavigation=ReadBookConfig.hideNavigationBar
        val oldRegex=SearchContentViewModel.regexReplace;val oldReplace=SearchContentViewModel.replaceEnabled
        val failures=mutableListOf<String>()
        val owned=mutableSetOf<String>()
        try {
            main{
                pref.edit().putBoolean(PreferKey.syncBookProgress,false)
                    .putBoolean(PreferKey.syncBookProgressPlus,false).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.themeMode="1";AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
                ReadBookConfig.hideStatusBar=false;ReadBookConfig.hideNavigationBar=false
                SearchContentViewModel.regexReplace=false;SearchContentViewModel.replaceEnabled=false
                UiDesignPreferences.write(ctx,oldDesign.copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,
                    colorMode=UiDesignColorMode.SEED,seedArgb=0xffa92525.toInt(),glass=true))
                UiDesignPreferences.writeGlassBlur(ctx,UiGlassBlurStrength.HIGH)
                UiDesignPreferences.setReaderGlassLinked(ctx,false)
            }
            for(umd in listOf(false,true)){
                requireOwner()
                check(ReadBook.book==null||ReadBook.book?.bookUrl?.let{it in owned}==true)
                check(bookUrls().isEmpty())
                val suffix=if(umd)"umd" else "txt"
                val folder=File(out,suffix);check(folder.mkdir())
                val file=File.createTempFile("reader-search-synthetic-","."+suffix,ctx.cacheDir)
                val url=FileDoc.fromUri(Uri.fromFile(file),false).toString()
                owned+=url
                try{
                    writeFixture(file,umd)
                    main{
                        UiDesignPreferences.writeGlassSurface(ctx,UiGlassSurface.READER_TOP,off)
                        UiDesignPreferences.writeGlassSurface(ctx,UiGlassSurface.READER_BOTTOM,high)
                    }
                    validateBook(folder,file,url)
                    File(folder,"result.txt").writeText("ACTUAL_SEARCH_ROUTE_PHYSICAL_GATE_PASS\n")
                }catch(t:Throwable){
                    if(t is VirtualMachineError||t is ThreadDeath||t is LinkageError)throw t
                    failures+="$suffix: "+(t.message?:t.javaClass.simpleName)
                    File(folder,"result.txt").writeText("HOLD "+t.stackTraceToString())
                }finally{
                    check(!file.exists()||file.delete())
                }
            }
        }finally{
            main{
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;AppConfig.themeMode=oldTheme
                ReadBookConfig.hideStatusBar=oldStatus;ReadBookConfig.hideNavigationBar=oldNavigation
                SearchContentViewModel.regexReplace=oldRegex;SearchContentViewModel.replaceEnabled=oldReplace
                UiDesignPreferences.write(ctx,oldDesign);UiDesignPreferences.writeGlassBlur(ctx,oldBlur)
                if(oldOpacity==null)UiDesignPreferences.resetReaderGlassOpacity(ctx)
                else UiDesignPreferences.writeReaderGlassOpacity(ctx,oldOpacity)
                pref.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                    is Boolean->e.putBoolean(k,v);is String->e.putString(k,v);is Int->e.putInt(k,v)
                    else->error("Unexpected fixture pref type")
                }}}.commit()
                LocalConfig.edit().also{e->helpKeys.forEach{e.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)e.putInt(k,v)}}.commit()
            }
            assertEquals(saved,pref.all.filterKeys{it in keys})
            assertEquals(helpSaved,LocalConfig.all.filterKeys{it in helpKeys})
            check(bookUrls().isEmpty())
            requireOwner()
        }
        File(out,"summary.txt").writeText(if(failures.isEmpty())"TXT_AND_UMD_ACTUAL_SEARCH_ROUTE_PASS\n"
            else failures.joinToString("\n"))
        assertTrue(failures.joinToString("\n"),failures.isEmpty())
    }
}
