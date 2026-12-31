@file:Suppress("DEPRECATION")

package io.legado.app.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.activity.viewModels
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.get
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.core.view.postDelayed
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.viewpager.widget.ViewPager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppConst.appInfo
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.ActivityMainBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.AppCloudStorage
import io.legado.app.ui.config.BackupRestoreFlow
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.MainBottomNavConfig
import io.legado.app.help.config.MainTopPresentationOwner
import io.legado.app.help.config.MainTopPresentationSnapshot
import io.legado.app.help.config.MainTopPackageSource
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.storage.Backup
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiGlassPolicy
import io.legado.app.help.config.ThemeModeTransitionGate
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.applyUiTitleTypeface
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.about.CrashLogsDialog
import io.legado.app.ui.about.ReadRecordWidgetStore
import io.legado.app.ui.about.loadReadRecordAvatar
import io.legado.app.ui.about.loadReadRecordCover
import io.legado.app.ui.association.ImportBookSourceDialog
import io.legado.app.ui.association.ImportDictRuleDialog
import io.legado.app.ui.association.ImportHttpTtsDialog
import io.legado.app.ui.association.ImportReplaceRuleDialog
import io.legado.app.ui.association.ImportRssSourceDialog
import io.legado.app.ui.association.ImportTxtTocRuleDialog
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1
import io.legado.app.ui.main.bookshelf.style2.BookshelfFragment2
import io.legado.app.ui.main.ai.AiChatActivity
import io.legado.app.ui.main.explore.ExploreFragment
import io.legado.app.ui.main.my.MyFragment
import io.legado.app.ui.main.readrecord.ReadRecordFragment
import io.legado.app.ui.main.rss.RssFragment
import io.legado.app.ui.widget.MainTopBarView
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.ComposeThemeImageLayer
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppMotionPolicy
import io.legado.app.ui.widget.compose.PredictiveBackEdge
import io.legado.app.ui.widget.compose.PredictiveBackGestureSession
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.ui.widget.compose.ComposeThemeImageState
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.isCreated
import io.legado.app.utils.BitmapUtils
import io.legado.app.utils.ShibbolethCodec
import io.legado.app.utils.clearClip
import io.legado.app.utils.getClipText
import io.legado.app.utils.navigationBarHeight
import io.legado.app.utils.observeEvent
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.setHuaweiDisplayCutoutShortEdgesCompat
import io.legado.app.utils.setOnApplyWindowInsetsListenerCompat
import io.legado.app.utils.setStatusBarColorAuto
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.windowSize
import io.legado.app.utils.ColorUtils as AppColorUtils
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import splitties.views.bottomPadding
import java.io.File
import kotlin.coroutines.resume
import io.legado.app.help.update.AppUpdate
import io.legado.app.ui.about.UpdateDialog
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.utils.dpToPx
import kotlin.math.abs
import kotlin.math.min
import kotlin.time.Duration.Companion.hours

/**
 * 主界面
 */
