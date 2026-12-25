package io.legado.app.ui.book.read.config

import androidx.compose.foundation.layout.Row
import io.legado.app.ui.book.read.ReadAloudPlayerDisplayPreferences
import io.legado.app.ui.book.read.ReadAloudPlayerTypography
import io.legado.app.ui.book.read.rememberReadAloudPlayerTextScale
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import kotlin.math.roundToInt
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SegmentedListItem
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.fragment.app.commitNow
import androidx.core.view.WindowCompat
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.databinding.ActivityAudioResourceManagementBinding
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppSettingDensity
import io.legado.app.ui.widget.compose.AppNativeSectionSurface
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding

/** Management origin only: no player engine selections or service restart on navigation. */
class AudioResourceManagementActivity : BaseActivity<ActivityAudioResourceManagementBinding>(imageBg = false) {
    override val binding by viewBinding(ActivityAudioResourceManagementBinding::inflate)
    enum class Section { HOME, ENGINES, PLUGINS, VOICES, BGM, PREFERENCES, ROLE, MIX, CAPSULE }
    private var current = Section.HOME
    private var initialDeepLink = false
    override fun setupSystemBar() {
        super.setupSystemBar()
        // The native Compose sections consume safeDrawing insets themselves.
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        current = savedInstanceState?.getString("section")?.let(::sectionFromName) ?: Section.HOME
        initialDeepLink = savedInstanceState?.getBoolean("deepLink") ?: (requestedSection(intent) != Section.HOME)
        // Installed before child Compose callbacks: detail/form back handlers remain topmost.
        onBackPressedDispatcher.addCallback(this) { returnFromSection() }
        if (savedInstanceState == null) {
            val target = requestedSection(intent)
            if (target !in setOf(Section.BGM, Section.CAPSULE)) {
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
        super.onSaveInstanceState(outState)
    }

    internal fun returnFromSection(origin: Fragment? = null) {
        val active = supportFragmentManager.findFragmentById(R.id.audioResourceContent)
        // Ignore stale callbacks posted by a section that has already been replaced.
        if (origin != null && active !== origin) return
        if ((active as? ReadAloudConfigDialog.ReadAloudPreferenceFragment)?.navigateUp() == true) return
        VoiceSamplePlayer.stopCurrent()
        if (current == Section.HOME || initialDeepLink) finish()
        else showSection(Section.HOME)
    }

    private fun navigate(section: Section) {
        if (isFinishing || supportFragmentManager.isStateSaved) return
        VoiceSamplePlayer.stopCurrent()
        when (section) {
            Section.BGM, Section.CAPSULE -> {
                // Real existing activities already own their own content and Back handling.
                val target = if (section == Section.BGM) ReadAloudBgmManageActivity::class.java
                    else io.legado.app.ui.config.ReadAloudCapsuleStyleActivity::class.java
                startActivity(Intent(this, target))
                // A player shortcut directly to a resource returns to the initiating screen.
                if (initialDeepLink && current == Section.HOME) finish()
            }
            else -> showSection(section)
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
            Section.PREFERENCES, Section.ROLE, Section.MIX ->
                ReadAloudConfigDialog.ReadAloudPreferenceFragment.forSection(section)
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
            id = R.id.settings_fullpage_content_compose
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

internal data class AudioResourceDestination(
    val section: AudioResourceManagementActivity.Section,
    val title: Int,
    val summary: Int,
    val icon: Int
)

internal val audioResourceDestinationGroups = listOf(
    R.string.audio_resource_group_resources to listOf(
        AudioResourceDestination(AudioResourceManagementActivity.Section.ENGINES, R.string.audio_resource_engines, R.string.audio_resource_engines_summary, R.drawable.ic_read_aloud),
        AudioResourceDestination(AudioResourceManagementActivity.Section.PLUGINS, R.string.audio_resource_plugins, R.string.audio_resource_plugins_summary, R.drawable.ic_code),
        AudioResourceDestination(AudioResourceManagementActivity.Section.VOICES, R.string.audio_resource_voices, R.string.audio_resource_voices_summary, R.drawable.ic_bottom_person_e),
        AudioResourceDestination(AudioResourceManagementActivity.Section.BGM, R.string.audio_resource_bgm, R.string.audio_resource_bgm_summary, R.drawable.ic_volume_up)
    ),
    R.string.audio_resource_group_playback to listOf(
        AudioResourceDestination(AudioResourceManagementActivity.Section.PREFERENCES, R.string.audio_resource_preferences, R.string.audio_resource_preferences_summary, R.drawable.ic_settings),
        AudioResourceDestination(AudioResourceManagementActivity.Section.ROLE, R.string.audio_resource_role, R.string.audio_resource_role_summary, R.drawable.ic_bottom_person_e),
        AudioResourceDestination(AudioResourceManagementActivity.Section.MIX, R.string.audio_resource_mix, R.string.audio_resource_mix_summary, R.drawable.ic_volume_up),
        AudioResourceDestination(AudioResourceManagementActivity.Section.CAPSULE, R.string.audio_resource_capsule, R.string.read_aloud_capsule_manage_summary, R.drawable.ic_read_aloud)
    )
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
    val scroll = if (useMiuix && !AppConfig.isEInkMode) MiuixScrollBehavior() else null
    Surface(Modifier.fillMaxSize(), color = colors.page) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
            .then(scroll?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier)) {
            AppChromeTopBar(stringResource(R.string.audio_resource_management), colors.page,
                colors.primaryText, palette, onBack, largeTitle = true, miuixScrollBehavior = scroll) {}
            CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = colors.bodyFontFamily)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxSize().testTag("audio-settings-list"),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = AppSettingDensity.FirstSectionTop, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(AppSettingDensity.SectionTop)
                    ) {
                        item(key = "audio-player-text-size") {
                            ReadAloudPlayerTextSizeSetting(colors, palette.miuix)
                        }
                        // Retain each logical destination key and original row testTag/callback.
                        audioResourceDestinationGroups.forEach { (title, group) ->
                            item(key = "audio-group:" + group.first().section.name) {
                                Column {
                                    Text(stringResource(title), color = colors.secondaryText,
                                        fontSize = AppSettingDensity.SectionTitleSize,
                                        modifier = Modifier.padding(start = 12.dp, bottom = AppSettingDensity.SectionBottom))
                                    AppNativeSectionSurface(colors, drawPanelImage = false) {
                                        group.forEachIndexed { index, destination ->
                                            key(destination.section.name) {
                                                if (index > 0) {
                                                    if (useMiuix) HorizontalDivider(
                                                        Modifier.padding(start = 56.dp, end = 16.dp), color = colors.divider)
                                                    else HorizontalDivider(thickness = 2.dp, color = colors.page)
                                                }
                                                AudioResourceRow(destination, colors, useMiuix, index, group.size) { onSection(destination.section) }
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
}

@Composable
internal fun ReadAloudPlayerTextSizeSetting(colors: AppSettingPalette,
    palette: io.legado.app.ui.widget.compose.LegadoMiuixPalette) {
    val context = LocalContext.current
    val value = rememberReadAloudPlayerTextScale()
    AppNativeSectionSurface(colors, drawPanelImage = false) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("read-aloud-player-font-setting")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.read_aloud_player_text_size), color = colors.primaryText,
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.read_aloud_player_text_size_value, value), color = colors.secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("read-aloud-player-font-value"))
                }
                LegadoMiuixActionButton(stringResource(R.string.reset), palette, onClick = {
                    ReadAloudPlayerDisplayPreferences.write(context, ReadAloudPlayerTypography.DEFAULT)
                }, modifier = Modifier.testTag("read-aloud-player-font-reset"), minWidth = 0.dp,
                    minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp))
            }
            LegadoMiuixSlider(value = value.toFloat(), onValueChange = { raw ->
                val step = ReadAloudPlayerTypography.STEP
                ReadAloudPlayerDisplayPreferences.write(context, (raw / step).roundToInt() * step)
            }, palette = palette,
                modifier = Modifier.heightIn(min = 48.dp).testTag("read-aloud-player-font-slider"),
                valueRange = ReadAloudPlayerTypography.range.first.toFloat()..ReadAloudPlayerTypography.range.last.toFloat(),
                steps = (ReadAloudPlayerTypography.range.last - ReadAloudPlayerTypography.range.first) /
                    ReadAloudPlayerTypography.STEP - 1, onValueChangeFinished = {})
            Text(stringResource(R.string.read_aloud_player_text_size_summary), color = colors.secondaryText,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AudioResourceRow(destination: AudioResourceDestination, colors: AppSettingPalette, useMiuix: Boolean, index: Int, count: Int, onClick: () -> Unit) {
    val title = stringResource(destination.title)
    val summary = if (index < 3 && destination.section in setOf(
        AudioResourceManagementActivity.Section.ENGINES, AudioResourceManagementActivity.Section.PLUGINS,
        AudioResourceManagementActivity.Section.VOICES)) stringResource(destination.summary) else null
    val modifier = Modifier.fillMaxWidth().heightIn(min = AppSettingDensity.MinTouch).testTag("audio-destination:" + destination.section.name)
    val leading: @Composable () -> Unit = {
        Icon(painterResource(destination.icon), contentDescription = null,
            tint = colors.secondaryText, modifier = Modifier.size(22.dp))
    }
    if (useMiuix) {
        SuperArrow(title = title, summary = summary, modifier = modifier, startAction = leading,
            titleColor = BasicComponentDefaults.titleColor(color = colors.primaryText, disabledColor = colors.disabledText),
            summaryColor = BasicComponentDefaults.summaryColor(color = colors.secondaryText, disabledColor = colors.disabledText),
            insideMargin = PaddingValues(horizontal = AppSettingDensity.RowHorizontal, vertical = AppSettingDensity.NativeRowVertical), onClick = onClick)
    } else {
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        SegmentedListItem(onClick = onClick, modifier = modifier,
            shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
            leadingContent = leading,
            supportingContent = summary?.let { detail -> { Text(detail, color = colors.secondaryText, style = MaterialTheme.typography.bodySmall) } },
            trailingContent = {
                Icon(painterResource(R.drawable.ic_arrow_right), contentDescription = null, tint = colors.secondaryText,
                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f })
            },
            contentPadding = PaddingValues(horizontal = AppSettingDensity.RowHorizontal, vertical = AppSettingDensity.MaterialRowVertical),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)) {
            Text(title, color = colors.primaryText, style = MaterialTheme.typography.bodyLarge)
        }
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
                                palette = palette, selectionVisible = false, minHeight = AppSettingDensity.MinTouch,
                                onClick = { browse = true })
                            AppManagementListRow(title = "自动配音分组", subtitle = "管理角色可用音色与男女声分组",
                                palette = palette, selectionVisible = false, minHeight = AppSettingDensity.MinTouch,
                                onClick = { startActivity(Intent(requireContext(), SpeakerGroupManageActivity::class.java)) })
                            AppManagementListRow(title = "音色测评与适配资料", subtitle = "导入已有音色评价并适配本地音源",
                                palette = palette, selectionVisible = false, minHeight = AppSettingDensity.MinTouch,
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
