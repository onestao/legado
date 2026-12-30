package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntRect
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.help.storage.RestorePendingArchives
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual local TXT -> native ReadBookActivity -> actual capsule, Text mode,
 * chapter sheet and rate popup. Playback is synthetic PAUSE as in the existing
 * native reader Back fixture; no service, synthesis or network is started.
 * This is a stable-frame route/lease witness, NOT first-post-UP flash or
 * complete optical acceptance; actual semantic control actions and injected
 * AndroidX callbacks, NOT physical taps or system-edge gesture evidence.
 */
@RunWith(AndroidJUnit4::class)
class NativeReaderPlayerLeaseDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val markerText = "SYNTHETIC PLAYER LEASE"
    private lateinit var output: File

    private fun offline() {
        check(Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON,0)==1 &&
            !NetworkUtils.isAvailable())
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask(Callable {
            val script="set -eu\n"+
                "test \"\$(getprop ro.kernel.qemu)\" = 1\n"+
                "test \"\$(am get-current-user)\" = 0\n"+
                "test \"\$(settings get global airplane_mode_on)\" = 1\n"+
                "test -z \"\$(ip -4 route show default)\"\n"+
                "test -z \"\$(ip -6 route show default)\"\n"+
                "printf 'PLAYER_LEASE_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(48);var n=0
                while(n<bytes.size){val count=it.read(bytes,n,bytes.size-n);if(count<0)break;if(count>0)n+=count}
                n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="PLAYER_LEASE_OFFLINE_OK\n"
            }
        })
        try{Thread(task,"player-lease-offline").apply{isDaemon=true;start()};check(task.get(10,TimeUnit.SECONDS))}
        finally{if(!task.isDone)task.cancel(true);pipes.forEach{runCatching{it.close()}}}
    }

    private fun requireFixture() {
        assumeTrue("Explicit owned native-player fixture required",args.containsKey("player_lease_fixture"))
        check(BuildConfig.DEBUG && app.packageName=="io.legado.app.tts.test" &&
            inst.context.packageName==app.packageName+".test" && app.applicationInfo.uid==Process.myUid())
        check(args.getString("player_lease_fixture")=="disposable-emulator-only" &&
            Build.VERSION.SDK_INT==36 && Build.FINGERPRINT==args.getString("player_lease_fingerprint") &&
            (Build.FINGERPRINT.contains("sdk_gphone",true)||Build.FINGERPRINT.contains("generic",true)||
                Build.FINGERPRINT=="Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys"))
        val owner=checkNotNull(args.getString("player_lease_owner"))
        check(owner.matches(Regex("[0-9a-f]{48}")))
        val root=app.dataDir.canonicalFile
        val marker=File(root,"native-player-lease-fixture-owner")
        check(marker.isFile&&marker.absoluteFile==marker.canonicalFile&&marker.parentFile==root&&
            marker.length()==48L&&marker.readText(Charsets.US_ASCII)==owner)
        output=File(app.filesDir.canonicalFile,"native-player-lease-$owner")
        check(output.absoluteFile==output.canonicalFile&&!output.exists())
        offline()
        check(!BaseReadAloudService.isRun&&!AudioPlayService.isRun&&ReadBook.book==null&&ReadBook.curTextChapter==null)
        check(appDb.bookDao.allBookCount==0&&appDb.bookSourceDao.allCount()==0&&
            RestorePendingArchives.list(app).isEmpty())
        check(LocalConfig.all["password"].let{it==null||it is String&&it.isBlank()})
        val raw=app.defaultSharedPreferences.all
        check(listOf(PreferKey.aiProviderList,PreferKey.aiModelConfigList,PreferKey.aiModelList).all{key->
            raw[key].let{it==null||it is String&&(it.isBlank()||it.trim()=="[]")}})
        check(Settings.Global.getFloat(app.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,0f)>0f)
        check(output.mkdirs())
    }

    private fun roots(v:View):List<ViewRootForTest> = buildList{
        if(v is ViewRootForTest)add(v)
        if(v is ViewGroup)for(i in 0 until v.childCount)addAll(roots(v.getChildAt(i)))
    }
    private data class Hit(val node:SemanticsNode,val rect:IntRect)
    private fun hits(panel:View):List<Hit> = roots(panel).flatMap{root->
        val p=IntArray(2);root.view.getLocationInWindow(p)
        root.semanticsOwner.getAllSemanticsNodes(false).map{n->
            val b=n.boundsInRoot
            Hit(n,IntRect(p[0]+b.left.roundToInt(),p[1]+b.top.roundToInt(),
                p[0]+b.right.roundToInt(),p[1]+b.bottom.roundToInt()))
        }
    }
    private fun List<Hit>.tag(s:String)=singleOrNull{it.node.config.getOrNull(SemanticsProperties.TestTag)==s}
    private fun Hit.isInside(parent:Hit)=generateSequence(node.parent){it.parent}.any{it.id==parent.node.id}
    private fun clickAction(hit:Hit?):(()->Boolean)?=generateSequence(hit?.node){it.parent}
        .firstNotNullOfOrNull{it.config.getOrNull(SemanticsActions.OnClick)?.action}
    private data class Receipt(val owner:String,val producerNodeId:Int,val regions:List<PlayerBackdropRegionReceipt>,
        val dock:IntRect,val block:IntRect,val primary:PlayerPrimaryBlockSnapshot,
        val underlap:Float,val sheetReady:Boolean,val preview:PredictiveBackPreview?,
        val textNodes:Set<String>,val modalOptics:Boolean,val occluders:List<IntRect>)
    private fun observe(a:ReadBookActivity,panel:ReadAloudPlayerPanel):Receipt?{
        val nodes=hits(panel)
        val source=nodes.singleOrNull{it.node.config.getOrNull(PlayerBackdropOwnerKey)!=null}?:return null
        val regions=source.node.config.getOrNull(PlayerBackdropRegionsKey)?.invoke()?:return null
        val dock=nodes.tag("player-control-dock")?:return null
        val primary=nodes.tag("player-transport-play")?:return null
        if(dock.isInside(source)||!primary.isInside(dock)||primary.node.config.getOrNull(PlayerLensDiagnosticsKey)!=null)return null
        val block=primary.node.config.getOrNull(PlayerPrimaryBlockKey)?:return null
        val p=nodes.tag("speed-popup-frame")
        val policy=dock.node.config.getOrNull(PlayerDockPresentationKey)?:return null
        val owner=source.node.config.getOrNull(PlayerBackdropOwnerKey)?:return null
        val theme=playerColorsForPalette(ReaderSheetStyle.resolve(a))
        val expected=PlayerControlTones.accentBlock(theme.accent.toArgb(),theme.accentText.toArgb())
        check(block.themeAccentArgb==theme.accent.toArgb()&&block.fillArgb==expected.first&&block.inkArgb==expected.second&&
            block.fillArgb ushr 24==255&&block.inkArgb ushr 24==255&&
            PlayerControlTones.contrast(block.inkArgb,block.fillArgb)>=4.5)
        val text=nodes.filter{it.isInside(source)}.flatMap{
            it.node.config.getOrNull(SemanticsProperties.Text).orEmpty().map{t->t.text}
        }.filter{it.contains(markerText)}.toSet()
        val modalOptics=p?.node?.config?.getOrNull(io.legado.app.ui.book.read.config.RatePopupOpticsDiagnosticsKey)?.invoke()
        val occluders=mutableListOf<IntRect>()
        for(tag in listOf("player-catalog-viewport","speed-popup-frame")){
            val matching=nodes.filter{it.node.config.getOrNull(SemanticsProperties.TestTag)==tag}
            if(matching.size>1)return null
            matching.singleOrNull()?.let{if(it.rect.width<=0||it.rect.height<=0)return null;occluders+=it.rect}
        }
        return Receipt(owner,source.node.id,regions,dock.rect,primary.rect,block,policy.underlapDp,
            nodes.any{it.node.config.getOrNull(PlayerSheetBackReadyKey)==true},
            nodes.mapNotNull{it.node.config.getOrNull(PlayerSheetBackPreviewKey)}.singleOrNull(),
            text,modalOptics?.let{it.rendered&&it.currentStatic&&it.captures>0&&it.consumerDraws>0}==true,occluders)
    }

    /** Exact historical native ring, not a weaker arbitrary color heuristic. */
    private fun proveRing(bitmap:Bitmap,rect:IntRect,fill:Int) {
        check(rect.left>=0&&rect.top>=0&&rect.right<=bitmap.width&&rect.bottom<=bitmap.height)
        var pixels=0;var matching=0
        for(y in rect.top until rect.bottom)for(x in rect.left until rect.right){
            val nx=(x+.5f-(rect.left+rect.right)/2f)/rect.width
            val ny=(y+.5f-(rect.top+rect.bottom)/2f)/rect.height
            val r2=nx*nx+ny*ny
            if(r2<.30f*.30f||r2>.40f*.40f)continue
            pixels++
            val actual=bitmap.getPixel(x,y)
            val delta=maxOf(abs(Color.red(actual)-Color.red(fill)),
                abs(Color.green(actual)-Color.green(fill)),abs(Color.blue(actual)-Color.blue(fill)))
            if(delta<=3)matching++
        }
        assertTrue("Actual visible native primary ring",pixels>=100&&matching*100L>=pixels*90L)
    }

    @Test fun actualNativeReaderTextDockSheetModalLeaseAndStablePrimary() {
        requireFixture()
        val prefs=app.defaultSharedPreferences
        inst.runOnMainSync {
            prefs.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false).commit()
            LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
            AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
            AppConfig.aiReadAloudRoleEnabled=false
            AppConfig.themeMode="1"
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MIUIX,
                colorMode=UiDesignColorMode.SEED,seedArgb=0xffa92525.toInt(),paletteStyle="TONAL_SPOT",glass=true,uiFontScale=10))
            UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.HIGH)
            listOf(UiGlassSurface.PLAYER_DOCK,UiGlassSurface.PLAYER_SHEET).forEach{UiDesignPreferences.resetGlassSurface(app,it)}
            check(ValueAnimator.areAnimatorsEnabled())
        }
        val file=File(output,"native-reader-lease.txt")
        check(file.createNewFile())
        file.writeText("Chapter 1\n"+(0 until 160).joinToString("\n"){i->
            "$markerText $i. "+if(i%2==0)"國".repeat(24) else "一".repeat(24)
        })
        val book=LocalBook.importFile(Uri.fromFile(file))
        val running=BaseReadAloudService::class.java.getDeclaredField("isRun").apply{isAccessible=true}
        val paused=BaseReadAloudService::class.java.getDeclaredField("pause").apply{isAccessible=true}
        val oldRun=running.getBoolean(null);val oldPause=paused.getBoolean(null)
        val trace=File(output,"lease-metrics.txt");check(trace.createNewFile())
        fun record(s:String){trace.appendText("uptimeMs=${SystemClock.uptimeMillis()} $s\n")}
        try {
            ActivityScenario.launch<ReadBookActivity>(Intent(app,ReadBookActivity::class.java)
                .putExtra("bookUrl",book.bookUrl).putExtra("inBookshelf",true)).use{scenario->
                lateinit var panel:ReadAloudPlayerPanel;lateinit var source:ViewGroup;lateinit var host:ReadBookActivity
                fun main(block:(ReadBookActivity)->Unit)=scenario.onActivity{block(it)}
                fun await(label:String,condition:()->Boolean){
                    val end=SystemClock.uptimeMillis()+15_000
                    while(SystemClock.uptimeMillis()<end){
                        var ready=false;main{ready=condition()};if(ready)return;SystemClock.sleep(80)
                    };fail("Actual native reader lease did not reach $label")
                }
                main{host=it;source=it.findViewById(R.id.read_content_container);panel=it.findViewById(R.id.read_aloud_player_panel)}
                await("real retained reader text"){ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&
                    ReadBook.curTextChapter?.pages?.any{it.text.contains(markerText)}==true&&source.findViewById<View>(R.id.read_view).isShown}
                val position=ReadBook.durChapterIndex to ReadBook.durChapterPos
                fun same(a:ReadBookActivity){
                    assertSame(host,a);assertSame(source,a.findViewById<ViewGroup>(R.id.read_content_container))
                    assertSame(panel,a.findViewById<ReadAloudPlayerPanel>(R.id.read_aloud_player_panel))
                    assertTrue(panel.hasFullBackSource(source));assertEquals(position,ReadBook.durChapterIndex to ReadBook.durChapterPos)
                    assertFalse(a.isFinishing);assertTrue(a.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&a.hasWindowFocus())
                }
                fun tapTag(tag:String){
                    await("actual control"){clickAction(hits(panel).tag(tag))!=null}
                    main{same(it);check(checkNotNull(clickAction(hits(panel).tag(tag)))())}
                    record("action=$tag")
                }
                fun ready(owner:String,count:Int,extra:(Receipt)->Boolean={true}):Receipt {
                    var found:Receipt?=null;var stable:Receipt?=null;var since=0L
                    await("$owner settled current source"){
                        val r=observe(host,panel)
                        if(r==null||r.owner!=owner||r.textNodes.isEmpty()||r.regions.size!=count||
                            !r.regions.all{it.currentStatic&&it.recordedPixels>0&&it.captureCount>0}||!extra(r)){
                            stable=null;false
                        }else{
                            val now=SystemClock.uptimeMillis()
                            if(r!=stable){stable=r;since=now;false}
                            else if(now-since>=1000){found=r;true}else false
                        }
                    }
                    return checkNotNull(found).also{r->
                        main{same(it)}
                        check(r.regions.all{it.budgetPixels in 1..1_600_000&&it.recordedPixels.toLong()+it.featherReservedPixels<=it.budgetPixels})
                        record("owner=${r.owner} regions=${r.regions} primary=${r.primary} dock=${r.dock} sourceIdentity=${System.identityHashCode(source)}")
                    }
                }
                // Matched receipt before and after a real hardware window copy.
                // Stable evidence only, never a first-post-UP timing claim.
                fun snapshot(name:String,expected:Receipt,prove:Boolean=true):Bitmap {
                    var w=0;var h=0;val frame=CountDownLatch(1)
                    main{same(it);check(it.window.decorView.isHardwareAccelerated)
                        assertEquals(expected,observe(it,panel))
                        w=it.window.decorView.width;h=it.window.decorView.height
                        source.viewTreeObserver.registerFrameCommitCallback{frame.countDown()};panel.invalidate()}
                    check(w in 1..4096&&h in 1..4096&&frame.await(5,TimeUnit.SECONDS))
                    val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                    try{
                        val done=CountDownLatch(1);var result=-1
                        val started=SystemClock.uptimeMillis()
                        PixelCopy.request(host.window,bitmap,{result=it;done.countDown()},Handler(Looper.getMainLooper()))
                        check(done.await(8,TimeUnit.SECONDS)&&result==PixelCopy.SUCCESS)
                        main{same(it);assertEquals(expected,observe(it,panel))}
                            val visible=expected.occluders.none{r->r.left<expected.block.right&&r.right>expected.block.left&&
                            r.top<expected.block.bottom&&r.bottom>expected.block.top}
                        if(prove&&visible)proveRing(bitmap,expected.block,expected.primary.fillArgb)
                        if(expected.owner=="DOCK")check(visible&&expected.occluders.isEmpty())
                        record("primaryVisible=$visible ringProved=${prove&&visible}")
                        check(name.matches(Regex("[a-z0-9-]+")))
                        val dest=File(output,"$name.png")
                        check(dest.absoluteFile==dest.canonicalFile&&dest.parentFile==output&&dest.createNewFile())
                        val bytes=ByteArrayOutputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}
                        check(bytes.size in 1..(16*1024*1024));dest.writeBytes(bytes)
                        record("matched-stable-copy=$name durationMs=${SystemClock.uptimeMillis()-started}")
                        return bitmap
                    }catch(t:Throwable){bitmap.recycle();throw t}
                }
                fun primaryUnchanged(base:Receipt,next:Receipt){
                    assertEquals(base.producerNodeId,next.producerNodeId);assertEquals(base.primary,next.primary)
                    assertEquals(base.block,next.block);assertEquals(base.dock,next.dock)
                    assertTrue(next.regions.sumOf{it.budgetPixels}<=base.regions.sumOf{it.budgetPixels})
                }
                try{
                    main{running.setBoolean(null,true);paused.setBoolean(null,true)
                        panel.onAloudState(Status.PAUSE,autoExpand=false);panel.showCapsule(force=true)}
                    await("actual capsule expand button"){
                        hits(panel).any{it.node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("展开全屏播放页")==true&&clickAction(it)!=null}
                    }
                    main{val hit=hits(panel).first{it.node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("展开全屏播放页")==true&&clickAction(it)!=null}
                        check(checkNotNull(clickAction(hit))())}
                    await("expanded actual native panel"){panel.isExpanded()&&panel.fullBackMotionSettled()}
                    val destination=panel.fullBackDestination()
                    tapTag("player-mode:Text")
                    val base=ready("DOCK",1){it.underlap>0f&&it.occluders.isEmpty()}
                    val baseline=snapshot("dock-stable",base)
                    val repeatFrame=snapshot("dock-stable-repeat",base)
                    // Actual text-stage scrolling changes the recorded source,
                    // not a reflected/synthetic PlayerUiState. Check the real
                    // producer counter and leading-dock pixels against noise.
                    var scrollAction:((Float,Float)->Boolean)?=null
                    main{
                        val nodes=hits(panel)
                        val owner=nodes.single{n->n.node.config.getOrNull(PlayerBackdropOwnerKey)=="DOCK"}
                        scrollAction=nodes.filter{it.isInside(owner)}.firstNotNullOfOrNull{
                            it.node.config.getOrNull(SemanticsActions.ScrollBy)?.action
                        }
                    }
                    try {
                        if(scrollAction==null)record("sourceDependentPixelChange=HOLD_no_real_scroll_action")
                        else{
                            var accepted=false
                            main{accepted=checkNotNull(scrollAction)(0f,280f)}
                            if(!accepted) record("sourceDependentPixelChange=HOLD_scroll_action_rejected")
                            else{
                                // One actual scroll action, no repeated attempts
                                // or substituted reflected state. If the bounded
                                // actual source-change gate cannot be observed,
                                // leave that optical claim explicitly unproved.
                                var changedSource:Receipt?=null
                                val end=SystemClock.uptimeMillis()+15_000
                                while(SystemClock.uptimeMillis()<end&&changedSource==null){
                                    main{val r=observe(it,panel)
                                        if(r!=null&&r.owner=="DOCK"&&r.regions.size==1&&r.regions.single().currentStatic&&
                                            r.regions.single().captureCount>base.regions.single().captureCount&&r.textNodes!=base.textNodes)
                                            changedSource=r}
                                    if(changedSource==null)SystemClock.sleep(80)
                                }
                                if(changedSource==null)record("sourceDependentPixelChange=HOLD_no_actual_source_revision")
                                else {
                                val scrolled=ready("DOCK",1){r->r.regions.single().captureCount>base.regions.single().captureCount&&
                                    r.textNodes!=base.textNodes&&r.underlap>0f}
                                primaryUnchanged(base,scrolled)
                                val changed=snapshot("dock-real-text-scrolled",scrolled)
                                try{
                                    // Exact historical leading-dock ROI: 32dp sides,
                                    // 3..15dp vertical, max absolute RGB per pixel.
                                    val density=app.resources.displayMetrics.density
                                    val y0=base.dock.top+(3*density).roundToInt()
                                    val y1=base.dock.top+(15*density).roundToInt()
                                    val margin=(32*density).roundToInt()
                                    fun delta(a:Bitmap,b:Bitmap):Long{
                                        var total=0L
                                        for(y in y0 until y1)for(x in base.dock.left+margin until base.dock.right-margin){
                                            val u=a.getPixel(x,y);val v=b.getPixel(x,y)
                                            total+=maxOf(abs(Color.red(u)-Color.red(v)),
                                                abs(Color.green(u)-Color.green(v)),abs(Color.blue(u)-Color.blue(v)))
                                        }
                                        return total
                                    }
                                    if(y0<0||y1<=y0||y1>baseline.height||y1>base.dock.bottom||
                                        base.dock.left+margin<0||base.dock.right-margin>baseline.width||
                                        base.dock.width<=margin*2)
                                        record("sourceDependentPixelChange=HOLD_unmeasurable_dock_band")
                                    else {
                                        val noise=delta(baseline,repeatFrame);val signal=delta(baseline,changed)
                                        record("realTextScrollCaptureIncrease=true leadingDockNoise=$noise leadingDockDelta=$signal sourceDependentPixelChange="+
                                            if(signal>noise&&signal>0)"OBSERVED" else "HOLD_no_positive_delta")
                                    }
                                }finally{changed.recycle()}
                                }
                            }
                        }
                    }finally{baseline.recycle();repeatFrame.recycle()}
                    tapTag("player-feature-chapter")
                    val sheet=ready("SHEET",2){it.sheetReady&&it.occluders.isNotEmpty()}
                    primaryUnchanged(base,sheet);snapshot("chapter-sheet-stable",sheet,prove=false).recycle()
                    record("sheetVisiblePrimaryColor=HOLD_no_exact_full_shell_bounds")
                    fun progress(v:Float){
                        main{it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f,400f,v,BackEventCompat.EDGE_LEFT))}
                        await("sheet preview $v"){val r=observe(host,panel);r!=null&&r.preview?.let{it.active&&abs(it.progress-v)<.001f}==true&&r.owner=="SHEET"}
                        main{same(it);assertSame(destination.book,ReadBook.book);assertEquals(destination,panel.fullBackDestination());assertTrue(panel.isExpanded())}
                    }
                    main{it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,BackEventCompat.EDGE_LEFT))}
                    progress(.65f);progress(.25f)
                    main{it.onBackPressedDispatcher.dispatchOnBackCancelled()}
                    val cancelled=ready("SHEET",2){it.sheetReady&&it.preview==PredictiveBackPreview.Idle}
                    primaryUnchanged(base,cancelled);snapshot("chapter-sheet-cancelled",cancelled,prove=false).recycle()
                    main{it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,BackEventCompat.EDGE_LEFT))}
                    progress(.7f);main{it.onBackPressedDispatcher.onBackPressed()}
                    val closed=ready("DOCK",1){!it.sheetReady}
                    primaryUnchanged(base,closed);snapshot("chapter-sheet-committed-dock",closed).recycle()
                    tapTag("player-speed-global")
                    val modal=ready("MODAL",2){it.modalOptics}
                    primaryUnchanged(base,modal)
                    // The inline modal scrim dims the primary even outside its own frame.
                    snapshot("rate-modal-stable",modal,prove=false).recycle()
                    record("modalVisiblePrimaryColor=HOLD_inline_scrim")
                    tapTag("speed-popup-close")
                    val restored=ready("DOCK",1)
                    primaryUnchanged(base,restored);snapshot("rate-closed-dock",restored).recycle()
                    main{same(it);assertSame(destination.book,ReadBook.book);assertEquals(destination,panel.fullBackDestination())}
                    record("firstPostActionFlash=HOLD_not_measured; physicalGesture=HOLD")
                    offline()
                    record("actual-native-host-stable-lease-complete")
                }finally{
                    main{running.setBoolean(null,oldRun);paused.setBoolean(null,oldPause);panel.onAloudState(Status.STOP,autoExpand=false);panel.setForegroundActive(false)}
                }
            }
        }finally{
            running.setBoolean(null,oldRun);paused.setBoolean(null,oldPause)
            // Host discards exclusively owned synthetic guest. No broad cleanup.
        }
    }
}
