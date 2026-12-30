package io.legado.app.ui.book.read

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.app.ActivityManager
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import io.legado.app.ui.widget.compose.AppChromeSpacing
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Slider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import io.legado.app.ui.widget.compose.BookCoverImage
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.legadoBackdropSources
import io.legado.app.ui.widget.compose.LegadoBackdropLayer
import io.legado.app.ui.widget.compose.legadoBackdropInteraction
import io.legado.app.ui.widget.compose.safeBackdropTint
import io.legado.app.ui.widget.compose.useMiuixChrome
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.SliderDefaults as MiuixSliderDefaults
import androidx.lifecycle.LifecycleOwner
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudUsageRecord
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.ai.AiReadAloudBgmService
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiReadAloudRolePreviewSegment
import io.legado.app.help.ai.AiReadAloudRoleState
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.character.CharacterVoicePresentation
import io.legado.app.help.character.localCharacterVoicePresentations
import io.legado.app.ui.book.character.BookCharacterCardActivity
import io.legado.app.ui.book.character.BookCharacterManageActivity
import io.legado.app.help.CoverDisplayResolver
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.ReadAloudSpeakerLoudnessManager
import io.legado.app.help.readaloud.ReadAloudSpeechPlanItem
import io.legado.app.help.readaloud.ReadAloudSpeechPlanner
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.ReadAloudRoleIdentity
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSelection
import io.legado.app.help.readaloud.speech.SpeechSelectionScope
import io.legado.app.help.readaloud.speech.SpeechSelectionRequest
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeedCorrectionSource
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.help.glide.ImageLoader
import io.legado.app.model.BookCover
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.data.entities.Book
import io.legado.app.ui.widget.compose.AppPredictiveBackHandler
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.service.BaseReadAloudService
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassBlurStrength
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.snapshotFlow
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composeActionShape
import io.legado.app.lib.theme.composePanelShape
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.book.read.config.SpeakEngineDialog
import io.legado.app.ui.book.read.config.SpeechVoiceRoutePickerDialog
import io.legado.app.ui.book.read.config.TtsPluginManageDialogFragment
import io.legado.app.ui.book.read.config.VoiceSpeedCorrectionDialog
import io.legado.app.ui.book.read.config.GlobalSpeechRateDialog
import io.legado.app.ui.book.read.config.VoiceSpeedTarget
import io.legado.app.ui.book.read.config.routeMatchesGroup
import io.legado.app.ui.book.read.page.entities.ReadAloudCue
import io.legado.app.ui.book.read.page.entities.ReadAloudTextCleaner
import io.legado.app.ui.book.read.page.entities.TextParagraph
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.ui.book.read.page.entities.indexForChapterPosition
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.image.CoverImageView
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.startActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal fun isSameReidentifyContext(
    currentBookUrl: String?,
    currentChapterIndex: Int,
    currentChapterUrl: String,
    currentModelId: String,
    targetBookUrl: String,
    targetChapterIndex: Int,
    targetChapterUrl: String,
    targetModelId: String
): Boolean {
    return currentBookUrl == targetBookUrl &&
        currentChapterIndex == targetChapterIndex &&
        currentChapterUrl == targetChapterUrl &&
        currentModelId == targetModelId
}

class ReadAloudPlayerPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    interface CallBack {
        fun showMenuBar()
        fun openChapterList()
        fun onClickReadAloud()
        fun finish()
        fun openBookCharacters()
        fun onReadAloudPlayerVisibilityChanged(visible: Boolean)
    }

    enum class DisplayMode {
        Immersive,
        Scene,
        Text
    }

    enum class PanelPhase {
        Hidden,
        Collapsed,
        Opening,
        Expanded
    }

    data class ParagraphUi(
        val index: Int,
        val text: String,
        val current: Boolean,
        val key: String = index.toString(),
        val sequence: Int = index
    )

    data class TextCueUi(
        val index: Int,
        val text: String,
        val current: Boolean,
        val key: String,
        val sequence: Int,
        val chapterPosition: Int
    )

    data class SceneSegmentUi(
        val index: Int,
        val key: String,
        val text: String,
        val roleType: String,
        val characterId: Long,
        val characterName: String,
        val avatar: String,
        val emotionName: String,
        val leftSide: Boolean,
        val narrator: Boolean,
        val current: Boolean,
        val chapterPosition: Int
    )

    data class FocusTextUi(
        val key: String = "",
        val sequence: Int = 0,
        val text: String = ""
    )

    // Floating-window service still uses this independent legacy payload.
    data class ChapterPreviewUi(
        val index: Int,
        val title: String,
        val indexText: String,
        val current: Boolean,
        val volume: Boolean,
        val key: String
    )

    data class TtsEngineUi(
        val title: String,
        val subtitle: String,
        val value: String,
        val selected: Boolean,
        val key: String,
        val group: SpeechVoiceEngineGroup
    )

    data class CharacterPreviewUi(
        val id: Long,
        val name: String,
        val role: String,
        val summary: String,
        val key: String,
        val voice: CharacterVoicePresentation = CharacterVoicePresentation("跟随默认朗读", status = "未单独绑定", attention = true),
        val segmentCount: Int = 0,
        val characterBookKey: String = "",
        val entityUuid: String = ""
    )

    data class AudioInfoUi(
        val enabled: Boolean = false,
        val cacheKey: String = "",
        val status: String = "",
        val bgmCount: Int = 0,
        val soundEffectCount: Int = 0,
        val bgmNames: List<String> = emptyList(),
        val soundEffectNames: List<String> = emptyList(),
        val elapsedMillis: Long = 0L,
        val requestCount: Int = 0,
        val inputTokens: Int = 0,
        val cachedInputTokens: Int = 0,
        val outputTokens: Int = 0,
        val totalTokens: Int = 0,
        val error: String = "",
        val fingerprint: String = ""
    )

    data class PlayerUiState(
        val bookName: String = "",
        val author: String = "",
        val coverUrl: String? = null,
        val sourceOrigin: String? = null,
        val coverForcePath: Boolean = false,
        val coverAllowNameOverlay: Boolean? = null,
        val chapterTitle: String = "",
        val chapterIndexText: String = "",
        val playing: Boolean = false,
        val playbackPhase: String = ReadAloudPlaybackState.PHASE_STOPPED,
        val playbackBusy: Boolean = false,
        val serviceRunning: Boolean = false,
        val timerMinute: Int = 0,
        val progress: Float = 0f,
        val progressText: String = "0%",
        val paragraphText: String = "",
        val paragraphIndex: Int = 0,
        val paragraphCount: Int = 0,
        val chapterIndex: Int = 0,
        val chapterCount: Int = 0,
        val chapterPreview: List<ChapterPreviewUi> = emptyList(),
        val ttsEngines: List<TtsEngineUi> = emptyList(),
        val speechRoute: SpeechRoute = SpeechRoute(),
        val voiceBookUrl: String? = null,
        val hasBookVoiceOverride: Boolean = false,
        val globalSpeechRoute: SpeechRoute = SpeechRoute(),
        val voiceSelectionBusy: Boolean = false,
        val characterPreview: List<CharacterPreviewUi> = emptyList(),
        val characterChapterConfirmed: Boolean = false,
        val audioInfo: AudioInfoUi = AudioInfoUi(),
        val nearbyParagraphs: List<ParagraphUi> = emptyList(),
        val textCues: List<TextCueUi> = emptyList(),
        val sceneSegments: List<SceneSegmentUi> = emptyList(),
        val currentCueIndex: Int = 0,
        val chapterKey: String = "",
        val paragraphKey: String = "",
        val paragraphSequence: Int = 0,
        val focusText: FocusTextUi = FocusTextUi(),
        val speechRate: Int = AppConfig.ttsSpeechRatePercent,
        val followSystemSpeechRate: Boolean = AppConfig.ttsFlowSys,
        val mode: DisplayMode = DisplayMode.Immersive,
        val foregroundActive: Boolean = true,
        val expanded: Boolean = false,
        val opening: Boolean = false,
        val panelPhase: PanelPhase = PanelPhase.Hidden,
        val readMenuVisible: Boolean = false,
        val readMenuAvoidBounds: RectF? = null,
        val openToken: Int = 0,
        val roleStatusText: String = "",
        val roleStatusRunning: Boolean = false,
        val roleStatusError: Boolean = false,
        val roleStatusVisible: Boolean = false,
        val roleDetailVisible: Boolean = false,
        val roleBlockingCurrentContent: Boolean = false,
        val roleBlockingText: String = "",
        val roleState: AiReadAloudRoleState? = null,
        val multiRoleEnabled: Boolean = AppConfig.aiReadAloudRoleEnabled,
        val speakerLoudnessEnabled: Boolean = AppConfig.readAloudSpeakerLoudnessEnabled,
        val speakerLoudnessGainPercent: Int = 100,
        val speakerLoudnessLearned: Boolean = false,
        val speakerLoudnessLearnedCount: Int = 0,
        val actualRoute: SpeechRoute = SpeechRoute(),
        val actualRouteFallback: Boolean = false,
        val actualEngineName: String = "系统默认",
        val actualSpeakerName: String = "",
        val actualPluginBaseSpeed: Float = 1.0f,
        val voiceSpeedCorrection: Float = 1.00f,
        val voiceSpeedSource: SpeedCorrectionSource = SpeedCorrectionSource.INHERITED_NONE,
        val voiceSpeedFollowSystemBlocked: Boolean = false,
        val roleSheetOwner: PlayerRoleSheetOwner? = null,
        val roleSheetOccurrences: List<ReadAloudRoleIdentity> = emptyList(),
        val roleSpeakingReceipt: ReadAloudRoleCueReceipt? = null
    )

    private var callBack: CallBack? = null
    private var dismissedForCurrentRun = false
    private var foregroundActive = true
    private var lastChapterStart = 0
    private var roleStatusText = ""
    private var roleStatusRunning = false
    private var roleStatusError = false
    private var roleStatusUntil = 0L
    private var roleState: AiReadAloudRoleState? = null
    private var roleDetailCollapsed = false
    private var roleDetailClosed = false
    private var roleDetailKey = ""
    private var playbackPhase = ReadAloudPlaybackState.PHASE_STOPPED
    private var playbackMessage = ""
    private var playbackActualPlaying: Boolean? = null
    private var playbackBuffering = false
    private var playbackCueIndex = -1
    private var playbackChapterIndex = -1
    private var playbackChapterUrl = ""
    private var playbackCueCount = 0
    private var playbackCueChapterPosition = -1
    private var playbackCueKey = ""
    private var playbackCueText = ""
    private var playbackPlanKey = ""
    private var playbackBookUrl = ""
    private var playbackSessionId = 0L
    private var playbackActualRouteJson = ""
    private var playbackActualRouteFallback = false
    private var reidentifyJob: kotlinx.coroutines.Job? = null
    private var reidentifyRunning = false
    private var reidentifyScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )
    private var expanded = false
    private var opening = false
    private var panelPhase = PanelPhase.Hidden
    private var readMenuVisible = false
    private var readMenuAvoidBounds: RectF? = null
    private var openToken = 0
    private val panelRequestEpoch = ReaderPresentationEpoch()
    private val capsuleBounds = RectF()
    private val quickPopoverBounds = RectF()
    private var quickPopoverVisible by mutableStateOf(false)
    private var capsuleFolded by mutableStateOf(false)
    private var capsuleAutoFold by mutableStateOf(AppConfig.readAloudCapsuleAutoFold)
    private var capsuleInteractionVersion by mutableIntStateOf(0)
    private var swallowingDismissGesture = false
    private var capsulePosition by mutableStateOf(CapsulePositionState())
    private var capsuleStyle by mutableStateOf(ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle))
    private var capsulePrimaryTone by mutableStateOf(
        ReadAloudCapsulePrimaryTone.fromPref(AppConfig.readAloudCapsulePrimaryTone)
    )
    private var inReaderSide by mutableStateOf(AppConfig.readAloudInReaderSide)
    private var inReaderYPercent by mutableStateOf(AppConfig.readAloudInReaderYPercent)
    private var readerBgColor by mutableStateOf(resolveReaderBackgroundColor(false))
    private var glassSampleSourceState by mutableStateOf<ViewGroup?>(null)
    private var readerLocalMaterialHost by mutableStateOf<io.legado.app.ui.widget.ReaderLocalMaterialHost?>(null)
    private var isEpubModeProvider: () -> Boolean = { false }
    private var isEpubMode by mutableStateOf(false)
    private var switchingTtsEngine = false
    private var voiceSelectionBusy = false
    private var pendingTtsEngineSwitch: PendingTtsEngineSwitch? = null
    private var chapterModelCache: PlayerChapterModel? = null
    private var ttsEngineOptionsCacheKey = ""
    private var ttsEngineOptionsCache: List<TtsEngineUi> = emptyList()

    private var uiState by mutableStateOf(PlayerUiState())
    // Only explicit role navigation may reopen the sheet when Compose remounts.
    private val rolePopupReturnOwner = RolePopupReturnOwner()
    // Full-panel gesture belongs to the actual retained ReadBookActivity
    // owner. Unlike the panel composition, that registration survives an
    // external player stop/unmount and consumes its stale native terminal.
    private var fullBackPreview by mutableStateOf(PredictiveBackPreview.Idle)
    private var fullBackEligible = false
    private var fullBackSettled = false
    internal var onFullBackTargetChanged: (() -> Unit)? = null
    internal fun fullBackDestination(): PlayerFullBackDestination =
        PlayerFullBackDestination(ReadBook.book, openToken)
    internal fun ownsFullBackDestination(target: PlayerFullBackDestination): Boolean =
        target == fullBackDestination() && foregroundActive && isExpanded() &&
            fullBackEligible && BaseReadAloudService.isRun
    internal fun fullBackMotionSettled(): Boolean = fullBackSettled
    internal fun hasFullBackSource(source: ViewGroup): Boolean = glassSampleSourceState === source
    internal fun showFullBackPreview(preview: PredictiveBackPreview) { fullBackPreview = preview }
    private fun publishFullBackPresentation(eligible: Boolean, settled: Boolean) {
        // The book/source or expansion token can change while these two
        // booleans stay unchanged; always refresh the exact target.
        fullBackEligible = eligible
        fullBackSettled = settled
        onFullBackTargetChanged?.invoke()
    }
    private fun invalidateFullBackPresentation() = publishFullBackPresentation(false, false)
    private var lastPlayerBarReferenceColor: Int? = null

    private val panelComposition=ReaderPanelComposition(this,{ LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT) }) {
            LegadoComposeTheme {
                ReadAloudPlayerContent(
                    state = uiState,
                    onClose = ::closeByUser,
                    onExpand = { openFromBottom(force = true) },
                    onStop = ::stopReadAloud,
                    onPlayPause = { callBack?.onClickReadAloud() },
                    onModeChange = ::setMode,
                    onOpenChapterList = {
                        callBack?.openChapterList()
                    },
                    onPreviousChapter = { moveChapterFromPanel(-1) },
                    onNextChapter = { moveChapterFromPanel(1) },
                    onChapterSelect = { expectedBookUrl, index ->
                        if (ReadBook.book?.bookUrl == expectedBookUrl && index in 0 until ReadBook.chapterSize) {
                            selectChapterFromPanel(index)
                        }
                    },
                    onOpenSettings = ::openReadAloudSetting,
                    onTimerChange = ::setTimer,
                    onEngineSelect = ::selectTtsEngine,
                    onEngineSheetOpen = ::refreshTtsEngineOptions,
                    onProgressSeek = ::seekToParagraphProgress,
                    onCueSelect = ::seekToChapterPosition,
                    capsulePosition = capsulePosition,
                    onCapsulePositionChange = ::updateCapsulePosition,
                    onCapsuleBounds = ::updateCapsuleBounds,
                    capsuleStyle = capsuleStyle,
                    capsulePrimaryTone = capsulePrimaryTone,
                    inReaderSide = inReaderSide,
                    inReaderYPercent = inReaderYPercent,
                    capsuleFolded = capsuleFolded,
                    capsuleAutoFold = capsuleAutoFold,
                    capsuleInteractionVersion = capsuleInteractionVersion,
                    readerBgColor = readerBgColor,
                    quickPopoverVisible = quickPopoverVisible,
                    glassSampleSource = glassSampleSourceState,
                    readerLocalMaterialHost = readerLocalMaterialHost,
                    isEpubMode = isEpubMode,
                    fullBackPreview = fullBackPreview,
                    onFullBackPresentation = ::publishFullBackPresentation,
                    onCapsuleFoldedChange = ::updateCapsuleFolded,
                    onCapsuleInteraction = ::noteCapsuleInteraction,
                    onToggleQuickPopover = ::toggleQuickPopover,
                    onDismissQuickPopover = ::dismissQuickPopover,
                    onPersistCapsulePosition = ::persistInReaderPosition,
                    onPopoverBounds = ::updateQuickPopoverBounds,
                    onPrevParagraph = { ReadAloud.prevParagraph(context) },
                    onNextParagraph = { ReadAloud.nextParagraph(context) },
                    onStepSpeechRate = ::stepSpeechRate,
                    onSetSpeechRate = ::setGlobalSpeechRate,
                    onCycleTimer = ::cycleTimer,
                    onOpenCharacters = { callBack?.openBookCharacters() },
                    onHideRoleDetail = ::hideRoleDetail,
                    onOpenRoleDetail = ::openRoleDetail,
                    onDismissRoleStatus = ::dismissRoleStatus,
                    onRetryRoleAssignment = ::retryRoleAssignment,
                    onRoleSegmentAssign = ::updateRoleSegmentAssignment,
                    onOpenRoleDetailFromSheet = ::openRoleDetailFromSheet,
                    onVoiceSpeedChanged = { refresh() },
                    rolePopupReturnOwner = rolePopupReturnOwner
                )
            }
    }

    init {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)

    }

    @Suppress("UNUSED_PARAMETER")
    fun attach(lifecycleOwner: LifecycleOwner, callBack: CallBack) {
        this.callBack = callBack
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (foregroundActive && visibility == VISIBLE && panelPhase != PanelPhase.Hidden) post {
            if (isAttachedToWindow && foregroundActive && visibility == VISIBLE &&
                panelPhase != PanelPhase.Hidden
            ) panelComposition.mount()
        }
    }

    override fun onDetachedFromWindow() {
        invalidateFullBackPresentation()
        panelComposition.unmount()
        super.onDetachedFromWindow()
    }


    internal fun setReaderLocalMaterialHost(host:io.legado.app.ui.widget.ReaderLocalMaterialHost) {
        readerLocalMaterialHost=host
    }

    internal fun isReaderLocalCapsuleMaterialActive():Boolean =
        foregroundActive&&isShown&&panelPhase==PanelPhase.Collapsed&&!uiState.roleStatusVisible&&!uiState.roleDetailVisible

    fun setGlassSampleSource(source: ViewGroup?) {
        glassSampleSourceState = source
        onFullBackTargetChanged?.invoke()
    }

    fun setIsEpubModeProvider(provider: () -> Boolean) {
        isEpubModeProvider = provider
        refreshCapsulePreferences()
    }

    fun refreshCapsulePreferences() {
        capsuleStyle = ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle)
        capsulePrimaryTone = ReadAloudCapsulePrimaryTone.fromPref(AppConfig.readAloudCapsulePrimaryTone)
        capsuleAutoFold = AppConfig.readAloudCapsuleAutoFold
        inReaderSide = AppConfig.readAloudInReaderSide
        inReaderYPercent = AppConfig.readAloudInReaderYPercent
        val epub = isEpubModeProvider()
        isEpubMode = epub
        readerBgColor = resolveReaderBackgroundColor(epub)
        if (capsuleStyle != ReadAloudCapsuleStyle.B1_COMPACT_4 && quickPopoverVisible) {
            dismissQuickPopover()
        }
    }

    fun showCapsule(force: Boolean = true, startFolded: Boolean = false) {
        if (force) {
            dismissedForCurrentRun = false
        }
        capsuleFolded = startFolded
        capsuleInteractionVersion++
        dismissQuickPopover()
        refreshCapsulePreferences()
        if (BaseReadAloudService.isRun && playbackPhase == ReadAloudPlaybackState.PHASE_STOPPED) {
            playbackPhase = if (BaseReadAloudService.isPlay()) {
                ReadAloudPlaybackState.PHASE_PLAYING
            } else {
                ReadAloudPlaybackState.PHASE_PAUSED
            }
        }
        showPanel(expand = false, animateFromBottom = false)
    }

    fun open(force: Boolean = true) {
        openFromBottom(force)
    }

    fun openFromBottom(force: Boolean = true) {
        if (force) {
            dismissedForCurrentRun = false
        }
        capsuleFolded = false
        dismissQuickPopover()
        refreshCapsulePreferences()
        showPanel(expand = true, animateFromBottom = true)
    }

    fun onAloudState(status: Int, autoExpand: Boolean = true) {
        when (status) {
            io.legado.app.constant.Status.PLAY -> {
                switchingTtsEngine = false
                if (playbackPhase in setOf(
                        ReadAloudPlaybackState.PHASE_PAUSED,
                        ReadAloudPlaybackState.PHASE_STOPPED,
                        ReadAloudPlaybackState.PHASE_ERROR
                    )
                ) {
                    playbackPhase = ReadAloudPlaybackState.PHASE_PREPARING
                    playbackMessage = ""
                    playbackActualPlaying = null
                    playbackBuffering = true
                }
                syncPlaybackUiState()
                if (autoExpand && !dismissedForCurrentRun) {
                    if (AppConfig.readAloudAutoExpandPlayer) {
                        if (visibility != VISIBLE || !expanded) {
                            showPanel(expand = true, animateFromBottom = true)
                        }
                    } else if (visibility != VISIBLE) {
                        showCapsule(force = false)
                    }
                }
            }

            io.legado.app.constant.Status.PAUSE -> {
                switchingTtsEngine = false
                playbackPhase = ReadAloudPlaybackState.PHASE_PAUSED
                playbackMessage = ""
                playbackActualPlaying = false
                playbackBuffering = false
                syncPlaybackUiState()
            }
            io.legado.app.constant.Status.STOP -> {
                val keepVisibleForPendingStart = visibility == VISIBLE &&
                        playbackPhase in setOf(
                            ReadAloudPlaybackState.PHASE_PREPARING,
                            ReadAloudPlaybackState.PHASE_BUFFERING
                        )
                if (switchingTtsEngine) {
                    val pendingSwitch = pendingTtsEngineSwitch
                    if (pendingSwitch != null && ReadBook.book?.bookUrl == pendingSwitch.bookUrl &&
                        ReadBook.durChapterIndex == pendingSwitch.chapterIndex) {
                        pendingTtsEngineSwitch = null
                        ReadAloud.play(
                            context = context,
                            play = pendingSwitch.wasPlaying,
                            pageIndex = pendingSwitch.pageIndex,
                            startPos = pendingSwitch.startPos
                        )
                    } else {
                        switchingTtsEngine = false
                        pendingTtsEngineSwitch = null
                    }
                    refresh()
                    return
                }
                playbackPhase = ReadAloudPlaybackState.PHASE_STOPPED
                playbackMessage = ""
                playbackActualPlaying = false
                playbackBuffering = false
                playbackCueIndex = -1
                playbackChapterIndex = -1
                dismissedForCurrentRun = false
                if (keepVisibleForPendingStart) {
                    syncPlaybackUiState()
                    refresh()
                } else {
                    hidePanel()
                }
            }
        }
    }

    fun onTtsProgress(chapterStart: Int) {
        val normalizedStart = chapterStart.coerceAtLeast(0)
        val playbackCueEnd = playbackCueChapterPosition + playbackCueText.length.coerceAtLeast(1)
        if (lastChapterStart == normalizedStart ||
            (playbackCueIndex >= 0 && playbackCueChapterPosition >= 0 &&
                    normalizedStart in playbackCueChapterPosition..playbackCueEnd)
        ) {
            lastChapterStart = normalizedStart
            return
        }
        lastChapterStart = normalizedStart
        refresh()
    }

    fun onChapterContentChanged() {
        chapterModelCache = null
        playbackCueIndex = -1
        playbackCueCount = 0
        playbackCueChapterPosition = -1
        playbackCueKey = ""
        playbackCueText = ""
        playbackPlanKey = ""
        if (visibility != VISIBLE && !BaseReadAloudService.isRun) return
        lastChapterStart = ReadBook.durChapterPos.coerceAtLeast(0)
        refresh()
    }

    fun onPlaybackState(state: ReadAloudPlaybackState) {
        val currentBookUrl = ReadBook.book?.bookUrl.orEmpty()
        if (state.bookUrl.isNotBlank() && currentBookUrl.isNotBlank() && state.bookUrl != currentBookUrl) return
        val currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: ReadBook.durChapterIndex
        val currentChapterUrl = ReadBook.curTextChapter?.chapter?.url.orEmpty()
        if (state.chapterIndex >= 0 && state.chapterIndex != currentChapterIndex) return
        if (state.chapterUrl.isNotBlank() && currentChapterUrl.isNotBlank() && state.chapterUrl != currentChapterUrl) return
        val cueChanged = ReadAloudPanelLayout.playbackTargetChanged(
            currentCueIndex = playbackCueIndex,
            currentChapterIndex = playbackChapterIndex,
            currentPlanKey = playbackPlanKey,
            nextCueIndex = state.cueIndex,
            nextChapterIndex = state.chapterIndex,
            nextPlanKey = state.planKey
        )
        playbackPhase = state.phase
        playbackMessage = state.message
        playbackActualPlaying = state.playing
        playbackBuffering = state.busy
        playbackCueIndex = state.cueIndex
        playbackChapterIndex = state.chapterIndex
        playbackChapterUrl = state.chapterUrl
        playbackCueCount = state.cueCount
        playbackCueChapterPosition = state.cueChapterPosition
        playbackCueKey = state.cueKey
        playbackCueText = state.cueText
        playbackPlanKey = state.planKey
        playbackBookUrl = state.bookUrl
        playbackSessionId = state.sessionId
        playbackActualRouteJson = state.actualRouteJson
        playbackActualRouteFallback = state.actualRouteFallback
        if (cueChanged) {
            refresh()
        } else {
            syncPlaybackUiState()
        }
    }

    fun onAiRoleState(state: AiReadAloudRoleState) {
        val currentBookUrl = ReadBook.book?.bookUrl ?: return
        val currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: return
        if (state.bookUrl != currentBookUrl) return
        if (state.stage != AiReadAloudRoleState.STAGE_CURRENT ||
            state.chapterIndex != currentChapterIndex
        ) {
            return
        }
        val nextKey = "${state.bookUrl}:${state.chapterIndex}:${state.stage}"
        if (nextKey != roleDetailKey) {
            roleDetailKey = nextKey
            roleDetailCollapsed = true
            roleDetailClosed = false
        }
        if (roleState != state) {
            chapterModelCache = null
        }
        roleState = state
        roleStatusText = buildRoleStatusText(state)
        roleStatusRunning = state.running
        roleStatusError = state.status == AiReadAloudRoleState.STATUS_FAILED
        roleStatusUntil = Long.MAX_VALUE
        refresh()
    }

    private fun hideRoleDetail() {
        roleDetailCollapsed = true
        refresh()
    }

    private fun openRoleDetail() {
        roleDetailCollapsed = false
        roleDetailClosed = false
        refresh()
    }

    private fun dismissRoleStatus() {
        if (roleStatusRunning) return
        roleStatusText = ""
        roleStatusError = false
        roleStatusUntil = 0L
        roleState = null
        roleDetailCollapsed = false
        roleDetailClosed = true
        refresh()
    }

    private fun openRoleDetailFromSheet() {
        val book = ReadBook.book ?: run {
            context.toastOnUi("当前未打开书籍")
            return
        }
        val chapter = ReadBook.curTextChapter ?: run {
            context.toastOnUi("当前章节尚未加载")
            return
        }
        if (roleState != null &&
            roleState?.bookUrl == book.bookUrl &&
            roleState?.chapterIndex == chapter.chapter.index
        ) {
            roleDetailCollapsed = false
            roleDetailClosed = false
            if (roleStatusUntil <= System.currentTimeMillis()) {
                roleStatusUntil = Long.MAX_VALUE
            }
            if (roleStatusText.isBlank()) {
                roleStatusText = buildRoleStatusText(roleState!!)
            }
            refresh()
            return
        }
        val baseCues = chapter.buildReadAloudCues(context.getPrefBoolean(PreferKey.readAloudByPage))
        reidentifyScope.launch {
            val cachedState = withContext(Dispatchers.IO) {
                AiReadAloudRoleService.buildCachedRoleState(
                    book = book,
                    textChapter = chapter,
                    paragraphs = baseCues.map { it.text }
                )
            }
            if (ReadBook.book?.bookUrl != book.bookUrl ||
                ReadBook.curTextChapter?.chapter?.index != chapter.chapter.index
            ) {
                return@launch
            }
            if (cachedState == null) {
                context.toastOnUi("当前章节暂无分配明细，可点击「重新识别本章」")
                return@launch
            }
            roleState = cachedState
            roleDetailKey = "${cachedState.bookUrl}:${cachedState.chapterIndex}:${cachedState.stage}"
            roleDetailCollapsed = false
            roleDetailClosed = false
            roleStatusRunning = false
            roleStatusError = false
            roleStatusText = buildRoleStatusText(cachedState)
            roleStatusUntil = Long.MAX_VALUE
            refresh()
        }
    }

    private fun retryRoleAssignment() {
        if (reidentifyRunning || roleStatusRunning) {
            context.toastOnUi("正在重新识别本章，请稍候")
            return
        }
        if (!AppConfig.aiReadAloudRoleEnabled) {
            context.toastOnUi("请先开启多角色朗读模式")
            return
        }
        val modelConfig = AppConfig.aiReadAloudRoleModelConfig ?: run {
            context.toastOnUi("未配置多角色 AI 模型")
            return
        }
        if (AppConfig.aiProviderForModel(modelConfig)?.baseUrl.isNullOrBlank()) {
            context.toastOnUi("多角色模型供应商地址无效")
            return
        }
        val book = ReadBook.book ?: run {
            context.toastOnUi("当前未打开书籍")
            return
        }
        val chapter = ReadBook.curTextChapter?.takeIf { it.isCompleted } ?: run {
            context.toastOnUi("当前章节尚未加载完成")
            return
        }
        val baseCues = chapter.buildReadAloudCues(context.getPrefBoolean(PreferKey.readAloudByPage))
        val paragraphs = baseCues.map { it.text }
        if (paragraphs.all { it.isBlank() }) {
            context.toastOnUi("当前章节无可识别的正文段落")
            return
        }
        reidentifyScope.launch {
            val hasOld = withContext(Dispatchers.IO) {
                AiReadAloudRoleService.hasExistingChapterResult(book, chapter, paragraphs)
            }
            if (!isSameReidentifyContext(
                    currentBookUrl = ReadBook.book?.bookUrl,
                    currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: -1,
                    currentChapterUrl = ReadBook.curTextChapter?.chapter?.url.orEmpty(),
                    currentModelId = AppConfig.aiReadAloudRoleModelConfig?.id.orEmpty(),
                    targetBookUrl = book.bookUrl,
                    targetChapterIndex = chapter.chapter.index,
                    targetChapterUrl = chapter.chapter.url.orEmpty(),
                    targetModelId = modelConfig.id
                )
            ) {
                return@launch
            }
            if (hasOld) {
                val activity = context as? AppCompatActivity
                if (activity != null) {
                    androidx.appcompat.app.AlertDialog.Builder(activity)
                        .setTitle("重新识别本章角色")
                        .setMessage("重新识别可能覆盖本章手动修正，并产生模型用量。此操作仅重新判定正文由谁说话，不会重置角色音色绑定。")
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton("重新识别") { _, _ ->
                            if (isSameReidentifyContext(
                                    currentBookUrl = ReadBook.book?.bookUrl,
                                    currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: -1,
                                    currentChapterUrl = ReadBook.curTextChapter?.chapter?.url.orEmpty(),
                                    currentModelId = AppConfig.aiReadAloudRoleModelConfig?.id.orEmpty(),
                                    targetBookUrl = book.bookUrl,
                                    targetChapterIndex = chapter.chapter.index,
                                    targetChapterUrl = chapter.chapter.url.orEmpty(),
                                    targetModelId = modelConfig.id
                                )
                            ) {
                                executeReidentifyCurrentChapter(book, chapter, paragraphs, modelConfig.id)
                            }
                        }
                        .show()
                } else {
                    executeReidentifyCurrentChapter(book, chapter, paragraphs, modelConfig.id)
                }
            } else {
                executeReidentifyCurrentChapter(book, chapter, paragraphs, modelConfig.id)
            }
        }
    }

    private fun executeReidentifyCurrentChapter(
        book: io.legado.app.data.entities.Book,
        chapter: io.legado.app.ui.book.read.page.entities.TextChapter,
        paragraphs: List<String>,
        targetModelId: String
    ) {
        if (reidentifyRunning) return
        val targetBookUrl = book.bookUrl
        val targetChapterIndex = chapter.chapter.index
        val targetChapterUrl = chapter.chapter.url.orEmpty()
        reidentifyRunning = true
        roleStatusRunning = true
        roleStatusError = false
        roleDetailClosed = false
        roleStatusText = "重新识别本章角色中"
        roleStatusUntil = Long.MAX_VALUE
        refresh()

        reidentifyJob?.cancel()
        reidentifyJob = reidentifyScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AiReadAloudRoleService.reidentifyChapter(
                        book = book,
                        textChapter = chapter,
                        paragraphs = paragraphs,
                        stage = AiReadAloudRoleState.STAGE_CURRENT
                    )
                }
                // Guard against cross-writes if user switched book, chapter, or AI model while running.
                val stillSameContext = isSameReidentifyContext(
                    currentBookUrl = ReadBook.book?.bookUrl,
                    currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: -1,
                    currentChapterUrl = ReadBook.curTextChapter?.chapter?.url.orEmpty(),
                    currentModelId = AppConfig.aiReadAloudRoleModelConfig?.id.orEmpty(),
                    targetBookUrl = targetBookUrl,
                    targetChapterIndex = targetChapterIndex,
                    targetChapterUrl = targetChapterUrl,
                    targetModelId = targetModelId
                )
                if (!stillSameContext) return@launch

                roleStatusRunning = false
                when (result.status) {
                    AiReadAloudRoleState.STATUS_SUCCESS -> {
                        chapterModelCache = null
                        roleStatusError = false
                        roleStatusText = result.message.ifBlank { "本章角色重新识别完成" }
                        roleStatusUntil = System.currentTimeMillis() + 6_000L
                        // Rebuild active playback queue at the current position WITHOUT auto-starting!
                        if (BaseReadAloudService.isRun) {
                            ReadAloudConfigChangeNotifier.notifySpeech()
                        }
                    }
                    AiReadAloudRoleState.STATUS_SKIPPED -> {
                        chapterModelCache = null
                        roleStatusError = false
                        roleStatusText = result.message.ifBlank { "已保留手动修正" }
                        roleStatusUntil = System.currentTimeMillis() + 6_000L
                    }
                    else -> {
                        roleStatusError = true
                        roleStatusText = result.error.ifBlank { "重新识别失败，请重试" }
                        roleStatusUntil = Long.MAX_VALUE
                        context.toastOnUi(roleStatusText)
                    }
                }
                refresh()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } finally {
                reidentifyRunning = false
                val stillSameContext = isSameReidentifyContext(
                    currentBookUrl = ReadBook.book?.bookUrl,
                    currentChapterIndex = ReadBook.curTextChapter?.chapter?.index ?: -1,
                    currentChapterUrl = ReadBook.curTextChapter?.chapter?.url.orEmpty(),
                    currentModelId = AppConfig.aiReadAloudRoleModelConfig?.id.orEmpty(),
                    targetBookUrl = targetBookUrl,
                    targetChapterIndex = targetChapterIndex,
                    targetChapterUrl = targetChapterUrl,
                    targetModelId = targetModelId
                )
                if (roleStatusRunning) {
                    roleStatusRunning = false
                    if (stillSameContext) {
                        refresh()
                    }
                }
            }
        }
    }

    private fun updateRoleSegmentAssignment(
        segment: AiReadAloudRolePreviewSegment,
        roleType: String,
        characterId: Long,
        characterName: String
    ) {
        Coroutine.async {
            val book = ReadBook.book
                ?: return@async AiReadAloudRoleService.ManualSegmentAssignmentResult(false, "书籍不存在")
            val chapter = ReadBook.curTextChapter
                ?: return@async AiReadAloudRoleService.ManualSegmentAssignmentResult(false, "章节不存在")
            val baseCues = chapter.buildReadAloudCues(context.getPrefBoolean(PreferKey.readAloudByPage))
            AiReadAloudRoleService.updateCachedSegmentAssignment(
                book = book,
                textChapter = chapter,
                paragraphs = baseCues.map { it.text },
                assignment = AiReadAloudRoleService.ManualSegmentAssignment(
                    paragraphIndex = segment.paragraphIndex,
                    start = segment.start,
                    end = segment.end,
                    roleType = roleType,
                    characterId = characterId,
                    characterName = characterName,
                    emotionName = segment.emotionName,
                    emotionTag = segment.emotionTag
                )
            )
        }.onSuccess { result ->
            roleStatusText = result.message
            roleStatusRunning = false
            roleStatusError = !result.success
            roleStatusUntil = System.currentTimeMillis() + 4_000L
            roleDetailCollapsed = false
            roleDetailClosed = false
            if (result.success) {
                roleState = roleState?.copy(
                    status = AiReadAloudRoleState.STATUS_SUCCESS,
                    message = result.message,
                    segmentCount = result.previewSegments.size,
                    previewSource = AiReadAloudRoleState.SOURCE_RESOLVED,
                    previewSegments = result.previewSegments,
                    error = ""
                )
                chapterModelCache = null
                ReadAloudConfigChangeNotifier.notifySpeech()
            }
            refresh()
        }.onError {
            roleStatusText = it.localizedMessage ?: it.javaClass.simpleName
            roleStatusRunning = false
            roleStatusError = true
            roleStatusUntil = System.currentTimeMillis() + 4_000L
            roleDetailCollapsed = false
            roleDetailClosed = false
            refresh()
        }
    }

    private fun selectChapterFromPanel(index: Int) {
        val chapterCount = ReadBook.chapterSize
        if (chapterCount <= 0) return
        val targetIndex = index.coerceIn(0, chapterCount - 1)
        val shouldContinueReadAloud = BaseReadAloudService.isRun
        val shouldPlay = !BaseReadAloudService.pause
        prepareChapterNavigation(targetIndex)
        if (shouldContinueReadAloud) {
            ReadAloud.selectChapter(context, targetIndex, continuePlayback = shouldPlay)
            return
        }
        ReadBook.openChapter(targetIndex, upContent = true) {
            onChapterContentChanged()
        }
    }

    private fun moveChapterFromPanel(delta: Int) {
        val chapterCount = ReadBook.chapterSize
        if (chapterCount <= 0) return
        val targetIndex = (ReadBook.durChapterIndex + delta).coerceIn(0, chapterCount - 1)
        if (targetIndex == ReadBook.durChapterIndex) return
        prepareChapterNavigation(targetIndex)
        if (BaseReadAloudService.isRun) {
            val continuePlayback = BaseReadAloudService.isPlay()
            if (delta < 0) {
                ReadAloud.prevChapter(context, continuePlayback)
            } else {
                ReadAloud.nextChapter(context, continuePlayback)
            }
            return
        }
        val moved = if (delta < 0) {
            ReadBook.moveToPrevChapter(
                upContent = true,
                toLast = false,
                fromReadAloud = false
            )
        } else {
            ReadBook.moveToNextChapter(true, fromReadAloud = false)
        }
        if (!moved) {
            refresh()
            return
        }
        post { onChapterContentChanged() }
    }

    private fun prepareChapterNavigation(chapterIndex: Int) {
        rolePopupReturnOwner.discard()
        reidentifyJob?.cancel()
        reidentifyRunning = false
        chapterModelCache = null
        roleState = null
        roleStatusText = ""
        roleStatusRunning = false
        roleStatusError = false
        roleStatusUntil = 0L
        roleDetailCollapsed = false
        roleDetailClosed = false
        playbackCueIndex = -1
        playbackChapterIndex = chapterIndex
        playbackChapterUrl = ""
        playbackCueCount = 0
        playbackCueChapterPosition = -1
        playbackCueKey = ""
        playbackCueText = ""
        playbackPlanKey = ""
        playbackActualRouteJson = ""
        playbackActualRouteFallback = false
        lastChapterStart = 0
        val bookUrl = ReadBook.book?.bookUrl.orEmpty()
        val chapterCount = ReadBook.chapterSize.coerceAtLeast(chapterIndex + 1)
        val title = runCatching {
            ReadBook.book?.let { appDb.bookChapterDao.getChapter(it.bookUrl, chapterIndex)?.title }
        }.getOrNull().orEmpty().ifBlank { "第 ${chapterIndex + 1} 章" }
        uiState = uiState.copy(
            chapterTitle = title,
            chapterIndexText = "${chapterIndex + 1}/$chapterCount",
            chapterIndex = chapterIndex,
            chapterCount = chapterCount,
            progress = 0f,
            progressText = "0/0",
            paragraphText = "章节加载中",
            paragraphIndex = 0,
            paragraphCount = 0,
            nearbyParagraphs = emptyList(),
            textCues = emptyList(),
            sceneSegments = emptyList(),
            characterPreview = emptyList(),
            characterChapterConfirmed = false,
            roleSheetOwner = null,
            roleSheetOccurrences = emptyList(),
            roleSpeakingReceipt = null,
            currentCueIndex = 0,
            chapterKey = "$bookUrl:$chapterIndex",
            paragraphKey = "$bookUrl:$chapterIndex:loading",
            paragraphSequence = chapterIndex * 100_000,
            focusText = FocusTextUi(
                key = "$bookUrl:$chapterIndex:loading",
                sequence = chapterIndex * 100_000,
                text = "章节加载中"
            ),
            roleBlockingCurrentContent = false,
            roleBlockingText = ""
        )
    }

    private fun buildRoleStatusText(state: AiReadAloudRoleState): String {
        val prefix = if (state.stage == AiReadAloudRoleState.STAGE_NEXT) "下一章节" else "当前章节"
        val detail = when {
            state.error.isNotBlank() && state.status == AiReadAloudRoleState.STATUS_FAILED -> state.error
            state.createdCharacterCount > 0 -> "新增 ${state.createdCharacterCount} 个角色"
            state.segmentCount > 0 -> "${state.segmentCount} 个片段"
            else -> ""
        }
        val message = state.message.ifBlank {
            when (state.status) {
                AiReadAloudRoleState.STATUS_RUNNING -> "${prefix}分配角色中"
                AiReadAloudRoleState.STATUS_SUCCESS -> "${prefix}角色分配完成"
                AiReadAloudRoleState.STATUS_FALLBACK -> "已使用默认分角色"
                AiReadAloudRoleState.STATUS_FAILED -> "${prefix}角色分配失败"
                else -> "${prefix}角色已分配"
            }
        }
        return listOf(message, detail).filter { it.isNotBlank() }.joinToString(" · ")
    }

    fun onTimerChanged(minute: Int) {
        uiState = uiState.copy(timerMinute = minute)
    }

    fun setForegroundActive(active: Boolean) {
        foregroundActive = active
        if (active) {
            refreshCapsulePreferences()
            if (rolePopupReturnOwner.hasPending) {
                // The existing profile route may have changed an actual binding.
                // Re-read the normal chapter model before remounting, never
                // initiate recognition or synthesize preview audio here.
                chapterModelCache = null
                uiState = buildState(uiState.mode)
            }
            if (isAttachedToWindow && visibility == VISIBLE && panelPhase != PanelPhase.Hidden) {
                val view = panelComposition.mount()
                ViewCompat.requestApplyInsets(view)
            }
        } else {
            invalidateFullBackPresentation()
            // Playback/data are not owned by the Compose tree. Retire the transient UI
            // before the reader stops so AndroidX cannot retain its store and resume a
            // stale frame-end callback on a different composition.
            dismissQuickPopover()
            panelComposition.unmount()
        }
        syncPlaybackUiState()
    }

    private fun currentRoleForDisplay(model: PlayerChapterModel? = chapterModelCache): ReadAloudRoleCueReceipt? {
        if (model == null) return null
        val owner = model.roleSheetOwner
        if (!AppConfig.aiReadAloudRoleEnabled || !model.roleCacheReady ||
            ReadBook.book?.bookUrl != owner.bookUrl || ReadBook.durChapterIndex != owner.chapterIndex ||
            ReadBook.curTextChapter?.chapter?.index != owner.chapterIndex ||
            ReadBook.curTextChapter?.chapter?.url != owner.chapterUrl
        ) return null
        val item = model.speechItems.getOrNull(playbackCueIndex) ?: return null
        return currentPlayerRoleReceipt(owner, true, BaseReadAloudService.activeRoleCueReceiptForDisplay(),
            playbackBookUrl, playbackChapterIndex, playbackChapterUrl, playbackSessionId,
            playbackPlanKey, playbackCueIndex, playbackCueKey,
            playbackActualPlaying == true && playbackPhase == ReadAloudPlaybackState.PHASE_PLAYING,
            playbackBuffering, model.planKey, item.cue.key, item.roleIdentityForDisplay)
    }

    private fun syncPlaybackUiState() {
        val servicePlaying = playbackActualPlaying ?: BaseReadAloudService.isPlay()
        uiState = uiState.copy(
            playing = servicePlaying,
            playbackPhase = playbackPhase,
            playbackBusy = playbackBuffering ||
                    playbackPhase == ReadAloudPlaybackState.PHASE_PREPARING ||
                    playbackPhase == ReadAloudPlaybackState.PHASE_BUFFERING,
            serviceRunning = BaseReadAloudService.isRun,
            roleSpeakingReceipt = currentRoleForDisplay(),
            foregroundActive = foregroundActive && visibility == VISIBLE
        )
    }

    fun setReadMenuVisible(visible: Boolean) {
        readMenuVisible = visible
        if (visible) {
            dismissQuickPopover()
        } else {
            readMenuAvoidBounds = null
        }
        uiState = uiState.copy(
            readMenuVisible = visible,
            readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF)
        )
    }

    fun setReadMenuAvoidBounds(bounds: RectF?) {
        readMenuVisible = bounds != null
        if (bounds != null) {
            dismissQuickPopover()
        }
        readMenuAvoidBounds = bounds?.let(::RectF)
        uiState = uiState.copy(
            readMenuVisible = readMenuVisible,
            readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF)
        )
    }

    /** Same opaque base as the safe-area strips in CoverAtmosphereBackdrop. */
    fun statusBarReferenceColor(): Int = playerBackdropBaseColor(ReaderSheetStyle.resolve(context))

    fun isExpanded(): Boolean = visibility == VISIBLE && expanded

    fun isFullPanelActive(): Boolean {
        return visibility == VISIBLE && ReadAloudCapsuleLogic.isFullPanelPhase(panelPhase)
    }

    fun isAnyOverlayActive(): Boolean {
        return visibility == VISIBLE && ReadAloudCapsuleLogic.isOverlayPhase(panelPhase)
    }

    fun dismissQuickPopoverIfVisible(): Boolean {
        if (!quickPopoverVisible) return false
        dismissQuickPopover()
        return true
    }

    fun close() {
        closeByUser()
    }

    fun refresh() {
        refreshCapsulePreferences()
        uiState = buildState(uiState.mode)
        if (isExpanded()) {
            val reference = statusBarReferenceColor()
            val previous = lastPlayerBarReferenceColor
            lastPlayerBarReferenceColor = reference
            if (previous != null && previous != reference) {
                callBack?.onReadAloudPlayerVisibilityChanged(isAnyOverlayActive())
            }
        }
    }

    fun onReadAloudConfigChanged(scope: String?) {
        if (scope == EventBus.READ_ALOUD_CONFIG_SCOPE_CAPSULE) {
            refreshCapsulePreferences()
            return
        }
        when (scope) {
            EventBus.READ_ALOUD_CONFIG_SCOPE_ENGINE,
            EventBus.READ_ALOUD_CONFIG_SCOPE_SPEECH,
            EventBus.READ_ALOUD_CONFIG_SCOPE_AVAILABILITY -> {
                invalidateTtsEngineOptions()
                chapterModelCache = null
            }
            EventBus.READ_ALOUD_CONFIG_SCOPE_AUDIO,
            EventBus.READ_ALOUD_CONFIG_SCOPE_RATE -> {
                chapterModelCache = null
            }
            else -> {
                invalidateTtsEngineOptions()
                chapterModelCache = null
            }
        }
        refresh()
    }

    private fun showPanel(expand: Boolean = true, animateFromBottom: Boolean = true) {
        invalidateFullBackPresentation()
        val request = panelRequestEpoch.advance()
        post {
            if (!panelRequestEpoch.isCurrent(request) || !isAttachedToWindow) return@post
            val wasAnyOverlay = isAnyOverlayActive()
            val wasExpanded = expanded
            val wasFullPanelActive = isFullPanelActive()
            refreshCapsulePreferences()
            // Service callbacks may arrive after onPause. Update the logical phase but
            // do not remount until the foreground lifecycle explicitly permits it.
            val composeView = if (foregroundActive) panelComposition.mount() else null
            if (foregroundActive && expand && readerMotionEnabled(context, animateFromBottom)) {
                expanded = false
                opening = true
                panelPhase = PanelPhase.Opening
                openToken++
                uiState = uiState.copy(
                    foregroundActive = foregroundActive,
                    expanded = false,
                    opening = true,
                    panelPhase = PanelPhase.Opening,
                    readMenuVisible = readMenuVisible,
                    readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF),
                    openToken = openToken
                )
                visibility = VISIBLE
                bringToFront()
                ViewCompat.requestApplyInsets(this)
                composeView?.let(ViewCompat::requestApplyInsets)
                postOnAnimation {
                    if (!panelRequestEpoch.isCurrent(request) || !isAttachedToWindow || panelPhase != PanelPhase.Opening) return@postOnAnimation
                    expanded = true
                    opening = false
                    panelPhase = PanelPhase.Expanded
                    uiState = buildState(uiState.mode).copy(
                        foregroundActive = foregroundActive,
                        expanded = true,
                        opening = false,
                        panelPhase = PanelPhase.Expanded,
                        readMenuVisible = readMenuVisible,
                        readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF),
                        openToken = openToken
                    )
                    lastPlayerBarReferenceColor = statusBarReferenceColor()
                    if (!wasAnyOverlay || !wasExpanded) {
                        callBack?.onReadAloudPlayerVisibilityChanged(isAnyOverlayActive())
                    }
                }
                return@post
            }
            expanded = expand
            opening = false
            panelPhase = if (expand) PanelPhase.Expanded else PanelPhase.Collapsed
            if (expand) {
                openToken++
            }
            visibility = VISIBLE
            bringToFront()
            ViewCompat.requestApplyInsets(this)
            composeView?.let(ViewCompat::requestApplyInsets)
            uiState = buildState(uiState.mode).copy(
                foregroundActive = foregroundActive,
                expanded = expanded,
                opening = opening,
                panelPhase = panelPhase,
                readMenuVisible = readMenuVisible,
                readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF),
                openToken = openToken
            )
            lastPlayerBarReferenceColor = if (expand) statusBarReferenceColor() else null
            if (!wasAnyOverlay || wasExpanded != expanded || wasFullPanelActive != isFullPanelActive()) {
                callBack?.onReadAloudPlayerVisibilityChanged(isAnyOverlayActive())
            }
        }
    }

    private fun hidePanel() {
        invalidateFullBackPresentation()
        panelRequestEpoch.advance()
        val wasAnyOverlay = isAnyOverlayActive()
        expanded = false
        opening = false
        panelPhase = PanelPhase.Hidden
        lastPlayerBarReferenceColor = null
        visibility = GONE
        capsuleFolded = false
        swallowingDismissGesture = false
        dismissQuickPopover()
        capsuleBounds.setEmpty()
        uiState = buildState(uiState.mode).copy(
            foregroundActive = false,
            expanded = false,
            opening = false,
            panelPhase = PanelPhase.Hidden
        )
        panelComposition.unmount()
        if (wasAnyOverlay) {
            callBack?.onReadAloudPlayerVisibilityChanged(false)
        }
    }

    private fun closeByUser() {
        when (ReadAloudCapsuleLogic.resolveClosePhase(BaseReadAloudService.isRun)) {
            PanelPhase.Collapsed -> showCapsule(force = true)
            else -> hidePanel()
        }
    }


    private fun stopReadAloud() {
        ReadAloud.stop(context)
        dismissedForCurrentRun = false
        hidePanel()
    }

    private fun updateCapsuleBounds(bounds: RectF) {
        capsuleBounds.set(bounds)
    }

    private fun updateQuickPopoverBounds(bounds: RectF) {
        quickPopoverBounds.set(bounds)
    }

    private fun updateCapsuleFolded(folded: Boolean) {
        if (folded) {
            dismissQuickPopover()
        } else {
            capsuleInteractionVersion++
        }
        capsuleFolded = folded
    }

    private fun noteCapsuleInteraction() {
        capsuleInteractionVersion++
    }

    private fun toggleQuickPopover() {
        if (capsuleStyle != ReadAloudCapsuleStyle.B1_COMPACT_4 || capsuleFolded) return
        noteCapsuleInteraction()
        if (quickPopoverVisible) {
            dismissQuickPopover()
        } else {
            quickPopoverVisible = true
        }
    }

    private fun dismissQuickPopover() {
        quickPopoverVisible = false
        quickPopoverBounds.setEmpty()
    }

    private fun persistInReaderPosition(side: Int, yPercent: Int) {
        val safeSide = side.coerceIn(0, 1)
        val safePercent = yPercent.coerceIn(0, 100)
        inReaderSide = safeSide
        inReaderYPercent = safePercent
        AppConfig.readAloudInReaderSide = safeSide
        AppConfig.readAloudInReaderYPercent = safePercent
    }

    private fun stepSpeechRate(delta: Int) {
        val baseRate = if (AppConfig.ttsFlowSys) AppConfig.defaultSpeechRatePercent else AppConfig.ttsSpeechRatePercent
        setGlobalSpeechRate(ReadAloudCapsuleLogic.stepSpeechRate(baseRate, delta), false)
    }

    private fun setGlobalSpeechRate(rate: Int, followSystem: Boolean) {
        val safeRate = rate.coerceIn(25, 500)
        if (AppConfig.ttsSpeechRatePercent == safeRate && AppConfig.ttsFlowSys == followSystem) return
        AppConfig.ttsSpeechRatePercent = safeRate
        AppConfig.ttsFlowSys = followSystem
        ReadAloud.upTtsSpeechRate(context)
        refresh()
    }

    private fun cycleTimer() {
        val current = BaseReadAloudService.timeMinute.takeIf { it > 0 } ?: 0
        setTimer(ReadAloudCapsuleLogic.nextTimerMinute(current))
    }

    private fun updateCapsulePosition(x: Float, y: Float) {
        val current = capsulePosition
        if (current.x != x || current.y != y) {
            capsulePosition = CapsulePositionState(x, y)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swallowingDismissGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                swallowingDismissGesture = false
            }
            return true
        }
        if (visibility == VISIBLE &&
            panelPhase == PanelPhase.Collapsed &&
            !uiState.roleStatusVisible &&
            !uiState.roleDetailVisible
        ) {
            when (
                ReadAloudCapsuleLogic.resolveTouchAction(
                    actionMasked = ev.actionMasked,
                    x = ev.x,
                    y = ev.y,
                    capsuleBounds = FloatBounds.fromRectF(capsuleBounds),
                    quickPopoverVisible = quickPopoverVisible,
                    quickPopoverBounds = FloatBounds.fromRectF(quickPopoverBounds)
                )
            ) {
                CollapsedTouchAction.PASS_THROUGH -> return false
                CollapsedTouchAction.DISMISS_POPOVER_AND_CONSUME -> {
                    swallowingDismissGesture = true
                    dismissQuickPopover()
                    noteCapsuleInteraction()
                    return true
                }
                CollapsedTouchAction.CONSUME -> Unit
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun openReadAloudSetting() {
        AudioResourceManagementActivity.start(context, AudioResourceManagementActivity.Section.HOME)
    }

    private fun setTimer(minute: Int) {
        AppConfig.ttsTimer = minute
        ReadAloud.setTimer(context, minute)
        uiState = uiState.copy(timerMinute = minute)
    }

    private fun selectTtsEngine(request: SpeechSelectionRequest) {
        if(voiceSelectionBusy || switchingTtsEngine) return
        val owner = context as? AppCompatActivity ?: return
        voiceSelectionBusy=true
        uiState=uiState.copy(voiceSelectionBusy=true)
        owner.lifecycleScope.launch {
            try {
                val result=SpeechSelection.apply(request.scope,request.route,request.expectedBookUrl)
                if(!result.applied){
                    context.toastOnUi(result.message)
                    result.loginSourceId?.let { id ->
                        context.startActivity<SourceLoginActivity> { putExtra("type","httpTts");putExtra("key",id.toString()) }
                    }
                    return@launch
                }
                invalidateTtsEngineOptions()
                chapterModelCache=null
                context.toastOnUi(result.message)
                // A global default change with a book override is deliberately inaudible.
                if(!result.effectiveChanged)return@launch
                val activeUrl=BaseReadAloudService.activeBookUrl
                val wasRunning=BaseReadAloudService.isRun
                if(!SpeechSelection.mayResync(result.bookUrl,ReadBook.book?.bookUrl,wasRunning,activeUrl))return@launch
                if(!wasRunning) {
                    try {ReadAloud.refreshReadAloudClass()}
                    catch(e:Exception) {
                        val restored=SpeechSelection.rollbackIfUnchanged(result)
                        context.toastOnUi(if(restored) "无法应用音色，已恢复原设置" else "无法应用音色，请检查配置")
                    }
                    return@launch
                }
                // Preserve the actual active reading chapter and cue when it matches this reader.
                val progress=BaseReadAloudService.activeReadAloudProgress()
                if(progress!=null && (progress.bookUrl!=result.bookUrl || progress.chapterIndex!=ReadBook.durChapterIndex)){
                    context.toastOnUi("当前朗读位置不同，音色将在下次启动时应用")
                    return@launch
                }
                val chapter=ReadBook.curTextChapter
                val chapterPosition=progress?.chapterPosition ?: ReadBook.durChapterPos
                val pageIndex=chapter?.getPageIndexByCharIndex(chapterPosition)?.takeIf{it>=0} ?: ReadBook.durPageIndex
                val startPos=chapter?.getReadLength(pageIndex)?.let{(chapterPosition-it).coerceAtLeast(0)} ?: 0
                switchingTtsEngine=true
                pendingTtsEngineSwitch=PendingTtsEngineSwitch(BaseReadAloudService.isPlay(),pageIndex,startPos,result.bookUrl,ReadBook.durChapterIndex)
                try {ReadAloud.upReadAloudClass()}
                catch(e:Exception){
                    switchingTtsEngine=false;pendingTtsEngineSwitch=null
                    val restored=SpeechSelection.rollbackIfUnchanged(result)
                    runCatching {ReadAloud.refreshReadAloudClass()}
                    context.toastOnUi(if(restored) "切换音色失败，已恢复原设置" else "切换音色失败，请检查配置")
                }
            }finally{
                voiceSelectionBusy=false
                uiState=buildState(uiState.mode)
            }
        }
    }

    private fun setMode(mode: DisplayMode) {
        val targetMode = if (!AppConfig.aiReadAloudRoleEnabled && mode == DisplayMode.Scene) {
            DisplayMode.Immersive
        } else {
            mode
        }
        if (uiState.mode != targetMode) {
            uiState = uiState.copy(mode = targetMode)
        }
    }

    private fun seekToParagraphProgress(progress: Float) {
        val cues = buildChapterModel()?.cues.orEmpty()
        if (cues.isEmpty()) return
        val targetIndex = if (cues.size == 1) {
            0
        } else {
            (progress.coerceIn(0f, 1f) * (cues.size - 1)).roundToInt()
        }.coerceIn(0, cues.lastIndex)
        seekToChapterPosition(cues[targetIndex].chapterPosition)
    }

    private fun seekToChapterPosition(chapterPosition: Int) {
        val chapter = ReadBook.curTextChapter ?: return
        val targetPos = chapterPosition.coerceAtLeast(0)
        val pageIndex = chapter.getPageIndexByCharIndex(targetPos)
        if (pageIndex < 0) return
        val startPos = (targetPos - chapter.getReadLength(pageIndex)).coerceAtLeast(0)
        val model = buildChapterModel()
        val targetCueIndex = model?.indexForChapterPosition(targetPos) ?: -1
        ReadBook.durChapterPos = targetPos
        if (BaseReadAloudService.isRun && targetCueIndex >= 0) {
            ReadAloud.moveToCue(
                context = context,
                cueIndex = targetCueIndex,
                chapterPosition = targetPos,
                play = true
            )
        } else {
            ReadAloud.play(
                context = context,
                play = true,
                pageIndex = pageIndex,
                startPos = startPos
            )
        }
        lastChapterStart = targetPos
        uiState = buildState(uiState.mode)
    }

    private fun buildChapterModel(): PlayerChapterModel? {
        val book = ReadBook.book ?: return null
        val chapter = ReadBook.curTextChapter ?: return null
        val chapterSequence = chapter.chapter.index
        val readAloudByPage = context.getPrefBoolean(PreferKey.readAloudByPage)
        val paragraphs = chapter.getParagraphs(false)
        val baseCues = chapter.buildReadAloudCues(readAloudByPage)
        val cueTexts = baseCues.map { cue -> cue.text }
        val multiRoleEnabled = AppConfig.aiReadAloudRoleEnabled
        val exactRoleCacheKey = if (multiRoleEnabled) {
            AiReadAloudRoleService.cacheKeyFor(book, chapter, cueTexts)
        } else {
            null
        }
        val exactRoleCache = exactRoleCacheKey?.let { appDb.aiReadAloudRoleCacheDao.get(it) }
        val roleCache = if (multiRoleEnabled) {
            AiReadAloudRoleService.cacheForPlayback(book, chapter, cueTexts) ?: exactRoleCache
        } else {
            null
        }
        val roleCacheKey = roleCache?.cacheKey ?: exactRoleCacheKey
        val roleCacheReady = roleCache?.status == AiReadAloudRoleCache.STATUS_SUCCESS &&
                roleCache.segmentsJson.isNotBlank()
        val roleCacheRunning = multiRoleEnabled &&
                !roleCacheReady &&
                exactRoleCache?.status == AiReadAloudRoleCache.STATUS_RUNNING &&
                AiReadAloudRoleService.isRunningCacheActive(exactRoleCacheKey, exactRoleCache.updatedAt)
        val audioInfo = buildAudioInfo(book.bookUrl, chapterSequence)
        val coverDisplay = CoverDisplayResolver.resolve(book)
        val coverUrl = coverDisplay.path
        val cueFingerprint = buildString {
            append(baseCues.size)
            append(':')
            append(baseCues.firstOrNull()?.key.orEmpty())
            append(':')
            append(baseCues.lastOrNull()?.key.orEmpty())
            append(':')
            append(baseCues.sumOf { it.text.length })
        }
        val modelKey = listOf(
            book.bookUrl,
            book.name,
            book.author,
            book.origin,
            coverDisplay.loadKey,
            chapterSequence.toString(),
            chapter.chapter.url.orEmpty(),
            chapter.chapter.title,
            chapter.chaptersSize.toString(),
            ReadBook.chapterSize.toString(),
            readAloudByPage.toString(),
            multiRoleEnabled.toString(),
            cueFingerprint,
            roleCacheKey.orEmpty(),
            roleCache?.status.orEmpty(),
            roleCache?.updatedAt?.toString().orEmpty(),
            roleCache?.characterHash.orEmpty(),
            roleCache?.voiceHash.orEmpty(),
            roleCache?.segmentsJson?.length?.toString().orEmpty(),
            roleCache?.segmentsJson?.hashCode()?.toString().orEmpty(),
            audioInfo.fingerprint
        ).joinToString("|")
        chapterModelCache?.takeIf { it.key == modelKey }?.let { return it }
        val chapterKey = "${book.bookUrl}:$chapterSequence"
        val characterBookKey = book.characterBookKey()
        val speechPlan = ReadAloudSpeechPlanner.build(
            bookUrl = characterBookKey,
            chapter = chapter,
            baseCues = baseCues,
            multiRoleEnabled = multiRoleEnabled,
            roleCacheKey = roleCacheKey
        )
        val planKey = ReadAloudSpeechPlanner.planKey(
            bookUrl = characterBookKey,
            chapter = chapter,
            cues = speechPlan.cues,
            roleCacheKey = roleCacheKey
        )
        val totalLength = chapter.lastPage
            ?.let { it.chapterPosition + it.charSize }
            ?.coerceAtLeast(1)
            ?: 1
        return PlayerChapterModel(
            key = modelKey,
            bookName = book.name.ifBlank { context.getString(R.string.book_name) },
            author = book.author,
            coverUrl = coverUrl,
            sourceOrigin = coverDisplay.sourceOrigin,
            coverForcePath = coverDisplay.forcePath,
            coverAllowNameOverlay = coverDisplay.allowNameOverlay,
            chapterTitle = chapter.chapter.title.ifBlank { "当前章节" },
            chapterIndexText = "${chapterSequence + 1}/${chapter.chaptersSize.coerceAtLeast(chapterSequence + 1)}",
            chapterSequence = chapterSequence,
            chapterKey = chapterKey,
            planKey = planKey,
            chapterCount = ReadBook.chapterSize.coerceAtLeast(chapterSequence + 1),
            totalLength = totalLength,
            paragraphs = paragraphs,
            baseCues = baseCues,
            cues = speechPlan.cues,
            cuePositions = speechPlan.cues.map { it.chapterPosition }.toIntArray(),
            speechItems = speechPlan.items,
            textCues = speechPlan.cues.toTextCueUi(chapterKey, chapterSequence),
            sceneSegments = if (multiRoleEnabled) speechPlan.items.toSceneSegmentUi(chapterKey) else emptyList(),
            roleCacheKey = roleCacheKey,
            roleCacheReady = roleCacheReady,
            roleCacheRunning = roleCacheRunning,
            roleSheetOwner = PlayerRoleSheetOwner(book.bookUrl, characterBookKey, chapterSequence,
                chapter.chapter.url.orEmpty(), chapterKey),
            roleSheetOccurrences = if (roleCacheReady && multiRoleEnabled)
                speechPlan.items.mapNotNull { it.roleIdentityForDisplay } else emptyList(),
            audioInfo = audioInfo
        ).also {
            chapterModelCache = it
        }
    }

    private fun buildState(mode: DisplayMode): PlayerUiState {
        val multiRoleEnabled = AppConfig.aiReadAloudRoleEnabled
        val effectiveMode = if (!multiRoleEnabled && mode == DisplayMode.Scene) {
            DisplayMode.Immersive
        } else {
            mode
        }
        val model = buildChapterModel()
        val paragraphs = model?.paragraphs.orEmpty()
        val cues = model?.cues.orEmpty()
        val chapterSequence = model?.chapterSequence ?: ReadBook.durChapterIndex
        val chapterKey = model?.chapterKey ?: "${ReadBook.book?.bookUrl.orEmpty()}:$chapterSequence"
        val totalLength = model?.totalLength ?: 1
        val playbackPlanCurrent = playbackPlanKey.isBlank() ||
                model?.planKey.isNullOrBlank() ||
                model?.planKey == playbackPlanKey
        val playbackCurrent = playbackCueIndex >= 0 &&
                playbackChapterIndex == chapterSequence &&
                playbackPlanCurrent &&
                playbackPhase != ReadAloudPlaybackState.PHASE_STOPPED &&
                playbackPhase != ReadAloudPlaybackState.PHASE_ERROR
        val playbackStart = playbackCueChapterPosition
            .takeIf { playbackCurrent && it >= 0 }
        val chapterStart = when {
            playbackStart != null -> playbackStart
            lastChapterStart > 0 -> lastChapterStart
            else -> ReadBook.durChapterPos
        }.coerceIn(0, totalLength)
        val paragraphIndex = paragraphs.indexForChapterPosition(chapterStart)
        val modelCueIndex = model?.indexForChapterPosition(chapterStart)
            ?: cues.indexForChapterPosition(chapterStart)
        val cueIndex = if (playbackCurrent) playbackCueIndex else modelCueIndex
        val cue = cues.getOrNull(cueIndex)
        val paragraph = paragraphs.getOrNull(paragraphIndex)
        val paragraphText = playbackCueText
            .takeIf { playbackCurrent && it.isNotBlank() }
            ?: cue?.text
            ?: paragraph?.text?.cleanReadAloudText().orEmpty()
        val paragraphCount = if (playbackCurrent && playbackCueCount > 0) playbackCueCount else cues.size
        val displayCueIndex = cueIndex.coerceIn(0, (paragraphCount - 1).coerceAtLeast(0))
        val paragraphProgress = when {
            paragraphCount <= 1 || cueIndex < 0 -> 0f
            else -> (displayCueIndex.toFloat() / (paragraphCount - 1).toFloat()).coerceIn(0f, 1f)
        }
        val paragraphProgressText = if (paragraphCount > 0 && cueIndex >= 0) {
            "${displayCueIndex + 1}/$paragraphCount"
        } else {
            "0/0"
        }
        val paragraphSequence = chapterSequence * 100_000 + displayCueIndex.coerceAtLeast(0)
        val paragraphKey = playbackCueKey
            .takeIf { playbackCurrent && it.isNotBlank() }
            ?: "$chapterKey:${cue?.chapterPosition ?: paragraph?.chapterPosition ?: cueIndex}"
        val sentenceSourceText = playbackCueText
            .takeIf { playbackCurrent && it.isNotBlank() }
            ?: cue?.text
            ?: paragraph?.text
        val sentenceStart = playbackStart
            ?: cue?.chapterPosition
            ?: paragraph?.chapterPosition
            ?: 0
        val sentence = sentenceSourceText
            ?.focusSentenceAt(chapterStart - sentenceStart)
            ?: (0 to paragraphText)
        val focusText = FocusTextUi(
            key = "$paragraphKey:${sentence.first}:${sentence.second.hashCode()}",
            sequence = paragraphSequence * 1_000 + sentence.first.coerceAtLeast(0),
            text = sentence.second.ifBlank { paragraphText.ifBlank { "暂无当前段落" } }
        )
        val nearby = emptyList<ParagraphUi>()
        val textCues = model?.textCues.orEmpty()
        val sceneSegments = if (multiRoleEnabled) model?.sceneSegments.orEmpty() else emptyList()
        if (multiRoleEnabled &&
            model?.roleCacheReady == true &&
            roleStatusRunning &&
            (roleState == null ||
                    roleState?.bookUrl == ReadBook.book?.bookUrl &&
                    roleState?.chapterIndex == chapterSequence &&
                    roleState?.stage == AiReadAloudRoleState.STAGE_CURRENT)
        ) {
            roleStatusText = ""
            roleStatusRunning = false
            roleStatusError = false
            roleStatusUntil = 0L
            if (roleState?.running == true) {
                roleState = null
            }
        }
        val currentRoleState = roleState?.takeIf {
            multiRoleEnabled &&
                    it.stage == AiReadAloudRoleState.STAGE_CURRENT &&
                    it.bookUrl == ReadBook.book?.bookUrl &&
                    it.chapterIndex == chapterSequence
        }
        val currentRoleRunning = currentRoleState?.running == true || model?.roleCacheRunning == true
        val roleBlockingCurrentContent = multiRoleEnabled &&
                model?.roleCacheKey != null &&
                currentRoleRunning &&
                !model.roleCacheReady
        val speechRoute = SpeechRoute.fromTtsEngineValue(ReadAloud.ttsEngine)
        val currentSpeechItem = model?.speechItems?.getOrNull(displayCueIndex)
        val plannedRoute = currentSpeechItem?.route?.takeIf { it.isConfigured } ?: speechRoute
        val actualRoute = playbackActualRouteJson
            .takeIf { playbackCurrent && it.isNotBlank() }
            ?.let(SpeechRoute::fromJson)
            ?.takeIf { it.isConfigured }
            ?: plannedRoute
        val engineOptions = buildTtsEngineOptions()
        val actualEngineGroup = engineOptions.firstOrNull {
            it.group.engineType == actualRoute.engineType &&
                (it.group.engineValue == actualRoute.engineValue ||
                    (actualRoute.engineType == SpeechRoute.ENGINE_PLUGIN &&
                        it.group.engineValue.equals(actualRoute.engineValue, ignoreCase = true)))
        }?.group
        val actualEngineName = actualEngineGroup?.title ?: when (actualRoute.engineType) {
            SpeechRoute.ENGINE_HTTP -> actualRoute.engineValue.toLongOrNull()
                ?.let { runCatching { appDb.httpTTSDao.getName(it) }.getOrNull() }
                ?: "HTTP TTS"
            SpeechRoute.ENGINE_PLUGIN -> io.legado.app.help.readaloud.plugin.TtsPluginManager
                .findProvider(actualRoute.engineValue, includeDisabled = true)
                ?.descriptor?.displayName?.ifBlank { actualRoute.engineValue }
                ?: actualRoute.engineValue.ifBlank { "插件引擎" }
            else -> actualRoute.speakerName.ifBlank { "系统默认" }
        }
        val actualSpeakerName = actualRoute.speakerName
            .takeIf { actualRoute.toneID.isNotBlank() && it.isNotBlank() }
            .orEmpty()
        val actualPluginBaseSpeed = if (actualRoute.engineType == SpeechRoute.ENGINE_PLUGIN && actualRoute.toneID.isNotBlank()) {
            actualEngineGroup?.options?.firstOrNull { it.toneID == actualRoute.toneID }?.speed ?: 1.0f
        } else {
            1.0f
        }
        val speedResolution = SpeechSpeedManager.resolve(actualRoute)
        val isDirectSystemTts = actualRoute.engineType != SpeechRoute.ENGINE_HTTP &&
            actualRoute.engineType != SpeechRoute.ENGINE_PLUGIN
        val loudnessInfo = ReadAloudSpeakerLoudnessManager.infoFor(
            currentSpeechItem,
            actualRoute
        )
        val timerMinute = BaseReadAloudService.timeMinute
        val servicePlaying = playbackActualPlaying ?: BaseReadAloudService.isPlay()
        val roleEventVisible = multiRoleEnabled &&
                roleStatusText.isNotBlank() &&
                !roleDetailClosed &&
                (roleStatusRunning || roleStatusUntil > System.currentTimeMillis())
        return PlayerUiState(
            bookName = model?.bookName.orEmpty(),
            author = model?.author.orEmpty(),
            coverUrl = model?.coverUrl,
            sourceOrigin = model?.sourceOrigin,
            coverForcePath = model?.coverForcePath ?: false,
            coverAllowNameOverlay = model?.coverAllowNameOverlay,
            chapterTitle = model?.chapterTitle.orEmpty(),
            chapterIndexText = model?.chapterIndexText.orEmpty(),
            playing = servicePlaying,
            playbackPhase = playbackPhase,
            playbackBusy = playbackBuffering ||
                    playbackPhase == ReadAloudPlaybackState.PHASE_PREPARING ||
                    playbackPhase == ReadAloudPlaybackState.PHASE_BUFFERING,
            serviceRunning = BaseReadAloudService.isRun,
            timerMinute = timerMinute,
            progress = paragraphProgress,
            progressText = paragraphProgressText,
            paragraphText = paragraphText,
            paragraphIndex = if (cueIndex >= 0) cueIndex + 1 else 0,
            paragraphCount = paragraphCount,
            chapterIndex = chapterSequence.coerceAtLeast(0),
            chapterCount = model?.chapterCount ?: ReadBook.chapterSize.coerceAtLeast(chapterSequence + 1),
            ttsEngines = engineOptions,
            speechRoute = speechRoute,
            voiceBookUrl = ReadBook.book?.bookUrl,
            hasBookVoiceOverride = ReadBook.book?.readConfig?.ttsEngine != null,
            globalSpeechRoute = SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine),
            voiceSelectionBusy = voiceSelectionBusy,
            roleSheetOwner = model?.roleSheetOwner,
            roleSheetOccurrences = model?.roleSheetOccurrences.orEmpty(),
            roleSpeakingReceipt = currentRoleForDisplay(model),
            characterChapterConfirmed = multiRoleEnabled && model?.roleCacheReady == true,
            audioInfo = model?.audioInfo ?: AudioInfoUi(enabled = AppConfig.aiReadAloudBgmEnabled),
            nearbyParagraphs = nearby,
            textCues = textCues,
            sceneSegments = sceneSegments,
            currentCueIndex = displayCueIndex.coerceAtLeast(0),
            chapterKey = chapterKey,
            paragraphKey = paragraphKey,
            paragraphSequence = paragraphSequence,
            focusText = focusText,
            speechRate = AppConfig.ttsSpeechRatePercent,
            followSystemSpeechRate = AppConfig.ttsFlowSys,
            mode = effectiveMode,
            foregroundActive = foregroundActive && visibility == VISIBLE,
            expanded = expanded,
            opening = opening,
            panelPhase = panelPhase,
            readMenuVisible = readMenuVisible,
            readMenuAvoidBounds = readMenuAvoidBounds?.let(::RectF),
            openToken = openToken,
            roleStatusText = roleStatusText,
            roleStatusRunning = roleStatusRunning,
            roleStatusError = roleStatusError,
            roleStatusVisible = roleEventVisible && roleDetailCollapsed,
            roleDetailVisible = roleEventVisible && !roleDetailCollapsed,
            roleBlockingCurrentContent = roleBlockingCurrentContent,
            roleBlockingText = currentRoleState?.message
                ?.ifBlank { roleStatusText }
                ?.ifBlank { "当前章节角色分配中" }
                ?: "当前章节角色分配中",
            roleState = roleState.takeIf { multiRoleEnabled },
            multiRoleEnabled = multiRoleEnabled,
            speakerLoudnessEnabled = AppConfig.readAloudSpeakerLoudnessEnabled,
            speakerLoudnessGainPercent = (loudnessInfo.gain * 100f).roundToInt(),
            speakerLoudnessLearned = loudnessInfo.learned,
            speakerLoudnessLearnedCount = ReadAloudSpeakerLoudnessManager.learnedSpeakerCount(),
            actualRoute = actualRoute,
            actualRouteFallback = playbackCurrent && playbackActualRouteFallback,
            actualEngineName = actualEngineName,
            actualSpeakerName = actualSpeakerName,
            actualPluginBaseSpeed = actualPluginBaseSpeed,
            voiceSpeedCorrection = speedResolution.effectiveMultiplier,
            voiceSpeedSource = speedResolution.source,
            voiceSpeedFollowSystemBlocked = isDirectSystemTts && AppConfig.ttsFlowSys
        )
    }

    private fun PlayerChapterModel.indexForChapterPosition(chapterPosition: Int): Int {
        if (cuePositions.isEmpty()) return -1
        var low = 0
        var high = cuePositions.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val value = cuePositions[mid]
            when {
                value < chapterPosition -> low = mid + 1
                value > chapterPosition -> high = mid - 1
                else -> return mid
            }
        }
        return (low - 1).coerceIn(0, cuePositions.lastIndex)
    }

    private fun List<TextParagraph>.indexForChapterPosition(chapterPosition: Int): Int {
        if (isEmpty()) return -1
        var low = 0
        var high = lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val paragraph = this[mid]
            when {
                chapterPosition < paragraph.chapterPosition -> high = mid - 1
                chapterPosition > paragraph.chapterIndices.last -> low = mid + 1
                else -> return mid
            }
        }
        return (low - 1).coerceIn(0, lastIndex)
    }

    private fun List<TextParagraph>.nearbyParagraphs(
        currentIndex: Int,
        chapterKey: String,
        chapterSequence: Int
    ): List<ParagraphUi> {
        if (isEmpty() || currentIndex !in indices) return emptyList()
        val start = (currentIndex - 4).coerceAtLeast(0)
        val end = (currentIndex + 4).coerceAtMost(lastIndex)
        return (start..end).map { index ->
            val paragraph = this[index]
            ParagraphUi(
                index = index + 1,
                text = paragraph.text.cleanReadAloudText(),
                current = index == currentIndex,
                key = "$chapterKey:${paragraph.chapterPosition}:${paragraph.realNum}",
                sequence = chapterSequence * 100_000 + index
            )
        }
    }

    private fun List<ReadAloudCue>.nearbyCueParagraphs(
        currentIndex: Int,
        chapterKey: String,
        chapterSequence: Int
    ): List<ParagraphUi> {
        if (isEmpty() || currentIndex !in indices) return emptyList()
        val start = (currentIndex - 4).coerceAtLeast(0)
        val end = (currentIndex + 4).coerceAtMost(lastIndex)
        return (start..end).map { index ->
            val cue = this[index]
            ParagraphUi(
                index = index + 1,
                text = cue.text.cleanReadAloudText(),
                current = index == currentIndex,
                key = "$chapterKey:${cue.chapterPosition}:${cue.key}",
                sequence = chapterSequence * 100_000 + index
            )
        }
    }

    private fun List<ReadAloudCue>.toTextCueUi(
        chapterKey: String,
        chapterSequence: Int
    ): List<TextCueUi> {
        return mapIndexed { index, cue ->
            TextCueUi(
                index = index + 1,
                text = cue.text.cleanReadAloudText(),
                current = false,
                key = "$chapterKey:${cue.chapterPosition}:${cue.key}",
                sequence = chapterSequence * 100_000 + index,
                chapterPosition = cue.chapterPosition
            )
        }
    }

    private fun buildTtsEngineOptions(): List<TtsEngineUi> {
        val httpTtsList = runCatching { appDb.httpTTSDao.all }.getOrDefault(emptyList())
        val cacheKey = buildTtsEngineOptionsCacheKey(httpTtsList)
        if (ttsEngineOptionsCacheKey == cacheKey && ttsEngineOptionsCache.isNotEmpty()) {
            return ttsEngineOptionsCache
        }
        val currentRoute = SpeechRoute.fromTtsEngineValue(ReadAloud.ttsEngine)
        return SpeechVoiceCatalogRepository
            .allGroups(context, httpTtsList)
            .map { group ->
            TtsEngineUi(
                    title = group.title,
                    subtitle = group.subtitle,
                    value = group.engineValue,
                    selected = routeMatchesGroup(currentRoute, group),
                    key = group.key,
                    group = group
            )
        }.also {
            ttsEngineOptionsCacheKey = cacheKey
            ttsEngineOptionsCache = it
        }
    }

    private fun invalidateTtsEngineOptions() {
        ttsEngineOptionsCacheKey = ""
        ttsEngineOptionsCache = emptyList()
    }

    private fun buildTtsEngineOptionsCacheKey(httpTtsList: List<HttpTTS>): String {
        return buildString {
            append(ReadAloud.ttsEngine.orEmpty())
            httpTtsList.forEach { httpTts ->
                append('|')
                append(httpTts.id)
                append(':')
                append(httpTts.lastUpdateTime)
                append(':')
                append(httpTts.name.hashCode())
                append(':')
                append(httpTts.url.hashCode())
                append(':')
                append(MD5Utils.md5Encode(httpTts.speakersJson))
                append(':')
                append(MD5Utils.md5Encode(httpTts.emotionsJson))
            }
            append("|pluginCatalog=")
            append(io.legado.app.help.readaloud.plugin.TtsPluginManager.catalogVersion.value)
            append("|meta=")
            append(TtsEngineMetadataStore.version.value)
            append(':')
            append(io.legado.app.help.readaloud.plugin.TtsVoicePackRepository.safeAllEngines()
                .joinToString(";") { "${it.engineCode}:${it.updatedAt}" })
            append("|speakerGroups=")
            append(runCatching {
                val groups = appDb.readAloudSpeakerGroupDao.groups()
                    .joinToString(";") { "${it.id}:${it.name}:${it.enabled}:${it.updatedAt}" }
                val items = appDb.readAloudSpeakerGroupDao.items()
                    .joinToString(";") {
                        "${it.groupId}:${it.engineType}:${it.engineValue}:${it.speakerName}:${it.toneID}:${it.updatedAt}"
                    }
                MD5Utils.md5Encode("$groups\n$items")
            }.getOrDefault(""))
        }
    }

    private fun refreshTtsEngineOptions() {
        invalidateTtsEngineOptions()
        uiState = buildState(uiState.mode)
    }

    private fun buildAudioInfo(bookUrl: String?, chapterIndex: Int): AudioInfoUi {
        if (bookUrl.isNullOrBlank() || chapterIndex < 0) {
            return AudioInfoUi(enabled = AppConfig.aiReadAloudBgmEnabled)
        }
        val cached = runCatching {
            AiReadAloudBgmService.cachedAudioInfoForChapter(bookUrl, chapterIndex)
        }.getOrNull()
        val usage = runCatching {
            appDb.aiReadAloudUsageRecordDao
                .list(AiReadAloudUsageRecord.TYPE_AUDIO, bookUrl, limit = 80)
                .firstOrNull { it.chapterIndex == chapterIndex }
        }.getOrNull()
        val fingerprint = buildString {
            append(AppConfig.aiReadAloudBgmEnabled)
            append('|')
            append(cached?.cacheKey.orEmpty())
            append('|')
            append(cached?.status.orEmpty())
            append('|')
            append(cached?.assignmentCount ?: 0)
            append('|')
            append(cached?.soundEffectCount ?: 0)
            append('|')
            append(cached?.updatedAt ?: 0L)
            append('|')
            append(usage?.id ?: 0L)
            append('|')
            append(usage?.totalTokens ?: 0)
        }
        return AudioInfoUi(
            enabled = AppConfig.aiReadAloudBgmEnabled,
            cacheKey = cached?.cacheKey.orEmpty(),
            status = cached?.status.orEmpty(),
            bgmCount = cached?.assignmentCount ?: 0,
            soundEffectCount = cached?.soundEffectCount ?: 0,
            bgmNames = cached?.bgmTrackNames.orEmpty(),
            soundEffectNames = cached?.soundEffectTrackNames.orEmpty(),
            elapsedMillis = usage?.elapsedMillis ?: 0L,
            requestCount = usage?.requestCount ?: 0,
            inputTokens = usage?.inputTokens ?: 0,
            cachedInputTokens = usage?.cachedInputTokens ?: 0,
            outputTokens = usage?.outputTokens ?: 0,
            totalTokens = usage?.totalTokens ?: 0,
            error = usage?.error.orEmpty(),
            fingerprint = fingerprint
        )
    }

    private fun List<ReadAloudSpeechPlanItem>.toSceneSegmentUi(
        chapterKey: String
    ): List<SceneSegmentUi> {
        return map { item ->
            SceneSegmentUi(
                index = item.index,
                key = "$chapterKey:scene:${item.index}:${item.sourceCueIndex}:${item.sourceStart}:${item.sourceEnd}",
                text = item.cue.text.cleanReadAloudText(),
                roleType = item.roleType,
                characterId = item.characterId,
                characterName = item.characterName,
                avatar = item.avatar,
                emotionName = item.emotionName,
                leftSide = item.leftSide,
                narrator = item.narrator,
                current = false,
                chapterPosition = item.cue.chapterPosition
            )
        }
    }


    private fun String.focusSentenceAt(offset: Int): Pair<Int, String> {
        if (isBlank()) return 0 to ""
        val cursor = offset.coerceIn(0, lastIndex.coerceAtLeast(0))
        fun isBoundary(char: Char): Boolean {
            return char == '。' || char == '！' || char == '？' ||
                    char == '!' || char == '?' || char == ';' || char == '；' ||
                    char == '\n'
        }
        fun isClosingQuote(char: Char): Boolean {
            return char == '”' || char == '’' || char == '」' || char == '』' ||
                    char == ')' || char == '）' || char == ']' || char == '】'
        }
        var start = cursor
        while (start > 0 && !isBoundary(this[start - 1])) {
            start--
        }
        while (start < length && this[start].isWhitespace()) {
            start++
        }
        var end = cursor
        while (end < length && !isBoundary(this[end])) {
            end++
        }
        if (end < length) {
            end++
        }
        while (end < length && isClosingQuote(this[end])) {
            end++
        }
        val safeStart = start.coerceIn(0, end.coerceAtLeast(0))
        return safeStart to substring(safeStart, end.coerceIn(safeStart, length)).cleanReadAloudText()
    }

    private fun String.cleanReadAloudText(): String {
        return ReadAloudTextCleaner.cleanInlineText(this)
            .ifBlank { "暂无当前段落" }
    }
}

