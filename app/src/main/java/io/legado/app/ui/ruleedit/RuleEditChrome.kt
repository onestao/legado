package io.legado.app.ui.ruleedit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.textfield.TextInputLayout
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.*
import io.legado.app.ui.widget.compose.*
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabs
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults

/** Local presentation only; never writes rule data or changes editor filters/listeners. */
internal object RuleEditChrome {
    private fun surface(ctx:Context)=ColorUtils.stripAlpha(ctx.themeCardColorOrDefault())
    private fun ink(ctx:Context,base:Int=ctx.primaryTextColor,bg:Int=surface(ctx))=ColorUtils.readableForeground(base,bg)
    private fun padded(view:View,horizontal:Int,vertical:Int) {
        view.setPaddingRelative(horizontal.dpToPx(),vertical.dpToPx(),horizontal.dpToPx(),vertical.dpToPx())
    }
    fun input(layout:TextInputLayout,field:EditText) {
        val c=field.context
        layout.background=UiCorner.opaqueRounded(surface(c),UiCorner.panelRadius(c))
        padded(layout,12,6)
        val hint=ink(c,c.secondaryTextColor)
        layout.defaultHintTextColor=ColorStateList.valueOf(hint)
        layout.hintTextColor=ColorStateList.valueOf(ink(c,c.accentColor))
        field.setTextColor(ink(c))
        field.setHintTextColor(hint)
        field.minimumHeight=48.dpToPx()
    }
    fun check(view:CompoundButton) {
        view.minimumHeight=48.dpToPx()
        view.setTextColor(ink(view.context))
    }
    fun syntaxColor(context:Context,res:Int):Int {
        val bg=surface(context)
        val chosen=ColorUtils.stripAlpha(ContextCompat.getColor(context,res))
        if(androidx.core.graphics.ColorUtils.calculateContrast(chosen,bg)>=4.5)return chosen
        val fallback=ink(context)
        for(i in 1..10) {
            val adjusted=androidx.core.graphics.ColorUtils.blendARGB(chosen,fallback,i/10f)
            if(androidx.core.graphics.ColorUtils.calculateContrast(adjusted,bg)>=4.5)return adjusted
        }
        return fallback
    }
    fun sourceForm(root:ViewGroup,vararg controls:View) {
        controls.forEach { control ->
            control.minimumHeight=48.dpToPx()
            if(control is CompoundButton) check(control)
        }
        // Existing two settings strips retain real spinner and checked listeners.
        controls.mapNotNull { it.parent as? ViewGroup }.distinct().forEach { group ->
            group.setBackgroundColor(surface(group.context))
            for(i in 0 until group.childCount) {
                val child=group.getChildAt(i)
                if(child is TextView) child.setTextColor(ink(child.context))
            }
        }
    }
    fun replaceForm(root:ViewGroup) {
        root.setBackgroundColor(surface(root.context))
        fun visit(view:View) {
            when(view) {
                is TextInputLayout -> view.editText?.let { field -> input(view,field) }
                is CompoundButton -> check(view)
                is TextView -> if(view !is EditText) {
                    view.setTextColor(ink(view.context))
                    if(view.parent===root) ViewCompat.setAccessibilityHeading(view,true)
                }
                is ViewGroup -> for(i in 0 until view.childCount)visit(view.getChildAt(i))
            }
        }
        for(i in 0 until root.childCount)visit(root.getChildAt(i))
    }
    fun debug(help:ViewGroup,search:SearchView,logs:View,vararg commands:TextView) {
        val c=help.context
        val bg=surface(c)
        logs.setBackgroundColor(bg)
        search.minimumHeight=48.dpToPx()
        search.layoutParams=search.layoutParams.apply { height=maxOf(height,48.dpToPx()) }
        // The existing custom SearchView reapplies its own theme-aware field styling on layout.
        TopBarSearchStyle.apply(search)
        val body=help.getChildAt(0) as? ViewGroup
        body?.background=UiCorner.opaqueRounded(bg,UiCorner.panelRadius(c))
        val commandSet=commands.toSet()
        fun headings(group:ViewGroup) {
            for(i in 0 until group.childCount) {
                val v=group.getChildAt(i)
                if(v is ViewGroup) headings(v)
                else if(v is TextView && v !in commandSet) {
                    v.setTextColor(ink(c,c.secondaryTextColor,bg))
                    v.setPaddingRelative(v.paddingStart,10.dpToPx(),v.paddingEnd,4.dpToPx())
                    ViewCompat.setAccessibilityHeading(v,true)
                }
            }
        }
        body?.let { headings(it) }
        commands.forEach { command ->
            val card=ColorUtils.stripAlpha(c.themeMutedColorOrDefault())
            val r=UiCorner.panelRadius(c)
            command.background=RippleDrawable(ColorStateList.valueOf(ColorUtils.adjustAlpha(c.accentColor,.18f)),
                UiCorner.opaqueRounded(card,r),UiCorner.opaqueRounded(Color.WHITE,r))
            command.setTextColor(ink(c,c.primaryTextColor,card))
            command.minimumHeight=48.dpToPx()
        }
    }
    fun log(text:TextView) {
        val c=text.context
        text.setTextColor(ink(c))
        text.setLinkTextColor(ink(c,c.accentColor))
        padded(text,12,8)
        // Existing textIsSelectable/autoLink remains intact.
    }
}

internal fun debugPrefixCompletion(prefix:String,query:String?):Pair<String,Boolean> =
    if(query.isNullOrBlank()||query.length<=2) prefix to false
    else (if(query.startsWith(prefix))query else prefix+query) to true

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleEditorTabs(selected:Int,onSelect:(Int)->Unit) {
    val labels=listOf(stringResource(R.string.source_tab_base),stringResource(R.string.source_tab_start),
        stringResource(R.string.source_tab_list),stringResource(R.string.p8d_webview))
    val index=selected.coerceIn(labels.indices)
    val style=rememberAppDialogStyle()
    val face=style.surface.copy(alpha=1f)
    val track=opaqueChromeSurface(style.fieldSurface,face,AppConfig.isNightTheme)
    val active=readableChromeColor(style.accent,track)
    val inactive=readableChromeColor(style.secondaryText,track)
    val scale=LocalDensity.current.fontScale
    if(useMiuixChrome()) {
        MiuixTabs(tabs=labels,selectedTabIndex=index,onTabSelected={if(it in labels.indices)onSelect(it)},
            modifier=Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),
            height=maxOf(54f,46f*scale).dp,minWidth=maxOf(64f,48f*scale).dp,maxWidth=maxOf(112f,88f*scale).dp,
            colors=MiuixTabDefaults.tabRowColors(backgroundColor=track,contentColor=inactive,
                selectedBackgroundColor=active,selectedContentColor=readableChromeColor(style.onAccent,active)))
    } else PrimaryScrollableTabRow(selectedTabIndex=index,containerColor=track,contentColor=active,edgePadding=8.dp,
        indicator={TabRowDefaults.PrimaryIndicator(modifier=Modifier.tabIndicatorOffset(index,matchContentSize=true),color=active)}) {
        labels.forEachIndexed { i,label ->
            Tab(selected=i==index,onClick={onSelect(i)},modifier=Modifier.heightIn(min=48.dp),
                selectedContentColor=active,unselectedContentColor=inactive,text={Text(label,fontFamily=style.bodyFontFamily,maxLines=2)})
        }
    }
}
