package pl.dan.lite

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import android.widget.LinearLayout.LayoutParams

private val surface = Color.rgb(25, 32, 43)
internal val lineColor = Color.rgb(48, 58, 72)
private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

internal fun Context.caption(title: String, size: Int = 15, color: Int = white, strong: Boolean = false) =
    TextView(this).apply {
        text = title
        textSize = size.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        if (strong) typeface = medium
        includeFontPadding = false
    }

internal fun Button.tint(fill: Int, ink: Int, outline: Boolean = false) {
    setTextColor(ink)
    val base = context.shape(fill, 10)
    if (outline) base.setStroke(maxOf(1, context.dp(1)), amber)
    background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), base, context.shape(white, 10))
}

internal fun Context.action(title: String, fill: Int = slate, ink: Int = white, run: () -> Unit) =
    Button(this).apply {
        text = title
        isAllCaps = false
        typeface = medium
        textSize = 15f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        tint(fill, ink)
        setOnClickListener { run() }
    }

internal fun LinearLayout.add(item: View, weight: Float = 0f, top: Int = 0, gap: Int = 0) {
    addView(item, LayoutParams(if (weight > 0) 0 else -2, -2, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(gap)
    })
}

internal fun Context.strip() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

// A section stacks vertically on narrow displays. Small labels keep a full finger-sized hit target.
internal class SettingsPanel(context: Context, heading: String, private val compact: Boolean,
                             private val minimal: Boolean) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        background = context.shape(surface, 17)
        val pad = context.dp(if (compact) 12 else 20)
        setPadding(pad, context.dp(if (compact) 4 else 17), pad, context.dp(if (compact) 3 else 11))
        if (!minimal) add(context.caption(heading, 18, white, true))
    }

    private fun title(name: String, hint: String, value: TextView? = null) {
        val row = context.strip()
        row.add(context.caption(name, 16, white, true), 1f)
        if (value != null) row.add(value, gap = 6)
        addView(row, LayoutParams(-1, -2).apply { topMargin = context.dp(if (compact) 5 else 14) })
        if (!minimal && hint.isNotEmpty()) add(context.caption(hint, 13, quiet), top = 3)
    }

    fun toggle(name: String, hint: String, checked: Boolean, change: (Boolean) -> Unit) {
        val row = context.strip()
        val words = LinearLayout(context).apply {
            orientation = VERTICAL
            add(context.caption(name, 16, white, true))
            if (!minimal) add(context.caption(hint, 13, quiet), top = 3)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val toggle = Switch(context).apply {
            isChecked = checked
            contentDescription = "$name. $hint"
            minHeight = context.dp(if (compact) 48 else 56)
            switchMinWidth = context.dp(48)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(amber, quiet))
            trackTintList = ColorStateList(states, intArrayOf(amber, quiet))
            setOnCheckedChangeListener { _, on -> change(on) }
        }
        row.add(words, 1f)
        row.add(toggle, gap = 8)
        row.setOnClickListener { toggle.performClick() }
        row.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(row, LayoutParams(-1, -2).apply { topMargin = context.dp(if (compact) 0 else 6) })
    }

    fun <T> choices(name: String, value: T, options: List<Pair<T, String>>, change: (T) -> Unit): (T) -> Unit {
        if (name.isNotEmpty()) title(name, "")
        val row = context.strip()
        fun select(key: T) {
            options.forEachIndexed { index, (id, _) ->
                val cell = row.getChildAt(index) as Button
                cell.isSelected = id == key
                if (cell.isSelected) cell.tint(Color.rgb(59, 49, 39), amber, true) else cell.tint(slate, white)
            }
        }
        options.forEachIndexed { index, (key, label) ->
            val cell = context.action(label) { select(key); change(key) }.apply {
                setPadding(context.dp(3), context.dp(5), context.dp(3), context.dp(5))
                textSize = 14f
            }
            row.add(cell, 1f, gap = if (index == 0) 0 else 5)
        }
        select(value)
        addView(row, LayoutParams(-1, -2).apply { topMargin = context.dp(if (compact) 4 else 9) })
        return ::select
    }

    fun slider(name: String, hint: String, values: IntProgression, initial: Int,
               format: (Int) -> String, change: (Int) -> Unit) {
        val number = context.caption(format(initial), 16, amber, true).apply {
            fontFeatureSettings = "tnum"
        }
        title(name, hint, number)
        val bar = SeekBar(context).apply {
            max = (values.last - values.first) / values.step
            progress = (initial - values.first) / values.step
            keyProgressIncrement = 1
            contentDescription = "$name, ${number.text}"
            thumbTintList = ColorStateList.valueOf(amber)
            progressTintList = ColorStateList.valueOf(amber)
            progressBackgroundTintList = ColorStateList.valueOf(lineColor)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                    val actual = values.first + value * values.step
                    number.text = format(actual)
                    view.contentDescription = "$name, ${number.text}"
                    change(actual)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        val row = context.strip()
        fun step(icon: String, label: String, delta: Int) = context.action(icon, Color.TRANSPARENT, quiet) {
            bar.progress += delta
        }.apply {
            textSize = 22f
            setPadding(0, 0, 0, 0)
            contentDescription = "$label — $name"
        }
        row.addView(step("−", "Zmniejsz", -1), LayoutParams(context.dp(48), context.dp(48)))
        row.addView(bar, LayoutParams(0, context.dp(48), 1f))
        row.addView(step("+", "Zwiększ", 1), LayoutParams(context.dp(48), context.dp(48)))
        addView(row, LayoutParams(-1, -2).apply {
            marginStart = -context.dp(10)
            marginEnd = -context.dp(10)
        })
    }
}