internal class PlayerFullBackDestination(val book: Book?, val openToken: Int) {
    override fun equals(other: Any?): Boolean = other is PlayerFullBackDestination &&
        book === other.book && openToken == other.openToken
    override fun hashCode(): Int = 31 * System.identityHashCode(book) + openToken
}
private data class PlayerSheetBackDestination(
    val full: PlayerFullBackDestination, val sheet: PlayerSheet, val openEpoch: Int
)
internal val PlayerSheetBackPreviewKey = SemanticsPropertyKey<PredictiveBackPreview>("PlayerSheetBackPreview")
internal val PlayerSheetBackReadyKey = SemanticsPropertyKey<Boolean>("PlayerSheetBackReady")
internal val PlayerFullBackPreviewKey = SemanticsPropertyKey<PredictiveBackPreview>("PlayerFullBackPreview")

@Composable
private fun ReadAloudPlayerContent(
    state: ReadAloudPlayerPanel.PlayerUiState,
    onClose: () -> Unit,
    onExpand: () -> Unit,
    onStop: () -> Unit,
    onPlayPause: () -> Unit,
    onModeChange: (ReadAloudPlayerPanel.DisplayMode) -> Unit,
    onOpenChapterList: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onChapterSelect: (String, Int) -> Unit,
    onOpenSettings: () -> Unit,
    onTimerChange: (Int) -> Unit,
    onEngineSelect: (SpeechSelectionRequest) -> Unit,
    onEngineSheetOpen: () -> Unit,
    onProgressSeek: (Float) -> Unit,
    onCueSelect: (Int) -> Unit,
    capsulePosition: CapsulePositionState,
    onCapsulePositionChange: (Float, Float) -> Unit,
    onCapsuleBounds: (RectF) -> Unit,
    capsuleStyle: ReadAloudCapsuleStyle,
    capsulePrimaryTone: ReadAloudCapsulePrimaryTone,
    inReaderSide: Int,
    inReaderYPercent: Int,
    capsuleFolded: Boolean,
    capsuleAutoFold: Boolean,
    capsuleInteractionVersion: Int,
    readerBgColor: Int,
    quickPopoverVisible: Boolean,
    glassSampleSource: ViewGroup?,
    readerLocalMaterialHost:io.legado.app.ui.widget.ReaderLocalMaterialHost?,
    isEpubMode: Boolean,
    fullBackPreview: PredictiveBackPreview,
    onFullBackPresentation: (Boolean, Boolean) -> Unit,
    onCapsuleFoldedChange: (Boolean) -> Unit,
    onCapsuleInteraction: () -> Unit,
    onToggleQuickPopover: () -> Unit,
    onDismissQuickPopover: () -> Unit,
    onPersistCapsulePosition: (Int, Int) -> Unit,
    onPopoverBounds: (RectF) -> Unit,
    onPrevParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onStepSpeechRate: (Int) -> Unit,
    onSetSpeechRate: (Int, Boolean) -> Unit,
    onCycleTimer: () -> Unit,
    onOpenCharacters: () -> Unit,
    onHideRoleDetail: () -> Unit,
    onOpenRoleDetail: () -> Unit,
    onDismissRoleStatus: () -> Unit,
    onRetryRoleAssignment: () -> Unit,
    onRoleSegmentAssign: (AiReadAloudRolePreviewSegment, String, Long, String) -> Unit,
    onOpenRoleDetailFromSheet: () -> Unit = {},
    onVoiceSpeedChanged: () -> Unit = {},
    rolePopupReturnOwner: RolePopupReturnOwner? = null
) {
    val context = LocalContext.current
    val palette = ReaderSheetStyle.resolve(context)
    val colors = rememberPlayerColors(palette)
    val density = LocalDensity.current
    var restoredRoleLocation by remember { mutableStateOf<RolePopupLocation?>(null) }
    var activeSheet by remember { mutableStateOf(PlayerSheet.None) }
    var sheetVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Consume only after the new composition is applied: the actual reader
        // chapter may have advanced while the profile Activity was foreground.
        val location = rolePopupReturnOwner?.consume(
            state.voiceBookUrl, state.chapterIndex, state.chapterKey,
            ReadBook.curTextChapter?.chapter?.url.orEmpty(),
            ReadBook.book?.bookUrl == state.voiceBookUrl && ReadBook.durChapterIndex == state.chapterIndex &&
                state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded
        )
        if (location != null) {
            restoredRoleLocation = location
            activeSheet = PlayerSheet.Characters
            sheetVisible = true
        }
    }
    LaunchedEffect(sheetVisible, activeSheet) {
        if (!sheetVisible || activeSheet != PlayerSheet.Characters) restoredRoleLocation = null
    }
    var chapterSheetOpenToken by remember { mutableIntStateOf(0) }
    var sheetBackEpoch by remember { mutableIntStateOf(0) }
    var fullBackSettled by remember(state.openToken) { mutableStateOf(false) }
    var sheetBackSettled by remember(state.openToken, sheetBackEpoch) { mutableStateOf(false) }
    val animateTextChanges = readerMotionEnabled(context, state.foregroundActive)
    val animatePanelChanges = readerMotionEnabled(LocalContext.current, state.foregroundActive)
    val panelSpatial = readerSpatialMotion(animatePanelChanges)
    val panelEffects = readerEffectsMotion(animatePanelChanges)
    var sceneFullscreen by remember { mutableStateOf(false) }
    var sceneFullscreenTopBarHeight by remember { mutableStateOf(0.dp) }
    var editingRoleSegment by remember { mutableStateOf<AiReadAloudRolePreviewSegment?>(null) }
    var voiceSpeedDialogTarget by remember { mutableStateOf<VoiceSpeedTarget?>(null) }
    var globalSpeedDialogVisible by remember { mutableStateOf(false) }
    val rateModalVisible = globalSpeedDialogVisible || voiceSpeedDialogTarget != null
    var coverContentVersion by remember { mutableIntStateOf(0) }
    val coverVersion = listOf(state.coverUrl, state.coverForcePath, state.sourceOrigin, colors, coverContentVersion)
    val fluidMoving = readerMotionEnabled(context, state.foregroundActive && state.playing)
    val sceneFullscreenActive = sceneFullscreen &&
            state.mode == ReadAloudPlayerPanel.DisplayMode.Scene &&
            state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded &&
            !state.roleBlockingCurrentContent
    // The player route, not an individual moving card, owns the current
    // Compose atmosphere/body producer. Keep its material lease until the
    // *actual* exit finishes (including interrupted/reversed entrances).
    val fullPanelRequested = state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded
    val fullVisibility = remember { MutableTransitionState(fullPanelRequested) }
        .apply { targetState = fullPanelRequested }
    val sheetPanelRequested = fullPanelRequested && sheetVisible && activeSheet != PlayerSheet.None
    val sheetVisibility = remember { MutableTransitionState(sheetPanelRequested) }
        .apply { targetState = sheetPanelRequested }
    val fullMaterialPresent = playerMaterialRoutePresent(
        fullVisibility.currentState, fullVisibility.targetState, fullVisibility.isIdle
    )
    val sheetMaterialPresent = activeSheet != PlayerSheet.None && playerMaterialRoutePresent(
        sheetVisibility.currentState, sheetVisibility.targetState, sheetVisibility.isIdle
    )
    val backdropOwner = when {
        !state.foregroundActive || !fullMaterialPresent ||
            sceneFullscreenActive || state.roleDetailVisible || editingRoleSegment != null -> PlayerBackdropOwner.NONE
        rateModalVisible -> PlayerBackdropOwner.MODAL
        sheetMaterialPresent -> PlayerBackdropOwner.SHEET
        else -> PlayerBackdropOwner.DOCK
    }
    val dockGlass = rememberUiGlassSurface(UiGlassSurface.PLAYER_DOCK)
    val sheetGlass = rememberUiGlassSurface(UiGlassSurface.PLAYER_SHEET)
    val readerOpacityPercent = dockGlass.opacityPercent
    val liveBase = backdropOwner != PlayerBackdropOwner.NONE
    val dockRequested = liveBase && dockGlass.strength != UiGlassBlurStrength.OFF && dockGlass.opacityPercent < 100
    val sheetRequested = liveBase && sheetMaterialPresent &&
        sheetGlass.strength != UiGlassBlurStrength.OFF && sheetGlass.opacityPercent < 100
    val modalRequested = liveBase && rateModalVisible &&
        sheetGlass.strength != UiGlassBlurStrength.OFF && sheetGlass.opacityPercent < 100
    val divisor = listOf(dockRequested, sheetRequested, modalRequested).count { it }.coerceAtLeast(1)
    val dockHandle = rememberPlayerBackdrop(if (dockRequested) PlayerBackdropOwner.DOCK else PlayerBackdropOwner.NONE,
        dockGlass.opacityPercent, dockGlass.strength, divisor, leadingFeatherDp = 18f)
    val sheetHandle = rememberPlayerBackdrop(if (sheetRequested) PlayerBackdropOwner.SHEET else PlayerBackdropOwner.NONE,
        sheetGlass.opacityPercent, sheetGlass.strength, divisor)
    val rateBackdrop = rememberPlayerBackdrop(if (modalRequested) PlayerBackdropOwner.MODAL else PlayerBackdropOwner.NONE,
        sheetGlass.opacityPercent, sheetGlass.strength, divisor)
    var bodySourceRevision by remember { mutableIntStateOf(0) }
    val sceneFullscreenTopInset = if (sceneFullscreenActive) {
        (sceneFullscreenTopBarHeight + 8.dp).coerceAtLeast(58.dp)
    } else {
        0.dp
    }
    LaunchedEffect(state.mode, state.panelPhase, state.roleBlockingCurrentContent) {
        if (state.mode != ReadAloudPlayerPanel.DisplayMode.Scene ||
            state.panelPhase != ReadAloudPlayerPanel.PanelPhase.Expanded ||
            state.roleBlockingCurrentContent
        ) {
            sceneFullscreen = false
        }
    }
    LaunchedEffect(sceneFullscreenActive) {
        if (sceneFullscreenActive) {
            sheetVisible = false
        }
    }
    PlayerBackHandler(enabled = sceneFullscreenActive) {
        sceneFullscreen = false
    }
    LaunchedEffect(state.panelPhase) {
        if (state.panelPhase != ReadAloudPlayerPanel.PanelPhase.Expanded) {
            sheetVisible = false
            activeSheet = PlayerSheet.None
            globalSpeedDialogVisible = false
            voiceSpeedDialogTarget = null
        }
    }
    val noHigherPlayerRoute = !sceneFullscreenActive && !state.roleDetailVisible &&
        !globalSpeedDialogVisible && voiceSpeedDialogTarget == null && editingRoleSegment == null
    val expandedRoute = state.foregroundActive && state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded
    val sheetRoute = sheetVisible && activeSheet != PlayerSheet.None && expandedRoute && noHigherPlayerRoute
    val sheetDestination = PlayerSheetBackDestination(PlayerFullBackDestination(ReadBook.book, state.openToken),
        activeSheet, sheetBackEpoch)
    // Keep one actual window registration across sheet replacements, including
    // the disabled state; the pinned AndroidX dispatcher can deliver an old
    // terminal to the same registered callback without backing out of the player.
    val sheetBackPreview = AppPredictiveBackHandler(
        enabled = sheetRoute, destinationKey = sheetDestination,
        motionEnabled = sheetBackSettled && animatePanelChanges,
        onBack = {
            if (sheetRoute && sheetVisible && activeSheet == sheetDestination.sheet &&
                sheetBackEpoch == sheetDestination.openEpoch &&
                ReadBook.book === sheetDestination.full.book) sheetVisible = false
        })
    // Read the animation receipt during composition. The child completing
    // its transition must invalidate this publication, including on reopen.
    val fullBackPresentationEligible = expandedRoute && noHigherPlayerRoute && !sheetVisible
    val fullBackPresentationSettled = expandedRoute && fullBackSettled && animatePanelChanges
    SideEffect {
        onFullBackPresentation(fullBackPresentationEligible, fullBackPresentationSettled)
    }
    val backActionBlocked by rememberUpdatedState(sheetBackPreview.active || fullBackPreview.active)
    val sheetEnter = if (animatePanelChanges) {
        fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(240, easing = FastOutSlowInEasing)) { height -> height / 6 } +
                expandVertically(
                    animationSpec = tween(260, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top
                )
    } else {
        fadeIn(tween(1)) + expandVertically(tween(1), expandFrom = Alignment.Top)
    }
    val sheetExit = if (animatePanelChanges) {
        shrinkVertically(
            animationSpec = tween(240, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top
        ) +
                slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { height -> height / 8 } +
                fadeOut(tween(170, easing = FastOutSlowInEasing))
    } else {
        shrinkVertically(tween(1), shrinkTowards = Alignment.Top) + fadeOut(tween(1))
    }
    Box(modifier = Modifier.fillMaxSize()
        .then(if (io.legado.app.BuildConfig.DEBUG) Modifier.semantics {
            this[PlayerFullBackPreviewKey] = fullBackPreview
            this[PlayerSheetBackPreviewKey] = sheetBackPreview
            this[PlayerSheetBackReadyKey] = sheetRoute && sheetBackSettled
        } else Modifier)
        .then(if (backActionBlocked) Modifier.semantics { hideFromAccessibility() }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            } else Modifier)) {
        AnimatedVisibility(
            visibleState = fullVisibility,
            modifier = Modifier.then(if (fullBackPreview.active) Modifier.graphicsLayer {
                alpha = 1f - fullBackPreview.progress
            } else Modifier),
            enter = slideInVertically(animationSpec = panelSpatial) { it } + fadeIn(panelEffects),
            exit = slideOutVertically(animationSpec = panelSpatial) { it } + fadeOut(panelEffects)
        ) {
            val actualFullBackSettled = expandedRoute && transition.currentState == EnterExitState.Visible &&
                transition.targetState == EnterExitState.Visible && !transition.isRunning
            SideEffect { fullBackSettled = actualFullBackSettled }
            // Both the producer and dock move under this route's common
            // translation. Geometry/coverage/current capture validity are
            // checked at the actual draw by LegadoBackdrop; animation alone
            // must not evict a valid source. Missing or out-of-bounds samples
            // still fail closed, with the existing contrast-safe surface.
            val backdrop = dockHandle
            val sheetBackdrop = sheetHandle
            val modalSource = rateBackdrop
            val dockGeometry=remember{PlayerDockGeometry()}
            val exposedRegion=dockGeometry.region.takeIf{backdrop!=null}
            Box(modifier = Modifier.fillMaxSize()
                .then(if (rateModalVisible) Modifier.semantics { hideFromAccessibility() } else Modifier)) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val inset = WindowInsets.safeDrawing.asPaddingValues()
            val direction = LocalLayoutDirection.current
            val viewportWidth = (maxWidth - inset.calculateLeftPadding(direction) -
                inset.calculateRightPadding(direction)).coerceAtLeast(1.dp)
            val viewportHeight = (maxHeight - inset.calculateTopPadding() -
                inset.calculateBottomPadding()).coerceAtLeast(1.dp)
            val landscape = viewportWidth > viewportHeight
            val short = viewportHeight < 660.dp
            val veryShort = viewportHeight < 560.dp
            val sidePadding = if (landscape) 16.dp else if (viewportWidth < 360.dp) 12.dp else 16.dp
            val bottomPadding = if (veryShort) 8.dp else 12.dp
            val dockSidePadding = if (viewportWidth < 360.dp) 10.dp else 12.dp
            var headerHeight by remember { mutableStateOf(0.dp) }
            val dockVisibility = remember { MutableTransitionState(!sceneFullscreenActive) }
                .apply { targetState = !sceneFullscreenActive }
            var measuredControlsHeight by remember { mutableStateOf(0.dp) }
            val measuredDock = dockGeometry.region
            val dockUnderlap = playerGlassBodyUnderlap(measuredControlsHeight,
                landscape || veryShort || AppConfig.isEInkMode || !dockVisibility.currentState ||
                    !dockVisibility.isIdle || sceneFullscreenActive || viewportHeight - measuredControlsHeight <= 200.dp ||
                    state.roleBlockingCurrentContent || state.mode == ReadAloudPlayerPanel.DisplayMode.Immersive ||
                    readerOpacityPercent == 100 || dockGlass.strength == UiGlassBlurStrength.OFF ||
                    (backdrop == null && backdropOwner != PlayerBackdropOwner.SHEET && backdropOwner != PlayerBackdropOwner.MODAL))
            val materialFade = dockUnderlap > 0.dp
            // Sheet/modal owns the sole live recorder. Retire dock optics as
            // before, but keep a safe approximate resting palette instead of
            // instantly flashing to the plain white opaque native material.
            val modalDockContinuity = dockRequested && backdrop == null && (sheetBackdrop != null || modalSource != null)
            val continuityTone = remember(colors, measuredDock != null, readerOpacityPercent) {
                playerDockContinuityColor(colors, measuredDock != null, readerOpacityPercent)
            }
            val dockSurface = if (modalDockContinuity) continuityTone else colors.panelStrong

            val dockColors = if (dockHandle != null) remember(colors, readerOpacityPercent) {
                playerRealGlassControlColors(colors, readerOpacityPercent)
            } else colors
            // Same inputs/solver as the actual material. The draw receipt
            // separately records if this candidate tint really had a sample.
            val dockTintForDebug = if (io.legado.app.BuildConfig.DEBUG)
                remember(dockSurface,dockColors,readerOpacityPercent) {
                    safeBackdropTint(dockSurface.copy(alpha=1f),
                        listOf(dockColors.primaryText,dockColors.secondaryText),.44f,
                        listOf(dockColors.accent),listOf(Color.Black,Color.White),readerOpacityPercent)?.toArgb()
                } else null
            val controls: @Composable () -> Unit = {
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .legadoBackdropInteraction(backdrop)
                        .testTag("player-control-dock")
                        .playerDockPresentation(dockUnderlap,modalDockContinuity,dockSurface,continuityTone)
                        .playerDockPalette(dockColors)
                        .then(dockGeometry.dockModifier())
                        .onSizeChanged { size ->
                            measuredControlsHeight = with(density) { size.height.toDp() }
                        }
                ) {
                    // The material-only sibling can fail closed on a genuinely
                    // software DrawScope without suppressing native controls.
                    LegadoBackdropLayer(
                        modifier = Modifier.matchParentSize().playerDockGlassMaterial(materialFade, dockSurface)
                            .smoothPlayerBackdropAcquisition(backdrop, RoundedCornerShape(28.dp),
                                continuityTone, replaceMissingSurface = true,
                                debugDivisor = if (io.legado.app.BuildConfig.DEBUG) divisor else null,
                                debugOpacity = if (io.legado.app.BuildConfig.DEBUG) readerOpacityPercent else null,
                                debugSurfaceArgb = if (io.legado.app.BuildConfig.DEBUG) dockSurface.toArgb() else null,
                                debugTintArgb = dockTintForDebug),
                        backdrop = backdrop,
                        shape = RoundedCornerShape(28.dp),
                        containerColor = dockSurface,
                        foregrounds = listOf(dockColors.primaryText, dockColors.secondaryText),
                        controlForegrounds = listOf(dockColors.accent),
                        sourceBackgrounds = listOf(Color.Black, Color.White),
                        readerOpacityPercent = readerOpacityPercent,
                        highlightEnabled = false, leadingFeatherEnabled = materialFade
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        MinimalProgress(state, dockColors, { if (!backActionBlocked) onProgressSeek(it) })
                        QuickSpeedStrip(
                            state = state,
                            colors = dockColors,
                            globalEditing = globalSpeedDialogVisible,
                            correctionEditing = voiceSpeedDialogTarget != null,
                            onOpenGlobalSpeed = { if (!backActionBlocked) { voiceSpeedDialogTarget = null; globalSpeedDialogVisible = true } },
                            onOpenVoiceSpeed = voiceSpeed@ {
                                if (backActionBlocked) return@voiceSpeed
                                globalSpeedDialogVisible = false
                                voiceSpeedDialogTarget = VoiceSpeedTarget(
                                    route = state.actualRoute,
                                    engineName = state.actualEngineName,
                                    speakerName = state.actualSpeakerName,
                                    isFallback = state.actualRouteFallback,
                                    isDirectSystemTts = state.actualRoute.engineType != SpeechRoute.ENGINE_HTTP &&
                                        state.actualRoute.engineType != SpeechRoute.ENGINE_PLUGIN,
                                    pluginBaseSpeed = state.actualPluginBaseSpeed
                                )
                            }
                        )
                        PlayerControlDock(
                            state = state,
                            colors = dockColors,
                            readerPrimaryAccent = colors.accent to colors.accentText,
                            compact = landscape || veryShort,
                            backdrop = backdrop,
                            exposedDock=exposedRegion!=null,
                            readerOpacityPercent=readerOpacityPercent,
                            modalContinuity=modalDockContinuity,
                            activeSheet = if (sheetVisible) activeSheet else PlayerSheet.None,
                            onSheetChange = sheetChange@ { sheet ->
                                if (backActionBlocked) return@sheetChange
                                if (sheetVisible && activeSheet == sheet) {
                                    sheetVisible = false
                                } else {
                                    if (sheet == PlayerSheet.Engine) onEngineSheetOpen()
                                    if (sheet == PlayerSheet.Chapter) chapterSheetOpenToken++
                                    sheetBackEpoch++
                                    activeSheet = sheet
                                    sheetVisible = true
                                }
                            },
                            onPlayPause = { if (!backActionBlocked) onPlayPause() },
                            onPreviousChapter = { if (!backActionBlocked) onPreviousChapter() },
                            onNextChapter = { if (!backActionBlocked) onNextChapter() },
                            onOpenChapterList = { if (!backActionBlocked) onOpenChapterList() }
                        )
                    }
                }
            }

            // Exactly one actual base renderer: atmosphere and body. Dock/sheet
            // are subsequent siblings, never recursively recorded by their own handle.
            val baseBackdrops = listOfNotNull(backdrop, sheetBackdrop, modalSource)
            // Measure the independent controls first, then the recorded base.
            // Their measured height is available in the same layout pass, even
            // on an eInk/software/no-animation initial mount or theme change.
            // Placement order remains base then controls to avoid recursion.
            Layout(modifier = Modifier.fillMaxSize(), content = {
            Box(Modifier.fillMaxSize().playerBackdropOwner(backdropOwner)
                .playerBackdropRegions(baseBackdrops)
                .then(if (rateModalVisible) Modifier.testTag("player-rate-modal-source") else Modifier)
                .legadoBackdropSources(baseBackdrops,
                    sourceVersion = playerBodyBackdropVersion(state, coverVersion, bodySourceRevision, exposedRegion),
                    animated = fluidMoving && !sceneFullscreenActive)) {
                SharedPlayerAtmosphere(
                    state = PlayerAtmosphereInput(state.coverUrl, state.sourceOrigin, state.coverForcePath, state.foregroundActive, state.playing),
                    colors = colors, animateFluid = !sceneFullscreenActive,
                    onCoverChanged = { coverContentVersion++ },dockGeometry=dockGeometry,exposedRegion=exposedRegion)
                CompositionLocalProvider(LocalPlayerBodySourceChanged provides { if (baseBackdrops.isNotEmpty()) bodySourceRevision++ }) {
            Column(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = bottomPadding),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedVisibility(
                    visible = !sceneFullscreenActive,
                    enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                            expandVertically(tween(180, easing = FastOutSlowInEasing)),
                    exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) +
                            fadeOut(tween(140, easing = FastOutSlowInEasing))
                ) {
                    Column(Modifier.onGloballyPositioned { headerHeight = with(density) { it.size.height.toDp() } }, horizontalAlignment = Alignment.CenterHorizontally) {
                        MinimalHeader(
                            mode = state.mode,
                            multiRoleEnabled = state.multiRoleEnabled,
                            colors = colors,
                            onClose = { if (!backActionBlocked) onClose() },
                            onOpenSettings = { if (!backActionBlocked) onOpenSettings() },
                            onModeChange = modeChange@ {
                                if (backActionBlocked) return@modeChange
                                sheetVisible = false
                                if (it == state.mode && it == ReadAloudPlayerPanel.DisplayMode.Scene) {
                                    sceneFullscreen = true
                                } else {
                                    sceneFullscreen = false
                                    onModeChange(it)
                                }
                            }
                        )
                        Box(Modifier.padding(horizontal = sidePadding)) {
                            RoleAssignmentStatus(state = state, colors = colors,
                                onOpen = { if (!backActionBlocked) onOpenRoleDetail() })
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
                if (landscape) {
                    // A separate control column frees vertical room for the text in split screen/landscape.
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = sidePadding),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LandscapePlayerBody(
                            state = state,
                            colors = colors,
                            short = short,
                            sceneFullscreen = sceneFullscreenActive,
                            sceneFullscreenTopInset = sceneFullscreenTopInset,
                            animateTextChanges = animateTextChanges,
                            onCueSelect = { if (!backActionBlocked) onCueSelect(it) },
                            onSwipeModeChange = { mode -> if (!backActionBlocked) { sheetVisible=false; sceneFullscreen=false; onModeChange(mode) } },
                            swipeEnabled = !sheetVisible && !sceneFullscreenActive && !state.roleDetailVisible &&
                                !globalSpeedDialogVisible && voiceSpeedDialogTarget == null && editingRoleSegment == null &&
                                state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded && state.foregroundActive && !AppConfig.isEInkMode,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        if (!sceneFullscreenActive) {
                            val controlsWidth = (viewportWidth * 0.42f).coerceAtMost(320.dp)
                            Spacer(Modifier.width(controlsWidth).fillMaxHeight())
                        }
                    }
                } else {
                    PortraitPlayerBody(
                        state = state,
                        colors = colors,
                        short = short,
                        veryShort = veryShort,
                        sceneFullscreen = sceneFullscreenActive,
                        sceneFullscreenTopInset = sceneFullscreenTopInset,
                        animateTextChanges = animateTextChanges,
                        onCueSelect = { if (!backActionBlocked) onCueSelect(it) },
                        onSwipeModeChange = { mode -> if (!backActionBlocked) { sheetVisible=false; sceneFullscreen=false; onModeChange(mode) } },
                        swipeEnabled = !sheetVisible && !sceneFullscreenActive && !state.roleDetailVisible &&
                                !globalSpeedDialogVisible && voiceSpeedDialogTarget == null && editingRoleSegment == null &&
                                state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Expanded && state.foregroundActive && !AppConfig.isEInkMode,
                        dockUnderlap = dockUnderlap,
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = sidePadding)
                            .playerDockUnderlapBody(dockUnderlap, 28.dp, sidePadding-dockSidePadding)
                    )
                    // Reserve the real measured control height; the body modifier
                    // extends its draw/scroll viewport beneath this existing space.
                    if (dockVisibility.currentState || dockVisibility.targetState)
                        Spacer(Modifier.layout { measurable, constraints ->
                            // Read in measurement, not composition. The dock is
                            // already measured by the parent Layout in this pass.
                            val reserved = measuredControlsHeight.roundToPx()
                                .coerceIn(constraints.minHeight, constraints.maxHeight)
                            val spacer = measurable.measure(constraints.copy(
                                minHeight = reserved, maxHeight = reserved))
                            layout(spacer.width, spacer.height) { spacer.placeRelative(0, 0) }
                        })
                }
            }
                }
            }
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(bottom = bottomPadding)) {
                if (landscape) {
                    if (!sceneFullscreenActive) {
                        Box(Modifier.align(Alignment.CenterEnd)
                            .padding(top = headerHeight, end = sidePadding)
                            .width((viewportWidth * 0.42f).coerceAtMost(320.dp))
                            .fillMaxHeight().verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center) { controls() }
                    }
                } else {
                    AnimatedVisibility(visibleState = dockVisibility,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                            expandVertically(tween(180, easing = FastOutSlowInEasing)),
                        exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) +
                            fadeOut(tween(140, easing = FastOutSlowInEasing))) {
                        Box(Modifier.padding(horizontal = dockSidePadding)) { controls() }
                    }
                }
            }
            }) { measurables, constraints ->
                val dockOverlay = measurables[1].measure(constraints)
                val base = measurables[0].measure(constraints)
                layout(base.width, base.height) {
                    base.placeRelative(0, 0)
                    dockOverlay.placeRelative(0, 0)
                }
            }
            if (sheetVisible && activeSheet != PlayerSheet.None) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(activeSheet) {
                            detectTapGestures {
                                if (!backActionBlocked) sheetVisible = false
                            }
                        }
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(
                        start = sidePadding,
                        end = sidePadding,
                        bottom = ReadAloudPanelLayout.sheetBottomGap(
                            viewportHeightDp = viewportHeight.value,
                            controlsHeightDp = measuredControlsHeight.value,
                            bottomPaddingDp = bottomPadding.value,
                            landscape = landscape
                        ).dp
                    ),
                contentAlignment = if (landscape) Alignment.BottomEnd else Alignment.BottomCenter
            ) {
                AnimatedVisibility(
                    visibleState = sheetVisibility,
                    modifier = Modifier.then(if (sheetBackPreview.active) Modifier.graphicsLayer {
                        alpha = 1f - sheetBackPreview.progress
                    } else Modifier),
                    enter = sheetEnter,
                    exit = sheetExit
                ) {
                    val actualSheetBackSettled = sheetRoute && transition.currentState == EnterExitState.Visible &&
                        transition.targetState == EnterExitState.Visible && !transition.isRunning
                    SideEffect { sheetBackSettled = actualSheetBackSettled }
                    PlayerSheetPanel(
                        sheet = activeSheet,
                        // Keep the same material lease through actual enter/exit.
                        // The bounded recorder admits only covered, current
                        // geometry; no old screenshot or relaxed guard.
                        backdrop = sheetBackdrop,
                        state = state,
                        colors = if (sheetHandle != null) remember(colors, sheetGlass.opacityPercent) {
                            playerRealGlassControlColors(colors, sheetGlass.opacityPercent)
                        } else colors,
                        readerOpacityPercent = sheetGlass.opacityPercent,
                        onOpenChapterList = { if (!backActionBlocked) onOpenChapterList() },
                        chapterOpenToken = chapterSheetOpenToken,
                        chapterSheetVisible = sheetVisible && activeSheet == PlayerSheet.Chapter,
                        onChapterSelect = { expectedBookUrl, index ->
                            if (!backActionBlocked) {
                                sheetVisible = false
                                onChapterSelect(expectedBookUrl, index)
                            }
                        },
                        onTimerChange = { if (!backActionBlocked) onTimerChange(it) },
                        onEngineSelect = { if (!backActionBlocked) onEngineSelect(it) },
                        onOpenVoiceManagement = {
                            if (!backActionBlocked) {
                                sheetVisible = false
                                AudioResourceManagementActivity.start(context, AudioResourceManagementActivity.Section.HOME)
                            }
                        },
                        onOpenCharacters = { if (!backActionBlocked) onOpenCharacters() },
                        onRetryRoleAssignment = { if (!backActionBlocked) onRetryRoleAssignment() },
                        onOpenRoleDetailFromSheet = { if (!backActionBlocked) onOpenRoleDetailFromSheet() },
                        rolePopupReturnOwner = rolePopupReturnOwner,
                        rolePopupLocation = restoredRoleLocation,
                        roleActionAllowed = { !backActionBlocked },
                        modifier = if (landscape) Modifier.widthIn(max = (viewportWidth * 0.60f).coerceAtMost(520.dp)) else Modifier
                    )
                }
            }
            AnimatedVisibility(
                visible = sceneFullscreenActive,
                enter = fadeIn(tween(160, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(130, easing = FastOutSlowInEasing))
            ) {
                SceneFullscreenTopBar(
                    title = state.chapterTitle,
                    colors = colors,
                    onExit = { sceneFullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = inset.calculateTopPadding())
                        .onGloballyPositioned { coordinates ->
                            sceneFullscreenTopBarHeight = with(density) {
                                coordinates.size.height.toDp()
                            }
                        }
                )
            }
        }
    }
        }
        AnimatedVisibility(
            visible = state.panelPhase == ReadAloudPlayerPanel.PanelPhase.Collapsed &&
                state.serviceRunning,
            enter = if (AppConfig.isEInkMode) {
                fadeIn(tween(0))
            } else {
                fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                    scaleIn(initialScale = 0.90f, animationSpec = tween(220, easing = FastOutSlowInEasing))
            },
            exit = if (AppConfig.isEInkMode) {
                fadeOut(tween(0))
            } else {
                fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                    scaleOut(targetScale = 0.92f, animationSpec = tween(150, easing = FastOutSlowInEasing))
            }
        ) {
            ReadAloudInReaderCapsuleOverlay(
                state = state,
                style = capsuleStyle,
                primaryTone = capsulePrimaryTone,
                readerBgArgb = readerBgColor,
                side = inReaderSide,
                yPercent = inReaderYPercent,
                folded = capsuleFolded,
                autoFold = capsuleAutoFold,
                interactionVersion = capsuleInteractionVersion,
                quickPopoverVisible = quickPopoverVisible,
                glassSampleSource = glassSampleSource,
                readerLocalMaterialHost = readerLocalMaterialHost,
                isEpubMode = isEpubMode,
                onFoldedChange = onCapsuleFoldedChange,
                onInteraction = onCapsuleInteraction,
                onToggleQuickPopover = onToggleQuickPopover,
                onDismissQuickPopover = onDismissQuickPopover,
                onPersistPosition = onPersistCapsulePosition,
                onCapsuleBounds = onCapsuleBounds,
                onPopoverBounds = onPopoverBounds,
                onExpand = onExpand,
                onPlayPause = onPlayPause,
                onStop = onStop,
                onPrevParagraph = onPrevParagraph,
                onNextParagraph = onNextParagraph,
                onOpenSettings = onOpenSettings,
                onStepSpeechRate = onStepSpeechRate,
                onCycleTimer = onCycleTimer
            )
        }
        RoleAssignmentProgressDialog(
            state = state,
            colors = colors,
            onHide = onHideRoleDetail,
            onDismiss = onDismissRoleStatus,
            onRetry = onRetryRoleAssignment,
            onEditSegment = { editingRoleSegment = it }
        )
        if (globalSpeedDialogVisible) {
            GlobalSpeechRateDialog(
                rate = state.speechRate, followSystem = state.followSystemSpeechRate,
                onApply = onSetSpeechRate, onDismiss = { globalSpeedDialogVisible = false }, route = state.actualRoute,
                inlineHost = true, inlineBackdrop = rateBackdrop
            )
        }
        voiceSpeedDialogTarget?.let { lockedTarget ->
            VoiceSpeedCorrectionDialog(
                target = lockedTarget,
                onDismiss = { voiceSpeedDialogTarget = null },
                onChanged = onVoiceSpeedChanged,
                inlineHost = true, inlineBackdrop = rateBackdrop
            )
        }
        editingRoleSegment?.let { segment ->
            RoleSegmentEditDialog(
                state = state,
                segment = segment,
                colors = colors,
                onDismiss = { editingRoleSegment = null },
                onSave = { roleType, characterId, characterName ->
                    editingRoleSegment = null
                    onRoleSegmentAssign(segment, roleType, characterId, characterName)
                }
            )
        }
    }
}

