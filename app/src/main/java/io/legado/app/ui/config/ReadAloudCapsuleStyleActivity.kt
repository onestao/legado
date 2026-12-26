package io.legado.app.ui.config

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.ui.book.read.ReadAloudAppWideCapsuleController
import io.legado.app.ui.book.read.ReadAloudCapsuleLogic
import io.legado.app.ui.book.read.ReadAloudCapsulePrimaryTone
import io.legado.app.ui.book.read.ReadAloudCapsuleStyle
import io.legado.app.ui.book.read.ReadAloudFloatingCapsuleCard
import io.legado.app.ui.book.read.ReadAloudQuickControlPopover
import io.legado.app.ui.book.read.canUseLiquidGlass
import io.legado.app.ui.book.read.rememberCapsulePalette
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.toastOnUi

private data class PreviewBgPreset(
    val id: String,
    val label: String,
    val colorArgb: Int
)

private val PREVIEW_BG_PRESETS = listOf(
    PreviewBgPreset("warm", "暖纸", 0xFFF4EDE0.toInt()),
    PreviewBgPreset("day", "日间", 0xFFF8F9FB.toInt()),
    PreviewBgPreset("green", "护眼绿", 0xFFE6EFE7.toInt()),
    PreviewBgPreset("night", "夜间", 0xFF14171D.toInt())
)

class ReadAloudCapsuleStyleActivity : BaseActivity<ViewBinding>() {
    // Quiet page exits are owned by Android; window/modal and selection callbacks
    // keep their existing ownership. Legacy navigation keeps BaseActivity fallback.
    override val usePlatformRootBack get() = !AppConfig.isEInkMode

    private lateinit var rootComposeView: ComposeView

    override val binding: ViewBinding by lazy {
        rootComposeView = ComposeView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        object : ViewBinding {
            override fun getRoot(): View = rootComposeView
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        var selectedStyle by mutableStateOf(ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle))
        var selectedTone by mutableStateOf(
            ReadAloudCapsulePrimaryTone.fromPref(AppConfig.readAloudCapsulePrimaryTone)
        )
        var autoExpandPlayer by mutableStateOf(AppConfig.readAloudAutoExpandPlayer)
        var autoFoldCapsule by mutableStateOf(AppConfig.readAloudCapsuleAutoFold)
        var globalInAppCapsule by mutableStateOf(AppConfig.readAloudCapsuleGlobalInApp)
        var selectedBg by mutableStateOf(
            if (AppConfig.isNightTheme) PREVIEW_BG_PRESETS.last() else PREVIEW_BG_PRESETS.first()
        )

        rootComposeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    ReadAloudCapsuleStyleScreen(
                        selectedStyle = selectedStyle,
                        selectedTone = selectedTone,
                        autoExpandPlayer = autoExpandPlayer,
                        autoFoldCapsule = autoFoldCapsule,
                        globalInAppCapsule = globalInAppCapsule,
                        selectedBg = selectedBg,
                        onBack = { finish() },
                        onSelectBg = { selectedBg = it },
                        onSelectStyle = { style ->
                            selectedStyle = style
                            AppConfig.readAloudCapsuleStyle = style.prefValue
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                        },
                        onSelectTone = { tone ->
                            selectedTone = tone
                            AppConfig.readAloudCapsulePrimaryTone = tone.prefValue
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                        },
                        onAutoExpandChange = { enabled ->
                            autoExpandPlayer = enabled
                            AppConfig.readAloudAutoExpandPlayer = enabled
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                        },
                        onAutoFoldChange = { enabled ->
                            autoFoldCapsule = enabled
                            AppConfig.readAloudCapsuleAutoFold = enabled
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                        },
                        onGlobalInAppChange = { enabled ->
                            globalInAppCapsule = enabled
                            AppConfig.readAloudCapsuleGlobalInApp = enabled
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                            ReadAloudAppWideCapsuleController.requestSync()
                        },
                        onResetPosition = {
                            AppConfig.readAloudInReaderSide = ReadAloudCapsuleLogic.DEFAULT_SIDE
                            AppConfig.readAloudInReaderYPercent = ReadAloudCapsuleLogic.DEFAULT_Y_PERCENT
                            ReadAloudConfigChangeNotifier.notifyCapsule()
                            toastOnUi(R.string.read_aloud_capsule_reset_done)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadAloudCapsuleStyleScreen(
    selectedStyle: ReadAloudCapsuleStyle,
    selectedTone: ReadAloudCapsulePrimaryTone,
    autoExpandPlayer: Boolean,
    autoFoldCapsule: Boolean,
    globalInAppCapsule: Boolean,
    selectedBg: PreviewBgPreset,
    onBack: () -> Unit,
    onSelectBg: (PreviewBgPreset) -> Unit,
    onSelectStyle: (ReadAloudCapsuleStyle) -> Unit,
    onSelectTone: (ReadAloudCapsulePrimaryTone) -> Unit,
    onAutoExpandChange: (Boolean) -> Unit,
    onAutoFoldChange: (Boolean) -> Unit,
    onGlobalInAppChange: (Boolean) -> Unit,
    onResetPosition: () -> Unit
) {
    val settingPalette = rememberAppSettingPalette()
    val cardBg = Color(settingPalette.row)
    val cardBorder = settingPalette.border?.let(::Color) ?: settingPalette.divider
    var minimalPlaying by remember { mutableStateOf(true) }
    var quickPlaying by remember { mutableStateOf(true) }
    var quickPopoverOpen by remember { mutableStateOf(true) }
    var previewRate by remember { mutableIntStateOf(AppConfig.ttsSpeechRatePercent) }
    var previewTimer by remember { mutableIntStateOf(15) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(settingPalette.page)
            .navigationBarsPadding()
    ) {
        // Top bar matching ConfigTopBar styling
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.back),
                    tint = settingPalette.primaryText
                )
            }
            Text(
                text = stringResource(R.string.read_aloud_capsule_manage),
                color = settingPalette.primaryText,
                fontFamily = settingPalette.titleFontFamily,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(16.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Preview background dot switcher
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "预览阅读背景",
                            color = settingPalette.primaryText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "当前：${selectedBg.label}",
                            color = settingPalette.secondaryText,
                            fontSize = 12.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PREVIEW_BG_PRESETS.forEach { preset ->
                            val active = preset.id == selectedBg.id
                            val dotColor = Color(preset.colorArgb)
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = if (active) 2.dp else 1.dp,
                                        color = if (active) settingPalette.accent else cardBorder,
                                        shape = CircleShape
                                    )
                                    .padding(if (active) 3.dp else 0.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                                    .clickable(role = Role.RadioButton) { onSelectBg(preset) }
                            )
                        }
                    }
                }
            }

