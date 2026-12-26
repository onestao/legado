package io.legado.app.ui.book.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.legado.app.R
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.help.config.AppConfig
import io.legado.app.model.AudioPlay
import io.legado.app.ui.book.read.*
import io.legado.app.ui.book.read.config.CompactRateSlider
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.book.read.config.PlayerControlPopupDialog
import io.legado.app.ui.book.read.config.PlayerControlPopupFrame
import io.legado.app.ui.widget.compose.LegadoBackdropLayer
import io.legado.app.ui.widget.compose.safeBackdropTint
import io.legado.app.ui.widget.compose.legadoBackdropInteraction
import io.legado.app.ui.widget.compose.legadoBackdropSource
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.utils.toDurationTime
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

/** Audio-specific projection, never the TTS player state. */
internal data class AudioPlayerUiState(
    val bookUrl: String = "", val title: String = "", val chapterTitle: String = "",
    val chapterIndex: Int = 0, val chapterUrl: String = "", val realChapterCount: Int = 0,
    val simulatedCount: Int = 0, val cover: PlayerCoverIdentity = PlayerCoverIdentity("", "", null, null, false, null),
    val status: Int = Status.STOP, val busy: Boolean = false, val ready: Boolean = false,
    val mode: AudioPlay.PlayMode = AudioPlay.PlayMode.LIST_END_STOP, val speed: Float = 1f,
    val timerMinute: Int = 0, val serviceRunning: Boolean = false, val lyric: String? = null,
    val cacheTotal: Int = 0
) {
    val identity get() = Triple(bookUrl, chapterIndex, chapterUrl)
}

internal data class AudioPlayerClock(val positionMs: Int = 0, val durationMs: Int = 0, val bufferMs: Int = 0)
private enum class AudioSheet { TIMER, SPEED, CATALOG, CACHE }

