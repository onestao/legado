package io.legado.app.ui.book.read

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.isVisible
import androidx.core.graphics.toColorInt
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.config.rememberReaderMenuDialogStyle
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import io.legado.app.ui.widget.ReaderMenuSharedLiveSourceOwner
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.ui.widget.compose.*
import io.legado.app.utils.activity
import io.legado.app.utils.applyNavigationBarPadding
import kotlin.math.roundToInt

/** Search presentation only; the actual reader owns selection and result navigation. */
class SearchMenu @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val callBack: CallBack get() = activity as CallBack
    private val chrome=ReaderRouteChromeState()
    private val closing:Long? get()=chrome.closingToken
    private var completion:(()->Unit)?=null
    private var animate=true
    private var presentationId by mutableLongStateOf(0L)
    private var motion by mutableStateOf<ReaderMenuDirectionalMotion?>(null)
    private var animator:ValueAnimator?=null
    private class Material(val source:ViewGroup,val lease:ReaderPreviewRouteLease,
        val controller:ReaderMenuGlassController) {
        var verified by mutableStateOf(false)
        var ready by mutableStateOf(false)
    }
    private var material by mutableStateOf<Material?>(null)
    private var admissionTimeout:Runnable?=null
    private var waitingToOpen=false
    private val materialAdmission=ReaderSearchMaterialAdmission()
    private var pendingAdmission:Runnable?=null
    private var lastAdmissionSettings:Triple<Boolean,UiGlassBlurStrength,Int>?=null
    private var lastMaterialStatus="not-requested"
    private var lastNativeMaterialDiagnostic="no-native-session"
    private val menuComposition=ReaderRouteChromeComposition(this) {
        LegadoComposeTheme {
            if(chrome.snapshot.phase!=ReaderRouteChromePhase.HIDDEN) {
                key(presentationId) { Content(presentationId) }
            }
        }
    }
    private var searchResultList by mutableStateOf<List<SearchResult>>(emptyList())
    private var currentSearchResultIndex by mutableIntStateOf(-1)
    private var lastSearchResultIndex by mutableIntStateOf(-1)
    private var chapterTitle by mutableStateOf("")
    val selectedSearchResult: SearchResult? get() = searchResultList.getOrNull(currentSearchResultIndex)
    val previousSearchResult: SearchResult? get() = searchResultList.getOrNull(lastSearchResultIndex)
    val bottomMenuVisible: Boolean get() = isVisible && chrome.snapshot.phase!=ReaderRouteChromePhase.HIDDEN

    init {
        applyNavigationBarPadding()
        updateSearchInfo()
    }
    fun upSearchResultList(resultList: List<SearchResult>) {
        revokeSearchMaterial()
        searchResultList = resultList.toList()
        currentSearchResultIndex = if (currentSearchResultIndex < 0) -1 else clampSearchMenuIndex(currentSearchResultIndex,resultList.size)
        lastSearchResultIndex = if (lastSearchResultIndex < 0) -1 else clampSearchMenuIndex(lastSearchResultIndex,resultList.size)
        updateSearchInfo()
    }
    /** Called only when the reader really exits full-text search, not on a temporary hide. */
    fun clearSearchResults() {
        revokeSearchMaterial()
        searchResultList = emptyList()
        currentSearchResultIndex = -1
        lastSearchResultIndex = -1
    }
    fun updateSearchInfo() { chapterTitle = ReadBook.curTextChapter?.title.orEmpty() }
    fun updateSearchResultIndex(updateIndex: Int) {
        revokeSearchMaterial()
        lastSearchResultIndex = currentSearchResultIndex
        currentSearchResultIndex = clampSearchMenuIndex(updateIndex,searchResultList.size)
    }
    private fun navigate(delta: Int) {
        if (closing != null || searchResultList.isEmpty()) return
        updateSearchResultIndex(currentSearchResultIndex + delta)
        selectedSearchResult?.let { callBack.navigateToSearch(it,currentSearchResultIndex) }
    }
    fun runMenuIn() {
        if (!mayReopenReaderMenu(closing != null,completion != null)) return
        val oldPhase=chrome.snapshot.phase
        if(oldPhase==ReaderRouteChromePhase.VISIBLE && isVisible) return
        if(oldPhase==ReaderRouteChromePhase.HIDDEN) {
            presentationId++
            motion=ReaderMenuDirectionalMotion(regularRecovery=true,
                sharedLiveSource=ReaderMenuSharedLiveSourceOwner(this))
        }
        cancelMotion()
        chrome.open();completion=null
        materialAdmission.open(presentationId)
        materialAdmission.hostChanged(callBack.searchMaterialHostReady())
        animate=readerMotionEnabled(context,true)
        callBack.onMenuShow()
        visibility=VISIBLE
        updateSearchInfo()
        callBack.upSystemUiVisibility()
        // No hidden source or composed chrome. The shell first mounts when
        // the actual reader's ViewTree owners are available.
        menuComposition.mount()
        if(oldPhase==ReaderRouteChromePhase.HIDDEN) {
            waitingToOpen=animate
            // Preserve the current immediate optical admission when the
            // exact route already exists. A missing lease here is NOT a
            // terminal result: resume/focus and settled events reconcile.
            materialAdmission.pending(visible=true,settled=true)?.let { ticket ->
                if(acquireMaterial(ticket))materialAdmission.spend(ticket)
            }
            if(material==null || !animate) finishOpeningAdmission()
        } else {
            if(material!=null)materialAdmission.pending(true,true)?.let(materialAdmission::spend)
            finishOpeningAdmission()
        }
    }
    fun runMenuOut(onMenuOutEnd: (() -> Unit)? = null) {
        if (!isVisible) return
        if (closing != null) {
            if(completion==null) completion=onMenuOutEnd
            return
        }
        if(chrome.snapshot.phase!=ReaderRouteChromePhase.VISIBLE) return
        val token=chrome.beginClose()
        completion=onMenuOutEnd
        cancelAdmission()
        waitingToOpen=false
        cancelPendingAdmission()
        materialAdmission.close()
        // An unadmitted recording must not become visible during exit.
        if(material?.verified!=true)releaseMaterial()
        animate=readerMotionEnabled(context,true)
        callBack.onMenuHide()
        driveMotion(0f,token)
    }
    private fun finishClose(token:Long) {
        if(!chrome.finishClose(token)) return
        val action=completion
        completion=null
        visibility=INVISIBLE
        cancelMotion()
        releaseMaterial()
        motion?.sharedLiveSource?.close()
        motion=null
        callBack.onMenuHidden()
        action?.invoke()
        callBack.upSystemUiVisibility()
    }

    private fun cancelMotion() {
        val old=animator
        animator=null
        old?.cancel()
    }
    private fun driveMotion(target:Float,token:Long?) {
        cancelMotion()
        val m=motion ?: return
        val presentation=presentationId
        m.motionProofRequired=true
        if(!animate || m.fraction==target) {
            m.update(target);invalidate()
            if(token!=null) post { finishClose(token) }
            else if(target==1f)requestSettledAdmission()
            return
        }
        val a=ValueAnimator.ofFloat(m.fraction,target)
        a.duration=(220f*kotlin.math.abs(target-m.fraction)).roundToInt().coerceAtLeast(1).toLong()
        a.interpolator=DecelerateInterpolator()
        a.addUpdateListener {
            if(animator===a&&motion===m&&presentationId==presentation&&closing==token) {
                m.update(it.animatedValue as Float);invalidate()
            }
        }
        a.addListener(object:AnimatorListenerAdapter(){
            override fun onAnimationEnd(animation:Animator) {
                if(animator!==a||motion!==m||presentationId!=presentation||closing!=token)return
                animator=null;m.update(target);invalidate()
                if(token!=null)post { finishClose(token) }
                else if(target==1f)requestSettledAdmission()
            }
        })
        animator=a;a.start()
    }
    private fun cancelAdmission() {
        admissionTimeout?.let(::removeCallbacks)
        admissionTimeout=null
    }
    private fun finishOpeningAdmission() {
        cancelAdmission()
        waitingToOpen=false
        if(chrome.snapshot.phase==ReaderRouteChromePhase.VISIBLE) {
            if(motion?.fraction!=1f)driveMotion(1f,null)
            else requestSettledAdmission()
        }
    }
    private fun releaseMaterial() {
        cancelAdmission()
        val old=material
        material=null
        old?.verified=false
        if(old!=null&&io.legado.app.BuildConfig.DEBUG)
            lastNativeMaterialDiagnostic=old.controller.searchDiagnostic()
        // Binding must stop synchronously, before asynchronous Compose removal.
        old?.controller?.clear()
    }
    private fun cancelPendingAdmission() {
        pendingAdmission?.let(::removeCallbacks)
        pendingAdmission=null
    }
    /** Visual failure is not a new navigation. Do not clear the committed
     * selection ticket or repeatedly restart the same failed admission. */
    private fun rejectMaterial(reason:String) {
        lastMaterialStatus=reason
        releaseMaterial()
        if(waitingToOpen)finishOpeningAdmission()
        invalidate()
    }
    internal fun revokeSearchMaterial() {
        cancelPendingAdmission()
        materialAdmission.revokeSelection()
        rejectMaterial("selection-revoked")
    }
    internal fun onSearchPageCommitted(token:Long) {
        if(callBack.searchMaterialSelectionToken()!=token)return
        if(materialAdmission.commit(token))cancelPendingAdmission()
        requestSettledAdmission()
    }
    /** Actual Activity resume and window focus callbacks. Hidden chrome
     * records readiness only; no work is posted while hidden. */
    internal fun onSearchMaterialHostChanged(ready:Boolean=callBack.searchMaterialHostReady()) {
        if(materialAdmission.hostChanged(ready&&callBack.searchMaterialHostReady())) {
            cancelPendingAdmission()
            if(material!=null)rejectMaterial("host-unavailable")
        }
        requestSettledAdmission()
    }
    private fun isOpticalRequested():Boolean {
        val setting=UiDesignPreferences.readGlassSurface(context,UiGlassSurface.READER_BOTTOM)
        return Build.VERSION.SDK_INT>=33&&!AppConfig.isEInkMode&&UiDesignPreferences.read(context).glass&&
            setting.strength!=UiGlassBlurStrength.OFF&&setting.opacityPercent<100&&
            UiDesignPreferences.isGlassHardwareAllowed(context)
    }
    private fun currentTicket(ticket:ReaderSearchMaterialAdmission.Ticket):Boolean =
        materialAdmission.current(ticket)&&callBack.searchMaterialHostReady()&&
        callBack.searchMaterialSelectionToken()==ticket.selection&&
        chrome.snapshot.phase==ReaderRouteChromePhase.VISIBLE&&closing==null
    private fun requestSettledAdmission() {
        if(chrome.snapshot.phase!=ReaderRouteChromePhase.VISIBLE||material!=null||
            pendingAdmission!=null||!isOpticalRequested())return
        val ticket=materialAdmission.pending(chrome.snapshot.phase==ReaderRouteChromePhase.VISIBLE,
            !waitingToOpen&&motion?.fraction==1f)?:return
        if(!currentTicket(ticket)||!materialAdmission.spend(ticket))return
        // Same preceding budget: one posted attempt plus at most three
        // real animation-frame retries for this exact selection, not a poll.
        fun schedule(remaining:Int,first:Boolean) {
            val callback=object:Runnable {
                override fun run() {
                    if(pendingAdmission!==this)return
                    pendingAdmission=null
                    if(!currentTicket(ticket)||motion?.fraction!=1f||material!=null)return
                    if(!acquireMaterial(ticket)&&remaining>0&&isOpticalRequested())
                        schedule(remaining-1,false)
                }
            }
            pendingAdmission=callback
            if(first)post(callback) else postOnAnimation(callback)
        }
        schedule(3,true)
    }
    private fun acquireMaterial(ticket:ReaderSearchMaterialAdmission.Ticket):Boolean {
        if(!currentTicket(ticket)||material!=null)return false
        val m=motion ?: return false
        if(!isOpticalRequested()){lastMaterialStatus="policy-disabled";return false}
        val (source,check)=callBack.searchMaterialRoute() ?:run{lastMaterialStatus="no-route-lease";return false}
        val lease=ReaderPreviewRouteLease(source,check)
        if(!lease.current(source)){lastMaterialStatus="lease-not-current";return false}
        val session=Material(source,lease,ReaderMenuGlassController(m))
        lastMaterialStatus="native-session-created"
        material=session
        val timeout=Runnable {
            if(material===session&&!session.verified)rejectMaterial("initial-native-timeout")
        }
        cancelAdmission();admissionTimeout=timeout
        postDelayed(timeout,200L)
        invalidate()
        return true
    }
    /** Synthetic device diagnostics: actual state only, no capture/force bind. */
    internal fun searchMaterialAdmissionDiagnostic():String {
        val session=material
        return materialAdmission.snapshot()+" phase="+chrome.snapshot.phase+" fraction="+motion?.fraction+
            " waiting="+waitingToOpen+" pending="+(pendingAdmission!=null)+" material="+(session!=null)+
            " verified="+session?.verified+" ready="+session?.ready+" status="+lastMaterialStatus+
            " proof="+(session?.let{it.lease.current(it.source)}==true)+" "+motion?.sharedLiveSource?.diagnosticSummary()+
            " native="+(session?.controller?.searchDiagnostic()?:lastNativeMaterialDiagnostic)
    }

    override fun dispatchDraw(canvas:Canvas) {
        val session=material
        val m=motion
        if(canvas.isHardwareAccelerated && session!=null && m!=null) {
            if(!session.lease.current(session.source))rejectMaterial("lease-lost-at-draw")
            else if(session.ready && m.allCurrent() && (session.verified ||
                    session.controller.currentOpeningRecording(ReaderMenuGlassSlot.BOTTOM,session.source)!=null)) {
                if(!session.verified) {
                    session.verified=true
                    lastMaterialStatus="verified"
                    cancelAdmission()
                    if(waitingToOpen) {
                        val id=presentationId
                        post { if(presentationId==id&&material===session&&waitingToOpen)finishOpeningAdmission() }
                    }
                }
            } else if(session.verified) {
                // No old native recording can cross a revoked source/frame.
                // Keep the same chrome movement and commands in opaque mode.
                rejectMaterial("native-currentness-lost-at-draw")
            }
        }
        super.dispatchDraw(canvas)
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(chrome.snapshot.phase!=ReaderRouteChromePhase.VISIBLE || motion?.fraction!=1f)return true
        return super.dispatchTouchEvent(event)
    }
    override fun onDetachedFromWindow() {
        chrome.detach();completion=null
        visibility=INVISIBLE
        cancelMotion()
        waitingToOpen=false
        cancelPendingAdmission()
        materialAdmission.detach()
        releaseMaterial()
        motion?.sharedLiveSource?.close()
        motion=null
        menuComposition.unmount()
        super.onDetachedFromWindow()
    }

    @Composable
    private fun Content(contentId:Long) {
        val m=motion
        val currentSettings=rememberUiDesignSettings()
        val setting=rememberUiGlassSurface(UiGlassSurface.READER_BOTTOM)
        rememberThemeUiPalette().signature
        val baseColor=if(AppConfig.readBarStyleFollowPage && ReadBookConfig.durConfig.curBgType()==0 &&
            !ReadBook.usesPageTemplate()) runCatching { ReadBookConfig.durConfig.curBgStr().toColorInt() }
                .getOrDefault(context.bottomBackground) else context.bottomBackground
        val original=rememberReaderMenuDialogStyle(baseColor)
        val app=remember(original){original.copy(surface=original.surface.copy(alpha=1f))}
        val surface=app.surface
        val session=material
        val requested=currentSettings.glass && !AppConfig.isEInkMode &&
            setting.strength!=UiGlassBlurStrength.OFF && setting.opacityPercent<100
        val appearance=if(requested&&session!=null)remember(app,setting.opacityPercent){
            readerAdaptiveAppearance(app,setting.opacityPercent)
        }else null
        val style=appearance?.style?:app
        val foreground=readableChromeColor(style.primaryText,surface)
        val field=opaqueChromeSurface(style.fieldSurface,surface,AppConfig.isNightTheme)
        val ink=readableChromeColor(style.primaryText,field)
        var measured by remember{mutableStateOf(IntSize.Zero)}
        val allocation=ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,measured,
            UiGlassBlurStrength.OFF,if(appearance!=null)setting.strength else UiGlassBlurStrength.OFF,
            requireBothGeometry=false)
        SideEffect {
            if(contentId!=presentationId||chrome.snapshot.phase==ReaderRouteChromePhase.HIDDEN||material!==session)
                return@SideEffect
            if(session!=null) {
                if(appearance==null||!session.lease.current(session.source))rejectMaterial(
                    if(appearance==null)"appearance-unavailable" else "lease-lost-at-layout")
                else session.controller.configure(session.source,UiGlassBlurStrength.OFF,allocation,setting.strength)
            }
        }
        LaunchedEffect(contentId,requested,setting.strength,setting.opacityPercent) {
            if(contentId!=presentationId)return@LaunchedEffect
            val settings=Triple(requested,setting.strength,setting.opacityPercent)
            val previous=lastAdmissionSettings
            lastAdmissionSettings=settings
            if(previous!=null&&previous!=settings) {
                cancelPendingAdmission()
                materialAdmission.settingsChanged()
                if(material!=null)materialAdmission.pending(true,true)?.let(materialAdmission::spend)
            }
            requestSettledAdmission()
        }
        val interactive by remember(m) { derivedStateOf { closing==null&&m?.fraction==1f } }
        val enabled=interactive&&searchResultList.isNotEmpty()
        val previousLabel = stringResource(R.string.p6b_previous_search_result)
        val nextLabel = stringResource(R.string.p6b_next_search_result)
        val resultLabel = stringResource(R.string.p6b_search_results)
        val exitLabel = stringResource(R.string.exit)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val menuMaxHeight = maxHeight * 0.72f
            val narrow = maxWidth < 420.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
            ReaderMenuDismissLayer(interactive) { runMenuOut() }
            if (interactive && searchResultList.isNotEmpty()) {
                Surface(Modifier.align(Alignment.CenterStart).padding(start=18.dp),
                    shape=RoundedCornerShape(if(AppConfig.isEInkMode)0.dp else 24.dp),color=field,contentColor=ink) {
                    SearchMenuIcon(R.drawable.ic_arrow_right,previousLabel,ink,enabled,rotate=180f) { navigate(-1) }
                }
                Surface(Modifier.align(Alignment.CenterEnd).padding(end=18.dp),
                    shape=RoundedCornerShape(if(AppConfig.isEInkMode)0.dp else 24.dp),color=field,contentColor=ink) {
                    SearchMenuIcon(R.drawable.ic_arrow_right,nextLabel,ink,enabled) { navigate(1) }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal=16.dp,vertical=12.dp),contentAlignment=Alignment.Center) {
                val backdrop:(@Composable BoxScope.()->Unit)?=if(session!=null&&appearance!=null&&
                    (allocation.bottomPixels>0||allocation.reason==ReaderMenuGlassReason.NOT_MEASURED)) {
                    {
                        key(session) {
                            ReaderMenuGlassLayer(session.controller,ReaderMenuGlassSlot.BOTTOM,setting.strength,
                                surface,appearance.tint,style.panelRadius.coerceIn(24.dp,32.dp),
                                session.verified&&session.ready,directionalMotion=m) { ready ->
                                if(material===session){session.ready=ready;invalidate()}
                            }
                        }
                    }
                }else null
                ReaderFloatingMenuSurface(style.copy(surface=surface,primaryText=foreground),
                    Modifier.heightIn(max=menuMaxHeight).directionalRailDraw(m,ReaderMenuDirectionalMotion.Slot.BOTTOM)
                        .onSizeChanged{ if(measured!=it)measured=it },
                    PaddingValues(12.dp),backdrop=backdrop) {
                    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                SearchMenuIcon(R.drawable.ic_arrow_drop_up,previousLabel,foreground,enabled) { navigate(-1) }
                                SearchMenuIcon(R.drawable.ic_arrow_drop_down,nextLabel,foreground,enabled) { navigate(1) }
                                Column(Modifier.weight(1f).padding(horizontal=6.dp)) {
                                    Text(stringResource(R.string.p6b_search_result_count,searchResultList.size),color=foreground,fontWeight=FontWeight.Medium,fontFamily=app.bodyFontFamily)
                                    if(chapterTitle.isNotBlank()) Text(stringResource(R.string.p6b_current_chapter,chapterTitle),color=foreground,fontSize=12.sp,fontFamily=app.bodyFontFamily)
                                }
                            }
                        }
                        ReadMenuDivider(app)
                        val result = { runMenuOut { callBack.openSearchActivity(selectedSearchResult?.query) } }
                        val menu = { runMenuOut { callBack.cancelSelect(); callBack.showMenuBar() } }
                        val exit = { runMenuOut { callBack.exitSearchMenu() } }
                        if (narrow) {
                            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                SearchMenuAction(resultLabel,R.drawable.ic_toc,foreground,interactive,Modifier.fillMaxWidth(),result)
                                SearchMenuAction(stringResource(R.string.main_menu),R.drawable.ic_menu,foreground,interactive,Modifier.fillMaxWidth(),menu)
                                SearchMenuAction(exitLabel,R.drawable.ic_auto_page_stop,foreground,interactive,Modifier.fillMaxWidth(),exit)
                            }
                        } else {
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                SearchMenuAction(resultLabel,R.drawable.ic_toc,foreground,interactive,Modifier.weight(1f),result)
                                SearchMenuAction(stringResource(R.string.main_menu),R.drawable.ic_menu,foreground,interactive,Modifier.weight(1f),menu)
                                SearchMenuAction(exitLabel,R.drawable.ic_auto_page_stop,foreground,interactive,Modifier.weight(1f),exit)
                            }
                        }
                    }
                }
            }
        }
    }
    interface CallBack {
        var isShowingSearchResult: Boolean
        fun openSearchActivity(searchWord: String?)
        fun showSearchSetting()
        fun upSystemUiVisibility()
        fun exitSearchMenu()
        fun showMenuBar()
        fun navigateToSearch(searchResult: SearchResult, index: Int)
        /** Actual Activity-owned page/selection proof. No inference by chrome. */
        fun searchMaterialRoute():Pair<ViewGroup,()->Boolean>?=null
        fun searchMaterialSelectionToken():Long?=null
        fun searchMaterialHostReady():Boolean=false
        fun onMenuShow()
        fun onMenuHide()
        /** Called after the exit animation has made the complete menu invisible. */
        fun onMenuHidden() = Unit
        fun cancelSelect()
    }

}

@Composable
private fun SearchMenuIcon(icon: Int,label: String,tint: Color,enabled: Boolean,rotate: Float=0f,onClick: ()->Unit) {
    androidx.compose.material3.IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.size(48.dp)) {
        Icon(painterResource(icon),label,tint=if(enabled)tint else tint.copy(alpha=.38f),modifier=Modifier.size(24.dp).rotate(rotate))
    }
}
@Composable
private fun SearchMenuAction(label:String,icon:Int,tint:Color,enabled:Boolean,modifier:Modifier,onClick:()->Unit) {
    val content:@Composable ()->Unit = {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(icon),null,tint=if(enabled)tint else tint.copy(alpha=.38f),modifier=Modifier.size(18.dp))
            Text(label,color=if(enabled)tint else tint.copy(alpha=.38f),fontSize=13.sp)
        }
    }
    androidx.compose.material3.TextButton(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=4.dp)){content()}
}
internal fun clampSearchMenuIndex(value:Int,count:Int):Int = if(count<=0) -1 else value.coerceIn(0,count-1)
