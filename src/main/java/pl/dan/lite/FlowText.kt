package pl.dan.lite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.widget.EditText
import kotlin.math.min

/** One editable transcript. Keep the start of the line fixed while its tail grows. */
internal class FlowText(context: Context) : EditText(context) {
    private var cursor = Float.POSITIVE_INFINITY
    private var following = false
    private var speechRate = 17f
    private var rate = speechRate
    private var lastFrame = 0L
    private var shift = 0f
    private val visible = Path()

    fun locked(active: Boolean) {
        if (active) {
            clearFocus()
            following = false
            cursor = Float.POSITIVE_INFINITY
            shift = scrollY.toFloat()
            lastFrame = 0
            rate = 17f
        } else if (!following) {
            if (cursor.isFinite()) scrollTo(0, shift.toInt())
            cursor = Float.POSITIVE_INFINITY
        }
        isFocusableInTouchMode = !active
        isFocusable = !active
        isCursorVisible = !active
        invalidate()
    }

    fun revise(value: String, msPerCharacter: Int) {
        val old = text.toString()
        if (old == value) return
        val start = old.commonPrefixWith(value).length
        val suffix = old.commonSuffixWith(value)
        val end = min(suffix.length, min(old.length, value.length) - start)
        val at = min(cursor, old.length.toFloat())
        // Keep a word already visible after an insertion. A shared final
        // letter or period alone should never expose the new words at once.
        val shown = at.toInt() - (old.length - suffix.length)
        val boundary = maxOf(0, suffix.length - end - 1)
        val keep = end > 0 && suffix.indexOf(' ', boundary) in 0 until (shown - 1)
        val advance = if (keep) maxOf(0, value.length - old.length) else 0
        text.replace(start, old.length - end, value, start, value.length - end)
        cursor = if (msPerCharacter == 0) value.length.toFloat() else min(at + advance, value.length.toFloat())
        if (msPerCharacter > 0) speechRate = 1000f / msPerCharacter
        following = true
        invalidate()
    }

    fun move(offset: Float) {
        if (!cursor.isFinite()) shift = 0f
        else if (offset <= cursor) return
        cursor = offset
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val lines = layout
        if (isFocused || lines == null || text.isEmpty() || !cursor.isFinite()) {
            if (isFocused) { following = false; cursor = Float.POSITIVE_INFINITY }
            super.onDraw(canvas)
            return
        }
        // One frame clock, independent of how often the recognizer publishes.
        val dt = (drawingTime - lastFrame).coerceIn(0L, 50L).toFloat()
        lastFrame = drawingTime
        if (following) {
            val left = length() - cursor
            // Vozzy's typewriter smooths changes in backlog and drains the
            // last correction faster once the microphone has stopped.
            val target = if (isFocusable) (left / .35f).coerceIn(rate, 250f)
                else maxOf(speechRate, left / .7f).coerceAtMost(45f)
            rate += (target - rate) * dt / (if (isFocusable) 150f else 800f)
            cursor = min(length().toFloat(), cursor + dt * rate / 1000f)
        }
        var index = cursor.toInt().coerceIn(0, length())
        if (index in 1 until length() && text[index].isLowSurrogate()) index--
        val line = lines.getLineForOffset(index)
        val top = lines.getLineTop(line).toFloat()
        val bottom = lines.getLineBottom(line).toFloat()
        val usable = height - compoundPaddingTop - compoundPaddingBottom
        // Make room for the next line and settle on a whole line at the top.
        val overflow = lines.getLineBottom(min(line + 1, lines.lineCount - 1)) - usable
        val target = if (overflow <= 0) 0f
            else min(top, lines.getLineBottom(lines.getLineForVertical(overflow - 1)).toFloat())
        shift += (target - shift) * min(1f, dt / 75f)
        shift = shift.coerceIn(min(bottom - usable, top), top)
        if (kotlin.math.abs(shift - target) < .5f) shift = target
        if (shift != target || (following && cursor < length())) postInvalidateOnAnimation()
        else if (following && isFocusable) {
            following = false
            cursor = Float.POSITIVE_INFINITY
            scrollTo(0, target.toInt())
            super.onDraw(canvas)
            return
        }
        val save = canvas.save()
        canvas.clipRect(scrollX, scrollY + compoundPaddingTop, scrollX + width, scrollY + height - compoundPaddingBottom)
        canvas.translate((compoundPaddingLeft + scrollX).toFloat(), compoundPaddingTop + scrollY - shift)
        if (index < length()) {
            // While reading, keep the entire draft in place under the lit part.
            // Never show provisional dictation ahead of the reveal cursor.
            if (!following) {
                paint.color = quiet
                lines.draw(canvas)
            }
            visible.reset()
            val left = -compoundPaddingLeft.toFloat()
            visible.addRect(left, 0f, width.toFloat(), top, Path.Direction.CW)
            // Interpolate within the glyph without jumping backwards at a line break.
            val next = Character.offsetByCodePoints(text, index, 1)
            val x = lines.getPrimaryHorizontal(index)
            val right = if (next >= lines.getLineEnd(line)) lines.getLineRight(line)
                else lines.getPrimaryHorizontal(next)
            val edge = x + maxOf(0f, right - x) * ((cursor - index) / (next - index)).coerceIn(0f, 1f)
            visible.addRect(left, top, edge, bottom, Path.Direction.CW)
            canvas.clipPath(visible)
        }
        paint.color = currentTextColor // The previous draw may have used the hint color.
        lines.draw(canvas)
        canvas.restoreToCount(save)
    }
}
