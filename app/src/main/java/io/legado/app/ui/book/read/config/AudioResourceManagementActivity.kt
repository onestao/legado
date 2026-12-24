package io.legado.app.ui.book.read.config

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.config.compose.fullPageSettingSurface
import io.legado.app.ui.config.compose.rememberReadableFullPageSettingPalette
import io.legado.app.ui.widget.compose.AppSettingPalette
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.extra.SuperArrow
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import io.legado.app.data.appDb
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.book.character.KnowledgeImportActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commitNow
import androidx.core.view.WindowCompat
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.databinding.ActivityAudioResourceManagementBinding
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding

/** Management origin only: no player engine selections or service restart on navigation. */
class AudioResourceManagementActivity : BaseActivity<ActivityAudioResourceManagementBinding>(imageBg = false) {
    override val binding by viewBinding(ActivityAudioResourceManagementBinding::inflate)
    enum class Section { HOME, ENGINES, PLUGINS, VOICES, BGM, PREFERENCES }
    private var current = Section.HOME
    private var initialDeepLink = false
    private var leavingPreferencesForSection = false
    private var returnPreferenceGroup: String? = null
    private val preferenceLifecycle = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentDetached(fm: FragmentManager, fragment: Fragment) {
            // ReadAloudConfigDialog is a plain AndroidX DialogFragment, not BaseDialogFragment.
            // Observe its real removal; never set a nonexistent or non-restorable dismiss listener.
            if (fragment is ReadAloudConfigDialog && initialDeepLink && !leavingPreferencesForSection &&
                current == Section.HOME && !isChangingConfigurations && !isFinishing &&
                !isDestroyed && !supportFragmentManager.isDestroyed) finish()
        }
    }

    override fun setupSystemBar() {
        super.setupSystemBar()
        // All three native Compose sections use safeDrawing insets themselves.
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        current = savedInstanceState?.getString("section")?.let(::sectionFromName) ?: Section.HOME
        initialDeepLink = savedInstanceState?.getBoolean("deepLink") ?: (requestedSection(intent) != Section.HOME)
        leavingPreferencesForSection = savedInstanceState?.getBoolean("leavingPreferences") ?: false
        returnPreferenceGroup = savedInstanceState?.getString("returnPreferenceGroup")
        supportFragmentManager.registerFragmentLifecycleCallbacks(preferenceLifecycle, false)
        // Installed before child Compose callbacks: detail/form back handlers remain topmost.
        onBackPressedDispatcher.addCallback(this) { returnFromSection() }
        if (savedInstanceState == null) {
            val target = requestedSection(intent)
            if (target in setOf(Section.ENGINES, Section.PLUGINS, Section.VOICES)) {
                showSection(target)
            } else {
                showSection(Section.HOME)
                if (target != Section.HOME) binding.root.post {
                    if (!isFinishing) navigate(target)
                }
            }
        } else if (supportFragmentManager.findFragmentById(R.id.audioResourceContent) == null) {
            // FragmentManager normally restores the real fragment and its own ActivityResult state.
            // Only recover if this is a section with no restored content, never relaunch a BGM child.
            showSection(current)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", current.name)
        outState.putBoolean("deepLink", initialDeepLink)
        outState.putBoolean("leavingPreferences", leavingPreferencesForSection)
        outState.putString("returnPreferenceGroup", returnPreferenceGroup)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(preferenceLifecycle)
        super.onDestroy()
    }

    internal fun returnFromSection(origin: Fragment? = null) {
        // Ignore stale callbacks posted by the section that has already been replaced.
        if (origin != null && supportFragmentManager.findFragmentById(R.id.audioResourceContent) !== origin) return
        VoiceSamplePlayer.stopCurrent()
        val preferenceGroup = returnPreferenceGroup
        if (preferenceGroup != null) {
            returnPreferenceGroup = null
            showSection(Section.HOME)
            openPreferences(preferenceGroup)
        } else if (current == Section.HOME || initialDeepLink) finish()
        else showSection(Section.HOME)
    }

    private fun openPreferences(group: String? = null) {
        leavingPreferencesForSection = false
        if (supportFragmentManager.findFragmentByTag(ReadAloudConfigDialog::class.simpleName) == null) {
            ReadAloudConfigDialog.forAudioPreferenceGroup(group)
                .showNow(supportFragmentManager, ReadAloudConfigDialog::class.simpleName)
        }
    }

    private fun navigate(section: Section) {
        if (isFinishing || supportFragmentManager.isStateSaved) return
        val preferences = supportFragmentManager.findFragmentByTag(ReadAloudConfigDialog::class.simpleName) as? ReadAloudConfigDialog
        VoiceSamplePlayer.stopCurrent()
        when (section) {
            Section.BGM -> {
                // Existing native BGM activity sits above its actual origin, including preferences.
                // A direct reader -> BGM shortcut does not leave an empty hub on Back.
                startActivity(Intent(this, ReadAloudBgmManageActivity::class.java))
                if (initialDeepLink && current == Section.HOME && preferences == null) finish()
            }
            Section.PREFERENCES -> openPreferences()
            else -> {
                if (preferences != null) {
                    if (section != Section.HOME) returnPreferenceGroup = preferences.currentAudioPreferenceGroup()
                    else returnPreferenceGroup = null
                    leavingPreferencesForSection = true
                    preferences.dismissNow()
                }
                showSection(section)
            }
        }
    }

    private fun showSection(section: Section) {
        if (supportFragmentManager.isStateSaved) return
        val tag = "audioResource:" + section.name
        if (supportFragmentManager.findFragmentById(R.id.audioResourceContent)?.tag == tag) return
        val fragment: Fragment = when (section) {
            Section.HOME -> AudioResourceHomeFragment()
            Section.ENGINES -> SpeakEngineDialog.newInstance(SpeakEngineDialog.ENTRY_MY_GLOBAL).apply { showsDialog = false }
            Section.PLUGINS -> TtsPluginManageDialogFragment().apply { showsDialog = false }
            Section.VOICES -> AudioVoiceDirectoryFragment()
            else -> return
        }
        // A real single-container fragment transaction, no new full-screen manager windows.
        supportFragmentManager.commitNow {
            setReorderingAllowed(true)
            replace(R.id.audioResourceContent, fragment, tag)
        }
        current = section
    }

    companion object {
        private const val EXTRA_SECTION = "audioResourceSection"
        private fun sectionFromName(value: String) = Section.entries.firstOrNull { it.name == value } ?: Section.HOME
        private fun requestedSection(intent: Intent) = sectionFromName(intent.getStringExtra(EXTRA_SECTION).orEmpty())
        fun start(context: Context, section: Section = Section.HOME) {
            var owner: Context? = context
            while (owner is ContextWrapper && owner !is android.app.Activity) {
                val next = owner.baseContext
                if (next === owner) break
                owner = next
            }
            if (owner is AudioResourceManagementActivity) {
                owner.navigate(section)
            } else {
                context.startActivity(Intent(context, AudioResourceManagementActivity::class.java).apply {
                    putExtra(EXTRA_SECTION, section.name)
                    if (owner !is android.app.Activity && context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
    }
}

class AudioResourceHomeFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    AudioResourceHome(
                        onBack = { (activity as? AudioResourceManagementActivity)?.returnFromSection(this@AudioResourceHomeFragment) },
                        onSection = { AudioResourceManagementActivity.start(requireContext(), it) }
                    )
                }
            }
        }
}

private data class AudioResourceDestination(
    val section: AudioResourceManagementActivity.Section,
    val title: Int,
    val summary: Int,
    val icon: Int
)

private val audioResourceDestinations = listOf(
    AudioResourceDestination(AudioResourceManagementActivity.Section.ENGINES, R.string.audio_resource_engines, R.string.audio_resource_engines_summary, R.drawable.ic_read_aloud),
    AudioResourceDestination(AudioResourceManagementActivity.Section.PLUGINS, R.string.audio_resource_plugins, R.string.audio_resource_plugins_summary, R.drawable.ic_code),
    AudioResourceDestination(AudioResourceManagementActivity.Section.VOICES, R.string.audio_resource_voices, R.string.audio_resource_voices_summary, R.drawable.ic_bottom_person_e),
    AudioResourceDestination(AudioResourceManagementActivity.Section.BGM, R.string.audio_resource_bgm, R.string.audio_resource_bgm_summary, R.drawable.ic_volume_up),
    AudioResourceDestination(AudioResourceManagementActivity.Section.PREFERENCES, R.string.audio_resource_preferences, R.string.audio_resource_preferences_summary, R.drawable.ic_settings)
)

/**
 * Connected rows follow P1's actual MySettingsScreen/MySplicedRow (GPLv3 project):
 * native SuperArrow for Miuix; real Material ListItem and chevron for M3E.
 * Two groups (resources / preferences), no per-row floating cards or synthetic controls.
 */
@Composable
internal fun AudioResourceHome(onBack: () -> Unit, onSection: (AudioResourceManagementActivity.Section) -> Unit) {
    val palette = rememberAppManagementPalette()
    val colors = rememberReadableFullPageSettingPalette()
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    val radius = with(LocalDensity.current) { colors.panelRadiusPx.toDp() }
    Surface(Modifier.fillMaxSize(), color = colors.page) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            AppChromeTopBar(stringResource(R.string.audio_resource_management), colors.page,
                colors.primaryText, palette, onBack) {}
            CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = colors.bodyFontFamily)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        // Retain each logical destination key and original row testTag/callback.
                        listOf(audioResourceDestinations.dropLast(1), audioResourceDestinations.takeLast(1))
                            .forEach { group ->
                                item(key = "audio-group:" + group.first().section.name) {
                                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(radius))
                                        .then(fullPageSettingSurface(colors, drawPanelImage = false, groupMaterial = true))) {
                                        group.forEachIndexed { index, destination ->
                                            key(destination.section.name) {
                                                if (index > 0) HorizontalDivider(
                                                    Modifier.padding(start = 56.dp, end = 16.dp), color = colors.divider)
                                                AudioResourceRow(destination, colors, useMiuix) { onSection(destination.section) }
                                            }
                                        }
                                    }
                                }
                            }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioResourceRow(destination: AudioResourceDestination, colors: AppSettingPalette, useMiuix: Boolean, onClick: () -> Unit) {
    val title = stringResource(destination.title)
    val summary = stringResource(destination.summary)
    val modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("audio-destination:" + destination.section.name)
    val leading: @Composable () -> Unit = {
        Icon(painterResource(destination.icon), contentDescription = null,
            tint = colors.accent, modifier = Modifier.size(24.dp))
    }
    if (useMiuix) {
        SuperArrow(title = title, summary = summary, modifier = modifier, startAction = leading,
            titleColor = BasicComponentDefaults.titleColor(color = colors.primaryText, disabledColor = colors.disabledText),
            summaryColor = BasicComponentDefaults.summaryColor(color = colors.secondaryText, disabledColor = colors.disabledText),
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp), onClick = onClick)
    } else {
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        ListItem(modifier = modifier.clickable(indication = ripple(), interactionSource = remember { MutableInteractionSource() },
                role = Role.Button, onClick = onClick),
            leadingContent = leading,
            headlineContent = { Text(title, color = colors.primaryText, style = MaterialTheme.typography.bodyLarge) },
            supportingContent = { Text(summary, color = colors.secondaryText, style = MaterialTheme.typography.bodyMedium) },
            trailingContent = {
                Icon(painterResource(R.drawable.ic_arrow_right), contentDescription = null, tint = colors.secondaryText,
                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f })
            }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
    }
}


