package app.browsier

import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/** A bar button: tap to use it, hold until it lifts, then drag it. */
@SuppressLint("ClickableViewAccessibility")
fun liftable(
    view: View,
    onTap: () -> Unit,
    onLift: (Float, Float) -> Unit,
    onMove: (Float, Float) -> Unit,
    onDrop: (Boolean) -> Unit
) {
    var x = 0f
    var y = 0f
    var lifted = false
    var gone = false
    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    val lift = Runnable {
        lifted = true
        view.isPressed = false
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onLift(x, y)
    }
    view.setOnClickListener { onTap() }
    view.setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = e.rawX
                y = e.rawY
                lifted = false
                gone = false
                v.isPressed = true
                v.postDelayed(lift, 340)
            }
            MotionEvent.ACTION_MOVE -> if (lifted) onMove(e.rawX, e.rawY)
            else if (hypot(e.rawX - x, e.rawY - y) > slop) {
                gone = true
                v.isPressed = false
                v.removeCallbacks(lift)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.removeCallbacks(lift)
                v.isPressed = false
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (lifted) onDrop(up) else if (up && !gone) v.performClick()
            }
        }
        true
    }
}
