package io.legado.app.ui.main

import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.compose.AndroidFragment
import androidx.fragment.compose.rememberFragmentState
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigationevent.NavigationEventTransitionState.InProgress
import androidx.navigationevent.compose.NavigationBackHandler
import kotlin.math.abs
import kotlin.math.roundToInt
import io.legado.app.R
import io.legado.app.ui.about.AboutFragment
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.utils.openUrl
import io.legado.app.utils.share

internal enum class MainHomeChildRoute : NavKey { HOME, ABOUT }

/** One HOME selection and the existing real Nav3 child back stack. The
 * physical pager and child display consume the same route lifetime. */
internal class MainHomeNavigationState(fallbackRouteId: Int) {
    val selection = MainHomeRouteSelection(fallbackRouteId)
    val stack = mutableStateListOf(MainHomeChildRoute.HOME)
}

/**
 * Actual HOME owns the original live native root, never an empty NavEntry.
 * ABOUT is a same-window full-screen overlay over that retained HOME scene.
 * Nav3 1.2.0's overlay calculation keeps the same base Scene and lifecycle;
 * actual system predictive progress comes from its one NavigationBackHandler.
 */
internal class MainHomeChildNavigation(
    context: Context,
    private val navigation: MainHomeNavigationState,
    private val home: View,
    private val motionEnabled: () -> Boolean,
    private val onBlockedChanged: (Boolean) -> Unit
) : FrameLayout(context) {
    private val stack get() = navigation.stack
    private var aboutEpoch by mutableLongStateOf(0L)
    private var aboutMounted = false
    var isBlocking: Boolean = false
        private set
    val isAboutOpen: Boolean get() = stack.lastOrNull() == MainHomeChildRoute.ABOUT
    internal var actualHomeMounts = 0
        private set
    internal var actualHomeDisposals = 0
        private set

    private val originalAccessibility = home.importantForAccessibility
    private val homeHost = object : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
            if (isBlocking) false else super.dispatchTouchEvent(ev)
    }

    init {
        id = R.id.main_home_child_navigation
        check(home.parent == null) { "The original HOME root must be adopted before mounting its pager" }
        homeHost.addView(home, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ComposeView(context).apply {
            id = R.id.main_home_child_compose
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { Display() } }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun openAbout() {
        if (isBlocking || isAboutOpen) return
        setBlocked(true)
        aboutEpoch++
        stack.add(MainHomeChildRoute.ABOUT)
    }

    fun closeAbout() {
        if (!isAboutOpen) return
        stack.removeAt(stack.lastIndex)
        // The actual overlay's onRemove retains its entry for the remaining
        // animation. A fast pre-mount Back has no actual overlay to dispose.
        if (!aboutMounted) setBlocked(false)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        super.dispatchTouchEvent(ev) || isBlocking

    private fun setBlocked(blocked: Boolean) {
        if (isBlocking == blocked) return
        isBlocking = blocked
        home.importantForAccessibility = if (blocked) {
            IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else originalAccessibility
        homeHost.descendantFocusability = if (blocked) ViewGroup.FOCUS_BLOCK_DESCENDANTS
            else ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (blocked) home.findFocus()?.clearFocus()
        onBlockedChanged(blocked)
    }

    @Composable
    private fun Display() {
        val enabled = motionEnabled()
        val open = isAboutOpen
        val epoch = aboutEpoch
        val motion = remember(epoch) { HomeAboutOverlayMotion(enabled) }
        val entries = rememberDecoratedNavEntries(
            stack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<MainHomeChildRoute>()),
            entryProvider = { route ->
                NavEntry(route, contentKey = route.name) {
                    when (route) {
                        MainHomeChildRoute.HOME -> {
                            DisposableEffect(homeHost) {
                                actualHomeMounts++
                                onDispose { actualHomeDisposals++ }
                            }
                            AndroidView(factory = {
                                check(homeHost.parent == null) { "HOME has two actual renderers" }
                                homeHost
                            }, modifier = Modifier.fillMaxSize())
                        }
                        MainHomeChildRoute.ABOUT -> {
                            DisposableEffect(Unit) {
                                aboutMounted = true
                                setBlocked(true)
                                onDispose {
                                    aboutMounted = false
                                    post {
                                        if (isAttachedToWindow && !isAboutOpen && !aboutMounted) setBlocked(false)
                                    }
                                }
                            }
                            AboutDestination(onBack = ::closeAbout)
                        }
                    }
                }
            }
        )
        val strategy = remember(epoch, motion) { HomeAboutOverlayStrategy(epoch, motion) }
        val scenes = rememberSceneState(entries,
            sceneStrategies = listOf(strategy, SinglePaneSceneStrategy()),
            onBack = ::closeAbout)
        val eventState = rememberNavigationEventState(scenes)
        val gesture = eventState.transitionState
        val inProgress = gesture is InProgress
        SideEffect {
            motion.enabled = enabled
            if (open && gesture is InProgress) motion.predictive(gesture.latestEvent.progress)
        }
        LaunchedEffect(open, inProgress, enabled, motion) {
            if (open && !inProgress) motion.settleOpen()
        }
        // Exactly one Nav3 system handler, using the actual navigation event
        // state. The base HOME Scene is stable; only the real ABOUT overlay
        // translates. Cancel settles the same overlay without popping HOME.
        NavigationBackHandler(state = eventState, isBackEnabled = open,
            onBackCompleted = ::closeAbout)
        Box(Modifier.fillMaxSize().clipToBounds()) {
            NavDisplay(sceneState = scenes, navigationEventState = eventState,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                predictivePopTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None })
        }
    }
}

/** Actual overlay motion follows Nav3's live system event, not a fake gesture. */
private class HomeAboutOverlayMotion(var enabled: Boolean) {
    var fraction by mutableFloatStateOf(if (enabled) 1f else 0f)
        private set
    private var animationEpoch = 0L
    private var predictiveActive = false
    private var exiting = false

    fun predictive(progress: Float) {
        if (exiting) return
        if (!predictiveActive) animationEpoch++
        predictiveActive = true
        fraction = if (enabled) progress.coerceIn(0f, 1f) else 0f
    }

    suspend fun settleOpen() {
        if (exiting) return
        predictiveActive = false
        animateFraction(0f)
    }

    suspend fun exit() {
        exiting = true
        predictiveActive = false
        animateFraction(1f)
    }

    private suspend fun animateFraction(target: Float) {
        val epoch = ++animationEpoch
        if (!enabled) {
            fraction = target
            return
        }
        val initial = fraction
        if (initial == target) return
        animate(initialValue = initial, targetValue = target,
            animationSpec = tween((220f * abs(target - initial)).roundToInt().coerceAtLeast(1))) { value, _ ->
            if (animationEpoch == epoch) fraction = value
        }
    }
}

private class HomeAboutOverlayStrategy(
    private val epoch: Long,
    private val motion: HomeAboutOverlayMotion
) : SceneStrategy<MainHomeChildRoute> {
    override fun SceneStrategyScope<MainHomeChildRoute>.calculateScene(
        entries: List<NavEntry<MainHomeChildRoute>>
    ): Scene<MainHomeChildRoute>? {
        val entry = entries.lastOrNull() ?: return null
        if (entry.contentKey != MainHomeChildRoute.ABOUT.name || entries.size != 2) return null
        val underneath = entries.dropLast(1)
        return HomeAboutOverlayScene(epoch, entry, underneath, motion)
    }
}

private data class HomeAboutOverlayScene(
    override val key: Any,
    val entry: NavEntry<MainHomeChildRoute>,
    override val previousEntries: List<NavEntry<MainHomeChildRoute>>,
    val motion: HomeAboutOverlayMotion
) : OverlayScene<MainHomeChildRoute> {
    override val entries = listOf(entry)
    override val overlaidEntries = previousEntries
    // NavDisplay 1.2.0 emits its OverlayScene content after the retained
    // AnimatedContent. The explicit parent Box above places this full-screen
    // same-window child above HOME; no second dialog/window Back dispatcher.
    override val content: @Composable () -> Unit = {
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationX = direction * size.width * motion.fraction
        }) { entry.Content() }
    }

    override suspend fun onRemove() {
        motion.exit()
    }
}