/**
 * The real modal source is the already-visible player, not another rendering or
 * synthetic backdrop. A paused player is static until a meaningful visual input
 * changes; source revisions do not follow a timer/consumer/slider-draft clock.
 * The source recorder still imposes the existing CENTER region, margin and pixel
 * budget. Only the active modal uses this projection; it is never logged/stored.
 */
private val LocalPlayerBodySourceChanged = compositionLocalOf<() -> Unit> { {} }

/** An interrupted entrance can reverse with both states false while its
 * visual transition is still running. Do not retire a source until it is idle. */
internal fun playerMaterialRoutePresent(
    currentVisible: Boolean, targetVisible: Boolean, idle: Boolean
): Boolean = currentVisible || targetVisible || !idle

private fun playerBodyBackdropVersion(state: ReadAloudPlayerPanel.PlayerUiState, cover: Any,
    scrollRevision: Int, geometry: Any?): List<Any?> = listOf(cover, geometry, scrollRevision,
    state.mode, state.bookName, state.author, state.coverAllowNameOverlay, state.chapterTitle,
    state.chapterKey, state.paragraphKey, state.paragraphText, state.currentCueIndex,
    state.focusText, state.nearbyParagraphs, state.textCues, state.sceneSegments,
    state.multiRoleEnabled, state.roleBlockingCurrentContent, state.roleBlockingText)

private fun playerRateBackdropVersion(state: ReadAloudPlayerPanel.PlayerUiState,
    coverVersion: Any, sheet: PlayerSheet, sheetVisible: Boolean): List<Any?> = listOf(
    coverVersion, state.mode, state.bookName, state.author, state.coverAllowNameOverlay,
    state.chapterTitle, state.chapterIndexText, state.chapterKey, state.paragraphKey,
    state.paragraphText, state.paragraphIndex, state.paragraphCount, state.paragraphSequence,
    state.currentCueIndex, state.focusText, state.nearbyParagraphs, state.textCues, state.sceneSegments,
    state.playing, state.playbackBusy, state.playbackPhase, state.progress, state.progressText,
    state.chapterIndex, state.chapterCount, state.timerMinute, state.speechRate,
    state.followSystemSpeechRate, state.voiceSpeedCorrection, state.voiceSpeedSource,
    state.voiceSpeedFollowSystemBlocked, state.actualRouteFallback, state.actualEngineName, state.actualSpeakerName,
    state.multiRoleEnabled, state.roleStatusText, state.roleStatusVisible, state.roleStatusRunning,
    state.roleStatusError, state.roleBlockingCurrentContent, state.roleBlockingText,
    sheet, sheetVisible, if (sheetVisible) state.chapterPreview else null,
    if (sheetVisible) state.ttsEngines else null, if (sheetVisible) state.characterPreview else null
)

private enum class PlayerSheet {
    None,
    Chapter,
    Timer,
    Engine,
    Characters
}

private data class LyricsTarget(
    val key: String,
    val sequence: Int,
    val paragraphs: List<ReadAloudPlayerPanel.ParagraphUi>
)

internal data class PlayerColors(
    val night: Boolean,
    val background: Color,
    val panel: Color,
    val panelStrong: Color,
    val panelBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val subtleText: Color,
    val accent: Color,
    val accentText: Color,
    val fluidA: Color,
    val fluidB: Color,
    val fluidC: Color
) {
    val selectedSurface: Color
        get() = Color(PlayerControlTones.surface(panel.toArgb(), accent.toArgb()))
    val selectedInk: Color
        get() = Color(PlayerControlTones.ink(primaryText.toArgb(), selectedSurface.toArgb()))
    val primaryControlSurface: Color
        get() = Color(PlayerControlTones.surface(panelStrong.toArgb(), accent.toArgb(), 0.28f))
    val primaryControlInk: Color
        get() = Color(PlayerControlTones.ink(primaryText.toArgb(), primaryControlSurface.toArgb()))
    val selectionOutline: Color
        get() = Color(PlayerControlTones.ink(accent.toArgb(), selectedSurface.toArgb()))
}

internal data class CapsulePositionState(
    val x: Float? = null,
    val y: Float? = null
)

internal const val READ_ALOUD_CAPSULE_WIDTH_DP = 146
internal const val READ_ALOUD_CAPSULE_HEIGHT_DP = 54

private data class PendingTtsEngineSwitch(
    val wasPlaying: Boolean,
    val pageIndex: Int,
    val startPos: Int,
    val bookUrl: String?,
    val chapterIndex: Int
)

private data class PlayerChapterModel(
    val key: String,
    val bookName: String,
    val author: String,
    val coverUrl: String?,
    val sourceOrigin: String?,
    val coverForcePath: Boolean,
    val coverAllowNameOverlay: Boolean,
    val chapterTitle: String,
    val chapterIndexText: String,
    val chapterSequence: Int,
    val chapterKey: String,
    val planKey: String,
    val chapterCount: Int,
    val totalLength: Int,
    val paragraphs: List<TextParagraph>,
    val baseCues: List<ReadAloudCue>,
    val cues: List<ReadAloudCue>,
    val cuePositions: IntArray,
    val speechItems: List<ReadAloudSpeechPlanItem>,
    val textCues: List<ReadAloudPlayerPanel.TextCueUi>,
    val sceneSegments: List<ReadAloudPlayerPanel.SceneSegmentUi>,
    val roleCacheKey: String?,
    val roleCacheReady: Boolean,
    val roleCacheRunning: Boolean,
    val roleSheetOwner: PlayerRoleSheetOwner,
    val roleSheetOccurrences: List<ReadAloudRoleIdentity>,
    val audioInfo: ReadAloudPlayerPanel.AudioInfoUi
)

private fun playerBackdropBaseColor(palette: ReaderSheetStyle.Palette): Int {
    val light = ColorUtils.isColorLight(palette.surface)
    return ColorUtils.blendColors(
        palette.surface,
        if (light) android.graphics.Color.WHITE else android.graphics.Color.BLACK,
        if (light) 0.72f else 0.68f
    ) or 0xff000000.toInt()
}

@Composable
internal fun rememberPlayerColors(palette: ReaderSheetStyle.Palette): PlayerColors =
    remember(palette) { playerColorsForPalette(palette) }

