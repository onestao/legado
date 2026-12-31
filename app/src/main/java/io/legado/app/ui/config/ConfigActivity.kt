package io.legado.app.ui.config

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout.LayoutParams as FrameLayoutParams
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.appcompat.widget.Toolbar
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeModeTransitionGate
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.config.compose.readableSettingColor
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiuixSmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar as MiuixLargeTopAppBar
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.EventBus
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import io.legado.app.utils.dpToPx
import io.legado.app.utils.applyTint
import io.legado.app.utils.observeEvent
import io.legado.app.utils.startActivity
import io.legado.app.utils.setOnApplyWindowInsetsListenerCompat
import androidx.viewbinding.ViewBinding

/** Native overlay was reserved only for Backup's former MenuProvider.
 * The actual Backup Compose owner now measures its own action slots. */
internal fun configMenuHostWidthDp(@Suppress("UNUSED_PARAMETER") tag: String?): Int = 0

internal fun configUsesBackupComposeHeader(tag: String?): Boolean = tag == ConfigTag.BACKUP_CONFIG

internal data class BackupHeaderActionSpec(val id: Int, val labelRes: Int, val iconRes: Int? = null)
internal fun configBackupHeaderActions(tag: String?): List<BackupHeaderActionSpec> =
    if (configUsesBackupComposeHeader(tag)) listOf(
        BackupHeaderActionSpec(R.id.menu_help, R.string.help, R.drawable.ic_help),
        BackupHeaderActionSpec(R.id.menu_log, R.string.log),
    ) else emptyList()

class ConfigActivity : VMBaseActivity<ViewBinding, ConfigViewModel>() {
    // Quiet page exits are owned by Android; window/modal and selection callbacks
    // keep their existing ownership. Legacy navigation keeps BaseActivity fallback.
    override val usePlatformRootBack get() = !AppConfig.isEInkMode

    private lateinit var titleComposeView: ComposeView
    private lateinit var menuToolbar: Toolbar
    private lateinit var topBarHost: FrameLayout
    private var nativeToolbarInstalled = false
    private var headerTag by mutableStateOf<String?>(null)
    private var backupHeaderOwner by mutableStateOf<BackupConfigFragment?>(null)
    private var titleText by mutableStateOf("")
    private var menuWidthDp by mutableStateOf(0)
    private var legacyHeaderInstalled = false
    private val renderedEInkMode = AppConfig.isEInkMode

