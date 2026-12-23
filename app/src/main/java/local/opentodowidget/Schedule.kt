package local.opentodowidget

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * A task's date, after Todoist's Date pane: a line to type a date into, the quick choices, a
 * calendar that scrolls on through the months with a dot under the days that have tasks, the time,
 * the repeat, and Save.
 *
 * A quick choice saves at once; a day picked in the calendar, a typed date, the time and the
 * repeat are saved by Save. Opened by Schedule on a reminder's notification, which it takes away
 * once the date is saved, and by the date line of a task's pane.
 */
class ScheduleActivity : SheetActivity() {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.now()
    private lateinit var id: String
    private var task: Task? = null
    private var date: LocalDate? = null
    private var time: LocalTime? = null
    /** The rule to save: null leaves the task's as it is, empty takes it away. */
    private var repeat: String? = null

    private lateinit var sheet: LinearLayout
    private lateinit var typed: EditText
    private lateinit var options: LinearLayout
    private lateinit var caption: TextView
    private lateinit var timeRow: LinearLayout
    private lateinit var repeatLabel: TextView
    private val months = ArrayList<MonthView>()
    private var counts: Map<LocalDate, Int> = emptyMap()
    /** The field's text is being set here, not typed. */
    private var writing = false
    private var parser: LocalParser? = null
    private var asked = 0

    /** What lies over the pane: the dimmer and the card of the repeat choices. */
    private var over: List<View> = emptyList()
    private var leaving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The pane slides itself up and down; the window's own animation would run on top of that.
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
        sheet(R.layout.activity_schedule)
        val wanted = intent.getStringExtra(TaskActivity.ID)
        if (wanted == null) {
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        }
        findViewById<View>(R.id.scrim).setOnClickListener { leave() }
        id = wanted
        val snapshot = Store.snapshot(this)
        task = snapshot?.task(id)
        task?.due?.local(zone)?.let { d ->
            date = runCatching { LocalDate.parse(d.date) }.getOrNull()
            time = d.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        }
        counts = snapshot?.tasks.orEmpty().mapNotNull { t -> t.due?.local(zone)?.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }.groupingBy { it }.eachCount()