internal fun playerColorsForPalette(palette: ReaderSheetStyle.Palette): PlayerColors {
    val accent = Color(palette.accentColor)
    val night = !ColorUtils.isColorLight(playerBackdropBaseColor(palette))
    val panel = if (night) {
        Color(ColorUtils.blendColors(palette.panel, android.graphics.Color.BLACK, 0.50f))
    } else {
        Color(ColorUtils.blendColors(palette.panel, android.graphics.Color.WHITE, 0.82f))
    }
    val panelStrong = if (night) {
        Color(ColorUtils.blendColors(palette.panelStrong, android.graphics.Color.BLACK, 0.62f))
    } else {
        Color(ColorUtils.blendColors(palette.panelStrong, android.graphics.Color.WHITE, 0.88f))
    }
    return PlayerColors(
        night = night,
        background = Color(playerBackdropBaseColor(palette)),
        panel = panel,
        panelStrong = panelStrong,
        panelBorder = Color(palette.stroke),
        primaryText = Color(palette.textColor).copy(alpha = 0.94f),
        secondaryText = Color(palette.secondaryTextColor).copy(alpha = 0.88f),
        subtleText = Color(palette.secondaryTextColor).copy(alpha = 0.66f),
        accent = accent,
        accentText = if (ColorUtils.prefersDarkForeground(palette.accentColor)) Color.Black else Color.White,
        fluidA = accent,
        fluidB = Color(ColorUtils.blendColors(palette.accentColor, 0xFF9E5A2A.toInt(), 0.38f)),
        fluidC = Color(ColorUtils.blendColors(palette.primaryColor, 0xFF24505A.toInt(), 0.42f))
    )
}

/** One contract for the actual cover/fluid compositor and conservative known-source bounds. */
private object PlayerAtmosphereAlpha {
    const val cover = .30f
    const val gradientC = .28f
    const val gradientB = .22f
    const val circleA = .30f
    const val circleB = .26f
    const val circleC = .22f
}

internal fun playerReadabilityScrim(colors: PlayerColors): List<Color> = if (colors.night) {
    listOf(Color.Black.copy(alpha = .32f), colors.background.copy(alpha = .54f),
        Color.Black.copy(alpha = .66f))
} else {
    listOf(Color.White.copy(alpha = .40f), colors.background.copy(alpha = .76f),
        Color.White.copy(alpha = .82f))
}

/**
 * Bound EVERY pixel of the real atmosphere, not just samples from a favored cover.
 * Cover may draw any sRGB pixel or be absent; all gradient/animation endpoints
 * and all spatial phases are covered. Blurring/resampling and chromatic channel
 * offsets cannot exceed the padded component ranges. The returned eight corners
 * preserve independent R/G/B extrema (more conservative than sampled luminance).
 * No page text or modal UI belongs to this particular known-source material.
 */
internal fun playerAtmosphereSourceBounds(colors: PlayerColors, includeTop: Boolean = true,
    includeBottom: Boolean = true, includeSafetyTint: Boolean = true,
    exposedDock:Boolean = false): List<Color> {
    val a = PlayerAtmosphereAlpha
    val base = colors.background
    val scrim = playerReadabilityScrim(colors)
    val stops = buildList {
        if (includeTop) add(scrim[0])
        add(scrim[1])
        if (includeBottom) add(scrim[2])
    }
    // Enumerate exactly the same source samples, but reduce each into RGB
    // extrema once. No intermediate expanded lists or repeated component scans.
    var minR = Float.POSITIVE_INFINITY
    var minG = Float.POSITIVE_INFINITY
    var minB = Float.POSITIVE_INFINITY
    var maxR = Float.NEGATIVE_INFINITY
    var maxG = Float.NEGATIVE_INFINITY
    var maxB = Float.NEGATIVE_INFINITY
    fun include(sample: Color) {
        minR = minOf(minR, sample.red)
        minG = minOf(minG, sample.green)
        minB = minOf(minB, sample.blue)
        maxR = maxOf(maxR, sample.red)
        maxG = maxOf(maxG, sample.green)
        maxB = maxOf(maxB, sample.blue)
    }
    val gradientC = colors.fluidC.copy(alpha = a.gradientC)
    val gradientB = colors.fluidB.copy(alpha = a.gradientB)
    val circleA = colors.fluidA.copy(alpha = a.circleA)
    val circleB = colors.fluidB.copy(alpha = a.circleB)
    val circleC = colors.fluidC.copy(alpha = a.circleC)
    fun finish(sample: Color) {
        for (stop in stops) include(stop.compositeOver(sample))
        if (exposedDock) include(sample)
    }
    fun third(sample: Color) {
        finish(sample)
        finish(circleC.compositeOver(sample))
    }
    fun second(sample: Color) {
        third(sample)
        third(circleB.compositeOver(sample))
    }
    fun first(sample: Color) {
        second(sample)
        second(circleA.compositeOver(sample))
    }
    fun gradient(sample: Color) {
        first(sample)
        first(gradientC.compositeOver(sample))
        first(gradientB.compositeOver(sample))
    }
    gradient(base)
    gradient(Color.Black.copy(alpha = a.cover).compositeOver(base))
    gradient(Color.White.copy(alpha = a.cover).compositeOver(base))
    if (includeSafetyTint) include(base)
    val rounding = 2f / 255f
    val red = listOf((minR - rounding).coerceAtLeast(0f), (maxR + rounding).coerceAtMost(1f))
    val green = listOf((minG - rounding).coerceAtLeast(0f), (maxG + rounding).coerceAtMost(1f))
    val blue = listOf((minB - rounding).coerceAtLeast(0f), (maxB + rounding).coerceAtMost(1f))
    return red.flatMap { r -> green.flatMap { g -> blue.map { b -> Color(r,g,b) } } }
}

/** Minimal localized tint; no full-width opaque forehead. */
internal fun playerSystemBarTintAlpha(colors: PlayerColors, top: Boolean, exposedDock:Boolean=false): Float {
    val base = colors.background
    val ink = if (ReaderChromeContrast.prefersDarkIcons(base.toArgb())) Color.Black else Color.White
    val bounds = playerAtmosphereSourceBounds(colors, includeTop = top,
        includeBottom = !top, includeSafetyTint = false,exposedDock=exposedDock&&!top)
    fun readable(tint: Float): Boolean = bounds.all {
        PlayerControlTones.contrast(ink.toArgb(), base.copy(alpha = tint).compositeOver(it).toArgb()) >= 4.5
    }
    if (readable(0f)) return 0f
    var low = 0f
    var high = 1f
    repeat(8) {
        val mid = (low + high) / 2f
        if (readable(mid)) high = mid else low = mid
    }
    return (high + .01f).coerceAtMost(1f)
}

@Composable
internal fun SharedPlayerAtmosphere(
    state: PlayerAtmosphereInput,
    colors: PlayerColors,
    animateFluid: Boolean,
    modifier: Modifier = Modifier,
    onCoverChanged: () -> Unit = {},
    dockGeometry:PlayerDockGeometry?=null,
    exposedRegion:PlayerDockScrimRegion?=null
) {
    Box(
        modifier = modifier.then(dockGeometry?.sourceModifier()?:Modifier)
            .fillMaxSize()
            .testTag("player-cover-atmosphere")
            .background(colors.background)
    ) {
        CoverBackdropImage(
            state = state,
            alpha = PlayerAtmosphereAlpha.cover,
            modifier = Modifier.fillMaxSize(),
            onCoverChanged = onCoverChanged
        )
        if (animateFluid) {
            FluidBackdropLayer(state, colors)
        }
        val scrim=playerReadabilityScrim(colors)
        val feather = with(LocalDensity.current) {
            Triple(72.dp.toPx(), 36.dp.toPx(), 24.dp.toPx())
        }
        var featherDrawn by remember(exposedRegion) { mutableStateOf(false) }
        Box(Modifier.fillMaxSize()
            .testTag(if(featherDrawn)"player-atmosphere-scrim:local" else "player-atmosphere-scrim:ordinary")
            .drawWithCache {
                val ordinary=Brush.verticalGradient(scrim,endY=size.height)
                // One shader draws the original scrim with a smooth local
                // exposure cutout beneath the real dock. No full-width step,
                // no extra GraphicsLayer and no change above/beside the dock.
                val paint = exposedRegion?.takeIf {
                    kotlin.math.abs(size.width-it.sourceWidth) < .5f &&
                        kotlin.math.abs(size.height-it.sourceHeight) < .5f
                }?.let { region ->
                    createPlayerDockScrimShader(scrim,region,feather.first,feather.second,feather.third)
                        ?.let { shader -> android.graphics.Paint().apply { this.shader=shader } }
                }
                onDrawBehind {
                    val valid = paint?.let { ready ->
                        runCatching { drawIntoCanvas { it.nativeCanvas.drawRect(0f,0f,size.width,size.height,ready) } }
                            .isSuccess
                    } ?: false
                    if (!valid) drawRect(ordinary)
                    if (featherDrawn != valid) featherDrawn = valid
                }
            })
        val density = LocalDensity.current
        val topInset = with(density) { WindowInsets.safeDrawing.getTop(this).toDp() }
        val bottomInset = with(density) { WindowInsets.safeDrawing.getBottom(this).toDp() }
        val mask = remember(colors,exposedRegion!=null) {
            playerSystemBarTintAlpha(colors, top = true) to playerSystemBarTintAlpha(colors, top = false,exposedDock=exposedRegion!=null)
        }
        // Keep the same image visible through the status/safe-area region.
        // The minimum passing local tint spans only the icon region and
        // tapers out smoothly instead of creating a full-width opaque band.
        val fade = 22.dp
        if (topInset > 0.dp && mask.first > 0f) {
            val edge = colors.background.copy(alpha = mask.first)
            val stop = topInset.value / (topInset.value + fade.value)
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(topInset + fade)
                .background(Brush.verticalGradient(0f to edge, stop to edge, 1f to Color.Transparent)))
        }
        if (bottomInset > 0.dp && mask.second > 0f) {
            val edge = colors.background.copy(alpha = mask.second)
            val stop = fade.value / (bottomInset.value + fade.value)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottomInset + fade)
                .background(Brush.verticalGradient(0f to Color.Transparent, stop to edge, 1f to edge)))
        }
    }
}

/** Same existing BookCover.loadBlur/Glide transformation; the resulting native
 * bitmap is drawn directly in Compose, so the real bounded glass source sees the cover
 * instead of an AndroidView's independently rendered layer. No second image decoder,
 * full-screen extra source copy or artificial gradient. */
@Composable
private fun CoverBackdropImage(
    state: PlayerAtmosphereInput,
    alpha: Float,
    modifier: Modifier = Modifier,
    onCoverChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val onChanged by rememberUpdatedState(onCoverChanged)
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val lowRam = remember(context) {
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    }
    val targetSize = remember(viewport, lowRam) {
        // The background is inherently blurred. Keep the actual transformed cover
        // below a bounded pixel budget, independently from the foreground book cover.
        if (viewport.width <= 0 || viewport.height <= 0) IntSize.Zero
        else {
            val budget = if (lowRam) 450_000.0 else 900_000.0
            val factor = minOf(1.0, kotlin.math.sqrt(budget / (viewport.width.toDouble() * viewport.height)),
                1080.0 / viewport.width, 1600.0 / viewport.height)
            IntSize((viewport.width * factor).toInt().coerceAtLeast(1),
                (viewport.height * factor).toInt().coerceAtLeast(1))
        }
    }
    val requestKey = listOf(state.coverUrl, state.sourceOrigin, AppConfig.useDefaultCover,
        state.coverForcePath, targetSize, state.foregroundActive)
    var bitmap by remember(requestKey) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(requestKey) { mutableStateOf(false) }
    DisposableEffect(context, requestKey) {
        if (!state.foregroundActive || targetSize == IntSize.Zero) return@DisposableEffect onDispose {}
        var active = true
        val target = object : CustomTarget<Drawable>(targetSize.width, targetSize.height) {
            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                if (!active) return
                val result = (resource as? BitmapDrawable)?.bitmap ?: runCatching {
                    resource.toBitmap(targetSize.width, targetSize.height, Bitmap.Config.ARGB_8888)
                }.getOrNull()
                bitmap = result?.takeUnless { it.isRecycled }
                failed = bitmap == null
                onChanged()
            }
            override fun onLoadFailed(errorDrawable: Drawable?) {
                if (active) {
                    bitmap = null
                    failed = true
                    onChanged()
                }
            }
            override fun onLoadCleared(placeholder: Drawable?) {
                if (active) {
                    bitmap = null
                    onChanged()
                }
            }
        }
        BookCover.loadBlur(context, state.coverUrl, loadOnlyWifi = false,
            sourceOrigin = state.sourceOrigin, forcePath = state.coverForcePath)
            .override(targetSize.width, targetSize.height).dontAnimate().into(target)
        onDispose {
            active = false
            // Glide owns its resource. Clearing the target lets it release the
            // bitmap without racing a Compose draw with manual recycle().
            runCatching { Glide.with(context.applicationContext).clear(target) }
        }
    }
    val picture = bitmap
    val requestIdentity = if (io.legado.app.BuildConfig.DEBUG) Modifier.semantics {
        this[PlayerCoverFallbackRequestedKey] = state.coverUrl.isNullOrBlank()
    } else Modifier
    Box(modifier.onSizeChanged { viewport = it }.testTag(
        when { picture != null -> "player-cover-blur:ready"; failed -> "player-cover-blur:unavailable";
            else -> "player-cover-blur:loading" }).then(requestIdentity)) {
        if (picture != null && !picture.isRecycled) {
            Image(bitmap = picture.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, alpha = alpha, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun ReadAloudCapsule(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onPlayPause: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    capsulePosition: CapsulePositionState,
    onPositionChange: (Float, Float) -> Unit,
    onBounds: (RectF) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val capsuleHeight = READ_ALOUD_CAPSULE_HEIGHT_DP.dp
        val capsuleWidth = READ_ALOUD_CAPSULE_WIDTH_DP.dp
        val capsuleWidthPx = with(density) { capsuleWidth.toPx() }
        val capsuleHeightPx = with(density) { capsuleHeight.toPx() }
        val sidePx = with(density) { 18.dp.toPx() }
        val bottomGapPx = with(density) { 28.dp.toPx() }
        val avoidGapPx = with(density) { 12.dp.toPx() }
        val safeInsets = WindowInsets.safeDrawing
        val safeLeft = safeInsets.getLeft(density, layoutDirection).toFloat()
        val safeRight = safeInsets.getRight(density, layoutDirection).toFloat()
        val safeTop = safeInsets.getTop(density).toFloat()
        val safeBottom = safeInsets.getBottom(density).toFloat()
        val minX = safeLeft + sidePx
        val maxX = (widthPx - safeRight - capsuleWidthPx - sidePx).coerceAtLeast(minX)
        val minY = safeTop + sidePx
        val maxY = (heightPx - safeBottom - capsuleHeightPx - bottomGapPx).coerceAtLeast(minY)
        var baseOffsetX by remember { mutableStateOf(capsulePosition.x ?: minX) }
        var baseOffsetY by remember { mutableStateOf(capsulePosition.y ?: maxY) }
        var dragging by remember { mutableStateOf(false) }
        val coverRotation = remember { Animatable(0f) }
        val rotating = state.playing && state.foregroundActive && !AppConfig.isEInkMode
        val clampedBaseX = baseOffsetX.coerceIn(minX, maxX)
        val clampedBaseY = baseOffsetY.coerceIn(minY, maxY)
        val menuAvoidBounds = state.readMenuAvoidBounds
        val displayOffsetY = if (dragging) {
            clampedBaseY
        } else {
            menuAvoidBounds?.let { bounds ->
                val capsuleLeft = clampedBaseX
                val capsuleRight = clampedBaseX + capsuleWidthPx
                val capsuleTop = clampedBaseY
                val capsuleBottom = clampedBaseY + capsuleHeightPx
                val horizontallyOverlapped = capsuleRight > bounds.left && capsuleLeft < bounds.right
                val verticallyOverlapped = capsuleBottom + avoidGapPx > bounds.top && capsuleTop < bounds.bottom
                if (horizontallyOverlapped && verticallyOverlapped) {
                    (bounds.top - capsuleHeightPx - avoidGapPx).coerceIn(minY, maxY)
                } else {
                    clampedBaseY
                }
            } ?: clampedBaseY
        }
        val animatedX by animateFloatAsState(
            targetValue = clampedBaseX,
            animationSpec = tween(if (dragging) 1 else 260, easing = FastOutSlowInEasing),
            label = "readAloudCapsuleX"
        )
        val animatedY by animateFloatAsState(
            targetValue = displayOffsetY,
            animationSpec = tween(if (dragging) 1 else 260, easing = FastOutSlowInEasing),
            label = "readAloudCapsuleY"
        )
        val renderedX = if (dragging) clampedBaseX else animatedX
        val renderedY = if (dragging) displayOffsetY else animatedY
        val latestClampedBaseX by rememberUpdatedState(clampedBaseX)
        val latestDisplayOffsetY by rememberUpdatedState(displayOffsetY)
        LaunchedEffect(widthPx, heightPx, minX, maxX, minY, maxY) {
            baseOffsetX = if (baseOffsetX + capsuleWidthPx / 2f < widthPx / 2f) minX else maxX
            baseOffsetY = baseOffsetY.coerceIn(minY, maxY)
            onPositionChange(baseOffsetX, baseOffsetY)
        }
        LaunchedEffect(capsulePosition.x, capsulePosition.y) {
            if (!dragging) {
                capsulePosition.x?.let { baseOffsetX = it }
                capsulePosition.y?.let { baseOffsetY = it }
            }
        }
        LaunchedEffect(rotating) {
            if (rotating) {
                while (true) {
                    val start = coverRotation.value % 360f
                    coverRotation.snapTo(start)
                    coverRotation.animateTo(
                        targetValue = start + 360f,
                        animationSpec = tween(durationMillis = 16000, easing = LinearEasing)
                    )
                }
            }
        }
        ReadAloudCapsuleSurface(
            state = state,
            colors = colors,
            onPlayPause = onPlayPause,
            onExpand = onExpand,
            onClose = onClose,
            modifier = Modifier
                .offset { IntOffset(renderedX.roundToInt(), renderedY.roundToInt()) }
                .width(capsuleWidth)
                .height(capsuleHeight)
                .onGloballyPositioned {
                    val bounds = it.boundsInRoot()
                    onBounds(RectF(bounds.left, bounds.top, bounds.right, bounds.bottom))
                }
                .pointerInput(widthPx, heightPx, minX, maxX, minY, maxY) {
                    detectDragGestures(
                        onDragStart = {
                            baseOffsetX = latestClampedBaseX
                            baseOffsetY = latestDisplayOffsetY
                            dragging = true
                            onPositionChange(baseOffsetX, baseOffsetY)
                        },
                        onDragEnd = {
                            dragging = false
                            baseOffsetX = if (baseOffsetX + capsuleWidthPx / 2f < widthPx / 2f) {
                                minX
                            } else {
                                maxX
                            }
                            baseOffsetY = baseOffsetY.coerceIn(minY, maxY)
                            onPositionChange(baseOffsetX, baseOffsetY)
                        },
                        onDragCancel = {
                            dragging = false
                            baseOffsetX = baseOffsetX.coerceIn(minX, maxX)
                            baseOffsetY = baseOffsetY.coerceIn(minY, maxY)
                            onPositionChange(baseOffsetX, baseOffsetY)
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        baseOffsetX = (baseOffsetX + dragAmount.x).coerceIn(minX, maxX)
                        baseOffsetY = (baseOffsetY + dragAmount.y).coerceIn(minY, maxY)
                    }
                },
            coverRotation = coverRotation.value
        )
    }
}

@Composable
internal fun ReadAloudCapsuleSurface(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onPlayPause: () -> Unit,
    onExpand: () -> Unit,
    onCoverLongPress: (() -> Unit)? = null,
    onClose: () -> Unit,
    coverOnEnd: Boolean = false,
    modifier: Modifier = Modifier,
    coverRotation: Float = 0f,
    horizontalPadding: Dp = 6.dp,
    shadowElevation: Dp = 12.dp
) {
    val coverButtonSize = 42.dp
    val playButtonSize = 38.dp
    val closeButtonSize = 34.dp
    val coverButton: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(coverButtonSize)
                .graphicsLayer { rotationZ = coverRotation % 360f }
                .clip(CircleShape)
                .background(colors.panel)
                .pointerInput(onExpand, onCoverLongPress) {
                    detectTapGestures(
                        onTap = { onExpand() },
                        onLongPress = { onCoverLongPress?.invoke() }
                    )
                }
        ) {
            BookCoverImage(
                path = state.coverUrl,
                name = state.bookName,
                author = state.author,
                sourceOrigin = state.sourceOrigin,
                modifier = Modifier.fillMaxSize(),
                style = CoverImageView.CoverStyle.FLAT,
                loadOnlyWifi = false,
                preferThumb = true,
                forcePath = state.coverForcePath,
                allowNameOverlay = state.coverAllowNameOverlay,
                fillBounds = true
            )
        }
    }
    val playButton: @Composable () -> Unit = {
        Surface(
            onClick = onPlayPause,
            modifier = Modifier.size(playButtonSize),
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.92f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (state.playbackBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.Black.copy(alpha = 0.72f),
                        trackColor = Color.Black.copy(alpha = 0.12f)
                    )
                } else {
                    Icon(
                        painter = painterResource(if (state.playing) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp),
                        contentDescription = null,
                        tint = Color.Black.copy(alpha = 0.86f),
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
    }
    val closeButton: @Composable () -> Unit = {
        Surface(
            onClick = onClose,
            modifier = Modifier.size(closeButtonSize),
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.12f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_close_x),
                    contentDescription = null,
                    tint = colors.primaryText,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colors.panelStrong,
        border = BorderStroke(1.dp, colors.panelBorder),
        shadowElevation = shadowElevation
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (coverOnEnd) {
                closeButton()
                playButton()
                coverButton()
            } else {
                coverButton()
                playButton()
                closeButton()
            }
        }
    }
}

/** Immutable stop lists belong to the palette, not to an animation frame. */
internal class PlayerFluidColorStops(fluidA: Color, fluidB: Color, fluidC: Color) {
    val gradient = listOf(fluidC.copy(alpha = PlayerAtmosphereAlpha.gradientC),
        Color.Transparent, fluidB.copy(alpha = PlayerAtmosphereAlpha.gradientB))
    val circleA = listOf(fluidA.copy(alpha = PlayerAtmosphereAlpha.circleA), Color.Transparent)
    val circleB = listOf(fluidB.copy(alpha = PlayerAtmosphereAlpha.circleB), Color.Transparent)
    val circleC = listOf(fluidC.copy(alpha = PlayerAtmosphereAlpha.circleC), Color.Transparent)
}

@Composable
private fun FluidBackdropLayer(
    state: PlayerAtmosphereInput,
    colors: PlayerColors
) {
    // Honor the same motion policy as reader menus and playback controls: no
    // continuous frame requests when paused, backgrounded, in e-ink, or when
    // system animations are disabled.
    val visualActive = readerMotionEnabled(LocalContext.current, state.foregroundActive && state.playing)
    val shiftState = if (visualActive) {
        val transition = rememberInfiniteTransition(label = "readAloudFluid")
        transition.animateFloat(
            initialValue = -0.10f,
            targetValue = 0.10f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 9200),
                repeatMode = RepeatMode.Reverse
            ),
            label = "fluidShift"
        )
    } else {
        null
    }
    val stops = remember(colors.fluidA, colors.fluidB, colors.fluidC) {
        PlayerFluidColorStops(colors.fluidA, colors.fluidB, colors.fluidC)
    }
    Canvas(modifier = Modifier.fillMaxSize()
        .testTag(if (visualActive) "player-fluid-backdrop:animated" else "player-fluid-backdrop:static")) {
        // Observe animation state at draw time, not during composition. Each
        // backdrop frame can invalidate only its drawing, not recompose the player.
        val shift = shiftState?.value ?: 0f
        drawRect(
            brush = Brush.linearGradient(
                colors = stops.gradient,
                start = Offset(size.width * (0.05f + shift), 0f),
                end = Offset(size.width, size.height)
            )
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = stops.circleA,
                center = Offset(size.width * (0.20f + shift), size.height * 0.06f),
                radius = size.maxDimension * 0.70f
            ),
            radius = size.maxDimension * 0.70f,
            center = Offset(size.width * (0.20f + shift), size.height * 0.06f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = stops.circleB,
                center = Offset(size.width * (0.78f - shift), size.height * 0.50f),
                radius = size.maxDimension * 0.58f
            ),
            radius = size.maxDimension * 0.58f,
            center = Offset(size.width * (0.78f - shift), size.height * 0.50f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = stops.circleC,
                center = Offset(size.width * (0.34f + shift * 0.5f), size.height * 0.98f),
                radius = size.maxDimension * 0.62f
            ),
            radius = size.maxDimension * 0.62f,
            center = Offset(size.width * (0.34f + shift * 0.5f), size.height * 0.98f)
        )
    }
}

@Composable
internal fun MinimalHeader(
    mode: ReadAloudPlayerPanel.DisplayMode,
    multiRoleEnabled: Boolean,
    colors: PlayerColors,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    onModeChange: (ReadAloudPlayerPanel.DisplayMode) -> Unit
) {
    val visualHeight = playerModeVisualHeight(LocalDensity.current.fontScale)
    SharedPlayerHeaderFrame(Modifier.testTag("player-top-bar")) {
        CompactPlayerHeaderIcon(
            icon = R.drawable.ic_expand_more,
            label = "收起",
            tag = "player-header-collapse",
            visualHeight = visualHeight,
            colors = colors,
            onClick = onClose
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
            ModeSwitch(mode, multiRoleEnabled, colors, onModeChange)
        }
        CompactPlayerHeaderIcon(
            icon = R.drawable.ic_settings,
            label = "设置",
            tag = "player-header-settings",
            visualHeight = visualHeight,
            colors = colors,
            onClick = onOpenSettings
        )
    }
}

@Composable
private fun SceneFullscreenTopBar(
    title: String,
    colors: PlayerColors,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(colors.background)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HeaderIconButton(
            icon = R.drawable.ic_expand_more,
            contentDescription = "退出全屏",
            colors = colors,
            onClick = onExit
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title.ifBlank { "当前章节" },
                color = colors.primaryText.copy(alpha = 0.92f),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
        Spacer(modifier = Modifier.size(48.dp))
    }
}

@Composable
private fun PlayerBackHandler(
    enabled: Boolean,
    onBack: () -> Unit
) {
    val activity = LocalContext.current as? AppCompatActivity ?: return
    val currentOnBack by rememberUpdatedState(onBack)
    DisposableEffect(activity, enabled) {
        val callback = object : OnBackPressedCallback(enabled) {
            override fun handleOnBackPressed() {
                currentOnBack()
            }
        }
        activity.onBackPressedDispatcher.addCallback(callback)
        onDispose {
            callback.remove()
        }
    }
}