internal enum class AudioExtensionKind(val label: String) { INSTANCE("实例"), IMPORTED_PACK("语音包"), ENGINE_CONFIG("引擎配置") }
internal fun audioExtensionKind(engine: TtsVoicePackEngine, knownImporterIds: Set<String>): AudioExtensionKind =
    when {
        engine.engineType == TtsPluginManager.ENGINE_TYPE_PLUGIN_INSTANCE -> AudioExtensionKind.INSTANCE
        engine.sourcePluginId.isNotBlank() && (engine.sourcePluginId in knownImporterIds || engine.sourcePluginId == "builtin.multitts") -> AudioExtensionKind.IMPORTED_PACK
        else -> AudioExtensionKind.ENGINE_CONFIG
    }

class AudioVoiceDirectoryFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    var browse by remember { mutableStateOf(false) }
                    val palette = rememberAppManagementPalette()
                    val context = LocalContext.current
                    Surface(Modifier.fillMaxSize(), color = palette.settings.page) {
                        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                            AppChromeTopBar(stringResource(R.string.audio_resource_voices), palette.settings.page,
                                palette.settings.primaryText, palette,
                                { (activity as? AudioResourceManagementActivity)?.returnFromSection(this@AudioVoiceDirectoryFragment) }) {}
                            AppManagementListRow(title = "浏览与试听音色", subtitle = "按音源查找、试听、语速和音色参数",
                                palette = palette, selectionVisible = false, minHeight = 68.dp,
                                onClick = { browse = true })
                            AppManagementListRow(title = "自动配音分组", subtitle = "管理角色可用音色与男女声分组",
                                palette = palette, selectionVisible = false, minHeight = 68.dp,
                                onClick = { startActivity(Intent(requireContext(), SpeakerGroupManageActivity::class.java)) })
                            AppManagementListRow(title = "音色测评与适配资料", subtitle = "导入已有音色评价并适配本地音源",
                                palette = palette, selectionVisible = false, minHeight = 68.dp,
                                onClick = { startActivity(Intent(requireContext(), KnowledgeImportActivity::class.java)
                                    .putExtra(KnowledgeImportActivity.EXTRA_MODE, "VOICE_REVIEWS")) })
                        }
                    }
                    if (browse) {
                        // Read only while directory is actually opened: do not allocate catalog for the hub.
                        val http by remember { appDb.httpTTSDao.flowAll().flowOn(Dispatchers.IO) }.collectAsState(emptyList())
                        val engines by remember { appDb.ttsPluginDao.flowAllEngines().flowOn(Dispatchers.IO) }.collectAsState(emptyList())
                        val speakers by remember { appDb.ttsPluginDao.flowAllSpeakers().flowOn(Dispatchers.IO) }.collectAsState(emptyList())
                        val catalogVersion by TtsPluginManager.catalogVersion.collectAsState()
                        val metadataVersion by TtsEngineMetadataStore.version.collectAsState()
                        val groups = remember(context, http, engines, speakers, catalogVersion, metadataVersion) {
                            SpeechVoiceCatalogRepository.systemGroups(context) +
                                SpeechVoiceCatalogRepository.httpGroups(http, includeArchived = false) +
                                SpeechVoiceCatalogRepository.pluginGroups(engines, speakers)
                        }
                        SpeechVoiceRoutePickerDialog(
                            title = "音色目录", groups = groups,
                            currentRoute = SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine),
                            allowSelection = false, onDismiss = { browse = false },
                            onRouteSelected = {}, onLogin = { group ->
                                startActivity(Intent(requireContext(), SourceLoginActivity::class.java)
                                    .putExtra("type", "httpTts").putExtra("key", group.loginKey))
                            }
                        )
                    }
                }
            }
        }
}
