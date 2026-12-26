package io.legado.app.ui.book.cache

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.legado.app.R

@Composable
internal fun CacheScreenSummary(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        .testTag("cache-summary"), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium)
}

/** Host decides which list generation owns visible data; chrome never invents a second list. */
@Composable
internal fun CacheScreenStatus(loading: Boolean, text: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(24.dp).testTag("cache-status"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (loading) CircularProgressIndicator(Modifier.testTag("cache-loading"))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        onRetry?.let {
            TextButton(onClick = it, modifier = Modifier.testTag("cache-retry")) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
internal fun CacheManageBatchActions(
    canUpload: Boolean, canDelete: Boolean, onUpload: () -> Unit, onDelete: () -> Unit
) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(horizontal = 8.dp, vertical = 6.dp).testTag("cache-batch-actions"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onUpload, enabled = canUpload,
            modifier = Modifier.weight(1f).testTag("cache-upload-all")) {
            Text(stringResource(R.string.cache_manage_upload_all), textAlign = TextAlign.Center)
        }
        TextButton(onClick = onDelete, enabled = canDelete,
            modifier = Modifier.weight(1f).testTag("cache-delete-all")) {
            Text(stringResource(R.string.cache_manage_delete_all), textAlign = TextAlign.Center,
                color = if (canDelete) MaterialTheme.colorScheme.error else
                    MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
