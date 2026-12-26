package io.legado.app.ui.rss.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.opaqueChromeSurface
import io.legado.app.ui.widget.compose.readableChromeColor
import io.legado.app.ui.widget.compose.rememberAppManagementPalette

internal enum class RssFavoriteLoad { Loading, Ready, Empty, Failed }

/** Compose chrome for the existing native pager. Group keys are exact, not
 * indexes; the menu and the tabs both dispatch the same real group selection. */
@Composable
internal fun RssFavoritesHeader(
    groups: List<String>,
    currentGroup: String?,
    enabled: Boolean,
    onBack: () -> Unit,
    onGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onDeleteAll: () -> Unit
) {
    val context=LocalContext.current
    val palette=rememberAppManagementPalette()
    val colors=palette.settings
    val chrome=opaqueChromeSurface(Color(if(AppConfig.immersiveManageBar)context.backgroundColor else context.primaryColor),
        colors.page,AppConfig.isNightTheme)
    val textColor=readableChromeColor(Color(context.titleTextColor),chrome)
    val blankGroup=stringResource(R.string.rss_favorites_unnamed_group)
    val groupLabel=stringResource(R.string.group)
    val deleteGroup=stringResource(R.string.delete_select_group)
    val deleteAll=stringResource(R.string.delete_all)
    Column(Modifier.fillMaxWidth().testTag("rss-favorites-header")) {
        Box(Modifier.fillMaxWidth().background(chrome)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))) {
            AppChromeTopBar(stringResource(R.string.favorites),chrome,textColor,palette,onBack) {
                if(groups.isNotEmpty()) {
                    AppChromeOverflow(
                        actionsProvider={groups.map{group->AppManagementMenuAction(
                            text=group.ifBlank{blankGroup},checked=group==currentGroup,enabled=enabled,onClick={onGroup(group)})}},
                        palette=palette,iconRes=R.drawable.ic_groups,label=groupLabel,tint=textColor,enabled=enabled)
                }
                AppChromeOverflow(
                    actionsProvider={
                        val captured=currentGroup
                        listOfNotNull(
                            captured?.takeIf{it in groups}?.let{group->AppManagementMenuAction(
                                text=deleteGroup,danger=true,enabled=enabled,onClick={onDeleteGroup(group)})},
                            AppManagementMenuAction(text=deleteAll,danger=true,enabled=enabled,onClick=onDeleteAll))
                    },
                    palette=palette,tint=textColor,enabled=enabled&&groups.isNotEmpty())
            }
        }
        if(groups.size>1) {
            val list=rememberLazyListState()
            val selectedIndex=currentGroup?.let(groups::indexOf)?:-1
            LaunchedEffect(groups,currentGroup) {
                if(selectedIndex>=0 && list.layoutInfo.visibleItemsInfo.none{it.index==selectedIndex})
                    list.scrollToItem(selectedIndex)
            }
            LazyRow(
                modifier=Modifier.fillMaxWidth().testTag("rss-favorites-groups")
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                state=list,contentPadding=PaddingValues(horizontal=12.dp,vertical=6.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically
            ) {
                itemsIndexed(groups,key={_,group->group}){_,group->
                    val selected=group==currentGroup
                    val base=opaqueChromeSurface(if(selected)colors.accent.copy(alpha=0.16f)else Color(colors.row),
                        colors.page,AppConfig.isNightTheme)
                    val foreground=readableChromeColor(if(selected)colors.accent else colors.primaryText,base)
                    LegadoMiuixCard(
                        modifier=Modifier.widthIn(max=240.dp).heightIn(min=48.dp)
                            .testTag("rss-group:$group")
                            .selectable(selected=selected,enabled=enabled,role=Role.Tab,onClick={onGroup(group)}),
                        color=base,contentColor=foreground,cornerRadius=palette.miuix.actionRadius?:12.dp,
                        insidePadding=PaddingValues(horizontal=14.dp,vertical=12.dp)
                    ) {
                        Text(text=group.ifBlank{blankGroup},color=foreground,fontSize=14.sp,
                            fontFamily=colors.bodyFontFamily,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun RssFavoriteState(state:RssFavoriteLoad,onRetry:()->Unit,tag:String) {
    if(state==RssFavoriteLoad.Ready)return
    val palette=rememberAppManagementPalette()
    val title=when(state){
        RssFavoriteLoad.Loading->R.string.loading
        RssFavoriteLoad.Empty->R.string.p7b_rss_favorites_empty
        RssFavoriteLoad.Failed->R.string.rss_favorites_load_failed
        RssFavoriteLoad.Ready->return
    }
    Box(Modifier.fillMaxSize().testTag("$tag:${state.name}")
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Bottom))
        .padding(24.dp),contentAlignment=Alignment.Center) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(stringResource(title),color=palette.settings.primaryText,fontSize=16.sp,
                fontFamily=palette.settings.bodyFontFamily,textAlign=TextAlign.Center)
            if(state==RssFavoriteLoad.Failed)LegadoMiuixActionButton(
                text=stringResource(R.string.retry),palette=palette.miuix,onClick=onRetry,
                modifier=Modifier.testTag("$tag:retry"),minHeight=48.dp)
        }
    }
}
