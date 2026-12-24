package io.legado.app.ui.config

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.AppDialogFrame
import io.legado.app.ui.widget.compose.AppDialogSize
import io.legado.app.ui.widget.compose.ComposeDialogFragment
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixChoiceRow
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.toMiuixPalette

/** Choose a real cloud backup by its original name, not its filtered position. */
class BackupRestoreChooserDialog : ComposeDialogFragment() {
    override val dialogSize = AppDialogSize.Management
    private var onSelected: ((String) -> Unit)? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val args = arguments ?: return View(requireContext()).apply { post { dismissAllowingStateLoss() } }
        val names = args.getStringArrayList("names")?.toList().orEmpty()
        val source = args.getString("source").orEmpty().let { if (it == "WEBDAV") "WebDAV" else it }
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LaunchedEffect(Unit) { if (onSelected == null) dismissAllowingStateLoss() }
                if (onSelected == null) return@setContent
                LegadoComposeTheme {
                    val style = rememberAppDialogStyle()
                    val palette = style.toMiuixPalette()
                    var query by rememberSaveable { mutableStateOf("") }
                    var selected by rememberSaveable { mutableStateOf<String?>(null) }
                    val filtered = remember(query, names) {
                        names.filter { it.contains(query.trim(), ignoreCase = true) }
                    }
                    val ambiguous = remember(names) {
                        names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                    }
                    val selectedName = selected?.takeIf { it in filtered && it !in ambiguous }
                    AppDialogFrame(
                        title = stringResource(R.string.select_restore_file),
                        message = stringResource(R.string.p9b_restore_source, source),
                        scrollContent = false,
                        content = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppChromeSearch(query, stringResource(R.string.p9b_backup_search),
                                    rememberAppManagementPalette(), { query = it; selected = null })
                                Text(stringResource(R.string.p9b_backup_matches, filtered.size, names.size),
                                    color = style.secondaryText, fontSize = 13.sp)
                                if (filtered.isEmpty()) {
                                    Text(stringResource(R.string.p9b_backup_no_matches), color = style.secondaryText,
                                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(12.dp))
                                } else {
                                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 290.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        itemsIndexed(filtered) { _, name ->
                                            LegadoMiuixChoiceRow(text = name, selected = selectedName == name,
                                                palette = palette, onClick = { if (name !in ambiguous) selected = name },
                                                description = if (name in ambiguous) stringResource(R.string.p9b_restore_ambiguous) else null,
                                                enabled = name !in ambiguous, minHeight = 48.dp, textAlign = TextAlign.Start)
                                        }
                                    }
                                }
                                selectedName?.let { name ->
                                    Text(stringResource(R.string.p9b_restore_selected, name),
                                        color = style.primaryText, fontSize = 14.sp)
                                }
                            }
                        },
                        actions = {
                            LegadoMiuixActionButton(stringResource(R.string.cancel), palette,
                                onClick = { dismissAllowingStateLoss() }, minHeight = 48.dp)
                            if (selectedName != null) {
                                Spacer(Modifier.width(8.dp))
                                LegadoMiuixActionButton(stringResource(R.string.restore), palette, primary = true,
                                    minHeight = 48.dp, onClick = {
                                        val callback = onSelected ?: return@LegadoMiuixActionButton
                                        onSelected = null
                                        dismissAllowingStateLoss()
                                        callback(selectedName)
                                    })
                            }
                        }
                    )
                }
            }
        }
    }

    companion object {
        fun create(names: List<String>, source: String, onSelected: (String) -> Unit) =
            BackupRestoreChooserDialog().apply {
                arguments = Bundle().apply { putStringArrayList("names", ArrayList(names)); putString("source", source) }
                this.onSelected = onSelected
            }
    }
}
