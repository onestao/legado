package io.legado.app.ui.book.read

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import kotlin.math.roundToInt

internal fun Modifier.directionalRailDraw(motion: ReaderMenuDirectionalMotion?, slot: ReaderMenuDirectionalMotion.Slot): Modifier =
    if(motion == null) this else drawWithContent {
        val offset=motion.offset(slot,size.height.roundToInt())
        if(offset == 0) drawContent()
        else if(size.height.roundToInt()>0 && kotlin.math.abs(offset)==size.height.roundToInt()) Unit
        else {
            val originalScope=this
            val top=slot == ReaderMenuDirectionalMotion.Slot.TOP
            // Clip the entry boundary; preserve lateral/inward moving shadow.
            clipRect(-size.width, if(top) 0f else -size.height, size.width*2f, if(top) size.height*2f else size.height) {
                translate(top=offset.toFloat()) { originalScope.drawContent() }
            }
        }
    }
