package io.legado.app.ui.book.read

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.databinding.ViewMangaMenuBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.source.getSourceType
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.model.ReadBook
import io.legado.app.model.ReadManga
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.media.MediaRouteHeader
import io.legado.app.ui.media.mangaHeaderActions
import io.legado.app.ui.widget.compose.*
import io.legado.app.utils.activity
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.gone
import io.legado.app.utils.openUrl
import io.legado.app.utils.startActivity
import io.legado.app.utils.visible
import kotlin.math.roundToInt

class MangaMenu @JvmOverloads constructor(context:Context,attrs:AttributeSet?=null):FrameLayout(context,attrs) {
    private val binding=ViewMangaMenuBinding.inflate(LayoutInflater.from(context),this,true)
    private val callBack:CallBack get()=activity as CallBack
    var canShowMenu=false
    private val epoch=ReaderPresentationEpoch()
    private var closing:Long?=null
    private var maximum by mutableIntStateOf(0)
    private var progress by mutableIntStateOf(0)
    private var headerTitle by mutableStateOf("")
    private val headerComposition = ReaderMenuComposition(binding.mangaHeader, LayoutParams.WRAP_CONTENT, consumeInsets = false) {
        LegadoComposeTheme {
            MediaRouteHeader(
                title = headerTitle,
                actions = mangaHeaderActions(),
                onBack = { if (closing == null) activity?.supportFinishAfterTransition() },
                onAction = { id -> if (closing == null) callBack.onMangaHeaderAction(id) },
                forceOpaque = true,
                onTitleClick = { if (closing == null) callBack.openBookInfoActivity() },
            )
        }
    }
    private val menuComposition = ReaderMenuComposition(binding.bottomMenu, LayoutParams.WRAP_CONTENT) {
        LegadoComposeTheme { BottomControls() }
    }
    init {
        binding.root.applyUiBodyTypefaceDeep(context.uiTypeface())
        binding.tvChapterName.setTextColor(context.secondaryTextColor)
        binding.tvChapterUrl.setTextColor(context.secondaryTextColor)
        if(AppConfig.isEInkMode) binding.titleBar.setBackgroundResource(R.drawable.bg_eink_border_bottom)
        else binding.titleBar.setBackgroundColor(context.primaryColor)
        if(AppConfig.showReadTitleBarAddition) binding.titleBarAddition.visible() else binding.titleBarAddition.gone()
        binding.bottomMenu.applyNavigationBarPadding()
        bindEvent()
    }
    fun runMenuIn(anim:Boolean=!AppConfig.isEInkMode) {
        val wasVisible=isVisible && closing==null
        val token=epoch.advance(); closing=null
        val motion=readerMotionEnabled(context,anim)
        binding.titleBar.animate().cancel(); binding.bottomMenu.animate().cancel()
        visibility=VISIBLE; binding.titleBar.visibility=VISIBLE; binding.bottomMenu.visibility=VISIBLE
        headerTitle = activity?.title?.toString().orEmpty()
        headerComposition.mount()
        menuComposition.mount()
        binding.tvSourceAction.text=ReadManga.bookSource?.bookSourceName ?: context.getString(R.string.book_source)
        binding.tvSourceAction.isGone=false
        callBack.upSystemUiVisibility(true)
        binding.vwMenuBg.setOnClickListener { runMenuOut() }
        val views=listOf(binding.titleBar to -1f,binding.bottomMenu to 1f)
        views.forEach { (view,direction)->
            if(!motion) view.translationY=0f else view.doOnLayout {
                if(epoch.isCurrent(token)) {
                    if(!wasVisible) view.translationY=direction*view.height
                    view.animate().translationY(0f).setDuration(200).start()
                }
            }
        }
    }
    fun runMenuOut(anim:Boolean=!AppConfig.isEInkMode) {
        if(closing!=null||!isVisible)return
        val token=epoch.advance(); closing=token
        binding.vwMenuBg.setOnClickListener(null)
        binding.titleBar.animate().cancel(); binding.bottomMenu.animate().cancel()
        if(!readerMotionEnabled(context,anim)) { finishClose(token); return }
        var left=2
        val views=listOf(binding.titleBar to -1f,binding.bottomMenu to 1f)
        views.forEach { (view,direction)->
            if(view.height==0) { if(--left==0)finishClose(token) }
            else view.animate().translationY(direction*view.height).setDuration(180).withEndAction {
                if(epoch.isCurrent(token)&&--left==0)finishClose(token)
            }.start()
        }
    }
    private fun finishClose(token:Long) {
        if(closing!=token||!epoch.consume(token))return
        closing=null; visibility=INVISIBLE; binding.titleBar.visibility=INVISIBLE; binding.bottomMenu.visibility=INVISIBLE
        binding.titleBar.translationY=0f; binding.bottomMenu.translationY=0f
        headerComposition.unmount()
        menuComposition.unmount()
        canShowMenu=false; callBack.upSystemUiVisibility(false)
    }
    override fun onDetachedFromWindow() {
        epoch.advance(); closing=null
        binding.titleBar.animate().cancel(); binding.bottomMenu.animate().cancel()
        binding.titleBar.translationY=0f; binding.bottomMenu.translationY=0f
        visibility=INVISIBLE; canShowMenu=false
        headerComposition.unmount()
        menuComposition.unmount()
        super.onDetachedFromWindow()
    }
    private fun bindEvent()=binding.run {
        vwMenuBg.setOnClickListener { runMenuOut() }
        val chapterViewClickListener = OnClickListener {
            val url = tvChapterUrl.text.toString().trim()
            if (url.isBlank()) return@OnClickListener
            context.startActivity<WebViewActivity> {
                val bookSource = ReadBook.bookSource
                putExtra("title", tvChapterName.text)
                putExtra("url", url)
                putExtra("sourceOrigin", bookSource?.bookSourceUrl)
                putExtra("sourceName", bookSource?.bookSourceName)
                putExtra("sourceType", bookSource?.getSourceType())
            }
        }
        val chapterViewLongClickListener = OnLongClickListener {
            val url = tvChapterUrl.text.toString().trim()
            if (url.isNotBlank()) {
                context.alert(R.string.open_fun) {
                    setMessage(R.string.use_browser_open)
                    okButton {
                        context.openUrl(url)
                    }
                    noButton()
                }
            }
            true
        }
        tvChapterName.setOnClickListener(chapterViewClickListener)
        tvChapterName.setOnLongClickListener(chapterViewLongClickListener)
        tvChapterUrl.setOnClickListener(chapterViewClickListener)
        tvChapterUrl.setOnLongClickListener(chapterViewLongClickListener)

    }
    fun updateMenuTitle(title: CharSequence?) { headerTitle = title?.toString().orEmpty() }

