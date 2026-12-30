package app.browsier

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * The middle button. Tap: search. Hold: site menu. Drag up: tabs and menu; drag past the
 * middle of the screen and let go: a new entrance.
 * Push sideways: change tab. After a hold, sliding never opens search.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PullButton(context: Context, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun openness(): Float
        fun travel(): Float
        fun onPress()
        fun onHold()
        fun onHoldEnd()
        fun onDrag(open: Float)
        fun onFar(y: Float)
        fun onEnter(): Boolean
        fun onSlide(dx: Float)
        fun onRelease(open: Boolean)
        fun onSwitch(direction: Int)
        fun onEnd()
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downOpen = 0f
    private var downTime = 0L
    private var axis = 0
    private var held = false
    private val hold = Runnable {
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener.onHold()
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = "Search. Pull up for tabs and menu"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                downOpen = listener.openness()
                downTime = event.eventTime
                axis = 0
                held = false
                animate().scaleX(0.96f).scaleY(0.94f).setDuration(120).start()
                if (downOpen == 0f) {
                    listener.onPress()
                    postDelayed(hold, 480)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (axis == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                    axis = if (abs(dy) >= abs(dx)) 2 else 1
                    removeCallbacks(hold)
                    if (held) listener.onHoldEnd()
                }
                if (axis == 2) {
                    listener.onDrag((downOpen - dy / listener.travel()).coerceIn(0f, 1f))
                    if (downOpen == 0f) listener.onFar(event.rawY)
                }
                if (axis == 1 && downOpen == 0f) listener.onSlide(dx)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                listener.onEnd()
                animate().scaleX(1f).scaleY(1f).setDuration(220).start()
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                when {
                    axis == 0 && !cancelled && !held -> performClick()
                    axis == 2 && !cancelled && downOpen == 0f && listener.onEnter() -> Unit
                    axis == 2 -> {
                        val fast = abs(dy) / (event.eventTime - downTime).coerceAtLeast(1L) > 0.4f * resources.displayMetrics.density
                        listener.onRelease(if (fast) dy < 0 else listener.openness() > 0.45f)
                    }
                    axis == 1 && !cancelled && downOpen == 0f && abs(dx) > context.dp(45) ->
                        listener.onSwitch(if (dx < 0) 1 else -1)
                }
            }
        }
        return true
    }
}
