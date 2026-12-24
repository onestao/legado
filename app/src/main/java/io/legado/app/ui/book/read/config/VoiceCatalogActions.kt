package io.legado.app.ui.book.read.config

import io.legado.app.help.readaloud.speech.SpeechSelection

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.rememberAppManagementPalette

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

@Composable
internal fun VoiceCatalogGroupDialog(
    engine: SpeechVoiceEngineGroup,
    chosen: Set<String>,
    onDismiss: () -> Unit,
    onAdded: (Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<ReadAloudSpeakerGroup>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            groups = withContext(Dispatchers.IO) {
                appDb.readAloudSpeakerGroupDao.groups().filterNot(SpeechVoiceGroupRepository::isInvalidGroup)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "无法读取发言人分组"
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val close = { if (!busy) onDismiss() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LegadoComposeTheme {
            val palette = rememberAppManagementPalette()
            Surface(Modifier.fillMaxSize(), color = palette.settings.page, contentColor = palette.settings.primaryText) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    AppChromeTopBar("加入分组", palette.settings.page, palette.settings.primaryText, palette, close) {}
                    Text("将 ${chosen.size} 个发言人加入分组", color = palette.settings.secondaryText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    AppChromeSearch(query, "搜索分组", palette, { query = it }, Modifier.padding(horizontal = 16.dp))
                    val all = groups
                    when {
                        error.isNotBlank() -> Text(error, color = palette.settings.danger, modifier = Modifier.padding(16.dp))
                        all == null -> Text("正在读取分组…", modifier = Modifier.padding(16.dp))
                        all.isEmpty() -> Text("请先在「发言人管理」中创建分组", modifier = Modifier.padding(16.dp))
                        else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val filtered = all.filter { it.displayName().contains(query.trim(), ignoreCase = true) }
                            if (filtered.isEmpty()) item { Text("没有匹配的分组") }
                            if (busy) item { Text("正在加入分组…", color = palette.settings.secondaryText) }
                            items(filtered, key = { it.id }) { group ->
                                AppManagementCard(palette = palette, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                                    onClick = {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                try {
                                                    val count = withContext(Dispatchers.IO) { addToVoiceGroup(group.id, engine, chosen) }
                                                    onAdded(count)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    error = "音源或分组已变化，未修改，请重新选择"
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        }
                                    }) {
                                    Text(group.displayName(), color = palette.settings.primaryText)
                                    if (!group.enabled) Text("已停用", color = palette.settings.secondaryText)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun addToVoiceGroup(targetId: Long, engine: SpeechVoiceEngineGroup, chosen: Set<String>): Int {
    val current = if (engine.engineType == SpeechRoute.ENGINE_PLUGIN) {
        requireNotNull(SpeechVoiceCatalogRepository.pluginGroups(includeDisabled = false).firstOrNull {
            it.engineValue.equals(engine.engineValue, ignoreCase = true)
        }) { "该插件引擎已停用或不可用" }
    } else {
        val id = requireNotNull(engine.engineValue.toLongOrNull())
        check(!TtsEngineMetadataStore.isHttpArchived(id)) { "该 HTTP 音源已移入失效归档" }
        val source = requireNotNull(appDb.httpTTSDao.get(id))
        SpeechVoiceCatalogRepository.httpGroups(listOf(source), includeArchived = false).single()
    }
    val selected = current.options.filter {
        it.explicitSpeaker && it.key in chosen && SpeechRouteAvailability.isPlayable(it.toRoute())
    }
    require(selected.map { it.key }.toSet() == chosen)
    val gates = selected.map { SpeechSelection.prepareCatalogMemberWrite(it.toRoute()) }
    val count = appDb.runInTransaction(Callable {
        val dao = appDb.readAloudSpeakerGroupDao
        require(dao.groups().any { it.id == targetId && !SpeechVoiceGroupRepository.isInvalidGroup(it) })
        gates.forEach { it() }
        val present = dao.itemsByGroup(targetId).map { SpeechVoiceGroupRepository.itemKey(it) }.toMutableSet()
        val start = (dao.maxItemOrder(targetId) ?: -1) + 1
        val added = selected.mapNotNull { option ->
            val item = SpeechVoiceGroupRepository.itemFromOption(targetId, option, start)
            if (present.add(SpeechVoiceGroupRepository.itemKey(item))) item else null
        }
        if (added.isNotEmpty()) dao.insertItems(added.mapIndexed { i, item -> item.copy(sortOrder = start + i) })
        added.size
    })
    if (count > 0) ReadAloudConfigChangeNotifier.notifySpeech()
    return count
}
