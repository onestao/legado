package io.legado.app.ui.book.audio

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.model.AudioPlay
import io.legado.app.service.AudioPlayService
import io.legado.app.ui.widget.compose.*
import kotlin.math.roundToInt

class SliderPopup(private val context:Context,private val name:Int): PopupWindow(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT) {
    companion object { const val TIMER=1; const val SPEED=2 }
    private var progress by mutableIntStateOf(0)
    private val compose=ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent { LegadoComposeTheme { Controls() } }
    }
    init { contentView=compose; isTouchable=true; isOutsideTouchable=false; isFocusable=true; refresh() }
    private fun refresh() {
        progress=if(name==TIMER) AudioPlayService.timeMinute.coerceIn(0,180) else (AudioPlayService.playSpeed*100).toInt().coerceIn(50,300)
    }
    override fun showAsDropDown(anchor:View?,xoff:Int,yoff:Int,gravity:Int) {
        anchor?.let { compose.installViewTreeOwnersFrom(it,context) }
        refresh(); super.showAsDropDown(anchor,xoff,yoff,gravity)
    }
    override fun showAtLocation(parent:View?,gravity:Int,x:Int,y:Int) {
        parent?.let { compose.installViewTreeOwnersFrom(it,context) }
        refresh(); super.showAtLocation(parent,gravity,x,y)
    }
    @Composable private fun Controls() {
        val style=rememberAppDialogStyle()
        val palette=style.toMiuixPalette()
        val timer=name==TIMER
        LegadoMiuixCard(Modifier.fillMaxWidth(),style.surface,style.primaryText,style.panelRadius,PaddingValues(horizontal=20.dp,vertical=12.dp)) {
            Text(if(timer) {
                if(progress==0)context.getString(R.string.timer_off_state) else context.getString(R.string.timer_m,progress)
            } else "%.1fX".format(audioPopupSpeed(progress)),
                color=style.primaryText,fontFamily=style.bodyFontFamily,modifier=Modifier.align(Alignment.CenterHorizontally))
            LegadoMiuixSlider(progress.toFloat(),{value->
                val next=if(timer)value.roundToInt().coerceIn(0,180) else value.roundToInt().coerceIn(50,300)
                if(next!=progress){
                    progress=next
                    if(timer)AudioPlay.setTimer(next) else AudioPlay.setSpeed(audioPopupSpeed(next))
                }
            },palette,valueRange=if(timer)0f..180f else 50f..300f,steps=if(timer)0 else 24)
            if(timer) LegadoMiuixActionButton(context.getString(R.string.timer_turn_off),palette,
                onClick={progress=0;AudioPlay.setTimer(0)},modifier=Modifier.fillMaxWidth(),minHeight=48.dp)
        }
    }
}
internal fun audioPopupSpeed(progress:Int):Float=(progress.coerceIn(50,300)/10f).roundToInt()/10f