            // Dual live interactive preview cards
            CapsulePreviewCard(
                title = stringResource(R.string.read_aloud_capsule_style_minimal),
                badge = "140 × 50 dp",
                description = "封面 · 播/停 · 停止，精巧不遮正文",
                selected = selectedStyle == ReadAloudCapsuleStyle.A_MINIMAL_3,
                bgColorArgb = selectedBg.colorArgb,
                primaryTone = selectedTone,
                previewHeight = 112.dp,
                settingAccent = settingPalette.accent,
                settingOnAccent = settingPalette.onAccent,
                settingCardBg = cardBg,
                settingBorder = cardBorder,
                settingPrimaryText = settingPalette.primaryText,
                settingSecondaryText = settingPalette.secondaryText,
                onSelect = { onSelectStyle(ReadAloudCapsuleStyle.A_MINIMAL_3) }
            ) { capsulePalette, sampleSource ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    ReadAloudFloatingCapsuleCard(
                        style = ReadAloudCapsuleStyle.A_MINIMAL_3,
                        palette = capsulePalette,
                        playing = minimalPlaying,
                        playbackBusy = false,
                        quickControlExpanded = false,
                        previewCover = true,
                        glassSampleSource = sampleSource,
                        positionKey = selectedBg.colorArgb xor selectedTone.ordinal,
                        onExpand = { minimalPlaying = !minimalPlaying },
                        onPlayPause = { minimalPlaying = !minimalPlaying },
                        onStop = { minimalPlaying = false },
                        onToggleQuickControl = {},
                        modifier = Modifier.padding(2.dp)
                    )
                }
            }

            CapsulePreviewCard(
                title = stringResource(R.string.read_aloud_capsule_style_quick),
                badge = "182 × 50 dp · 默认",
                description = "封面 · 播/停 · 停止 · 快控气泡，点击按钮可实时体验交互",
                selected = selectedStyle == ReadAloudCapsuleStyle.B1_COMPACT_4,
                bgColorArgb = selectedBg.colorArgb,
                primaryTone = selectedTone,
                previewHeight = 196.dp,
                settingAccent = settingPalette.accent,
                settingOnAccent = settingPalette.onAccent,
                settingCardBg = cardBg,
                settingBorder = cardBorder,
                settingPrimaryText = settingPalette.primaryText,
                settingSecondaryText = settingPalette.secondaryText,
                onSelect = { onSelectStyle(ReadAloudCapsuleStyle.B1_COMPACT_4) }
            ) { capsulePalette, sampleSource ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AnimatedVisibility(
                            visible = quickPopoverOpen,
                            enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                                scaleIn(
                                    initialScale = 0.90f,
                                    transformOrigin = TransformOrigin(0.85f, 1f),
                                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f)
                                ),
                            exit = fadeOut(tween(120)) +
                                scaleOut(
                                    targetScale = 0.92f,
                                    transformOrigin = TransformOrigin(0.85f, 1f),
                                    animationSpec = tween(120)
                                )
                        ) {
                            ReadAloudQuickControlPopover(
                                palette = capsulePalette,
                                speechRate = previewRate,
                                followSystemSpeechRate = false,
                                timerMinute = previewTimer,
                                glassSampleSource = sampleSource,
                                positionKey = selectedBg.colorArgb xor selectedTone.ordinal xor previewTimer,
                                onPrevParagraph = {},
                                onNextParagraph = {},
                                onOpenSettings = {},
                                onStepSpeechRate = { delta ->
                                    previewRate = ReadAloudCapsuleLogic.stepSpeechRate(previewRate, delta)
                                },
                                onCycleTimer = {
                                    previewTimer = ReadAloudCapsuleLogic.nextTimerMinute(previewTimer)
                                }
                            )
                        }
                        ReadAloudFloatingCapsuleCard(
                            style = ReadAloudCapsuleStyle.B1_COMPACT_4,
                            palette = capsulePalette,
                            playing = quickPlaying,
                            playbackBusy = false,
                            quickControlExpanded = quickPopoverOpen,
                            previewCover = true,
                            glassSampleSource = sampleSource,
                            positionKey = selectedBg.colorArgb xor selectedTone.ordinal xor if (quickPopoverOpen) 7 else 0,
                            onExpand = { quickPlaying = !quickPlaying },
                            onPlayPause = { quickPlaying = !quickPlaying },
                            onStop = {
                                quickPlaying = false
                                quickPopoverOpen = false
                            },
                            onToggleQuickControl = { quickPopoverOpen = !quickPopoverOpen }
                        )
                    }
                }
            }

            // Options section
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorder)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "主控按钮色阶",
                            color = settingPalette.primaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(settingPalette.page.copy(alpha = 0.72f))
                                .border(1.dp, cardBorder, RoundedCornerShape(12.dp))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ReadAloudCapsulePrimaryTone.entries.forEach { tone ->
                                val active = tone == selectedTone
                                val bg by animateColorAsState(
                                    targetValue = if (active) settingPalette.accent else Color.Transparent,
                                    animationSpec = tween(180),
                                    label = "toneTabBg"
                                )
                                val fg = if (active) settingPalette.onAccent else settingPalette.primaryText
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(bg)
                                        .clickable(role = Role.RadioButton) { onSelectTone(tone) }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (tone == ReadAloudCapsulePrimaryTone.SOFT) {
                                            "${tone.label}（推荐）"
                                        } else {
                                            tone.label
                                        },
                                        color = fg,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Text(
                            text = selectedTone.description,
                            color = settingPalette.secondaryText,
                            fontSize = 12.sp
                        )
                    }

                    HorizontalDivider(
                        color = settingPalette.divider,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAutoExpandChange(!autoExpandPlayer) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "点击朗读自动进入全屏播放页",
                                color = settingPalette.primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "关闭时点击朗读停留在文字界面并通过悬浮小窗控制",
                                color = settingPalette.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = autoExpandPlayer,
                            onCheckedChange = onAutoExpandChange,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = settingPalette.accent,
                                checkedThumbColor = settingPalette.onAccent
                            )
                        )
                    }

                    HorizontalDivider(
                        color = settingPalette.divider,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAutoFoldChange(!autoFoldCapsule) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "贴边自动折叠为小气泡",
                                color = settingPalette.primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "开启后静止 3.5 秒自动收起为贴边气泡，也可轻推屏幕边缘手动折叠",
                                color = settingPalette.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = autoFoldCapsule,
                            onCheckedChange = onAutoFoldChange,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = settingPalette.accent,
                                checkedThumbColor = settingPalette.onAccent
                            )
                        )
                    }

                    HorizontalDivider(
                        color = settingPalette.divider,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onGlobalInAppChange(!globalInAppCapsule) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "全应用界面显示悬浮小窗",
                                color = settingPalette.primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "开启后在书架、发现、搜索、设置等页面也保留悬浮气泡，随时暂停或返回朗读",
                                color = settingPalette.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = globalInAppCapsule,
                            onCheckedChange = onGlobalInAppChange,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = settingPalette.accent,
                                checkedThumbColor = settingPalette.onAccent
                            )
                        )
                    }

                    HorizontalDivider(
                        color = settingPalette.divider,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClick = onResetPosition)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "重置小窗位置",
                                color = settingPalette.primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "恢复到阅读页默认右下角吸边位置",
                                color = settingPalette.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            text = "重置",
                            color = settingPalette.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CapsulePreviewCard(
    title: String,
    badge: String,
    description: String,
    selected: Boolean,
    bgColorArgb: Int,
    primaryTone: ReadAloudCapsulePrimaryTone,
    previewHeight: androidx.compose.ui.unit.Dp,
    settingAccent: Color,
    settingOnAccent: Color,
    settingCardBg: Color,
    settingBorder: Color,
    settingPrimaryText: Color,
    settingSecondaryText: Color,
    onSelect: () -> Unit,
    previewContent: @Composable (io.legado.app.ui.book.read.ReadAloudCapsulePalette, ViewGroup?) -> Unit
) {
    var sampleSource by remember { mutableStateOf<ViewGroup?>(null) }
    val glassActive = canUseLiquidGlass(
        eInk = AppConfig.isEInkMode,
        isEpubMode = false,
        glassSampleSource = sampleSource,
        effectMode = AppConfig.bottomBarEffectMode
    )
    val capsulePalette = rememberCapsulePalette(
        readerBgArgb = bgColorArgb,
        primaryTone = primaryTone,
        glassActive = glassActive
    )
    val cardBorderColor by animateColorAsState(
        targetValue = if (selected) settingAccent else settingBorder,
        animationSpec = tween(180),
        label = "previewCardBorder"
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = settingCardBg,
        border = BorderStroke(if (selected) 2.dp else 1.dp, cardBorderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 14.dp, top = 13.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = title,
                            color = settingPrimaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = settingAccent.copy(alpha = if (selected) 0.14f else 0.08f)
                        ) {
                            Text(
                                text = badge,
                                color = settingAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = description,
                        color = settingSecondaryText,
                        fontSize = 12.sp
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (selected) settingAccent else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color = if (selected) settingAccent else settingBorder,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = "已选中",
                            tint = settingOnAccent,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .height(previewHeight)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, settingBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            ) {
                SimulatedReaderGlassCanvas(
                    bgArgb = bgColorArgb,
                    accentArgb = ColorUtils.adjustAlpha(
                        android.graphics.Color.argb(
                            255,
                            (settingAccent.red * 255).toInt(),
                            (settingAccent.green * 255).toInt(),
                            (settingAccent.blue * 255).toInt()
                        ),
                        if (ColorUtils.isColorLight(bgColorArgb)) 0.20f else 0.30f
                    ),
                    onSampleSourceReady = { sampleSource = it },
                    modifier = Modifier.fillMaxSize()
                )
                previewContent(capsulePalette, sampleSource)
            }
        }
    }
}

