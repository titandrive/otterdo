package io.github.titandrive.otterdo

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * A habit's last seven days, large enough to tap: a tap picks a day and changes nothing. Below, that
 * day is done or not, kept or slipped, or its amount goes up and down; one that is counted has each
 * day's amount in its circle. A habit that asks how it went has a line for that under a day that was
 * checked in; the pane opens for it after a tap on a ring ([asking]).
 */
class HabitActivity : SheetActivity() {
    /** What is drawn anew with each change, and the line for a note, which stays while it is typed in. */
    private lateinit var items: LinearLayout
    private lateinit var foot: LinearLayout
    private var field: EditText? = null
    /** The day and the saved note [foot] is for; null while it is empty. */
    private var noting: Pair<LocalDate, String>? = null
    /** The pane is there for the note alone: it goes once that is answered. */
    private var asked = false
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
        val all = findViewById<LinearLayout>(R.id.items)
        items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        foot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        all.addView(items, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        all.addView(foot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        asked = intent.getBooleanExtra(ASK, false)
        id = intent.getStringExtra(TaskActivity.ID).orEmpty()
        all.setPadding(px(18f), px(18f), px(18f), px(18f))
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) look.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(look)
    }

    /** What was typed is kept when the pane goes, but for its cross. */
    override fun finish() {
        if (!twice) save()
        super.finish()
    }

    /** Typed, and not what is saved already. */
    private fun typed(): String? = field?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != noting?.second }

    private fun save() {
        val words = typed() ?: return
        val on = noting?.first ?: return
        noting = on to words
        Habits.log(this, id) { it.noted(on.toString(), LocalDate.now().toString(), words) }
    }

    /** The line under a day that was checked in: what was noted of it, or the question. */
    private fun note(h: Habit, on: LocalDate, today: LocalDate) {
        val saved = h.notes[on.toString()].orEmpty()
        if (!h.logged(on.toString(), today.toString()) || !h.askNote && saved.isEmpty()) {
            foot.removeAllViews()
            field = null
            noting = null
            return
        }
        if (noting == on to saved || noting?.first == on && typed() != null) return
        foot.removeAllViews()
        noting = on to saved
        val line = EditText(this).apply {
            background = null
            typeface = mono
            includeFontPadding = false
            hint = getString(R.string.habit_note)
            setText(saved)
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.overlay1))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(maxOf(NOTE, saved.length)))
            setPadding(0, 0, 0, 0)
        }
        field = line
        fun answered() {
            save()
            if (asked) return finish()
            line.clearFocus()
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(line.windowToken, 0)
            render()
        }
        val done = glyph(R.drawable.ic_check, R.color.mauve, 13f).apply {
            contentDescription = getString(R.string.habit_note_save)
            setBackgroundResource(ripple())
            visibility = View.GONE
            setOnClickListener { answered() }
        }
        val no = glyph(R.drawable.ic_x, R.color.subtext1, 14f).apply {
            contentDescription = getString(R.string.habit_note_skip)
            setBackgroundResource(ripple())
            visibility = if (asked) View.VISIBLE else View.GONE
            setOnClickListener { line.setText(saved); finish() }
        }
        line.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) { done.visibility = if (typed() == null) View.GONE else View.VISIBLE }
        })
        line.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_DONE || enter) { answered(); true } else false
        }
        foot.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.field_bg)
            setPadding(px(14f), 0, px(2f), 0)
            addView(line, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(done, LinearLayout.LayoutParams(px(44f), px(44f)))
            addView(no, LinearLayout.LayoutParams(px(44f), px(44f)))
        }, LinearLayout.LayoutParams(MATCH_PARENT, px(48f)).apply { topMargin = px(10f) })
    }

    private fun render() {
        val h = Habits.list(this)?.firstOrNull { it.id == id } ?: return finish()
        val today = LocalDate.now()
        val on = picked?.takeIf { it > today.minusDays(7) && h.open(it.toString(), today.toString()) }
            ?: (0L..6L).map { today.minusDays(it) }.firstOrNull { h.open(it.toString(), today.toString()) } ?: today
        val now = Triple(h, today, on)
        note(h, on, today)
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

        val open = h.open(on.toString(), today.toString())
        if (open) items.addView(if (h.goal > 0) amount(h, on, today) else choice(h, on, today), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12f) })
        // What counts as tiny, for who does not know it by heart.
        if (open && h.goal == 0.0 && !h.avoid && h.tiny.isNotBlank())
            items.addView(text(getString(R.string.habit_tiny_is, h.tiny), R.color.subtext0, 13f, lines = 2), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4f) })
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
                setOnClickListener { save(); picked = day; render() }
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

    /** What a day that is not counted goes between, with the tiny version where the habit has one; a skipped day is none of them. */
    private fun sides(h: Habit, state: String?): List<Side> = (state == DayState.SKIPPED).let { skipped ->
        if (h.avoid) (state == DayState.SLIPPED).let { listOf(Side(R.string.habit_day_kept, DayState.CLEAR, !it && !skipped, R.color.text), Side(R.string.habit_day_slipped, DayState.SLIPPED, it, R.color.red)) }
        else listOfNotNull(
            Side(R.string.habit_day_not_done, DayState.CLEAR, !DayState.full(state) && !skipped, R.color.text),
            Side(R.string.habit_day_tiny, DayState.TINY, state == DayState.TINY, R.color.text).takeIf { h.tiny.isNotBlank() || it.on },
            Side(R.string.habit_day_done, DayState.DONE, state == DayState.DONE, R.color.text),
        )
    }

    /** Whether [on] was done, or kept to: sides to tap, the one that holds filled. */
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

    companion object {
        private const val ASK = "ask"
        /** As long as OpenTodo's own line takes, characters. */
        private const val NOTE = 500

        /** The pane of [id] right after a check-in, to ask how it went. */
        fun asking(context: Context, id: String): Intent = Intent(context, HabitActivity::class.java).putExtra(TaskActivity.ID, id).putExtra(ASK, true)
    }
}