    fun upSeekBar(value:Int,count:Int) {
        maximum=if(count<=0)0 else count-1
        progress=clampMangaMenuPage(value,count)
    }
    @Composable
    private fun BottomControls() {
        val style=rememberAppDialogStyle()
        val surface=Color(context.bottomBackground).copy(alpha=(AppConfig.readMenuAlpha/100f).coerceIn(.35f,1f))
        val foreground=readableChromeColor(style.primaryText,surface.copy(alpha=1f))
        val palette=style.toMiuixPalette().copy(primaryText=foreground)
        BoxWithConstraints(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal=16.dp,vertical=12.dp),contentAlignment=Alignment.Center) {
            val narrow=maxWidth<420.dp||LocalDensity.current.fontScale>1.3f
            ReaderFloatingMenuSurface(style.copy(surface=surface,primaryText=foreground), contentPadding=PaddingValues(12.dp)) {
                val slider:@Composable (Modifier)->Unit={modifier->
                    if(maximum>0) Column(modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                            binding.vwMenuBg.setOnClickListener(null)
                            try { waitForUpOrCancellation(pass=PointerEventPass.Initial) }
                            finally { if(closing==null&&this@MangaMenu.isVisible) binding.vwMenuBg.setOnClickListener { runMenuOut() } }
                        }
                    }) {
                        Text("${progress+1}/${maximum+1}",color=foreground,modifier=Modifier.align(Alignment.CenterHorizontally))
                        LegadoMiuixSlider(progress.toFloat(),{value->
                            if(closing==null&&maximum>0) {
                                val next=value.roundToInt().coerceIn(0,maximum)
                                if(next!=progress) { progress=next; callBack.skipToPage(next) }
                            }
                        },palette,valueRange=0f..maximum.toFloat())
                    } else Spacer(modifier.height(8.dp))
                }
                val previous:@Composable (Modifier)->Unit={modifier->LegadoMiuixActionButton(stringResource(R.string.previous_chapter),palette,{if(closing==null)ReadManga.moveToPrevChapter(true)},modifier,minWidth=0.dp,minHeight=48.dp,insidePadding=PaddingValues(horizontal=8.dp,vertical=10.dp))}
                val next:@Composable (Modifier)->Unit={modifier->LegadoMiuixActionButton(stringResource(R.string.next_chapter),palette,{if(closing==null)ReadManga.moveToNextChapter(true)},modifier,minWidth=0.dp,minHeight=48.dp,insidePadding=PaddingValues(horizontal=8.dp,vertical=10.dp))}
                if(narrow) {
                    slider(Modifier.fillMaxWidth())
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){previous(Modifier.weight(1f));next(Modifier.weight(1f))}
                } else Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){previous(Modifier);slider(Modifier.weight(1f));next(Modifier)}
            }
        }
    }
    interface CallBack {
        fun onMangaHeaderAction(id: Int)
        fun openBookInfoActivity()
        fun openMangaConfig()
        fun upSystemUiVisibility(menuIsVisible: Boolean)
        fun skipToPage(index: Int)
    }

}

internal fun clampMangaMenuPage(value:Int,count:Int):Int=if(count<=0)0 else value.coerceIn(0,count-1)
