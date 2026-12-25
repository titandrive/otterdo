package io.github.titandrive.otterdo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.exp
import kotlin.math.min

/** How loud the last moments were: a row of round bars gliding to the left, dots while it is quiet. Still until something is heard. */
class Wave @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val unit = resources.displayMetrics.density
    private val thick = 4f * unit
    private val pitch = 7.5f * unit
    /** Over this much at the left the bars fade out. */
    private val fade = 48f * unit
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.mauve) }
    private val full = paint.alpha
    /** The newest at [head]; enough for the widest pane. */
    private val past = FloatArray(200)
    private var head = 0
    /** How far the row has slid towards the next bar, 0 to 1. */
    private var slid = 0f
    private var loud = 0f
    /** [loud] as shown: it follows without jumping. */
    private var level = 0f
    /** All bars' height, 1 while listening; sinks to 0 at a rest. */
    private var gain = 0f
    private var listening = false
    private var last = 0L

    /** The voice right now, 0 to 1; the faint noise of a quiet room does not count. */
    fun hear(level: Float) {
        loud = maxOf(loud, ((level - 0.15f) / 0.85f).coerceIn(0f, 1f))
        if (listening) return
        listening = true
        last = 0L
        postInvalidateOnAnimation()
    }

    fun rest() {
        listening = false
        loud = 0f
        postInvalidateOnAnimation()
    }

    private fun advance() {
        val now = SystemClock.uptimeMillis()
        // After a break, such as a hidden pane, it goes on from where it was.
        val ms = if (last == 0L) 0f else min(now - last, 50L).toFloat()
        last = now
        level += (loud - level) * (1 - exp(-ms / if (loud > level) 35f else 110f))
        // Without news the voice dies away.
        loud *= exp(-ms / 240f)
        gain += ((if (listening) 1f else 0f) - gain) * (1 - exp(-ms / 70f))
        if (!listening) {
            if (gain < 0.01f) { gain = 0f; level = 0f; past.fill(0f) }
            return
        }
        slid += ms / STEP_MS
        while (slid >= 1f) {
            slid -= 1f
            head = (head + 1) % past.size
            past[head] = level
        }
    }

    private fun at(i: Int) = if (i < 0) level else past[(head - i + past.size) % past.size]

    override fun onDraw(canvas: Canvas) {
        advance()
        val mid = height / 2f
        for (i in 0 until past.size - 1) {
            val x = width - thick - (i + slid) * pitch
            if (x < 0) break
            // Each leans on its neighbours, so the row is a curve and not a saw.
            val h = (0.25f * at(i - 1) + 0.5f * at(i) + 0.25f * at(i + 1)) * gain
            // The newest grows out of nothing at the right.
            val wide = thick * min(1f, i + slid)
            val half = (wide + (height - thick) * h * (wide / thick)) / 2
            val left = x + (thick - wide) / 2
            paint.alpha = (full * min(1f, (x + thick) / fade)).toInt()
            canvas.drawRoundRect(left, mid - half, left + wide, mid + half, wide / 2, wide / 2, paint)
        }
        if (listening || gain > 0f) postInvalidateOnAnimation()
    }

    private companion object {
        /** From one bar to the next. */
        const val STEP_MS = 95f
    }
}