        val root = findViewById<View>(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        // Below the status bar and down to the bottom edge; the keyboard lifts it.
        root.setOnApplyWindowInsetsListener { v, insets ->
            var top = 0
            var bottom = 0
            var keyboard = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top
                bottom = bars.bottom
                keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION") run { top = insets.systemWindowInsetTop; bottom = insets.systemWindowInsetBottom }
            }
            // From the top edge, behind the status bar, as the reference; the keyboard lifts the bottom.
            v.setPadding(0, 0, 0, keyboard)
            sheet.setPadding(0, top, 0, if (keyboard > 0) 0 else bottom)
            insets
        }
        build()
        show()
        // Up from the bottom edge, as Todoist's.
        if (savedInstanceState == null) {
            sheet.translationY = resources.displayMetrics.heightPixels.toFloat()
            sheet.post { sheet.animate().translationY(0f).setDuration(320).setInterpolator(android.view.animation.DecelerateInterpolator(2.2f)).start() }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    override fun onDestroy() {
        parser?.close()
        super.onDestroy()
    }

    /** Away at once: the pane is already off the screen. */
    private fun gone() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** Back, Save, a quick choice: what lies over the pane closes first, else the pane slides down and away. */
    private fun leave(all: Boolean = false) {
        if (closeOver() && !all) return
        if (leaving) return
        leaving = true
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(220).setInterpolator(android.view.animation.AccelerateInterpolator(1.4f)).withEndAction { gone() }.start()
    }

    private fun closeOver(): Boolean {
        if (over.isEmpty()) return false
        val root = findViewById<FrameLayout>(R.id.scrim)
        over.forEach { root.removeView(it) }
        over = emptyList()
        return true
    }

    private fun clock(t: LocalTime): String = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", Locale.ENGLISH).format(t)

    // ---- The pane ---------------------------------------------------------------------------

    private fun build() {
        // The pill, and the title under it.
        val grip = FrameLayout(this)
        grip.addView(View(this).apply { setBackgroundResource(R.drawable.handle_light_bg) }, FrameLayout.LayoutParams(px(24f), px(4f), Gravity.CENTER_HORIZONTAL).apply { topMargin = px(7.5f) })
        sheet.addView(grip, LinearLayout.LayoutParams(MATCH_PARENT, px(30.5f)))
        val title = text(getString(R.string.date_title), R.color.text, 20f).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(17f), 0, px(17f), 0)
        }
        sheet.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, px(30f)))
        drag(grip, sheet, down = { gone() })
        drag(title, sheet, down = { gone() })

        // The date in words, to type over.
        val field = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.comment_bg)
            setPadding(px(20.5f), 0, px(20f), 0)
        }
        field.addView(glyph(R.drawable.ic_cal, R.color.subtext1), LinearLayout.LayoutParams(px(27f), px(27f)))
        typed = EditText(this).apply {
            background = null
            typeface = mono
            includeFontPadding = false
            hint = getString(R.string.date_hint)
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.overlay1))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
            setPadding(0, px(8f), 0, px(8f))
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { save(); true } else false }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) { if (!writing) read(s.toString()) }
            })
        }
        field.addView(typed, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(5.5f) })
        sheet.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, px(56f)).apply {
            topMargin = px(6.5f)
            marginStart = px(8f)
            marginEnd = px(8f)
        })

        options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheet.addView(options, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(16f) })

        // The days of the week, from the one weeks begin with (Settings).
        val first = DayOfWeek.of(Prefs(this).weekStart)
        val week = LinearLayout(this).apply { setPadding(px(8f), 0, px(8f), 0) }
        for (i in 0 until 7) {
            val name = first.plus(i.toLong()).getDisplayName(TextStyle.NARROW, Locale.ENGLISH)
            week.addView(text(name, R.color.subtext1, 14f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
        sheet.addView(week, LinearLayout.LayoutParams(MATCH_PARENT, px(38f)).apply { topMargin = px(5.5f) })

        // The day chosen and what it already holds.
        caption = text("", R.color.subtext1, 13f).apply { gravity = Gravity.CENTER }
        sheet.addView(caption, LinearLayout.LayoutParams(MATCH_PARENT, px(22f)))
        sheet.addView(View(this).apply { setBackgroundColor(getColor(R.color.overlay1)) }, LinearLayout.LayoutParams(px(24f), px(1.5f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = px(5f)
        })

        // This month from this week on, then two years of months.
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (i in 0 until 24) {
            val month = YearMonth.from(today).plusMonths(i.toLong())
            val view = MonthView(this, month, if (i == 0) today else month.atDay(1), first, i > 0, mono)
            view.today = today
            view.busy = counts.keys
            view.onPick = { d ->
                date = d
                show()
            }
            months.add(view)
            grid.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        sheet.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = px(8f) })

        // The time, the repeat, and Save.
        timeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(24f), 0, px(24f), 0)
        }
        sheet.addView(timeRow, LinearLayout.LayoutParams(MATCH_PARENT, px(50f)).apply { topMargin = px(6f) })

        val again = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(24f), 0, px(24f), 0)
            setBackgroundResource(ripple())
            setOnClickListener { pickRepeat() }
        }
        again.addView(glyph(R.drawable.ic_repeat, R.color.subtext1), LinearLayout.LayoutParams(px(24f), px(24f)))
        repeatLabel = text("", R.color.text, 16.5f)
        again.addView(repeatLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(16f) })
        sheet.addView(again, LinearLayout.LayoutParams(MATCH_PARENT, px(50f)))

        val foot = FrameLayout(this)
        foot.addView(
            text(getString(R.string.save), R.color.on_accent, 16.5f).apply {
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.save_bg)
                setOnClickListener { save() }
            },
            FrameLayout.LayoutParams(px(78f), px(45f), Gravity.END or Gravity.TOP).apply {
                marginEnd = px(8f)
                topMargin = px(12.3f)
            },
        )
        sheet.addView(foot, LinearLayout.LayoutParams(MATCH_PARENT, px(79f)))
    }

    /** Draws what is chosen: the field (unless it is being typed in), the quick choices, the calendar, the time and the repeat. */
    private fun show(field: Boolean = true) {
        if (field) {
            writing = true
            val d = date
            typed.setText(if (d == null) "" else DateTimeFormatter.ofPattern(if (d.year == today.year) "MMM d" else "MMM d yyyy", Locale.ENGLISH).format(d) + (time?.let { " " + clock(it) } ?: ""))
            typed.setSelection(typed.length())
            writing = false
        }

        options.removeAllViews()
        fun choice(icon: Int, label: String, day: LocalDate?) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(24f), 0, px(24f), 0)
                setBackgroundResource(ripple())
                setOnClickListener {
                    date = day
                    if (day == null) time = null
                    save()
                }
            }
            r.addView(glyph(icon, R.color.mauve), LinearLayout.LayoutParams(px(24f), px(24f)))
            r.addView(text(label, R.color.text, 16.5f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(16f) })
            if (day != null) {
                r.addView(text(day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), R.color.subtext1, 16.5f))
                time?.let { r.addView(text(clock(it), R.color.subtext1, 16.5f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(27f) }) }
            }
            options.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, px(57f)))
        }
        // As Todoist: a choice that is the day already chosen is left out. "Next week" is the next
        // day weeks begin with; the weekend is this week's if its day is still to come, else next week's.
        val prefs = Prefs(this)
        val start = DayOfWeek.of(prefs.weekStart)
        val week = today.with(TemporalAdjusters.next(start))
        val weekend = today.with(TemporalAdjusters.next(DayOfWeek.of(prefs.weekend)))
        if (date != today) choice(R.drawable.ic_cal, "Today", today)
        if (date != today.plusDays(1)) choice(R.drawable.ic_sun, "Tomorrow", today.plusDays(1))
        if (date != week) choice(R.drawable.ic_next_week, "Next week", week)
        if (date != weekend) choice(R.drawable.ic_couch, if (weekend.isBefore(week)) "This weekend" else "Next weekend", weekend)
        if (date != null) choice(R.drawable.ic_none, "No date", null)

        val d = date
        caption.text = if (d == null) getString(R.string.no_date) else {
            val n = counts[d] ?: 0
            DateTimeFormatter.ofPattern("EEE MMM d", Locale.ENGLISH).format(d) + when (n) { 0 -> ""; 1 -> " · 1 task"; else -> " · $n tasks" }
        }
        for (m in months) {
            m.selected = d
            m.invalidate()
        }

        timeRow.removeAllViews()
        timeRow.addView(glyph(R.drawable.ic_clock, R.color.subtext1), LinearLayout.LayoutParams(px(24f), px(24f)))
        val t = time
        if (t == null) {
            timeRow.addView(text("Time", R.color.muted, 16.5f).apply {
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { pickTime() }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = px(16f) })
        } else {
            val chip = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.time_chip_bg)
                setPadding(px(18f), 0, px(7.5f), 0)
                setOnClickListener { pickTime() }
            }
            chip.addView(text(clock(t), R.color.text, 15f))
            chip.addView(glyph(R.drawable.ic_x, R.color.subtext1, 1f).apply {
                setOnClickListener {
                    time = null
                    show()
                }
            }, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginStart = px(7.5f) })
            timeRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, px(36f)).apply { marginStart = px(16f) })
        }

        repeatLabel.text = when {
            repeat == null -> if (task?.recurring == true) "Repeats" else "Repeat"
            repeat!!.isEmpty() -> "No repeat"
            else -> repeat!!.replaceFirstChar { it.uppercase() }
        }
    }

    private fun pickTime() {
        val from = time ?: LocalTime.now().plusHours(1).withMinute(0)
        // The system's own clock, dark when the phone is.
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        TimePickerDialog(this, if (night) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert, { _, h, m ->
            time = LocalTime.of(h, m)
            // A time is a time on a day.
            if (date == null) date = today
            show()
        }, from.hour, from.minute, DateFormat.is24HourFormat(this)).show()
    }

    private fun pickRepeat() {
        val rules = listOf("every day", "every weekday", "every week", "every 2 weeks", "every month", "every year", "")
        closeOver()
        val root = findViewById<FrameLayout>(R.id.scrim)
        val dim = View(this).apply {
            setBackgroundColor(0x73000000)
            setOnClickListener { closeOver() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.task_bg)
            isClickable = true
            elevation = px(12f).toFloat()
            setPadding(0, 0, 0, sheet.paddingBottom + px(8f))
        }
        card.addView(
            View(this).apply { setBackgroundResource(R.drawable.handle_light_bg) },
            LinearLayout.LayoutParams(px(24f), px(4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(7f)
                bottomMargin = px(8f)
            },
        )
        card.addView(text("Repeat", R.color.text, 18f).apply { setPadding(px(16f), px(6f), px(16f), px(12f)) })
        for (rule in rules) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16f), 0, px(16f), 0)
                setBackgroundResource(ripple())
                setOnClickListener {
                    closeOver()
                    repeat = rule
                    // A task that repeats is due on a day.
                    if (rule.isNotEmpty() && date == null) date = today
                    show()
                }
            }
            r.addView(glyph(if (rule.isEmpty()) R.drawable.ic_none else R.drawable.ic_repeat, R.color.mauve), LinearLayout.LayoutParams(px(24f), px(24f)))
            r.addView(text(if (rule.isEmpty()) "No repeat" else rule.replaceFirstChar { c -> c.uppercase() }, R.color.text, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(16f) })
            if (repeat == rule) r.addView(glyph(R.drawable.ic_check, R.color.mauve), LinearLayout.LayoutParams(px(24f), px(24f)))
            card.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, px(52f)))
        }
        root.addView(dim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        over = listOf(dim, card)
        dim.alpha = 0f
        dim.animate().alpha(1f).setDuration(180).start()
        card.translationY = px(460f).toFloat()
        card.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
    }

    // ---- A date typed -----------------------------------------------------------------------

    /** Reads what is typed with OpenTodo's parser, as quick add does, and shows the date it makes. */
    private fun read(words: String) {
        if (words.isBlank()) {
            date = null
            time = null
            show(field = false)
            return
        }
        val p = parser ?: try { LocalParser(this).also { parser = it } } catch (e: Exception) { return }
        val setting = JSONObject()
            .put("languages", JSONArray((0 until resources.configuration.locales.size()).map { resources.configuration.locales[it].toLanguageTag() } + "en"))
            .put("projects", JSONArray()).put("labels", JSONArray())
            .put("dayMonthOrder", DateFormat.getDateFormatOrder(this).let { order -> if (order.indexOf('d') < order.indexOf('M')) "DM" else "MD" })
            .put("weekStart", Calendar.getInstance().firstDayOfWeek - 1)
            .put("today", today.toString()).put("now", "%02d:%02d".format(LocalTime.now().hour, LocalTime.now().minute))
        val mine = ++asked
        p.read(QuickText.sent(words).text, setting) { answer ->
            val due = answer?.optJSONObject("fields")?.optJSONObject("due")
            val day = due?.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            // Only the answer to what is in the field now, and only a date: half a word changes nothing.
            if (mine == asked && day != null && !isFinishing && !isDestroyed) {
                date = day
                time = due.str("time")?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
                show(field = false)
            }
        }
    }

    // ---- Saving -----------------------------------------------------------------------------

    private fun save() {
        val before = task?.due
        val was = before?.local(zone)
        val day = date
        val at = time?.let { "%02d:%02d".format(it.hour, it.minute) }
        val due = when {
            day == null -> null
            // A time fixed to a zone stays in that zone, at the instant chosen on this phone's clock.
            before?.tz != null && time != null -> try {
                val z = LocalDateTime.of(day, time).atZone(zone).withZoneSameInstant(ZoneId.of(before.tz))
                Due(z.toLocalDate().toString(), "%02d:%02d".format(z.hour, z.minute), before.tz)
            } catch (e: Exception) {
                Due(day.toString(), at, null)
            }
            else -> Due(day.toString(), at, null)
        }
        val moved = was?.date != day?.toString() || was?.time != at
        val patch = JSONObject()
        if (moved) patch.put("due", Edits.dueJson(due))
        val rule = repeat
        if (rule != null) patch.put("recurrence", if (rule.isEmpty()) JSONObject.NULL else rule)
        if (patch.length() > 0) {
            Edits.change(this, id, patch) { it.copy(due = if (moved) due else it.due, recurring = rule?.isNotEmpty() ?: it.recurring) }
            // Scheduled: the reminder that asked is answered.
            Reminders.cancel(this, intent)
        }
        leave(all = true)
    }
}