@Suppress("PrivatePropertyName")
class MainActivity : VMBaseActivity<ActivityMainBinding, MainViewModel>(),
    BottomNavigationView.OnNavigationItemSelectedListener,
    BottomNavigationView.OnNavigationItemReselectedListener,
    MainViewModel.CallBack {

    override val binding by viewBinding(ActivityMainBinding::inflate)
    override val viewModel by viewModels<MainViewModel>()
    private val idBookshelf = 0
    private val idBookshelf1 = 11
    private val idBookshelf2 = 12
    private val idExplore = 1
    private val idRss = 2
    private val idReadRecord = 3
    private val idMy = 4
    override val usePlatformRootBack get() = true
    private var mainRootBackCallback: OnBackPressedCallback? = null
    private var homeChildNavigation: MainHomeChildNavigation? = null
    private var homeChildFallbackGesture = false
    private var pendingHomeBookshelfIntent = false
    private val mainBackGesture = PredictiveBackGestureSession()
    private var mainBackGestureInFlight = false
    private var sideNavigationEpoch = 0L
    private var sidebarBackVisual: MainSidebarBackVisual? = null
    private val sidebarBackLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val visual = sidebarBackVisual
        if (visual != null && visual.geometry != sidebarBackGeometry()) invalidateMainBackGesture()
    }
    private val mainRootBackPreferenceListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PreferKey.mainDoubleBackExit || key == null) exitTime = 0L
            if (key == PreferKey.mainDoubleBackExit || key == PreferKey.bookGroupStyle ||
                key == PreferKey.bottomBarLayoutMode || key == null) refreshMainRootBack()
        }
    private var exitTime: Long = 0
    private var clipboardImportEnabled = false
    private var rejectedShibbolethHash: Int? = null
    private val shibbolethImportRunnable = Runnable { readShibbolethFromClipboard() }
    private var bookshelfReselected: Long = 0
    private var exploreReselected: Long = 0
    private val homeNavigation = MainHomeNavigationState(idBookshelf)
    private val homeSelection get() = homeNavigation.selection
    private val pagePosition get() = homeSelection.position
    private var sidebarDownX = 0f
    private var sidebarDownY = 0f
    private var sidebarGestureHandled = false
    private var sidebarGestureAllowed = false
    private var sideNavigationGravity = AppConfig.bottomBarSidebarGravity
    private var sideNavigationLockedGravity: String? = null
    private var sideBookshelfGroupsExpanded = false
    private var sideBookGroups: List<BookGroup> = emptyList()
    private var sideNavigationBackgroundJob: Job? = null
    private var sideNavigationBackgroundLoadingKey: String? = null
    private var sideNavigationBackgroundKey: String? = null
    private var sideNavigationBackgroundBitmap: Bitmap? = null
    private var aiFloatingBall: FrameLayout? = null
    private var aiFloatingBallDragged = false
    private val aiFloatingBallAttachRunnable = Runnable {
        aiFloatingBall?.let { placeAiFloatingBall(it, animate = true, attached = true) }
    }
    private var bottomNavigationConfigSignature: String? = null
    private var bottomNavigationConfigJob: Job? = null
    private var bottomNavigationConfigGeneration=0L
    private var bottomNavigationInset = 0
    private var mainChromeSnapshot by mutableStateOf(MainChromeSnapshot())
    // Diagnostic reference only in a debug test package; no new source binding,
    // state write, observation or capture. Instrumentation validates actual route
    // and successful raw draw counts, not a mocked flag.
    internal var mainChromeRawReaderForTest: io.legado.app.ui.widget.compose.RawBackdropReader? = null
        private set
    private var mainChromeDebugChromatic by mutableStateOf<Boolean?>(null)
    internal fun setMainChromeChromaticForTest(value: Boolean?) {
        check(BuildConfig.DEBUG && packageName == "io.legado.app.tts.test")
        mainChromeDebugChromatic = value
    }
    private var homeMenuIconAssets by mutableStateOf<Map<String, MenuIconLocalAsset>>(emptyMap())
    private var homeIconSelectedMenu by mutableIntStateOf(0)
    private var homeIconUiRevision by mutableIntStateOf(0)
    private var homeIconLoadJob: Job? = null
    private var homeIconLoadGeneration = 0L
    private var homeIconOwner: Pair<Boolean,String>? = null
    private var lastHomeIconSnapshot: NavigationBarIconConfig.CurrentMenuIconSnapshot? = null
    private var mainChromeBadgeCount = 0
    private val renderedEInkMode = AppConfig.isEInkMode
    private var mainPagerScrollActive = false
    private val floatingRimGesture = MainChromeRimGesture()
    private var rimMotionWasEnabled = false
    private val mainChromeLowRam by lazy {
        getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
    }

    private fun usesNativeMainChrome() = !AppConfig.isEInkMode && !isSidebarMode()
    // Do not conflate composition artwork with optics, pager motion or geometry.
    private fun usesComposeMainArtwork() = !isSidebarMode()

    private fun mainPageMotionEnabled(): Boolean {
        val scale = if (Build.VERSION.SDK_INT >= 26) {
            if (ValueAnimator.areAnimatorsEnabled()) 1f else 0f
        } else runCatching {
            android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return !mainChromeLowRam && !AppMotionPolicy.reduced(AppConfig.isEInkMode, scale)
    }

    // Dedicated optical-validation route, deliberately not a production switch.
    // One real pager/body is reparented once before the adapter attaches. No
    // legacy renderer is visible or bound on this fixture-only branch.
    private var mainHomeMaterialCandidate = false
    private var mainHomeMaterialFixture = false
    private var mainHomeSourceDamage by mutableIntStateOf(0)
    private var mainHomeFixtureNativeView: View? = null
    private var mainHomeFixtureTop by mutableStateOf(UiGlassSurfaceSettings(UiGlassBlurStrength.LOW, 35))
    private var mainHomeFixtureDock by mutableStateOf(UiGlassSurfaceSettings(UiGlassBlurStrength.LOW, 35))
    internal var mainHomeMaterialHandlesForTest: Map<HomeMaterialSlot, LegadoBackdrop> = emptyMap()
        private set
    internal val mainHomeSourceDamageForTest get() = mainHomeSourceDamage

    private var mainHomeForegroundOwner: MainHomeForegroundTransferOwner? = null
    private var mainHomeForegroundPlane: MainHomeForegroundPlane? = null
    private var mainHomeForegroundPresentation by mutableStateOf(MainHomeForegroundPresentation(emptyList(), false))
    private var mainHomeNativeTopRegions by mutableStateOf<List<HomeTopMaterialRegion>>(emptyList())
    private val mainHomeTopOwner = MainTopPresentationOwner()
    private var mainHomeTopRevision by mutableIntStateOf(0)
    private var mainHomeTopSnapshot by mutableStateOf<MainTopPresentationSnapshot?>(null)
    internal var mainHomeNativeTopHandlesForTest: Map<HomeTopRegionKey, LegadoBackdrop> = emptyMap()
        private set
    internal var mainHomeDockOpticsProbeForTest: HomeDockOpticsProbe? = null
        private set
    internal val mainHomeForegroundProofForTest get() = mainHomeForegroundPresentation
    internal val actualHomeMountsForTest get() = homeChildNavigation?.actualHomeMounts ?: 0
    internal val actualHomeDisposalsForTest get() = homeChildNavigation?.actualHomeDisposals ?: 0

    private fun mountActualHomeForegroundPlane(content: MainGlassContentLayout) {
        check(mainHomeForegroundOwner == null)
        // Native sibling, never AndroidView full-screen pointer interception
        // above the Compose dock. Native dispatch can fall through its empty
        // physical area to the actual underlying search/dock.
        val plane = MainHomeForegroundPlane(this).apply {
            elevation = 200.dpToPx().toFloat()
        }
        binding.root.addView(plane, ConstraintLayout.LayoutParams(0, 0).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        })
        mainHomeForegroundPlane = plane
        mainHomeForegroundOwner = MainHomeForegroundTransferOwner(content, plane,
            isTransactionCurrent = ::isMainHomeViewportTransactionCurrent,
            isRenderCurrent = ::isMainPageRenderLeaseCurrent,
            onActualSourceChanged = content::notePageViewportChange)
    }

    private fun sourcePhysicalOrigin(content: View): android.graphics.Point? {
        val rect = android.graphics.Rect()
        val offset = android.graphics.Point()
        if (!content.isAttachedToWindow || !content.getGlobalVisibleRect(rect, offset)) return null
        return android.graphics.Point(offset.x + content.scrollX, offset.y + content.scrollY)
    }

    private fun refreshActualHomeForeground(transaction: MainPageViewportTransaction?) {
        val owner = mainHomeForegroundOwner ?: return
        val content = binding.contentContainer
        val presentation = owner.reconcile(transaction)
        val origin = sourcePhysicalOrigin(content)
        val ready = presentation.complete && origin != null
        mainHomeForegroundPresentation = if (ready) presentation else presentation.copy(complete = false)
        fun local(rect: MainPageViewportRect): MainPageViewportRect {
            val actual = checkNotNull(origin)
            return MainPageViewportRect(rect.left - actual.x, rect.top - actual.y,
                rect.right - actual.x, rect.bottom - actual.y)
        }
        mainHomeNativeTopRegions = if (ready) presentation.placements
            .filter { it.slot.role == MainPageForegroundRole.CHROME }
            .map { placement -> HomeTopMaterialRegion(
                HomeTopRegionKey(placement.slot.foreground, placement.receipt.generation),
                local(placement.raw), local(placement.clip))
            } else emptyList()

        // Only suppress an actual incumbent native surface after the actual
        // source, current transferred clip, and successful shared material
        // consumer draw all agree. No material ownership from a composed key
        // alone. Custom/deferred top package remains its real original layer
        // until the route has an exact validated asset/crop renderer.
        val top = mainHomeTopSnapshot
        val canOwnTop = ready && top != null && top.source == MainTopPackageSource.BUILTIN &&
            top.rawPackageResolved && top.profile.settings.routeGlassEnabled()
        val contentWindow = IntArray(2)
        if (canOwnTop) content.getLocationInWindow(contentWindow)
        owner.syncMaterialOwnership(presentation) { placement ->
            if (!canOwnTop) false
            else {
                val key = HomeTopRegionKey(placement.slot.foreground, placement.receipt.generation)
                val handle = mainHomeNativeTopHandlesForTest[key]
                val coordinates = handle?.consumerCoordinates?.takeIf { it.isAttached }
                val physical = coordinates?.let {
                    io.legado.app.ui.widget.compose.RawBackdropReader.unitWindowOrigin(it)
                }
                val expected = local(placement.clip)
                handle != null && coordinates != null && physical != null &&
                    handle.hasFreshRecordedSource() && handle.renderedThisPass &&
                    abs(physical.x - (contentWindow[0] + expected.left)) < .51f &&
                    abs(physical.y - (contentWindow[1] + expected.top)) < .51f &&
                    coordinates.size.width == expected.right - expected.left &&
                    coordinates.size.height == expected.bottom - expected.top
            }
        }
    }

    internal fun setMainHomeFixtureColorForTest(color: Int) {
        check(mainHomeMaterialCandidate && mainHomeMaterialFixture)
        // Only native invalidation; do not artificially increment sourceVersion
        // from the test setter. Actual native producer damage must drive it.
        checkNotNull(mainHomeFixtureNativeView).setBackgroundColor(color)
    }

    internal fun setMainHomeFixtureProfilesForTest(top: UiGlassSurfaceSettings, dock: UiGlassSurfaceSettings) {
        check(mainHomeMaterialCandidate && mainHomeMaterialFixture)
        mainHomeFixtureTop = top
        mainHomeFixtureDock = dock
    }

    private fun openMainSearch() {
        if (homeChildNavigation?.isBlocking == true || isDestroyed || isFinishing) return
        startActivity(Intent(this, SearchActivity::class.java))
    }

    private fun openMainAiAssistant(): Boolean {
        if (homeChildNavigation?.isBlocking == true || isDestroyed || isFinishing) return false
        if (AppConfig.aiAssistantEnabled) startActivity(Intent(this, AiChatActivity::class.java))
        else toastOnUi(R.string.ai_enable_summary)
        return true
    }

    private fun installMainHomeMaterialCandidate() {
        if (!BuildConfig.DEBUG || packageName != "io.legado.app.tts.test" ||
            !intent.getBooleanExtra("legado_test_common_home_material", false)) return
        // Unsupported modes stay outside the explicit optical experiment, not an
        // automatic user-visible legacy/new fallback.
        check(!isSidebarMode() && !isStandardBottomMode() && !AppConfig.isEInkMode)
        mainHomeMaterialCandidate = true
        mainHomeMaterialFixture = intent.getBooleanExtra("legado_test_common_home_native_fixture", false)
        val content = binding.contentContainer
        check(content.parent === binding.root)
        binding.root.removeView(content)
        content.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        content.setRouteSourceDamageObserver { mainHomeSourceDamage++ }
        if (mainHomeMaterialFixture) {
            // A real native View draws the controlled red/blue pixel field.
            // It is in the same actual AndroidView source as the real pager,
            // never a regenerated image or a second backdrop source.
            mainHomeFixtureNativeView = View(this).apply {
                setBackgroundColor(Color.RED)
                elevation = 50.dpToPx().toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = false
                content.addView(this, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        if (!mainHomeMaterialFixture) mountActualHomeForegroundPlane(content)
        val search = binding.searchButton
        binding.searchButtonContainer.removeView(search)
        search.background = null // material is exclusively the route shell
        binding.bottomControls.visibility = View.GONE
        binding.mainHomeMaterialHost.visibility = View.VISIBLE
        binding.mainHomeMaterialHost.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.mainHomeMaterialHost.setContent {
            LegadoComposeTheme {
                val nav = rememberUiGlassSurface(UiGlassSurface.MAIN_NAV)
                val topPreference = rememberUiGlassSurface(UiGlassSurface.MAIN_TOP)
                LaunchedEffect(mainHomeTopRevision, topPreference, AppConfig.isNightTheme) {
                    if (!mainHomeMaterialFixture) {
                        mainHomeTopSnapshot = null
                        mainHomeTopSnapshot = mainHomeTopOwner.resolve(this@MainActivity, AppConfig.isNightTheme)
                    }
                }
                val snapshot = mainHomeTopSnapshot
                val top = if (mainHomeMaterialFixture) mainHomeFixtureTop
                    else snapshot?.profile?.settings ?: UiGlassSurfaceSettings(UiGlassBlurStrength.OFF, 100)
                val actualTopResolved = snapshot != null && snapshot.source == MainTopPackageSource.BUILTIN && snapshot.rawPackageResolved
                val topCorner = with(LocalDensity.current) {
                    (resources.getDimension(R.dimen.ui_panel_radius) *
                        (snapshot?.tokens?.cornerScale ?: 1f).coerceIn(0f, 3f)).toDp()
                }
                val dock = if (mainHomeMaterialFixture) mainHomeFixtureDock else nav
                check(mainHomeMaterialFixture || AppConfig.bottomBarEffectMode == "glass")
                val inset = ComposeWindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val labelExtra = (14f * (io.legado.app.base.AppContextWrapper.getFontScale(this) - 1f))
                    .coerceAtLeast(0f)
                val reportTopHandles = remember {
                    { handles: Map<HomeTopRegionKey, LegadoBackdrop> -> mainHomeNativeTopHandlesForTest = handles }
                }
                val reportDockProbe = remember {
                    { probe: HomeDockOpticsProbe? -> mainHomeDockOpticsProbeForTest = probe }
                }
                MainHomeRouteChrome(
                    sourceVersion = Triple(mainHomeSourceDamage, mainBackgroundVersion,
                        mainChromeSnapshot.selectedMenuId),
                    bodyMoving = mainChromeSnapshot.pagerProgress != null,
                    navSnapshot = mainChromeSnapshot,
                    topProfile = top,
                    navProfile = dock,
                    // Synthetic native pixel qualification retains its old
                    // isolated test; real authored page controls are physically
                    // transferred, never reconstructed as fake top text.
                    topVisible = mainHomeMaterialFixture,
                    dockVisible = true,
                    searchVisible = !mainHomeMaterialFixture && !isFloatingSearchHidden(),
                    onTabClick = ::dispatchMainChromeItem,
                    onTabLongClick = ::longPressMainChromeItem,
                    onTabDragCommit = ::commitMainChromeDrag,
                    topForegrounds = listOf(ComposeColor.Black),
                    topControlForegrounds = emptyList(),
                    topContainer = ComposeColor.White,
                    bottomInset = inset,
                    floatingDockHeight = (63f + labelExtra).dp,
                    onMaterialHandles = { mainHomeMaterialHandlesForTest = it },
                    onNativeTopMaterialHandles = reportTopHandles,
                    nativeTopRegions = if (actualTopResolved) mainHomeNativeTopRegions else emptyList(),
                    nativeTopContainer = snapshot?.tokens?.backgroundColor?.let { ComposeColor(it) },
                    nativeTopCorner = topCorner,
                    nativeTopForegrounds = listOf(ComposeColor(primaryTextColor), ComposeColor(titleTextColor)),
                    nativeTopControlForegrounds = listOf(ComposeColor(primaryColor), ComposeColor(secondaryTextColor)),
                    captureAllowed = mainHomeMaterialFixture || mainHomeForegroundPresentation.complete,
                    dockChromatic = mainChromeDebugChromatic ?: true,
                    onDockForegroundRecording = if (BuildConfig.DEBUG && packageName == "io.legado.app.tts.test")
                        reportDockProbe else null,
                    body = { AndroidView(factory = { content }, modifier = Modifier.fillMaxSize()) },
                    topControls = {
                        if (mainHomeMaterialFixture) {
                            Box(Modifier.fillMaxWidth().height(72.dp)) {
                                Text("Native field", color = ComposeColor.Black, modifier = Modifier.padding(8.dp))
                            }
                        }
                    },
                    searchControl = {
                        Box(Modifier.fillMaxSize().combinedClickable(role=Role.Button,
                            onClick=::openMainSearch,onLongClick={openMainAiAssistant()})
                            .semantics { contentDescription=getString(R.string.search) },contentAlignment=Alignment.Center) {
                            val extent=with(LocalDensity.current) { resources.getDimensionPixelSize(R.dimen.main_search_button_icon_size).toDp() }
                            HomeMenuIconView(homeMenuIconSpec(NavigationBarIconConfig.EXTRA_SEARCH,homeMenuIconAssets),
                                extent,false,tint=ComposeColor(homeIconTint(false)),active=rememberHomeMenuHostVisible(androidx.compose.ui.platform.LocalView.current))
                        }
                    },
                )
            }
        }
    }

    private fun initNativeMainChrome() = binding.run {
        if (mainHomeMaterialCandidate) {
            syncNativeMainChromeVisibility()
            publishMainChromeSnapshot()
            return@run
        }
        mainNativeChrome.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        mainNativeChrome.setContent {
            if(mainChromeSnapshot.eInk) {
                MainNativeChrome(mainChromeSnapshot,onClick=::dispatchMainChromeItem,onLongClick=::longPressMainChromeItem)
            } else {
            val navProfile = rememberUiGlassSurface(UiGlassSurface.MAIN_NAV)
            LaunchedEffect(navProfile) { scheduleLiquidGlassSetup() }
            MainNativeChrome(mainChromeSnapshot, onClick = ::dispatchMainChromeItem,
                onLongClick = ::longPressMainChromeItem, rawHost = bottomNavigationGlassView,
                onDragCommit = ::commitMainChromeDrag,
                onRawReader = if (BuildConfig.DEBUG && packageName == "io.legado.app.tts.test") {
                    { value: io.legado.app.ui.widget.compose.RawBackdropReader? ->
                        mainChromeRawReaderForTest = value
                    }
                } else null,
                chromatic = if (BuildConfig.DEBUG && packageName == "io.legado.app.tts.test")
                    mainChromeDebugChromatic ?: true else true)
            }
        }
        syncNativeMainChromeVisibility()
        publishMainChromeSnapshot()
    }

    private fun dispatchMainChromeItem(itemId: Int) {
        val item = binding.bottomNavigationView.menu.findItem(itemId) ?: return
        if (!item.isVisible || !item.isEnabled) return
        if (itemId == getBottomNavigationItemId(pagePosition)) {
            onNavigationItemReselected(item)
        } else {
            handleNavigationItemSelected(item, closeSidebar = true)
        }
    }

    private fun commitMainChromeDrag(itemId: Int) {
        // Dragging across slots is a selection, never a reselect action.
        val item = binding.bottomNavigationView.menu.findItem(itemId) ?: return
        if (!usesNativeMainChrome() || !item.isVisible || !item.isEnabled ||
            itemId == getBottomNavigationItemId(pagePosition)) return
        handleNavigationItemSelected(item, closeSidebar = true)
    }

    private fun liquidMainChromeReady() = !mainHomeMaterialCandidate && usesNativeMainChrome() && !isStandardBottomMode() &&
        AppConfig.bottomBarEffectMode == "glass" && UiDesignPreferences.isGlassHardwareAllowed(this) &&
        UiDesignPreferences.readGlassSurface(this, UiGlassSurface.MAIN_NAV).let { it.strength != UiGlassBlurStrength.OFF && it.opacityPercent < 100 } &&
        binding.bottomNavigationGlassView.isShown && binding.bottomNavigationGlassView.glassReady

    private fun longPressMainChromeItem(itemId: Int) {
        if (itemId == R.id.menu_discovery && isDiscoveryRssMerged()) toggleMergedDiscoveryNavTarget()
    }

    private fun syncNativeMainChromeVisibility() = binding.run {
        bottomNavigationView.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (mainHomeMaterialCandidate) {
            bottomNavigationView.visibility = View.INVISIBLE
            mainNativeChrome.visibility = View.GONE
            bottomNavigationGlass.pressMotionEnabled = false
            bottomNavigationIndicatorContainer.visibility = View.GONE
            return@run
        }
        val native = usesNativeMainChrome()
        // Keep the existing Menu and item metadata for the legacy sidebar and route callbacks.
        // INVISIBLE keeps its geometry but removes all interaction and accessibility targeting.
        bottomNavigationView.visibility = View.INVISIBLE
        mainNativeChrome.visibility = if (usesComposeMainArtwork()) View.VISIBLE else View.GONE
        bottomNavigationGlass.pressMotionEnabled = native && !isStandardBottomMode() && mainPageMotionEnabled()
        if (!bottomNavigationGlass.pressMotionEnabled) resetFloatingGlassLight()
        if (usesComposeMainArtwork()) {
            bottomNavigationIndicatorContainer.animate().cancel()
            bottomIndicatorAnimator.cancel()
            bottomNavigationIndicatorContainer.visibility = View.GONE
        }
    }

    private fun shortMainChromeTitle(itemId: Int, title: String): String {
        val locales = resources.configuration.locales
        if (locales.isEmpty) return title
        val language = locales[0].language
        if (language != "en" && language != "zh") return title
        if (itemId == R.id.menu_discovery && isDiscoveryRssMerged()) return title
        val pair = when (itemId) {
            R.id.menu_bookshelf -> R.string.bookshelf to R.string.main_chrome_books
            R.id.menu_discovery -> R.string.discovery to R.string.main_chrome_discover
            R.id.menu_rss -> R.string.rss to R.string.main_chrome_rss
            R.id.menu_read_record -> R.string.read_record to R.string.main_chrome_stats
            R.id.menu_my_config -> R.string.my to R.string.main_chrome_me
            else -> return title
        }
        return if (getString(pair.first) == title) getString(pair.second) else title
    }

    private fun publishMainChromeSnapshot() = binding.run {
        if (!usesComposeMainArtwork()) return@run
        bottomNavigationGlass.pressMotionEnabled = usesNativeMainChrome() && !mainHomeMaterialCandidate && !isStandardBottomMode() && mainPageMotionEnabled()
        if (!bottomNavigationGlass.pressMotionEnabled) resetFloatingGlassLight()
        val selectedId = getBottomNavigationItemId(pagePosition)
        val menu = bottomNavigationView.menu
        val tabs = buildList {
            for (index in 0 until menu.size()) {
                val item = menu.getItem(index)
                if (!item.isVisible) continue
                val selected = item.itemId == selectedId
                val state = if (selected) intArrayOf(android.R.attr.state_checked, android.R.attr.state_selected) else intArrayOf()
                val tint = bottomNavigationView.itemIconTintList?.let { it.getColorForState(state, it.defaultColor) }
                add(MainChromeTab(
                    item.itemId, item.title?.toString().orEmpty(),
                    null, tint ?: homeIconTint(selected),
                    badge = if (item.itemId == R.id.menu_bookshelf) mainChromeBadgeCount else 0,
                    longPress = item.itemId == R.id.menu_discovery && isDiscoveryRssMerged(),
                    enabled = item.isEnabled,
                    shortTitle = shortMainChromeTitle(item.itemId, item.title?.toString().orEmpty()),
                    glyph = homeMenuIconSpec(actualHomeIconKey(item.itemId),homeMenuIconAssets),
                ))
            }
        }
        val previous = mainChromeSnapshot
        val progress = previous.pagerProgress?.takeIf {
            mainPagerScrollActive && previous.tabs.map { tab -> tab.menuId } == tabs.map { tab -> tab.menuId }
        }
        mainChromeSnapshot = MainChromeSnapshot(tabs, selectedId, isStandardBottomMode(),
            animate = mainPageMotionEnabled(), pagerProgress = progress.takeUnless { AppConfig.isEInkMode },
            liquidLensReady = liquidMainChromeReady(),
            lensDepthDp = if(AppConfig.isEInkMode)0f else UiDesignPreferences.readGlassSurface(this@MainActivity, UiGlassSurface.MAIN_NAV).strength.lensDp,
            eInk=AppConfig.isEInkMode)
    }
    private val sidebarTouchSlop by lazy {
        ViewConfiguration.get(this).scaledTouchSlop
    }
    private var mainPageRenderOwner: MainPageRenderOwner? = null
    private val mainPageFragmentLifecycle = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(
            fm: FragmentManager,
            fragment: Fragment,
            v: View,
            savedInstanceState: Bundle?
        ) {
            if (fragment is MainFragmentInterface && fragment.parentFragment == null) {
                mainPageRenderOwner?.register(v, fragment.viewLifecycleOwner)
            }
        }
    }

    // Fragment restoration can invoke a page's onViewCreated before the
    // Activity's ordinary pager setup. Such subscribers receive null first;
    // only the actual registered/attached root can later acquire a lease.
    private var mainPageOwnerClosed = false
    private val pendingMainPageObservers = linkedSetOf<PendingMainPageObserver>()

    private inner class PendingMainPageObserver(
        private val page: View,
        private val owner: LifecycleOwner,
        private val observer: (MainPageRenderLease?) -> Unit
    ) : AutoCloseable, DefaultLifecycleObserver {
        private var closed = false
        private var actual: AutoCloseable? = null

        fun awaitOwner() {
            pendingMainPageObservers.add(this)
            owner.lifecycle.addObserver(this)
            observer(null)
        }

        fun promote(renderOwner: MainPageRenderOwner) {
            if (closed) return
            pendingMainPageObservers.remove(this)
            owner.lifecycle.removeObserver(this)
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                close()
                return
            }
            val handle = renderOwner.observe(page, owner, observer)
            // The initial current receipt may synchronously close the caller.
            if (closed) handle.close() else actual = handle
        }

        override fun onDestroy(owner: LifecycleOwner) = close()

        override fun close() {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            if (closed) return
            closed = true
            pendingMainPageObservers.remove(this)
            owner.lifecycle.removeObserver(this)
            actual?.close()
            actual = null
        }
    }

    internal fun observeMainPageRenderLease(
        page: View,
        owner: LifecycleOwner,
        observer: (MainPageRenderLease?) -> Unit
    ): AutoCloseable {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        mainPageRenderOwner?.let { return it.observe(page, owner, observer) }
        if (mainPageOwnerClosed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            observer(null)
            return AutoCloseable {}
        }
        return PendingMainPageObserver(page, owner, observer).also { it.awaitOwner() }
    }

    internal fun isMainPageRenderLeaseCurrent(
        page: View,
        lease: MainPageRenderLease,
        requireInteraction: Boolean = false
    ): Boolean {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        return mainPageRenderOwner?.isCurrent(page, lease, requireInteraction) == true
    }

    // D1: actual source-coordinate transactions only; no foreground is
    // moved or stripped of its original material by declaring an anchor.
    internal var mainHomeViewportTransaction: MainPageViewportTransaction? = null
        private set
    private val pendingMainForegroundSlots = linkedSetOf<PendingMainForegroundSlots>()

    private inner class PendingMainForegroundSlots(
        private val root: View,
        private val owner: LifecycleOwner,
        private val slots: List<MainPageForegroundSlot>
    ) : AutoCloseable, DefaultLifecycleObserver {
        private var closed = false
        private var actual: AutoCloseable? = null

        fun awaitOwner() {
            pendingMainForegroundSlots.add(this)
            owner.lifecycle.addObserver(this)
        }

        fun promote(renderOwner: MainPageRenderOwner) {
            if (closed) return
            pendingMainForegroundSlots.remove(this)
            owner.lifecycle.removeObserver(this)
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                close()
                return
            }
            val handle = renderOwner.registerForegroundSlots(root, owner, slots)
            if (closed) handle.close() else actual = handle
        }

        override fun onDestroy(owner: LifecycleOwner) = close()

        override fun close() {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            if (closed) return
            closed = true
            pendingMainForegroundSlots.remove(this)
            owner.lifecycle.removeObserver(this)
            actual?.close()
            actual = null
        }
    }

    internal fun registerMainPageForegroundSlots(
        page: View,
        owner: LifecycleOwner,
        slots: List<MainPageForegroundSlot>
    ): AutoCloseable {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        mainPageRenderOwner?.let { return it.registerForegroundSlots(page, owner, slots) }
        if (mainPageOwnerClosed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return AutoCloseable {}
        return PendingMainForegroundSlots(page, owner, slots.toList()).also { it.awaitOwner() }
    }

    private val pendingMainFirstDrawGates = linkedSetOf<PendingMainFirstDrawGate>()

    private inner class PendingMainFirstDrawGate(
        private val root: View,
        private val owner: LifecycleOwner,
        private val gate: (Int) -> Boolean
    ) : AutoCloseable, DefaultLifecycleObserver {
        private var closed = false
        private var actual: AutoCloseable? = null

        fun awaitOwner() {
            pendingMainFirstDrawGates.add(this)
            owner.lifecycle.addObserver(this)
        }

        fun promote(renderOwner: MainPageRenderOwner) {
            if (closed) return
            pendingMainFirstDrawGates.remove(this)
            owner.lifecycle.removeObserver(this)
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                close()
                return
            }
            val handle = renderOwner.registerFirstDrawGate(root, owner, gate)
            if (closed) handle.close() else actual = handle
        }

        override fun onDestroy(owner: LifecycleOwner) = close()

        override fun close() {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            if (closed) return
            closed = true
            pendingMainFirstDrawGates.remove(this)
            owner.lifecycle.removeObserver(this)
            actual?.close()
            actual = null
        }
    }

    internal fun registerMainPageFirstDrawGate(
        page: View,
        owner: LifecycleOwner,
        gate: (remainingDeferrals: Int) -> Boolean
    ): AutoCloseable {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        mainPageRenderOwner?.let { return it.registerFirstDrawGate(page, owner, gate) }
        if (mainPageOwnerClosed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return AutoCloseable {}
        return PendingMainFirstDrawGate(page, owner, gate).also { it.awaitOwner() }
    }

    internal fun isMainHomeViewportTransactionCurrent(transaction: MainPageViewportTransaction): Boolean {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        return mainPageRenderOwner?.isViewportTransactionCurrent(transaction) == true
    }

    private fun installMainPageRenderOwner() {
        check(mainPageRenderOwner == null)
        val pager = binding.viewPagerMain
        val owner = MainPageRenderOwner(
            pager, binding.contentContainer, this,
            selectedRoot = {
                // A physical pager cursor is not a second selected route.
                // During projection/reorder neither old numeric position nor
                // an about-blocked route may receive interaction.
                pagePosition.takeIf { !homeSelection.isProjecting && pager.currentItem == it }
                    ?.let { fragmentMap[getFragmentId(it)]?.view }
            },
            canInteract = { hasWindowFocus() && homeChildNavigation?.isBlocking != true },
            onViewportTransaction = { mainHomeViewportTransaction = it },
            transferredForeground = { page, receipt, slot ->
                mainHomeForegroundOwner?.witness(page, receipt, slot)
            },
            onForegroundRetiring = { page -> mainHomeForegroundOwner?.retirePage(page) },
            onBeforeDraw = ::refreshActualHomeForeground
        )
        mainPageRenderOwner = owner
        supportFragmentManager.registerFragmentLifecycleCallbacks(mainPageFragmentLifecycle, false)
        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is MainFragmentInterface && fragment.parentFragment == null) {
                fragment.view?.let { owner.register(it, fragment.viewLifecycleOwner) }
            }
        }
        pendingMainPageObservers.toList().forEach { it.promote(owner) }
        pendingMainForegroundSlots.toList().forEach { it.promote(owner) }
        pendingMainFirstDrawGates.toList().forEach { it.promote(owner) }
    }

    private val fragmentMap = hashMapOf<Int, Fragment>()
    private val bottomMenuCount get() = homeSelection.routes.size
    private val EXIT_INTERVAL = 2000L
    private val realPositions get() = homeSelection.routes
    private val adapter by lazy {
        TabFragmentPageAdapter(supportFragmentManager)
    }

    companion object {
        private const val EXTRA_TARGET_PAGE = "targetPage"
        private const val TARGET_BOOKSHELF = "bookshelf"

        fun openBookshelf(context: Context) {
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_TARGET_PAGE, TARGET_BOOKSHELF)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
    private val appearanceRefreshRunnable = Runnable {
        refreshAppearanceKitNow()
    }
    private var mainBackgroundVersion by mutableIntStateOf(0)
    private var mainBackgroundSignature: MainThemeBackgroundSignature? = null
    private val bottomBarCornerRadius by lazy {
        resources.getDimension(R.dimen.main_bottom_bar_corner_radius)
    }
    private val searchButtonCornerRadius by lazy {
        resources.getDimension(R.dimen.main_bottom_bar_corner_radius)
    }
    private val bottomIndicatorCornerRadius by lazy {
        resources.getDimension(R.dimen.main_bottom_indicator_corner_radius)
    }
    private val bottomIndicatorWidth by lazy {
        resources.getDimensionPixelSize(R.dimen.main_bottom_indicator_width)
    }
    private val bottomIndicatorAnimator by lazy {
        ValueAnimator().apply {
            duration = 320L
            interpolator = OvershootInterpolator(0.55f)
        }
    }
    private val bottomGlassPulseInterpolator by lazy { AccelerateDecelerateInterpolator() }
    private var liquidGlassReady = false
    private val liquidGlassWarmupRunnables = arrayListOf<Runnable>()
    private val liquidGlassWarmupDelays = longArrayOf(48L, 180L, 420L, 900L)
    private val liquidGlassSetupRunnable = Runnable {
        if (!isFinishing && !isDestroyed && !isSidebarMode()) {
            setupLiquidGlass()
        }
    }
    private var mergedDiscoveryLongClickView: View? = null
    private var sideNavigationOpen = false
        set(value) {
            if (field != value) sideNavigationEpoch++
            field = value
            refreshMainRootBack()
        }
    private val hideBottomIndicatorRunnable = Runnable {
        binding.bottomNavigationIndicatorContainer.animate()
            .alpha(0f)
            .scaleX(0.88f)
            .scaleY(0.88f)
            .setDuration(220L)
            .setInterpolator(bottomGlassPulseInterpolator)
            .start()
    }

    override fun setupSystemBar() {
        super.setupSystemBar()
        if (AppConfig.isMainTransparentStatusBar) {
            hideMainStatusBar()
        } else {
            showMainStatusBar()
        }
    }

    private fun hideMainStatusBar() {
        setHuaweiDisplayCutoutShortEdgesCompat(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(WindowInsets.Type.statusBars())
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    private fun showMainStatusBar() {
        setHuaweiDisplayCutoutShortEdgesCompat(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(WindowInsets.Type.statusBars())
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        setStatusBarColorAuto(
            ThemeStore.statusBarColor(this, AppConfig.isTransparentStatusBar),
            AppConfig.isTransparentStatusBar,
            fullScreen
        )
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        setupMainBackgroundLayer()
        installMainHomeMaterialCandidate()
        installHomeChildNavigation()
        upBottomMenu()
        installMainPageRenderOwner()
        initView(savedInstanceState)
        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                if (Build.VERSION.SDK_INT < 34) return
                // NavDisplay normally owns child Back. If its callback is not yet
                // attached, the Activity fallback must never finish the home task.
                if (homeChildNavigation?.isBlocking == true) {
                    homeChildFallbackGesture = true
                    return
                }
                clearSidebarBackVisual(restore = true)
                mainBackGestureInFlight = true
                val target = mainBackTarget()
                if (target.route == MainRootBackRoute.SIDEBAR && mainPageMotionEnabled()) {
                    beginSidebarBackVisual()
                }
                mainBackGesture.started(target, target.route != MainRootBackRoute.PLATFORM,
                    sidebarBackVisual != null, backEvent.progress, mainBackEdge(backEvent))
                renderSidebarBackPreview(mainBackGesture.preview)
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (homeChildFallbackGesture || !mainBackGestureInFlight) return
                val target = mainBackTarget()
                val motion = sidebarBackVisual != null && mainPageMotionEnabled()
                if (sidebarBackVisual?.let { it.geometry != sidebarBackGeometry() } == true) {
                    invalidateMainBackGesture()
                    return
                }
                mainBackGesture.progressed(target, target.route != MainRootBackRoute.PLATFORM,
                    motion, backEvent.progress, mainBackEdge(backEvent))
                renderSidebarBackPreview(mainBackGesture.preview)
            }

            override fun handleOnBackCancelled() {
                if (homeChildFallbackGesture) {
                    homeChildFallbackGesture = false
                    refreshMainRootBack()
                    return
                }
                mainBackGesture.cancelled()
                mainBackGestureInFlight = false
                clearSidebarBackVisual(restore = true)
                refreshMainRootBack()
            }

            override fun handleOnBackPressed() {
                if (homeChildFallbackGesture || homeChildNavigation?.isBlocking == true) {
                    homeChildFallbackGesture = false
                    homeChildNavigation?.closeAbout()
                    refreshMainRootBack()
                    return
                }
                val hadGesture = mainBackGestureInFlight
                val target = mainBackTarget()
                if (sidebarBackVisual?.let { it.geometry != sidebarBackGeometry() } == true) {
                    invalidateMainBackGesture()
                }
                val committed = mainBackGesture.pressed(target, target.route != MainRootBackRoute.PLATFORM)
                // No old terminal may fall through into a changed tab, drawer or native task root.
                mainBackGestureInFlight = false
                clearSidebarBackVisual(restore = !committed || target.route != MainRootBackRoute.SIDEBAR)
                refreshMainRootBack()
                if (committed) {
                    commitMainBack(target.route)
                } else if (!hadGesture && target.route == MainRootBackRoute.PLATFORM) {
                    // A current, ordinary press may encounter a callback selected
                    // just before the root became native. A gesture never redispatches.
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        mainRootBackCallback = callback
        onBackPressedDispatcher.addCallback(this, callback)
        defaultSharedPreferences.registerOnSharedPreferenceChangeListener(mainRootBackPreferenceListener)
        restoreHomeChildNavigation(savedInstanceState)
        handleTargetIntent(intent)
        refreshMainRootBack()
    }

    private fun installHomeChildNavigation() {
        // BaseActivity installed the one actual binding root during onCreate.
        // Adopt that root before the real pager/Fragment adapter is mounted,
        // never reparent a live HOME after its first render.
        val actualHome = binding.root
        check(!actualHome.isAttachedToWindow)
        val originalParent = checkNotNull(actualHome.parent as? ViewGroup)
        originalParent.removeView(actualHome)
        val host = MainHomeChildNavigation(this, homeNavigation, actualHome,
            motionEnabled = ::mainPageMotionEnabled) { blocked ->
            if (!isDestroyed && !isFinishing) {
                mainPageRenderOwner?.refresh()
                refreshMainRootBack()
                if (!blocked && pendingHomeBookshelfIntent) {
                    pendingHomeBookshelfIntent = false
                    openBookshelfPage()
                }
            }
        }
        homeChildNavigation = host
        // Real HOME NavEntry mounts this same native root; ABOUT is a sibling
        // scene whose exit never destroys/recreates the native page renderer.
        setContentView(host)
    }

    private fun restoreHomeChildNavigation(savedInstanceState: Bundle?) {
        val host = checkNotNull(homeChildNavigation)
        pendingHomeBookshelfIntent =
            savedInstanceState?.getBoolean("main_home_child_pending_bookshelf") ?: false
        if (savedInstanceState?.getBoolean("main_home_about_open") == true &&
            idMy in realPositions.take(bottomMenuCount)) {
            selectFragmentId(idMy, false)
            host.openAbout()
        } else if (pendingHomeBookshelfIntent) {
            pendingHomeBookshelfIntent = false
            openBookshelfPage()
        }
    }

    // Only the real Me route calls this. Do not start a second AboutActivity.
    internal fun openHomeAbout() {
        if (mainBackGestureInFlight || isFinishing || isDestroyed ||
            realPositions.getOrNull(pagePosition) != idMy) return
        if (isSidebarMode() && sideNavigationOpen) closeSideNavigation()
        binding.root.findFocus()?.clearFocus()
        ViewCompat.getWindowInsetsController(binding.root)?.hide(WindowInsetsCompat.Type.ime())
        homeChildNavigation?.openAbout()
    }

    private fun mainBackRoute(): MainRootBackRoute {
        val shelfPosition = bookshelfPosition()
        val folder = if (pagePosition == shelfPosition && AppConfig.bookGroupStyle == 1) {
            (fragmentMap[idBookshelf2] as? BookshelfFragment2)
                ?.takeIf { it.rootBackViewReady }
                ?.let { it.groupId != BookGroup.IdRoot }
        } else false
        return MainRootBackPolicy.resolve(
            sdk = Build.VERSION.SDK_INT,
            sidebarOpen = isSidebarMode() && sideNavigationOpen,
            onBookshelf = pagePosition == shelfPosition,
            folderOpen = folder,
            doubleExit = AppConfig.mainDoubleBackExit,
            playbackActive = !BaseReadAloudService.pause
        )
    }

    private fun mainBackTarget(): MainBackTarget = MainBackTarget(
        route = mainBackRoute(),
        pageId = homeSelection.selectedRouteId,
        folderId = (fragmentMap[idBookshelf2] as? BookshelfFragment2)
            ?.takeIf { it.rootBackViewReady && pagePosition == bookshelfPosition() && AppConfig.bookGroupStyle == 1 }
            ?.groupId,
        sidebarEpoch = sideNavigationEpoch
    )

    /** Recompute on actual route mutations. An in-flight callback retains its
     * lease until the native terminal, even if the new route is a system root. */
    internal fun refreshMainRootBack() {
        mainRootBackCallback?.let { callback ->
            if (homeChildNavigation?.isBlocking == true) {
                // NavDisplay is registered after this callback and takes precedence.
                // Keep a fallback only for the pre-attachment/exit interval.
                callback.isEnabled = true
                return
            }
            val target = mainBackTarget()
            val enabled = target.route != MainRootBackRoute.PLATFORM
            mainBackGesture.updateTarget(target, enabled,
                sidebarBackVisual != null && mainPageMotionEnabled())
            renderSidebarBackPreview(mainBackGesture.preview)
            callback.isEnabled = enabled || mainBackGestureInFlight
        }
    }

    private fun commitMainBack(route: MainRootBackRoute) {
        when (route) {
            MainRootBackRoute.SIDEBAR -> closeSideNavigation()
            MainRootBackRoute.TAB -> selectFragmentId(idBookshelf, mainPageMotionEnabled())
            MainRootBackRoute.FOLDER -> (fragmentMap[idBookshelf2] as? BookshelfFragment2)?.back()
            MainRootBackRoute.FOLDER_UNRESOLVED -> Unit
            MainRootBackRoute.DOUBLE_EXIT -> {
                if (System.currentTimeMillis() - exitTime > EXIT_INTERVAL) {
                    toastOnUi(R.string.double_click_exit)
                    exitTime = System.currentTimeMillis()
                } else exitOrBackground()
            }
            MainRootBackRoute.LEGACY_EXIT -> exitOrBackground()
            MainRootBackRoute.BACKGROUND_PLAYBACK -> moveTaskToBack(true)
            MainRootBackRoute.PLATFORM -> Unit
        }
    }

    private fun mainBackEdge(event: BackEventCompat): PredictiveBackEdge = when (event.swipeEdge) {
        BackEventCompat.EDGE_LEFT -> PredictiveBackEdge.LEFT
        BackEventCompat.EDGE_RIGHT -> PredictiveBackEdge.RIGHT
        else -> PredictiveBackEdge.NONE
    }

    private fun sidebarBackGeometry() = binding.run {
        MainSidebarBackGeometry(sideNavigationPanel.left, sideNavigationPanel.top,
            sideNavigationPanel.width, sideNavigationPanel.height, sideNavigationClosedOffset())
    }

    private fun beginSidebarBackVisual() = binding.run {
        val panel = sideNavigationPanel
        val scrim = sideNavigationScrim
        val geometry = sidebarBackGeometry()
        // The existing sidebar open animation owns any unsettled geometry. Back
        // remains available then, but without overriding its animation mid-frame.
        if (!panel.isLaidOut || !panel.isShown || !scrim.isShown ||
            !MainSidebarBackVisual.canStart(geometry, panel.translationX, scrim.alpha)) return@run
        panel.animate().cancel()
        scrim.animate().cancel()
        sidebarBackVisual = MainSidebarBackVisual(
            sideNavigationEpoch, geometry, panel.translationX, scrim.alpha
        )
        panel.addOnLayoutChangeListener(sidebarBackLayoutListener)
    }

    private fun renderSidebarBackPreview(preview: PredictiveBackPreview) {
        val visual = sidebarBackVisual ?: return
        if (!preview.active) {
            clearSidebarBackVisual(restore = true)
            return
        }
        if (!sideNavigationOpen || !isSidebarMode() || visual.epoch != sideNavigationEpoch ||
            visual.geometry != sidebarBackGeometry()) {
            invalidateMainBackGesture()
            return
        }
        val frame = visual.frame(preview.progress)
        // Real underlay: the existing MainGlassContentLayout remains mounted,
        // and the existing full-window scrim remains visible and clickable.
        // No pager, touch/focus ownership, accessibility flags or content mutation.
        binding.sideNavigationPanel.translationX = frame.translationX
        binding.sideNavigationScrim.alpha = frame.scrimAlpha
    }

    private fun clearSidebarBackVisual(restore: Boolean) {
        val visual = sidebarBackVisual ?: return
        sidebarBackVisual = null
        binding.sideNavigationPanel.removeOnLayoutChangeListener(sidebarBackLayoutListener)
        if (restore && sideNavigationOpen && isSidebarMode() && visual.epoch == sideNavigationEpoch) {
            binding.sideNavigationPanel.translationX = visual.openTranslationX
            binding.sideNavigationScrim.alpha = visual.openScrimAlpha
        }
    }

    private fun invalidateMainBackGesture() {
        mainBackGesture.invalidate()
        clearSidebarBackVisual(restore = true)
    }

    private fun exitOrBackground() {
        if (BaseReadAloudService.pause) finish() else moveTaskToBack(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTargetIntent(intent)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        lifecycleScope.launch {
            //隐私协议
            if (!privacyPolicy()) return@launch
            clipboardImportEnabled = true
            scheduleShibbolethImport(500L)
            //版本更新
            upVersion()
            //设置本地密码
            setLocalPassword()
            notifyAppCrash()
            //备份同步
            backupSync()
            //设置回调
            viewModel.setActivityCallback(this@MainActivity)
            //自动更新书源
            binding.viewPagerMain.postDelayed(1000) {
                viewModel.ruleSubsUp()
            }
            //自动更新书籍
            val isAutoRefreshedBook = savedInstanceState?.getBoolean("isAutoRefreshedBook") ?: false
            if (AppConfig.autoRefreshBook && !isAutoRefreshedBook) {
                binding.viewPagerMain.postDelayed(2000) {
                    viewModel.upAllBookToc()
                }
            }
            binding.viewPagerMain.postDelayed(3000) {
                viewModel.postLoad()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (clipboardImportEnabled) {
            scheduleShibbolethImport(500L)
        }
        refreshMainThemeBackground()
        refreshBottomNavigationConfig()
        binding.root.post {
            if (!liquidGlassReady) scheduleLiquidGlassWarmup() else scheduleLiquidGlassSetup()
        }
        if (isSidebarMode()) {
            updateSideGoalHeader()
        }
        refreshMainRootBack()
    }

    override fun onPause() {
        resetFloatingGlassLight()
        invalidateMainBackGesture()
        binding.root.removeCallbacks(shibbolethImportRunnable)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Lifecycle ownership has ended; the native callback is no longer registered.
        mainBackGesture.cancelled()
        mainBackGestureInFlight = false
        clearSidebarBackVisual(restore = true)
        refreshMainRootBack()
    }

    private fun scheduleShibbolethImport(delayMillis: Long) {
        binding.root.removeCallbacks(shibbolethImportRunnable)
        binding.root.postDelayed(shibbolethImportRunnable, delayMillis)
    }

    private fun readShibbolethFromClipboard() {
        if (!clipboardImportEnabled ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            supportFragmentManager.isStateSaved
        ) {
            return
        }
        val text = getClipText()
        if (!ShibbolethCodec.looksLikeCode(text)) {
            rejectedShibbolethHash = null
            return
        }
        val codeText = requireNotNull(text)
        val payload = ShibbolethCodec.decode(codeText).getOrElse {
            notifyRejectedShibboleth(codeText)
            return
        }
        if (payload.isExpired()) {
            rejectedShibbolethHash = null
            clearClip()
            toastOnUi(R.string.shibboleth_expired)
            return
        }
        val dialog = when (payload.type) {
            ShibbolethCodec.BOOK_SOURCE -> ImportBookSourceDialog(payload.url)
            ShibbolethCodec.RSS_SOURCE -> ImportRssSourceDialog(payload.url)
            ShibbolethCodec.DICT_RULE -> ImportDictRuleDialog(payload.url)
            ShibbolethCodec.REPLACE_RULE -> ImportReplaceRuleDialog(payload.url)
            ShibbolethCodec.TOC_RULE -> ImportTxtTocRuleDialog(payload.url)
            ShibbolethCodec.TTS_RULE -> ImportHttpTtsDialog(payload.url)
            else -> {
                notifyRejectedShibboleth(codeText)
                return
            }
        }
        rejectedShibbolethHash = null
        clearClip()
        alert(R.string.shibboleth, R.string.shibboleth_import_confirm) {
            positiveButton(R.string.sure) {
                showDialogFragment(dialog)
            }
            cancelButton()
        }
    }

    private fun notifyRejectedShibboleth(text: String) {
        val hash = text.hashCode()
        if (rejectedShibbolethHash == hash) return
        rejectedShibbolethHash = hash
        toastOnUi(R.string.shibboleth_invalid)
    }

    override fun upBackgroundImage() {
        // The signature includes file identity, mode, crop/blur and fallback color.
        // Repeated configuration/background callbacks no longer decode the same image.
        refreshMainThemeBackground()
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        return handleNavigationItemSelected(item, closeSidebar = true)
    }

    private fun handleNavigationItemSelected(item: MenuItem, closeSidebar: Boolean): Boolean = binding.run {
        when (item.itemId) {
            R.id.menu_bookshelf ->
                selectFragmentId(idBookshelf, usesNativeMainChrome())

            R.id.menu_discovery ->
                selectFragmentId(resolveDiscoveryNavTarget(), true)

            R.id.menu_rss ->
                selectFragmentId(idRss, usesNativeMainChrome())

            R.id.menu_read_record ->
                selectFragmentId(idReadRecord, usesNativeMainChrome())

            R.id.menu_my_config ->
                selectFragmentId(idMy, usesNativeMainChrome())
        }
        if (closeSidebar && isSidebarMode()) {
            closeSideNavigation()
        }
        return false
    }

    private fun selectFragmentId(fragmentId: Int, smoothScroll: Boolean) {
        val position = homeSelection.select(fragmentId) ?: return
        binding.viewPagerMain.setCurrentItem(position, smoothScroll && mainPageMotionEnabled())
        // A repeated selection need not generate a pager callback.
        refreshMainRootBack()
        mainPageRenderOwner?.refresh()
    }

    private fun bookshelfPosition(): Int {
        return realPositions.take(bottomMenuCount).indexOf(idBookshelf)
            .takeIf { it >= 0 }
            ?: 0
    }

    override fun onNavigationItemReselected(item: MenuItem) {
        when (item.itemId) {
            R.id.menu_bookshelf -> {
                if (System.currentTimeMillis() - bookshelfReselected > 300) {
                    bookshelfReselected = System.currentTimeMillis()
                } else {
                    (fragmentMap[getFragmentId(bookshelfPosition())] as? BaseBookshelfFragment)?.gotoTop()
                }
            }

            R.id.menu_discovery -> {
                if (System.currentTimeMillis() - exploreReselected > 300) {
                    exploreReselected = System.currentTimeMillis()
                } else {
                    when (resolveDiscoveryNavTarget()) {
                        idExplore -> (fragmentMap[idExplore] as? ExploreFragment)?.compressExplore()
                        idRss -> (fragmentMap[idRss] as? RssFragment)?.gotoTop()
                    }
                }
            }
        }
    }

    private fun initView(savedInstanceState: Bundle?) = binding.run {
        val savedRoute = savedInstanceState?.takeIf { it.containsKey("main_home_selected_route") }
            ?.getInt("main_home_selected_route")
        val initialPage = savedRoute?.let(homeSelection::select)
            ?: checkNotNull(homeSelection.select(realPositions[resolveHomePagePosition()]))
        viewPagerMain.setEdgeEffectColor(primaryColor)
        homeSelection.project {
            viewPagerMain.offscreenPageLimit = (bottomMenuCount - 1).coerceAtLeast(1)
            viewPagerMain.adapter = adapter
            viewPagerMain.setCurrentItem(initialPage, false)
        }
        mainPageRenderOwner?.refresh()
        viewPagerMain.addOnPageChangeListener(PageChangeCallback())
        bottomNavigationView.setOnNavigationItemSelectedListener(this@MainActivity)
        bottomNavigationView.setOnNavigationItemReselectedListener(this@MainActivity)
        initHomeIconHosts()
        bindSideNavigationButtons()
        bottomNavigationView.menu.findItem(getBottomNavigationItemId(initialPage))?.isChecked = true
        initNativeMainChrome()
        applyBottomNavigationIcons()
        searchButton.setOnClickListener { openMainSearch() }
        sideSearchRow.setOnLongClickListener {
            closeSideNavigation()
            if (AppConfig.aiAssistantEnabled) {
                startActivity(Intent(this@MainActivity, AiChatActivity::class.java))
            } else {
                toastOnUi(R.string.ai_enable_summary)
            }
            true
        }
        searchButton.setOnLongClickListener { openMainAiAssistant() }
        syncLiquidGlassSampleBackground()
        scheduleLiquidGlassWarmup()
        contentContainer.doOnPreDraw {
            liquidGlassReady = true
            scheduleLiquidGlassWarmup()
        }
        bottomNavigationView.doOnLayout {
            updateBottomNavigationIndicator(animate = false)
        }
        sideNavigationPanel.doOnLayout {
            placeSideNavigation(animate = false)
        }
        appDb.bookGroupDao.show.observe(this@MainActivity) {
            sideBookGroups = it
            renderSideBookshelfGroups()
        }
        bottomControls.setOnApplyWindowInsetsListenerCompat { view, windowInsets ->
            val height = windowInsets.navigationBarHeight
            bottomNavigationInset = height
            view.bottomPadding = if (isStandardBottomMode()) 0 else floatingBottomControlsBottomPadding()
            applyBottomNavigationShape(standardMode = isStandardBottomMode())
            windowInsets.inset(0, 0, 0, height)
        }
        sideNavigationPanel.setOnApplyWindowInsetsListenerCompat { view, windowInsets ->
            view.bottomPadding = 0
            val statusTop = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val navigationBottom = windowInsets.navigationBarHeight
            sideNavigationContent.setPadding(
                resources.getDimensionPixelSize(R.dimen.main_sidebar_panel_padding_horizontal),
                resources.getDimensionPixelSize(R.dimen.main_sidebar_header_padding_top) +
                        statusTop + 8.dpToPx(),
                resources.getDimensionPixelSize(R.dimen.main_sidebar_panel_padding_horizontal),
                resources.getDimensionPixelSize(R.dimen.main_sidebar_panel_padding_vertical) +
                        navigationBottom + 8.dpToPx()
            )
            windowInsets
        }
        bindMergedDiscoveryLongClick()
        applyBottomLayoutMode()
    }

    private fun handleTargetIntent(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_TARGET_PAGE) != TARGET_BOOKSHELF) return
        intent.removeExtra(EXTRA_TARGET_PAGE)
        if (homeChildNavigation?.isBlocking == true) {
            pendingHomeBookshelfIntent = true
            return
        }
        binding.viewPagerMain.post {
            openBookshelfPage()
        }
    }

    private fun openBookshelfPage() = binding.run {
        selectFragmentId(idBookshelf, false)
        bottomNavigationView.menu.findItem(R.id.menu_bookshelf)?.isChecked = true
        updateSideNavigationItems()
        if (isSidebarMode() && sideNavigationOpen) {
            closeSideNavigation()
        }
    }

    private fun scheduleLiquidGlassSetup(delayMillis: Long = 0L) {
        if (mainHomeMaterialCandidate || isFinishing || isDestroyed || isSidebarMode()) return
        binding.bottomControls.removeCallbacks(liquidGlassSetupRunnable)
        if (delayMillis > 0L) {
            binding.bottomControls.postDelayed(liquidGlassSetupRunnable, delayMillis)
        } else {
            binding.bottomControls.post(liquidGlassSetupRunnable)
        }
    }

    private fun scheduleLiquidGlassWarmup() {
        if (mainHomeMaterialCandidate || isFinishing || isDestroyed || isSidebarMode()) return
        clearLiquidGlassCallbacks()
        scheduleLiquidGlassSetup()
        liquidGlassWarmupDelays.forEach { delay ->
            val runnable = Runnable {
                if (!isFinishing && !isDestroyed && !isSidebarMode()) {
                    invalidateLiquidGlassSampleTarget()
                    setupLiquidGlass()
                }
            }
            liquidGlassWarmupRunnables.add(runnable)
            binding.bottomControls.postDelayed(runnable, delay)
        }
    }

    private fun clearLiquidGlassCallbacks() = binding.run {
        bottomControls.removeCallbacks(liquidGlassSetupRunnable)
        liquidGlassWarmupRunnables.forEach { bottomControls.removeCallbacks(it) }
        liquidGlassWarmupRunnables.clear()
    }

    private fun resetLiquidGlassBindingState() {
        liquidGlassReady = false
    }

    private fun setupMainBackgroundLayer() {
        binding.contentContainer.setBackgroundColor(MainThemeBackgroundState.signature(this).fallbackColor)
        binding.liquidGlassSampleBackground.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        binding.liquidGlassSampleBackground.setContent {
            MainThemeBackgroundLayer(version = mainBackgroundVersion)
        }
        binding.bottomNavigationWallpaper.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
    }

    private fun invalidateLiquidGlassSampleTarget() = binding.run {
        liquidGlassSampleBackground.invalidate()
        viewPagerMain.invalidate()
        contentContainer.invalidate()
        bottomNavigationGlassView.invalidate()
        bottomNavigationIndicatorGlassView.invalidate()
        searchButtonGlassView.invalidate()
    }

    private fun syncLiquidGlassSampleBackground() = binding.run {
        mainBackgroundVersion += 1
        invalidateLiquidGlassSampleTarget()
    }

    private fun refreshMainThemeBackground(
        force: Boolean = false,
        scheduleWarmup: Boolean = true
    ) {
        val signature = MainThemeBackgroundState.signature(this)
        if (!force && signature == mainBackgroundSignature) {
            return
        }
        mainBackgroundSignature = signature
        binding.contentContainer.setBackgroundColor(signature.fallbackColor)
        super.upBackgroundImage()
        syncLiquidGlassSampleBackground()
        if (scheduleWarmup) {
            binding.root.post {
                if (!liquidGlassReady) scheduleLiquidGlassWarmup() else scheduleLiquidGlassSetup()
            }
        }
    }

    private fun refreshBottomNavigationConfig(scheduleWarmup: Boolean = true) {
        val generation=++bottomNavigationConfigGeneration
        val night=AppConfig.isNightTheme
        val owner=NavigationBarIconConfig.activeDirName(night)
        bottomNavigationConfigJob?.cancel()
        bottomNavigationConfigJob=lifecycleScope.launch {
            val (entry,signature)=withContext(IO) { NavigationBarIconConfig.readCurrentMetadata(night) }
            if(generation!=bottomNavigationConfigGeneration || night!=AppConfig.isNightTheme ||
                !NavigationBarIconConfig.isPublishedCurrent(night,owner,entry) || bottomNavigationConfigSignature==signature) return@launch
            bottomNavigationConfigSignature=signature
            NavigationBarIconConfig.applyResolvedBottomConfig(entry)
            applyBottomNavigationIcons()
            applyBottomLayoutMode()
            if(scheduleWarmup) scheduleLiquidGlassWarmup()
            binding.bottomNavigationView.doOnLayout { updateBottomNavigationIndicator(animate=false) }
        }
    }

    private fun refreshMainTopBars(view: View) {
        if (view is MainTopBarView) {
            view.refreshStyle()
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                refreshMainTopBars(view.getChildAt(index))
            }
        }
    }

    private fun isSidebarMode(): Boolean {
        return AppConfig.bottomBarLayoutMode == "sidebar"
    }

    private fun isStandardBottomMode(): Boolean {
        return AppConfig.bottomBarLayoutMode == "standard"
    }

    private fun isFloatingSearchHidden(): Boolean {
        return AppConfig.bottomBarLayoutMode == "floating" && AppConfig.floatingBottomBarHideSearch
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (mainHomeMaterialCandidate) return super.dispatchTouchEvent(ev)
        updateFloatingGlassLight(ev)
        if (handleSidebarSwipe(ev)) {
            return true
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !handled) resetFloatingGlassLight()
        return handled
    }

    private fun updateFloatingGlassLight(event: MotionEvent) {
        val motionEnabled = usesNativeMainChrome() && !isStandardBottomMode() &&
            mainPageMotionEnabled() && hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val moving = floatingRimGesture.observe(event.actionMasked, event.pointerCount,
            if (event.pointerCount > 0) event.getPointerId(0) else -1, motionEnabled)
        if (!motionEnabled) {
            if (rimMotionWasEnabled) resetFloatingGlassLight()
            return
        }
        rimMotionWasEnabled = true
        val screen = IntArray(2)
        for (shell in arrayOf(binding.bottomNavigationShellOverlay, binding.searchButtonShellOverlay)) {
            val rim = shell.background as? FloatingGlassRimDrawable ?: continue
            if (!moving) {
                rim.moveLight(0f, 0f, false, true)
                continue
            }
            shell.getLocationOnScreen(screen)
            val x = event.rawX - screen[0]
            val y = event.rawY - screen[1]
            rim.moveLight(x, y, shell.isShown && x >= 0f && x <= shell.width && y >= 0f && y <= shell.height, true)
        }
    }

    private fun resetFloatingGlassLight() {
        floatingRimGesture.reset()
        rimMotionWasEnabled = false
        // A window-focus callback can arrive before or after the binding's view
        // lifetime. Only retire the two actual attached shell backgrounds.
        (findViewById<View>(R.id.bottom_navigation_shell_overlay)?.background as? FloatingGlassRimDrawable)?.clearLight()
        (findViewById<View>(R.id.search_button_shell_overlay)?.background as? FloatingGlassRimDrawable)?.clearLight()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) resetFloatingGlassLight()
        mainPageRenderOwner?.refresh()
    }

    private fun handleSidebarSwipe(ev: MotionEvent): Boolean {
        if (!isSidebarMode()) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sidebarDownX = ev.rawX
                sidebarDownY = ev.rawY
                sidebarGestureHandled = false
                val edgeGuard = 28.dpToPx()
                sidebarGestureAllowed = ev.rawX > edgeGuard && ev.rawX < binding.root.width - edgeGuard
            }

            MotionEvent.ACTION_MOVE -> {
                if (!sidebarGestureAllowed) return false
                if (sidebarGestureHandled) return true
                val dx = ev.rawX - sidebarDownX
                val dy = ev.rawY - sidebarDownY
                val absDx = abs(dx)
                val absDy = abs(dy)
                if (absDx < sidebarTouchSlop * 3 || absDx < absDy * 1.35f) return false
                val handled = if (sideNavigationOpen) {
                    if (isSidebarCloseGesture(dx)) {
                        closeSideNavigation()
                        true
                    } else {
                        false
                    }
                } else if (dx != 0f) {
                    openSideNavigation(if (dx < 0f) "end" else "start")
                    true
                } else {
                    false
                }
                if (handled) {
                    cancelChildTouch(ev)
                    sidebarGestureHandled = true
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                sidebarGestureAllowed = false
                if (sidebarGestureHandled) {
                    sidebarGestureHandled = false
                    return true
                }
            }
        }
        return false
    }

    private fun isSidebarCloseGesture(dx: Float): Boolean {
        val gravity = sideNavigationLockedGravity ?: sideNavigationGravity
        return if (gravity == "end") {
            dx > 0f
        } else {
            dx < 0f
        }
    }

    private fun cancelChildTouch(ev: MotionEvent) {
        val cancelEvent = MotionEvent.obtain(ev).apply {
            action = MotionEvent.ACTION_CANCEL
        }
        runCatching {
            binding.contentContainer.dispatchTouchEvent(cancelEvent)
        }
        cancelEvent.recycle()
    }

    private fun applyBottomLayoutMode() = binding.run {
        val sidebarMode = isSidebarMode()
        val standardMode = isStandardBottomMode()
        check(!mainHomeMaterialCandidate || (!sidebarMode && !standardMode && !AppConfig.isEInkMode))
        viewPagerMain.swipeEnabled = !sidebarMode
        if (bottomControls.isVisible && sidebarMode) resetFloatingGlassLight()
        bottomControls.isVisible = !sidebarMode && !mainHomeMaterialCandidate
        sideNavigationPanel.isVisible = sidebarMode
        applyBottomNavigationShape(standardMode)
        updateAiFloatingBall()
        if (sidebarMode) {
            if (!sideNavigationOpen) {
                sideNavigationGravity = AppConfig.bottomBarSidebarGravity
                sideNavigationLockedGravity = null
            }
            bottomIndicatorAnimator.cancel()
            bottomNavigationIndicatorContainer.isVisible = false
            sideNavigationScrim.background = createSideNavigationScrimDrawable()
            sideNavigationPanel.background = createSideNavigationPanelDrawable()
            sideNavigationHeader.background = createSideNavigationHeaderDrawable()
            sideSearchRow.background = createSideNavigationSearchDrawable()
            sideNavAiRow.background = createSideNavigationRowDrawable(false)
            applySideNavigationBackground()
            updateSideGoalHeader()
            updateSideNavigationItems()
            placeSideNavigation(animate = false)
        } else {
            sideNavigationOpen = false
            sideNavigationLockedGravity = null
            sideNavigationPanel.animate().cancel()
            sideNavigationScrim.animate().cancel()
            sideNavigationScrim.visibility = View.GONE
            sideNavigationPanel.visibility = View.GONE
            bottomNavigationView.menu.findItem(getBottomNavigationItemId(pagePosition))?.isChecked = true
        }
    }

    private fun applyBottomNavigationShape(standardMode: Boolean) = binding.run {
        val searchHidden = isFloatingSearchHidden()
        val showSearch = !standardMode && !searchHidden
        if (searchButtonContainer.isVisible != showSearch) resetFloatingGlassLight()
        searchButtonContainer.isVisible = showSearch
        val originalHorizontalPadding = resources.getDimensionPixelSize(R.dimen.main_bottom_nav_horizontal_padding)
        val nativeFloating = !standardMode && usesNativeMainChrome()
        val nativeMiuix = UiDesignPreferences.read(this@MainActivity).engine == UiDesignEngine.MIUIX
        val originalOuterPadding = if (nativeFloating) (if (nativeMiuix) 18 else 12).dpToPx()
            else resources.getDimensionPixelSize(R.dimen.main_bottom_controls_horizontal_padding)
        val searchSize = if (nativeFloating) 56.dpToPx() else resources.getDimensionPixelSize(R.dimen.main_search_button_size)
        val searchGap = if (nativeFloating) 8.dpToPx() else resources.getDimensionPixelSize(R.dimen.main_bottom_bar_gap)
        val floatingSearchWidth = if (searchHidden) 0 else searchSize + searchGap
        searchButtonContainer.layoutParams = searchButtonContainer.layoutParams.apply {
            width = searchSize
            height = searchSize
        }
        val availableWidth = root.width.takeIf { it > 0 } ?: resources.configuration.screenWidthDp.dpToPx()
        val touchBudget = (availableWidth - bottomMenuCount * 48.dpToPx() - (if (standardMode) 0 else floatingSearchWidth)).coerceAtLeast(0)
        val horizontalPadding = if (usesNativeMainChrome()) minOf(originalHorizontalPadding, touchBudget / 2) else originalHorizontalPadding
        val outerPadding = if (usesNativeMainChrome()) minOf(originalOuterPadding, (touchBudget - horizontalPadding * 2).coerceAtLeast(0) / 2) else originalOuterPadding
        val standardContentHeight = resources.getDimensionPixelSize(R.dimen.main_bottom_standard_height).let {
            if (standardMode && usesNativeMainChrome() && UiDesignPreferences.read(this@MainActivity).engine == UiDesignEngine.MATERIAL_EXPRESSIVE)
                maxOf(it, 80.dpToPx()) else it
        }
        val floatingContentHeight = resources.getDimensionPixelSize(R.dimen.main_bottom_bar_height).let {
            if (usesNativeMainChrome()) {
                val labelExtra = (14f * (io.legado.app.base.AppContextWrapper.getFontScale(this@MainActivity) - 1f))
                    .coerceAtLeast(0f).dpToPx()
                maxOf(it, 63.dpToPx() + labelExtra.toInt())
            } else it
        }
        bottomControls.setPadding(
            if (standardMode) 0 else outerPadding,
            bottomControls.paddingTop,
            if (standardMode) 0 else outerPadding,
            if (standardMode) 0 else floatingBottomControlsBottomPadding()
        )
        bottomControls.requestLayout()
        bottomNavigationView.labelVisibilityMode = if (standardMode) {
            NavigationBarView.LABEL_VISIBILITY_UNLABELED
        } else {
            NavigationBarView.LABEL_VISIBILITY_UNLABELED
        }
        bottomNavigationView.itemIconSize = if (standardMode) {
            resources.getDimensionPixelSize(R.dimen.main_bottom_standard_icon_size)
        } else {
            resources.getDimensionPixelSize(R.dimen.main_bottom_nav_icon_size)
        }
        bottomNavigationView.setPadding(
            horizontalPadding,
            0,
            horizontalPadding,
            if (standardMode) bottomNavigationInset else 0
        )
        bottomNavigationView.minimumHeight = if (standardMode) {
            standardContentHeight + bottomNavigationInset
        } else {
            floatingContentHeight
        }
        // Existing View owns system-bar inset; native composables disable their default inset.
        mainNativeChrome.setPadding(horizontalPadding, 0, horizontalPadding, if (standardMode) bottomNavigationInset else 0)
        syncNativeMainChromeVisibility()
        publishMainChromeSnapshot()
        bottomNavigationGlass.layoutParams = bottomNavigationGlass.layoutParams.apply {
            height = if (standardMode) standardContentHeight + bottomNavigationInset else floatingContentHeight
        }
        ConstraintSet().apply {
            clone(bottomControls)
            clear(R.id.bottom_navigation_glass, ConstraintSet.END)
            clear(R.id.bottom_navigation_glass, ConstraintSet.BOTTOM)
            clear(R.id.bottom_navigation_glass, ConstraintSet.TOP)
            if (standardMode) {
                connect(R.id.bottom_navigation_glass, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                setMargin(R.id.bottom_navigation_glass, ConstraintSet.END, 0)
                connect(R.id.bottom_navigation_glass, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
                connect(R.id.bottom_navigation_glass, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            } else if (searchHidden) {
                connect(R.id.bottom_navigation_glass, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                setMargin(R.id.bottom_navigation_glass, ConstraintSet.END, 0)
                connect(R.id.bottom_navigation_glass, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
                connect(R.id.bottom_navigation_glass, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            } else {
                connect(R.id.bottom_navigation_glass, ConstraintSet.END, R.id.search_button_container, ConstraintSet.START)
                setMargin(R.id.bottom_navigation_glass, ConstraintSet.END, searchGap)
                connect(R.id.bottom_navigation_glass, ConstraintSet.BOTTOM, R.id.search_button_container, ConstraintSet.BOTTOM)
                connect(R.id.bottom_navigation_glass, ConstraintSet.TOP, R.id.search_button_container, ConstraintSet.TOP)
            }
            applyTo(bottomControls)
        }
    }

    private fun updateAiFloatingBall(): Unit = binding.run {
        if (!shouldShowAiFloatingBall()) {
            aiFloatingBall?.removeCallbacks(aiFloatingBallAttachRunnable)
            aiFloatingBall?.isVisible = false
            return
        }
        val ball = aiFloatingBall ?: createAiFloatingBall().also {
            aiFloatingBall = it
            it.visibility = View.INVISIBLE
            root.addView(it)
        }
        syncAiFloatingBallIcon(ball)
        showAiFloatingBallWhenReady(ball)
    }

    private fun shouldShowAiFloatingBall(): Boolean {
        return (isStandardBottomMode() || isFloatingSearchHidden()) &&
                AppConfig.aiAssistantEnabled &&
                !isSidebarMode()
    }

    private fun createAiFloatingBall(): FrameLayout {
        val size = resources.getDimensionPixelSize(R.dimen.main_ai_floating_ball_size)
        val iconPadding = resources.getDimensionPixelSize(R.dimen.main_ai_floating_ball_icon_padding)
        return FrameLayout(this).apply {
            elevation = resources.getDimension(R.dimen.main_search_button_elevation)
            background = createSolidBottomShellDrawable(bottomBarCornerRadius, oval = true)
            layoutParams = ConstraintLayout.LayoutParams(size, size)
            descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable=true
            addView(ComposeView(this@MainActivity).apply {
                setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                bindHomeIconHost(this, NavigationBarIconConfig.EXTRA_SEARCH, (size-2*iconPadding).coerceAtLeast(1))
            })
            syncAiFloatingBallIcon(this)
            setOnClickListener {
                if (!aiFloatingBallDragged) {
                    startActivity(Intent(this@MainActivity, AiChatActivity::class.java))
                }
            }
            setOnTouchListener(AiFloatingBallTouchListener(this))
        }
    }

    private fun scheduleAiFloatingBallAttach() {
        aiFloatingBall?.removeCallbacks(aiFloatingBallAttachRunnable)
        aiFloatingBall?.postDelayed(aiFloatingBallAttachRunnable, 3000L)
    }

    private fun showAiFloatingBallWhenReady(ball: View) {
        ball.bringToFront()
        if (placeAiFloatingBall(ball, animate = false, attached = true)) {
            ball.isVisible = true
            scheduleAiFloatingBallAttach()
            return
        }
        ball.visibility = View.INVISIBLE
        binding.root.doOnLayout {
            ball.doOnLayout {
                if (aiFloatingBall === ball && shouldShowAiFloatingBall()) {
                    showAiFloatingBallWhenReady(ball)
                }
            }
        }
    }

    private fun floatingBottomControlsBottomPadding(): Int {
        return if (usesNativeMainChrome() && !isStandardBottomMode())
            maxOf(20.dpToPx(), bottomNavigationInset + 8.dpToPx())
        else bottomNavigationInset + resources.getDimensionPixelSize(R.dimen.main_bottom_controls_bottom_padding)
    }

    private fun placeAiFloatingBall(ball: View, animate: Boolean, attached: Boolean): Boolean = binding.run {
        val parentWidth = root.width
        val parentHeight = root.height
        if (parentWidth <= 0 || parentHeight <= 0 || ball.width <= 0 || ball.height <= 0) return@run false
        val side = getPrefInt(PreferKey.aiFloatingBallSide, 1).coerceIn(0, 1)
        val yPercent = getPrefInt(PreferKey.aiFloatingBallYPercent, 50).coerceIn(8, 92)
        val hiddenOffset = 0f
        val targetX = if (side == 0) -hiddenOffset else parentWidth - ball.width + hiddenOffset
        val safeMargin = resources.getDimensionPixelSize(R.dimen.main_ai_floating_ball_safe_margin)
        val availableHeight = (parentHeight - bottomNavigationInset - ball.height).coerceAtLeast(1)
        val maxY = (parentHeight - bottomNavigationInset - ball.height - safeMargin)
            .coerceAtLeast(safeMargin)
        val targetY = (availableHeight * yPercent / 100f)
            .coerceIn(safeMargin.toFloat(), maxY.toFloat())
        if (animate) {
            ball.animate()
                .x(targetX)
                .y(targetY)
                .setDuration(180L)
                .setInterpolator(bottomGlassPulseInterpolator)
                .start()
        } else {
            ball.x = targetX
            ball.y = targetY
        }
        true
    }

    private inner class AiFloatingBallTouchListener(private val target: View) : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var downX = 0f
        private var downY = 0f

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.removeCallbacks(aiFloatingBallAttachRunnable)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downX = target.x
                    downY = target.y
                    aiFloatingBallDragged = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!aiFloatingBallDragged && (abs(dx) > sidebarTouchSlop || abs(dy) > sidebarTouchSlop)) {
                        aiFloatingBallDragged = true
                    }
                    if (aiFloatingBallDragged) {
                        val parent = binding.root
                        target.x = (downX + dx).coerceIn(0f, (parent.width - target.width).toFloat())
                        val topLimit = 12.dpToPx().toFloat()
                        val bottomLimit = (parent.height - bottomNavigationInset - target.height - 12.dpToPx())
                            .coerceAtLeast(12.dpToPx())
                            .toFloat()
                        target.y = (downY + dy).coerceIn(topLimit, bottomLimit)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (aiFloatingBallDragged) {
                        val side = if (target.x + target.width / 2f < binding.root.width / 2f) 0 else 1
                        val availableHeight = (binding.root.height - bottomNavigationInset - target.height).coerceAtLeast(1)
                        val yPercent = ((target.y / availableHeight) * 100).toInt()
                            .coerceIn(8, 92)
                        putPrefInt(PreferKey.aiFloatingBallSide, side)
                        putPrefInt(PreferKey.aiFloatingBallYPercent, yPercent)
                        placeAiFloatingBall(target, animate = true, attached = false)
                        scheduleAiFloatingBallAttach()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        target.performClick()
                    }
                    return true
                }
            }
            return false
        }
    }

    private fun bindSideNavigationButtons() = binding.run {
        sideNavigationScrim.setOnClickListener {
            closeSideNavigation()
        }
        sideSearchRow.setOnClickListener {
            closeSideNavigation()
            startActivity(Intent(this@MainActivity, SearchActivity::class.java))
        }
        sideNavAiRow.setOnClickListener {
            closeSideNavigation()
            startActivity(Intent(this@MainActivity, AiChatActivity::class.java))
        }
        sideNavigationRowMap().forEach { (itemId, row) ->
            row.setOnClickListener {
                if (itemId == R.id.menu_bookshelf) {
                    sideBookshelfGroupsExpanded = !sideBookshelfGroupsExpanded
                    renderSideBookshelfGroups()
                    return@setOnClickListener
                }
                val menuItem = bottomNavigationView.menu.findItem(itemId) ?: return@setOnClickListener
                if (menuItem.itemId == getBottomNavigationItemId(pagePosition)) {
                    onNavigationItemReselected(menuItem)
                    closeSideNavigation()
                } else {
                    handleNavigationItemSelected(menuItem, closeSidebar = true)
                }
            }
        }
    }

    private fun sideNavigationButtonMap(): Map<Int, ComposeView> = binding.run {
        linkedMapOf(
            R.id.menu_bookshelf to sideNavBookshelf,
            R.id.menu_discovery to sideNavDiscovery,
            R.id.menu_rss to sideNavRss,
            R.id.menu_read_record to sideNavReadRecord,
            R.id.menu_my_config to sideNavMyConfig
        )
    }

    private fun sideNavigationRowMap(): Map<Int, View> = binding.run {
        linkedMapOf(
            R.id.menu_bookshelf to sideNavBookshelfRow,
            R.id.menu_discovery to sideNavDiscoveryRow,
            R.id.menu_rss to sideNavRssRow,
            R.id.menu_read_record to sideNavReadRecordRow,
            R.id.menu_my_config to sideNavMyConfigRow
        )
    }

    private fun sideNavigationTextMap(): Map<Int, TextView> = binding.run {
        linkedMapOf(
            R.id.menu_bookshelf to sideNavBookshelfText,
            R.id.menu_discovery to sideNavDiscoveryText,
            R.id.menu_rss to sideNavRssText,
            R.id.menu_read_record to sideNavReadRecordText,
            R.id.menu_my_config to sideNavMyConfigText
        )
    }

    private fun updateSideNavigationItems() = binding.run {
        val selectedItemId = getBottomNavigationItemId(pagePosition)
        homeIconSelectedMenu=selectedItemId
        homeIconUiRevision++
        val mergedDiscovery = isDiscoveryRssMerged()
        sideNavigationButtonMap().forEach { (itemId, button) ->
            val menuItem = bottomNavigationView.menu.findItem(itemId)
            val visible = menuItem?.isVisible == true && !(mergedDiscovery && itemId == R.id.menu_rss)
            sideNavigationRowMap()[itemId]?.isVisible = visible
            button.isVisible = visible
            button.isSelected = itemId == selectedItemId
            val title = sideNavigationTitle(itemId, menuItem?.title)
            sideNavigationRowMap()[itemId]?.contentDescription = title
            button.isEnabled = menuItem?.isEnabled == true
            sideNavigationRowMap()[itemId]?.isEnabled = menuItem?.isEnabled == true
            sideNavigationTextMap()[itemId]?.let {
                it.text = title
                it.applyUiTitleTypeface(this@MainActivity)
            }
            sideNavigationRowMap()[itemId]?.background = createSideNavigationRowDrawable(itemId == selectedItemId)
        }
        sideNavBookshelfGroups.isVisible = sideBookshelfGroupsExpanded &&
                bottomNavigationView.menu.findItem(R.id.menu_bookshelf)?.isVisible == true
        sideNavAiRow.isVisible = AppConfig.aiAssistantEnabled
        sideNavAiRow.contentDescription = getString(R.string.side_nav_assistant)
        sideNavAiText.text = getString(R.string.side_nav_assistant)
        sideNavAiText.applyUiTitleTypeface(this@MainActivity)
    }

    private fun sideNavigationTitle(itemId: Int, fallback: CharSequence?): CharSequence {
        return when (itemId) {
            R.id.menu_read_record -> getString(R.string.side_nav_stats)
            else -> fallback ?: ""
        }
    }

    private fun renderSideBookshelfGroups() {
        binding.run {
        sideNavBookshelfGroups.removeAllViews()
        val visible = sideBookshelfGroupsExpanded &&
                isSidebarMode() &&
                bottomNavigationView.menu.findItem(R.id.menu_bookshelf)?.isVisible == true &&
                sideBookGroups.isNotEmpty()
        sideNavBookshelfGroups.isVisible = visible
        if (!visible) return@run
        val savedIndex = AppConfig.saveTabPosition.coerceAtLeast(0)
        sideBookGroups.forEachIndexed { index, group ->
            sideNavBookshelfGroups.addView(createSideBookshelfGroupRow(group, index == savedIndex))
        }
        }
    }

    private fun createSideBookshelfGroupRow(group: BookGroup, selected: Boolean): View {
        return TextView(this).apply {
            text = group.groupName
            textSize = 15f
            applyUiTitleTypeface(this@MainActivity)
            setTextColor(
                if (selected) {
                    this@MainActivity.primaryTextColor
                } else {
                    this@MainActivity.secondaryTextColor
                }
            )
            maxLines = 1
            includeFontPadding = false
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = android.view.Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(14.dpToPx(), 0, 14.dpToPx(), 0)
            background = createSideNavigationGroupDrawable(selected)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                44.dpToPx()
            ).apply {
                bottomMargin = 6.dpToPx()
            }
            setOnClickListener {
                switchToBookshelfGroup(group)
                closeSideNavigation()
            }
        }
    }

    private fun switchToBookshelfGroup(group: BookGroup) {
        val index = sideBookGroups.indexOfFirst { it.groupId == group.groupId }
        if (index >= 0) {
            AppConfig.saveTabPosition = index
        }
        selectFragmentId(idBookshelf, false)
        binding.root.post {
            if (homeSelection.selectedRouteId != idBookshelf) return@post
            when (val fragment = fragmentMap[getFragmentId(bookshelfPosition())]) {
                is BookshelfFragment1 -> fragment.switchToGroupId(group.groupId)
                is BookshelfFragment2 -> fragment.switchToGroupId(group.groupId)
            }
        }
    }

    private fun placeSideNavigation(animate: Boolean) {
        if (!isSidebarMode()) return
        // A genuine layout/route change, not a gesture frame, owns placement.
        // Do not let the old gesture commit after this invalidates its geometry.
        if (sidebarBackVisual != null) invalidateMainBackGesture()
        binding.run {
            sideNavigationPanel.animate().cancel()
            updateSideNavigationPanelWidth()
            if (sideNavigationPanel.width == 0) {
                sideNavigationPanel.doOnLayout { placeSideNavigation(animate) }
                return@run
            }
            applySideNavigationEdge(sideNavigationGravity)
            val closedOffset = sideNavigationClosedOffset()
            val target = if (sideNavigationOpen) 0f else closedOffset.toFloat()
            if (animate) {
                animateSideNavigationScrim(sideNavigationOpen)
                sideNavigationPanel.animate()
                    .translationX(target)
                    .setDuration(220L)
                    .setInterpolator(bottomGlassPulseInterpolator)
                    .start()
            } else {
                sideNavigationPanel.translationX = target
                sideNavigationScrim.alpha = if (sideNavigationOpen) 1f else 0f
                sideNavigationScrim.isVisible = sideNavigationOpen
            }
        }
    }

    private fun applySideNavigationEdge(gravity: String) = binding.run {
        val fromEnd = gravity == "end"
        (sideNavigationPanel.layoutParams as? ConstraintLayout.LayoutParams)?.let {
            it.startToStart = ConstraintSet.PARENT_ID
            it.endToEnd = ConstraintSet.PARENT_ID
            it.startToEnd = ConstraintLayout.LayoutParams.UNSET
            it.endToStart = ConstraintLayout.LayoutParams.UNSET
            it.horizontalBias = if (fromEnd) 1f else 0f
            sideNavigationPanel.layoutParams = it
        }
    }

    private fun sideNavigationClosedOffset(): Int = binding.run {
        if (sideNavigationGravity == "end") {
            sideNavigationPanel.width + 14.dpToPx()
        } else {
            -sideNavigationPanel.width - 14.dpToPx()
        }
    }

    private fun updateSideNavigationPanelWidth() = binding.run {
        val rootWidth = root.width
        val rootHeight = root.height
        if (rootWidth <= 0 || rootHeight <= 0) return@run
        val percent = if (rootWidth > rootHeight) 0.33f else 0.66f
        (sideNavigationPanel.layoutParams as? ConstraintLayout.LayoutParams)?.let {
            if (it.matchConstraintPercentWidth != percent) {
                it.matchConstraintPercentWidth = percent
                sideNavigationPanel.layoutParams = it
            }
        }
        applySideNavigationBackground()
    }

    private fun applySideNavigationSurface() = binding.run {
        sideNavigationPanel.background = createSideNavigationPanelDrawable()
        sideNavigationHeader.background = createSideNavigationHeaderDrawable()
        sideSearchRow.background = createSideNavigationSearchDrawable()
        updateSideNavigationItems()
    }

    private fun clearSideNavigationBackground(cancelLoading: Boolean = true) = binding.run {
        if (cancelLoading) {
            sideNavigationBackgroundJob?.cancel()
            sideNavigationBackgroundJob = null
            sideNavigationBackgroundLoadingKey = null
        }
        sideNavigationBackgroundKey = null
        sideNavigationBackground.setImageDrawable(null)
        sideNavigationBackground.isVisible = false
        sideNavigationBackgroundBitmap?.takeIf { !it.isRecycled }?.recycle()
        sideNavigationBackgroundBitmap = null
        applySideNavigationSurface()
    }

    private fun applySideNavigationBackground() = binding.run {
        val path = NavigationBarIconConfig.publishedSidebarBackgroundPath(AppConfig.isNightTheme)
        if (path.isNullOrBlank()) {
            clearSideNavigationBackground()
            return@run
        }
        val targetWidth = sideNavigationPanel.width.takeIf { it > 0 } ?: root.width
        val targetHeight = sideNavigationPanel.height.takeIf { it > 0 } ?: root.height
        if (targetWidth <= 0 || targetHeight <= 0) {
            applySideNavigationSurface()
            return@run
        }
        val cacheKey = "$path@$targetWidth@$targetHeight"
        sideNavigationBackgroundBitmap?.takeIf {
            sideNavigationBackgroundKey == cacheKey && !it.isRecycled
        }?.let { bitmap ->
            sideNavigationBackground.setImageBitmap(bitmap)
            sideNavigationBackground.isVisible = true
            applySideNavigationSurface()
            return@run
        }
        if (sideNavigationBackgroundLoadingKey == cacheKey) {
            applySideNavigationSurface()
            return@run
        }
        sideNavigationBackgroundJob?.cancel()
        sideNavigationBackgroundLoadingKey = cacheKey
        if (sideNavigationBackgroundKey != cacheKey) {
            sideNavigationBackground.setImageDrawable(null)
            sideNavigationBackground.isVisible = false
        }
        applySideNavigationSurface()
        sideNavigationBackgroundJob = lifecycleScope.launch {
            val bitmap = withContext(IO) {
                kotlin.runCatching {
                    BitmapUtils.decodeBitmap(path, targetWidth.coerceAtLeast(1), targetHeight.coerceAtLeast(1))
                }.getOrNull()
            }
            if (sideNavigationBackgroundLoadingKey != cacheKey ||
                NavigationBarIconConfig.publishedSidebarBackgroundPath(AppConfig.isNightTheme) != path ||
                isFinishing ||
                isDestroyed
            ) {
                bitmap?.takeIf { !it.isRecycled }?.recycle()
                return@launch
            }
            sideNavigationBackgroundLoadingKey = null
            sideNavigationBackgroundKey = cacheKey
            sideNavigationBackgroundBitmap?.takeIf { it !== bitmap && !it.isRecycled }?.recycle()
            sideNavigationBackgroundBitmap = bitmap
            if (bitmap == null) {
                sideNavigationBackground.setImageDrawable(null)
                sideNavigationBackground.isVisible = false
            } else {
                sideNavigationBackground.setImageBitmap(bitmap)
                sideNavigationBackground.isVisible = true
            }
            applySideNavigationSurface()
        }
    }

    private fun updateSideGoalHeader() {
        lifecycleScope.launch {
            val goalConfig = ReadRecordWidgetStore.loadGoalConfig()
            val todayTime = withContext(IO) {
                appDb.readRecordDailyDao.get(java.time.LocalDate.now().toString())?.readTime ?: 0L
            }
            val todayText = formatSideReadDuration(todayTime)
            binding.sideGoalAvatar.loadReadRecordAvatar(goalConfig.avatar)
            binding.sideGoalUserName.text = goalConfig.userName?.takeIf { it.isNotBlank() }
                ?: getString(R.string.read_record_goal_card)
            binding.sideGoalToday.text = getString(R.string.read_record_goal_today, todayText)
            binding.sideGoalUserName.applyUiTitleTypeface(this@MainActivity)
            binding.sideGoalToday.typeface = this@MainActivity.uiTypeface()
        }
    }

    private fun formatSideReadDuration(duration: Long): String {
        val totalMinutes = (duration / DateUtils.MINUTE_IN_MILLIS).toInt()
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours > 0 && minutes > 0 -> {
                "${getString(R.string.duration_hour, hours)} ${getString(R.string.duration_minute, minutes)}"
            }

            hours > 0 -> getString(R.string.duration_hour, hours)
            else -> getString(R.string.duration_minute, minutes)
        }
    }

    private fun animateSideNavigationScrim(show: Boolean) = binding.run {
        sideNavigationScrim.animate().cancel()
        if (show) {
            sideNavigationScrim.alpha = 0f
            sideNavigationScrim.isVisible = true
            sideNavigationScrim.animate()
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(bottomGlassPulseInterpolator)
                .start()
        } else {
            sideNavigationScrim.animate()
                .alpha(0f)
                .setDuration(160L)
                .setInterpolator(bottomGlassPulseInterpolator)
                .withEndAction {
                    if (!sideNavigationOpen) {
                        sideNavigationScrim.isVisible = false
                    }
                }
                .start()
        }
    }

    private fun openSideNavigation(gravity: String) {
        if (!isSidebarMode()) return
        if (sideNavigationOpen) return
        sideNavigationGravity = gravity.takeIf { it == "end" } ?: "start"
        sideNavigationLockedGravity = sideNavigationGravity
        binding.sideNavigationPanel.background = createSideNavigationPanelDrawable()
        binding.sideNavigationPanel.animate().cancel()
        updateSideNavigationPanelWidth()
        applySideNavigationEdge(sideNavigationGravity)
        // Claim the sidebar route before waiting for geometry; a back committed
        // during that first layout must close it, not leave the app.
        sideNavigationOpen = true
        binding.sideNavigationPanel.isVisible = true
        binding.sideNavigationPanel.doOnLayout {
            if (!sideNavigationOpen || !isSidebarMode()) return@doOnLayout
            applySideNavigationEdge(sideNavigationGravity)
            binding.sideNavigationPanel.translationX = sideNavigationClosedOffset().toFloat()
            placeSideNavigation(animate = true)
        }
    }

    private fun closeSideNavigation() {
        if (!sideNavigationOpen) return
        sideNavigationOpen = false
        placeSideNavigation(animate = true)
        sideNavigationLockedGravity = null
    }

    private fun setupLiquidGlass() {
        if (mainHomeMaterialCandidate) return
        binding.run {
            bottomNavigationGlassView.onGlassReadyChanged = null
            searchButtonGlassView.onGlassReadyChanged = null
            if (mainChromeSnapshot.liquidLensReady && !liquidMainChromeReady())
                mainChromeSnapshot = mainChromeSnapshot.copy(liquidLensReady = false)
            val standardMode = isStandardBottomMode()
            val nativeFloating = usesNativeMainChrome() && !standardMode
            if (!nativeFloating || !mainPageMotionEnabled()) resetFloatingGlassLight()
            val nativeMiuix = UiDesignPreferences.read(this@MainActivity).engine == UiDesignEngine.MIUIX
            val targetRadius = (if (nativeMiuix) 26f else 31f).dpToPx()
            val bottomPillRadius = if (nativeFloating) minOf(measuredPillRadius(bottomNavigationGlass, targetRadius), targetRadius)
                else measuredPillRadius(bottomNavigationGlass, bottomBarCornerRadius)
            val searchPillRadius = measuredPillRadius(searchButtonContainer, searchButtonCornerRadius)
            val indicatorPillRadius = measuredPillRadius(
                bottomNavigationIndicatorContainer,
                bottomIndicatorCornerRadius
            )
            if (nativeFloating) {
                applyFloatingGlassOutline(bottomNavigationGlass, bottomPillRadius)
                applyFloatingGlassOutline(searchButtonContainer, searchPillRadius)
            } else {
                bottomNavigationGlass.outlineProvider = ViewOutlineProvider.BACKGROUND
                searchButtonContainer.outlineProvider = ViewOutlineProvider.BACKGROUND
            }
            if (AppConfig.isEInkMode) {
                bottomNavigationWallpaper.visibility=View.GONE
                bottomNavigationGlassView.visibility = android.view.View.GONE
                bottomNavigationIndicatorContainer.visibility = android.view.View.GONE
                bottomNavigationIndicatorGlassView.visibility = android.view.View.GONE
                searchButtonGlassView.visibility = android.view.View.GONE
                bottomNavigationShellOverlay.visibility = android.view.View.VISIBLE
                searchButtonShellOverlay.visibility = if (standardMode) android.view.View.GONE else android.view.View.VISIBLE
                bottomNavigationShellOverlay.replaceMainRimBackground(if (standardMode) {
                    createEInkBottomShellDrawable(cornerRadius=0f,oval=false)
                } else {
                    createEInkBottomShellDrawable(
                        cornerRadius = bottomPillRadius,
                        oval = false
                    )
                })
                searchButtonShellOverlay.replaceMainRimBackground(createEInkBottomShellDrawable(
                    cornerRadius = searchPillRadius,
                    oval = true
                ))
                bottomNavigationView.setBackgroundColor(Color.TRANSPARENT)
                searchButton.setBackgroundColor(Color.TRANSPARENT)
                syncSearchButtonTint()
                return
            }
            val navProfile = UiDesignPreferences.readGlassSurface(this@MainActivity, UiGlassSurface.MAIN_NAV)
            val effectAllowed = if (nativeFloating) UiDesignPreferences.isGlassHardwareAllowed(this@MainActivity) &&
                navProfile.strength != UiGlassBlurStrength.OFF && navProfile.opacityPercent < 100
                else UiGlassPolicy.allowed(this@MainActivity)
            val effectMode = if (effectAllowed) AppConfig.bottomBarEffectMode else "solid"
            if (standardMode) {
                bottomNavigationGlassView.visibility = android.view.View.GONE
                bottomNavigationIndicatorGlassView.visibility = android.view.View.GONE
                searchButtonGlassView.visibility = android.view.View.GONE
                searchButtonShellOverlay.visibility = android.view.View.GONE
                bottomNavigationShellOverlay.isVisible = true
                bottomNavigationIndicatorContainer.isVisible = !usesNativeMainChrome()
                bottomNavigationIndicatorContainer.alpha = 1f
                bottomNavigationIndicatorContainer.scaleX = 1f
                bottomNavigationIndicatorContainer.scaleY = 1f
                bottomNavigationShellOverlay.replaceMainRimBackground(createStandardBottomShellDrawable())
                renderStandardBottomWallpaper()
                bottomNavigationView.setBackgroundColor(Color.TRANSPARENT)
                syncSearchButtonTint()
                bottomNavigationIndicatorOverlay.background =
                    createSolidBottomIndicatorDrawable(indicatorPillRadius)
                updateBottomNavigationIndicator(animate = false)
                return
            }
            bottomNavigationWallpaper.isVisible = false
            if (effectMode == "solid") {
                resetFloatingGlassLight()
                bottomNavigationGlassView.visibility = android.view.View.GONE
                bottomNavigationIndicatorGlassView.visibility = android.view.View.GONE
                searchButtonGlassView.visibility = android.view.View.GONE
                bottomNavigationShellOverlay.isVisible = true
                searchButtonShellOverlay.isVisible = !standardMode
                bottomNavigationIndicatorContainer.isVisible = !usesNativeMainChrome()
                bottomNavigationIndicatorContainer.alpha = 1f
                bottomNavigationIndicatorContainer.scaleX = 1f
                bottomNavigationIndicatorContainer.scaleY = 1f
                bottomNavigationShellOverlay.replaceMainRimBackground(createSolidBottomShellDrawable(
                    cornerRadius = bottomPillRadius,
                    oval = false
                ))
                searchButtonShellOverlay.replaceMainRimBackground(createSolidBottomShellDrawable(
                    cornerRadius = searchPillRadius,
                    oval = true
                ))
                bottomNavigationView.setBackgroundColor(Color.TRANSPARENT)
                if (!standardMode) searchButton.setBackgroundColor(Color.TRANSPARENT)
                syncSearchButtonTint()
                bottomNavigationIndicatorOverlay.background =
                    createSolidBottomIndicatorDrawable(indicatorPillRadius)
                updateBottomNavigationIndicator(animate = false)
                return
            }
            bottomNavigationIndicatorContainer.isVisible = !usesNativeMainChrome()
            bottomNavigationIndicatorContainer.alpha = 0f
            bottomNavigationIndicatorContainer.scaleX = 0.82f
            bottomNavigationIndicatorContainer.scaleY = 0.82f
            bottomNavigationShellOverlay.isVisible = true
            searchButtonShellOverlay.isVisible = !standardMode
            bottomNavigationView.setBackgroundColor(Color.TRANSPARENT)
            if (!standardMode) searchButton.setBackgroundResource(R.drawable.bg_main_search_button)
            syncSearchButtonTint()
            bottomNavigationGlassView.visibility = android.view.View.VISIBLE
            bottomNavigationIndicatorGlassView.visibility = if (usesNativeMainChrome()) View.GONE else View.VISIBLE
            searchButtonGlassView.visibility = if (standardMode) android.view.View.GONE else android.view.View.VISIBLE
            val glassLevel = when (effectMode) {
                "frosted" -> bottomBarOpacityLevel(AppConfig.frostedGlassLevel)
                else -> bottomBarOpacityLevel(AppConfig.liquidGlassLevel)
            }
            val frostedMode = effectMode == "frosted"
            // Background blur strength is independent of the existing bar
            // transparency/opacity and frosted-vs-liquid material choice.
            val blurStrength = if (nativeFloating) navProfile.strength else UiDesignPreferences.readGlassBlur(this@MainActivity)
            val blurRadius = (blurStrength.blurDp * if (frostedMode) 1.35f else 1f).dpToPx()
            val tintAlpha = if (nativeFloating) {
                // The rim contributes a little light tint separately. Keep the broad
                // sampled source visible while the user controls its material tint.
                (navProfile.opacityPercent / 100f - .08f).coerceIn(0f, .92f)
            } else if (frostedMode) {
                0.05f + glassLevel * 0.10f
            } else {
                0.02f + glassLevel * 0.05f
            }
            val dispersion = if (frostedMode) {
                (0.10f + glassLevel * 0.12f).coerceAtMost(0.28f)
            } else {
                (0.28f + glassLevel * 0.25f).coerceAtMost(0.55f)
            }
            val refractionHeight = if (frostedMode) {
                (14f + glassLevel * 8f).dpToPx()
            } else {
                (24f + glassLevel * 12f).dpToPx()
            }
            val refractionOffset = if (frostedMode) {
                (26f + glassLevel * 16f).dpToPx()
            } else {
                (50f + glassLevel * 22f).dpToPx()
            }
            bottomNavigationShellOverlay.replaceMainRimBackground(if (bottomNavigationGlassView.glassReady)
                createLiquidGlassShellDrawable(glassLevel, bottomPillRadius, oval = false, selected = false)
            else createSolidBottomShellDrawable(bottomPillRadius, oval = false))
            searchButtonShellOverlay.replaceMainRimBackground(if (searchButtonGlassView.glassReady)
                createLiquidGlassShellDrawable(glassLevel, searchPillRadius, oval = true, selected = false)
            else createSolidBottomShellDrawable(searchPillRadius, oval = true))
            bottomNavigationIndicatorOverlay.background = createLiquidGlassShellDrawable(
                glassLevel = glassLevel,
                cornerRadius = indicatorPillRadius,
                oval = false,
                selected = true
            )
            if (!liquidGlassReady || !contentContainer.isLaidOut || !bottomControls.isLaidOut) {
                contentContainer.doOnPreDraw {
                    liquidGlassReady = true
                    scheduleLiquidGlassSetup(delayMillis = 32L)
                }
                return
            }
            bottomNavigationGlassView.onGlassReadyChanged = { ready ->
                bottomNavigationShellOverlay.replaceMainRimBackground(if (ready) createLiquidGlassShellDrawable(
                    glassLevel, bottomPillRadius, oval = false, selected = false
                ) else createSolidBottomShellDrawable(bottomPillRadius, oval = false))
                mainChromeSnapshot = mainChromeSnapshot.copy(liquidLensReady = liquidMainChromeReady(),
                    lensDepthDp = UiDesignPreferences.readGlassBlur(this@MainActivity).lensDp)
            }
            mainChromeSnapshot = mainChromeSnapshot.copy(liquidLensReady = liquidMainChromeReady(),
                lensDepthDp = blurStrength.lensDp)
            searchButtonGlassView.onGlassReadyChanged = { ready ->
                searchButtonShellOverlay.replaceMainRimBackground(if (ready) createLiquidGlassShellDrawable(
                    glassLevel, searchPillRadius, oval = true, selected = false
                ) else createSolidBottomShellDrawable(searchPillRadius, oval = true))
            }
            // When waiting for layout/driver, preserve the readable solid shell.
            if (!bottomNavigationGlassView.glassReady) bottomNavigationShellOverlay.replaceMainRimBackground(
                createSolidBottomShellDrawable(bottomPillRadius, oval = false))
            if (!searchButtonGlassView.glassReady) searchButtonShellOverlay.replaceMainRimBackground(
                createSolidBottomShellDrawable(searchPillRadius, oval = true))
            setupLiquidGlassView(
                liquidGlassView = bottomNavigationGlassView,
                cornerRadius = bottomPillRadius,
                refractionHeight = refractionHeight,
                refractionOffset = refractionOffset,
                blurRadius = blurRadius,
                dispersion = dispersion,
                tintAlpha = tintAlpha,
                elasticEnabled = true,
                touchEffectEnabled = true,
                pixelSafePill = true,
                captureStrength = blurStrength,
                materialTintColor = if (nativeFloating) bottomBackground else Color.WHITE
            )
            if (!standardMode) {
                setupLiquidGlassView(
                    liquidGlassView = searchButtonGlassView,
                    cornerRadius = searchPillRadius,
                    refractionHeight = refractionHeight,
                    refractionOffset = refractionOffset,
                    blurRadius = blurRadius,
                    dispersion = (dispersion + 0.04f).coerceAtMost(1f),
                    tintAlpha = tintAlpha,
                    elasticEnabled = true,
                    touchEffectEnabled = true,
                    pixelSafePill = false,
                    captureStrength = blurStrength,
                    materialTintColor = if (nativeFloating) bottomBackground else Color.WHITE
                )
            }
            if (!usesNativeMainChrome()) setupLiquidGlassView(
                liquidGlassView = bottomNavigationIndicatorGlassView,
                cornerRadius = indicatorPillRadius,
                refractionHeight = (refractionHeight * 0.9f).coerceAtLeast(16f.dpToPx()),
                refractionOffset = (refractionOffset * 0.72f).coerceAtLeast(46f.dpToPx()),
                blurRadius = (blurRadius * 0.78f).coerceAtLeast(5f.dpToPx()),
                dispersion = (dispersion + 0.08f).coerceAtMost(1f),
                tintAlpha = (tintAlpha + 0.05f).coerceAtMost(0.28f),
                elasticEnabled = true,
                touchEffectEnabled = true,
                pixelSafePill = false
            )
        }
    }

    private fun refreshAppearanceKit() = binding.root.run {
        removeCallbacks(appearanceRefreshRunnable)
        post(appearanceRefreshRunnable)
    }

    private fun refreshAppearanceKitNow() = binding.run {
        if (mainHomeMaterialCandidate && !mainHomeMaterialFixture) {
            mainHomeTopOwner.invalidate()
            mainHomeTopSnapshot = null
            mainHomeTopRevision++
        }
        bottomNavigationConfigSignature = ""
        refreshBottomNavigationConfig(scheduleWarmup=false)
        bottomNavigationView.menu.clear()
        bottomNavigationView.inflateMenu(R.menu.main_bnv)
        applyBottomNavigationIcons()
        upBottomMenu()
        refreshMainThemeBackground(force = true, scheduleWarmup = false)
        applyBottomLayoutMode()
        refreshMainTopBars(root)
        updateAiFloatingBall()
        scheduleLiquidGlassWarmup()
        bottomNavigationView.doOnLayout {
            updateBottomNavigationIndicator(animate = false)
        }
    }

    private fun syncAiFloatingBallIcon(ball: View) {
        // The one Compose icon host reads the current immutable asset receipt.
        homeIconUiRevision++
    }

    private fun actualHomeIconKey(menuId: Int): String = if(menuId==R.id.menu_discovery && isDiscoveryRssMerged() &&
        resolveDiscoveryNavTarget()==idRss) "rss" else homeMenuIconKey(menuId)

    private fun homeIconTint(selected: Boolean): Int {
        val colors=binding.bottomNavigationView.createThemeColorStateList()
        val state=if(selected) intArrayOf(android.R.attr.state_checked,android.R.attr.state_selected) else intArrayOf()
        return colors.getColorForState(state,colors.defaultColor)
    }

    private fun bindHomeIconHost(view: ComposeView,key: String,extentPx: Int,menuId: Int? = null) {
        view.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isFocusable=false
        view.isFocusableInTouchMode=false
        view.isClickable=false
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        view.setContent {
            LegadoComposeTheme {
                val active=rememberHomeMenuHostVisible(view)
                if(!active) return@LegadoComposeTheme
                val selected=menuId!=null && homeIconSelectedMenu==menuId
                val iconState=remember(homeIconUiRevision,selected) {
                    Triple(menuId?.let(::actualHomeIconKey) ?: key,view.isEnabled,homeIconTint(selected))
                }
                val extent=with(LocalDensity.current) { extentPx.toDp() }
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                    HomeMenuIconView(homeMenuIconSpec(iconState.first,homeMenuIconAssets),extent,selected,iconState.second,
                        ComposeColor(iconState.third),active=active)
                }
            }
        }
    }

    private fun initHomeIconHosts() = binding.run {
        val sideExtent=(resources.getDimensionPixelSize(R.dimen.main_sidebar_item_icon_size)-
            2*resources.getDimensionPixelSize(R.dimen.main_sidebar_item_icon_padding)).coerceAtLeast(1)
        (sideNavigationRowMap().values + listOf(sideNavAiRow,sideSearchRow,searchButton))
            .filterIsInstance<ViewGroup>().forEach {
                it.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
                it.isFocusable=true
            }
        sideNavigationButtonMap().forEach { (id,view) -> bindHomeIconHost(view,homeMenuIconKey(id),sideExtent,id) }
        bindHomeIconHost(sideNavAi,"ai",sideExtent)
        bindHomeIconHost(sideSearchButton,NavigationBarIconConfig.EXTRA_SEARCH,
            (resources.getDimensionPixelSize(R.dimen.main_sidebar_search_icon_size)-
                2*resources.getDimensionPixelSize(R.dimen.main_sidebar_search_icon_padding)).coerceAtLeast(1))
        if (!mainHomeMaterialCandidate) bindHomeIconHost(searchButtonIcon,NavigationBarIconConfig.EXTRA_SEARCH,
            resources.getDimensionPixelSize(R.dimen.main_search_button_icon_size))
    }

    private fun refreshHomeMenuIconAssets() {
        val generation=++homeIconLoadGeneration
        val night=AppConfig.isNightTheme
        homeIconLoadJob?.cancel()
        val owner=night to NavigationBarIconConfig.activeDirName(night)
        val prior=lastHomeIconSnapshot
        // Explicit event invalidates every mutable legacy path before IO.
        // A retained immutable receipt requires the exact still-published
        // config/generation/owner and a hash-derived address, not filename alone.
        homeMenuIconAssets=if(prior!=null)retainedHomeMenuIconAssets(prior.assets,prior.managedKeys,
            homeIconOwner==owner && NavigationBarIconConfig.isCurrentMenuIconSnapshot(prior)) else emptyMap()
        homeIconOwner=owner
        publishMainChromeSnapshot()
        homeIconLoadJob=lifecycleScope.launch {
            val snapshot=try { NavigationBarIconConfig.snapshotCurrentMenuIcons(this@MainActivity,night) }
                catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
                catch(_:Exception) { null }
            if(generation==homeIconLoadGeneration && night==AppConfig.isNightTheme && owner==homeIconOwner) {
                if(snapshot!=null && NavigationBarIconConfig.isCurrentMenuIconSnapshot(snapshot)) {
                    lastHomeIconSnapshot=snapshot
                    homeMenuIconAssets=snapshot.assets
                } else {
                    lastHomeIconSnapshot=null
                    homeMenuIconAssets=emptyMap()
                }
                publishMainChromeSnapshot()
            }
        }
    }

    private class FloatingGlassOutline(var radius: Float) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
            outline.alpha = .65f
        }
    }

    private fun applyFloatingGlassOutline(view: View, radius: Float) {
        val old = view.outlineProvider as? FloatingGlassOutline
        if (old == null) view.outlineProvider = FloatingGlassOutline(radius)
        else if (old.radius != radius) old.radius = radius else return
        view.invalidateOutline()
    }

    private fun measuredPillRadius(view: View, fallback: Float): Float {
        val width = view.width.takeIf { it > 0 } ?: return fallback
        val height = view.height.takeIf { it > 0 } ?: return fallback
        return min(width, height) / 2f
    }

    private fun applyBottomNavigationIcons() = binding.run {
        // The hidden native Menu owns logical destinations only.
        val menu=bottomNavigationView.menu
        for(index in 0 until menu.size()) menu.getItem(index).icon=null
        bottomNavigationView.restoreThemeIconTint()
        refreshHomeMenuIconAssets()
        updateSideNavigationItems()
        syncSearchButtonTint()
        publishMainChromeSnapshot()
    }

    private fun syncSearchButtonTint() {
        homeIconUiRevision++
    }

    private fun createSolidBottomShellDrawable(cornerRadius: Float, oval: Boolean): GradientDrawable {
        val config = NavigationBarIconConfig.publishedCurrentEntry(AppConfig.isNightTheme).config
        val baseColor = bottomBackground
        val alpha = standardBottomBarOpacityLevel(config.opacity)
        return GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!oval) {
                this.cornerRadius = cornerRadius
            }
            setColor(AppColorUtils.withAlpha(baseColor, alpha))
            bottomBarBorderColor(config)?.let { setStroke(1.dpToPx(), it) }
        }
    }

    private fun createStandardBottomShellDrawable(): Drawable {
        val config = NavigationBarIconConfig.publishedCurrentEntry(AppConfig.isNightTheme).config
        val baseColor = bottomBackground
        val alpha = standardBottomBarOpacityLevel(config.opacity)
        // Never touch the user's explicit solid mode, bar opacity, wallpaper, or e-ink.
        // Static material only: no backdrop renderer, new bitmap, sampling, or animation.
        val tints = binding.bottomNavigationView.itemIconTintList
        val material = if (alpha == 1f && AppConfig.bottomBarEffectMode != "solid" &&
            UiGlassPolicy.materialAllowed(AppConfig.isEInkMode, UiDesignPreferences.read(this).glass) &&
            NavigationBarIconConfig.publishedBottomWallpaperPath(AppConfig.isNightTheme).isNullOrBlank() &&
            tints != null) {
            UiGlassPolicy.staticMaterial(baseColor or 0xff000000.toInt(), baseColor, primaryColor)
                .takeIf { m -> listOf(primaryTextColor, secondaryTextColor, tints.defaultColor,
                    tints.getColorForState(intArrayOf(android.R.attr.state_checked), tints.defaultColor))
                    .all { m.contrast(it) >= 4.5 } }
        } else null
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 0f
            if (material != null) {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(material.highlight, material.surface)
            } else setColor(AppColorUtils.withAlpha(baseColor, alpha))
            (bottomBarBorderColor(config) ?: material?.edge)?.let { setStroke(1.dpToPx(), it) }
        }
    }

    private fun renderStandardBottomWallpaper() = binding.run {
        val config = NavigationBarIconConfig.publishedCurrentEntry(AppConfig.isNightTheme).config
        val alpha = standardBottomBarOpacityLevel(config.opacity)
        val wallpaper = NavigationBarIconConfig.publishedBottomWallpaperPath(AppConfig.isNightTheme)
            ?.let(::File)
            ?.takeIf { it.isFile && it.canRead() }
        bottomNavigationWallpaper.isVisible = wallpaper != null
        bottomNavigationWallpaper.setContent {
            ComposeThemeImageLayer(
                state = ComposeThemeImageState(
                    file = wallpaper,
                    animated = wallpaper?.extension.equals("gif", ignoreCase = true),
                    alpha = alpha,
                    fallbackColor = Color.TRANSPARENT
                )
            )
        }
    }

    private fun bottomBarOpacityLevel(value: Int): Float {
        return (value.coerceIn(0, 100) / 200f).coerceIn(0f, 0.5f)
    }

    private fun standardBottomBarOpacityLevel(value: Int): Float {
        return (value.coerceIn(0, 100) / 100f).coerceIn(0f, 1f)
    }

    private fun createEInkBottomShellDrawable(cornerRadius: Float, oval: Boolean): GradientDrawable {
        val baseColor = bottomBackground
        return GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!oval) {
                this.cornerRadius = cornerRadius
            }
            setColor(baseColor or 0xff000000.toInt())
            setStroke(1.dpToPx(), AppColorUtils.withAlpha(
                if(AppColorUtils.isColorLight(baseColor)) Color.BLACK else Color.WHITE,0.42f))
        }
    }

    private fun createSolidBottomIndicatorDrawable(cornerRadius: Float = bottomIndicatorCornerRadius): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            setColor(primaryColor)
        }
    }

    private fun createSideNavigationScrimDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            setColor(AppColorUtils.withAlpha(Color.BLACK, 0.42f))
        }
    }

    private fun createSideNavigationHeaderDrawable(): GradientDrawable {
        val baseColor = bottomBackground
        val isLight = AppColorUtils.isColorLight(baseColor)
        val surface = if (binding.sideNavigationBackground.isVisible) {
            AppColorUtils.withAlpha(
                if (AppConfig.isNightTheme) Color.BLACK else Color.WHITE,
                if (AppConfig.isNightTheme) 0.20f else 0.42f
            )
        } else {
            AppColorUtils.blendColors(
                baseColor,
                if (isLight) Color.WHITE else Color.BLACK,
                if (isLight) 0.34f else 0.16f
            )
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiCorner.panelRadius(this@MainActivity)
            setColor(surface)
            setStroke(
                1.dpToPx(),
                AppColorUtils.withAlpha(
                    if (isLight) Color.BLACK else Color.WHITE,
                    if (binding.sideNavigationBackground.isVisible) 0.06f else 0.10f
                )
            )
        }
    }

    private fun createSideNavigationSearchDrawable(): GradientDrawable {
        val searchSurfaceColor = if (AppConfig.isNightTheme) {
            AppColorUtils.withAlpha(Color.rgb(52, 52, 56), 0.42f)
        } else {
            AppColorUtils.withAlpha(Color.rgb(120, 120, 128), 0.22f)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiCorner.searchRadius(18f)
            setColor(searchSurfaceColor)
            setStroke(0, Color.TRANSPARENT)
        }
    }

    private fun createSideNavigationPanelDrawable(): GradientDrawable {
        val baseColor = bottomBackground
        val hasWallpaper = binding.sideNavigationBackground.isVisible
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 0f
            setColor(if (hasWallpaper) Color.TRANSPARENT else baseColor)
            if (hasWallpaper) {
                setStroke(0, Color.TRANSPARENT)
            } else {
                setStroke(
                    1.dpToPx(),
                    AppColorUtils.withAlpha(
                        if (AppColorUtils.isColorLight(baseColor)) Color.BLACK else Color.WHITE,
                        0.12f
                    )
                )
            }
        }
    }

    private fun createSideNavigationRowDrawable(selected: Boolean): Drawable {
        val baseColor = bottomBackground
        val isLight = AppColorUtils.isColorLight(baseColor)
        val fill = if (selected) {
            if (binding.sideNavigationBackground.isVisible) {
                AppColorUtils.withAlpha(
                    if (AppConfig.isNightTheme) Color.BLACK else Color.WHITE,
                    if (AppConfig.isNightTheme) 0.18f else 0.34f
                )
            } else {
                if (AppConfig.isNightTheme) {
                    AppColorUtils.withAlpha(Color.rgb(52, 52, 56), 0.46f)
                } else {
                    AppColorUtils.withAlpha(Color.rgb(120, 120, 128), 0.20f)
                }
            }
        } else {
            Color.TRANSPARENT
        }
        return InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiCorner.actionRadius(this@MainActivity)
                setColor(fill)
                setStroke(0, Color.TRANSPARENT)
            },
            4.dpToPx(),
            5.dpToPx(),
            4.dpToPx(),
            5.dpToPx()
        )
    }

    private fun createSideNavigationGroupDrawable(selected: Boolean): Drawable {
        val fill = if (selected) {
            if (AppConfig.isNightTheme) {
                AppColorUtils.withAlpha(Color.rgb(52, 52, 56), 0.42f)
            } else {
                AppColorUtils.withAlpha(Color.rgb(120, 120, 128), 0.18f)
            }
        } else {
            Color.TRANSPARENT
        }
        return InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiCorner.actionRadius(this@MainActivity)
                setColor(fill)
                setStroke(0, Color.TRANSPARENT)
            },
            12.dpToPx(),
            0,
            12.dpToPx(),
            0
        )
    }

    private fun createLiquidGlassShellDrawable(
        glassLevel: Float,
        cornerRadius: Float,
        oval: Boolean,
        selected: Boolean
    ): Drawable {
        val baseColor = bottomBackground
        val isLight = AppColorUtils.isColorLight(baseColor)
        val surfaceColor = if (isLight) Color.WHITE else Color.rgb(22, 24, 28)
        val fallbackBoost = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) 0.08f else 0f
        // Let the real refraction remain visible. The overlay is only an illuminated
        // material rim on top of an active renderer, not a substitute for backdrop blur.
        val startAlpha = (0.12f + glassLevel * 0.11f + fallbackBoost).coerceIn(0f, 0.31f)
        val centerAlpha = (0.03f + glassLevel * 0.05f + fallbackBoost * 0.65f).coerceIn(0f, 0.16f)
        val endAlpha = (0.06f + glassLevel * 0.07f + fallbackBoost * 0.45f).coerceIn(0f, 0.21f)
        val selectedBoost = if (selected) 0.05f else 0f
        val strokeAlpha = (0.55f + glassLevel * 0.2f + selectedBoost).coerceIn(0f, 0.85f)
        val material = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                AppColorUtils.withAlpha(surfaceColor, startAlpha + selectedBoost),
                AppColorUtils.withAlpha(surfaceColor, centerAlpha + selectedBoost),
                AppColorUtils.withAlpha(surfaceColor, endAlpha + selectedBoost)
            )
        ).apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!oval) {
                setCornerRadius(cornerRadius)
            }
            setStroke(
                1.2f.dpToPx().toInt().coerceAtLeast(1),
                bottomBarBorderColor() ?: AppColorUtils.withAlpha(Color.WHITE, strokeAlpha)
            )
        }
        // Only called for a ready navigation/search renderer. The old non-native
        // selection indicator keeps its original independent material behavior.
        return if (selected) material else FloatingGlassRimDrawable(material, cornerRadius, oval, 2f.dpToPx())
    }

    private fun bottomBarBorderColor(
        config: NavigationBarIconConfig.Config = NavigationBarIconConfig.publishedCurrentEntry(AppConfig.isNightTheme).config
    ): Int? {
        val color = config.borderColor ?: return null
        return AppColorUtils.withAlpha(color, config.borderAlpha.coerceIn(0, 100) / 100f)
    }

    private fun setupLiquidGlassView(
        liquidGlassView: StableLiquidGlassView,
        cornerRadius: Float,
        refractionHeight: Float,
        refractionOffset: Float,
        blurRadius: Float,
        dispersion: Float,
        tintAlpha: Float,
        elasticEnabled: Boolean,
        touchEffectEnabled: Boolean,
        pixelSafePill: Boolean = false,
        captureStrength: UiGlassBlurStrength = UiDesignPreferences.readGlassBlur(this),
        materialTintColor: Int = Color.WHITE,
    ) {
        liquidGlassView.setCapturePolicy(captureStrength.intervalMs, captureStrength.capturePixels)
        liquidGlassView.bind(binding.contentContainer)
        liquidGlassView.setCornerRadius(cornerRadius)
        liquidGlassView.setRefractionHeight(refractionHeight)
        liquidGlassView.setRefractionOffset(refractionOffset)
        liquidGlassView.setDispersion(dispersion)
        liquidGlassView.setBlurRadius(blurRadius)
        liquidGlassView.setTintAlpha(tintAlpha)
        liquidGlassView.setTintColorRed(Color.red(materialTintColor) / 255f)
        liquidGlassView.setTintColorGreen(Color.green(materialTintColor) / 255f)
        liquidGlassView.setTintColorBlue(Color.blue(materialTintColor) / 255f)
        liquidGlassView.setDraggableEnabled(false)
        liquidGlassView.setElasticEnabled(elasticEnabled)
        liquidGlassView.setTouchEffectEnabled(touchEffectEnabled)
        liquidGlassView.setPixelSafePillEnabled(pixelSafePill)
        liquidGlassView.isClickable = false
        liquidGlassView.isFocusable = false
        liquidGlassView.invalidate()
    }

    private fun updateBottomNavigationIndicator(animate: Boolean) {
        if (usesNativeMainChrome()) {
            binding.bottomNavigationIndicatorContainer.visibility = View.GONE
            return
        }
        if (isSidebarMode()) return
        if (AppConfig.isEInkMode) return
        val menuView = binding.bottomNavigationView.getChildAt(0) as? ViewGroup ?: return
        val itemView = findBottomNavigationItemView(menuView, getBottomNavigationItemId(pagePosition))
            ?: return
        val indicator = binding.bottomNavigationIndicatorContainer
        val standardMode = isStandardBottomMode()
        val targetWidth = if (standardMode) {
            bottomIndicatorWidth
        } else {
            minOf(
                bottomIndicatorWidth,
                (itemView.width - 16.dpToPx()).coerceAtLeast(42.dpToPx())
            )
        }
        val targetHeight = if (standardMode) {
            resources.getDimensionPixelSize(R.dimen.main_bottom_indicator_height)
        } else {
            resources.getDimensionPixelSize(R.dimen.main_bottom_indicator_height)
        }
        indicator.layoutParams = indicator.layoutParams.apply {
            width = targetWidth
            height = targetHeight
        }
        val baseX = binding.bottomNavigationView.x + menuView.x + itemView.x
        val targetX = baseX + (itemView.width - targetWidth) / 2f
        val targetY = if (standardMode) {
            binding.bottomNavigationView.y + menuView.y + itemView.y + (itemView.height - targetHeight) / 2f
        } else {
            (binding.bottomNavigationGlass.height - targetHeight).coerceAtLeast(0) / 2f
        }
        indicator.y = targetY
        if (!animate || !indicator.isLaidOut) {
            indicator.x = targetX
            playBottomNavigationIndicatorAnimation(animate = false)
            return
        }
        val startX = indicator.x
        bottomIndicatorAnimator.cancel()
        bottomIndicatorAnimator.removeAllUpdateListeners()
        bottomIndicatorAnimator.setFloatValues(startX, targetX)
        bottomIndicatorAnimator.addUpdateListener { animator ->
            indicator.x = animator.animatedValue as Float
        }
        bottomIndicatorAnimator.start()
        playBottomNavigationIndicatorAnimation(animate = true)
    }

    private fun playBottomNavigationIndicatorAnimation(animate: Boolean) {
        if (isSidebarMode()) return
        if (AppConfig.isEInkMode) return
        val indicator = binding.bottomNavigationIndicatorContainer
        indicator.removeCallbacks(hideBottomIndicatorRunnable)
        indicator.animate().cancel()
        indicator.isVisible = true
        if (!animate) {
            indicator.alpha = 1f
            indicator.scaleX = 1f
            indicator.scaleY = 1f
        } else {
            indicator.alpha = 0.94f
            indicator.scaleX = 0.90f
            indicator.scaleY = 1.08f
            indicator.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(OvershootInterpolator(0.78f))
                .start()
            binding.bottomNavigationGlass.animate()
                .scaleX(1.01f)
                .scaleY(1.02f)
                .setDuration(120L)
                .withEndAction {
                    binding.bottomNavigationGlass.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(bottomGlassPulseInterpolator)
                        .start()
                }
                .start()
        }
        indicator.postDelayed(hideBottomIndicatorRunnable, 780L)
    }

    private fun findBottomNavigationItemView(menuView: ViewGroup, itemId: Int): View? {
        for (index in 0 until menuView.childCount) {
            val child = menuView.getChildAt(index)
            if (child.id == itemId && child.visibility == View.VISIBLE) {
                return child
            }
        }
        var visibleIndex = 0
        for (index in 0 until menuView.childCount) {
            val child = menuView.getChildAt(index)
            if (child.visibility == View.VISIBLE) {
                if (visibleIndex == pagePosition) return child
                visibleIndex++
            }
        }
        return null
    }

    private fun getBottomNavigationItemId(position: Int): Int {
        return when (realPositions[position]) {
            idBookshelf -> R.id.menu_bookshelf
            idExplore -> R.id.menu_discovery
            idRss -> if (isDiscoveryRssMerged()) {
                R.id.menu_discovery
            } else {
                R.id.menu_rss
            }
            idReadRecord -> R.id.menu_read_record
            else -> R.id.menu_my_config
        }
    }

    private fun resolveDiscoveryNavTarget(): Int {
        val showDiscovery = MainBottomNavConfig.isVisible(MainBottomNavConfig.KEY_DISCOVERY)
        val showRss = MainBottomNavConfig.isVisible(MainBottomNavConfig.KEY_RSS)
        if (!isDiscoveryRssMerged()) {
            return when {
                showDiscovery -> idExplore
                showRss -> idRss
                else -> idExplore
            }
        }
        return if (AppConfig.mergedDiscoveryRssTarget == "rss") idRss else idExplore
    }

    private fun toggleMergedDiscoveryNavTarget() {
        if (!isDiscoveryRssMerged()) return
        AppConfig.mergedDiscoveryRssTarget =
            if (resolveDiscoveryNavTarget() == idRss) "explore" else "rss"
        upBottomMenu()
        selectFragmentId(resolveDiscoveryNavTarget(), mainPageMotionEnabled())
    }

    private fun bindMergedDiscoveryLongClick() {
        mergedDiscoveryLongClickView?.setOnLongClickListener(null)
        mergedDiscoveryLongClickView=null
    }

    private fun isDiscoveryRssMerged(): Boolean {
        return false
    }

    /**
     * 用户隐私与协议
     */
    private suspend fun privacyPolicy(): Boolean = suspendCancellableCoroutine sc@{ block ->
        if (LocalConfig.privacyPolicyOk) {
            block.resume(true)
            return@sc
        }
        val privacyPolicy = String(assets.open("privacyPolicy.md").readBytes())
        alert(getString(R.string.privacy_policy), privacyPolicy) {
            positiveButton(R.string.agree) {
                LocalConfig.privacyPolicyOk = true
                block.resume(true)
            }
            negativeButton(R.string.refuse) {
                finish()
                block.resume(false)
            }
        }
    }

    /**
     * 版本更新日志
     */
    private suspend fun upVersion() = suspendCancellableCoroutine sc@{ block ->
        if (LocalConfig.versionCode == appInfo.versionCode) {
            if (AppConfig.autoUpdateVariant) {
                if (LocalConfig.lastCheckUpdate + 24.hours.inWholeMilliseconds < System.currentTimeMillis()) {
                    AppUpdate.preferredUpdate.check(lifecycleScope)
                        .onSuccess {
                            showDialogFragment(
                                UpdateDialog(it)
                            )
                        }.onError {
                            if (!AppUpdate.isLatestVersionError(it)) {
                                showDialogFragment(
                                    TextDialog(
                                        getString(R.string.check_update),
                                        it.localizedMessage ?: getString(R.string.check_update),
                                        TextDialog.Mode.TEXT
                                    )
                                )
                            }
                        }
                    LocalConfig.lastCheckUpdate = System.currentTimeMillis()
                }
            }
            block.resume(null)
            return@sc
        }
        LocalConfig.versionCode = appInfo.versionCode
        if (LocalConfig.isFirstOpenApp) {
            val help = String(assets.open("web/help/md/appHelp.md").readBytes())
            val dialog = TextDialog(getString(R.string.help), help, TextDialog.Mode.MD)
            dialog.setOnDismissListener {
                block.resume(null)
            }
            showDialogFragment(dialog)
        } else if (!BuildConfig.DEBUG) {
            val log = String(assets.open("updateLog.md").readBytes())
            val dialog = TextDialog(getString(R.string.update_log), log, TextDialog.Mode.MD)
            dialog.setOnDismissListener {
                block.resume(null)
            }
            showDialogFragment(dialog)
        } else {
            block.resume(null)
        }
    }

    /**
     * 设置本地密码
     */
    private suspend fun setLocalPassword() = suspendCancellableCoroutine sc@{ block ->
        if (LocalConfig.password != null) {
            block.resume(null)
            return@sc
        }
        alert(R.string.set_local_password, R.string.set_local_password_summary) {
            val editTextBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "password"
            }
            customView {
                editTextBinding.root
            }
            onDismiss {
                block.resume(null)
            }
            okButton {
                LocalConfig.password = editTextBinding.editView.text.toString()
            }
            cancelButton {
                LocalConfig.password = ""
            }
        }
    }

    private fun notifyAppCrash() {
        if (!LocalConfig.appCrash || BuildConfig.DEBUG) {
            return
        }
        LocalConfig.appCrash = false
        alert(getString(R.string.draw), "检测到阅读发生了崩溃，是否打开崩溃日志以便报告问题？") {
            yesButton {
                showDialogFragment<CrashLogsDialog>()
            }
            noButton()
        }
    }

    /**
     * 备份同步
     */
    private fun backupSync() {
        if (!AppConfig.autoCheckNewBackup) {
            return
        }
        lifecycleScope.launch {
            val lastBackupFile =
                withContext(IO) { AppCloudStorage.lastBackup().getOrNull() } ?: return@launch
            if (lastBackupFile.lastModify - LocalConfig.lastBackup > DateUtils.MINUTE_IN_MILLIS) {
                val entry=lastBackupFile.backupEntry ?: return@launch
                alert(R.string.restore, R.string.webdav_after_local_restore_confirm) {
                    cancelButton()
                    okButton {
                        BackupRestoreFlow.launch(this@MainActivity,supportFragmentManager,this@MainActivity) {
                            AppCloudStorage.fetchRestore(entry)
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("main_home_selected_route", homeSelection.selectedRouteId)
        outState.putBoolean("main_home_about_open", homeChildNavigation?.isAboutOpen == true)
        outState.putBoolean("main_home_child_pending_bookshelf", pendingHomeBookshelfIntent)
        if (AppConfig.autoRefreshBook) {
            outState.putBoolean("isAutoRefreshedBook", true)
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // ViewPager retains its adapter/Fragment saved state, but its saved
        // numeric cursor must not override the logical HOME route on reorder.
        homeSelection.project {
            super.onRestoreInstanceState(savedInstanceState)
            binding.viewPagerMain.setCurrentItem(pagePosition, false)
        }
        binding.bottomNavigationView.menu.findItem(getBottomNavigationItemId(pagePosition))?.isChecked = true
        publishMainChromeSnapshot()
        updateSideNavigationItems()
        refreshMainRootBack()
        mainPageRenderOwner?.refresh()
    }

    override fun onDestroy() {
        mainPageOwnerClosed = true
        pendingMainPageObservers.toList().forEach { it.close() }
        pendingMainForegroundSlots.toList().forEach { it.close() }
        pendingMainFirstDrawGates.toList().forEach { it.close() }
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(mainPageFragmentLifecycle)
        mainPageRenderOwner?.close()
        mainPageRenderOwner = null
        mainHomeForegroundOwner?.close()
        mainHomeForegroundOwner = null
        mainHomeForegroundPlane?.let { binding.root.removeView(it) }
        mainHomeForegroundPlane = null
        mainHomeForegroundPresentation = MainHomeForegroundPresentation(emptyList(), false)
        mainHomeNativeTopRegions = emptyList()
        mainHomeNativeTopHandlesForTest = emptyMap()
        mainHomeDockOpticsProbeForTest = null
        mainHomeTopOwner.invalidate()
        mainHomeTopSnapshot = null
        if (mainHomeMaterialCandidate) {
            binding.contentContainer.setRouteSourceDamageObserver(null)
            mainHomeMaterialHandlesForTest = emptyMap()
            mainHomeFixtureNativeView = null
        }
        resetFloatingGlassLight()
        invalidateMainBackGesture()
        mainBackGestureInFlight = false
        defaultSharedPreferences.unregisterOnSharedPreferenceChangeListener(mainRootBackPreferenceListener)
        mainRootBackCallback?.remove()
        mainRootBackCallback = null
        aiFloatingBall?.removeCallbacks(aiFloatingBallAttachRunnable)
        binding.root.removeCallbacks(appearanceRefreshRunnable)
        clearLiquidGlassCallbacks()
        resetLiquidGlassBindingState()
        clearSideNavigationBackground()
        homeIconLoadGeneration++
        homeIconLoadJob?.cancel()
        super.onDestroy()
        Coroutine.async {
            BookHelp.clearInvalidCache()
        }
        Backup.autoBack(this)
    }

    /**
     * 如果重启太快fragment不会重建,这里更新一下书架的排序
     */
    override fun recreate() {
        if (!beginThemeSafeRecreate()) return
        try {
            (fragmentMap[getFragmentId(bookshelfPosition())] as? BaseBookshelfFragment)?.run {
                upSort()
            }
            super.recreate()
        } catch (failure: RuntimeException) {
            themeSafeRecreateFailed()
            throw failure
        }
    }

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { refreshMainRootBack() }
        viewModel.onUpBooksLiveData.observe(this) {
            mainChromeBadgeCount = it
            publishMainChromeSnapshot()
        }
        observeEvent<String>(EventBus.RECREATE) { event ->
            if (!shouldHandleThemeRecreateEvent(event)) return@observeEvent
            if (!ThemeModeTransitionGate.canHotApply(event, renderedEInkMode, AppConfig.isEInkMode)) {
                // E-ink switches the legacy/native shell. Package/restore events may
                // change layout structure and still legitimately require a rebuild.
                recreate()
            } else {
                applyCommittedModeTheme()
                refreshBottomNavigationConfig(scheduleWarmup = false)
                refreshMainThemeBackground(scheduleWarmup = false)
                refreshMainTopBars(binding.root)
                // Offscreen tabs are retained by the pager. Refresh their legacy
                // chrome, not the Fragment/adapter, so tab/scroll/content stay put.
                fragmentMap.values.toList().forEach { fragment ->
                    when (fragment) {
                        is RssFragment -> fragment.refreshThemeChrome()
                        is ReadRecordFragment -> fragment.refreshThemeChrome()
                        else -> Unit
                    }
                }
                applyBottomNavigationIcons()
                syncNativeMainChromeVisibility()
                publishMainChromeSnapshot()
                updateAiFloatingBall()
                // Warm-up is a first-layout recovery path, not a four-pass theme animation.
                clearLiquidGlassCallbacks()
                scheduleLiquidGlassSetup()
            }
        }
        observeEvent<Boolean>(EventBus.NAVIGATION_BAR_CHANGED) {
            if (it == AppConfig.isNightTheme) {
                refreshAppearanceKit()
            }
        }
        observeEvent<Boolean>(EventBus.TOP_BAR_CHANGED) {
            if (it == AppConfig.isNightTheme) {
                refreshAppearanceKit()
            }
        }
        observeEvent<Boolean>(EventBus.MAIN_APPEARANCE_KIT_CHANGED) {
            refreshAppearanceKit()
        }
        observeEvent<Boolean>(EventBus.NOTIFY_MAIN) {
            refreshAppearanceKit()
            if (it) {
                binding.root.post {
                    selectFragmentId(realPositions[resolveHomePagePosition().coerceIn(0, bottomMenuCount - 1)], false)
                }
            }
        }
        observeEvent<String>(PreferKey.threadCount) {
            viewModel.upPool()
        }
    }

    private fun upBottomMenu() {
        mainPagerScrollActive = false
        mainChromeSnapshot = mainChromeSnapshot.copy(pagerProgress = null)
        val visibleItems = MainBottomNavConfig.visibleItems()
        val mergedDiscovery = isDiscoveryRssMerged()
        // Rebuild the physical pager catalogue under one logical selection.
        // notifyDataSetChanged may synchronously emit an obsolete position.
        val target = homeSelection.replaceRoutes(visibleItems.map { item ->
            checkNotNull(MainBottomNavConfig.spec(item.key)).fragmentId
        })
        homeSelection.project {
            rebuildBottomNavigationMenu(binding.bottomNavigationView.menu, visibleItems, mergedDiscovery)
            adapter.notifyDataSetChanged()
            if (binding.viewPagerMain.adapter != null) {
                binding.viewPagerMain.offscreenPageLimit = (bottomMenuCount - 1).coerceAtLeast(1)
                binding.viewPagerMain.setCurrentItem(target, false)
            }
        }
        refreshMainRootBack()
        mainPageRenderOwner?.refresh()
        binding.bottomNavigationView.menu.findItem(getBottomNavigationItemId(target))?.isChecked = true
        applyBottomNavigationIcons()
        applyMergedDiscoveryIcon()
        publishMainChromeSnapshot()
        binding.bottomNavigationView.post {
            bindMergedDiscoveryLongClick()
            updateSideNavigationItems()
            updateBottomNavigationIndicator(animate = false)
        }
    }

    private fun rebuildBottomNavigationMenu(
        menu: Menu,
        visibleItems: List<MainBottomNavConfig.ItemState>,
        mergedDiscovery: Boolean
    ) {
        menu.clear()
        val addedKeys = hashSetOf<String>()
        visibleItems.forEachIndexed { index, item ->
            val itemKey = if (mergedDiscovery &&
                (item.key == MainBottomNavConfig.KEY_DISCOVERY || item.key == MainBottomNavConfig.KEY_RSS)
            ) {
                MainBottomNavConfig.KEY_DISCOVERY
            } else {
                item.key
            }
            if (!addedKeys.add(itemKey)) return@forEachIndexed
            val spec = MainBottomNavConfig.spec(itemKey) ?: return@forEachIndexed
            menu.add(0, spec.menuId, index, spec.titleRes)
        }
        if (mergedDiscovery) {
            val item = menu.findItem(R.id.menu_discovery) ?: return
            if (resolveDiscoveryNavTarget() == idRss) {
                item.setTitle(R.string.rss)
            } else {
                item.setTitle(R.string.discovery)
            }
        }
    }

    private fun applyMergedDiscoveryIcon() {
        binding.run {
        if (!isDiscoveryRssMerged()) return@run
        // Compose resolves the merged route glyph using the current logical target.
        publishMainChromeSnapshot()
        }
    }

    fun selectAdjacentMainPage(direction: Int): Boolean {
        val target = (pagePosition + direction).coerceIn(0, bottomMenuCount - 1)
        if (target == pagePosition) return false
        selectFragmentId(realPositions[target], mainPageMotionEnabled())
        return true
    }

    private fun resolveHomePagePosition(): Int {
        val visiblePositions = realPositions.take(bottomMenuCount)
        val fallback = bookshelfPosition()
        val target = when (AppConfig.defaultHomePage) {
            "explore" -> visiblePositions.indexOf(idExplore).takeIf { it >= 0 }
                ?: visiblePositions.indexOf(resolveDiscoveryNavTarget()).takeIf { it >= 0 }
            "rss" -> visiblePositions.indexOf(idRss).takeIf { it >= 0 }
                ?: visiblePositions.indexOf(resolveDiscoveryNavTarget()).takeIf { it >= 0 }
            "my" -> visiblePositions.indexOf(idMy).takeIf { it >= 0 }
            else -> fallback
        }
        return target ?: fallback
    }

    private fun getFragmentId(position: Int): Int {
        val id = realPositions[position]
        if (id == idBookshelf) {
            return if (AppConfig.bookGroupStyle == 1) idBookshelf2 else idBookshelf1
        }
        return id
    }

    private inner class PageChangeCallback : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageScrollStateChanged(state: Int) {
            mainPagerScrollActive = state != ViewPager.SCROLL_STATE_IDLE
            if (!mainPagerScrollActive) mainChromeSnapshot = mainChromeSnapshot.copy(pagerProgress = null)
        }
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (homeSelection.isProjecting || !mainPagerScrollActive || !usesNativeMainChrome() || position !in 0 until bottomMenuCount) return
            val next = (position + 1).coerceAtMost(bottomMenuCount - 1)
            val progress = MainChromeNavigationPolicy.progress(getBottomNavigationItemId(position), getBottomNavigationItemId(next), positionOffset)
            // Do not allocate new Drawable snapshots on every frame.
            if (mainChromeSnapshot.pagerProgress != progress) {
                mainChromeSnapshot = mainChromeSnapshot.copy(pagerProgress = progress)
            }
        }

        override fun onPageSelected(position: Int) {
            if (!homeSelection.acceptPagerSelection(position, binding.viewPagerMain.currentItem)) return
            refreshMainRootBack()
            mainPageRenderOwner?.refresh()
            binding.bottomNavigationView.menu.findItem(getBottomNavigationItemId(position))?.isChecked = true
            publishMainChromeSnapshot()
            updateSideNavigationItems()
            updateBottomNavigationIndicator(animate = true)
            scheduleLiquidGlassWarmup()
        }

    }

    @Suppress("DEPRECATION")
    private inner class TabFragmentPageAdapter(fm: FragmentManager) :
        FragmentStatePagerAdapter(fm, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        private fun getId(position: Int): Int {
            return getFragmentId(position)
        }

        override fun getItemPosition(any: Any): Int {
            val position = (any as MainFragmentInterface).position
                ?.takeIf { it in 0 until bottomMenuCount }
                ?: return POSITION_NONE
            val fragmentId = getId(position)
            if ((fragmentId == idBookshelf1 && any is BookshelfFragment1)
                || (fragmentId == idBookshelf2 && any is BookshelfFragment2)
                || (fragmentId == idExplore && any is ExploreFragment)
                || (fragmentId == idRss && any is RssFragment)
                || (fragmentId == idReadRecord && any is ReadRecordFragment)
                || (fragmentId == idMy && any is MyFragment)
            ) {
                return POSITION_UNCHANGED
            }
            return POSITION_NONE
        }

        override fun getItem(position: Int): Fragment {
            return when (getId(position)) {
                idBookshelf1 -> BookshelfFragment1(position)
                idBookshelf2 -> BookshelfFragment2(position)
                idExplore -> ExploreFragment(position)
                idRss -> RssFragment(position)
                idReadRecord -> ReadRecordFragment(position)
                else -> MyFragment(position)
            }
        }

        override fun getCount(): Int {
            return bottomMenuCount
        }

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            var fragment = super.instantiateItem(container, position) as Fragment
            if (fragment.isCreated && getItemPosition(fragment) == POSITION_NONE) {
                destroyItem(container, position, fragment)
                fragment = super.instantiateItem(container, position) as Fragment
            }
            fragmentMap[getId(position)] = fragment
            refreshMainRootBack()
            return fragment
        }

    }

    override fun openImportUi(type:Int, source: String) {
        when (type) {
            0 -> showDialogFragment(
                ImportBookSourceDialog(source)
            )
            1 -> showDialogFragment(
                ImportRssSourceDialog(source)
            )
            2 -> showDialogFragment(
                ImportReplaceRuleDialog(source)
            )
        }
    }

}
