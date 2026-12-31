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
 * it back. One that is counted has each day's amount in its circle: a tap picks the day and changes
 * nothing, and the amount goes up and down below.
 */
class HabitActivity : SheetActivity() {
    private lateinit var items: LinearLayout
    private var id = ""
    private var drawn: Triple<Habit, LocalDate, LocalDate>? = null
    /** The day the amount is for; null is today. */
    private var picked: LocalDate? = null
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
        val on = picked?.takeIf { it > today.minusDays(7) && h.open(it.toString(), today.toString()) } ?: today
        val now = Triple(h, today, on)
        if (drawn == now) return
        drawn = now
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
        for (back in 6L downTo 0L) week.addView(day(h, today.minusDays(back), today, on, color), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        items.addView(week, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        if (h.goal > 0 && h.open(on.toString(), today.toString())) items.addView(amount(h, on, today), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12f) })
    }

    private fun day(h: Habit, day: LocalDate, today: LocalDate, on: LocalDate, color: Int): View {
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
            if (h.goal > 0 && can) addView(count(h, key, state, color), LinearLayout.LayoutParams(px(32f), px(32f)).apply { topMargin = px(7f); bottomMargin = px(7f) })
            else addView(ImageView(this@HabitActivity).apply {
                setImageResource(picture)
                imageTintList = ColorStateList.valueOf(getColor(tint))
                // A part of the amount, or the tiny version.
                imageAlpha = if (state == DayState.PARTIAL || state == DayState.TINY) 130 else 255
                if (!can) px(10f).let { setPadding(it, it, it, it) }
            }, LinearLayout.LayoutParams(px(32f), px(32f)).apply { topMargin = px(7f); bottomMargin = px(7f) })
            addView(text(day.dayOfMonth.toString(), if (now) R.color.mauve else R.color.subtext0, 12f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            contentDescription = if (h.goal > 0) day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + ", " + HabitWidget.amount(this@HabitActivity, h, key)
            else getString(if (DayState.full(state) != h.avoid) R.string.habit_day_undo else R.string.habit_day_log, day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()))
            if (can) {
                setBackgroundResource(ripple())
                if (h.goal > 0) {
                    if (day == on) setBackgroundResource(R.drawable.tile_selected_bg)
                    isSelected = day == on
                    setOnClickListener { picked = day; render() }
                } else setOnClickListener { Habits.log(this@HabitActivity, h.id) { it.toggle(key, today.toString()) }; render() }
            }
        }
    }

    /** A day's amount in its circle: filled at the goal, paler with a part of it, a ring with none. */
    private fun count(h: Habit, day: String, state: String?, color: Int): View {
        val full = DayState.full(state)
        val some = DayState.kept(state)
        // Done without an amount, checked off as a task.
        val said = if (some && h.amount(day) == 0.0) "✓" else HabitWidget.number(h.amount(day))
        return text(said, if (full) R.color.base else if (some) R.color.text else R.color.subtext0, if (said.length > 3) 10f else 14f).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                val c = getColor(if (some) color else R.color.overlay1)
                if (some) setColor(if (full) c else c and 0xFFFFFF or (0x55 shl 24)) else setStroke(px(2f), c)
            }
        }
    }

    /** The amount of [on], between a step down and a step up. */
    private fun amount(h: Habit, on: LocalDate, today: LocalDate): View = LinearLayout(this).apply {
        val day = on.toString()
        gravity = Gravity.CENTER_VERTICAL
        fun step(icon: Int, say: Int, by: Double, on: Boolean) = addView(glyph(icon, if (on) R.color.mauve else R.color.surface2, 12f).apply {
            contentDescription = getString(say)
            isEnabled = on
            if (on) {
                setBackgroundResource(ripple())
                setOnClickListener { Habits.log(this@HabitActivity, h.id) { it.add(day, by) }; render() }
            }
        }, LinearLayout.LayoutParams(px(48f), px(48f)))
        addView(text(when (on) {
            today -> getString(R.string.today)
            today.minusDays(1) -> getString(R.string.yesterday)
            else -> on.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
        }, R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        step(R.drawable.ic_minus, R.string.habit_less, -h.step, h.amount(day) > 0)
        addView(text(HabitWidget.amount(this@HabitActivity, h, day), R.color.text, 15f))
        step(R.drawable.ic_plus, R.string.habit_more, h.step, true)
    }
}
