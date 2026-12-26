package io.legado.app.ui.book.audio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.ui.widget.compose.useMiuixChrome
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import io.legado.app.R
import io.legado.app.ui.book.read.config.CompactRateSlider
import io.legado.app.ui.book.read.config.PlayerControlPopupDialog
import io.legado.app.ui.book.read.config.PlayerControlPopupFrame
import kotlin.math.roundToInt

/** Same visual frame/slider, audio's separate media rate and timer contracts. */
@Composable
internal fun AudioPlayerRateSheet(timer: Boolean, state: AudioPlayerUiState,
    onTimer:(Int)->Unit, onSpeed:(Float)->Unit,onDismiss:()->Unit, backdrop:LegadoBackdrop? = null) {
    val actual=if(timer)state.timerMinute.coerceIn(0,180) else (state.speed*100).roundToInt().coerceIn(50,300)
    val value=if(timer) {
        if(actual==0)stringResource(R.string.timer_off_state) else stringResource(R.string.timer_m,actual)
    } else "%.1f×".format(java.util.Locale.ROOT,audioPopupSpeed(actual))
    val title=stringResource(if(timer) R.string.set_timer else R.string.speed_control)
    PlayerControlPopupDialog(onDismiss,inlineHost=true,inlineBackdrop=backdrop,modalLabel=title,dismissLabel=stringResource(R.string.back)){window,localBackdrop->
        PlayerControlPopupFrame(window,title,value,onDismiss,localBackdrop,stringResource(R.string.back),R.drawable.ic_check,smoothAcquisition=true){style->
            var draft by remember(timer,state.bookUrl,actual) { mutableIntStateOf(actual) }
            CompactRateSlider(draft.toFloat(),{raw->
                val next=if(timer)raw.roundToInt().coerceIn(0,180) else (raw/10f).roundToInt().times(10).coerceIn(50,300)
                if(next!=draft) {
                    draft=next
                    if(timer)onTimer(next) else if(state.serviceRunning)onSpeed(audioPopupSpeed(next))
                }
            },{},style,if(timer)0f..180f else 50f..300f,if(timer)0 else 24,
                enabled=timer || state.serviceRunning,modifier=Modifier.testTag("audio-rate-slider"),
                label=stringResource(if(timer)R.string.set_timer else R.string.speed_control),valueLabel=value)
            // Stay open and show the actual timer-state receipt, rather than
            // conflating closing the sheet with cancelling the timer. Zero is
            // the existing idempotent off command, not a zero-minute timer.
            if(timer) LegadoMiuixActionButton(
                text=stringResource(R.string.timer_turn_off),palette=style.toMiuixPalette(),
                onClick={draft=0;onTimer(0)},
                modifier=Modifier.fillMaxWidth().testTag("audio-timer-off"),minHeight=48.dp)
            if(!timer && !state.serviceRunning) Text(stringResource(R.string.audio_player_speed_requires_playback),color=style.secondaryText)
        }
    }
}

@Composable
internal fun AudioPlayerCacheRangeSheet(state:AudioPlayerUiState,onDismiss:()->Unit,onCache:(String,IntRange)->Unit, backdrop:LegadoBackdrop? = null) {
    var first by remember(state.bookUrl) { mutableStateOf((state.chapterIndex+1).coerceIn(1,state.cacheTotal.coerceAtLeast(1)).toString()) }
    var last by remember(state.bookUrl) { mutableStateOf(state.cacheTotal.coerceAtLeast(1).toString()) }
    val range=audioCacheChapterRange(first,last,state.cacheTotal)
    val title=stringResource(R.string.offline_cache)
    PlayerControlPopupDialog(onDismiss,inlineHost=true,inlineBackdrop=backdrop,modalLabel=title,dismissLabel=stringResource(R.string.cancel)){window,localBackdrop->
        PlayerControlPopupFrame(window,title,"",onDismiss,localBackdrop,stringResource(R.string.cancel),R.drawable.ic_arrow_back,smoothAcquisition=true){style->
            AudioRangeField(first,stringResource(R.string.start_chapter),style,"audio-cache-start"){first=it}
            AudioRangeField(last,stringResource(R.string.end),style,"audio-cache-end"){last=it}
            if(range==null)Text(stringResource(R.string.audio_player_invalid_cache_range),color=style.danger)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val palette=style.toMiuixPalette()
                LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onDismiss,Modifier.weight(1f),minHeight=48.dp)
                if(range!=null)LegadoMiuixActionButton(stringResource(R.string.confirm),palette,{
                    onDismiss();onCache(state.bookUrl,range)
                },Modifier.weight(1f).testTag("audio-cache-confirm"),primary=true,minHeight=48.dp)
            }
        }
    }
}

@Composable
private fun AudioRangeField(value:String,label:String,style:AppDialogStyle,tag:String,onChange:(String)->Unit) {
    val change:(String)->Unit={ if(it.length<=10 && it.all(Char::isDigit))onChange(it) }
    if(useMiuixChrome()) MiuixTextField(value=value,onValueChange=change,label=label,
        modifier=Modifier.fillMaxWidth().testTag(tag),singleLine=true,minLines=1,maxLines=1,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),backgroundColor=style.fieldSurface,
        labelColor=style.secondaryText,borderColor=style.accent,cornerRadius=style.actionRadius,
        textStyle=MaterialTheme.typography.bodyMedium.copy(color=style.primaryText))
    else OutlinedTextField(value=value,onValueChange=change,label={Text(label)},singleLine=true,
        modifier=Modifier.fillMaxWidth().testTag(tag),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
        shape=RoundedCornerShape(style.actionRadius),colors=OutlinedTextFieldDefaults.colors(
            focusedTextColor=style.primaryText,unfocusedTextColor=style.primaryText,
            focusedContainerColor=style.fieldSurface,unfocusedContainerColor=style.fieldSurface,
            focusedBorderColor=style.accent,unfocusedBorderColor=style.stroke))
}