@Composable
private fun RoleAssignmentStatus(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onOpen: () -> Unit
) {
    AnimatedVisibility(
        visible = state.roleStatusVisible,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                expandVertically(tween(180, easing = FastOutSlowInEasing)),
        exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) +
                fadeOut(tween(140, easing = FastOutSlowInEasing))
    ) {
        Row(
            modifier = Modifier
                .padding(top = 3.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.roleStatusRunning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                    trackColor = Color.Transparent
                )
            }
            Text(
                text = state.roleStatusText,
                color = if (state.roleStatusError) {
                    if (colors.night) Color(0xFFFF8A9A) else Color(0xFF9F263B)
                } else colors.primaryText,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RoleAssignmentProgressDialog(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onHide: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onEditSegment: (AiReadAloudRolePreviewSegment) -> Unit
) {
    val roleState = state.roleState ?: return
    PlayerBackHandler(enabled = state.roleDetailVisible, onBack = onHide)
    AnimatedVisibility(
        visible = state.roleDetailVisible,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                scaleIn(tween(180, easing = FastOutSlowInEasing), initialScale = 0.96f),
        exit = scaleOut(tween(150, easing = FastOutSlowInEasing), targetScale = 0.98f) +
                fadeOut(tween(140, easing = FastOutSlowInEasing)),
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (state.roleStatusRunning) 0.18f else 0.10f))
                .systemBarsPadding()
                .padding(22.dp),
            contentAlignment = Alignment.Center
        ) {
            val shape = LocalContext.current.composePanelShape()
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp),
                shape = shape,
                color = colors.panelStrong.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, colors.panelBorder),
                shadowElevation = 14.dp
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.padding(start = 10.dp).weight(1f)) {
                            Text(
                                text = "多角色分配明细",
                                color = colors.primaryText,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = roleState.chapterTitle.ifBlank { state.chapterTitle },
                                color = colors.subtleText,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RoleDialogAction(
                                text = if (state.roleStatusRunning) "识别中…" else "重新识别本章",
                                colors = colors,
                                enabled = !state.roleStatusRunning,
                                onClick = onRetry
                            )
                            RoleDialogAction("隐藏", colors, onClick = onHide)
                            if (!state.roleStatusRunning) RoleDialogAction("关闭", colors, onClick = onDismiss)
                        }
                    }
                    RoleAssignmentSummary(state, roleState, colors)
                    AudioAssignmentSummary(state.audioInfo, colors)
                    RolePreviewList(
                        state = state,
                        roleState = roleState,
                        colors = colors,
                        onEditSegment = onEditSegment,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleDialogAction(
    text: String,
    colors: PlayerColors,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = colors.panel.copy(alpha = if (enabled) 0.7f else 0.35f),
        border = BorderStroke(1.dp, colors.panelBorder)
    ) {
        Text(
            text = text,
            color = if (enabled) colors.primaryText else colors.subtleText,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
internal fun QuickSpeedStrip(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onOpenGlobalSpeed: () -> Unit,
    onOpenVoiceSpeed: () -> Unit,
    globalEditing: Boolean = false,
    correctionEditing: Boolean = false
) {
    val globalText = if (state.followSystemSpeechRate) "全局 · 系统" else
        "全局 ${GlobalSpeechRateScale.format(state.speechRate)}"
    val scope = if (state.actualRoute.toneID.isNotBlank()) "音色校正" else "引擎校正"
    val correctionText = if (state.voiceSpeedFollowSystemBlocked) {
        "$scope · 系统"
    } else {
        "$scope ${SpeechSpeedManager.formatMultiplier(state.voiceSpeedCorrection)}"
    }
    BoxWithConstraints(Modifier.widthIn(max = 340.dp).fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val minWidth = maxOf(124.dp, ((if (state.actualRouteFallback) 168f else 112f) * scale).dp)
        val scroll = maxWidth < minWidth * 2 + 8.dp
        Row(
            modifier = if (scroll) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                else Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
        val chipModifier = if (scroll) Modifier.width(minWidth) else Modifier.weight(1f)
        CompactSpeedChip(
            text = globalText,
            description = if (state.followSystemSpeechRate) "全局语速 跟随系统" else "全局语速 ${GlobalSpeechRateScale.format(state.speechRate)}",
            tag = "player-speed-global",
            modifier = chipModifier,
            highlighted = globalEditing,
            colors = colors,
            onClick = onOpenGlobalSpeed
        )
        CompactSpeedChip(
            text = if (state.actualRouteFallback) "$correctionText · 回退" else correctionText,
            description = buildString {
                append(if (state.actualRoute.toneID.isNotBlank()) "当前音色校正" else "当前引擎校正")
                append(if (state.voiceSpeedFollowSystemBlocked) " 跟随系统语速" else
                    " ${SpeechSpeedManager.formatMultiplier(state.voiceSpeedCorrection)}")
                if (state.actualRouteFallback) append(" 回退音源")
            },
            tag = "player-speed-correction",
            modifier = chipModifier,
            highlighted = correctionEditing,
            colors = colors,
            onClick = onOpenVoiceSpeed
        )
        }
    }
}

/** Compact inked chip inside a full independent touch target. */
@Composable
private fun CompactSpeedChip(
    text: String, description: String, tag: String, highlighted: Boolean,
    colors: PlayerColors, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val miuix = useMiuixChrome()
    val shape = RoundedCornerShape(20.dp)
    val focus = if (highlighted) io.legado.app.ui.book.read.config.SpeedPopupMaterial.focus(colors.panelStrong.toArgb(), colors.accent.toArgb()) else null
    val ink = focus?.let { Color(it.second) } ?: colors.primaryText
    val fill = focus?.let { Color(it.first) } ?: colors.panel.copy(alpha = .48f)
    val hit = modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
        .testTag(tag).semantics { contentDescription = description; selected = highlighted }
    val visual: @Composable () -> Unit = {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("$tag:visual"),
            shape = shape,
            color = fill,
            border = if (highlighted) BorderStroke(1.dp, colors.selectionOutline)
                else if (!miuix) BorderStroke(1.dp, colors.panelBorder.copy(alpha = .60f)) else null
        ) {
            Box(contentAlignment = Alignment.Center) {
                val styled = buildAnnotatedString {
                    text.split(' ').forEachIndexed { index, part ->
                        if (index > 0) append(" ")
                        if (part.endsWith("×")) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) }
                        else append(part)
                    }
                }
                Text(text = styled, color = ink,
                    fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
    }
    if (miuix) {
        MiuixButton(onClick = onClick, modifier = hit,
            minWidth = 48.dp, minHeight = 48.dp, cornerRadius = 20.dp,
            insideMargin = PaddingValues(0.dp),
            colors = MiuixButtonDefaults.buttonColors(
                color = Color.Transparent, disabledColor = Color.Transparent,
                contentColor = ink, disabledContentColor = ink.copy(alpha = 0.38f))) { visual() }
    } else {
        TextButton(onClick = onClick, modifier = hit, shape = shape,
            colors = ButtonDefaults.textButtonColors(contentColor = ink),
            contentPadding = PaddingValues(0.dp)) { visual() }
    }
}

@Composable
private fun AudioAssignmentSummary(
    audioInfo: ReadAloudPlayerPanel.AudioInfoUi,
    colors: PlayerColors
) {
    if (!audioInfo.enabled) return
    Column(modifier = Modifier.padding(top = 10.dp)) {
        Text(
            text = "智能音频",
            color = colors.subtleText,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RoleSummaryChip(
                if (audioInfo.cacheKey.isBlank()) "未分析" else audioStatusLabel(audioInfo.status),
                colors
            )
            RoleSummaryChip("配乐 ${audioInfo.bgmCount}", colors)
            RoleSummaryChip("音效 ${audioInfo.soundEffectCount}", colors)
            if (audioInfo.elapsedMillis > 0L) {
                RoleSummaryChip("耗时 ${formatRoleElapsed(audioInfo.elapsedMillis)}", colors)
            }
            if (audioInfo.requestCount > 0) {
                RoleSummaryChip("${audioInfo.requestCount} 次请求", colors)
            }
            if (audioInfo.totalTokens > 0) {
                RoleSummaryChip("Token ${audioInfo.totalTokens}", colors)
            }
            if (audioInfo.inputTokens > 0) {
                val uncached = (audioInfo.inputTokens - audioInfo.cachedInputTokens).coerceAtLeast(0)
                RoleSummaryChip("输入 ${audioInfo.inputTokens}", colors)
                if (uncached > 0) RoleSummaryChip("未命中 $uncached", colors)
            }
            if (audioInfo.cachedInputTokens > 0) {
                RoleSummaryChip("缓存命中 ${audioInfo.cachedInputTokens}", colors)
            }
            if (audioInfo.outputTokens > 0) {
                RoleSummaryChip("输出 ${audioInfo.outputTokens}", colors)
            }
        }
        val names = buildList {
            if (audioInfo.bgmNames.isNotEmpty()) {
                add("配乐：" + audioInfo.bgmNames.joinToString("、"))
            }
            if (audioInfo.soundEffectNames.isNotEmpty()) {
                add("音效：" + audioInfo.soundEffectNames.joinToString("、"))
            }
        }.joinToString("  ")
        if (names.isNotBlank()) {
            Text(
                text = names,
                color = colors.secondaryText,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (audioInfo.error.isNotBlank()) {
            Text(
                text = audioInfo.error,
                color = Color(0xFFFF8A9A),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

private fun audioStatusLabel(status: String): String {
    return when (status) {
        "running" -> "分析中"
        "success" -> "已完成"
        "failed" -> "失败"
        else -> "已缓存"
    }
}

@Composable
private fun RoleAssignmentSummary(
    playerState: ReadAloudPlayerPanel.PlayerUiState,
    roleState: AiReadAloudRoleState,
    colors: PlayerColors
) {
    val preview = roleState.previewSegments
    val unmatchedCount = preview.count {
        roleSegmentNeedsVoice(it) && !it.matchedCharacter
    }
    val unboundVoiceCount = preview.count {
        roleSegmentNeedsVoice(it) && it.matchedCharacter && roleSegmentVoiceLabel(it).isBlank()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RoleSummaryChip(roleStatusLabel(roleState), colors)
        RoleSummaryChip(roleSourceLabel(roleState.previewSource), colors)
        RoleSummaryChip("${preview.size} 片段", colors)
        if (roleState.elapsedMillis > 0L) {
            RoleSummaryChip("耗时 ${formatRoleElapsed(roleState.elapsedMillis)}", colors)
        }
        if (roleState.requestCount > 0) {
            RoleSummaryChip("${roleState.requestCount} 次请求", colors)
        }
        if (roleState.totalTokens > 0) {
            RoleSummaryChip("Token ${roleState.totalTokens}", colors)
        } else if (roleState.requestCount > 0 && !roleState.running) {
            RoleSummaryChip("Token 未返回", colors)
        }
        if (roleState.inputTokens > 0) {
            val uncached = (roleState.inputTokens - roleState.cachedInputTokens).coerceAtLeast(0)
            RoleSummaryChip("输入 ${roleState.inputTokens}", colors)
            if (uncached > 0) {
                RoleSummaryChip("未命中 $uncached", colors)
            }
        }
        if (roleState.outputTokens > 0) {
            RoleSummaryChip("输出 ${roleState.outputTokens}", colors)
        }
        if (roleState.cachedInputTokens > 0) {
            RoleSummaryChip("缓存命中 ${roleState.cachedInputTokens}", colors)
        }
        if (roleState.createdCharacterCount > 0) {
            RoleSummaryChip("新增 ${roleState.createdCharacterCount} 角色", colors)
        }
        if (playerState.speakerLoudnessEnabled) {
            RoleSummaryChip("响度 ${playerState.speakerLoudnessGainPercent}%", colors)
            if (playerState.speakerLoudnessLearnedCount > 0) {
                RoleSummaryChip("已学习 ${playerState.speakerLoudnessLearnedCount} 发言人", colors)
            } else if (!playerState.speakerLoudnessLearned) {
                RoleSummaryChip("响度学习中", colors)
            }
        }
        if (unmatchedCount > 0) {
            RoleSummaryChip("$unmatchedCount 未匹配", colors, danger = true)
        }
        if (unboundVoiceCount > 0) {
            RoleSummaryChip("$unboundVoiceCount 未绑定发言人", colors, danger = true)
        }
    }
    Text(
        text = playerState.roleStatusText,
        color = colors.secondaryText,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 10.dp)
    )
    if (roleState.error.isNotBlank()) {
        Text(
            text = roleState.error,
            color = Color(0xFFFF8A9A),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

private fun formatRoleElapsed(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    return if (seconds < 60L) {
        "${seconds}s"
    } else {
        "${seconds / 60L}m${seconds % 60L}s"
    }
}

@Composable
private fun RoleSummaryChip(
    text: String,
    colors: PlayerColors,
    danger: Boolean = false
) {
    Text(
        text = text,
        color = if (danger) Color(0xFFFF8A9A) else colors.secondaryText,
        fontSize = 11.sp,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = 2.dp, vertical = 5.dp)
    )
}

@Composable
private fun RolePreviewList(
    state: ReadAloudPlayerPanel.PlayerUiState,
    roleState: AiReadAloudRoleState,
    colors: PlayerColors,
    onEditSegment: (AiReadAloudRolePreviewSegment) -> Unit,
    modifier: Modifier = Modifier
) {
    val preview = roleState.previewSegments
    if (preview.isEmpty()) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
            color = colors.panel.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, colors.panelBorder)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.roleStatusRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent
                    )
                }
                Text(
                    text = when {
                        state.roleStatusRunning -> "等待 AI 返回具体片段分配"
                        roleState.error.isNotBlank() -> "没有可展示的分配片段"
                        else -> "暂无分配明细"
                    },
                    color = colors.secondaryText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
        }
        return
    }
    val groups = remember(preview) {
        preview.groupBy { it.paragraphIndex }
            .toSortedMap()
            .map { it.key to it.value.sortedWith(compareBy<AiReadAloudRolePreviewSegment> { segment -> segment.start }.thenBy { segment -> segment.end }) }
    }
    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 220.dp, max = 430.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(groups, key = { it.first }) { (paragraphIndex, segments) ->
            RolePreviewParagraphGroup(
                paragraphIndex = paragraphIndex,
                segments = segments,
                current = paragraphIndex == state.currentCueIndex,
                colors = colors,
                onEditSegment = onEditSegment
            )
        }
    }
}

@Composable
private fun RolePreviewParagraphGroup(
    paragraphIndex: Int,
    segments: List<AiReadAloudRolePreviewSegment>,
    current: Boolean,
    colors: PlayerColors,
    onEditSegment: (AiReadAloudRolePreviewSegment) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = if (current) colors.accent.copy(alpha = 0.12f) else colors.panel.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, colors.panelBorder)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "段落 ${paragraphIndex + 1}",
                    color = if (current) colors.accent else colors.subtleText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (current) {
                    Text("当前朗读", color = colors.accent, fontSize = 11.sp)
                }
            }
            segments.forEach { segment ->
                RolePreviewSegmentRow(segment, colors, onClick = { onEditSegment(segment) })
            }
        }
    }
}

@Composable
private fun RolePreviewSegmentRow(
    segment: AiReadAloudRolePreviewSegment,
    colors: PlayerColors,
    onClick: () -> Unit
) {
    val danger = roleSegmentNeedsVoice(segment) && !segment.matchedCharacter
    val unboundVoice = roleSegmentNeedsVoice(segment) &&
            segment.matchedCharacter &&
            roleSegmentVoiceLabel(segment).isBlank()
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = colors.panelStrong.copy(alpha = 0.58f),
        border = BorderStroke(1.dp, colors.panelBorder)
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RoleTypeChip(segment.roleType, colors, danger)
                Text(
                    text = roleSpeakerLine(segment),
                    color = when {
                        danger -> Color(0xFFFFB3BB)
                        unboundVoice -> Color(0xFFFFC46B)
                        else -> colors.secondaryText
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${(segment.confidence * 100).roundToInt()}%",
                    color = colors.subtleText,
                    fontSize = 11.sp
                )
            }
            Text(
                text = segment.text.ifBlank { "空片段" },
                color = colors.primaryText,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 7.dp)
            )
        }
    }
}