@Composable
private fun AboutDestination(onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = rememberAppManagementPalette()
    val summary = stringResource(R.string.about_description_sigma)
    val accountName = stringResource(R.string.legado_gzh)
    val annotated = buildAnnotatedString {
        append(summary)
        val start = summary.indexOf(accountName)
        if (start >= 0 && accountName.isNotEmpty()) {
            addStyle(SpanStyle(color = palette.settings.accent), start, start + accountName.length)
        }
    }
    Column(
        Modifier.fillMaxSize()
            .background(palette.settings.page.copy(alpha = 1f))
            .statusBarsPadding().navigationBarsPadding()
            .semantics { testTag = "main-about-route" }
    ) {
        AppChromeTopBar(
            title = stringResource(R.string.about),
            color = palette.settings.page.copy(alpha = 1f),
            contentColor = palette.settings.primaryText,
            palette = palette,
            onBack = onBack
        ) {
            AppChromeIconAction(R.drawable.ic_share, stringResource(R.string.share),
                palette.settings.primaryText, onClick = {
                    context.share(context.getString(R.string.app_share_description_sigma))
                })
            AppChromeIconAction(R.drawable.ic_scoring, stringResource(R.string.scoring),
                palette.settings.primaryText, onClick = {
                    context.openUrl("market://details?id=${context.packageName}")
                })
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            .background(Color(palette.settings.row), MaterialTheme.shapes.medium)
            .padding(16.dp)) {
            Text(stringResource(R.string.app_name_sigma),
                style = MaterialTheme.typography.titleLarge,
                color = palette.settings.primaryText,
                modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(annotated, style = MaterialTheme.typography.bodyMedium,
                color = palette.settings.primaryText)
        }
        // Keep the exact production AboutFragment: updates, contributors,
        // privacy, local diagnostic actions and their DialogFragment owners.
        AndroidFragment<AboutFragment>(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            fragmentState = rememberFragmentState(),
            arguments = remember { Bundle().apply { putBoolean("embedded_main_route", true) } }
        )
    }
}
