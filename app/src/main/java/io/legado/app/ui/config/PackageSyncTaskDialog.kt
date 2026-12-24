package io.legado.app.ui.config

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import io.legado.app.help.config.AppConfig
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.book.cache.WebDavTaskManager
import io.legado.app.ui.book.cache.WebDavTaskState
import io.legado.app.ui.book.cache.WebDavTaskStatus
import io.legado.app.ui.book.cache.WebDavTaskType
import io.legado.app.ui.widget.compose.AppDialogFrame
import io.legado.app.ui.widget.compose.AppDialogSize
import io.legado.app.ui.widget.compose.ComposeDialogFragment
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.utils.showDialogFragment

fun AppCompatActivity.showPackageSyncTaskDialog(types: Set<WebDavTaskType>) {
    showDialogFragment(PackageSyncTasksDialog.create(types))
}

/** The real task StateFlow drives keyed rows; no task actions are introduced. */
class PackageSyncTasksDialog : ComposeDialogFragment() {
    override val dialogSize = AppDialogSize.Management

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val types = arguments?.getStringArrayList("types").orEmpty().toSet()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val states by WebDavTaskManager.states.collectAsState()
                    val tasks = remember(states, types) {
                        states.values.filter { it.type.name in types }
                            .sortedWith(compareBy<WebDavTaskState> { it.status.sortOrder() }.thenBy { it.bookName })
                    }
                    val style = rememberAppDialogStyle()
                    val palette = style.toMiuixPalette()
                    AppDialogFrame(
                        title = stringResource(R.string.package_sync_task_title),
                        scrollContent = false,
                        content = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.p9b_sync_task_count, tasks.size, tasks.count { it.active }),
                                    color = style.secondaryText, fontSize = 13.sp)
                                if (tasks.isEmpty()) {
                                    Text(stringResource(R.string.package_sync_task_empty),
                                        color = style.secondaryText, fontSize = 14.sp, textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
                                } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(tasks, key = { it.key }) { task ->
                                        LegadoMiuixCard(Modifier.fillMaxWidth(), color = palette.surfaceVariant,
                                            contentColor = style.primaryText, cornerRadius = style.actionRadius,
                                            insidePadding = PaddingValues(12.dp)) {
                                            Text(task.bookName, color = style.primaryText, fontWeight = FontWeight.SemiBold,
                                                fontSize = 16.sp)
                                            Text(stringResource(task.type.titleRes()), color = style.secondaryText,
                                                fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                                            Row(Modifier.fillMaxWidth().padding(top = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (task.active && !AppConfig.isEInkMode) {
                                                    CircularProgressIndicator(Modifier.size(18.dp),
                                                        color = palette.accent, strokeWidth = 2.dp)
                                                }
                                                Text(stringResource(R.string.package_sync_task_line,
                                                    stringResource(task.status.titleRes()), task.message),
                                                    color = if (task.status == WebDavTaskStatus.FAILED) palette.danger
                                                    else if (task.active) palette.accent else style.secondaryText,
                                                    fontSize = 14.sp, modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        actions = {
                            LegadoMiuixActionButton(stringResource(android.R.string.ok), palette,
                                onClick = { dismissAllowingStateLoss() }, minHeight = 48.dp)
                        }
                    )
                }
            }
        }
    }

    companion object {
        fun create(types: Set<WebDavTaskType>) = PackageSyncTasksDialog().apply {
            arguments = Bundle().apply { putStringArrayList("types", ArrayList(types.map { it.name })) }
        }
    }
}

private fun WebDavTaskType.titleRes(): Int {
    return when (this) {
        WebDavTaskType.THEME_PACKAGE_UPLOAD -> R.string.package_sync_task_type_theme
        WebDavTaskType.TOP_BAR_PACKAGE_UPLOAD -> R.string.package_sync_task_type_top_bar
        WebDavTaskType.NAVIGATION_BAR_PACKAGE_UPLOAD -> R.string.package_sync_task_type_navigation_bar
        WebDavTaskType.BUBBLE_PACKAGE_UPLOAD -> R.string.package_sync_task_type_bubble
        WebDavTaskType.CACHE_UPLOAD -> R.string.package_sync_task_type_cache_upload
        WebDavTaskType.CACHE_DOWNLOAD -> R.string.package_sync_task_type_cache_download
    }
}

private fun WebDavTaskStatus.titleRes(): Int {
    return when (this) {
        WebDavTaskStatus.PENDING -> R.string.package_sync_task_status_pending
        WebDavTaskStatus.RUNNING -> R.string.package_sync_task_status_running
        WebDavTaskStatus.COMPLETED -> R.string.package_sync_task_status_completed
        WebDavTaskStatus.CANCELLED -> R.string.package_sync_task_status_cancelled
        WebDavTaskStatus.FAILED -> R.string.package_sync_task_status_failed
    }
}

private fun WebDavTaskStatus.sortOrder(): Int {
    return when (this) {
        WebDavTaskStatus.RUNNING -> 0
        WebDavTaskStatus.PENDING -> 1
        WebDavTaskStatus.FAILED -> 2
        WebDavTaskStatus.CANCELLED -> 3
        WebDavTaskStatus.COMPLETED -> 4
    }
}

