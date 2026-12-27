package io.legado.app.ui.book.search

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.UserManager
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.rule.SearchRule
import io.legado.app.data.entities.rule.ExploreRule
import io.legado.app.ui.book.explore.ExploreShowActivity
import io.legado.app.ui.main.MainActivity
import androidx.appcompat.widget.SearchView
import org.json.JSONArray
import org.json.JSONObject
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Genuine nonempty local Search/Explore route proof. All HTTP traffic is
 * synthetic loopback; no real source/account or book rows modified. */
@RunWith(AndroidJUnit4::class)
class SearchExploreBackDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val resumed=AtomicReference<Activity?>()
    private val keyguard get()=checkNotNull(ctx.getSystemService(KeyguardManager::class.java))
    private val power get()=checkNotNull(ctx.getSystemService(PowerManager::class.java))
    private val users get()=checkNotNull(ctx.getSystemService(UserManager::class.java))
    private fun ownershipVerified():Boolean {
        val args=InstrumentationRegistry.getArguments()
        val token=args.getString("search_explore_back_owner")?:return false
        val fingerprint=args.getString("search_explore_back_fingerprint")?:return false
        if(!token.matches(Regex("[a-f0-9]{48}"))||fingerprint!=Build.FINGERPRINT)return false
        return runCatching{
            val marker=File(ctx.dataDir,"search-explore-back-fixture-owner")
            marker.isFile&&marker.canonicalFile.parentFile==marker.parentFile?.canonicalFile&&
                marker.canonicalFile.name==marker.name&&marker.readText()==token
        }.getOrDefault(false)
    }
    private fun requireOwner(){
        check(ownershipVerified()&&users.isUserUnlocked&&power.isInteractive&&!keyguard.isDeviceSecure&&!keyguard.isKeyguardLocked){"Exact unlocked disposable fixture ownership lost"}
    }
    private fun <T> bounded(label:String,block:()->T):T {
        requireOwner()
        val task=FutureTask(Callable{requireOwner();block()})
        Thread(task,"search-explore-back-"+label).apply{isDaemon=true;start()}
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(_:TimeoutException){task.cancel(true);throw AssertionError("Search/Explore deadline: "+label)}
    }
    private fun <T> main(label:String,block:()->T):T{
        requireOwner()
        val handler=Handler(Looper.getMainLooper())
        val task=FutureTask(Callable{requireOwner();block()})
        check(handler.post(task))
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(t:TimeoutException){
            handler.removeCallbacks(task)
            task.cancel(false) // never interrupt the actual Android UI thread
            throw AssertionError("Search/Explore main: "+label,t)
        }
    }
    private fun shell(command:String)=bounded("shell"){
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).bufferedReader().use{it.readText().trim()}
    }
    private fun offline():Boolean {
        requireOwner()
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask<Boolean>{
            requireOwner()
            val script="set -eu\n"+
                "airplane=\$(settings get global airplane_mode_on)\n"+
                "route4=\$(ip -4 route show default)\nroute6=\$(ip -6 route show default)\n"+
                "test \"\$airplane\" = 1\n"+
                "test -z \"\$route4\"\ntest -z \"\$route6\"\n"+
                "printf 'SEARCH_EXPLORE_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(48);var n=0
                while(n<bytes.size){
                    val count=it.read(bytes,n,bytes.size-n)
                    if(count<0)break
                    if(count==0)continue
                    n+=count
                }
                n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="SEARCH_EXPLORE_OFFLINE_OK\n"
            }
        }
        try{Thread(task,"search-explore-offline-proof").apply{isDaemon=true;start()};return task.get(10,TimeUnit.SECONDS)}
        finally{task.cancel(true);pipes.forEach{runCatching{it.close()}}}
    }
    private fun await(label:String,condition:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<deadline){if(condition())return;SystemClock.sleep(100)}
        fail("Search/Explore actual window did not reach "+label)
    }
    private fun activeRoot():AccessibilityNodeInfo? { requireOwner();return inst.uiAutomation.rootInActiveWindow }
    private fun first(n:AccessibilityNodeInfo?,match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo?{
        if(n==null)return null
        if(n.isVisibleToUser&&match(n))return n
        for(i in 0 until n.childCount)first(n.getChild(i),match)?.let{return it}
        return null
    }
    private fun windowText(value:String)=first(activeRoot()){
        it.text?.toString()==value||it.contentDescription?.toString()==value
    }!=null
    private fun clickWindow(value:String){
        await("actual dialog item "+value){windowText(value)}
        var n=first(activeRoot()){it.text?.toString()==value||it.contentDescription?.toString()==value}
        var clicked=false
        while(n!=null){requireOwner();if(n.isClickable&&n.isEnabled&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK)){clicked=true;break};n=n.parent}
        assertTrue("Actual dialog action "+value,clicked)
    }
    private fun back(){
        bounded("system key"){
            val down=SystemClock.uptimeMillis()
            for(action in intArrayOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP))assertTrue(inst.uiAutomation.injectInputEvent(
                KeyEvent(down,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,0),true))
        }
    }
    private fun guarded(a:ComponentActivity)=main("actual Back callback"){a.onBackPressedDispatcher.hasEnabledCallbacks()}
    private fun ime(a:Activity)=main("actual IME"){
        ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime())==true
    }
    private fun <T:ComponentActivity> page(type:Class<T>,focus:Boolean=true):T{
        var found:T?=null
        await(type.simpleName){found=main("actual resumed window"){
            resumed.get()?.takeIf{type.isInstance(it)&&!it.isFinishing&&!it.isDestroyed&&(!focus||it.hasWindowFocus())}?.let{type.cast(it)}
        };found!=null}
        return checkNotNull(found)
    }

    private fun tapBounds(bounds: Rect) {
        check(!bounds.isEmpty)
        bounded("actual input tap") {
            val down=SystemClock.uptimeMillis()
            for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,bounds.centerX().toFloat(),bounds.centerY().toFloat(),0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue(inst.uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
            }
        }
    }
    private fun tapView(a: Activity, id: Int) {
        val bounds=main("actual native view bounds") {
            val v=checkNotNull(a.findViewById<View>(id))
            val visible=Rect()
            check(v.isShown&&v.isEnabled&&v.getGlobalVisibleRect(visible)&&v.width>0&&v.height>0)
            val loc=IntArray(2);v.getLocationOnScreen(loc)
            Rect(loc[0],loc[1],loc[0]+v.width,loc[1]+v.height)
        }
        tapBounds(bounds)
    }
    private fun setActiveEditable(value: String) {
        await("actual editable"){first(inst.uiAutomation.rootInActiveWindow){it.isEditable}!=null}
        val node=checkNotNull(first(inst.uiAutomation.rootInActiveWindow){it.isEditable})
        requireOwner()
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)
        }))
        await("actual edited value"){first(inst.uiAutomation.rootInActiveWindow){it.isEditable&&it.text?.toString()==value}!=null}
    }
    private fun visibleMarker(marker: String)=first(inst.uiAutomation.rootInActiveWindow){
        it.text?.toString()?.contains(marker)==true||it.contentDescription?.toString()?.contains(marker)==true
    }!=null

    /** Only exact GET paths from actual WebBook are allowed. Delayed response
     * gates are real socket requests, not mocked repository/loading state. */
    private class FixtureServer(private val token: String,private val query: String,private val ownerCheck:()->Unit): AutoCloseable {
        private val server=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
        val origin="http://127.0.0.1:"+server.localPort
        private val paths=listOf("/search?key="+query+"&page=1","/discover?page=1","/discover?page=2")
        private val gates=paths.associateWith{CountDownLatch(1)}
        private val arrivals=paths.associateWith{CountDownLatch(1)}
        private val seen=java.util.Collections.synchronizedList(mutableListOf<String>())
        private val failure=AtomicReference<Throwable?>()
        @Volatile private var stopping=false
        val labels=listOf(query+" Search",token+" Discovery 1",token+" Discovery 2")
        private fun items(index:Int)= (1..36).map { n ->
            val label=labels[index]+" "+n.toString().padStart(2,'0')
            JSONObject().put("name",label).put("author","Synthetic fixture")
                .put("bookUrl",origin+"/fixture/"+token+"/"+index+"/"+n)
        }
        fun knownUrls()=(0..2).flatMap{index->(1..36).map{n->origin+"/fixture/"+token+"/"+index+"/"+n}}
        private val thread=Thread({
            try {
                server.soTimeout=500
                while(!stopping) {
                    val socket=try{server.accept()}catch(_:SocketTimeoutException){continue}
                    socket.use { conn ->
                        ownerCheck()
                        conn.soTimeout=5000
                        val input=conn.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request=checkNotNull(input.readLine()).split(' ')
                        check(request.size==3&&request[0]=="GET"&&request[2].startsWith("HTTP/1."))
                        val path=request[1];val index=paths.indexOf(path)
                        check(index>=0&&seen.add(path)&&seen.count{it==path}==1)
                        var count=0
                        while(true){val line=checkNotNull(input.readLine());if(line.isEmpty())break;check(++count<=64)}
                        arrivals.getValue(path).countDown()
                        check(gates.getValue(path).await(20,TimeUnit.SECONDS))
                        if(stopping)return@use
                        ownerCheck()
                        val bytes=JSONObject().put("books",JSONArray(items(index))).toString().toByteArray(Charsets.UTF_8)
                        val header="HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "+bytes.size+"\r\nConnection: close\r\n\r\n"
                        conn.getOutputStream().apply{write(header.toByteArray(Charsets.US_ASCII));write(bytes);flush()}
                    }
                }
            }catch(t:Throwable){if(!stopping)failure.compareAndSet(null,t)}
        },"synthetic-search-explore-loopback").apply{isDaemon=true;start()}
        fun arrived(index: Int) = arrivals.getValue(paths[index]).count==0L
        fun release(index: Int){ownerCheck();check(arrived(index));gates.getValue(paths[index]).countDown()}
        fun verify(){
            failure.get()?.let{throw AssertionError("Synthetic loopback request failed",it)}
            check(synchronized(seen){seen.toList()}==paths)
        }
        override fun close(){
            stopping=true
            gates.values.forEach{it.countDown()}
            server.close()
            thread.join(6000)
            check(!thread.isAlive)
        }
    }

    @Test fun actualSearchExploreLoadingAndPhysicalBack(){
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("search_explore_back_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        requireOwner()
        assertEquals(2,Settings.Secure.getInt(ctx.contentResolver,"navigation_mode",-1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        check(offline()&&ReadBook.book==null&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        requireOwner()
        val out=File(ctx.filesDir,"visual-device-instrumentation/predictive-search-explore")
        check(!out.exists()&&out.mkdirs())
        val log=File(out,"metrics.txt")
        requireOwner()
        log.writeText("sdk=36 navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        fun record(line:String){requireOwner();log.appendText(line)}
        fun snap(name:String):Pair<Int,Int> = bounded("screen"){
            val b=checkNotNull(inst.uiAutomation.takeScreenshot())
            try{File(out,name+".png").outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}; b.width to b.height}
            finally{b.recycle()}
        }
        fun dump(name:String)=bounded("window-dump"){
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("dumpsys window --proto")).use{input->
                File(out,name+"-window.pb").outputStream().use{output->
                    val buffer=ByteArray(8192);var total=0
                    while(true){val n=input.read(buffer);if(n<0)break;total+=n;check(total<=16*1024*1024);output.write(buffer,0,n)}
                    check(total>0)
                }
            }
        }
        fun gesture(w:Int,h:Int,terminal:Int,reverseHeld:(()->Unit)?=null,held:()->Unit){
            val down=SystemClock.uptimeMillis();val y=h/2f;var last=1;var finished=false
            fun send(action:Int,x:Int)=bounded("touch"){
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue("Real Search/Explore edge touch",inst.uiAutomation.injectInputEvent(e,true))}finally{e.recycle()}
            }
            send(MotionEvent.ACTION_DOWN,last)
            try{
                repeat(10){i->SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last)}
                SystemClock.sleep(220);held()
                if(reverseHeld!=null){
                    check(terminal==MotionEvent.ACTION_CANCEL)
                    val outer=last;val inner=w*2/5
                    repeat(8){i->SystemClock.sleep(32);last=outer-(outer-inner)*(i+1)/8;send(MotionEvent.ACTION_MOVE,last)}
                    SystemClock.sleep(220);reverseHeld()
                }
                send(terminal,last);finished=true
            }finally{if(!finished)send(MotionEvent.ACTION_CANCEL,last)}
        }
        val app=ctx.applicationContext as Application
        // Same explicit Main lifecycle pattern already proved by the ordinary
        // A3 fixture; no ActivityScenario global idle synchronization/relaunch.
        // Main fields below are mutated/observed only on Android's main thread.
        var currentMain:MainActivity?=null
        var drawnMain:MainActivity?=null
        var destroyedMain:MainActivity?=null
        var mainCreates=0
        var mainResumes=0
        var drawObserver:Pair<View,ViewTreeObserver.OnDrawListener>?=null
        fun removeDrawObserver(){
            val pair=drawObserver?:return
            drawObserver=null
            if(pair.first.viewTreeObserver.isAlive)pair.first.viewTreeObserver.removeOnDrawListener(pair.second)
        }
        val tracker=object:Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:Activity,b:Bundle?){
                if(a !is MainActivity)return
                currentMain=a;drawnMain=null;mainCreates++
                removeDrawObserver()
                val decor=a.window.decorView
                val listener=object:ViewTreeObserver.OnDrawListener{
                    override fun onDraw(){
                        if(currentMain===a&&drawnMain!==a){
                            drawnMain=a
                            // Android disallows listener removal during its draw.
                            Handler(Looper.getMainLooper()).post{
                                if(ownershipVerified()&&drawObserver?.second===this)removeDrawObserver()
                            }
                        }
                    }
                }
                drawObserver=decor to listener
                decor.viewTreeObserver.addOnDrawListener(listener)
            }
            override fun onActivityStarted(a:Activity){}
            override fun onActivityResumed(a:Activity){
                resumed.set(a)
                if(a===currentMain)mainResumes++
            }
            override fun onActivityPaused(a:Activity){resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity){}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle){}
            override fun onActivityDestroyed(a:Activity){
                resumed.compareAndSet(a,null)
                if(a is MainActivity){
                    destroyedMain=a
                    if(currentMain===a){removeDrawObserver();currentMain=null;drawnMain=null}
                }
            }
        }
        val oldEink=AppConfig.isEInkMode
        val prefs=ctx.defaultSharedPreferences
        val prefKeys=UiDesignPreferences.keys+setOf(PreferKey.themeMode,PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit,PreferKey.defaultToRead,PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup,"autoUpdateVariant")
        val savedPrefs=prefs.all.filterKeys{it in prefKeys}
        val savedLocal=mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"),"password" to LocalConfig.contains("password"))
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        check(LocalConfig.password.isNullOrEmpty()) // synthetic first-run only; never handle a real credential
        val oldPasswordPresent=LocalConfig.password!=null
        val oldDesign=UiDesignPreferences.read(ctx)
        val oldIme=shell("settings get secure show_ime_with_hard_keyboard")
        require(oldIme=="null"||oldIme in setOf("0","1"))
        val token="F"+UUID.randomUUID().toString().replace("-","").take(12)
        val query=token+"Search"
        val sourceDao=appDb.bookSourceDao
        val resultDao=appDb.searchBookDao
        val historyDao=appDb.searchKeywordDao
        requireOwner()
        val server=FixtureServer(token,query,::requireOwner)
        val key=server.origin+"/"
        val url=server.origin+"/discover?page=<1,2>"
        val source=BookSource(bookSourceUrl=key,bookSourceName=token,enabled=true,enabledExplore=false,
            enabledCookieJar=false,searchUrl=server.origin+"/search?key={{key}}&page=<1,2>",exploreUrl=url,
            ruleSearch=SearchRule(bookList="@Json:$.books[*]",name="@Json:$.name",author="@Json:$.author",bookUrl="@Json:$.bookUrl"),
            ruleExplore=ExploreRule(bookList="@Json:$.books[*]",name="@Json:$.name",author="@Json:$.author",bookUrl="@Json:$.bookUrl"))
        val expectedUrls=server.knownUrls()
        var registered=false
        var inserted=false
        var passedRoutes=false
        try {
            requireOwner()
            check(sourceDao.getBookSource(key)==null&&historyDao.get(query)==null)
            check(expectedUrls.all{resultDao.getSearchBook(it)==null})
            shell("settings put secure show_ime_with_hard_keyboard 1")
            assertEquals("1",shell("settings get secure show_ime_with_hard_keyboard"))
            main("fixture configuration"){
                app.registerActivityLifecycleCallbacks(tracker);registered=true
                // The host already exercised actual first-run agreement/help/
                // password UI. This instrument process uses proven A3's
                // deterministic disposable Main configuration, restored below.
                LocalConfig.privacyPolicyOk=true
                LocalConfig.versionCode=ctx.packageManager.getPackageInfo(ctx.packageName,0).longVersionCode
                LocalConfig.password=""
                check(prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                    .putBoolean(PreferKey.mainDoubleBackExit,false).putBoolean(PreferKey.defaultToRead,false)
                    .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                    .putBoolean("autoUpdateVariant",false).commit())
                AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,oldDesign.copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            }
            assertEquals(UiDesignEngine.MATERIAL_EXPRESSIVE,UiDesignPreferences.read(ctx).engine)
            requireOwner();sourceDao.insert(source);inserted=true
            check(sourceDao.getBookSource(key)?.bookSourceName==token)
            val entry=checkNotNull(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            check(entry.component?.packageName==ctx.packageName) // WelcomeActivity is the real launcher
            try {
                try {
                    main("launch actual Main from exact launcher"){ctx.startActivity(entry)}
                    await("actual Main CREATED/RESUMED/first hardware draw/focus"){
                        main("actual Main window"){
                            val a=currentMain
                            if(a==null||a!==resumed.get()||a!==drawnMain||a.isDestroyed||a.isFinishing)false
                            else {
                                val decor=a.window.decorView
                                decor.isAttachedToWindow&&decor.isHardwareAccelerated&&decor.width>0&&decor.height>0&&
                                    decor.hasWindowFocus()&&a.hasWindowFocus()&&
                                    a.findViewById<View>(R.id.main_native_chrome)?.isAttachedToWindow==true
                            }
                        }
                    }
                } catch(t:Throwable){
                    // Failure-only evidence, same successful metrics/file set.
                    // Preserve the original deadline rather than accepting a
                    // resumed but unfocused Activity.
                    runCatching{
                        val detail=main("actual startup failure state"){
                            val a=currentMain
                            val d=a?.window?.decorView
                            "creates="+mainCreates+" resumes="+mainResumes+" current="+(a!=null)+
                                " sameResumed="+(a!=null&&a===resumed.get())+" drawn="+(a!=null&&a===drawnMain)+
                                " focus="+a?.hasWindowFocus()+" decorFocus="+d?.hasWindowFocus()+
                                " attached="+d?.isAttachedToWindow+" hardware="+d?.isHardwareAccelerated+
                                " width="+d?.width+" height="+d?.height+" finishing="+a?.isFinishing+
                                " destroyed="+a?.isDestroyed+" lifecycle="+a?.lifecycle?.currentState
                        }
                        record("MAIN_STARTUP_FAILURE "+detail+"\n")
                    }
                    runCatching{
                        val actual=shell("dumpsys activity activities").lineSequence().map{it.trim()}
                            .filter{it.startsWith("topResumedActivity=")||it.startsWith("mFocusedApp=")||
                                it.startsWith("mCurrentFocus=")||it.startsWith("mFocusedWindow=")}.take(20)
                        record(actual.joinToString("\n",postfix="\n"))
                    }
                    throw t
                }
                val parent=main("bind actual new Main root"){
                    check(mainCreates==1&&mainResumes>=1)
                    checkNotNull(currentMain).also{check(it===resumed.get()&&it===drawnMain)}
                }
                fun sameParent(){
                    assertSame(parent,page(MainActivity::class.java))
                    await("actual Main navigation visible"){windowText("Books")&&windowText("Me")}
                }
                sameParent()
                fun physical(prefix:String,child:ComponentActivity,ready:()->Unit){
                    ready()
                    val (w,h)=snap(prefix+"-before");check(w>0&&h>w);dump(prefix+"-before")
                    gesture(w,h,MotionEvent.ACTION_CANCEL,reverseHeld={snap(prefix+"-reversed");dump(prefix+"-reversed")}){
                        snap(prefix+"-held");dump(prefix+"-held")
                    }
                    assertSame(child,page(child.javaClass));ready()
                    SystemClock.sleep(320);snap(prefix+"-cancelled");dump(prefix+"-cancelled")
                    gesture(w,h,MotionEvent.ACTION_UP){snap(prefix+"-commit-held");dump(prefix+"-commit-held")}
                    sameParent()
                    await("actual child terminal"){main("child terminal"){child.isFinishing||child.isDestroyed}}
                    SystemClock.sleep(320);snap(prefix+"-return");dump(prefix+"-return")
                    record("SEARCH_EXPLORE_PHYSICAL="+child.javaClass.simpleName+" PREDECESSOR=MainActivity REVERSE_MOVE=PASS CANCEL_SAME_INSTANCE=PASS TERMINAL_RETURN=PASS\n")
                }
                try{
                    snap("search-parent-before")
                    main("actual scoped search entry"){SearchActivity.start(parent,source)}
                    val a=page(SearchActivity::class.java)
                    tapView(a,androidx.appcompat.R.id.search_src_text)
                    await("actual search focus and IME"){ime(a)&&guarded(a)}
                    setActiveEditable(query)
                    back()
                    assertSame(a,page(SearchActivity::class.java))
                    await("actual IME dismissed with query retained"){
                        !ime(a)&&main("native query retained"){
                            a.findViewById<android.widget.TextView>(androidx.appcompat.R.id.search_src_text).text.toString()==query
                        }
                    }
                    val focused=main("actual post-IME focus"){
                        a.findViewById<View>(androidx.appcompat.R.id.search_src_text).hasFocus()
                    }
                    if(focused)assertTrue(guarded(a))
                    tapView(a,androidx.appcompat.R.id.search_src_text)
                    await("actual submit button"){
                        main("actual submit visibility"){
                            a.findViewById<View>(androidx.appcompat.R.id.search_go_btn)?.isShown==true
                        }
                    }
                    tapView(a,androidx.appcompat.R.id.search_go_btn)
                    await("actual HTTP search request pending"){server.arrived(0)&&guarded(a)&&!ime(a)}
                    assertFalse(visibleMarker(server.labels[0]))
                    server.release(0)
                    fun searchReady(){await("actual nonempty settled search"){visibleMarker(server.labels[0])&&!guarded(a)&&!ime(a)}}
                    searchReady()
                    requireOwner()
                    check(expectedUrls.take(36).all{resultDao.getSearchBook(it)?.origin==key})
                    record("SEARCH_ACTUAL_FOCUS_IME_BACK_QUERY_AND_DELAYED_NONEMPTY_RESULTS=PASS\n")
                    physical("search",a,::searchReady)
                    snap("explore-parent-before")
                    main("actual discovery results entry"){
                        parent.startActivity(Intent(parent,ExploreShowActivity::class.java)
                            .putExtra("sourceUrl",key).putExtra("exploreUrl",url).putExtra("exploreName",token))
                    }
                    val e=page(ExploreShowActivity::class.java)
                    await("actual initial discovery HTTP pending"){server.arrived(1)&&guarded(e)}
                    assertFalse(visibleMarker(server.labels[1]))
                    server.release(1)
                    await("actual nonempty first discovery page"){visibleMarker(server.labels[1])&&!guarded(e)&&windowText(ctx.getString(R.string.menu_page,1))}
                    clickWindow(ctx.getString(R.string.menu_page,1))
                    await("actual page-picker owner"){guarded(e)&&first(inst.uiAutomation.rootInActiveWindow){it.isEditable}!=null}
                    back()
                    assertSame(e,page(ExploreShowActivity::class.java))
                    await("actual cancel restores first page"){visibleMarker(server.labels[1])&&!guarded(e)}
                    assertFalse(server.arrived(2))
                    clickWindow(ctx.getString(R.string.menu_page,1))
                    await("actual second page-picker owner"){guarded(e)&&first(inst.uiAutomation.rootInActiveWindow){it.isEditable}!=null}
                    setActiveEditable("2")
                    clickWindow(ctx.getString(android.R.string.ok))
                    await("actual selected page 2 HTTP pending"){server.arrived(2)&&guarded(e)}
                    assertFalse(visibleMarker(server.labels[2]))
                    server.release(2)
                    fun exploreReady(){await("actual nonempty settled page 2"){visibleMarker(server.labels[2])&&!guarded(e)&&windowText(ctx.getString(R.string.menu_page,2))}}
                    exploreReady()
                    requireOwner()
                    check(expectedUrls.drop(36).all{resultDao.getSearchBook(it)?.origin==key})
                    record("EXPLORE_ACTUAL_PAGE_ONE_PICKER_CANCEL_CONFIRM_DELAYED_PAGE_TWO=PASS\n")
                    physical("explore",e,::exploreReady)
                    server.verify()
                    check(offline()&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
                    record("SEARCH_EXPLORE_PHYSICAL_REPRESENTATIVES=2/2\n")
                }finally{
                    main("finish fixture child only"){
                        resumed.get()?.takeIf{it is SearchActivity||it is ExploreShowActivity}?.let{child->
                            if(child is SearchActivity)child.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.clearFocus()
                            child.finish()
                            if(child is SearchActivity&&!child.isFinishing)child.finish()
                        }
                    }
                }
            } finally {
                val closing=main("finish exact fixture Main"){currentMain?.also{it.finish()}}
                if(closing!=null)await("actual fixture Main destroyed"){
                    main("exact Main terminal"){destroyedMain===closing&&currentMain==null}
                }
            }
            passedRoutes=true
        }finally{
            try { server.close(); if(passedRoutes)server.verify() } finally {
                main("restore exact fixture config"){
                    if(registered){removeDrawObserver();app.unregisterActivityLifecycleCallbacks(tracker)}
                    check(prefs.edit().also{editor->
                        prefKeys.forEach{editor.remove(it)}
                        savedPrefs.forEach{(key,value)->when(value){
                            is String->editor.putString(key,value)
                            is Boolean->editor.putBoolean(key,value)
                            is Int->editor.putInt(key,value)
                            is Long->editor.putLong(key,value)
                            is Float->editor.putFloat(key,value)
                            is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                            else->Unit
                        }}
                    }.commit())
                    LocalConfig.privacyPolicyOk=oldPrivacy
                    LocalConfig.versionCode=oldVersion
                    LocalConfig.password=if(oldPasswordPresent)"" else null
                    check(LocalConfig.edit().also{ed->savedLocal.filterValues{!it}.keys.forEach{ed.remove(it)}}.commit())
                    AppConfig.isEInkMode=oldEink
                }
                if(oldIme=="null")shell("settings delete secure show_ime_with_hard_keyboard")
                else shell("settings put secure show_ime_with_hard_keyboard "+oldIme)
                assertEquals(oldIme,shell("settings get secure show_ime_with_hard_keyboard"))
                requireOwner()
                if(inserted){
                    for(bookUrl in expectedUrls){
                        requireOwner()
                        resultDao.getSearchBook(bookUrl)?.let{
                            check(it.origin==key&&it.bookUrl==bookUrl);requireOwner();resultDao.delete(it)
                        }
                    }
                    requireOwner();historyDao.get(query)?.let{requireOwner();historyDao.delete(it)}
                    requireOwner();sourceDao.getBookSource(key)?.let{check(it.bookSourceName==token);requireOwner();sourceDao.delete(key)}
                    check(sourceDao.getBookSource(key)==null&&historyDao.get(query)==null)
                    check(expectedUrls.all{resultDao.getSearchBook(it)==null})
                }
                check(offline())
            }
        }
        record("LOOPBACK_EXACT_THREE_REQUESTS_NO_EXTERNAL_ROUTE=PASS\nSEARCH_EXPLORE_OFFLINE_SCOPED_CLEANUP=PASS\n")
    }
}
