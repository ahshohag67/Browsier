package app.browsier

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/** The flat middle button: tap to search, drag up for tabs and menu, push sideways to change tab. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PullButton(context: Context, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun openness(): Float
        fun travel(): Float
        fun onDrag(open: Float)
        fun onRelease(open: Boolean)
        fun onSwitch(direction: Int)
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downOpen = 0f
    private var downTime = 0L
    private var axis = 0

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
                animate().scaleX(0.96f).scaleY(0.92f).setDuration(120).start()
            }
            MotionEvent.ACTION_MOVE -> {
                if (axis == 0 && (abs(dx) > slop || abs(dy) > slop)) axis = if (abs(dy) >= abs(dx)) 2 else 1
                if (axis == 2) listener.onDrag((downOpen - dy / listener.travel()).coerceIn(0f, 1f))
                if (axis == 1 && downOpen == 0f) {
                    val limit = context.dp(56)
                    translationX = sign(dx) * limit * (1f - exp(-abs(dx) / context.dp(70)))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                bounceBack()
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                when {
                    axis == 0 && !cancelled -> performClick()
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

    private fun bounceBack() {
        animate().translationX(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(android.view.animation.OvershootInterpolator(3f))
            .setDuration(450).start()
    }
}
