package pl.dan.lite

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout

internal val white = Color.rgb(246, 247, 250)
internal val amber = Color.rgb(255, 186, 99)
internal val slate = Color.rgb(36, 45, 57)
internal val quiet = Color.rgb(170, 183, 200)
internal val dark = Color.rgb(17, 22, 30)
internal fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Context.shape(fill: Int, radius: Int = 12) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(fill)
}

internal fun Context.screenRoot(side: Int = 22) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(dark)
    gravity = Gravity.CENTER_HORIZONTAL
    isFocusableInTouchMode = true
    setPadding(dp(side), dp(8), dp(side), dp(4))
    setOnApplyWindowInsetsListener { v, insets ->
        @Suppress("DEPRECATION")
        v.setPadding(insets.systemWindowInsetLeft + dp(side), insets.systemWindowInsetTop + dp(8),
            insets.systemWindowInsetRight + dp(side), insets.systemWindowInsetBottom + dp(4))
        insets
    }
}

internal fun Context.button(value: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
    isAllCaps = false
    text = value
    textSize = if (resources.configuration.screenWidthDp >= 650) 22f else 17f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(if (primary) dark else white)
    background = shape(if (primary) amber else slate, 18)
    setOnClickListener { action() }
}
