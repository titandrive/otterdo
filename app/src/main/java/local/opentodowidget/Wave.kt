package local.opentodowidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** How loud the last moments were: a row of bars running to the left, dots while it is quiet. */
class Wave @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val unit = resources.displayMetrics.density
    private val thick = 3f * unit
    private val pitch = 6f * unit
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.mauve) }
    /** The newest at [head]; enough for the widest pane. */
    private val past = FloatArray(200)
    private var head = 0
    private var loud = 0f
    private var running = false
    private val tick = object : Runnable {
        override fun run() {
            head = (head + 1) % past.size
            past[head] = loud
            // Without news the voice dies away.
            loud *= 0.75f
            invalidate()
            postDelayed(this, 70)
        }
    }

    /** The voice right now, 0 to 1; the faint noise of a quiet room does not count. */
    fun hear(level: Float) {
        loud = maxOf(loud, ((level - 0.15f) / 0.85f).coerceIn(0f, 1f))
    }

    fun rest() {
        past.fill(0f)
        loud = 0f
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == running) return
        running = isVisible
        removeCallbacks(tick)
        if (isVisible) post(tick)
    }

    override fun onDraw(canvas: Canvas) {
        val mid = height / 2f
        var x = width - thick
        var i = 0
        while (x >= 0 && i < past.size) {
            val half = (thick + (height - thick) * past[(head - i + past.size) % past.size]) / 2
            canvas.drawRoundRect(x, mid - half, x + thick, mid + half, thick / 2, thick / 2, paint)
            x -= pitch
            i++
        }
    }
}
