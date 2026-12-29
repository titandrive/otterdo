package io.github.titandrive.otterdo

import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * A habit's last seven days, large enough to tap: a tap logs a day that was forgotten, another takes
 * it back. One that is counted has today's amount below, to go up and down.
 */
class HabitActivity : SheetActivity() {
    private lateinit var items: LinearLayout
    private var id = ""
    private var drawn: Pair<Habit, LocalDate>? = null
    private val main = Handler(Looper.getMainLooper())
    /** The server's answer changes the streak, a moment after a tap. */
    private val look = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (twice) return
        sheet(R.layout.activity_menu)
        items = findViewById(R.id.items)
        id = intent.getStringExtra(TaskActivity.ID).orEmpty()
        items.setPadding(px(18f), px(18f), px(18f), px(18f))
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) look.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(look)
    }

    private fun render() {
        val h = Habits.list(this)?.firstOrNull { it.id == id } ?: return finish()
        val today = LocalDate.now()
        if (drawn == h to today) return
        drawn = h to today
        items.removeAllViews()
        val color = Palette.nearest(h.color)

        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(h.title.ifBlank { getString(R.string.habit) }, R.color.text, 17f, lines = 2))
        val streak = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(5f), 0, 0) }
        streak.addView(glyph(R.drawable.ic_habit, if (h.streak > 0) R.color.peach else R.color.muted), LinearLayout.LayoutParams(px(14f), px(14f)).apply { marginEnd = px(4f) })
        streak.addView(text(HabitWidget.said(this, h, today.toString()), R.color.subtext1, 13f))
        names.addView(streak)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(glyph(R.drawable.ic_external, R.color.mauve, 12f).apply {
            contentDescription = getString(R.string.open_opentodo)
            setBackgroundResource(ripple())
            setOnClickListener { OpenTodo.open(this@HabitActivity, "/habits/" + Uri.encode(h.id)); finish() }
        }, LinearLayout.LayoutParams(px(48f), px(48f)))
        items.addView(head)

        val week = LinearLayout(this).apply { setPadding(0, px(14f), 0, 0) }
        for (back in 6L downTo 0L) week.addView(day(h, today.minusDays(back), today, color), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        items.addView(week, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        if (h.goal > 0 && h.open(today.toString())) items.addView(amount(h, today.toString()), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12f) })
    }

    private fun day(h: Habit, day: LocalDate, today: LocalDate, color: Int): View {
        val key = day.toString()
        val state = h.state(key, today.toString())
        val can = h.open(key, today.toString())
        val now = day == today
        val (picture, tint) = when {
            !can -> R.drawable.ic_dot_small to R.color.surface2
            state == DayState.SLIPPED -> R.drawable.ic_ring_slip to R.color.red
            DayState.kept(state) -> R.drawable.ic_ring_done to color
            state == DayState.PENDING -> R.drawable.ic_ring_priority to color
            else -> R.drawable.ic_ring to R.color.overlay1
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, px(8f), 0, px(8f))
            addView(text(day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()), if (now) R.color.mauve else R.color.subtext0, 12f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(ImageView(this@HabitActivity).apply {
                setImageResource(picture)
                imageTintList = ColorStateList.valueOf(getColor(tint))
                // A part of the amount, or the tiny version.
                imageAlpha = if (state == DayState.PARTIAL || state == DayState.TINY) 130 else 255
                if (!can) px(10f).let { setPadding(it, it, it, it) }
            }, LinearLayout.LayoutParams(px(32f), px(32f)).apply { topMargin = px(7f); bottomMargin = px(7f) })
            addView(text(day.dayOfMonth.toString(), if (now) R.color.mauve else R.color.subtext0, 12f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            contentDescription = getString(if (DayState.full(state) != h.avoid) R.string.habit_day_undo else R.string.habit_day_log, day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()))
            if (can) {
                setBackgroundResource(ripple())
                setOnClickListener { Habits.log(this@HabitActivity, h.id) { it.toggle(key, today.toString()) }; render() }
            }
        }
    }

    /** Today's amount, between a step down and a step up. */
    private fun amount(h: Habit, day: String): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        fun step(icon: Int, say: Int, by: Double, on: Boolean) = addView(glyph(icon, if (on) R.color.mauve else R.color.surface2, 12f).apply {
            contentDescription = getString(say)
            isEnabled = on
            if (on) {
                setBackgroundResource(ripple())
                setOnClickListener { Habits.log(this@HabitActivity, h.id) { it.add(day, by) }; render() }
            }
        }, LinearLayout.LayoutParams(px(48f), px(48f)))
        addView(text(getString(R.string.today), R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        step(R.drawable.ic_minus, R.string.habit_less, -h.step, h.amount(day) > 0)
        addView(text(getString(R.string.habit_amount, HabitWidget.number(h.amount(day)), HabitWidget.number(h.goal), h.unit).trim(), R.color.text, 15f))
        step(R.drawable.ic_plus, R.string.habit_more, h.step, true)
    }
}
