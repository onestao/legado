package io.legado.app.ui.rss.article

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import io.legado.app.R
import io.legado.app.ui.widget.compose.*
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabs
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField

internal data class RssUiRequest(val source:String?,val sort:String?,val query:String?,val pure:Boolean)
internal data class RssUiSelection(val request:RssUiRequest,val index:Int,val route:Pair<String,String>?)
internal fun rssTabSelection(request:RssUiRequest,routes:List<Pair<String,String>>,previous:RssUiSelection?):Int {
    if(routes.isEmpty() || previous==null || previous.request!=request)return 0
    val route=previous.route
    if(route!=null) {
        if(routes.getOrNull(previous.index)==route)return previous.index
        val index=routes.indexOf(route)
        if(index>=0)return index
        return 0
    }
    return previous.index.coerceIn(0,routes.lastIndex)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RssNativeSortTabs(labels:List<String>,selected:Int,onSelect:(Int)->Unit) {
    if(labels.size<2)return
    val index=selected.coerceIn(0,labels.lastIndex)
    val style=rememberAppDialogStyle()
    val surface=style.surface.copy(alpha=1f)
    val track=opaqueChromeSurface(style.fieldSurface,surface,io.legado.app.help.config.AppConfig.isNightTheme)
    val active=readableChromeColor(style.accent,track)
    val inactive=readableChromeColor(style.secondaryText,track)
    val fontScale=LocalDensity.current.fontScale
    if(useMiuixChrome()) {
        MiuixTabs(tabs=labels,selectedTabIndex=index,onTabSelected={if(it in labels.indices)onSelect(it)},
            modifier=Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),
            height=maxOf(54f,46f*fontScale).dp,minWidth=maxOf(68f,48f*fontScale).dp,maxWidth=maxOf(260f,160f*fontScale).dp,
            itemSpacing=4.dp,colors=MiuixTabDefaults.tabRowColors(
                backgroundColor=track,contentColor=inactive,selectedBackgroundColor=active,
                selectedContentColor=readableChromeColor(style.onAccent,active)))
    } else {
        PrimaryScrollableTabRow(selectedTabIndex=index,containerColor=track,contentColor=active,edgePadding=8.dp,
            indicator={TabRowDefaults.PrimaryIndicator(modifier=Modifier.tabIndicatorOffset(index,matchContentSize=true),color=active)}) {
            labels.forEachIndexed { i,label ->
                Tab(selected=i==index,onClick={onSelect(i)},modifier=Modifier.heightIn(min=48.dp),
                    selectedContentColor=active,unselectedContentColor=inactive,
                    text={Text(label,fontFamily=style.bodyFontFamily,maxLines=2)})
            }
        }
    }
}

@Composable
internal fun RssNativeSearch(query:String,onQueryChange:(String)->Unit,requestFocusToken:Int,enabled:Boolean,onSubmit:(String)->Unit) {
    val style=rememberAppDialogStyle()
    val palette=style.toMiuixPalette()
    val surface=style.surface.copy(alpha=1f)
    val track=opaqueChromeSurface(style.fieldSurface,surface,io.legado.app.help.config.AppConfig.isNightTheme)
    val ink=readableChromeColor(style.primaryText,track)
    val muted=readableChromeColor(style.secondaryText,track)
    val requester=remember { FocusRequester() }
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val currentQuery by rememberUpdatedState(query)
    val currentSubmit by rememberUpdatedState(onSubmit)
    val submit:()->Unit={
        val key=currentQuery.trim()
        if(enabled && key.isNotBlank()) {
            focus.clearFocus()
            keyboard?.hide()
            currentSubmit(key)
        }
    }
    LaunchedEffect(requestFocusToken,enabled) {
        if(requestFocusToken>0 && enabled) {
            withFrameNanos { }
            requester.requestFocus()
            keyboard?.show()
        }
    }
    val hint=stringResource(R.string.rss_search_hint)
    val trailing:@Composable ()->Unit={
        if(query.isNotEmpty()) AppChromeIconAction(R.drawable.ic_baseline_close,stringResource(R.string.clear),muted,
            { onQueryChange("") },enabled=enabled)
    }
    val modifier=Modifier.fillMaxWidth().focusRequester(requester)
    val options=KeyboardOptions(imeAction=ImeAction.Search)
    val actions=KeyboardActions(onSearch={submit()})
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        if(useMiuixChrome()) {
            MiuixTextField(value=query,onValueChange=onQueryChange,modifier=modifier,enabled=enabled,
                backgroundColor=track,cornerRadius=style.actionRadius,label=hint,labelColor=muted,
                borderColor=style.accent,useLabelAsPlaceholder=true,textStyle=TextStyle(color=ink,fontFamily=style.bodyFontFamily,fontSize=15.sp),
                keyboardOptions=options,keyboardActions=actions,trailingIcon=trailing,singleLine=true)
        } else {
            TextField(value=query,onValueChange=onQueryChange,modifier=modifier,enabled=enabled,singleLine=true,
                textStyle=TextStyle(color=ink,fontFamily=style.bodyFontFamily,fontSize=15.sp),placeholder={Text(hint,color=muted)},
                keyboardOptions=options,keyboardActions=actions,trailingIcon=trailing,shape=RoundedCornerShape(style.actionRadius),
                colors=TextFieldDefaults.colors(focusedContainerColor=track,unfocusedContainerColor=track,
                    focusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent))
        }
        if(enabled && query.isNotBlank()) LegadoMiuixActionButton(stringResource(R.string.search),palette,submit,
            modifier=Modifier.align(Alignment.End),primary=true,minHeight=48.dp)
        else TextButton(onClick={},enabled=false,modifier=Modifier.align(Alignment.End).heightIn(min=48.dp)) { Text(stringResource(R.string.search)) }
    }
}
