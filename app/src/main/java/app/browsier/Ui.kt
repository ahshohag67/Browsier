package app.browsier

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.color(id: Int): Int = resources.getColor(id, theme)

fun Context.rounded(fill: Int, radius: Int, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

fun Context.text(value: String, size: Float = 14f, tint: Int = color(R.color.ink), bold: Boolean = false): TextView =
    TextView(this).apply {
        text = value
        textSize = size
        setTextColor(tint)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

fun Context.button(label: String, fill: Int = color(R.color.surface), tint: Int = color(R.color.ink), onClick: () -> Unit): TextView =
    text(label, 14f, tint).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = RippleDrawable(
            ColorStateList.valueOf(color(R.color.line)),
            rounded(fill, 16),
            rounded(-1, 16)
        )
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

fun Context.column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row(): LinearLayout = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

/** Adds a child with margins given in dp. */
fun LinearLayout.add(view: View, width: Int = -1, height: Int = -2, weight: Float = 0f, margin: Int = 0): View {
    val params = LinearLayout.LayoutParams(width, height, weight)
    val m = context.dp(margin)
    params.setMargins(m, m, m, m)
    addView(view, params)
    return view
}
