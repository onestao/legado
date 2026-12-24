package io.legado.app.ui.book.read

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.ui.widget.compose.*
import io.legado.app.utils.activity
import io.legado.app.utils.applyNavigationBarPadding

/** Search presentation only; the actual reader owns selection and result navigation. */
class SearchMenu @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val callBack: CallBack get() = activity as CallBack
    private val epoch = ReaderPresentationEpoch()
    private var closing by mutableStateOf<Long?>(null)
    private var completion: (() -> Unit)? = null
    private var animate by mutableStateOf(true)
    private var shown = MutableTransitionState(false)
    private val menuComposition = ReaderMenuComposition(this) { LegadoComposeTheme { Content() } }
    private var searchResultList by mutableStateOf<List<SearchResult>>(emptyList())
    private var currentSearchResultIndex by mutableIntStateOf(-1)
    private var lastSearchResultIndex by mutableIntStateOf(-1)
    private var chapterTitle by mutableStateOf("")
    val selectedSearchResult: SearchResult? get() = searchResultList.getOrNull(currentSearchResultIndex)
    val previousSearchResult: SearchResult? get() = searchResultList.getOrNull(lastSearchResultIndex)
    val bottomMenuVisible: Boolean get() = isVisible && (shown.currentState || shown.targetState || closing != null)

    init {
        applyNavigationBarPadding()
        updateSearchInfo()
    }
    fun upSearchResultList(resultList: List<SearchResult>) {
        searchResultList = resultList.toList()
        currentSearchResultIndex = if (currentSearchResultIndex < 0) -1 else clampSearchMenuIndex(currentSearchResultIndex,resultList.size)
        lastSearchResultIndex = if (lastSearchResultIndex < 0) -1 else clampSearchMenuIndex(lastSearchResultIndex,resultList.size)
        updateSearchInfo()
    }
    /** Called only when the reader really exits full-text search, not on a temporary hide. */
    fun clearSearchResults() {
        searchResultList = emptyList()
        currentSearchResultIndex = -1
        lastSearchResultIndex = -1
    }
    fun updateSearchInfo() { chapterTitle = ReadBook.curTextChapter?.title.orEmpty() }
    fun updateSearchResultIndex(updateIndex: Int) {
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
        epoch.advance(); closing = null; completion = null
        animate = readerMotionEnabled(context,true)
        callBack.onMenuShow()
        visibility = VISIBLE
        menuComposition.mount()
        shown.targetState = true
        updateSearchInfo()
        callBack.upSystemUiVisibility()
    }
    fun runMenuOut(onMenuOutEnd: (() -> Unit)? = null) {
        // ReadBookActivity.exitSearchMenu already handles the hidden branch.
        if (!isVisible) return
        if (closing != null) {
            if (completion == null) completion = onMenuOutEnd
            return
        }
        val token = epoch.advance()
        closing = token; completion = onMenuOutEnd
        animate = readerMotionEnabled(context,true)
        callBack.onMenuHide()
        shown.targetState = false
        if (!animate || (shown.isIdle && !shown.currentState)) post { finishClose(token) }
    }
    private fun finishClose(token: Long) {
        if (closing != token || !epoch.consume(token)) return
        val action = completion
        visibility = INVISIBLE
        closing = null; completion = null
        menuComposition.unmount()
        shown = MutableTransitionState(false)
        callBack.onMenuHidden()
        action?.invoke()
        callBack.upSystemUiVisibility()
    }
    override fun onDetachedFromWindow() {
        epoch.advance(); closing = null; completion = null
        shown.targetState = false; visibility = INVISIBLE
        menuComposition.unmount()
        shown = MutableTransitionState(false)
        super.onDetachedFromWindow()
    }

    @Composable
    private fun Content() {
        val spatial = readerSpatialMotion(animate,fast=true)
        val effects = readerEffectsMotion(animate)
        val app = rememberAppDialogStyle()
        val surface = Color(context.bottomBackground).copy(alpha=(AppConfig.readMenuAlpha/100f).coerceIn(0.35f,1f))
        val foreground = readableChromeColor(app.primaryText,surface.copy(alpha=1f))
        val field = opaqueChromeSurface(app.fieldSurface,surface.copy(alpha=1f),AppConfig.isNightTheme)
        val ink = readableChromeColor(app.primaryText,field)
        val enabled = closing == null && searchResultList.isNotEmpty()
        val previousLabel = stringResource(R.string.p6b_previous_search_result)
        val nextLabel = stringResource(R.string.p6b_next_search_result)
        val resultLabel = stringResource(R.string.p6b_search_results)
        val exitLabel = stringResource(R.string.exit)
        LaunchedEffect(closing,shown.isIdle,shown.currentState,shown.targetState) {
            val token = closing
            if (token != null && shown.isIdle && !shown.currentState && !shown.targetState) post { finishClose(token) }
            else if (shown.isIdle && shown.currentState) callBack.upSystemUiVisibility()
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val menuMaxHeight = maxHeight * 0.72f
            val narrow = maxWidth < 420.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
            ReaderMenuDismissLayer(shown.targetState && closing == null) { runMenuOut() }
            if (shown.targetState && searchResultList.isNotEmpty()) {
                LegadoMiuixCard(Modifier.align(Alignment.CenterStart).padding(start=18.dp),field,ink,24.dp) {
                    SearchMenuIcon(R.drawable.ic_arrow_right,previousLabel,ink,enabled,rotate=180f) { navigate(-1) }
                }
                LegadoMiuixCard(Modifier.align(Alignment.CenterEnd).padding(end=18.dp),field,ink,24.dp) {
                    SearchMenuIcon(R.drawable.ic_arrow_right,nextLabel,ink,enabled) { navigate(1) }
                }
            }
            AnimatedVisibility(visibleState=shown,modifier=Modifier.align(Alignment.BottomCenter),
                enter=slideInVertically(spatial){it}+fadeIn(effects),exit=slideOutVertically(spatial){it}+fadeOut(effects)) {
                Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal=16.dp,vertical=12.dp), contentAlignment=Alignment.Center) {
                ReaderFloatingMenuSurface(app.copy(surface=surface,primaryText=foreground),
                    Modifier.heightIn(max=menuMaxHeight),PaddingValues(12.dp)) {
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
                                SearchMenuAction(resultLabel,R.drawable.ic_toc,foreground,closing==null,Modifier.fillMaxWidth(),result)
                                SearchMenuAction(stringResource(R.string.main_menu),R.drawable.ic_menu,foreground,closing==null,Modifier.fillMaxWidth(),menu)
                                SearchMenuAction(exitLabel,R.drawable.ic_auto_page_stop,foreground,closing==null,Modifier.fillMaxWidth(),exit)
                            }
                        } else {
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                SearchMenuAction(resultLabel,R.drawable.ic_toc,foreground,closing==null,Modifier.weight(1f),result)
                                SearchMenuAction(stringResource(R.string.main_menu),R.drawable.ic_menu,foreground,closing==null,Modifier.weight(1f),menu)
                                SearchMenuAction(exitLabel,R.drawable.ic_auto_page_stop,foreground,closing==null,Modifier.weight(1f),exit)
                            }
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
        fun onMenuShow()
        fun onMenuHide()
        /** Called after the exit animation has made the complete menu invisible. */
        fun onMenuHidden() = Unit
        fun cancelSelect()
    }

}

@Composable
private fun SearchMenuIcon(icon: Int,label: String,tint: Color,enabled: Boolean,rotate: Float=0f,onClick: ()->Unit) {
    if (useMiuixChrome()) {
        top.yukonga.miuix.kmp.basic.IconButton(onClick=onClick,enabled=enabled,minWidth=48.dp,minHeight=48.dp) {
            Icon(painterResource(icon),label,tint=if(enabled)tint else tint.copy(alpha=.38f),modifier=Modifier.size(24.dp).rotate(rotate))
        }
    } else androidx.compose.material3.IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.size(48.dp)) {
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
    if(useMiuixChrome()) top.yukonga.miuix.kmp.basic.IconButton(onClick=onClick,enabled=enabled,modifier=modifier,minWidth=48.dp,minHeight=48.dp,content=content)
    else androidx.compose.material3.TextButton(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=4.dp)){content()}
}
internal fun clampSearchMenuIndex(value:Int,count:Int):Int = if(count<=0) -1 else value.coerceIn(0,count-1)
