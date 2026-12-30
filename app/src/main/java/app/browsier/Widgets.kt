package app.browsier

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs

fun Context.glyph(res: Int, tint: Int = color(R.color.slate)): ImageView = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
}

fun Context.tappable(view: View, fill: Int, radius: Int, onClick: () -> Unit) {
    view.background = RippleDrawable(ColorStateList.valueOf(color(R.color.line)), rounded(fill, radius), rounded(-1, radius))
    view.isClickable = true
    view.isFocusable = true
    view.setOnClickListener { onClick() }
}

/** An icon with a short name under it, used in the menu and the quick row. */
fun Context.cell(res: Int, label: String, onClick: () -> Unit): LinearLayout = column().apply {
    gravity = Gravity.CENTER
    add(glyph(res), dp(22), dp(22))
    val name = text(label, 11f)
    name.gravity = Gravity.CENTER
    name.maxLines = 1
    add(name, -1, -2)
    tappable(this, 0, 16, onClick)
}

/** A rounded group with an optional small heading. */
fun Context.card(title: String = ""): LinearLayout = column().apply {
    background = rounded(color(R.color.surface), 22)
    setPadding(dp(8), dp(8), dp(8), dp(8))
    if (title.isNotEmpty()) add(text(title, 12f, color(R.color.mute), true), margin = 4)
}

/** A row with an icon, a title and an optional second line. */
fun Context.line(res: Int, title: String, detail: String = "", onClick: () -> Unit): LinearLayout = row().apply {
    setPadding(dp(8), dp(8), dp(8), dp(8))
    minimumHeight = dp(48)
    add(glyph(res), dp(22), dp(22))
    val words = column()
    words.setPadding(dp(12), 0, 0, 0)
    val name = text(title, 14f, bold = true)
    name.maxLines = 2
    words.add(name)
    if (detail.isNotEmpty()) {
        val small = text(detail, 12f, color(R.color.mute))
        small.maxLines = 2
        words.add(small)
    }
    add(words, 0, -2, 1f)
    tappable(this, 0, 14, onClick)
}

/** The on/off switch: the knob slides, and grows a little while pressed. */
@SuppressLint("ViewConstructor")
class Toggle(context: Context, private val on: Boolean, moved: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var at = if (on) 1f else 0f

    init {
        if (moved) {
            at = if (on) 0f else 1f
            ValueAnimator.ofFloat(at, if (on) 1f else 0f).apply {
                duration = 340
                interpolator = OvershootInterpolator(1.4f)
                addUpdateListener { at = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.clearShadowLayer()
        paint.color = if (on) context.color(R.color.brand) else (context.color(R.color.slate) and 0x00FFFFFF) or 0x52000000
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        val r = h / 2 - context.dp(3)
        paint.color = -1
        paint.setShadowLayer(context.dp(2).toFloat(), 0f, context.dp(1).toFloat(), 0x55000000)
        canvas.drawCircle(h / 2 + at * (width - h), h / 2, r, paint)
    }
}

/** A panel that closes when pushed away: down for bottom sheets (direction 1), up for the site menu (-1). */
@SuppressLint("ViewConstructor")
class SwipeScroll(context: Context, private val direction: Int, private val onClose: () -> Unit) : ScrollView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var startTime = 0L
    private var edge = false
    private var dragging = false

    private fun begin(e: MotionEvent) {
        startX = e.rawX
        startY = e.rawY
        startTime = e.eventTime
        edge = !canScrollVertically(-direction)
        dragging = false
    }

    private fun started(e: MotionEvent): Boolean {
        val d = (e.rawY - startY) * direction
        return edge && d > slop && d > abs(e.rawX - startX)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) begin(e)
        if (e.actionMasked == MotionEvent.ACTION_MOVE && started(e)) {
            dragging = true
            return true
        }
        return super.onInterceptTouchEvent(e)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val d = ((e.rawY - startY) * direction).coerceAtLeast(0f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { super.onTouchEvent(e); return true }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && started(e)) dragging = true
                if (dragging) { translationY = d * direction; return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                val fast = d / (e.eventTime - startTime).coerceAtLeast(1L) > 0.45f * resources.displayMetrics.density
                if (e.actionMasked == MotionEvent.ACTION_UP && (d > context.dp(90) || fast)) {
                    animate().translationY(direction * height.toFloat()).setDuration(220)
                        .withEndAction { onClose(); translationY = 0f }.start()
                } else animate().translationY(0f).setDuration(280).start()
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}