private data class PreviewTextHolder(
    val line1: TextView,
    val line2: TextView,
    val line3: TextView
)

@Composable
private fun SimulatedReaderGlassCanvas(
    bgArgb: Int,
    accentArgb: Int,
    onSampleSourceReady: (ViewGroup?) -> Unit,
    modifier: Modifier = Modifier
) {
    val isLight = ColorUtils.isColorLight(bgArgb)
    val bodyArgb = if (isLight) 0xFF2B2823.toInt() else 0xFFD5DAE3.toInt()
    val mutedArgb = ColorUtils.adjustAlpha(bodyArgb, 0.66f)
    val strongArgb = ColorUtils.adjustAlpha(bodyArgb, 0.90f)

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val container = FrameLayout(ctx)
            val pad = 12.dpToPx()
            val column = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
            }
            val line1 = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(4f.dpToPx(), 1f)
                text = "夜风穿过竹林，远处的灯火在雾气里轻轻摇曳，长街石阶映着一层温润微光。"
            }
            val line2 = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(4f.dpToPx(), 1f)
                setPadding(0, 6.dpToPx(), 0, 0)
            }
            val line3 = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(4f.dpToPx(), 1f)
                setPadding(0, 6.dpToPx(), 0, 0)
                text = "檐下的水珠顺着瓦沟滑落，一滴接一滴敲在青苔上，像是替这场久别重逢计着拍子。"
            }
            column.addView(line1)
            column.addView(line2)
            column.addView(line3)
            container.addView(
                column,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            container.tag = PreviewTextHolder(line1, line2, line3)
            onSampleSourceReady(container)
            container
        },
        update = { container ->
            container.setBackgroundColor(bgArgb)
            val holder = container.tag as? PreviewTextHolder ?: return@AndroidView
            holder.line1.setTextColor(mutedArgb)
            val highlighted = "他合上书页，听见窗外细雨敲打青瓦的声音，"
            val full = highlighted + "忽然觉得这一段旅程远比想象中更加悠长。"
            holder.line2.text = SpannableStringBuilder(full).apply {
                setSpan(
                    BackgroundColorSpan(accentArgb),
                    0,
                    highlighted.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            holder.line2.setTextColor(strongArgb)
            holder.line3.setTextColor(mutedArgb)
            container.invalidate()
        },
        onRelease = {
            onSampleSourceReady(null)
        }
    )
}
