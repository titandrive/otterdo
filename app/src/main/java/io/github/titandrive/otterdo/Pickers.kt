package io.github.titandrive.otterdo

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** A pane that can ask for a day or a time on a small card of this app's own, in place of the system's. A tap beside the card closes it. */
abstract class PickerActivity : SheetActivity() {
    private var picker: Dialog? = null

    override fun onDestroy() {
        picker?.dismiss()
        super.onDestroy()
    }

    private fun card(width: Int = px(340f), build: (LinearLayout, close: () -> Unit) -> Unit) {
        picker?.dismiss()
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10f), px(10f), px(10f), px(12f))
        }
        build(body) { d.dismiss() }
        // On a screen too short for it, it scrolls.
        d.setContentView(ScrollView(this).apply {
            setBackgroundResource(R.drawable.picker_bg)
            isVerticalScrollBarEnabled = false
            addView(body)
        })
        d.setCanceledOnTouchOutside(true)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(width, resources.displayMetrics.widthPixels - px(24f)), WRAP_CONTENT)
        }
        picker = d
        d.show()
    }

    private fun View.tapped(run: () -> Unit) = setOnClickListener {
        Haptics.click(this@PickerActivity)
        run()
    }

    /** A day alone: the one tapped is the one picked. */
    protected fun pickDate(from: LocalDate, done: (LocalDate) -> Unit) = card { body, close ->
        calendar(body, from) {
            close()
            done(it)
        }
    }

    /** A time alone. */
    protected fun pickClock(from: LocalTime, done: (LocalTime) -> Unit) = card { body, close ->
        var at = from
        clock(body, from, false) { if (it != null) at = it }
        set(body) {
            close()
            done(at)
        }
    }

    /** A day and, if wanted, a time on it, on one card: side by side where the screen has the width, else the time under the days. */
    protected fun pickWhen(day: LocalDate, time: LocalTime?, done: (LocalDate, LocalTime?) -> Unit) {
        val wide = resources.displayMetrics.widthPixels >= px(430f)
        card(px(if (wide) 480f else 400f)) { body, close ->
            var date = day
            var at = time
            if (wide) {
                val row = LinearLayout(this)
                val days = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                calendar(days, day) { date = it }
                clock(times, time, true, true) { at = it }
                row.addView(days, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(times, LinearLayout.LayoutParams(px(150f), WRAP_CONTENT).apply { marginStart = px(12f) })
                body.addView(row)
            } else {
                calendar(body, day) { date = it }
                clock(body, time, true) { at = it }
            }
            set(body) {
                close()
                done(date, at)
            }
        }
    }

    private fun set(body: LinearLayout, tap: () -> Unit) = body.addView(text("Set", R.color.on_accent, 16f).apply {
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.save_bg)
        tapped(tap)
    }, LinearLayout.LayoutParams(MATCH_PARENT, px(44f)).apply { topMargin = px(12f) })

    /** One month at a time, [from] marked; the arrows or a swipe turn it, held an arrow turns a year. */
    private fun calendar(body: LinearLayout, from: LocalDate, onPick: (LocalDate) -> Unit) {
        var chosen = from
        var month = YearMonth.from(from)
        val start = DayOfWeek.of(Prefs(this).weekStart)
        val name = text("", R.color.text, 16.5f).apply { gravity = Gravity.CENTER }
        val pages = Swiped(this)

        fun show() {
            name.text = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).format(month)
            pages.removeAllViews()
            pages.addView(MonthView(this, month, month.atDay(1), start, false, mono).apply {
                selected = chosen
                this.onPick = {
                    chosen = it
                    selected = it
                    invalidate()
                    onPick(it)
                }
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        fun turn(months: Long) {
            month = month.plusMonths(months)
            show()
        }
        pages.onSwipe = { turn(it) }

        fun arrow(by: Long, says: String) = glyph(R.drawable.ic_chevron_right, R.color.subtext1, 12f).apply {
            contentDescription = says
            if (by < 0) rotation = 180f
            setBackgroundResource(ripple())
            tapped { turn(by) }
            setOnLongClickListener {
                turn(by * 12)
                true
            }
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(arrow(-1, "Previous month"), LinearLayout.LayoutParams(px(48f), px(48f)))
        head.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(arrow(1, "Next month"), LinearLayout.LayoutParams(px(48f), px(48f)))
        body.addView(head)

        // As far in as the days under it.
        val week = LinearLayout(this).apply { setPadding(px(8f), 0, px(8f), 0) }
        for (i in 0L until 7L) {
            week.addView(
                text(start.plus(i).getDisplayName(TextStyle.NARROW, Locale.ENGLISH), R.color.subtext1, 13f).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(0, MATCH_PARENT, 1f),
            )
        }
        body.addView(week, LinearLayout.LayoutParams(MATCH_PARENT, px(32f)))
        // Room for six weeks, so the card keeps its size from month to month.
        body.addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, px(225f)))
        show()
    }

    /**
     * The hour and the minutes to tap: quarters, or with a tap on the minutes every five and one
     * more or less. As a [column] beside the days, those take the hours' place. [from] null is no time, which [clearable] lets it go back to. [onPick] is told every change.
     */
    private fun clock(body: LinearLayout, from: LocalTime?, clearable: Boolean, column: Boolean = false, onPick: (LocalTime?) -> Unit) {
        val clock24 = DateFormat.is24HourFormat(this)
        // Where the first tap starts from when there is no time yet.
        val next = LocalTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0)
        var at = from?.withSecond(0)?.withNano(0)
        var pm = (at ?: next).hour >= 12
        // Minutes the quarters do not have need the others to be seen.
        var fine = !column && (at?.minute ?: 0) % 15 != 0
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), 0, 0, 0)
        }
        val halves = LinearLayout(this)
        val hours = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val minutes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun cell(words: String, on: Boolean, tap: () -> Unit): TextView = text(words, if (on) R.color.on_accent else R.color.text, 14.5f).apply {
            gravity = Gravity.CENTER
            setBackgroundResource(if (on) R.drawable.save_bg else R.drawable.task_chip_bg)
            tapped(tap)
        }

        fun grid(into: LinearLayout, columns: Int, cells: List<View>) {
            into.removeAllViews()
            for (row in cells.chunked(columns)) {
                val line = LinearLayout(this)
                for (c in row) line.addView(c, LinearLayout.LayoutParams(0, px(if (column) 32f else 36f), 1f).apply { if (line.childCount > 0) marginStart = px(6f) })
                into.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (into.childCount > 0) topMargin = px(6f) })
            }
        }

        fun show() {
            fun change(to: LocalTime?) {
                at = to
                onPick(to)
                show()
            }
            val t = at
            head.removeAllViews()
            if (t == null) head.addView(text(getString(R.string.no_time), R.color.muted, 18f)) else {
                head.addView(text(if (clock24) "%02d".format(t.hour) else "${(t.hour + 11) % 12 + 1}", R.color.mauve, 26f))
                head.addView(text(":%02d".format(t.minute), if (fine) R.color.mauve else R.color.text, 26f).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = "Minutes"
                    tapped {
                        fine = !fine
                        show()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                if (clearable) head.addView(glyph(R.drawable.ic_x, R.color.subtext1, 13f).apply {
                    contentDescription = getString(R.string.no_time)
                    tapped {
                        fine = false
                        change(null)
                    }
                }, LinearLayout.LayoutParams(px(44f), px(44f)))
            }
            if (!clock24) {
                val cells = listOf(false, true).map { half ->
                    cell(if (half) "PM" else "AM", pm == half) {
                        pm = half
                        if (t == null) show() else change(t.withHour(t.hour % 12 + if (half) 12 else 0))
                    }
                }
                if (column) grid(halves, 2, cells) else {
                    head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                    for (c in cells) head.addView(c, LinearLayout.LayoutParams(px(50f), px(36f)).apply { marginStart = px(6f) })
                }
            }
            hours.visibility = if (column && fine) View.GONE else View.VISIBLE
            grid(hours, if (!column) 6 else if (clock24) 4 else 3, (if (clock24) (0..23).toList() else (1..12).toList()).map { h ->
                val hour = if (clock24) h else h % 12 + if (pm) 12 else 0
                cell("$h", hour == t?.hour) { change((t ?: next).withHour(hour)) }
            })
            // Without a time yet, minutes are those of the hour to come, in the half of the day shown.
            val base = t ?: if (clock24) next else next.withHour(next.hour % 12 + if (pm) 12 else 0)
            fun minute(m: Int) = cell(":%02d".format(m), m == t?.minute) { change(base.withMinute(m)) }
            // The hour stays: a minute less than :00 is :59 of the same one.
            fun step(words: String, by: Int) = cell(words, false) { change(base.withMinute((base.minute + by + 60) % 60)) }
            if (fine) {
                grid(minutes, if (column) 3 else 6, (0..55 step 5).map { minute(it) })
                val steps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                grid(steps, 2, listOf(step("\u2212 1 min", -1), step("+ 1 min", 1)))
                minutes.addView(steps, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6f) })
            } else grid(minutes, if (column) 2 else 4, listOf(0, 15, 30, 45).map { minute(it) })
        }
        show()

        body.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, px(if (column) 48f else 44f)))
        if (column && !clock24) body.addView(halves, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(6f) })
        body.addView(hours, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(if (column) 0f else 4f) })
        body.addView(minutes, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(if (column) 10f else 12f) })
    }

    /** Tells a swipe to the side ([onSwipe] gets 1 for the next page, -1 for the one before) from a tap on what it holds. */
    private class Swiped(context: Context) : FrameLayout(context) {
        var onSwipe: (Long) -> Unit = {}
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = e.x
                downY = e.y
            }
            return e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP && abs(e.x - downX) > width / 8f) onSwipe(if (e.x < downX) 1 else -1)
            return true
        }
    }
}
