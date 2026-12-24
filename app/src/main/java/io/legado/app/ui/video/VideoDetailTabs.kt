package io.legado.app.ui.video

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.*
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabs
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoDetailTabs(selected:Int,onSelect:(Int)->Unit) {
    val labels=listOf(stringResource(R.string.book_info_tab_intro),stringResource(R.string.chapter_list),stringResource(R.string.book_info_tab_info))
    val index=selected.coerceIn(labels.indices)
    val style=rememberAppDialogStyle()
    val face=style.surface.copy(alpha=1f)
    val track=opaqueChromeSurface(style.fieldSurface,face,AppConfig.isNightTheme)
    val active=readableChromeColor(style.accent,track)
    val inactive=readableChromeColor(style.secondaryText,track)
    val scale=LocalDensity.current.fontScale
    if(useMiuixChrome()) {
        MiuixTabs(tabs=labels,selectedTabIndex=index,onTabSelected={if(it in labels.indices)onSelect(it)},
            modifier=Modifier.fillMaxWidth(),height=maxOf(54f,46f*scale).dp,
            minWidth=maxOf(72f,48f*scale).dp,maxWidth=maxOf(160f,100f*scale).dp,
            colors=MiuixTabDefaults.tabRowColors(backgroundColor=track,contentColor=inactive,
                selectedBackgroundColor=active,selectedContentColor=readableChromeColor(style.onAccent,active)))
    } else PrimaryScrollableTabRow(selectedTabIndex=index,containerColor=track,contentColor=active,edgePadding=0.dp,
        indicator={TabRowDefaults.PrimaryIndicator(modifier=Modifier.tabIndicatorOffset(index,matchContentSize=true),color=active)}) {
        labels.forEachIndexed { i,label ->
            Tab(selected=i==index,onClick={onSelect(i)},modifier=Modifier.heightIn(min=48.dp),
                selectedContentColor=active,unselectedContentColor=inactive,text={Text(label,fontFamily=style.bodyFontFamily,maxLines=2)})
        }
    }
}