/**
 * One month of the calendar, drawn: the days from [from] on (earlier ones are left out), today in
 * the accent, the chosen day on a disc, a dot under the days in [busy]. Under a heading when [titled].
 */
@SuppressLint("ViewConstructor")
class MonthView(context: Context, private val month: YearMonth, from: LocalDate, weekStart: DayOfWeek, private val titled: Boolean, face: Typeface) : View(context) {
    var today: LocalDate = LocalDate.now()
    var selected: LocalDate? = null
    var busy: Set<LocalDate> = emptySet()
    var onPick: ((LocalDate) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face
        textAlign = Paint.Align.CENTER
    }
    private val rowHeight = 36.2f * density
    /** Room above the first row for the disc of a day chosen in it, which is taller than a row. */
    private val top = 2f * density
    private val head = top + if (titled) 52f * density else 0f
    private val side = 8f * density
    private val first: LocalDate = maxOf(month.atDay(1), from)
    private val last: LocalDate = month.atEndOfMonth()
    /** The day the first row begins with, shown or not. */
    private val corner: LocalDate = first.minusDays(((first.dayOfWeek.value - weekStart.value + 7) % 7).toLong())
    private val rows = ChronoUnit.DAYS.between(corner, last).toInt() / 7 + 1
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (head + rows * rowHeight + 4f * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val cell = (width - 2 * side) / 7f
        paint.textSize = sp(16.5f)
        val rise = (paint.ascent() + paint.descent()) / 2f
        if (titled) {
            paint.color = context.getColor(R.color.text)
            canvas.drawText(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).format(month), width / 2f, head / 2f + 4f * density - rise, paint)
        }
        paint.textSize = sp(16f)
        var day = first
        while (!day.isAfter(last)) {
            val index = ChronoUnit.DAYS.between(corner, day).toInt()
            val x = side + cell * (index % 7 + 0.5f)
            val y = head + rowHeight * (index / 7 + 0.5f)
            val chosen = day == selected
            if (chosen) {
                paint.color = context.getColor(R.color.accent_fill)
                canvas.drawCircle(x, y, 20f * density, paint)
            }
            paint.color = context.getColor(if (chosen) R.color.on_accent else if (day == today) R.color.mauve else R.color.text)
            canvas.drawText(day.dayOfMonth.toString(), x, y - rise, paint)
            if (day in busy) {
                paint.color = context.getColor(if (chosen) R.color.on_accent else R.color.subtext1)
                canvas.drawCircle(x, y + 15.2f * density, 1.9f * density, paint)
            }
            day = day.plusDays(1)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_UP -> if (abs(event.x - downX) < slop && abs(event.y - downY) < slop && event.y >= head) {
                val cell = (width - 2 * side) / 7f
                val column = ((event.x - side) / cell).toInt().coerceIn(0, 6)
                val row = ((event.y - head) / rowHeight).toInt()
                val day = corner.plusDays((row * 7 + column).toLong())
                if (!day.isBefore(first) && !day.isAfter(last)) onPick?.invoke(day)
            }
        }
        return true
    }
}