@Composable
internal fun AudioPlayerScreen(state: AudioPlayerUiState, clock: State<AudioPlayerClock>,
    onBack: () -> Unit, onPlayPause: () -> Unit, onStop: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit,
    onSeek: (Triple<String,Int,String>, Int) -> Unit, onMode: () -> Unit, modeLabel: String,
    menuActions: () -> List<AppManagementMenuAction>, onTimer: (Int) -> Unit, onSpeed: (Float) -> Unit,
    onCache: (String,IntRange) -> Unit, onFullCatalog: () -> Unit, onChapter: (ReadAloudChapterBrowseRow) -> Unit,
    lyricContent: @Composable (Modifier, PlayerColors) -> Unit,
    catalogPageLoader: suspend (ReadAloudChapterPageRequest) -> List<ReadAloudChapterBrowseRow> = ::loadAudioCatalogPage) {
    val context = LocalContext.current
    val palette = rememberAppManagementPalette()
    val colors = rememberPlayerColors(ReaderSheetStyle.resolve(context))
    var foreground by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { foreground = true; onPauseOrDispose { foreground = false } }
    var sheet by remember(state.bookUrl) { mutableStateOf<AudioSheet?>(null) }
    var openToken by remember(state.bookUrl) { mutableIntStateOf(0) }
    fun open(target: AudioSheet) { if(target==AudioSheet.CATALOG)openToken++; sheet=target }
    val dismiss = { sheet = null }
    // A valid current episode admits the original media transport commands in
    // every mode, including first/last/single-item boundaries. The model alone
    // decides whether that command stops, repeats, shuffles, or wraps.
    val transportReady = audioTransportAvailable(state.ready,state.bookUrl,state.chapterUrl,
        state.chapterIndex,state.realChapterCount,state.simulatedCount)
    val latestTransportReady by rememberUpdatedState(transportReady)
    val latestTransportIdentity by rememberUpdatedState(state.identity)
    fun transport(action: () -> Unit) {
        if (latestTransportReady && latestTransportIdentity == state.identity) action()
    }

    val backdropOwner = when {
        !foreground -> PlayerBackdropOwner.NONE
        sheet != null -> PlayerBackdropOwner.MODAL
        else -> PlayerBackdropOwner.DOCK
    }
    val playerBackdrop = rememberPlayerBackdrop(backdropOwner)
    val dockBackdrop = playerBackdrop.takeIf { backdropOwner == PlayerBackdropOwner.DOCK }
    val modalBackdrop = playerBackdrop.takeIf { backdropOwner == PlayerBackdropOwner.MODAL }
    var coverContentVersion by remember(state.cover) { mutableIntStateOf(0) }
    val coverVersion = listOf(state.cover, colors, coverContentVersion)
    val fluidMoving = readerMotionEnabled(context, foreground && state.status == Status.PLAY)
    val dockGeometry=remember{PlayerDockGeometry()}
    val exposedRegion=dockGeometry.region.takeIf{dockBackdrop!=null}
    Box(Modifier.fillMaxSize()) {
        SharedPlayerAtmosphere(PlayerAtmosphereInput(state.cover.path,state.cover.sourceOrigin,state.cover.forcePath,
            foreground,state.status==Status.PLAY),colors,animateFluid=true,
            modifier=Modifier.playerBackdropOwner(backdropOwner).legadoBackdropSource(playerBackdrop,
                sourceVersion=listOf(coverVersion,exposedRegion),animated=fluidMoving),
            onCoverChanged={coverContentVersion++},dockGeometry=dockGeometry,exposedRegion=exposedRegion)
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val short = maxHeight < 560.dp
            val landscape = maxWidth > maxHeight
            val coverWidth = if(landscape) minOf(150.dp,maxHeight*.35f) else if(short) 104.dp else 174.dp
            val dockUnderlap = playerDockUnderlapHeight(landscape, short, AppConfig.isEInkMode, !state.lyric.isNullOrBlank())
            val stripSolid = colors.panelStrong.copy(alpha = 1f)
            val stripLive = remember(colors, exposedRegion != null, dockBackdrop) {
                if (dockBackdrop == null) stripSolid else (
                    safeBackdropTint(stripSolid, listOf(colors.primaryText, colors.secondaryText), .44f,
                        listOf(colors.accent), playerAtmosphereSourceBounds(colors, exposedDock = exposedRegion != null))
                        ?: stripSolid).compositeOver(colors.background)
            }
            Column(Modifier.fillMaxSize().then(if(sheet!=null) Modifier.semantics { hideFromAccessibility() } else Modifier), horizontalAlignment=Alignment.CenterHorizontally) {
                SharedPlayerHeaderFrame(Modifier.testTag("audio-player-top-bar")) {
                    AppChromeIconAction(R.drawable.ic_arrow_back,stringResource(R.string.back),colors.primaryText,onBack)
                    Text(state.title, color=colors.primaryText, fontSize=18.sp, fontWeight=FontWeight.SemiBold,
                        maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    AppChromeIconAction(state.mode.iconRes,modeLabel,colors.primaryText,onMode,
                        modifier=Modifier.testTag("audio-player-mode"),enabled=state.ready)
                    AppChromeOverflow(menuActions,palette,tint=colors.primaryText,modifier=Modifier.testTag("audio-player-more"))
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal=12.dp)
                    .playerDockUnderlapBody(dockUnderlap),contentAlignment=Alignment.Center) {
                    if(landscape) Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        SharedPlayerFrontCover(state.cover,coverWidth, Modifier.clip(RoundedCornerShape(12.dp)),1f,"audio-cover-front")
                        Column(Modifier.weight(1f).fillMaxHeight(),verticalArrangement=Arrangement.Center) {
                            Text(state.chapterTitle,color=colors.primaryText,fontSize=17.sp,fontWeight=FontWeight.SemiBold,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                            if(!state.lyric.isNullOrBlank()) lyricContent(Modifier.weight(1f).fillMaxWidth(),colors)
                        }
                    } else if(!state.lyric.isNullOrBlank()) {
                        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
                            SharedPlayerFrontCover(state.cover, minOf(coverWidth,104.dp), Modifier.clip(RoundedCornerShape(12.dp)),1f,"audio-cover-front")
                            Text(state.chapterTitle,color=colors.primaryText,fontSize=16.sp,modifier=Modifier.padding(4.dp),maxLines=2)
                            lyricContent(Modifier.weight(1f).fillMaxWidth(),colors)
                        }
                    } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        SharedPlayerFrontCover(state.cover,coverWidth, Modifier.clip(RoundedCornerShape(12.dp)),1f,"audio-cover-front")
                        Text(state.chapterTitle,color=colors.primaryText,fontSize=17.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
                    }
                }
                PlayerDockTransitionStrip(dockUnderlap, 12.dp, stripSolid, stripLive)
                Box(Modifier.fillMaxWidth().padding(start=12.dp,end=12.dp,
                    top=if(dockUnderlap>0.dp) 0.dp else 8.dp,bottom=8.dp)
                    .testTag("audio-control-dock").legadoBackdropInteraction(dockBackdrop).then(dockGeometry.dockModifier())) {
                    LegadoBackdropLayer(Modifier.matchParentSize().smoothPlayerBackdropAcquisition(
                        dockBackdrop, RoundedCornerShape(24.dp), colors.panelStrong), dockBackdrop, RoundedCornerShape(24.dp),
                        colors.panelStrong, foregrounds=listOf(colors.primaryText,colors.secondaryText),
                        controlForegrounds=listOf(colors.accent),
                        sourceBackgrounds=remember(colors,exposedRegion!=null) { playerAtmosphereSourceBounds(colors,exposedDock=exposedRegion!=null) })
                    Column(Modifier.padding(horizontal=12.dp,vertical=4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        AudioMediaSeek(state.identity,clock,colors,transportReady,onSeek)
                        SharedPlayerTransportRow(state.status==Status.PLAY,state.busy,short,colors,
                            onPlayPause={transport(onPlayPause)},onPreviousChapter={transport(onPrevious)},
                            onNextChapter={transport(onNext)},previousEnabled=transportReady,playEnabled=transportReady,
                            nextEnabled=transportReady,onStopLongPress={transport(onStop)},tagPrefix="audio",opticalBackdrop=dockBackdrop,exposedDock=exposedRegion!=null)
                        SharedPlayerFeatureRow(listOf(
                            PlayerFeatureAction("audio-feature-timer",R.drawable.ic_time_add_24dp,
                                if(state.timerMinute>0)stringResource(R.string.timer_m,state.timerMinute) else stringResource(R.string.set_timer),
                                sheet==AudioSheet.TIMER,enabled=state.ready){open(AudioSheet.TIMER)},
                            PlayerFeatureAction("audio-feature-speed",R.drawable.ic_speed_control,
                                if(state.speed==1f)stringResource(R.string.speed_control) else "%.1f×".format(java.util.Locale.ROOT,state.speed),
                                sheet==AudioSheet.SPEED,enabled=state.ready){open(AudioSheet.SPEED)},
                            PlayerFeatureAction("audio-feature-cache",R.drawable.ic_download,stringResource(R.string.offline_cache),
                                sheet==AudioSheet.CACHE,enabled=state.ready && state.cacheTotal>0){open(AudioSheet.CACHE)},
                            PlayerFeatureAction("audio-feature-catalog",R.drawable.ic_toc,stringResource(R.string.chapter_list),
                                sheet==AudioSheet.CATALOG,enabled=state.ready){open(AudioSheet.CATALOG)}
                        ),colors,"audio-features-strip")
                    }
                }
            }
            when(sheet) {
                AudioSheet.TIMER,AudioSheet.SPEED -> AudioPlayerRateSheet(sheet==AudioSheet.TIMER,state,onTimer,onSpeed,dismiss,modalBackdrop)
                AudioSheet.CATALOG -> PlayerControlPopupDialog(dismiss,inlineHost=true,inlineBackdrop=modalBackdrop,modalLabel=stringResource(R.string.chapter_list),dismissLabel=stringResource(R.string.back)) { window,backdrop ->
                    PlayerControlPopupFrame(window,stringResource(R.string.chapter_list),"",dismiss,backdrop,stringResource(R.string.back),R.drawable.ic_arrow_back, smoothAcquisition = true) { style ->
                        // Catalog text shares the popup's contrast-verified
                        // material palette; one outer material and one title.
                        val catalogColors = colors.copy(panel=style.fieldSurface, panelStrong=style.surface.copy(alpha=1f),
                            primaryText=style.primaryText, secondaryText=style.secondaryText, subtleText=style.secondaryText,
                            accent=style.accent, accentText=style.onAccent)
                        ReadAloudChapterBrowseSheet(bookUrl=state.bookUrl,
                            chapterCount=minOf(state.realChapterCount,state.simulatedCount),currentIndex=state.chapterIndex,
                            currentTitle=state.chapterTitle,visible=true,openToken=openToken,colors=catalogColors,
                            onOpenChapterList={dismiss();onFullCatalog()},onChapterSelect={_,_->},
                            loadPage=catalogPageLoader,onChapterRowSelect={row->dismiss();onChapter(row)},
                            embeddedPopup=true)
                    }
                }
                AudioSheet.CACHE -> AudioPlayerCacheRangeSheet(state,dismiss,onCache,modalBackdrop)
                null -> Unit
            }
        }
    }
}

