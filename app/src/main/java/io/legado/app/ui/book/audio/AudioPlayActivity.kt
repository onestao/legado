package io.legado.app.ui.book.audio

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.viewbinding.ViewBinding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.toArgb
import com.dirror.lyricviewx.LyricViewX
import io.legado.app.help.CoverDisplayResolver
import io.legado.app.ui.book.read.PlayerCoverIdentity
import io.legado.app.ui.book.read.ReadAloudChapterBrowseRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.removeType
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.AudioPlay
import io.legado.app.model.inheritNotShelfStateFrom
import io.legado.app.model.resolveStoredBookshelfState
import io.legado.app.service.AudioPlayService
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.ShelfExitRequestGate
import io.legado.app.ui.book.changesource.ChangeBookSourceDialog
import io.legado.app.ui.book.cache.CacheManageViewModel
import io.legado.app.ui.book.source.edit.BookSourceEditActivity
import io.legado.app.ui.book.toc.TocActivityResult
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.utils.StartActivityContract
import io.legado.app.utils.observeEvent
import io.legado.app.utils.observeEventSticky
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.legado.app.ui.book.audio.config.AudioSkipCredits
import com.dirror.lyricviewx.OnPlayClickListener
import io.legado.app.model.SourceCallBack

/**
 * 音频播放
 */
