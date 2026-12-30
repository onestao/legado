package io.legado.app.ui.main

import android.view.MotionEvent

/** Visual observer only: a second pointer revokes the rim gesture until a
 * fresh single-pointer DOWN. No event is consumed or translated. */
internal class MainChromeRimGesture {
    private var pointerId = -1

    fun reset() { pointerId = -1 }

    fun observe(action: Int, pointerCount: Int, firstPointerId: Int, enabled: Boolean): Boolean {
        if (!enabled || pointerCount != 1 || firstPointerId < 0) {
            reset()
            return false
        }
        return when (action) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = firstPointerId
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointerId == firstPointerId) true else {
                    reset()
                    false
                }
            }
            else -> {
                reset()
                false
            }
        }
    }
}
