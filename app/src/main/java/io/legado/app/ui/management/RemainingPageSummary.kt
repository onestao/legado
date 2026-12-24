package io.legado.app.ui.management

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.widget.compose.AppManagementPalette

/** Summary stays outside the reorderable LazyColumn, so no header offsets contaminate drag indices. */
@Composable
internal fun RemainingPageSummary(shown: Int, enabled: Int, palette: AppManagementPalette) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.p7_visible_items, shown), color = palette.settings.primaryText, fontSize = 13.sp,
            fontFamily = palette.settings.bodyFontFamily, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.p7_enabled_items, enabled), color = palette.settings.secondaryText, fontSize = 13.sp,
            fontFamily = palette.settings.bodyFontFamily)
    }
}

@Composable
internal fun RemainingPageEmpty(palette: AppManagementPalette, title: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = palette.settings.secondaryText,
                modifier = Modifier.size(32.dp))
            Text(title, color = palette.settings.primaryText, fontFamily = palette.settings.bodyFontFamily, fontSize = 16.sp)
            Text(stringResource(R.string.p7_empty_filter_hint), color = palette.settings.secondaryText,
                fontFamily = palette.settings.bodyFontFamily, fontSize = 13.sp)
        }
    }
}