@Composable
private fun RoleSegmentEditDialog(
    state: ReadAloudPlayerPanel.PlayerUiState,
    segment: AiReadAloudRolePreviewSegment,
    colors: PlayerColors,
    onDismiss: () -> Unit,
    onSave: (String, Long, String) -> Unit
) {
    PlayerBackHandler(enabled = true, onBack = onDismiss)
    val characters by produceState<List<BookCharacter>>(initialValue = emptyList(), state.bookName, state.author) {
        value = withContext(Dispatchers.IO) {
            val bookKey = ReadBook.book?.characterBookKey().orEmpty()
            if (bookKey.isBlank()) emptyList() else appDb.bookCharacterDao.characters(bookKey)
        }
    }
    var roleType by remember(segment.key) {
        mutableStateOf(
            segment.roleType.takeIf { it in setOf("narrator", "character", "thought") }
                ?: "character"
        )
    }
    var query by remember(segment.key) { mutableStateOf("") }
    var selectedCharacterId by remember(segment.key) { mutableStateOf(segment.characterId) }
    var selectedCharacterName by remember(segment.key) { mutableStateOf(segment.characterName) }
    val filteredCharacters = remember(characters, query) {
        val keyword = query.trim()
        if (keyword.isBlank()) {
            characters
        } else {
            characters.filter { character ->
                character.displayName().contains(keyword, ignoreCase = true) ||
                        character.name.contains(keyword, ignoreCase = true) ||
                        character.identity.contains(keyword, ignoreCase = true)
            }
        }
    }
    val canSave = roleType == "narrator" || selectedCharacterId > 0L || selectedCharacterName.isNotBlank()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.22f))
            .systemBarsPadding()
            .padding(22.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp),
            shape = LocalContext.current.composePanelShape(),
            color = colors.panelStrong.copy(alpha = 0.98f),
            border = BorderStroke(1.dp, colors.panelBorder),
            shadowElevation = 16.dp
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "修改片段分配",
                            color = colors.primaryText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "段落 ${segment.paragraphIndex + 1}",
                            color = colors.subtleText,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    RoleDialogAction("取消", colors, onDismiss)
                }
                Text(
                    text = segment.text,
                    color = colors.primaryText,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("narrator", "character", "thought").forEach { type ->
                        RoleEditChoice(
                            text = roleTypeLabel(type),
                            selected = roleType == type,
                            colors = colors,
                            onClick = {
                                roleType = type
                                if (type == "narrator") {
                                    selectedCharacterId = 0L
                                    selectedCharacterName = ""
                                }
                            }
                        )
                    }
                }
                AnimatedVisibility(visible = roleType != "narrator") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            label = { Text("搜索角色") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (filteredCharacters.isEmpty()) {
                                item {
                                    Text(
                                        text = "没有可选角色",
                                        color = colors.secondaryText,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(vertical = 12.dp)
                                    )
                                }
                            } else {
                                items(filteredCharacters, key = { it.id }) { character ->
                                    RoleCharacterChoiceRow(
                                        character = character,
                                        selected = selectedCharacterId == character.id,
                                        colors = colors,
                                        onClick = {
                                            selectedCharacterId = character.id
                                            selectedCharacterName = character.name
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        onClick = {
                            if (canSave) {
                                onSave(roleType, selectedCharacterId, selectedCharacterName)
                            }
                        },
                        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
                        color = if (canSave) colors.accent.copy(alpha = 0.20f) else colors.panel.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, if (canSave) colors.accent.copy(alpha = 0.35f) else colors.panelBorder)
                    ) {
                        Text(
                            text = "保存",
                            color = if (canSave) colors.accent else colors.subtleText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleEditChoice(
    text: String,
    selected: Boolean,
    colors: PlayerColors,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = if (selected) colors.accent.copy(alpha = 0.18f) else colors.panel.copy(alpha = 0.58f),
        border = BorderStroke(1.dp, if (selected) colors.accent.copy(alpha = 0.35f) else colors.panelBorder)
    ) {
        Text(
            text = text,
            color = if (selected) colors.accent else colors.secondaryText,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun RoleCharacterChoiceRow(
    character: BookCharacter,
    selected: Boolean,
    colors: PlayerColors,
    onClick: () -> Unit
) {
    val route = remember(character.speechRouteJson) { SpeechRoute.fromJson(character.speechRouteJson) }
    val voice = route.speakerName
        .ifBlank { route.toneID }
        .ifBlank { route.groupName }
        .ifBlank { if (route.isConfigured) "已绑定发言人" else "未绑定发言人" }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = if (selected) colors.accent.copy(alpha = 0.16f) else colors.panel.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, if (selected) colors.accent.copy(alpha = 0.36f) else colors.panelBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = character.displayName(),
                    color = colors.primaryText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val detail = listOf(character.genderLabel(), character.identity, voice)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (detail.isNotBlank()) {
                    Text(
                        text = detail,
                        color = colors.secondaryText,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            if (selected) {
                Text("已选", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun RoleTypeChip(
    roleType: String,
    colors: PlayerColors,
    danger: Boolean
) {
    val color = when {
        danger -> Color(0xFFFF8A9A)
        roleType == "narrator" -> colors.subtleText
        roleType == "thought" -> Color(0xFFBFA7FF)
        roleType == "character" -> colors.accent
        else -> colors.secondaryText
    }
    Surface(
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, Color.Transparent)
    ) {
        Text(
            text = roleTypeLabel(roleType),
            color = color,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun roleTypeLabel(roleType: String): String {
    return when (roleType) {
        "narrator" -> "旁白"
        "character" -> "角色"
        "thought" -> "心理"
        else -> "其他"
    }
}

private fun roleStatusLabel(state: AiReadAloudRoleState): String {
    return when (state.status) {
        AiReadAloudRoleState.STATUS_RUNNING -> "分配中"
        AiReadAloudRoleState.STATUS_SUCCESS -> "已完成"
        AiReadAloudRoleState.STATUS_FALLBACK -> "Fallback"
        AiReadAloudRoleState.STATUS_FAILED -> "失败"
        AiReadAloudRoleState.STATUS_SKIPPED -> "已缓存"
        else -> "待处理"
    }
}

private fun roleSourceLabel(source: String): String {
    return when (source) {
        AiReadAloudRoleState.SOURCE_AI -> "AI 原始结果"
        AiReadAloudRoleState.SOURCE_RULE -> "本地预处理"
        AiReadAloudRoleState.SOURCE_AI_CONFIRM -> "AI 确认"
        AiReadAloudRoleState.SOURCE_RESOLVED -> "已匹配角色"
        AiReadAloudRoleState.SOURCE_CACHE -> "缓存"
        AiReadAloudRoleState.SOURCE_FALLBACK -> "默认切分"
        else -> "等待结果"
    }
}

private fun roleSpeakerLine(segment: AiReadAloudRolePreviewSegment): String {
    val roleName = when {
        segment.roleType == "narrator" -> "旁白"
        segment.characterName.isBlank() -> "未识别角色"
        segment.matchedCharacter -> segment.characterName
        else -> "${segment.characterName}（未匹配）"
    }
    val voice = roleSegmentVoiceLabel(segment).takeIf { it.isNotBlank() }
        ?: if (roleSegmentNeedsVoice(segment) && segment.matchedCharacter) "未绑定发言人" else null
    val emotion = segment.emotionName.takeIf { it.isNotBlank() }
    return buildList {
        add(roleName)
        voice?.let(::add)
        emotion?.let(::add)
    }.joinToString(" · ")
}

private fun roleSegmentNeedsVoice(segment: AiReadAloudRolePreviewSegment): Boolean {
    return segment.roleType == "character" || segment.roleType == "thought"
}

private fun roleSegmentVoiceLabel(segment: AiReadAloudRolePreviewSegment): String {
    return segment.speakerName
        .ifBlank { segment.toneID }
        .ifBlank { segment.groupName }
        .ifBlank {
            when (segment.engineType) {
                SpeechRoute.ENGINE_SYSTEM -> "系统语音"
                SpeechRoute.ENGINE_HTTP -> "HTTP TTS"
                SpeechRoute.ENGINE_PLUGIN -> "插件语音"
                else -> ""
            }
        }
}

private fun playerModeVisualHeight(fontScale: Float): Dp = maxOf(34.dp,(16f*fontScale+8f).dp)

/** Match the center mode pills' actual artwork height while keeping the entire
 * existing native button a >=48dp accessible press target. */
@Composable
private fun CompactPlayerHeaderIcon(icon: Int, label: String, tag: String,
    visualHeight: Dp, colors: PlayerColors, onClick: () -> Unit) {
    val hitSize=maxOf(48.dp,visualHeight)
    val target=Modifier.size(hitSize).testTag(tag).semantics(mergeDescendants=true) { }
    val fill=Color(PlayerControlTones.surface(colors.panelStrong.toArgb(),colors.primaryText.toArgb(),.055f))
    val ink=Color(PlayerControlTones.ink(colors.primaryText.toArgb(),fill.toArgb()))
    val artwork: @Composable () -> Unit = {
        Box(Modifier.size(visualHeight).testTag("$tag:visual").clip(CircleShape).background(fill),
            contentAlignment=Alignment.Center) {
            Icon(painterResource(icon),contentDescription=label,tint=ink,
                modifier=Modifier.size(20.dp))
        }
    }
    if (useMiuixChrome()) {
        MiuixButton(onClick=onClick,modifier=target,cornerRadius=hitSize/2,
            minWidth=hitSize,minHeight=hitSize,insideMargin=PaddingValues(0.dp),
            colors=MiuixButtonDefaults.buttonColors(color=Color.Transparent,disabledColor=Color.Transparent,
                contentColor=ink,disabledContentColor=ink.copy(alpha=.38f))) { artwork() }
    } else {
        FilledIconButton(onClick=onClick,modifier=target,shape=CircleShape,
            colors=IconButtonDefaults.filledIconButtonColors(
                containerColor=Color.Transparent,contentColor=ink),content=artwork)
    }
}

@Composable
private fun HeaderIconButton(
    icon: Int,
    contentDescription: String,
    colors: PlayerColors,
    onClick: () -> Unit
) {
    PlayerRoundIconAction(icon, contentDescription, colors, onClick)
}

@Composable
private fun PlayerRoundIconAction(
    icon: Int,
    label: String,
    colors: PlayerColors,
    onClick: () -> Unit,
    enabled: Boolean = true,
    transportTag: String? = null
) {
    val diameter = 48.dp
    val fill = if (enabled) Color(PlayerControlTones.surface(colors.panelStrong.toArgb(),
        colors.primaryText.toArgb(), .055f)) else Color.Transparent
    val ink = if (enabled) colors.primaryText else colors.primaryText.copy(alpha = 0.38f)
    // Keep the actual native transport node mounted across enabled changes.
    // Miuix disabled buttons may omit clickable semantics; publish Disabled
    // on this exact button while retaining its own label and touch geometry.
    val target = Modifier.size(diameter).then(if (transportTag != null)
        Modifier.testTag(transportTag).semantics(mergeDescendants = true) {
            if (!enabled) disabled()
        } else Modifier)
    val visual: @Composable () -> Unit = {
        Icon(painterResource(icon), contentDescription = label, tint = ink,
            modifier = Modifier.size(if (enabled) 25.dp else AppChromeSpacing.IconSize))
    }
    val action = { if (enabled) onClick() }
    if (useMiuixChrome()) {
        MiuixIconButton(onClick = action, enabled = enabled, modifier = target,
            backgroundColor = fill, cornerRadius = diameter / 2,
            minWidth = diameter, minHeight = diameter, content = visual)
    } else {
        FilledIconButton(onClick = action, enabled = enabled, modifier = target,
            shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = fill, contentColor = ink,
                disabledContainerColor = Color.Transparent, disabledContentColor = ink), content = visual)
    }
}

@Composable
internal fun ModeSwitch(
    mode: ReadAloudPlayerPanel.DisplayMode,
    multiRoleEnabled: Boolean,
    colors: PlayerColors,
    onModeChange: (ReadAloudPlayerPanel.DisplayMode) -> Unit
) {
    val modes = remember(multiRoleEnabled) {
        buildList {
            add(ReadAloudPlayerPanel.DisplayMode.Immersive to "沉浸")
            if (multiRoleEnabled) add(ReadAloudPlayerPanel.DisplayMode.Scene to "情景")
            add(ReadAloudPlayerPanel.DisplayMode.Text to "原文")
        }
    }
    val fontScale = LocalDensity.current.fontScale
    val minCell = maxOf(48.dp, (30f * fontScale + 8f).dp)
    val desiredCell = maxOf(84.dp, minCell)
    val gap = 3.dp
    val minRow = minCell * modes.size.toFloat() + gap * (modes.size - 1).toFloat()
    val desiredRow = desiredCell * modes.size.toFloat() + gap * (modes.size - 1)
    BoxWithConstraints(Modifier.widthIn(max = desiredRow).fillMaxWidth()) {
        val scrolling = maxWidth < minRow
        val cellWidth = if (scrolling) minCell else (maxWidth - gap * (modes.size - 1)) / modes.size.toFloat()
        val visibleHeight = playerModeVisualHeight(fontScale)
        Row(
            modifier = if (scrolling) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                else Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEach { (displayMode, text) ->
                ModeChip(
                    text = text,
                    modeKey = displayMode.name,
                    selected = mode == displayMode,
                    fullscreenHint = mode == ReadAloudPlayerPanel.DisplayMode.Scene &&
                            displayMode == ReadAloudPlayerPanel.DisplayMode.Scene,
                    showHintIcon = cellWidth >= (28f * fontScale + 18f).dp,
                    colors = colors,
                    visualHeight = visibleHeight,
                    modifier = Modifier.width(cellWidth)
                ) {
                    onModeChange(displayMode)
                }
            }
        }
    }
}

@Composable
private fun ModeChip(
    text: String,
    modeKey: String,
    selected: Boolean,
    fullscreenHint: Boolean,
    showHintIcon: Boolean,
    colors: PlayerColors,
    visualHeight: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val miuix = useMiuixChrome()
    val shape = RoundedCornerShape(14.dp)
    val selectedFill = if (miuix) colors.primaryText.copy(alpha = 1f) else MaterialTheme.colorScheme.primaryContainer
    val ink = if (selected) Color(PlayerControlTones.ink(
        if (miuix) colors.background.toArgb() else MaterialTheme.colorScheme.onPrimaryContainer.toArgb(), selectedFill.toArgb()
    )) else colors.secondaryText
    val fill = if (selected) selectedFill else colors.panel.copy(alpha = .72f)
    val hit = modifier.heightIn(min = 48.dp)
        .testTag("player-mode:$modeKey")
        .semantics {
            this.selected = selected
            role = Role.Tab
            if (fullscreenHint) stateDescription = "已选中，再点进入全屏"
        }
    val visual: @Composable () -> Unit = {
        Box(
            Modifier.fillMaxWidth().height(visualHeight)
                .testTag("player-mode:$modeKey:visual")
                .clip(shape).background(fill),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)
            ) {
                Text(text, color = ink, fontSize = 13.sp, lineHeight = 16.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                if (fullscreenHint && showHintIcon) {
                    Icon(painterResource(R.drawable.ic_fullscreen), contentDescription = null,
                        tint = ink, modifier = Modifier.size(12.dp))
                }
            }
        }
    }
    if (miuix) {
        // Real Miuix press/feedback with an independent compact pill inside
        // the full cell. A repeated selected Scene tap still reaches onClick.
        MiuixButton(
            onClick = onClick, modifier = hit,
            cornerRadius = 14.dp, minWidth = 0.dp, minHeight = 48.dp,
            insideMargin = PaddingValues(0.dp),
            colors = MiuixButtonDefaults.buttonColors(
                color = Color.Transparent, disabledColor = Color.Transparent,
                contentColor = ink, disabledContentColor = ink.copy(alpha = 0.38f)
            )
        ) { visual() }
    } else {
        // Native Material Tab keeps selectable semantics/ripple; its approved
        // tonal pill is the visual child and retains the full 48dp hit bounds.
        Tab(selected = selected, onClick = onClick, modifier = hit,
            selectedContentColor = ink, unselectedContentColor = ink) { visual() }
    }
}

@Composable
private fun PortraitPlayerBody(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    short: Boolean,
    veryShort: Boolean,
    sceneFullscreen: Boolean,
    sceneFullscreenTopInset: Dp,
    animateTextChanges: Boolean,
    onCueSelect: (Int) -> Unit,
    onSwipeModeChange:(ReadAloudPlayerPanel.DisplayMode)->Unit,
    swipeEnabled:Boolean,
    dockUnderlap: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    if (state.roleBlockingCurrentContent) {
        RoleAssigningBody(state = state, colors = colors, modifier = modifier)
        return
    }
    val textScale = rememberReadAloudPlayerTextScale()
    ReadAloudModePager(state.mode,state.multiRoleEnabled,swipeEnabled,
        readerMotionEnabled(LocalContext.current,state.foregroundActive),onSwipeModeChange,modifier) { pageMode ->
        val pageState=state.copy(mode=pageMode)
        when (pageMode) {
        ReadAloudPlayerPanel.DisplayMode.Immersive -> ImmersivePlayerStage(
            state = pageState,
            colors = colors,
            textScale = textScale,
            short = short,
            veryShort = veryShort,
            animateTextChanges = animateTextChanges,
            modifier = Modifier.fillMaxSize()
        )

        ReadAloudPlayerPanel.DisplayMode.Scene -> ScenePlayerStage(
            state = pageState,
            colors = colors,
            textScale = textScale,
            compact = short,
            fullscreen = sceneFullscreen && pageMode==state.mode,
            fullscreenTopInset = sceneFullscreenTopInset,
            dockUnderlap = dockUnderlap,
            onCueSelect = { index -> if(pageMode==state.mode)onCueSelect(index) },
            modifier = Modifier.fillMaxSize()
        )

        ReadAloudPlayerPanel.DisplayMode.Text -> LyricsPlayerStage(
            state = pageState,
            colors = colors,
            textScale = textScale,
            compact = short,
            maxParagraphs = if (veryShort) 5 else 7,
            animateTextChanges = animateTextChanges,
            dockUnderlap = dockUnderlap,
            onCueSelect = { index -> if(pageMode==state.mode)onCueSelect(index) },
            modifier = Modifier.fillMaxSize()
        )
        }
    }
}

@Composable
private fun LandscapePlayerBody(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    short: Boolean,
    sceneFullscreen: Boolean,
    sceneFullscreenTopInset: Dp,
    animateTextChanges: Boolean,
    onCueSelect: (Int) -> Unit,
    onSwipeModeChange:(ReadAloudPlayerPanel.DisplayMode)->Unit,
    swipeEnabled:Boolean,
    modifier: Modifier = Modifier
) {
    PortraitPlayerBody(
        state = state,
        colors = colors,
        short = short,
        veryShort = true,
        sceneFullscreen = sceneFullscreen,
        sceneFullscreenTopInset = sceneFullscreenTopInset,
        animateTextChanges = animateTextChanges,
        onCueSelect = onCueSelect,
        onSwipeModeChange = onSwipeModeChange,
        swipeEnabled = swipeEnabled,
        modifier = modifier
    )
}

@Composable
private fun RoleAssigningBody(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.5.dp,
                color = colors.accent,
                trackColor = Color.Transparent
            )
            Text(
                text = state.roleBlockingText.ifBlank { "当前章节角色分配中" },
                color = colors.primaryText,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                text = "分配完成后再显示本章内容",
                color = colors.secondaryText,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ImmersivePlayerStage(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    textScale: Int,
    short: Boolean,
    veryShort: Boolean,
    animateTextChanges: Boolean,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier) {
        val fontScale = LocalDensity.current.fontScale
        val bodyLayout = ReadAloudPanelLayout.immersiveLayout(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            fontScale = fontScale,
            textScalePercent = textScale
        )
        val inlineIdentity: @Composable () -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverArt(state = state, colors = colors, width = bodyLayout.coverWidthDp.dp)
                Box(Modifier.weight(1f)) {
                    BookIdentity(state = state, colors = colors, centered = false, compact = true)
                }
            }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(state.focusText.key) { scroll.scrollTo(0) }
        if (bodyLayout.textFirst) {
            // At extreme height/font scale, text comes first and all content is vertically reachable.
            // No nested, unbounded scroll containers.
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FocusSentenceBody(state, colors, textScale, true, animateTextChanges, Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Start, scrollable = false, scroll = scroll)
                inlineIdentity()
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (bodyLayout.inlineIdentity) {
                    inlineIdentity()
                    Spacer(Modifier.height(8.dp))
                } else {
                    CoverArt(state = state, colors = colors, width = bodyLayout.coverWidthDp.dp)
                    Spacer(Modifier.height(10.dp))
                    BookIdentity(state = state, colors = colors, centered = true, compact = false)
                    Spacer(Modifier.height(10.dp))
                }
                FocusSentenceBody(
                    state = state,
                    colors = colors,
                    textScale = textScale,
                    compact = short || veryShort || bodyLayout.inlineIdentity,
                    animateTextChanges = animateTextChanges,
                    textAlign = TextAlign.Start,
                    scroll = scroll,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
        }
    }
}

@Composable
private fun LyricsPlayerStage(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    maxParagraphs: Int,
    animateTextChanges: Boolean,
    onCueSelect: (Int) -> Unit,
    dockUnderlap: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BookIdentity(
            state = state,
            colors = colors,
            centered = true,
            compact = compact
        )
        Spacer(modifier = Modifier.height(if (compact) 12.dp else 18.dp))
        LyricCueBody(
            state = state,
            colors = colors,
            textScale = textScale,
            compact = compact,
            maxParagraphs = maxParagraphs,
            animateTextChanges = animateTextChanges,
            onCueSelect = onCueSelect,
            dockUnderlap = dockUnderlap,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }
}

@Composable
private fun ScenePlayerStage(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    fullscreen: Boolean = false,
    fullscreenTopInset: Dp = 0.dp,
    onCueSelect: (Int) -> Unit,
    dockUnderlap: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = !fullscreen,
            enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                    expandVertically(tween(180, easing = FastOutSlowInEasing)),
            exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) +
                    fadeOut(tween(120, easing = FastOutSlowInEasing))
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BookIdentity(
                    state = state,
                    colors = colors,
                    centered = true,
                    compact = compact
                )
                Spacer(modifier = Modifier.height(if (compact) 10.dp else 16.dp))
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.TopCenter
        ) {
            val listState = rememberLazyListState()
            val sourceChanged by rememberUpdatedState(LocalPlayerBodySourceChanged.current)
            LaunchedEffect(listState, textScale) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .collect { sourceChanged() }
            }
            val density = LocalDensity.current
            val currentIndex = state.currentCueIndex.coerceIn(
                0,
                state.sceneSegments.lastIndex.coerceAtLeast(0)
            )
            val viewportTopInset = if (fullscreen) fullscreenTopInset.coerceAtLeast(58.dp) else 0.dp
            val visibleHeight = (maxHeight - viewportTopInset).coerceAtLeast(1.dp)
            val listTopPadding = 12.dp
            val listBottomPadding = if (fullscreen) 96.dp else 12.dp + dockUnderlap
            val stripPx = with(density) { dockUnderlap.roundToPx() }
            val currentScrollOffset = if (fullscreen) {
                with(density) {
                    -((visibleHeight * 0.5f) - if (compact) 30.dp else 36.dp)
                        .coerceAtLeast(0.dp)
                        .roundToPx()
                }
            } else {
                0
            }
            var programmaticScroll by remember(state.chapterKey) { mutableStateOf(false) }
            var lastSceneTarget by remember(state.chapterKey) { mutableStateOf<Int?>(null) }
            LaunchedEffect(state.chapterKey, fullscreen) {
                lastSceneTarget = null
            }
            var lastSceneTextScale by remember(state.chapterKey) { mutableIntStateOf(textScale) }
            LaunchedEffect(state.chapterKey, currentIndex, fullscreen, textScale) {
                val textChanged = lastSceneTextScale != textScale
                lastSceneTextScale = textScale
                if (textChanged) withFrameNanos {}
                val userScrolling = listState.isScrollInProgress && !programmaticScroll
                if (state.sceneSegments.isNotEmpty() && !userScrolling) {
                    val firstTarget = lastSceneTarget == null
                    val targetDistance = lastSceneTarget
                        ?.let { kotlin.math.abs(it - currentIndex) }
                        ?: 0
                    try {
                        programmaticScroll = true
                        if (firstTarget || textChanged) {
                            listState.scrollToItem(currentIndex, scrollOffset = currentScrollOffset)
                        } else if (lastSceneTarget != currentIndex) {
                            if (AppConfig.isEInkMode || !state.foregroundActive || targetDistance > 8) {
                                listState.scrollToItem(currentIndex, scrollOffset = currentScrollOffset)
                            } else {
                                listState.animateScrollToItem(currentIndex, scrollOffset = currentScrollOffset)
                            }
                        }
                    } finally {
                        programmaticScroll = false
                    }
                    lastSceneTarget = currentIndex
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = viewportTopInset)
                    .clipToBounds(),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = if (fullscreen) 780.dp else 760.dp),
                    contentPadding = PaddingValues(
                        top = listTopPadding,
                        bottom = listBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(
                        when {
                            fullscreen -> 14.dp
                            compact -> 9.dp
                            else -> 12.dp
                        }
                    )
                ) {
                    items(state.sceneSegments, key = { it.key }) { segment ->
                        val dockOccluded by remember(listState, segment.key, stripPx) {
                            derivedStateOf {
                                if (stripPx <= 0) return@derivedStateOf false
                                val info = listState.layoutInfo
                                info.visibleItemsInfo.firstOrNull { it.key == segment.key }?.let {
                                    playerCueHiddenByDock(it.offset, info.viewportEndOffset, stripPx)
                                } ?: false
                            }
                        }
                        SceneSegmentRow(
                            segment = segment,
                            current = segment.index == currentIndex,
                            colors = colors,
                            textScale = textScale,
                            compact = compact,
                            fullscreen = fullscreen,
                            dockOccluded = dockOccluded,
                            onClick = {
                                if (!dockOccluded) onCueSelect(segment.chapterPosition)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneSegmentRow(
    segment: ReadAloudPlayerPanel.SceneSegmentUi,
    current: Boolean,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    fullscreen: Boolean,
    dockOccluded: Boolean = false,
    onClick: () -> Unit
) {
    val accessibility = if (dockOccluded) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier
    if (segment.narrator) {
        val interactionSource = remember { MutableInteractionSource() }
        val maxWidth = if (fullscreen) 560.dp else 430.dp
        val textColor = when {
            current && fullscreen -> colors.primaryText.copy(alpha = 0.78f)
            current -> colors.secondaryText.copy(alpha = 0.86f)
            fullscreen -> colors.subtleText.copy(alpha = 0.74f)
            else -> colors.subtleText
        }
        Row(
            modifier = Modifier.fillMaxWidth().then(accessibility),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = segment.text,
                color = textColor,
                fontSize = ReadAloudPlayerTypography.font(
                    if (compact) 12f else if (fullscreen) 14f else 13f, textScale, 11f).sp,
                lineHeight = ReadAloudPlayerTypography.line(
                    if (compact) 12f else if (fullscreen) 14f else 13f,
                    if (compact) 18f else if (fullscreen) 23f else 20f, textScale, 11f).sp,
                fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .then(accessibility)
                    .clickable(
                        enabled = !dockOccluded,
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick
                    )
                    .padding(
                        horizontal = if (fullscreen) 20.dp else 14.dp,
                        vertical = if (fullscreen) 9.dp else 6.dp
                    )
            )
        }
        return
    }
    Box(modifier = Modifier.fillMaxWidth().then(accessibility)) {
        Row(
            modifier = Modifier
                .fillMaxWidth(if (fullscreen) 0.88f else 0.86f)
                .align(if (segment.leftSide) Alignment.CenterStart else Alignment.CenterEnd),
            horizontalArrangement = if (segment.leftSide) Arrangement.Start else Arrangement.End,
            verticalAlignment = Alignment.Top
        ) {
            if (segment.leftSide) {
                SceneAvatar(segment, colors, compact)
                Spacer(modifier = Modifier.width(6.dp))
                SceneBubbleArrow(leftSide = true, current = current, colors = colors)
                SceneBubble(
                    segment = segment,
                    current = current,
                    colors = colors,
                    textScale = textScale,
                    compact = compact,
                    fullscreen = fullscreen,
                    dockOccluded = dockOccluded,
                    onClick = onClick,
                    modifier = Modifier.weight(1f, fill = false)
                )
            } else {
                SceneBubble(
                    segment = segment,
                    current = current,
                    colors = colors,
                    textScale = textScale,
                    compact = compact,
                    fullscreen = fullscreen,
                    dockOccluded = dockOccluded,
                    onClick = onClick,
                    modifier = Modifier.weight(1f, fill = false)
                )
                SceneBubbleArrow(leftSide = false, current = current, colors = colors)
                Spacer(modifier = Modifier.width(6.dp))
                SceneAvatar(segment, colors, compact)
            }
        }
    }
}

@Composable
private fun SceneBubbleArrow(
    leftSide: Boolean,
    current: Boolean,
    colors: PlayerColors
) {
    val arrowColor = sceneBubbleFillColor(
        leftSide = leftSide,
        current = current,
        colors = colors
    )
    Canvas(
        modifier = Modifier
            .padding(top = 14.dp)
            .size(width = 8.dp, height = 14.dp)
    ) {
        val path = androidx.compose.ui.graphics.Path().apply {
            if (leftSide) {
                moveTo(size.width, 0f)
                lineTo(0f, size.height / 2f)
                lineTo(size.width, size.height)
            } else {
                moveTo(0f, 0f)
                lineTo(size.width, size.height / 2f)
                lineTo(0f, size.height)
            }
            close()
        }
        drawPath(path, arrowColor)
    }
}

@Composable
private fun SceneBubble(
    segment: ReadAloudPlayerPanel.SceneSegmentUi,
    current: Boolean,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    fullscreen: Boolean,
    dockOccluded: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bubbleColor = sceneBubbleFillColor(segment.leftSide, current, colors)
    val textColor = Color(PlayerControlTones.ink(colors.primaryText.toArgb(), bubbleColor.toArgb()))
    val actionShape = LocalContext.current.composeActionShape()
    val maxWidth = when {
        fullscreen -> 540.dp
        compact -> 460.dp
        else -> 520.dp
    }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .widthIn(max = maxWidth)
            .shadow(
                elevation = if (current) 2.dp else 0.dp,
                shape = actionShape,
                clip = false
            )
    ) {
        Column(
            modifier = Modifier
                .clip(actionShape)
                .background(bubbleColor)
                .then(if (current) Modifier.border(1.dp,
                    Color(PlayerControlTones.ink(colors.accent.toArgb(), bubbleColor.toArgb())), actionShape) else Modifier)
                .then(if (dockOccluded) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
                .clickable(
                    enabled = !dockOccluded,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
                .padding(
                    horizontal = if (fullscreen) 15.dp else 13.dp,
                    vertical = if (fullscreen) 11.dp else 10.dp
                ),
            horizontalAlignment = if (segment.leftSide) Alignment.Start else Alignment.End
        ) {
            val emotion = segment.emotionName.takeIf { it.isNotBlank() }
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!segment.leftSide) {
                    emotion?.let {
                        Text(
                            text = it,
                            color = textColor,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                }
                Text(
                    text = segment.characterName,
                    color = textColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = if (segment.leftSide) TextAlign.Start else TextAlign.End,
                    modifier = Modifier.widthIn(max = if (compact) 230.dp else 280.dp)
                )
                if (segment.leftSide) {
                    emotion?.let {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = it,
                            color = textColor,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp)
                        )
                    }
                }
            }
            Text(
                text = segment.text,
                color = textColor,
                fontSize = ReadAloudPlayerTypography.font(
                    if (compact) 14f else if (fullscreen) 16f else 15f, textScale, 12f).sp,
                lineHeight = ReadAloudPlayerTypography.line(
                    if (compact) 14f else if (fullscreen) 16f else 15f,
                    if (compact) 21f else if (fullscreen) 24f else 23f, textScale, 12f).sp,
                modifier = Modifier.padding(top = 5.dp)
            )
        }
    }
}

private fun sceneBubbleFillColor(
    leftSide: Boolean,
    current: Boolean,
    colors: PlayerColors
): Color {
    if (leftSide) return (if (current) colors.panelStrong else colors.panel).copy(alpha = 1f)
    return Color(PlayerControlTones.surface(
        colors.panelStrong.toArgb(), colors.accent.toArgb(),
        if (current) 0.28f else 0.16f
    ))
}

@Composable
private fun SceneAvatar(
    segment: ReadAloudPlayerPanel.SceneSegmentUi,
    colors: PlayerColors,
    compact: Boolean
) {
    val context = LocalContext.current
    val size = if (compact) 34.dp else 38.dp
    val avatarPath = segment.avatar.ifBlank { null }
    val bitmap by produceState<Bitmap?>(initialValue = null, avatarPath, size) {
        value = null
        if (avatarPath.isNullOrBlank()) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val px = (size.value * context.resources.displayMetrics.density)
                    .roundToInt()
                    .coerceAtLeast(1)
                ImageLoader.loadBitmap(context.applicationContext, avatarPath)
                    .centerCrop()
                    .submit(px, px)
                    .get()
            }.getOrNull()
        }
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.panel),
        contentAlignment = Alignment.Center
    ) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = segment.characterName,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            val initial = segment.characterName
                .trim()
                .firstOrNull()
                ?.toString()
                .orEmpty()
            if (initial.isNotBlank()) {
                Text(
                    text = initial,
                    color = colors.primaryText.copy(alpha = 0.82f),
                    fontSize = if (compact) 13.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_bottom_person_e),
                    contentDescription = segment.characterName,
                    tint = colors.subtleText,
                    modifier = Modifier.size(if (compact) 19.dp else 21.dp)
                )
            }
        }
    }
}

@Composable
private fun CoverArt(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    width: Dp,
    modifier: Modifier = Modifier
) {
    SharedPlayerFrontCover(PlayerCoverIdentity(state.bookName, state.author, state.coverUrl, state.sourceOrigin,
        state.coverForcePath, state.coverAllowNameOverlay), width, modifier, .75f, "player-cover-front")

}

@Composable
internal fun SharedPlayerFrontCover(identity: PlayerCoverIdentity, width: Dp,
    modifier: Modifier = Modifier, aspect: Float = .75f, tag: String = "player-cover-front") {
    BookCoverImage(
        path = identity.path, name = identity.name, author = identity.author, sourceOrigin = identity.sourceOrigin,
        modifier = modifier.width(width).aspectRatio(aspect).testTag(tag),
        style = CoverImageView.CoverStyle.DETAIL, loadOnlyWifi = false, preferThumb = false,
        forcePath = identity.forcePath, allowNameOverlay = identity.allowNameOverlay, fillBounds = true
    )
}

@Composable
private fun BookIdentity(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    centered: Boolean,
    compact: Boolean
) {
    Column(
        modifier = Modifier.widthIn(max = 560.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Text(
            text = state.bookName.ifBlank { "当前书籍" },
            color = colors.primaryText,
            fontSize = if (compact) 15.sp else 20.sp,
            fontWeight = if (compact) FontWeight.SemiBold else FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = state.chapterTitle.ifBlank { "当前章节" },
            color = colors.secondaryText,
            fontSize = if (compact) 11.sp else 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
        )
    }
}

@Composable
private fun FocusSentenceBody(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    animateTextChanges: Boolean,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Center,
    scrollable: Boolean = true,
    scroll: androidx.compose.foundation.ScrollState
) {
    val focus = state.focusText.takeIf { it.text.isNotBlank() }
        ?: ReadAloudPlayerPanel.FocusTextUi(
            key = state.paragraphKey,
            sequence = state.paragraphSequence,
            text = state.paragraphText.ifBlank { "暂无当前段落" }
        )
    LaunchedEffect(focus.key) { scroll.scrollTo(0) }
    val content: @Composable () -> Unit = {
        AnimatedContent(
            targetState = focus,
            transitionSpec = {
                val direction = if (targetState.sequence >= initialState.sequence) 1 else -1
                val transform = if (animateTextChanges) {
                    (slideInVertically(tween(220)) { height -> height * direction / 5 } +
                            fadeIn(tween(180))) togetherWith
                            (slideOutVertically(tween(170)) { height -> -height * direction / 6 } +
                                    fadeOut(tween(130)))
                } else {
                    fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                }
                transform.using(SizeTransform(clip = true))
            },
            modifier = Modifier.fillMaxWidth(),
            label = "readAloudFocusText"
        ) { target ->
            Text(
                text = target.text,
                color = colors.primaryText,
                fontSize = ReadAloudPlayerTypography.font(if (compact) 20f else 23f, textScale, 16f).sp,
                lineHeight = ReadAloudPlayerTypography.line(
                    if (compact) 20f else 23f, if (compact) 29f else 32f, textScale, 16f).sp,
                fontWeight = FontWeight.Medium,
                // The current spoken sentence must not be clipped or ellipsized.
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
            )
        }
    }
    if (scrollable) {
        Column(
            modifier = modifier.clipToBounds().verticalScroll(scroll),
            verticalArrangement = Arrangement.Center
        ) { content() }
    } else {
        Column(modifier = modifier) { content() }
    }
}

@Composable
private fun LyricCueBody(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    maxParagraphs: Int,
    animateTextChanges: Boolean,
    onCueSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Center,
    dockUnderlap: Dp = 0.dp
) {
    val cues = state.textCues.ifEmpty {
        listOf(
            ReadAloudPlayerPanel.TextCueUi(
                index = state.paragraphIndex.coerceAtLeast(1),
                text = state.paragraphText.ifBlank { "暂无当前段落" },
                current = true,
                key = state.paragraphKey.ifBlank { state.paragraphIndex.toString() },
                sequence = state.paragraphSequence,
                chapterPosition = ReadBook.durChapterPos
            )
        )
    }
    val listState = rememberLazyListState()
            val sourceChanged by rememberUpdatedState(LocalPlayerBodySourceChanged.current)
            LaunchedEffect(listState, textScale) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .collect { sourceChanged() }
            }
    var userTouching by remember(state.chapterKey) { mutableStateOf(false) }
    var programmaticScroll by remember(state.chapterKey) { mutableStateOf(false) }
    var lastCenteredTarget by remember(state.chapterKey) { mutableStateOf<Int?>(null) }
    val currentIndex = state.currentCueIndex.coerceIn(0, cues.lastIndex)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(max = 720.dp)
    ) {
        val stripPx = with(LocalDensity.current) { dockUnderlap.roundToPx() }
        val centerPadding = ((maxHeight - dockUnderlap).coerceAtLeast(0.dp) / 2)
            .coerceAtLeast(if (compact) 42.dp else 58.dp)

        suspend fun centerCue(index: Int, animated: Boolean) {
            if (cues.isEmpty()) return
            val targetIndex = index.coerceIn(0, cues.lastIndex)
            var targetItem = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == targetIndex }
            if (targetItem == null) {
                listState.scrollToItem(targetIndex, scrollOffset = 0)
                targetItem = listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.index == targetIndex }
            }
            targetItem?.let { item ->
                val viewport = listState.layoutInfo
                val scrollDelta = if (item.size > viewport.viewportEndOffset - stripPx - viewport.viewportStartOffset) {
                    (item.offset - viewport.viewportStartOffset).toFloat()
                } else ReadAloudPanelLayout.centeredScrollDelta(
                    viewportStartOffset = viewport.viewportStartOffset,
                    viewportEndOffset = viewport.viewportEndOffset - stripPx,
                    itemOffset = item.offset,
                    itemSize = item.size
                )
                if (kotlin.math.abs(scrollDelta) >= 1f) {
                    if (animated) {
                        listState.animateScrollBy(scrollDelta)
                    } else {
                        listState.scrollBy(scrollDelta)
                    }
                }
            }
        }

        LaunchedEffect(state.chapterKey) {
            userTouching = false
            lastCenteredTarget = null
        }
        var lastLyricTextScale by remember(state.chapterKey) { mutableIntStateOf(textScale) }
        LaunchedEffect(state.chapterKey, currentIndex, textScale) {
            val textChanged = lastLyricTextScale != textScale
            lastLyricTextScale = textScale
            if (textChanged) withFrameNanos {}
            val userScrolling = listState.isScrollInProgress && !programmaticScroll
            if (!userTouching && !userScrolling && cues.isNotEmpty()) {
                val firstTarget = lastCenteredTarget == null
                try {
                    programmaticScroll = true
                    centerCue(
                        index = currentIndex,
                        animated = !firstTarget && !textChanged && !AppConfig.isEInkMode && state.foregroundActive
                    )
                } finally {
                    programmaticScroll = false
                }
                lastCenteredTarget = currentIndex
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state.chapterKey) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            userTouching = event.changes.any { it.pressed }
                        }
                    }
                },
            contentPadding = PaddingValues(top = centerPadding, bottom = centerPadding + dockUnderlap),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
            horizontalAlignment = when (textAlign) {
                TextAlign.Start -> Alignment.Start
                TextAlign.End -> Alignment.End
                else -> Alignment.CenterHorizontally
            }
        ) {
            itemsIndexed(cues, key = { _, cue -> cue.key }) { _, cue ->
                val dockOccluded by remember(listState, cue.key, stripPx) {
                    derivedStateOf {
                        if (stripPx <= 0) return@derivedStateOf false
                        val info = listState.layoutInfo
                        info.visibleItemsInfo.firstOrNull { it.key == cue.key }?.let {
                            playerCueHiddenByDock(it.offset, info.viewportEndOffset, stripPx)
                        } ?: false
                    }
                }
                LyricCueLine(
                    cue = cue,
                    current = cue.index - 1 == currentIndex,
                    colors = colors,
                    textScale = textScale,
                    compact = compact,
                            textAlign = textAlign,
                    animate = animateTextChanges,
                    dockOccluded = dockOccluded,
                    onClick = {
                        userTouching = false
                        if (!dockOccluded) onCueSelect(cue.chapterPosition)
                    }
                )
            }
        }
    }
}

@Composable
private fun LyricCueLine(
    cue: ReadAloudPlayerPanel.TextCueUi,
    current: Boolean,
    colors: PlayerColors,
    textScale: Int,
    compact: Boolean,
    textAlign: TextAlign,
    animate: Boolean,
    dockOccluded: Boolean = false,
    onClick: () -> Unit
) {
    val emphasis by animateFloatAsState(
        targetValue = if (current) 1f else 0f,
        animationSpec = tween(if (animate) 220 else 1),
        label = "readAloudCueEmphasis"
    )
    val fontSize = ReadAloudPlayerTypography.font(if (compact) 20f else 23f, textScale, 16f).sp
    val lineHeight = ReadAloudPlayerTypography.line(if (compact) 20f else 23f, if (compact) 28f else 32f, textScale, 16f).sp
    Text(
        text = cue.text,
        color = colors.primaryText.copy(alpha = 0.36f + emphasis * 0.58f),
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = if (current) Int.MAX_VALUE else 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (dockOccluded) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
            .clickable(enabled = !dockOccluded, onClick = onClick)
    )
}

@Composable
private fun LyricParagraphLine(
    paragraph: ReadAloudPlayerPanel.ParagraphUi,
    colors: PlayerColors,
    compact: Boolean,
    currentMaxLines: Int,
    textAlign: TextAlign,
    animate: Boolean
) {
    val emphasis by animateFloatAsState(
        targetValue = if (paragraph.current) 1f else 0f,
        animationSpec = tween(if (animate) 220 else 1),
        label = "readAloudLyricEmphasis"
    )
    val fontSize = when {
        compact -> 14f + emphasis * 6f
        else -> 15f + emphasis * 8f
    }
    val lineHeight = when {
        compact -> 21f + emphasis * 7f
        else -> 23f + emphasis * 9f
    }
    Text(
        text = paragraph.text,
        color = colors.primaryText.copy(alpha = 0.36f + emphasis * 0.58f),
        fontSize = fontSize.sp,
        lineHeight = lineHeight.sp,
        fontWeight = if (paragraph.current) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = if (paragraph.current) currentMaxLines else 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = Modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MinimalProgress(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onProgressSeek: (Float) -> Unit
) {
    var draggingProgress by remember(state.chapterKey) { mutableStateOf<Float?>(null) }
    fun snapProgress(value: Float): Float {
        val maxIndex = state.paragraphCount - 1
        if (maxIndex <= 0) return 0f
        return ((value.coerceIn(0f, 1f) * maxIndex).roundToInt() / maxIndex.toFloat())
            .coerceIn(0f, 1f)
    }
    val progress = (draggingProgress ?: state.progress).coerceIn(0f, 1f)
    val enabled = state.paragraphCount > 1
    val chapterLabel = state.chapterIndexText.ifBlank { "章节" }
    val paragraphLabel = draggingProgress?.let { value ->
        if (state.paragraphCount > 0) {
            "${(value * (state.paragraphCount - 1)).roundToInt() + 1}/${state.paragraphCount}"
        } else state.progressText
    } ?: state.progressText
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val thumbColor = if (enabled) colors.accent else colors.subtleText
    val trackColor = colors.secondaryText.copy(alpha = .20f)
    val change: (Float) -> Unit = { draggingProgress = snapProgress(it) }
    val finish: () -> Unit = {
        draggingProgress?.let(onProgressSeek)
        draggingProgress = null
    }
    val nativeModifier = Modifier.fillMaxWidth().height(48.dp).testTag("player-progress")
        .semantics {
            // A semantic adjustment is a complete action, not a pointer drag.
            // Preserve the cue snap and suppress a duplicate already-current value.
            setProgress { value ->
                val snapped = snapProgress(value)
                if (!enabled || snapped == progress) false
                else {
                    draggingProgress = null
                    onProgressSeek(snapped)
                    true
                }
            }
        }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        if (useMiuixChrome()) {
            // Actual Miuix Slider owns touch, gesture state and finish callback.
            // Its native height parameter draws the approved thin rail. Add only
            // a decorative round position dot (no extra semantics/input/state).
            MiuixSlider(
                value = progress, onValueChange = change, onValueChangeFinished = finish,
                enabled = enabled, valueRange = 0f..1f, height = 5.dp, showKeyPoints = false,
                modifier = nativeModifier.drawWithContent {
                    drawContent()
                    val radius = 6.dp.toPx()
                    val fraction = if (rtl) 1f - progress else progress
                    val x = (size.width * fraction).coerceIn(radius, (size.width - radius).coerceAtLeast(radius))
                    drawCircle(thumbColor, radius = radius, center = Offset(x, size.height / 2f))
                },
                colors = MiuixSliderDefaults.sliderColors(
                    foregroundColor = thumbColor, disabledForegroundColor = colors.subtleText,
                    backgroundColor = trackColor, disabledBackgroundColor = trackColor,
                    thumbColor = thumbColor, disabledThumbColor = colors.subtleText
                )
            )
        } else {
            // Native Material Slider with the confirmed small round thumb / thin
            // track, rather than the default large expressive vertical thumb.
            val sliderState = remember(state.chapterKey) { SliderState(progress) }
            sliderState.value = progress
            Slider(
                state = sliderState, onValueChange = change, onValueChangeFinished = finish,
                enabled = enabled, modifier = nativeModifier,
                colors = SliderDefaults.colors(thumbColor = thumbColor, activeTrackColor = thumbColor),
                thumb = { Box(Modifier.size(14.dp).clip(CircleShape).background(thumbColor)) },
                track = {
                    Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                        val rounded = CornerRadius(size.height / 2f)
                        drawRoundRect(color = trackColor, cornerRadius = rounded)
                        val activeWidth = size.width * progress
                        if (activeWidth > 0f) drawRoundRect(
                            color = thumbColor,
                            topLeft = Offset(if (rtl) size.width - activeWidth else 0f, 0f),
                            size = Size(activeWidth, size.height), cornerRadius = rounded
                        )
                    }
                }
            )
        }
        Text("$chapterLabel · $paragraphLabel", color = colors.secondaryText,
            fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun PlayerControlDock(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    readerPrimaryAccent: Pair<Color, Color>,
    compact: Boolean,
    backdrop: io.legado.app.ui.widget.compose.LegadoBackdrop?,
    exposedDock:Boolean,
    readerOpacityPercent: Int?,
    modalContinuity: Boolean = false,
    activeSheet: PlayerSheet,
    onSheetChange: (PlayerSheet) -> Unit,
    onPlayPause: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenChapterList: () -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SharedPlayerTransportRow(state.playing, state.playbackBusy, compact, colors,
            onPlayPause = onPlayPause, onPreviousChapter = onPreviousChapter, onNextChapter = onNextChapter,
            opticalBackdrop = backdrop,exposedDock=exposedDock,readerOpacityPercent=readerOpacityPercent,
            modalContinuity=modalContinuity,readerPrimaryAccent=readerPrimaryAccent)
        SharedPlayerFeatureRow(listOf(
            PlayerFeatureAction("player-feature-chapter", R.drawable.ic_toc, context.getString(R.string.chapter_list), activeSheet == PlayerSheet.Chapter) { onSheetChange(PlayerSheet.Chapter) },
            PlayerFeatureAction("player-feature-timer", R.drawable.ic_time_add_24dp,
                if (state.timerMinute > 0) context.getString(R.string.timer_m, state.timerMinute) else context.getString(R.string.set_timer),
                activeSheet == PlayerSheet.Timer) { onSheetChange(PlayerSheet.Timer) },
            PlayerFeatureAction("player-feature-engine", R.drawable.ic_settings, "引擎", activeSheet == PlayerSheet.Engine) { onSheetChange(PlayerSheet.Engine) },
            PlayerFeatureAction("player-feature-characters", R.drawable.ic_bottom_person_e, "角色", activeSheet == PlayerSheet.Characters,
                selectedIcon = R.drawable.ic_bottom_person_s) { onSheetChange(PlayerSheet.Characters) }
        ), colors)

    }
}

/** The enabled reader primary has an exact opaque theme block, independent of
 * the dock/sample owner. Null is the existing general transport path. */
internal fun readerThemePrimaryBlock(accent: Pair<Color, Color>?, enabled: Boolean): Pair<Int, Int>? =
    accent?.takeIf { enabled }?.let {
        PlayerControlTones.accentBlock(it.first.toArgb(), it.second.toArgb())
    }

/** Debug binding of the actual native colored primary; never a raw lens receipt. */
internal data class PlayerPrimaryBlockSnapshot(
    val themeAccentArgb: Int, val fillArgb: Int, val inkArgb: Int
)
internal val PlayerPrimaryBlockKey = SemanticsPropertyKey<PlayerPrimaryBlockSnapshot>("PlayerPrimaryBlock")

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SharedPlayerTransportRow(playing: Boolean, busy: Boolean, compact: Boolean, colors: PlayerColors,
    onPlayPause: () -> Unit, onPreviousChapter: () -> Unit, onNextChapter: () -> Unit,
    previousEnabled: Boolean = true, playEnabled: Boolean = true, nextEnabled: Boolean = true,
    onStopLongPress: (() -> Unit)? = null, tagPrefix: String = "player",
    opticalBackdrop: io.legado.app.ui.widget.compose.LegadoBackdrop? = null,exposedDock:Boolean=false,
    readerOpacityPercent:Int?=null, modalContinuity:Boolean=false,
    readerPrimaryAccent: Pair<Color, Color>? = null) {
    val context = LocalContext.current
        Row(
            modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoundTransportButton(
                icon = R.drawable.ic_skip_previous,
                contentDescription = "上一章",
                colors = colors,
                enabled = previousEnabled, tag = "$tagPrefix-transport-previous", onClick = onPreviousChapter
            )
            val miuix = useMiuixChrome()
            // The expanded reader's primary action is a visible theme block,
            // not a sample-dependent transparent overlay. Use the original
            // palette, before dock-glass contrast may neutralize its accent.
            val readerBlock = remember(readerPrimaryAccent, playEnabled) {
                readerThemePrimaryBlock(readerPrimaryAccent, playEnabled)
            }
            val playFill = readerBlock?.let { Color(it.first) } ?:
                if (miuix) colors.primaryText.copy(alpha = 1f) else MaterialTheme.colorScheme.primaryContainer
            val playInk = readerBlock?.let { Color(it.second) } ?: Color(PlayerControlTones.ink(
                if (miuix) colors.background.toArgb() else MaterialTheme.colorScheme.onPrimaryContainer.toArgb(), playFill.toArgb()))
            val playIcon: @Composable (Color) -> Unit = { actualInk ->
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(25.dp),
                        strokeWidth = 2.5.dp,
                        color = actualInk,
                        trackColor = actualInk.copy(alpha = 0.18f)
                    )
                } else {
                    Icon(
                        painter = painterResource(if (playing) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp),
                        contentDescription = if (playing) context.getString(R.string.pause) else context.getString(R.string.audio_play),
                        tint = actualInk,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            val playSize = if (compact) 48.dp else 56.dp
            val playShape = if (miuix) RoundedCornerShape(18.dp) else CircleShape
            // Ordinary Miuix play remains its existing inverse solid button.
            // A genuine optical sample can instead use the already defined
            // native same-polarity tonal surface and paired readable ink.
            // This avoids whitening a dark cover just to support a black icon.
            val glassFill=if(miuix && readerBlock==null)colors.selectedSurface else playFill
            val glassInk=if(miuix && readerBlock==null)colors.selectedInk else playInk
            val primaryContent: @Composable BoxScope.(Color, Color, Modifier) -> Unit = { fill, actualInk, diagnostic ->
                val primaryBlockDiagnostic = if (io.legado.app.BuildConfig.DEBUG && readerBlock != null) {
                    Modifier.semantics {
                        this[PlayerPrimaryBlockKey] = PlayerPrimaryBlockSnapshot(
                            checkNotNull(readerPrimaryAccent).first.toArgb(), fill.toArgb(), actualInk.toArgb())
                    }
                } else Modifier
                val playModifier = Modifier.size(playSize).testTag("$tagPrefix-transport-play")
                    .then(diagnostic).then(primaryBlockDiagnostic)
                if (onStopLongPress != null) {
                    Box(playModifier.clip(playShape)
                        .background(fill).cancelTransportDrag(playEnabled)
                        .combinedClickable(enabled = playEnabled, role = androidx.compose.ui.semantics.Role.Button,
                            onClick = onPlayPause, onLongClickLabel = context.getString(R.string.stop), onLongClick = onStopLongPress), contentAlignment = Alignment.Center) { playIcon(actualInk) }
                } else if (miuix) {
                    MiuixIconButton(
                        onClick = onPlayPause, enabled = playEnabled, modifier = playModifier,
                        backgroundColor = fill, cornerRadius = 18.dp,
                        minWidth = playSize, minHeight = playSize, content = {playIcon(actualInk)}
                    )
                } else {
                    FilledIconButton(onClick = onPlayPause, enabled = playEnabled, modifier = playModifier, shape = playShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = fill, contentColor = actualInk), content = {playIcon(actualInk)})
                }
            }
            if (readerBlock != null) {
                // This enabled reader button was already barred from the local
                // lens. Keep the exact null-reader layout and native content,
                // without creating optical pressure/animation state that can
                // never draw a sample. The surrounding dock is unchanged.
                Box(Modifier.size(playSize), contentAlignment = Alignment.Center) {
                    primaryContent(playFill, playInk, Modifier)
                }
            } else {
                // Other transport surfaces keep the existing optical path,
                // including its hardware/contrast/sample and ordinary fallback.
                PlayerPrimaryOptic(playSize,playShape,
                    if(modalContinuity)glassFill else playFill,if(modalContinuity)glassInk else playInk,
                    colors,opticalBackdrop,playEnabled,exposedDock,
                    glassFill,glassInk,if(miuix).25f else .35f,readerOpacityPercent,
                    realTextSource = tagPrefix == "player", content = primaryContent)
            }
            RoundTransportButton(
                icon = R.drawable.ic_skip_next,
                contentDescription = "下一章",
                colors = colors,
                enabled = nextEnabled, tag = "$tagPrefix-transport-next", onClick = onNextChapter
            )
        }
}

@Composable
internal fun SharedPlayerFeatureRow(actions: List<PlayerFeatureAction>, colors: PlayerColors,
    tag: String = "player-features-strip") {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minWidth = ReadAloudPanelLayout.featureMinWidth(LocalDensity.current.fontScale).dp
        val scroll = maxWidth < minWidth * actions.size + 6.dp * (actions.size - 1).coerceAtLeast(0)
        Row(modifier = (if (scroll) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth()).testTag(tag),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            actions.forEach { action ->
                FeaturePill(icon = action.icon, tag = action.tag, selectedIcon = action.selectedIcon, text = action.text,
                    selected = action.selected, colors = colors, modifier = if (scroll) Modifier.width(minWidth) else Modifier.weight(1f),
                    enabled = action.enabled, onClick = action.onClick)
            }
        }
    }
}

@Composable
private fun RoundTransportButton(
    icon: Int,
    contentDescription: String,
    colors: PlayerColors,
    enabled: Boolean = true,
    tag: String,
    onClick: () -> Unit
) {
    PlayerRoundIconAction(icon, contentDescription, colors, onClick, enabled, tag)
}

@Composable
private fun FeaturePill(
    icon: Int,
    tag: String,
    selectedIcon: Int = icon,
    text: String,
    selected: Boolean,
    colors: PlayerColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val contentColor = if (selected) colors.selectedInk else colors.primaryText
    val fill = if (selected) colors.selectedSurface else Color.Transparent
    val hit = modifier.heightIn(min = 48.dp).testTag(tag).semantics { this.selected = selected }
    val body: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                painter = painterResource(if (selected) selectedIcon else icon),
                contentDescription = null, tint = contentColor, modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.height(2.dp))
            Text(text = text, color = contentColor, fontSize = 11.sp, lineHeight = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center)
        }
    }
    if (useMiuixChrome()) {
        MiuixButton(onClick = onClick, enabled = enabled, modifier = hit, cornerRadius = 14.dp,
            minWidth = 0.dp, minHeight = 48.dp, insideMargin = PaddingValues(0.dp),
            colors = MiuixButtonDefaults.buttonColors(color = fill, disabledColor = fill,
                contentColor = contentColor, disabledContentColor = contentColor.copy(alpha = 0.38f))) { body() }
    } else {
        TextButton(onClick = onClick, enabled = enabled, modifier = hit, shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.textButtonColors(containerColor = fill, contentColor = contentColor),
            contentPadding = PaddingValues(0.dp)) { body() }
    }
}

