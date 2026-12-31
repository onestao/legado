package io.legado.app.ui.main

import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import androidx.fragment.compose.AndroidFragment
import androidx.fragment.compose.rememberFragmentState
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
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
 * First real home child destination on the common Nav3 stack. HOME is the live,
 * existing home underneath this transparent host, not another copy or snapshot.
 * Replacing the legacy tab entry producer in a later slice does not change this
 * navigation contract. Only one AboutFragment is created through AndroidFragment.
 */
internal class MainHomeChildNavigation(
    context: Context,
    private val navigation: MainHomeNavigationState,
    private val motionEnabled: () -> Boolean,
    private val onBlockedChanged: (Boolean) -> Unit
) : FrameLayout(context) {
    private val stack get() = navigation.stack
    private val oldAccessibility = linkedMapOf<View, Int>()
    private var aboutMounted = false
    var isBlocking: Boolean = false
        private set
    val isAboutOpen: Boolean get() = stack.lastOrNull() == MainHomeChildRoute.ABOUT

    init {
        id = R.id.main_home_child_navigation
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Keep this route above native chrome and the floating controls, while
        // leaving the real parent rendered for predictive return.
        elevation = 100f * resources.displayMetrics.density
        addView(ComposeView(context).apply {
            id = R.id.main_home_child_compose
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { Display() } }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun openAbout() {
        if (isBlocking || isAboutOpen) return
        setBlocked(true)
        stack.add(MainHomeChildRoute.ABOUT)
    }

    fun closeAbout() {
        if (!isAboutOpen) return
        stack.removeAt(stack.lastIndex)
        // A fast Back before the first composition has nothing to dispose.
        // In ordinary/predictive exit the child releases only after Nav3 has
        // disposed its actual visible entry, keeping the parent input protected.
        if (!aboutMounted) setBlocked(false)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!isBlocking) return false
        return super.dispatchTouchEvent(ev) || isBlocking
    }

    private fun setBlocked(blocked: Boolean) {
        if (isBlocking == blocked) return
        isBlocking = blocked
        importantForAccessibility = if (blocked) {
            IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val root = parent as? ViewGroup
        if (blocked && root != null) {
            for (index in 0 until root.childCount) {
                val sibling = root.getChildAt(index)
                if (sibling === this) continue
                oldAccessibility[sibling] = sibling.importantForAccessibility
                sibling.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        } else {
            oldAccessibility.forEach { (sibling, value) ->
                sibling.importantForAccessibility = value
            }
            oldAccessibility.clear()
        }
        onBlockedChanged(blocked)
    }

    @Composable
    private fun Display() {
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        val motion = motionEnabled()
        NavDisplay(
            modifier = Modifier.fillMaxSize(),
            backStack = stack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<MainHomeChildRoute>()),
            transitionSpec = {
                if (motion) slideInHorizontally(tween(220)) { direction * it } togetherWith ExitTransition.None
                else EnterTransition.None togetherWith ExitTransition.None
            },
            popTransitionSpec = {
                if (motion) EnterTransition.None togetherWith slideOutHorizontally(tween(220)) { direction * it }
                else EnterTransition.None togetherWith ExitTransition.None
            },
            predictivePopTransitionSpec = {
                if (motion) EnterTransition.None togetherWith slideOutHorizontally(tween(220)) { direction * it }
                else EnterTransition.None togetherWith ExitTransition.None
            },
            onBack = { closeAbout() },
            entryProvider = { route ->
                NavEntry(route) {
                    when (route) {
                        MainHomeChildRoute.HOME -> Box(Modifier.fillMaxSize())
                        MainHomeChildRoute.ABOUT -> {
                            DisposableEffect(Unit) {
                                aboutMounted = true
                                // If a rapid pop raced first composition, keep the
                                // underlying page blocked until this entry exits.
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