@SuppressLint("ObsoleteSdkInt")
class AudioPlayActivity :
    VMBaseActivity<ViewBinding, AudioPlayViewModel>(imageBg = false),
    ChangeBookSourceDialog.CallBack,
    AudioPlay.CallBack {

    private val composeRoot by lazy {
        ComposeView(this).apply {
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }
    override val binding: ViewBinding by lazy { object : ViewBinding { override fun getRoot(): View = composeRoot } }
    override val viewModel by viewModels<AudioPlayViewModel>()
    private val cacheViewModel by viewModels<CacheManageViewModel>()
    private var playerState by mutableStateOf(AudioPlayerUiState())
    private val clock = mutableStateOf(AudioPlayerClock())
    private var lyricView: LyricViewX? = null
    private var loadedLyric: String? = null
    private var oldLyric: String? = null
    private val shelfExitRequestGate = ShelfExitRequestGate()

    private val tocActivityResult = registerForActivityResult(TocActivityResult()) {
        it?.let {
            if (it[0] != AudioPlay.book?.durChapterIndex
                || it[1] == 0
            ) {
                AudioPlay.skipTo(it[0] as Int)
            }
        }
    }
    private val sourceEditResult =
        registerForActivityResult(StartActivityContract(BookSourceEditActivity::class.java)) {
            if (it.resultCode == RESULT_OK) {
                viewModel.upSource()
            }
        }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        AudioPlay.register(this)
        viewModel.titleData.observe(this) {
            refreshIdentity()
            val lyric = AudioPlay.durChapter?.getVariable("lyric")?.takeIf { it.isNotBlank() }
            upLyric(lyric ?: AudioPlay.durLyric)
        }
        viewModel.coverData.observe(this) { refreshIdentity() }
        viewModel.customBtnListData.observe(this) { refreshIdentity() }
        composeRoot.setContent {
            LegadoComposeTheme {
                AudioPlayerScreen(playerState,clock,::finish,::playButtonFromScreen,AudioPlay::stop,AudioPlay::prev,AudioPlay::next,
                    onSeek=::seekFromScreen,onMode=AudioPlay::changePlayMode,modeLabel=getPlayModeTitle(playerState.mode),
                    menuActions=::menuActions,onTimer=AudioPlay::setTimer,onSpeed=AudioPlay::setSpeed,
                    onCache=::startCacheRange,onFullCatalog={AudioPlay.book?.let{tocActivityResult.launch(it.bookUrl)}},
                    onChapter=::selectCatalogRow,lyricContent={ modifier, colors ->
                        AndroidView(factory={
                            (layoutInflater.inflate(R.layout.audio_player_lyric_view,null) as LyricViewX).also { lyric ->
                                lyricView=lyric
                                loadedLyric=null
                                lyric.setNormalTextSize(16f * resources.displayMetrics.scaledDensity)
                                lyric.setCurrentTextSize(18f * resources.displayMetrics.scaledDensity)
                                lyric.setDraggable(true,object:OnPlayClickListener {
                                    override fun onPlayClick(time:Long):Boolean {
                                        AudioPlay.adjustProgress(time.coerceIn(0,Int.MAX_VALUE.toLong()).toInt())
                                        playButton(false)
                                        return true
                                    }
                                })
                            }
                        },modifier=modifier,update={ lyric ->
                            lyric.setTimelineTextColor(colors.accent.toArgb())
                            if(loadedLyric!=oldLyric && !oldLyric.isNullOrBlank()) {
                                lyric.loadLyric(oldLyric.orEmpty())
                                loadedLyric=oldLyric
                                lyric.updateTime(AudioPlay.durChapterPos.toLong(),false)
                            }
                        },onRelease={released->if(lyricView===released){lyricView=null;loadedLyric=null}})
                    })
            }
        }
        viewModel.initData(intent) { playerState=playerState.copy(ready=AudioPlay.book!=null);refreshIdentity() }
    }

    private fun refreshIdentity() {
        val book=AudioPlay.book ?: return
        val chapter=AudioPlay.durChapter
        val cover=CoverDisplayResolver.resolve(book)
        val previous=playerState.identity
        playerState=playerState.copy(bookUrl=book.bookUrl,title=book.name,
            chapterTitle=chapter?.title.orEmpty(),chapterIndex=AudioPlay.durChapterIndex,chapterUrl=chapter?.url.orEmpty(),
            realChapterCount=AudioPlay.chapterSize,simulatedCount=AudioPlay.simulatedChapterSize,
            cover=PlayerCoverIdentity(cover.name.orEmpty(),cover.author.orEmpty(),cover.path,cover.sourceOrigin,cover.forcePath,cover.allowNameOverlay),
            mode=AudioPlay.playMode,status=AudioPlay.status,serviceRunning=AudioPlayService.isRun,
            speed=AudioPlayService.playSpeed,timerMinute=AudioPlayService.timeMinute.coerceAtLeast(0),
            cacheTotal=(book.totalChapterNum.takeIf{it>0} ?: AudioPlay.simulatedChapterSize).coerceAtLeast(0))
        if(previous!=playerState.identity) clock.value=AudioPlayerClock(AudioPlay.durChapterPos,AudioPlay.durAudioSize,0)
    }

    private fun playButtonFromScreen()=playButton()

    private fun seekFromScreen(identity: Triple<String,Int,String>, position: Int) {
        if(identity==playerState.identity && AudioPlay.book?.bookUrl==identity.first &&
            AudioPlay.durChapterIndex==identity.second && AudioPlay.durChapter?.url==identity.third && clock.value.durationMs>0) {
            AudioPlay.adjustProgress(position.coerceIn(0,clock.value.durationMs))
        }
    }

    private fun selectCatalogRow(row: ReadAloudChapterBrowseRow) {
        lifecycleScope.launch {
            val actual=withContext(IO){appDb.bookChapterDao.getChapter(row.bookUrl,row.index)}
            if(AudioPlay.book?.bookUrl==row.bookUrl && row.index in 0 until AudioPlay.simulatedChapterSize &&
                actual!=null && !actual.isVolume && actual.url==row.chapterUrl) AudioPlay.skipTo(row.index)
        }
    }

    private fun menuActions():List<AppManagementMenuAction> = buildList {
        fun addAction(id:Int,label:Int,enabled:Boolean=true,checked:Boolean=false) {
            add(AppManagementMenuAction(getString(label),checked=checked,enabled=enabled){ dispatchMenu(id) })
        }
        if(AudioPlay.bookSource?.customButton==true)addAction(R.id.menu_custom_btn,R.string.custom_button)
        addAction(R.id.menu_change_source,R.string.change_origin,AudioPlay.book!=null)
        if(!AudioPlay.bookSource?.loginUrl.isNullOrBlank())addAction(R.id.menu_login,R.string.login)
        addAction(R.id.menu_copy_audio_url,R.string.copy_play_url,AudioPlay.book!=null)
        add(AppManagementMenuAction(getPlayModeTitle(playerState.mode),enabled=playerState.ready){dispatchMenu(R.id.menu_play_mode)})
        addAction(R.id.menu_edit_source,R.string.edit_book_source,AudioPlay.bookSource!=null)
        addAction(R.id.menu_wake_lock,R.string.audio_play_wake_lock,checked=AppConfig.audioPlayUseWakeLock)
        addAction(R.id.menu_skip_credits,R.string.skip_book_credits,AudioPlay.book!=null)
        addAction(R.id.menu_log,R.string.log)
        add(AppManagementMenuAction(getString(R.string.stop),danger=true){AudioPlay.stop()})
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean =
        dispatchMenu(item.itemId) || super.onCompatOptionsItemSelected(item)

    private fun dispatchMenu(id:Int):Boolean {
        when (id) {
            R.id.menu_custom_btn -> {
                AudioPlay.bookSource?.let {source ->
                    AudioPlay.book?.let { book ->
                        SourceCallBack.callBackBtn(
                            this,
                            SourceCallBack.CLICK_CUSTOM_BUTTON,
                            source,
                            book,
                            AudioPlay.durChapter,
                            BookType.audio
                        )
                    }
                }
            }
            R.id.menu_change_source -> AudioPlay.book?.let {
                showDialogFragment(ChangeBookSourceDialog(it.name, it.author))
            }

            R.id.menu_login -> AudioPlay.bookSource?.let {
                startActivity<SourceLoginActivity> {
                    putExtra("bookType", BookType.audio)
                }
            }

            R.id.menu_wake_lock -> AppConfig.audioPlayUseWakeLock = !AppConfig.audioPlayUseWakeLock
            R.id.menu_copy_audio_url -> {
                AudioPlay.book?.let {
                    val url = AudioPlayService.url
                    SourceCallBack.callBackBtn(
                        this,
                        SourceCallBack.CLICK_COPY_PLAY_URL,
                        AudioPlay.bookSource,
                        it,
                        AudioPlay.durChapter,
                        BookType.audio,
                        url
                    ) {
                        sendToClip(url)
                    }
                }
            }
            R.id.menu_play_mode -> AudioPlay.changePlayMode()
            R.id.menu_edit_source -> AudioPlay.bookSource?.let {
                sourceEditResult.launch {
                    putExtra("sourceUrl", it.bookSourceUrl)
                }
            }

            /* 跳过片头片尾设定按钮 */
            R.id.menu_skip_credits -> AudioPlay.book?.let {
                showDialogFragment(AudioSkipCredits.newInstance(it))
            }

            R.id.menu_log -> showDialogFragment<AppLogDialog>()
            else -> return false
        }
        return true
    }

    private fun startCacheRange(bookUrl:String,range:IntRange) {
        val book=AudioPlay.book?.takeIf { it.bookUrl==bookUrl } ?: return
        val total=book.totalChapterNum.takeIf{it>0} ?: AudioPlay.simulatedChapterSize
        if(range.isEmpty() || range.first<0 || range.last>=total) return
        lifecycleScope.launch {
            val chapters=withContext(IO){appDb.bookChapterDao.getChapterList(book.bookUrl,range.first,range.last)}
            if(AudioPlay.book?.bookUrl!=bookUrl)return@launch
            if(chapters.isEmpty()){toastOnUi(R.string.chapter_list_empty);return@launch}
            kotlin.runCatching {cacheViewModel.cacheAudioChapters(book,chapters)}.onSuccess {count->
                if(count>0)toastOnUi(getString(R.string.cache_manage_audio_cache_started,count))
                else toastOnUi(R.string.cache_manage_batch_empty)
            }.onFailure {toastOnUi(getString(R.string.cache_manage_cache_failed,it.localizedMessage))}
        }
    }

    private fun getPlayModeTitle(mode: AudioPlay.PlayMode): String {
        return when (mode) {
            AudioPlay.PlayMode.LIST_END_STOP -> getString(R.string.play_mode) + "：" + getString(R.string.audio_player_mode_list_stop)
            AudioPlay.PlayMode.SINGLE_LOOP -> getString(R.string.play_mode) + "：" + getString(R.string.audio_player_mode_single)
            AudioPlay.PlayMode.RANDOM -> getString(R.string.play_mode) + "：" + getString(R.string.audio_player_mode_random)
            AudioPlay.PlayMode.LIST_LOOP -> getString(R.string.play_mode) + "：" + getString(R.string.audio_player_mode_list_loop)
        }
    }

    override fun upLyric(lyric:String?) {
        runOnUiThread {
            oldLyric=lyric
            playerState=playerState.copy(lyric=lyric)
            val view=lyricView
            if(view!=null && !lyric.isNullOrBlank() && loadedLyric!=lyric) {
                view.loadLyric(lyric)
                loadedLyric=lyric
                view.updateTime(AudioPlay.durChapterPos.toLong(),false)
            }
        }
    }

    override fun upLyricP(position:Int) {
        runOnUiThread { lyricView?.updateTime(position.toLong(),false) }
    }

    private fun playButton(noLyr: Boolean = true) {
        val status = AudioPlay.status
        when (status) {
            Status.PLAY if noLyr -> {
                AudioPlay.pause(this)
            }
            Status.PAUSE -> {
                AudioPlay.resume(this)
            }
            else -> {
                AudioPlay.loadOrUpPlayUrl()
            }
        }
    }

    override val oldBook: Book?
        get() = AudioPlay.book

    override fun changeTo(source: BookSource, book: Book, toc: List<BookChapter>) {
        if (book.isAudio) {
            viewModel.changeTo(source, book, toc)
        } else {
            AudioPlay.stop()
            lifecycleScope.launch {
                withContext(IO) {
                    val oldBook = AudioPlay.book
                    oldBook?.migrateTo(book, toc)
                    book.inheritNotShelfStateFrom(oldBook)
                    book.removeType(BookType.updateError)
                    oldBook?.delete()
                    appDb.bookDao.insert(book)
                }
                startActivityForBook(book) {
                    putExtra("inBookshelf", resolveStoredBookshelfState(book))
                }
                super.finish()
            }
        }
    }

    override fun finish() {
        if (isFinishing) return
        val book = AudioPlay.book ?: return super.finish()
        if (AudioPlay.inBookshelf) {
            callBackBookEnd()
            return super.finish()
        }
        if (!shelfExitRequestGate.tryBegin()) return
        if (!AppConfig.showAddToShelfAlert) {
            callBackBookEnd()
            viewModel.removeFromBookshelf { super.finish() }
        } else {
            val dialog = alert(title = getString(R.string.add_to_bookshelf)) {
                setMessage(getString(R.string.check_add_bookshelf, book.name))
                okButton {
                    AudioPlay.book?.removeType(BookType.notShelf)
                    AudioPlay.book?.save()
                    SourceCallBack.callBackBook(SourceCallBack.ADD_BOOK_SHELF, AudioPlay.bookSource, AudioPlay.book)
                    AudioPlay.inBookshelf = true
                    setResult(RESULT_OK)
                    callBackBookEnd()
                    super.finish()
                }
                noButton {
                    callBackBookEnd()
                    viewModel.removeFromBookshelf { super.finish() }
                }
            }
            dialog.setOnCancelListener { shelfExitRequestGate.cancel() }
        }
    }

    private fun callBackBookEnd() {
        SourceCallBack.callBackBook(SourceCallBack.END_READ, AudioPlay.bookSource, AudioPlay.book, AudioPlay.durChapter)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (AudioPlay.status != Status.PLAY) {
            AudioPlay.stop()
        }
        AudioPlay.unregister(this)
    }

    override fun observeLiveBus() {
        observeEvent<Boolean>(EventBus.MEDIA_BUTTON) { if(it)playButton() }
        observeEventSticky<AudioPlay.PlayMode>(EventBus.PLAY_MODE_CHANGED) {playerState=playerState.copy(mode=it)}
        observeEventSticky<Int>(EventBus.AUDIO_STATE) {
            AudioPlay.status=it
            playerState=playerState.copy(status=it,serviceRunning=AudioPlayService.isRun)
        }
        observeEventSticky<String>(EventBus.AUDIO_SUB_TITLE) {
            refreshIdentity()
            playerState=playerState.copy(chapterTitle=it)
        }
        observeEventSticky<Int>(EventBus.AUDIO_SIZE) {clock.value=clock.value.copy(durationMs=it)}
        observeEventSticky<Int>(EventBus.AUDIO_PROGRESS) {clock.value=clock.value.copy(positionMs=it)}
        observeEventSticky<Int>(EventBus.AUDIO_BUFFER_PROGRESS) {clock.value=clock.value.copy(bufferMs=it)}
        observeEventSticky<Float>(EventBus.AUDIO_SPEED) {playerState=playerState.copy(speed=it,serviceRunning=AudioPlayService.isRun)}
        observeEventSticky<Int>(EventBus.AUDIO_DS) {playerState=playerState.copy(timerMinute=it.coerceAtLeast(0))}
        observeEvent<String>(EventBus.SOURCE_CHANGED) {refreshIdentity()}
    }

    override fun upLoading(loading:Boolean) {
        runOnUiThread {playerState=playerState.copy(busy=loading)}
    }
}