@Composable
private fun PlayerSheetPanel(
    sheet: PlayerSheet,
    backdrop: io.legado.app.ui.widget.compose.LegadoBackdrop?,
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    readerOpacityPercent: Int?,
    onOpenChapterList: () -> Unit,
    chapterOpenToken: Int,
    chapterSheetVisible: Boolean,
    onChapterSelect: (String, Int) -> Unit,
    onTimerChange: (Int) -> Unit,
    onEngineSelect: (SpeechSelectionRequest) -> Unit,
    onOpenVoiceManagement: () -> Unit,
    onOpenCharacters: () -> Unit,
    onRetryRoleAssignment: () -> Unit = {},
    onOpenRoleDetailFromSheet: () -> Unit = {},
    rolePopupReturnOwner: RolePopupReturnOwner? = null,
    rolePopupLocation: RolePopupLocation? = null,
    roleActionAllowed: () -> Boolean = { true },
    modifier: Modifier = Modifier
) {
    val animate=readerMotionEnabled(LocalContext.current,state.foregroundActive)
    val panelShape = if(AppConfig.isEInkMode) RoundedCornerShape(0.dp) else RoundedCornerShape(28.dp)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier.fillMaxWidth().widthIn(max = 640.dp)
            .shadow(if (AppConfig.isEInkMode) 0.dp else 8.dp, panelShape)
            .clip(panelShape).border(1.dp, colors.panelBorder, panelShape)
            .legadoBackdropInteraction(backdrop)
            .clickable(interactionSource = interactionSource, indication = null, onClick = {})
    ) {
        LegadoBackdropLayer(Modifier.matchParentSize(), backdrop, panelShape, colors.panelStrong,
            foregrounds = listOf(colors.primaryText, colors.secondaryText),
            controlForegrounds = listOf(colors.accent),
            sourceBackgrounds = listOf(Color.Black, Color.White),
            readerOpacityPercent = readerOpacityPercent, highlightEnabled = false)
        Box {
            AnimatedContent(
                targetState = sheet,
                transitionSpec = {
                    if(!animate)(EnterTransition.None togetherWith ExitTransition.None).using(null) else
                    (fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                            slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 10 })
                        .togetherWith(
                            fadeOut(tween(120, easing = FastOutSlowInEasing)) +
                                    slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { -it / 12 }
                        )
                        .using(SizeTransform(clip = false))
                },
                label = "readAloudSheetContent"
            ) { targetSheet ->
                when (targetSheet) {
                    PlayerSheet.Chapter -> ReadAloudChapterBrowseSheet(
                        bookUrl = state.voiceBookUrl,
                        chapterCount = state.chapterCount,
                        currentIndex = state.chapterIndex,
                        currentTitle = state.chapterTitle,
                        visible = chapterSheetVisible,
                        openToken = chapterOpenToken,
                        colors = colors,
                        onOpenChapterList = onOpenChapterList,
                        onChapterSelect = onChapterSelect,
                        reserveViewport = true
                    )
                    PlayerSheet.Timer -> TimerSheet(state, colors, onTimerChange)
                    PlayerSheet.Engine -> EngineSheet(state, colors, onEngineSelect, onOpenVoiceManagement)
                    PlayerSheet.Characters -> CharactersSheet(
                        state = state,
                        colors = colors,
                        onOpenCharacters = onOpenCharacters,
                        onRetryRoleAssignment = onRetryRoleAssignment,
                        onOpenRoleDetail = onOpenRoleDetailFromSheet,
                        rolePopupReturnOwner = rolePopupReturnOwner,
                        initialLocation = rolePopupLocation,
                        roleActionAllowed = roleActionAllowed
                    )
                    PlayerSheet.None -> Unit
                }
            }
        }
    }
}

@Composable
private fun SheetActionButton(
    text: String,
    colors: PlayerColors,
    shape: Shape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .clickable(onClick = onClick),
        shape = shape,
        color = colors.panel,
        border = BorderStroke(1.dp, colors.panelBorder)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                color = colors.primaryText,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TimerSheet(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onTimerChange: (Int) -> Unit
) {
    val context = LocalContext.current
    val actionShape = context.composeActionShape()
    val times = listOf(0, 5, 10, 15, 30, 60, 90, 180)
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = context.getString(R.string.set_timer),
            color = colors.primaryText,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = if (state.timerMinute <= 0) context.getString(R.string.timer_off_state)
                else context.getString(R.string.timer_m, state.timerMinute),
            color = colors.secondaryText, fontSize = 12.sp,
            modifier = Modifier.testTag("player-timer-state")
        )
        times.chunked(4).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { minute ->
                    val selected = state.timerMinute == minute || (state.timerMinute <= 0 && minute == 0)
                    Box(
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .clip(actionShape)
                            .testTag(if (minute == 0) "player-timer-off" else "player-timer-$minute")
                            .semantics { this.selected = selected }
                            .clickable(role = Role.Button) { onTimerChange(minute) },
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = actionShape,
                            color = if (selected) colors.selectedSurface else colors.panel,
                            border = if (selected) BorderStroke(1.dp, colors.selectionOutline) else null
                        ) {
                            Box(Modifier.heightIn(min = 34.dp).padding(horizontal = 4.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (minute == 0) context.getString(R.string.timer_turn_off)
                                        else context.getString(R.string.timer_m, minute),
                                    color = if (selected) colors.selectedInk else colors.primaryText,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun engineForSpeechScope(
    engine: ReadAloudPlayerPanel.TtsEngineUi,
    bookRoute: SpeechRoute,
    globalRoute: SpeechRoute,
    scope: SpeechSelectionScope
): ReadAloudPlayerPanel.TtsEngineUi {
    val route = if (scope == SpeechSelectionScope.CURRENT_BOOK) bookRoute else globalRoute
    return engine.copy(selected = routeMatchesGroup(route, engine.group))
}

@Composable
private fun EngineSheet(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onEngineSelect: (SpeechSelectionRequest) -> Unit,
    onOpenVoiceManagement: () -> Unit
) {
    val context = LocalContext.current
    val actionShape = context.composeActionShape()
    var scope by remember(state.voiceBookUrl) { mutableStateOf(if(state.voiceBookUrl.isNullOrBlank()) SpeechSelectionScope.GLOBAL_DEFAULT else SpeechSelectionScope.CURRENT_BOOK) }
    var pickerGroupKey by remember(state.voiceBookUrl) { mutableStateOf<String?>(null) }
    var restoreConfirm by remember(state.voiceBookUrl) { mutableStateOf(false) }
    val bookUrl=state.voiceBookUrl
    val canSelect=!state.voiceSelectionBusy
    LaunchedEffect(state.ttsEngines) {
        val current=pickerGroupKey
        if(current!=null && state.ttsEngines.none{it.key==current})pickerGroupKey=null
    }
    // One bounded scroll owner: scope choices, restore action, and engines remain reachable
    // in the very short landscape sheet. No nested 92dp minimum list competing for height.
    LazyColumn(Modifier.fillMaxWidth().heightIn(max=480.dp),contentPadding=PaddingValues(16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item(key="voice-header"){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("朗读音色", color=colors.primaryText,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            TextButton(onClick=onOpenVoiceManagement){Text("声音管理")}
        }
        }
        item(key="voice-scope"){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(SpeechSelectionScope.CURRENT_BOOK to "仅本书",SpeechSelectionScope.GLOBAL_DEFAULT to "全局默认").forEach { (choice,label) ->
                val enabled=canSelect && (choice!=SpeechSelectionScope.CURRENT_BOOK || !bookUrl.isNullOrBlank())
                Surface(modifier=Modifier.weight(1f).heightIn(min=48.dp).semantics { selected=scope==choice }
                    .clickable(enabled=enabled){scope=choice},shape=actionShape,
                    color=if(scope==choice)colors.panelStrong else colors.panel,border=BorderStroke(1.dp,colors.panelBorder)){
                    Box(Modifier.padding(10.dp),contentAlignment=Alignment.Center){Text(label,color=colors.primaryText,fontWeight=if(scope==choice)FontWeight.Bold else FontWeight.Normal)}
                }
            }
        }
        }
        item(key="voice-scope-summary"){
        Text(if(state.hasBookVoiceOverride) "本书使用独立音色；更改全局不会覆盖本书" else "本书当前跟随全局默认",
            color=colors.secondaryText,fontSize=12.sp)
        }
        if(state.hasBookVoiceOverride) item(key="voice-restore"){
            TextButton(enabled=canSelect,onClick={restoreConfirm=true}) {Text("恢复跟随全局默认")}
        }
        items(state.ttsEngines,key={"engine:"+it.key}){engine->
            EngineRow(engineForSpeechScope(engine,state.speechRoute,state.globalSpeechRoute,scope),colors,actionShape){if(canSelect)pickerGroupKey=engine.key}
        }
    }
    if(restoreConfirm) AlertDialog(onDismissRequest={restoreConfirm=false},title={Text("恢复全局默认？")},
        text={Text("仅清除本书独立音色，其他书籍及角色配音不会修改。")},
        confirmButton={TextButton(onClick={restoreConfirm=false;onEngineSelect(SpeechSelectionRequest(SpeechSelectionScope.FOLLOW_GLOBAL,null,bookUrl))}){Text("恢复")}},
        dismissButton={TextButton(onClick={restoreConfirm=false}){Text("取消")}})
    pickerGroupKey?.let { key ->
        SpeechVoiceRoutePickerDialog(
            title=if(scope==SpeechSelectionScope.CURRENT_BOOK)"选择本书音色" else "选择全局默认音色",
            groups=state.ttsEngines.map{it.group},
            currentRoute=if(scope==SpeechSelectionScope.CURRENT_BOOK)state.speechRoute else state.globalSpeechRoute,
            initialGroupKey=key,selectActionLabel=if(scope==SpeechSelectionScope.CURRENT_BOOK)"应用到本书" else "设为全局默认",
            onDismiss={pickerGroupKey=null},onRouteSelected={route->
                pickerGroupKey=null
                onEngineSelect(SpeechSelectionRequest(scope,route,bookUrl))
            })
    }
}

@Composable
private fun EngineRow(
    engine: ReadAloudPlayerPanel.TtsEngineUi,
    colors: PlayerColors,
    shape: Shape,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min=48.dp)
            .semantics { selected = engine.selected }
            .clickable(onClick = onClick),
        shape = shape,
        color = if (engine.selected) colors.selectedSurface else colors.panel,
        border = BorderStroke(1.dp, if (engine.selected) colors.selectionOutline else colors.panelBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp,vertical=6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = engine.title,
                    color = if (engine.selected) colors.selectedInk else colors.primaryText,
                    fontSize = 13.sp,
                    fontWeight = if (engine.selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = engine.subtitle,
                    color = if (engine.selected) colors.selectedInk else colors.subtleText,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (engine.selected) {
                Text(
                    text = "\u5f53\u524d",
                    color = colors.selectedInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

internal data class RolePopupLocation(
    val bookUrl: String,
    val chapterIndex: Int,
    val chapterKey: String,
    val chapterUrl: String,
    val query: String,
    val firstVisibleIndex: Int,
    val firstVisibleOffset: Int,
    val scope: PlayerRoleSheetScope = PlayerRoleSheetScope.CHAPTER,
    val allQuery: String = "",
    val allFirstVisibleIndex: Int = 0,
    val allFirstVisibleOffset: Int = 0
)

/** A one-shot local UI lease, not a saved role or playback state. */
internal class RolePopupReturnOwner {
    private var pending: RolePopupLocation? = null
    val hasPending: Boolean get() = pending != null
    fun retain(location: RolePopupLocation) { pending = location }
    fun discard() { pending = null }
    fun consume(bookUrl: String?, chapterIndex: Int, chapterKey: String, chapterUrl: String, active: Boolean): RolePopupLocation? {
        val location = pending
        pending = null
        return location?.takeIf { active && it.bookUrl == bookUrl && it.chapterIndex == chapterIndex &&
            it.chapterKey == chapterKey && it.chapterUrl == chapterUrl && chapterUrl.isNotBlank() }
    }
}

/**
 * A compact chapter-first role sheet. Actual voice bindings are read-only here;
 * opening a real matched role leads to its existing, validated card/picker route.
 */
@Composable
internal fun CharactersSheet(
    state: ReadAloudPlayerPanel.PlayerUiState,
    colors: PlayerColors,
    onOpenCharacters: () -> Unit,
    onRetryRoleAssignment: () -> Unit = {},
    onOpenRoleDetail: () -> Unit = {},
    onOpenRoleCard: ((ReadAloudPlayerPanel.CharacterPreviewUi) -> Unit)? = null,
    onOpenRoleVoice: ((ReadAloudPlayerPanel.CharacterPreviewUi) -> Unit)? = null,
    rolePopupReturnOwner: RolePopupReturnOwner? = null,
    initialLocation: RolePopupLocation? = null,
    roleActionAllowed: () -> Boolean = { true }
) {
    val latestRoleActionAllowed by rememberUpdatedState(roleActionAllowed)
    val context = LocalContext.current
    val actionShape = context.composeActionShape()
    val owner = state.roleSheetOwner?.takeIf { it.isValid() && it.bookUrl == state.voiceBookUrl &&
        it.chapterIndex == state.chapterIndex && it.chapterKey == state.chapterKey }
    val chapter = state.characterChapterConfirmed
    val initial = initialLocation?.takeIf {
        it.bookUrl == state.voiceBookUrl && it.chapterIndex == state.chapterIndex &&
            it.chapterKey == state.chapterKey && (owner == null || it.chapterUrl == owner.chapterUrl)
    }
    // The library/catalog observation is scoped to the exact owner and default route,
    // not the active playback cue or newly confirmed chapter occurrence list.
    var snapshots by remember(owner, state.speechRoute, state.ttsEngines) {
        mutableStateOf<Pair<List<BookCharacter>, Map<Long, CharacterVoicePresentation>>?>(null)
    }
    var snapshotFailed by remember(owner, state.speechRoute, state.ttsEngines) { mutableStateOf(false) }
    LaunchedEffect(owner, state.speechRoute, state.ttsEngines) {
        if (owner == null) return@LaunchedEffect
        try {
            combine(appDb.bookCharacterDao.flowCharacters(owner.characterBookKey), TtsEngineMetadataStore.version,
                io.legado.app.help.readaloud.plugin.TtsPluginManager.catalogVersion) { rows, _, _ -> rows }
                .collectLatest { rows ->
                    val snapshot = withContext(Dispatchers.IO) {
                        val members = playerRoleMembership(owner, rows, false, emptyList())
                        val canonical = members.all.map { it.role }
                        canonical to localCharacterVoicePresentations(canonical, state.speechRoute)
                    }
                    snapshots = snapshot
                    snapshotFailed = false
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snapshots = null
            snapshotFailed = true
        }
    }
    val mapped = remember(owner, snapshots, chapter, state.roleSheetOccurrences) {
        val snapshot = snapshots
        if (owner == null || snapshot == null) null else {
            val members = playerRoleMembership(owner, snapshot.first, chapter, state.roleSheetOccurrences)
            fun preview(member: PlayerRoleMember): ReadAloudPlayerPanel.CharacterPreviewUi {
                val role = member.role
                return ReadAloudPlayerPanel.CharacterPreviewUi(
                    id = role.id, name = role.displayName(), role = role.roleLabel(),
                    summary = listOf(role.identity, role.skills, role.attributes, role.biography)
                        .map { it.trim() }.filter { it.isNotBlank() }.joinToString(" · ").take(80)
                        .ifBlank { "暂无角色摘要" },
                    key = "character:${role.id}",
                    voice = snapshot.second[role.id] ?: CharacterVoicePresentation("跟随默认朗读", status = "未单独绑定", attention = true),
                    segmentCount = member.count, characterBookKey = role.bookUrl, entityUuid = role.entityUuid)
            }
            members.chapter.map(::preview) to members.all.map(::preview)
        }
    }
    // Legacy injected preview is used only by existing isolated Compose fixtures, not the production model.
    val chapterRows = if (state.roleSheetOwner == null) state.characterPreview else mapped?.first.orEmpty()
    val allRows = if (state.roleSheetOwner == null) state.characterPreview else mapped?.second.orEmpty()
    var scope by remember(owner, state.chapterKey) { mutableStateOf(initial?.scope ?: PlayerRoleSheetScope.CHAPTER) }
    var chapterQuery by remember(owner, state.chapterKey) { mutableStateOf(initial?.query.orEmpty()) }
    var allQuery by remember(owner, state.chapterKey) { mutableStateOf(initial?.allQuery.orEmpty()) }
    var chapterSearch by remember(owner, state.chapterKey) { mutableStateOf(chapterQuery.isNotBlank()) }
    var allSearch by remember(owner, state.chapterKey) { mutableStateOf(allQuery.isNotBlank()) }
    val chapterSelected = scope == PlayerRoleSheetScope.CHAPTER
    val query = if (chapterSelected) chapterQuery else allQuery
    val showSearch = if (chapterSelected) chapterSearch else allSearch
    fun filtered(rows: List<ReadAloudPlayerPanel.CharacterPreviewUi>, filter: String) = rows.filter { row ->
        filter.isBlank() || listOf(row.name, row.role, row.voice.voice, row.voice.source, row.voice.status)
            .any { it.contains(filter.trim(), ignoreCase = true) }
    }
    val visibleChapter = remember(chapterRows, chapterQuery) { filtered(chapterRows, chapterQuery) }
    val visibleAll = remember(allRows, allQuery) { filtered(allRows, allQuery) }
    val visibleCharacters = if (chapterSelected) visibleChapter else visibleAll
    val chapterList = androidx.compose.runtime.key(owner, state.chapterKey) { rememberLazyListState() }
    val allList = androidx.compose.runtime.key(owner, state.chapterKey) { rememberLazyListState() }
    val roleListState = if (chapterSelected) chapterList else allList
    var chapterRestored by remember(owner, state.chapterKey) { mutableStateOf(false) }
    var allRestored by remember(owner, state.chapterKey) { mutableStateOf(false) }
    var previousChapterQuery by remember(owner, state.chapterKey) { mutableStateOf(chapterQuery) }
    var previousAllQuery by remember(owner, state.chapterKey) { mutableStateOf(allQuery) }
    // Only scroll the mounted list. LazyListState for an inactive scope has no layout
    // and scrollToItem would suspend indefinitely, potentially overwriting user scroll.
    LaunchedEffect(owner, state.chapterKey, scope, snapshots != null, query, visibleCharacters.isNotEmpty()) {
        if ((owner != null && snapshots == null) || visibleCharacters.isEmpty()) return@LaunchedEffect
        if (chapterSelected) {
            if (!chapterRestored) {
                chapterList.scrollToItem((initial?.firstVisibleIndex ?: 0).coerceIn(0, visibleChapter.lastIndex),
                    initial?.firstVisibleOffset ?: 0)
                chapterRestored = true
            } else if (previousChapterQuery != chapterQuery) chapterList.scrollToItem(0)
            previousChapterQuery = chapterQuery
        } else {
            if (!allRestored) {
                allList.scrollToItem((initial?.allFirstVisibleIndex ?: 0).coerceIn(0, visibleAll.lastIndex),
                    initial?.allFirstVisibleOffset ?: 0)
                allRestored = true
            } else if (previousAllQuery != allQuery) allList.scrollToItem(0)
            previousAllQuery = allQuery
        }
    }
    fun retainRoleLocation() {
        val bookUrl = state.voiceBookUrl ?: return
        if (state.chapterKey.isBlank()) return
        val activeChapter = ReadBook.curTextChapter?.chapter ?: return
        val chapterUrl = activeChapter.url.orEmpty()
        if (ReadBook.book?.bookUrl != bookUrl || ReadBook.durChapterIndex != state.chapterIndex ||
            activeChapter.index != state.chapterIndex || chapterUrl.isBlank() ||
            !currentRoleSheetOwnerMatches(state)) return
        rolePopupReturnOwner?.retain(RolePopupLocation(bookUrl, state.chapterIndex, state.chapterKey,
            chapterUrl, chapterQuery, chapterList.firstVisibleItemIndex, chapterList.firstVisibleItemScrollOffset,
            scope, allQuery, allList.firstVisibleItemIndex, allList.firstVisibleItemScrollOffset))
    }
    val matched = (if (chapterSelected) chapterRows else allRows).count { it.id > 0L }
    val attention = (if (chapterSelected) chapterRows else allRows).count { it.voice.needsAttention }
    Column(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp).testTag("chapter-role-sheet"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (chapterSelected) "本章角色" else "全书角色", color = colors.primaryText,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                val overview = if (chapterSelected && !chapter) "本章暂未识别"
                    else if (chapterSelected) "${matched} 位角色 · ${chapterRows.sumOf { it.segmentCount }} 个角色片段"
                    else "${matched} 位角色 · 全书角色库"
                Text(overview + if (attention > 0) " · ${attention} 项需关注" else "",
                    color = colors.secondaryText, fontSize = 11.sp, maxLines = 2)
            }
            if ((if (chapterSelected) chapterRows else allRows).isNotEmpty()) {
                TextButton(onClick = {
                    if (chapterSelected) { chapterSearch = !chapterSearch; if (!chapterSearch) chapterQuery = "" }
                    else { allSearch = !allSearch; if (!allSearch) allQuery = "" }
                },
                    modifier = Modifier.widthIn(max = 64.dp).heightIn(min = 48.dp).testTag("role-search-toggle")) {
                    Text(if (showSearch) "收起" else "搜索", color = colors.accent, fontSize = 12.sp)
                }
            }
            TextButton(onClick = onOpenCharacters,
                modifier = Modifier.heightIn(min = 48.dp).testTag("role-open-library")) {
                Text("完整角色页 >", color = colors.accent, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(PlayerRoleSheetScope.CHAPTER to "本章 ${chapterRows.size}", PlayerRoleSheetScope.ALL to "全书 ${allRows.size}").forEach { (target, label) ->
                TextButton(onClick = { scope = target },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .background(if (scope == target) colors.selectedSurface else Color.Transparent, actionShape)
                        .testTag(if (target == PlayerRoleSheetScope.CHAPTER) "role-scope-chapter" else "role-scope-all"),
                ) { Text(label, color = if (scope == target) colors.selectedInk else colors.primaryText,
                    fontWeight = if (scope == target) FontWeight.SemiBold else FontWeight.Normal) }
            }
        }
        if (showSearch) {
            OutlinedTextField(query, { if (chapterSelected) chapterQuery = it else allQuery = it },
                modifier = Modifier.fillMaxWidth().testTag("role-search"),
                singleLine = true, placeholder = { Text(if (chapterSelected) "搜索本章角色或音色" else "搜索全书角色或音色", fontSize = 12.sp) })
        }
        if (visibleCharacters.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 64.dp), contentAlignment = Alignment.Center) {
                Text(when {
                    chapterSelected && !chapter -> "本章暂未识别"
                    state.roleSheetOwner != null && owner == null -> "角色资料所属章节已变化"
                    snapshotFailed -> "角色资料读取失败，请重新打开"
                    owner != null && snapshots == null -> "正在读取角色资料…"
                    query.isNotBlank() -> "没有匹配角色"
                    chapterSelected -> "本章没有已确认的角色对白"
                    else -> "暂无角色资料"
                },
                    color = colors.secondaryText, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                state = roleListState,
                modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp, max = if (showSearch) 164.dp else 208.dp).testTag("chapter-role-list"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(visibleCharacters, key = { if (owner != null) it.entityUuid else it.key }) { character ->
                    val speaking = state.playing && !state.playbackBusy &&
                        state.playbackPhase == ReadAloudPlaybackState.PHASE_PLAYING &&
                        isSpeakingPlayerRole(owner, state.roleSpeakingReceipt, character.characterBookKey, character.id, character.entityUuid)
                    val actual = if (state.actualRouteFallback && speaking) listOf(state.actualEngineName, state.actualSpeakerName).filter { it.isNotBlank() }.joinToString(" · ")
                        else ""
                    val matchedRole = character.id > 0 && BookCharacter.validEntityUuid(character.entityUuid)
                    CharacterPreviewRow(character, colors, actionShape, actualFallback = actual,
                        speaking = speaking, canonical = owner != null,
                        onOpen = if (matchedRole) ({
                            if (latestRoleActionAllowed()) {
                                if (onOpenRoleCard != null) onOpenRoleCard(character)
                                else openPreviewCharacterCard(context, state, character,
                                    beforeLaunch = ::retainRoleLocation, onFailure = { rolePopupReturnOwner?.discard() })
                            }
                        }) else null,
                        onOpenVoice = if (matchedRole) ({
                            if (latestRoleActionAllowed()) {
                                if (onOpenRoleVoice != null) onOpenRoleVoice(character)
                                else openPreviewCharacterCard(context, state, character, openVoicePicker = true,
                                    beforeLaunch = ::retainRoleLocation, onFailure = { rolePopupReturnOwner?.discard() })
                            }
                        }) else null)
                }
            }
        }
        if (state.multiRoleEnabled) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpenRoleDetail, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .testTag("role-assignment-detail")) {
                    Text("分配明细", color = colors.primaryText, fontSize = 12.sp, maxLines = 2)
                }
                TextButton(
                    onClick = onRetryRoleAssignment,
                    enabled = !state.roleStatusRunning,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("role-reidentify")
                ) {
                    if (state.roleStatusRunning) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = colors.accent)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(if (state.roleStatusRunning) "识别中…" else "重新识别本章",
                        fontSize = 12.sp, color = if (state.roleStatusRunning) colors.subtleText else colors.accent,
                        maxLines = 2)
                }
            }
            Text("重新识别正文发言人，不重置角色音色绑定", color = colors.secondaryText,
                fontSize = 11.sp, maxLines = 2)
        }
    }
}

/** Recheck the exact chapter owner before retaining or launching from a role sheet.
 * Same index is insufficient when the chapter content/URL has been replaced. */
private fun currentRoleSheetOwnerMatches(state: ReadAloudPlayerPanel.PlayerUiState): Boolean {
    val owner = state.roleSheetOwner ?: return true
    val book = ReadBook.book ?: return false
    val chapter = ReadBook.curTextChapter?.chapter ?: return false
    return owner.isValid() && owner.bookUrl == book.bookUrl && owner.bookUrl == state.voiceBookUrl &&
        owner.characterBookKey == book.characterBookKey() && owner.chapterIndex == state.chapterIndex &&
        owner.chapterIndex == ReadBook.durChapterIndex && owner.chapterIndex == chapter.index &&
        owner.chapterUrl == chapter.url.orEmpty() && owner.chapterKey == state.chapterKey
}

private fun openPreviewCharacterCard(
    context: Context,
    state: ReadAloudPlayerPanel.PlayerUiState,
    row: ReadAloudPlayerPanel.CharacterPreviewUi,
    openVoicePicker: Boolean = false,
    beforeLaunch: () -> Unit,
    onFailure: () -> Unit
) {
    val book = ReadBook.book
    val valid = book != null && book.bookUrl == state.voiceBookUrl &&
        ReadBook.durChapterIndex == state.chapterIndex &&
        book.characterBookKey() == row.characterBookKey && BookCharacter.validEntityUuid(row.entityUuid) &&
        currentRoleSheetOwnerMatches(state) &&
        (state.roleSheetOwner == null || state.roleSheetOwner.characterBookKey == row.characterBookKey) &&
        runCatching { appDb.bookCharacterDao.getCharacter(row.id)?.let {
            it.bookUrl == row.characterBookKey && it.entityUuid == row.entityUuid
        } == true }.getOrDefault(false)
    if (!valid || book == null || !currentRoleSheetOwnerMatches(state)) {
        context.toastOnUi("角色资料已变化，请打开完整角色页")
        return
    }
    beforeLaunch()
    runCatching {
        context.startActivity<BookCharacterCardActivity> {
            putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, book.bookUrl)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, row.characterBookKey)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, row.id)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID, row.entityUuid)
            if (openVoicePicker) putExtra(BookCharacterCardActivity.EXTRA_OPEN_VOICE_PICKER, true)
        }
    }.onFailure {
        onFailure()
        context.toastOnUi("无法打开角色资料，请重试")
    }
}

@Composable
private fun CharacterPreviewRow(
    character: ReadAloudPlayerPanel.CharacterPreviewUi,
    colors: PlayerColors,
    shape: Shape,
    actualFallback: String,
    speaking: Boolean,
    canonical: Boolean,
    onOpen: (() -> Unit)?,
    onOpenVoice: (() -> Unit)?
) {
    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("chapter-role:${character.key}")
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier),
        shape = shape,
        color = colors.panel.copy(alpha = 0.66f)
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).background(colors.selectedSurface, CircleShape),
                contentAlignment = Alignment.Center) {
                Text(character.name.take(1).ifBlank { "?" }, color = colors.selectedInk,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(character.name, color = colors.primaryText, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(character.role, character.segmentCount.takeIf { it > 0 }?.let { "$it 段" }.orEmpty())
                    .filter { it.isNotBlank() }.joinToString(" · "),
                    color = colors.secondaryText, fontSize = 11.sp, maxLines = 2)
                Text(listOf(character.voice.voice, character.voice.source).filter { it.isNotBlank() }.joinToString(" · "),
                    color = colors.primaryText, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(character.voice.status, (if (canonical) "全书同音色" else if (character.segmentCount > 0) "本章同音色" else "预览同音色").takeIf { character.voice.shared }.orEmpty())
                    .filter { it.isNotBlank() }.joinToString(" · "),
                    color = if (character.voice.needsAttention) colors.accent else colors.secondaryText,
                    fontSize = 11.sp, maxLines = 2)
                if (speaking) Text("正在朗读", color = colors.accent, fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("chapter-role-speaking:${character.key}"))
                if (actualFallback.isNotBlank()) {
                    Text("当前回退：$actualFallback", color = colors.accent, fontSize = 11.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onOpenVoice != null) {
                TextButton(onClick = onOpenVoice,
                    modifier = Modifier.widthIn(min = 58.dp, max = 80.dp).heightIn(min = 48.dp)
                        .testTag("chapter-role-voice:${character.key}"),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp)) {
                    Text("选择/试听", color = colors.accent, fontSize = 11.sp, maxLines = 2)
                }
            }
        }
    }
}