private suspend fun loadAudioCatalogPage(request: ReadAloudChapterPageRequest): List<ReadAloudChapterBrowseRow> =
    withContext(IO) {
        appDb.bookChapterDao.getChapterList(request.bookUrl,request.range.first,request.range.last)
            .map { ReadAloudChapterBrowseRow(it.bookUrl,it.index,it.title,it.isVolume,it.url) }
    }

@Composable
private fun AudioMediaSeek(identity: Triple<String,Int,String>, clock: State<AudioPlayerClock>, colors: PlayerColors,
    ready: Boolean, onSeek: (Triple<String,Int,String>,Int)->Unit) {
    val value=clock.value
    val duration=value.durationMs
    val actual=if(duration>0)value.positionMs.coerceIn(0,duration) else 0
    var draft by remember(identity) { mutableStateOf<Int?>(null) }
    val latestIdentity by rememberUpdatedState(identity)
    val active=ready && identity.first.isNotBlank() && duration>0
    val progress=(if(duration>0)(draft?:actual).toFloat()/duration else 0f).coerceIn(0f,1f)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(if(active)(draft?:actual).toDurationTime() else "–:–",color=colors.secondaryText,fontSize=12.sp)
        Text(if(duration>0)duration.toDurationTime() else "–:–",color=colors.secondaryText,fontSize=12.sp)
    }
    val style=rememberAppDialogStyle()
    CompactRateSlider(progress,{ fraction->
        if(active && latestIdentity==identity) draft=audioSeekMillis(fraction,duration)
    },{ val selected=draft;draft=null
        if(selected!=null && active && latestIdentity==identity && selected!=actual)onSeek(identity,selected)
    },style,0f..1f,0,enabled=active,modifier=Modifier.testTag("audio-progress").semantics {
        setProgress { requested ->
            val seek=audioSeekMillis(requested,duration)
            if(!active || latestIdentity!=identity || !requested.isFinite() || seek==actual) false
            else {draft=null;onSeek(identity,seek);true}
        }
    },
        label=stringResource(R.string.audio_play),valueLabel=if(active)(draft?:actual).toDurationTime() else "–:–")
    // Thin, separately marked actual buffer progress; no second seek surface.
    if(duration>0) Box(Modifier.fillMaxWidth().height(2.dp).background(colors.panelBorder)
        .semantics { contentDescription=contextBufferLabel(value.bufferMs.coerceIn(0,duration),duration) }) {
        Box(Modifier.fillMaxWidth((value.bufferMs.toFloat()/duration).coerceIn(0f,1f)).fillMaxHeight()
            .background(colors.accent.copy(alpha=.45f)))
    }
}

private fun contextBufferLabel(buffer: Int, duration: Int) = "${buffer.toDurationTime()} / ${duration.toDurationTime()}"
