package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Diagnostic only: actual ReadBookActivity, old native ReadView, real ReadMenu
 * and collapsed capsule. An opt-in synthetic pattern child of the real reader
 * source supplies deterministic A/B optical input after the actual text capture.
 * No renderer substitute, user books, real speech service, external requests or
 * new capture API. An incomplete budget admission is reported, not counted as
 * successful glass acceptance. Use separate fresh disposable emulator installs.
 */
@RunWith(AndroidJUnit4::class)
class ReaderMenuOpticsDeviceDiagnosticTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val out get() = File(app.filesDir, "visual-device-instrumentation/reader-menu").apply { mkdirs() }

    private fun await(label: String, test: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (test()) return
            SystemClock.sleep(80)
        }
        fail("Actual reader menu did not reach $label")
    }

    private fun rect(view: View): Rect {
        val xy = IntArray(2)
        view.getLocationInWindow(xy)
        return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
    }

    private fun lenses(view: View): List<StableLiquidGlassView> =
        if (view is StableLiquidGlassView) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { lenses(view.getChildAt(it)) }
        else emptyList()

    private data class Lens(val region: String, val rect: Rect, val status: String,
        val ready: Boolean, val pixels: Int, val captures: Int,
        val recordedRevision: Long?)

    private fun menuLenses(menu: ReadMenu): List<Lens> = lenses(menu).map {
        val bounds = rect(it)
        Lens(if (bounds.centerY() < rect(menu).centerY()) "top" else "bottom", bounds,
            it.readerMenuCaptureStatus(), it.glassReady, it.nativeCapturePixels, it.nativeCaptureCount,
            it.nativeCaptureDiagnostics?.recordedRevision)
    }.sortedBy { it.region }

    private fun snapshot(window: Window, name: String): Bitmap {
        var w = 0
        var h = 0
        inst.runOnMainSync {
            assertTrue("Actual hardware Window", window.decorView.isHardwareAccelerated)
            w = window.decorView.width
            h = window.decorView.height
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val done = CountDownLatch(1)
            var result = -1
            PixelCopy.request(window, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
            assertTrue(done.await(8, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, result)
            File(out, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return bitmap
        } catch (t: Throwable) {
            bitmap.recycle()
            throw t
        }
    }

    private class Pattern(context: android.content.Context) : View(context) {
        var alternate = false
        private val paint = Paint()
        override fun onDraw(canvas: Canvas) {
            // Broad color bands plus narrow luminance edges. Only a synthetic
            // test child changes; underlying native reader layout remains mounted.
            val band = (width / 6).coerceAtLeast(1)
            for (x in 0 until width step band) {
                val shade = if (((x / band) % 2 == 0) != alternate) 225 else 55
                paint.color = Color.rgb(shade, shade, shade)
                canvas.drawRect(x.toFloat(), 0f, (x + band).coerceAtMost(width).toFloat(), height.toFloat(), paint)
            }
            val step = 4
            paint.color = if (alternate) Color.argb(115, 255, 255, 255) else Color.argb(115, 0, 0, 0)
            for (y in 0 until height step step * 2) {
                canvas.drawRect(0f, y.toFloat(), width.toFloat(), (y + step).coerceAtMost(height).toFloat(), paint)
            }
        }
    }

    private fun luma(p: Int) = .2126*Color.red(p) + .7152*Color.green(p) + .0722*Color.blue(p)
    private data class PairMetrics(val pixels: Int, val changed: Double, val fineDifferenceEdge: Double)
    private fun metrics(a: Bitmap, b: Bitmap, area: Rect): PairMetrics {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val roi = Rect(area)
        roi.inset((roi.width()*.10f).toInt(), (roi.height()*.10f).toInt())
        assertTrue(roi.width() > 0 && roi.height() > 1 && Rect(0,0,a.width,a.height).contains(roi))
        var changed = 0.0
        var fine = 0.0
        var n = 0
        // Both vertical edge parities are necessary: the four-pixel source stripes
        // can align exactly between even-sampled rows in one region.
        for (y in roi.top until roi.bottom-1) for (x in roi.left until roi.right step 2) {
            val d = luma(a.getPixel(x,y))-luma(b.getPixel(x,y))
            val dy = luma(a.getPixel(x,y+1))-luma(b.getPixel(x,y+1))
            changed += abs(d)
            fine += abs(d-dy)
            n++
        }
        return PairMetrics(n, changed/n, fine/n)
    }

    private fun log(text: String) {
        File(out, "metrics.txt").appendText(text + "\n")
        android.util.Log.i("LegadoReaderMenuQA", text)
    }

    @Test fun actualNativeReaderMenuAndCapsuleMeasuredAdmissionAndPixelCopy() {
        require(app.packageName == "io.legado.app.tts.test")
        require(Build.VERSION.SDK_INT >= 33)
        require(InstrumentationRegistry.getArguments().getString("reader_menu_fixture") == "disposable-emulator-only")
        require(Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk"))
        check(ReadBook.book == null && !BaseReadAloudService.isRun)
        val oldEngine = AppConfig.textReadEngine
        val oldEink = AppConfig.isEInkMode
        val oldTheme = AppConfig.themeMode
        val oldDesign = UiDesignPreferences.read(app)
        val oldBlur = UiDesignPreferences.readGlassBlur(app)
        val oldOpacity = UiDesignPreferences.readReaderGlassOpacity(app)
        val pref = app.defaultSharedPreferences
        // No external progress sync, no first-open help or source/network work.
        val fixtureKeys = listOf(PreferKey.syncBookProgress, PreferKey.syncBookProgressPlus,
            PreferKey.showReadTitleAddition, PreferKey.showBrightnessView, PreferKey.themeMode) + UiDesignPreferences.glassSurfaceKeys
        val saved = pref.all.filterKeys { it in fixtureKeys }
        val helpKeys = listOf("readHelpVersion", "readMenuHelpVersion")
        val helpSaved = LocalConfig.all.filterKeys { it in helpKeys }
        val file = File.createTempFile("menu-optics-native-fixture-", ".txt", app.cacheDir)
        file.writeText("Chapter 1\nSynthetic reader text.\n" + ("雨落在旧城的屋檐上，清晨的街道还没有完全醒来。远处的钟声穿过薄雾，像是从另一个时空传来的回应。\n"+"林遥合上书，把窗台上的茶杯移到一旁。微光照亮木桌上的字迹，她忽然发现，每一页都藏着自己没有留意的细节。\n"+"沿着石板路往前走，街角那家花店已经开门。淡黄色的灯光在雨幕里晕开，风带着湿润的草木气息。\n").repeat(40))
        val book = LocalBook.importFile(Uri.fromFile(file))
        val captures = mutableListOf<Bitmap>()
        val runField = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val pauseField = BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible = true }
        val oldRun = runField.getBoolean(null)
        val oldPause = pauseField.getBoolean(null)
        File(out,"metrics.txt").delete()
        try {
            inst.runOnMainSync {
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putBoolean(PreferKey.showReadTitleAddition,true).putBoolean(PreferKey.showBrightnessView,true).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.themeMode = "1"
                AppConfig.textReadEngine = TextReadEnginePolicy.NATIVE
                AppConfig.isEInkMode = false
                UiDesignPreferences.write(app,oldDesign.copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=true))
                UiDesignPreferences.resetReaderGlassOpacity(app)
                pref.edit().also { e -> UiDesignPreferences.glassSurfaceKeys.forEach { e.remove(it) } }.commit()
                UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.HIGH)
            }
            val intent = Intent(app,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(intent).use { scenario ->
                lateinit var source: ReaderGlassContentLayout
                lateinit var menu: ReadMenu
                lateinit var panel: ReadAloudPlayerPanel
                lateinit var window: Window
                lateinit var pattern: Pattern
                fun main(block:(ReadBookActivity)->Unit) = scenario.onActivity { block(it) }
                main {
                    source=it.findViewById(R.id.read_content_container)
                    menu=it.findViewById(R.id.read_menu)
                    panel=it.findViewById(R.id.read_aloud_player_panel)
                    window=it.window
                    assertNotSame(source,menu)
                    assertNotSame(source,panel)
                }
                fun observe(block:()->Boolean):Boolean{
                    var result=false
                    main { result=block() }
                    return result
                }
                await("actual local native reader text") { observe {
                    ReadBook.book?.bookUrl==book.bookUrl && ReadBook.curTextChapter?.isCompleted==true &&
                        ReadBook.curTextChapter?.pages?.any{it.text.contains("Synthetic reader text")}==true &&
                        source.isShown&&source.width>0&&source.height>0 &&
                        source.findViewById<View>(R.id.read_view).isShown
                }}
                log("viewport source=${source.width}x${source.height} density=${app.resources.displayMetrics.density} " +
                    "representativeAtLeast1080pxWide=${source.width>=1080}")
                snapshot(window,"actual-text-menu-closed").recycle()
                main {
                    // Same source used by the real menu and capsule. The synthetic
                    // child is non-interactive and never appears outside the fixture.
                    pattern=Pattern(it).apply{isClickable=false;isFocusable=false}
                    source.addView(pattern,FrameLayout.LayoutParams(-1,-1))
                }
                fun patternState(alternate:Boolean) {
                    val draw=CountDownLatch(1)
                    main {
                        // Actual hardware frame commit, not a fixed animation
                        // sleep or a synthetic renderer-ready event.
                        pattern.viewTreeObserver.registerFrameCommitCallback { draw.countDown() }
                        pattern.alternate=alternate;pattern.invalidate();source.invalidate()
                    }
                    assertTrue("Actual source frame committed",draw.await(5,TimeUnit.SECONDS))
                }
                fun image(name:String)=snapshot(window,name).also{captures+=it}
                patternState(false);val rawA=image("unobscured-a")
                patternState(true);val rawB=image("unobscured-b")
                main {
                    source.removeView(pattern)
                    runField.setBoolean(null,true);pauseField.setBoolean(null,true)
                    panel.setForegroundActive(true)
                    panel.showCapsule(force=true,startFolded=false)
                    menu.runMenuIn(anim=false)
                }
                try {
                    await("actual menu bottom geometry and collapsed capsule") { observe {
                        menu.isShown && menu.bottomMenuBoundsIn(source)?.let{it.width()>0&&it.height()>0}==true &&
                            panel.isShown && lenses(panel).any{it.glassReady}
                    }}
                    await("both ordinary text menu lenses ready") { observe {
                        menuLenses(menu).filter{it.ready}.map{it.region}.toSet()==setOf("top","bottom")
                    }}
                    // Late-mounted AndroidView renderer children must be
                    // physically measured and laid out, not just declared ready.
                    main {
                        val actual = lenses(menu)
                        assertEquals("Both real adaptive hosts mounted",2,actual.size)
                        actual.forEach { lens ->
                            assertEquals("One passive native renderer",1,lens.childCount)
                            val renderer = lens.getChildAt(0)
                            assertTrue("Positive actual host geometry",lens.width>0 && lens.height>0)
                            assertEquals("Actual child measured width",lens.width,renderer.measuredWidth)
                            assertEquals("Actual child measured height",lens.height,renderer.measuredHeight)
                            assertEquals("Actual child laid-out width",lens.width,renderer.width)
                            assertEquals("Actual child laid-out height",lens.height,renderer.height)
                            assertEquals("Actual child laid-out x",0,renderer.left)
                            assertEquals("Actual child laid-out y",0,renderer.top)
                            log("normal-text child=${renderer.width}x${renderer.height} host=${lens.width}x${lens.height} ready=${lens.glassReady}")
                        }
                    }
                    fun committedTextMenu(name:String) {
                        val committed=CountDownLatch(1)
                        main {
                            menu.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                            menu.invalidate()
                        }
                        assertTrue("Actual normal-text menu frame committed: $name",
                            committed.await(5,TimeUnit.SECONDS))
                        snapshot(window,name).recycle()
                    }
                    committedTextMenu("actual-text-menu-and-capsule")
                    // Same actual text/background, preference-only changes; no stripe fixture.
                    main {
                        UiDesignPreferences.setReaderGlassLinked(app,false)
                        UiDesignPreferences.writeGlassSurface(app,UiGlassSurface.READER_TOP,
                            UiGlassSurfaceSettings(UiGlassBlurStrength.OFF,39))
                        UiDesignPreferences.writeGlassSurface(app,UiGlassSurface.READER_BOTTOM,
                            UiGlassSurfaceSettings(UiGlassBlurStrength.LOW,39))
                    }
                    await("independent real top OFF bottom LOW") { observe {
                        menuLenses(menu).map{it.region}.toSet()==setOf("bottom") &&
                            menuLenses(menu).single().ready
                    }}
                    committedTextMenu("actual-text-independent-top-off")
                    main {
                        UiDesignPreferences.writeGlassSurface(app,UiGlassSurface.READER_TOP,
                            UiGlassSurfaceSettings(UiGlassBlurStrength.LOW,39))
                    }
                    await("both ordinary text LOW") { observe {
                        menu.appliedGlassPlanForTest?.first==UiGlassBlurStrength.LOW &&
                            menuLenses(menu).filter{it.ready}.map{it.region}.toSet()==setOf("top","bottom")
                    }}
                    committedTextMenu("actual-text-both-low")
                    main {
                        UiDesignPreferences.writeGlassSurface(app,UiGlassSurface.READER_TOP,
                            UiGlassSurfaceSettings(UiGlassBlurStrength.OFF,39))
                        UiDesignPreferences.writeGlassSurface(app,UiGlassSurface.READER_BOTTOM,
                            UiGlassSurfaceSettings(UiGlassBlurStrength.OFF,39))
                    }
                    await("both independently OFF") { observe { menuLenses(menu).isEmpty() }}
                    committedTextMenu("actual-text-both-off")
                    main {
                        pref.edit().also { e -> UiDesignPreferences.glassSurfaceKeys.forEach { e.remove(it) } }.commit()
                        source.addView(pattern,FrameLayout.LayoutParams(-1,-1))
                    }
                    val sampled = mutableMapOf<String, Map<String,PairMetrics>>()
                    val bounds = mutableMapOf<String, Rect>()
                    val liveRegions = mutableMapOf<String, Set<String>>()
                    for (strength in listOf(UiGlassBlurStrength.HIGH,UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.OFF)) {
                        main { UiDesignPreferences.writeGlassBlur(app,strength) }
                        // Admission may deliberately omit a region. Wait only
                        // for mounted consumers that can reach ready, record
                        // explicit rejection instead of forcing both to exist.
                        var last:List<Lens> = emptyList()
                        var capsuleRetired=false
                        var applied:ReaderMenuGlassPlan?=null
                        val deadline=SystemClock.uptimeMillis()+12_000L
                        var appliedSettled=false
                        while(SystemClock.uptimeMillis()<deadline){
                            main{
                                last=menuLenses(menu);capsuleRetired=lenses(panel).isEmpty()
                                applied=menu.appliedGlassPlanForTest?.takeIf{it.first==strength}?.second
                            }
                            val plan=applied
                            if(plan!=null && plan.reason!=ReaderMenuGlassReason.TRANSITION &&
                                plan.reason!=ReaderMenuGlassReason.NOT_MEASURED &&
                                plan.topRequested>0 && plan.bottomRequested>0) {
                                val expected=buildSet {
                                    if(plan.topPixels>0)add("top")
                                    if(plan.bottomPixels>0)add("bottom")
                                }
                                val sameAllocation=last.map{it.region}.toSet()==expected &&
                                    last.all{it.ready || it.status.startsWith("GEOMETRY_OUTSIDE") ||
                                        it.status=="OVER_BUDGET" || it.status=="RENDERER_FAILED"}
                                if(sameAllocation && (strength!=UiGlassBlurStrength.OFF || capsuleRetired)){
                                    appliedSettled=true;break
                                }
                            }
                            SystemClock.sleep(80)
                        }
                        assertTrue("Applied strength=$strength plan=$applied and actual lenses=$last capsuleRetired=$capsuleRetired",appliedSettled)
                        assertTrue("Adaptive plan must be the actual applied reader policy",checkNotNull(applied).adaptive)
                        assertTrue("Ready reader charges four logical gradient planes",last.filter{it.ready}.all{it.pixels>0 && it.pixels%4==0})
                        if(strength!=UiGlassBlurStrength.OFF) assertEquals("Both adaptive regions actually ready",setOf("top","bottom"),last.filter{it.ready}.map{it.region}.toSet())
                        if(strength==UiGlassBlurStrength.OFF)assertTrue("OFF releases real menu and capsule renderers",
                            last.isEmpty()&&capsuleRetired)
                        assertTrue(last.filter{it.ready}.sumOf{it.pixels}<=strength.capturePixels)
                        var capsulePixels=0
                        var capsuleCaptures=0
                        main{
                            capsulePixels=lenses(panel).sumOf{it.nativeCapturePixels}
                            capsuleCaptures=lenses(panel).sumOf{it.nativeCaptureCount}
                        }
                        log("strength=$strength ready=${last.filter{it.ready}.map{it.region}} " +
                            "actualMenuRegions=$last menuBudget=${strength.capturePixels} " +
                            "capsulePixels=$capsulePixels capsuleCaptures=$capsuleCaptures " +
                            "observedAggregatePixels=${last.sumOf{it.pixels}+capsulePixels}")
                        assertTrue("Aggregate logical capture charge incl capsule",last.sumOf{it.pixels}+capsulePixels<=strength.capturePixels)
                        if(strength==UiGlassBlurStrength.OFF)assertEquals("OFF releases capsule sampling",0,capsulePixels)
                        liveRegions[strength.name]=last.filter{it.ready}.map{it.region}.toSet()
                        last.filter{it.ready}.forEach{bounds[it.region]=it.rect}
                        fun changeAndCapture(alternate:Boolean,label:String):Bitmap{
                            val prior=mutableMapOf<String,Int>()
                            main{menuLenses(menu).filter{it.ready}.forEach{prior[it.region]=it.captures}}
                            patternState(alternate)
                            var revision:Long?=null
                            main{revision=source.glassContentRevision}
                            assertNotNull("Actual attached source revision",revision)
                            val targetRevision=checkNotNull(revision)
                            if(prior.isNotEmpty()) {
                                val cap=SystemClock.uptimeMillis()+3000L
                                var refreshed=false
                                while(SystemClock.uptimeMillis()<cap&&!refreshed) {
                                    refreshed=observe{
                                        val current=menuLenses(menu).associateBy{it.region}
                                        prior.all{(region,count)->current[region]?.let{
                                            it.ready && it.captures>count &&
                                                (it.recordedRevision ?: -1L)>=targetRevision
                                        }==true}
                                    }
                                    if(!refreshed)SystemClock.sleep(80)
                                }
                                log("strength=$strength targetRevision=$targetRevision allReadyRegionsRefreshed=$refreshed")
                                assertTrue("All admitted live regions must refresh actual source revision $targetRevision; prior=$prior",refreshed)
                            }
                            val committed=CountDownLatch(1)
                            main{menu.viewTreeObserver.registerFrameCommitCallback{committed.countDown()};menu.invalidate()}
                            assertTrue("Actual consumer frame committed before PixelCopy",committed.await(5,TimeUnit.SECONDS))
                            return image("${strength.name.lowercase()}-$label")
                        }
                        // Start far apart from the previous case so neither
                        // source A nor B can be mistaken for an unchanged revision.
                        val a=changeAndCapture(false,"a")
                        val b=changeAndCapture(true,"b")
                        try {
                            sampled[strength.name]=bounds.mapValues{(_,roi)->metrics(a,b,roi)}
                        } finally {
                            captures.remove(a);captures.remove(b);a.recycle();b.recycle()
                        }
                        // Explicit idle observation for diagnostic performance,
                        // not a synchronization sleep: report native counter
                        // growth without claiming an optical pass.
                        var idleBefore:List<Lens> = emptyList()
                        var idleAfter:List<Lens> = emptyList()
                        main{idleBefore=menuLenses(menu)}
                        SystemClock.sleep(500)
                        main{idleAfter=menuLenses(menu)}
                        log("strength=$strength idleBefore=$idleBefore idleAfter=$idleAfter")
                    }
                    for((region,roi)in bounds){
                        val raw=metrics(rawA,rawB,roi)
                        assertTrue("Nontrivial source A/B input $region",raw.changed>3.0)
                        assertTrue("Nontrivial source fine-edge input $region",raw.fineDifferenceEdge>3.0)
                        val opaque=checkNotNull(sampled[UiGlassBlurStrength.OFF.name]?.get(region))
                        assertTrue("OFF does not reveal controlled content in $region",opaque.changed<1.0 && opaque.fineDifferenceEdge<1.0)
                        for(strength in listOf(UiGlassBlurStrength.HIGH,UiGlassBlurStrength.MEDIUM)){
                            val live=sampled[strength.name]?.get(region)
                            // A later admission can reveal a new region not
                            // present in a prior capture. Report missing rather
                            // than fabricating a metric for a rejected region.
                            log("region=$region strength=$strength raw=$raw observed=$live off=$opaque")
                            if(region in liveRegions[strength.name].orEmpty()){
                                val actual=checkNotNull(live)
                                assertTrue("Real source response $region $strength",actual.changed>1.0)
                                assertTrue("Fine source detail attenuated $region $strength",
                                    actual.fineDifferenceEdge<raw.fineDifferenceEdge*.5)
                            }
                        }
                    }
                    // Diagnostic is intentionally not a two-region optical release
                    // verdict: exact admitted regions/metrics must be reviewed.
                    log("DIAGNOSTIC_ONLY measuredRegions=${bounds.keys}; inspect admission logs and PixelCopy evidence")
                } finally {
                    main {
                        runField.setBoolean(null,oldRun);pauseField.setBoolean(null,oldPause)
                        panel.setForegroundActive(false);menu.runMenuOut(anim=false)
                        if(pattern.parent===source)source.removeView(pattern)
                    }
                }
            }
        } finally {
            runCatching {
                val logs=ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(
                    "logcat -d --pid ${Process.myPid()} -s LegadoReaderMenuGlass:D")).bufferedReader().use{it.readText()}
                File(out,"admission-log.txt").writeText(logs)
            }.onFailure { log("admission log collection failed: ${it.javaClass.simpleName}") }
            captures.forEach{it.recycle()}
            inst.runOnMainSync {
                runField.setBoolean(null,oldRun);pauseField.setBoolean(null,oldPause)
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;AppConfig.themeMode=oldTheme
                UiDesignPreferences.write(app,oldDesign);UiDesignPreferences.writeGlassBlur(app,oldBlur)
                if(oldOpacity==null)UiDesignPreferences.resetReaderGlassOpacity(app)
                else UiDesignPreferences.writeReaderGlassOpacity(app,oldOpacity)
                pref.edit().also{editor->fixtureKeys.forEach{editor.remove(it)};saved.forEach{(k,v)->when(v){
                    is Boolean->editor.putBoolean(k,v);is String->editor.putString(k,v);is Int->editor.putInt(k,v);else->Unit
                }}}.commit()
                LocalConfig.edit().also{editor->helpKeys.forEach{editor.remove(it)};helpSaved.forEach{(k,v)->
                    if(v is Int)editor.putInt(k,v)
                }}.commit()
            }
            appDb.bookChapterDao.getChapterList(book.bookUrl).forEach{BookHelp.delContent(book,it)}
            appDb.bookDao.delete(book)
            file.delete()
        }
    }
}