    override val binding: ViewBinding by lazy {
        titleText = getString(R.string.setting)
        menuWidthDp = configMenuHostWidthDp(intent.getStringExtra("configTag"))
        titleComposeView = ComposeView(this).apply { id = R.id.settings_fullpage_header_compose; consumeWindowInsets = false }
        menuToolbar = Toolbar(this).apply {
            title = ""
            subtitle = ""
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setContentInsetsAbsolute(0, 0)
            contentInsetStartWithNavigation = 0
            contentInsetEndWithActions = 0
            visibility = if (menuWidthDp > 0) View.VISIBLE else View.GONE
        }
        topBarHost = FrameLayout(this).apply {
            addView(
                titleComposeView,
                FrameLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            // A direct Backup route never attaches a dormant native toolbar.
            // Other routes keep the previous shared host, even when GONE.
            if (!configUsesBackupComposeHeader(intent.getStringExtra("configTag"))) {
                addView(menuToolbar, nativeToolbarParams())
            }
            setOnApplyWindowInsetsListenerCompat { _, windowInsets ->
                val top = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars()).top
                (menuToolbar.layoutParams as? FrameLayoutParams)?.let { params ->
                    if (params.topMargin != top) {
                        params.topMargin = top
                        menuToolbar.layoutParams = params
                    }
                }
                windowInsets
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                topBarHost,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                FrameLayout(this@ConfigActivity).apply {
                    id = R.id.configFrameLayout
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        object : ViewBinding {
            override fun getRoot(): View = root
        }
    }
    override val viewModel by viewModels<ConfigViewModel>()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        // Old appearance deep links for the floating read-aloud controller remain valid.
        // The canonical visible entry now resides in Read-aloud Settings.
        if (AppearanceSettingsRoutes.isLegacyCapsuleTarget(
                intent.getStringExtra("configTag"), intent.getStringExtra("targetKey"))) {
            startActivity<ReadAloudCapsuleStyleActivity>()
            finish()
            return
        }
        val configTag = AppearanceSettingsRoutes.resolveConfigTag(
            intent.getStringExtra("configTag"), intent.getStringExtra("targetKey")
        )
        titleComposeView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        // Resolve moved preferences before installing a Fragment/Compose owner.
        // Keep the exact old targetKey and search-origin flag for normal one-time scrolling.
        if (configTag != intent.getStringExtra("configTag")) intent.putExtra("configTag", configTag)
        if (configTag == ConfigTag.THEME_CONFIG) {
            // Persist the resolved category in the Intent before the Fragment consumes
            // targetKey. Rotation/recreation must not silently return to the overview.
            val target = intent.getStringExtra("targetKey")?.trim().orEmpty()
            if (target.isNotEmpty()) {
                val section = AppearanceSettingsRoutes.sectionForTarget(target)
                if (section != null) intent.putExtra(AppearanceSettingsRoutes.SECTION_EXTRA, section.name)
                else intent.removeExtra(AppearanceSettingsRoutes.SECTION_EXTRA)
            }
        }
        when (configTag) {
            ConfigTag.OTHER_CONFIG -> replaceFragment(configTag, OtherConfigFragment::class.java)
            ConfigTag.NETWORK_DNS_CONFIG -> replaceFragment(configTag, NetworkDnsConfigFragment::class.java)
            ConfigTag.THEME_CONFIG -> replaceFragment(configTag, ThemeConfigFragment::class.java)
            ConfigTag.BACKUP_CONFIG -> replaceFragment(configTag, BackupConfigFragment::class.java)
            ConfigTag.AI_CONFIG -> replaceFragment(configTag, AiConfigFragment::class.java)
            ConfigTag.COVER_CONFIG -> replaceFragment(configTag, CoverConfigFragment::class.java)
            ConfigTag.WELCOME_CONFIG -> replaceFragment(configTag, WelcomeConfigFragment::class.java)
            ConfigTag.DISCOVERY_SUBSCRIPTION_CONFIG ->
                replaceFragment(configTag, DiscoverySubscriptionConfigFragment::class.java)
            ConfigTag.DISCOVERY_CONFIG -> replaceFragment(configTag, DiscoveryConfigFragment::class.java)
            ConfigTag.SUBSCRIPTION_CONFIG -> replaceFragment(configTag, SubscriptionConfigFragment::class.java)
            else -> finish()
        }
    }

    override fun setTitle(resId: Int) {
        super.setTitle(resId)
        titleText = getString(resId)
    }

    override fun setTitle(title: CharSequence?) {
        super.setTitle(title)
        titleText = title?.toString().orEmpty()
    }

    private fun nativeToolbarParams() = FrameLayoutParams(
        menuWidthDp.dpToPx(), 56.dpToPx(), Gravity.END or Gravity.BOTTOM
    )

    private fun updateNativeMenuHost(configTag: String) {
        menuWidthDp = configMenuHostWidthDp(configTag)
        if (configUsesBackupComposeHeader(configTag)) {
            if (nativeToolbarInstalled) {
                setSupportActionBar(null)
                nativeToolbarInstalled = false
            }
            if (menuToolbar.parent === topBarHost) topBarHost.removeView(menuToolbar)
            return
        }
        if (menuToolbar.parent == null) topBarHost.addView(menuToolbar, nativeToolbarParams())
        if (!nativeToolbarInstalled) {
            setSupportActionBar(menuToolbar)
            nativeToolbarInstalled = true
            supportActionBar?.setDisplayShowTitleEnabled(false)
            supportActionBar?.setDisplayHomeAsUpEnabled(false)
        }
        menuToolbar.visibility = if (menuWidthDp > 0) View.VISIBLE else View.GONE
        menuToolbar.layoutParams = menuToolbar.layoutParams.apply { width = menuWidthDp.dpToPx() }
    }

    internal fun bindBackupHeaderOwner(owner: BackupConfigFragment) {
        if (configUsesBackupComposeHeader(intent.getStringExtra("configTag"))) backupHeaderOwner = owner
    }

    internal fun unbindBackupHeaderOwner(owner: BackupConfigFragment) {
        if (backupHeaderOwner === owner) backupHeaderOwner = null
    }

    private fun dispatchBackupHeaderAction(id: Int, expected: BackupConfigFragment) {
        if (isFinishing || isDestroyed || !configUsesBackupComposeHeader(intent.getStringExtra("configTag")) ||
            backupHeaderOwner !== expected ||
            supportFragmentManager.findFragmentById(R.id.configFrameLayout) !== expected) return
        expected.dispatchBackupHeaderAction(id)
    }

    private fun updateConfigHeader(configTag: String) {
        headerTag = configTag
        if (!configUsesBackupComposeHeader(configTag)) backupHeaderOwner = null
        if (configTag == ConfigTag.THEME_CONFIG) {
            // Real appearance entries own complete headers; no second visible theme root.
            titleComposeView.visibility = View.GONE
            if (legacyHeaderInstalled) {
                titleComposeView.disposeComposition()
                legacyHeaderInstalled = false
            }
        } else {
            titleComposeView.visibility = View.VISIBLE
            if (!legacyHeaderInstalled) {
                legacyHeaderInstalled = true
                titleComposeView.setContent {
                    LegadoComposeTheme {
                        if (configUsesBackupComposeHeader(headerTag)) {
                            val palette = rememberAppSettingPalette()
                            val surface = palette.page.copy(alpha = 1f)
                            val foreground = readableSettingColor(palette.primaryText, surface)
                            val owner = backupHeaderOwner
                            RouteHeader(
                                title = titleText,
                                foregroundOverride = foreground,
                                backgroundOverride = surface,
                                onBack = ::supportFinishAfterTransition,
                                actions = configBackupHeaderActions(headerTag).map { spec ->
                                    RouteHeaderAction(
                                        id = spec.id, label = stringResource(spec.labelRes),
                                        icon = spec.iconRes?.let { painterResource(it) },
                                        placement = if (spec.iconRes == null) RouteHeaderPlacement.NEVER
                                            else RouteHeaderPlacement.ALWAYS,
                                        visible = owner != null,
                                        onClick = { owner?.let { dispatchBackupHeaderAction(spec.id, it) } },
                                    )
                                },
                            )
                        } else ConfigTopBar(title = titleText, menuWidthDp = menuWidthDp,
                            appearance = titleText == getString(R.string.appearance_settings),
                            onBack = ::supportFinishAfterTransition)
                    }
                }
            }
        }
    }

    fun <T : Fragment> replaceFragment(configTag: String, fragmentClass: Class<T>) {
        intent.putExtra("configTag", configTag)
        updateNativeMenuHost(configTag)
        updateConfigHeader(configTag)
        val configFragment = supportFragmentManager.findFragmentByTag(configTag)
            ?: fragmentClass.newInstance()
        supportFragmentManager.beginTransaction()
            .replace(R.id.configFrameLayout, configFragment, configTag)
            .commit()
    }

    override fun recreate() {
        if (!beginThemeSafeRecreate()) return
        try {
            super.recreate()
        } catch (failure: RuntimeException) {
            themeSafeRecreateFailed()
            throw failure
        }
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        observeEvent<String>(EventBus.RECREATE) { event ->
            if (!shouldHandleThemeRecreateEvent(event)) return@observeEvent
            if (ThemeModeTransitionGate.canHotApply(event, renderedEInkMode, AppConfig.isEInkMode)) {
                applyCommittedModeTheme()
                if (nativeToolbarInstalled) menuToolbar.menu.applyTint(this)
            } else {
                // Same-mode package/restore or explicit legacy UI change.
                recreate()
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfigTopBar(title: String, menuWidthDp: Int, appearance: Boolean = false, onBack: () -> Unit) {
    val palette = rememberAppSettingPalette()
    val surface = palette.page.copy(alpha = 1f)
    val foreground = readableSettingColor(palette.primaryText, surface)
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = palette.bodyFontFamily)) {
        Column(Modifier.fillMaxWidth().background(surface).statusBarsPadding()) {
            if (useMiuix && appearance && !AppConfig.isEInkMode) {
                MiuixLargeTopAppBar(title = title, largeTitle = title, color = surface,
                    titleColor = foreground, largeTitleColor = foreground,
                    defaultWindowInsetsPadding = false,
                    navigationIcon = {
                        MiuixIconButton(onClick = onBack, minWidth = 48.dp, minHeight = 48.dp) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back), tint = foreground)
                        }
                    })
            } else if (useMiuix) {
                MiuixSmallTopAppBar(title = title, color = surface, titleColor = foreground,
                    defaultWindowInsetsPadding = false,
                    navigationIcon = {
                        MiuixIconButton(onClick = onBack, minWidth = 48.dp, minHeight = 48.dp) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back), tint = foreground)
                        }
                    }, actions = { if (menuWidthDp > 0) Spacer(Modifier.width(menuWidthDp.dp)) })
            } else {
                TopAppBar(title = { Text(title, color = foreground, fontFamily = palette.titleFontFamily,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontSize = if (appearance) 22.sp else androidx.compose.material3.LocalTextStyle.current.fontSize,
                    fontWeight = if (appearance) FontWeight.SemiBold else androidx.compose.material3.LocalTextStyle.current.fontWeight) },
                    navigationIcon = { IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back), tint = foreground)
                    } }, actions = { if (menuWidthDp > 0) Spacer(Modifier.width(menuWidthDp.dp)) },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = surface,
                        titleContentColor = foreground, navigationIconContentColor = foreground, actionIconContentColor = foreground))
            }
        }
    }
}
