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
 * A habit's last seven days, large enough to tap: a tap picks a day and changes nothing. Below, that
 * day is done or not, kept or slipped, or its amount goes up and down; one that is counted has each
 * day's amount in its circle.
 */
class HabitActivity : SheetActivity() {
    private lateinit var items: LinearLayout
    private var id = ""
    private var drawn: Triple<Habit, LocalDate, LocalDate>? = null
    /** The day that is changed below; null is the last one that can be. */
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
        val on = picked?.takeIf { it > today.minusDays(7) && h.open(it.toString(), today.toString()) }
            ?: (0L..6L).map { today.minusDays(it) }.firstOrNull { h.open(it.toString(), today.toString()) } ?: today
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

        if (h.open(on.toString(), today.toString())) items.addView(if (h.goal > 0) amount(h, on, today) else choice(h, on, today), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12f) })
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
            contentDescription = day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + when {
                !can -> ""
                h.goal > 0 -> ", " + HabitWidget.amount(this@HabitActivity, h, key)
                else -> sides(h, state).firstOrNull { it.on }?.let { ", " + getString(it.name) }.orEmpty()
            }
            if (can) {
                setBackgroundResource(if (day == on) R.drawable.tile_selected_bg else ripple())
                isSelected = day == on
                setOnClickListener { picked = day; render() }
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

    /** What a day can be, what the server is told for it, and whether it is that. */
    private class Side(val name: Int, val state: String, val on: Boolean, val tint: Int)

    /** The two a day that is not counted goes between; a skipped one is neither. */
    private fun sides(h: Habit, state: String?): List<Side> = (state == DayState.SKIPPED).let { skipped ->
        if (h.avoid) (state == DayState.SLIPPED).let { listOf(Side(R.string.habit_day_kept, DayState.CLEAR, !it && !skipped, R.color.text), Side(R.string.habit_day_slipped, DayState.SLIPPED, it, R.color.red)) }
        else DayState.full(state).let { listOf(Side(R.string.habit_day_not_done, DayState.CLEAR, !it && !skipped, R.color.text), Side(R.string.habit_day_done, DayState.DONE, it, R.color.text)) }
    }

    /** Whether [on] was done, or kept to: two sides to tap, the one that holds filled. */
    private fun choice(h: Habit, on: LocalDate, today: LocalDate): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(48f)
        addView(text(called(on, today), R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for (s in sides(h, h.state(on.toString(), today.toString()))) addView(text(getString(s.name), if (s.on) s.tint else R.color.subtext0, 15f).apply {
            gravity = Gravity.CENTER
            setPadding(px(14f), 0, px(14f), 0)
            setBackgroundResource(if (s.on) R.drawable.tile_selected_bg else ripple())
            isSelected = s.on
            if (!s.on) setOnClickListener { Habits.log(this@HabitActivity, h.id) { HabitTap(it.id, on.toString(), s.state, null, 0, 0) }; render() }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)).apply { marginStart = px(4f) })
    }

    private fun called(on: LocalDate, today: LocalDate): String = when (on) {
        today -> getString(R.string.today)
        today.minusDays(1) -> getString(R.string.yesterday)
        else -> on.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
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
        addView(text(called(on, today), R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        step(R.drawable.ic_minus, R.string.habit_less, -h.step, h.amount(day) > 0)
        addView(text(HabitWidget.amount(this@HabitActivity, h, day), R.color.text, 15f))
        step(R.drawable.ic_plus, R.string.habit_more, h.step, true)
    }
}
