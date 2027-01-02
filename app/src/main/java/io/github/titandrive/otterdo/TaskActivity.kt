package io.github.titandrive.otterdo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * A task's pane over the home screen, after Todoist's: where the task is, its ring and name, its
 * date, a grid of buttons for the rest, its sub-tasks and comments, and a comment field. A tap on a
 * part changes it there, in a sheet over the pane; the name and description are edited on a page
 * of their own.
 *
 * A change shows at once, here and on the widget, and is sent to the server behind that; one that
 * cannot be sent is kept ([Edit]) and goes with the next refresh. The description, the comments
 * and deleting need the server.
 */
class TaskActivity : PickerActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: FrameLayout
    private lateinit var sheet: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var comment: EditText
    private lateinit var id: String

    private var task: Task? = null
    /** From the server, once it answered: the description is not among the cached fields. */
    private var loaded = false
    private var description = ""
    private var created = 0L
    private var comments: List<JSONObject> = emptyList()

    private var expanded = false
    private var top = 0
    private var bottom = 0
    private var over: List<View> = emptyList()
    private var editor: View? = null

    private lateinit var entry: View
    private lateinit var entryLine: QuickLine
    private var parser: LocalParser? = null
    private var reading: Parsed? = null
    private var keyboard = 0
    /** Sub-tasks typed here that are on their way: shown as if they were there, until the refresh that sends them is over. */
    private val fresh = HashSet<String>()

    private val changed: () -> Unit = { runOnUiThread { reload() } }
    /** A sub-task's pane is over this one, or on its way. */
    private var below = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (twice) return
        sheet(R.layout.activity_task)
        val wanted = intent.getStringExtra(ID)
        val found = wanted?.let { Store.snapshot(this)?.task(it) }
        if (wanted == null || found == null) {
            finish()
            return
        }
        id = wanted
        task = found
        // Over its parent's pane the home screen is dimmed already.
        if (intent.getBooleanExtra(NESTED, false)) window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        root = findViewById(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        content = findViewById(R.id.content)
        comment = findViewById(R.id.comment)
        entry = findViewById(R.id.entry)
        entryLine = findViewById(R.id.entry_line)
        comment.typeface = mono

        root.setOnClickListener { leave() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        }
        // The pane runs to the bottom edge, behind the navigation bar; only the keyboard lifts it.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val before = keyboard
            keyboard = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top
                bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION") run { top = insets.systemWindowInsetTop; bottom = insets.systemWindowInsetBottom }
            }
            v.setPadding(0, 0, 0, keyboard)
            sheet.setPadding(0, 0, 0, if (keyboard > 0) 0 else bottom)
            // The keyboard put away with nothing typed: no more sub-tasks.
            if (before > 0 && keyboard == 0 && entry.visibility == View.VISIBLE && entryLine.text.isBlank()) v.post { closeEntry() }
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> size() }
        // The pill: down closes the pane, up opens it to the whole screen, a tap switches between the two heights.
        drag(findViewById(R.id.handle), sheet, down = { close() }, up = { expanded = true; size() }, tap = { expanded = !expanded; size() })

        val send = findViewById<View>(R.id.comment_send)
        comment.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) { send.visibility = if (s.isBlank()) View.GONE else View.VISIBLE }
        })
        send.setOnClickListener { sendComment() }

        val add = findViewById<View>(R.id.entry_send)
        // The text's own listener reads the line again.
        entryLine.onPlain = { reading = null }
        entryLine.setHorizontallyScrolling(false)
        entryLine.maxLines = 4
        entryLine.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                add.visibility = if (s.isBlank()) View.INVISIBLE else View.VISIBLE
                val typed = s.toString()
                if (typed.isBlank()) entryLine.show(emptyList())
                else readEntry(typed, entryLine.plain()) { p ->
                    if (p != null && entryLine.text.toString() == typed) {
                        reading = p
                        entryLine.show(p.tokens)
                    }
                }
            }
        })
        entryLine.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_SEND || enter) { addSub(); true } else false
        }
        add.setOnClickListener { addSub() }

        render()
        load()
    }

    override fun onStart() {
        super.onStart()
        Store.onChange = changed
        if (task != null) reload()
    }

    /** Also back from a sub-task's pane, which took the listener; this one stayed started under it. */
    override fun onResume() {
        super.onResume()
        below = false
        if (task == null) return
        sheet.visibility = View.VISIBLE
        if (Store.onChange !== changed) {
            Store.onChange = changed
            reload()
        }
    }

    /** Out of sight once the sub-task's pane is there: a taller one would stand out above it. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && below) sheet.visibility = View.INVISIBLE
    }

    override fun onStop() {
        // The pane under this one may have its own there by now.
        if (Store.onChange === changed) Store.onChange = null
        super.onStop()
    }

    /** A sub-task's pane over this one; closing it comes back here. */
    private fun openSub(sub: String) {
        if (below || Store.snapshot(this)?.task(sub) == null) return
        below = true
        @Suppress("DEPRECATION")
        startActivityForResult(Haptics.inside(Intent(this, TaskActivity::class.java).putExtra(ID, sub).putExtra(NESTED, true)), 0)
    }

    /** To the pane of [up], a task this one is under: the one below this if it is that, else in place of this. */
    private fun goUp(up: String) {
        val to = Intent().putExtra(ID, up)
        if (intent.getBooleanExtra(NESTED, false)) setResult(RESULT_OK, to)
        else startActivity(Haptics.inside(to.setClass(this, TaskActivity::class.java)))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val up = data?.getStringExtra(ID)?.takeIf { resultCode == RESULT_OK } ?: return
        if (task != null && up != id) goUp(up)
    }

    override fun onDestroy() {
        parser?.close()
        parser = null
        io.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    /** Away without the window's own slide: the pane has already slid off under the finger. */
    private fun close() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** Back, or a tap outside: closes what is open on top first. */
    private fun leave() {
        when {
            over.isNotEmpty() -> closeSheet()
            editor != null -> closeEditor()
            entry.visibility == View.VISIBLE -> closeEntry()
            else -> finish()
        }
    }

    /** As high as what is in it, up to three fifths of the screen; the whole of it after a tap on the handle, and never more than the keyboard leaves. */
    private fun size() {
        val room = root.height - root.paddingBottom - top - px(8f)
        if (room <= 0) return
        // The parts around the scrolling one, and all that scrolls.
        val scroll = findViewById<View>(R.id.scroll)
        val full = sheet.height - scroll.height + content.height
        val want = if (expanded) room else minOf(room, full, (resources.displayMetrics.heightPixels * 0.62f).toInt())
        if (sheet.layoutParams.height != want) {
            sheet.layoutParams.height = want
            sheet.requestLayout()
        }
    }

    private fun toast(message: CharSequence) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun online() = getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    // ---- The task ---------------------------------------------------------------------------

    /** The cached task again, after a refresh or a change. */
    private fun reload() {
        if (isFinishing || isDestroyed) return
        Store.snapshot(this)?.task(id)?.let { task = it }
        render()
    }

    /** What the cache does not hold: the description, when it was added, the comments. */
    private fun load() {
        val api = Prefs(this).api() ?: return
        io.execute {
            try {
                val o = api.get("/tasks/${enc(id)}")
                val list = api.get("/tasks/${enc(id)}/comments").optJSONArray("comments") ?: JSONArray()
                runOnUiThread {
                    loaded = true
                    description = o.str("description").orEmpty()
                    created = o.optLong("created_at", 0)
                    comments = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.isNull("deleted_at") }
                    if (!isFinishing && !isDestroyed) render()
                }
            } catch (e: Exception) {
                // Without the server the pane shows what the cache holds.
            }
        }
    }

    /** Changes the task: shown at once, here and on the widget, then sent ([Edits]). */
    private fun change(patch: JSONObject, local: (Task) -> Task) {
        if (task == null) return
        Edits.change(this, id, patch, local = local)?.let { task = it }
        if (!patch.isNull("project_id")) Prefs(this).used(patch.optString("project_id"))
        render()
    }

    private fun complete() {
        if (Habits.checkOff(this, id) { Tick.task(this, id) }) startActivity(Haptics.inside(HabitActivity.asking(this, id)))
        finish()
    }

    // ---- The pane ---------------------------------------------------------------------------

    private fun render() {
        val t = task ?: return
        val snapshot = Store.snapshot(this)
        val today = LocalDate.now()
        val upper = findViewById<LinearLayout>(R.id.upper)
        val lower = findViewById<LinearLayout>(R.id.lower)
        upper.removeAllViews()
        lower.removeAllViews()
        // What is added goes above the sub-task being typed, then below it.
        var content: LinearLayout = upper

        // Where it is, and the menu.
        val project = t.projectId?.let { snapshot?.projects?.get(it) }
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12f), 0, px(8f), 0)
        }
        val where = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { projectSheet() }
        }
        where.addView(
            if (project == null) glyph(if (task?.habit == true) R.drawable.ic_habit else R.drawable.ic_inbox, R.color.mauve, 5f) else glyph(R.drawable.ic_hash, Palette.nearest(project.color), 5.5f),
            LinearLayout.LayoutParams(px(24f), px(24f)),
        )
        val above = snapshot?.above(t).orEmpty()
        where.addView(text(project?.name ?: getString(if (task?.habit == true) R.string.habit else R.string.inbox), R.color.subtext1, 16f).apply { if (above.isNotEmpty()) maxWidth = px(130f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(5f) })
        where.addView(glyph(R.drawable.ic_chevron_right, R.color.subtext1), LinearLayout.LayoutParams(px(22f), px(22f)))
        head.addView(where, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        // The tasks it is under, each a way back to it; they share the room there is.
        if (above.isNotEmpty()) {
            where.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val room = resources.displayMetrics.widthPixels - where.measuredWidth - px(20f + 80f)
            for (a in above) {
                val crumb = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = "Back to ${a.title}"
                    setOnClickListener { goUp(a.id) }
                }
                crumb.addView(text(a.title, R.color.subtext1, 16f).apply { maxWidth = maxOf(px(24f), room / above.size - px(26f)) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(4f) })
                crumb.addView(glyph(R.drawable.ic_chevron_right, R.color.subtext1), LinearLayout.LayoutParams(px(22f), px(22f)))
                head.addView(crumb, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            }
        }
        head.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        head.addView(glyph(R.drawable.ic_external, R.color.subtext1, 8f).apply {
            contentDescription = getString(R.string.open_opentodo)
            setOnClickListener {
                OpenTodo.open(this@TaskActivity, OpenTodo.taskPath(this@TaskActivity.id))
                // And the panes under it.
                finishAffinity()
            }
        }, LinearLayout.LayoutParams(px(40f), px(40f)))
        head.addView(glyph(R.drawable.ic_more, R.color.subtext1, 8f).apply { setOnClickListener { moreSheet() } }, LinearLayout.LayoutParams(px(40f), px(40f)))
        // The pill's strip is thin: the line under it drags the pane too, where it is not a button.
        drag(head, sheet, down = { close() }, up = { expanded = true; size() })
        content.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, px(48f)))

        // The ring and the name.
        val name = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56f)
            setPadding(px(16f), px(8f), px(24f), px(8f))
        }
        name.addView(
            glyph(if (t.priority == 4) R.drawable.ic_ring else R.drawable.ic_ring_priority, Palette.priority(t.priority), 9f).apply { setOnClickListener { complete() } },
            LinearLayout.LayoutParams(px(40f), px(40f)),
        )
        name.addView(text(t.title, R.color.text, 20f, 6).apply { setOnClickListener { edit(false) } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(9.5f) })
        content.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(0.5f) })

        if (description.isNotBlank()) {
            content.addView(
                text(description.trim(), R.color.subtext1, 15f, 5).apply {
                    setPadding(px(65.5f), 0, px(24f), px(8f))
                    setOnClickListener { edit(true) }
                },
            )
        }

        // The date.
        val due = t.stands(today.toString(), ZoneId.systemDefault())
        val date = due?.let { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        val time = due?.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val day = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(24f), 0, px(24f), 0)
            setBackgroundResource(ripple())
            setOnClickListener { dateSheet() }
        }
        day.addView(glyph(R.drawable.ic_cal, if (date == null) R.color.muted else QuickText.dueTone(date, today)), LinearLayout.LayoutParams(px(24f), px(24f)))
        day.addView(
            text(if (date == null) getString(R.string.no_date) else QuickText.dueLabel(date, time, today, DateFormat.is24HourFormat(this)), if (date == null) R.color.muted else R.color.text, 16f),
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(17.5f) },
        )
        if (t.recurring) day.addView(glyph(R.drawable.ic_repeat, R.color.muted, 2f), LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginStart = px(6f) })
        // What changes the buttons below sits over their right edge.
        day.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        day.addView(glyph(R.drawable.ic_sliders, R.color.muted, 10f).apply {
            contentDescription = getString(R.string.edit_buttons)
            setOnClickListener { buttonsSheet() }
        }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginEnd = -px(10f) })
        content.addView(day, LinearLayout.LayoutParams(MATCH_PARENT, px(48f)))

        // The buttons, all in view: an even grid in the order chosen, the name beside the icon. One that holds something is in colour and says what.
        val prefs = Prefs(this)
        // A description that is there is shown above, and tapped there.
        val shown = TaskButtons.shown(prefs).filter { !(it == TaskButtons.DESCRIPTION && description.isNotBlank()) }
        fun chip(icon: Int, label: String, set: Int? = null, inset: Float = 0f, tap: () -> Unit): View {
            val c = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.task_chip_bg)
                setPadding(px(8f), 0, px(8f), 0)
                setOnClickListener { tap() }
            }
            c.addView(glyph(icon, set ?: R.color.subtext1, inset), LinearLayout.LayoutParams(px(18f), px(18f)))
            c.addView(text(label, set ?: R.color.subtext1, 13f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8f) })
            return c
        }
        fun button(name: String): View = when (name) {
            TaskButtons.DESCRIPTION -> chip(R.drawable.ic_lines, "Details") { edit(true) }
            TaskButtons.PRIORITY ->
                if (t.priority == 4) chip(R.drawable.ic_flag_outline, "Priority") { prioritySheet() }
                else chip(R.drawable.ic_flag, Priorities.name(this, t.priority), Palette.priority(t.priority)) { prioritySheet() }
            TaskButtons.REMINDERS -> {
                val alarms = snapshot?.reminders(id) ?: 0
                chip(R.drawable.ic_alarm, if (alarms == 0) "Remind" else "$alarms set", if (alarms == 0) null else R.color.mauve, inset = 1.5f) { reminderSheet() }
            }
            TaskButtons.LABELS -> {
                val names = t.labels.mapNotNull { snapshot?.labels?.get(it)?.name }
                val label = when {
                    names.isEmpty() -> "Labels"
                    names.size == 1 -> names[0].takeIf { it.length <= 9 } ?: "1 label"
                    else -> "${names.size} labels"
                }
                chip(R.drawable.ic_tag, label, if (names.isEmpty()) null else R.color.mauve) { labelSheet() }
            }
            TaskButtons.DEADLINE -> {
                val deadline = t.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (deadline == null) chip(R.drawable.ic_hourglass, "Deadline") { pickDeadline() }
                else {
                    val label = QuickText.dueLabel(deadline, null, today, true).takeIf { it.length <= 9 } ?: DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH).format(deadline)
                    chip(R.drawable.ic_hourglass, label, if (deadline < today) R.color.red else R.color.mauve) { deadlineSheet() }
                }
            }
            in TaskButtons.DAYS -> {
                val to = TaskButtons.day(name, today, prefs.weekStart, prefs.weekend)
                val icon = when (name) { TaskButtons.TOMORROW -> R.drawable.ic_sun; TaskButtons.NEXT_WEEK -> R.drawable.ic_next_week; else -> R.drawable.ic_couch }
                chip(icon, TaskButtons.ALL.getValue(name), if (to == date) R.color.mauve else null) { if (to != null) putOn(to) }
            }
            else -> chip(R.drawable.ic_hash, "Move", inset = 3f) { projectSheet() }
        }
        if (shown.isNotEmpty()) {
            val gap = px(6f)
            // Three to a row, or two where that is too narrow for the names or leaves four of them even.
            val wide = (resources.displayMetrics.widthPixels - px(48f) - 2 * gap) / 3 >= px(if (TaskButtons.NEXT_WEEKEND in shown) 132f else 118f)
            val columns = if (wide && shown.size != 4) 3 else 2
            for (names in shown.chunked(columns)) {
                val line = LinearLayout(this).apply { setPadding(px(24f), 0, px(24f), 0) }
                for (k in 0 until columns) {
                    line.addView(names.getOrNull(k)?.let { button(it) } ?: View(this), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (k > 0) marginStart = gap })
                }
                content.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, px(38f)).apply { topMargin = gap })
            }
        }

        // Its sub-tasks, and one more.
        val (held, gone) = Store.pending(this).partition { it.held() }
        val hidden = gone.mapTo(HashSet()) { it.id }
        val crossed = held.mapTo(HashSet()) { it.id }
        val subs = snapshot?.children(id, hidden).orEmpty()
        val waiting = Store.adds(this).filter { it.parent == id && it.refused == null }
        if (subs.isNotEmpty() || waiting.isNotEmpty()) content.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, px(12f)))
        fun sub(title: String, priority: Int, done: Boolean = false, open: (() -> Unit)? = null, tick: (() -> Unit)?) {
            val s = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16f), 0, px(24f), 0)
                if (open != null && !done) setOnClickListener { open() }
            }
            s.addView(
                glyph(if (done) R.drawable.ic_ring_done else if (priority == 4) R.drawable.ic_ring else R.drawable.ic_ring_priority, Palette.priority(priority), 11f).apply {
                    if (tick != null) setOnClickListener { tick() } else alpha = 0.4f
                },
                LinearLayout.LayoutParams(px(40f), px(40f)),
            )
            s.addView(
                text(title, if (tick != null && !done) R.color.text else R.color.muted, 16f, 2).apply { if (done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(9.5f) },
            )
            content.addView(s, LinearLayout.LayoutParams(MATCH_PARENT, px(44f)))
        }
        for (s in subs) sub(s.title, s.priority, s.id in crossed, open = { openSub(s.id) }) {
            if (!Tick.undo(this, s.id)) {
                Tick.task(this, s.id)
                // Then it goes, as on the widget.
                upper.postDelayed({ if (!isDestroyed) render() }, Tick.HOLD_MS + 100)
            }
            render()
        }
        for (a in waiting) sub((a.title?.takeIf { it.isNotBlank() } ?: a.line.trim()) + (if (a.key in fresh) "" else " · " + getString(R.string.row_waiting)), a.task().priority, tick = null)
        content = lower
        // While one is typed, its field stands where this was.
        if (entry.visibility != View.VISIBLE) content.addView(
            text(getString(R.string.add_subtask), R.color.mauve, 16f).apply {
                gravity = Gravity.CENTER
                setOnClickListener { openEntry() }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, px(48f)).apply { topMargin = px(if (subs.isEmpty() && waiting.isEmpty()) 8f else 4f) },
        )

        // The comments, oldest first.
        if (comments.isNotEmpty()) {
            content.addView(View(this).apply { setBackgroundColor(getColor(R.color.surface0)) }, LinearLayout.LayoutParams(MATCH_PARENT, px(1f)).apply {
                topMargin = px(8f)
                bottomMargin = px(8f)
            })
            val stamp = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "MMM d HH:mm" else "MMM d h:mm a", Locale.ENGLISH)
            for (c in comments) {
                val at = c.optLong("created_at", 0).takeIf { it > 0 }?.let { stamp.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
                if (at != null) content.addView(text(at, R.color.muted, 12f).apply { setPadding(px(24f), px(6f), px(24f), 0) })
                content.addView(text(c.optString("body"), R.color.text, 15f, 40).apply { setPadding(px(24f), px(3f), px(24f), px(8f)) })
            }
        }
    }

    // ---- A sub-task, typed in place -----------------------------------------------------------

    /** Has OpenTodo's parser read [typed] but for its [plain] words, as in quick add; [done] gets null if it cannot, and the server reads the line when it is sent. */
    private fun readEntry(typed: String, plain: List<IntRange> = emptyList(), done: (Parsed?) -> Unit) {
        if (parser == null) parser = try { LocalParser(this) } catch (e: Exception) { null }
        val p = parser ?: return done(null)
        val snapshot = Store.snapshot(this)
        val setting = LocalParser.setting(this, snapshot?.projects?.values?.filter { !it.archived }.orEmpty(), snapshot?.labels?.values.orEmpty())
            .put("today", LocalDate.now().toString()).put("now", clock())
        val masked = QuickText.mask(typed, plain)
        val sent = QuickText.sent(masked)
        p.read(sent.text, setting) { answer -> done(answer?.let { QuickText.unmask(QuickText.parsed(masked, sent, it), typed, plain) }) }
    }

    private fun clock(): String = LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }

    /** The field in the list, ready to type in; the comment field makes room for it. */
    private fun openEntry() {
        entry.visibility = View.VISIBLE
        findViewById<View>(R.id.comment_bar).visibility = View.GONE
        render()
        entryLine.requestFocus()
        entryLine.post { getSystemService(InputMethodManager::class.java).showSoftInput(entryLine, 0) }
        showEntry()
    }

    /** Words typed and not added stay in the field for the next time it is opened. */
    private fun closeEntry() {
        if (entry.visibility != View.VISIBLE) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(entryLine.windowToken, 0)
        entryLine.clearFocus()
        entry.visibility = View.GONE
        findViewById<View>(R.id.comment_bar).visibility = View.VISIBLE
        render()
    }

    /** Keeps the field in view as the list above it grows. */
    private fun showEntry() {
        val scroll = findViewById<ScrollView>(R.id.scroll)
        scroll.post { if (entry.bottom > scroll.scrollY + scroll.height) scroll.smoothScrollTo(0, entry.bottom - scroll.height) }
    }

    /** Adds what is typed under this task and clears the field for the next one. It is kept first and sent by a refresh, so it is not lost without a network. */
    private fun addSub() {
        val typed = entryLine.text.toString()
        if (typed.isBlank()) return
        val known = reading?.takeIf { it.line == typed }
        val plain = entryLine.plain()
        reading = null
        entryLine.setText("")
        val app = applicationContext
        val parent = id
        val project = task?.projectId
        fun keep(p: Parsed?) {
            val add = Add(UUID.randomUUID().toString(), typed, "", LocalDate.now().toString(), clock(), p?.title, p?.fields, System.currentTimeMillis(), parent, project)
            fresh.add(add.key)
            Store.addAdd(app, add)
            TodayWidget.redrawAll(app)
            Sync.runAsync(app) {
                runOnUiThread {
                    fresh.remove(add.key)
                    if (!isFinishing && !isDestroyed) render()
                }
            }
            SyncJob.soon(app)
            if (!isFinishing && !isDestroyed) {
                render()
                showEntry()
            }
        }
        if (known != null) keep(known) else readEntry(typed, plain) { keep(it) }
    }

    // ---- Sheets over the pane ---------------------------------------------------------------

    private fun closeSheet() {
        // A field in the sheet takes its keyboard with it.
        over.firstNotNullOfOrNull { it.findFocus() }?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        over.forEach { root.removeView(it) }
        over = emptyList()
    }

    /** A sheet from the bottom over the dimmed pane, with [title] and what [build] puts in it; a tap beside it closes it. */
    private fun openSheet(title: String?, build: (LinearLayout) -> Unit) {
        closeSheet()
        val dim = View(this).apply {
            setBackgroundColor(0x73000000)
            setOnClickListener { closeSheet() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.task_bg)
            isClickable = true
            elevation = px(12f).toFloat()
            setPadding(0, 0, 0, bottom + px(8f))
        }
        card.addView(
            View(this).apply { setBackgroundResource(R.drawable.handle_light_bg) },
            LinearLayout.LayoutParams(px(24f), px(4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(7f)
                bottomMargin = px(8f)
            },
        )
        if (title != null) card.addView(text(title, R.color.text, 18f).apply { setPadding(px(16f), px(6f), px(16f), px(12f)) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        build(body)
        card.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        })
        root.addView(dim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { topMargin = top + px(48f) })
        over = listOf(dim, card)
    }

    /** One line of a sheet: an icon, words, and a tick when it is the one chosen. */
    private fun item(into: LinearLayout, icon: Int, tint: Int, label: String, inset: Float = 0f, ticked: Boolean = false, color: Int = R.color.text, tap: () -> Unit) {
        val r = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16f), 0, px(16f), 0)
            setBackgroundResource(ripple())
            setOnClickListener { tap() }
        }
        r.addView(glyph(icon, tint, inset), LinearLayout.LayoutParams(px(24f), px(24f)))
        r.addView(text(label, color, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(16f) })
        if (ticked) r.addView(glyph(R.drawable.ic_check, R.color.mauve), LinearLayout.LayoutParams(px(24f), px(24f)))
        into.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, px(52f)))
    }

    /** The pane's buttons in their order: a tap shows or hides one, its grip drags it to another place. Each change is kept at once. */
    private fun buttonsSheet(): Unit = openSheet(getString(R.string.edit_buttons)) { body ->
        val prefs = Prefs(this)
        val order = TaskButtons.order(prefs.taskButtons).toMutableList()
        val hidden = TaskButtons.hidden(prefs.taskButtonsHidden, prefs.taskButtons).toMutableSet()
        fun keep() {
            prefs.taskButtons = order.joinToString(",")
            prefs.taskButtonsHidden = hidden.joinToString(",")
            render()
        }
        val high = px(52f)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val count = text("", R.color.muted, 13f).apply { setPadding(px(16f), 0, px(16f), px(8f)) }
        fun tell() { count.text = "${order.count { it !in hidden }} of ${TaskButtons.MOST} shown" }
        tell()
        body.addView(count)
        for (name in order.toList()) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16f), 0, px(8f), 0)
                setBackgroundResource(ripple())
            }
            val eye = glyph(R.drawable.ic_eye, R.color.mauve)
            val label = text(TaskButtons.ALL.getValue(name), R.color.text, 16f)
            fun mark() {
                val off = name in hidden
                eye.setImageResource(if (off) R.drawable.ic_eye_off else R.drawable.ic_eye)
                eye.imageTintList = android.content.res.ColorStateList.valueOf(getColor(if (off) R.color.muted else R.color.mauve))
                label.setTextColor(getColor(if (off) R.color.muted else R.color.text))
                row.contentDescription = "${label.text}, ${if (off) "hidden" else "shown"}"
            }
            mark()
            row.setOnClickListener {
                if (name in hidden && order.count { it !in hidden } >= TaskButtons.MOST) {
                    Toast.makeText(this, "Only ${TaskButtons.MOST} fit. Hide one first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!hidden.remove(name)) hidden.add(name)
                mark()
                tell()
                keep()
            }
            val grip = glyph(R.drawable.ic_grip, R.color.muted, 12f)
            var from = 0f
            grip.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        list.parent.requestDisallowInterceptTouchEvent(true)
                        from = e.rawY
                        row.translationZ = px(4f).toFloat()
                        row.setBackgroundColor(getColor(R.color.surface0))
                    }
                    MotionEvent.ACTION_MOVE -> {
                        var at = order.indexOf(name)
                        // Past half of a neighbour, that one changes places with it; the row under the finger stays attached.
                        while (e.rawY - from > high / 2 && at < order.lastIndex) {
                            val other = list.getChildAt(at + 1)
                            list.removeViewAt(at + 1)
                            list.addView(other, at)
                            order.add(at + 1, order.removeAt(at))
                            at++
                            from += high
                        }
                        while (from - e.rawY > high / 2 && at > 0) {
                            val other = list.getChildAt(at - 1)
                            list.removeViewAt(at - 1)
                            list.addView(other, at)
                            order.add(at - 1, order.removeAt(at))
                            at--
                            from -= high
                        }
                        row.translationY = (e.rawY - from).coerceIn(if (at == 0) 0f else -high.toFloat(), if (at == order.lastIndex) 0f else high.toFloat())
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        row.translationY = 0f
                        row.translationZ = 0f
                        row.setBackgroundResource(ripple())
                        keep()
                    }
                }
                true
            }
            row.addView(eye, LinearLayout.LayoutParams(px(24f), px(24f)))
            row.addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(16f) })
            row.addView(grip, LinearLayout.LayoutParams(px(48f), px(48f)))
            list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, high))
        }
        body.addView(list)
        item(body, R.drawable.ic_repeat, R.color.subtext1, "Reset") {
            prefs.taskButtons = ""
            prefs.taskButtonsHidden = ""
            render()
            buttonsSheet()
        }
    }

    private fun prioritySheet() = openSheet("Priority") { body ->
        val tiles = LinearLayout(this).apply { setPadding(px(10f), 0, px(10f), px(8f)) }
        for (p in 1..4) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(if (task?.priority == p) R.drawable.tile_selected_bg else R.drawable.tile_bg)
                setOnClickListener {
                    closeSheet()
                    if (task?.priority != p) change(JSONObject().put("priority", p)) { it.copy(priority = p) }
                }
            }
            tile.addView(glyph(if (p == 4) R.drawable.ic_flag_outline else R.drawable.ic_flag, Palette.priority(p)), LinearLayout.LayoutParams(px(24f), px(24f)))
            val label = text(Priorities.name(this, p), R.color.text, 13f, lines = 2).apply {
                gravity = Gravity.CENTER
                setPadding(px(4f), 0, px(4f), 0)
            }
            tile.addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(4f) })
            tiles.addView(tile, LinearLayout.LayoutParams(0, px(76f), 1f).apply {
                marginStart = px(5f)
                marginEnd = px(5f)
            })
        }
        body.addView(tiles)
    }

    /** The date has a pane of its own, the one a reminder's Schedule opens. */
    /** To [day], at the time it has. */
    private fun putOn(day: LocalDate) {
        val t = task ?: return
        val zone = ZoneId.systemDefault()
        val time = t.due?.local(zone)?.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val due = Edits.due(t.due, day, time, zone)
        if (due != t.due) change(JSONObject().put("due", Edits.dueJson(due))) { it.copy(due = due) }
    }

    private fun dateSheet() = startActivity(Haptics.inside(Intent(this, ScheduleActivity::class.java).putExtra(ID, id)))

    private fun projectSheet() {
        val t = task ?: return
        val projects = ProjectOrder.sorted(this, Store.snapshot(this)?.projects?.values?.filter { !it.archived }.orEmpty())
        fun move(to: String?) {
            closeSheet()
            if (to != t.projectId) change(JSONObject().put("project_id", to ?: JSONObject.NULL)) { it.copy(projectId = to) }
        }
        openSheet("Move to…") { body ->
            item(body, R.drawable.ic_inbox, R.color.mauve, getString(R.string.inbox), inset = 2.5f, ticked = t.projectId == null) { move(null) }
            for (p in projects) item(body, R.drawable.ic_hash, Palette.nearest(p.color), p.name, inset = 4.5f, ticked = p.id == t.projectId) { move(p.id) }
        }
    }

    private fun labelSheet() {
        val t = task ?: return
        val labels = Store.snapshot(this)?.labels?.values?.sortedBy { it.name.lowercase() }.orEmpty()
        openSheet("Labels") { body ->
            newLabel(body, labels)
            for (l in labels) item(body, R.drawable.ic_tag, Palette.nearest(l.color), l.name, ticked = l.id in t.labels) {
                val next = if (l.id in t.labels) t.labels - l.id else t.labels + l.id
                change(JSONObject().put("labels", JSONArray(next))) { it.copy(labels = next) }
                // Open for the next one, redrawn with the tick moved.
                labelSheet()
            }
        }
    }

    /** The line of the label sheet that makes a label and puts it on the task; ready to type in when there is none to pick. */
    private fun newLabel(into: LinearLayout, labels: List<Named>) {
        val field = EditText(this).apply {
            typeface = mono
            textSize = 16f
            hint = getString(R.string.new_label)
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.muted))
            background = null
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val done = glyph(R.drawable.ic_check, R.color.mauve, 12f).apply {
            contentDescription = getString(R.string.new_label)
            visibility = View.INVISIBLE
            setBackgroundResource(ripple())
        }
        fun make() {
            val name = field.text.toString().trim().removePrefix("@").trim()
            if (name.isEmpty() || !field.isEnabled) return
            labels.find { it.name.equals(name, ignoreCase = true) }?.let { return wear(it, true) }
            val api = Prefs(this).api() ?: return
            field.isEnabled = false
            done.visibility = View.INVISIBLE
            fun failed(words: String) = runOnUiThread {
                toast(words)
                field.isEnabled = true
                done.visibility = View.VISIBLE
            }
            io.execute {
                try {
                    val o = api.post("/labels", JSONObject().put("name", name), UUID.randomUUID().toString()).let { it.optJSONObject("label") ?: it }
                    val made = Named(o.str("id") ?: throw IOException("no id"), o.str("name") ?: name, o.str("color"))
                    Store.addLabel(applicationContext, made)
                    // Put on the task even if the sheet was closed meanwhile; opened again only if it was not.
                    runOnUiThread { wear(made, field.isAttachedToWindow) }
                } catch (e: ApiException) {
                    failed(e.message ?: "HTTP ${e.status}")
                } catch (e: IOException) {
                    failed(getString(R.string.unreachable) + " The label was not made.")
                }
            }
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) { done.visibility = if (s.isBlank()) View.INVISIBLE else View.VISIBLE }
        })
        field.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_DONE || enter) { make(); true } else false
        }
        done.setOnClickListener { make() }
        val r = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16f), 0, px(4f), 0)
        }
        r.addView(glyph(R.drawable.ic_plus, R.color.subtext1), LinearLayout.LayoutParams(px(24f), px(24f)))
        r.addView(field, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = px(16f) })
        r.addView(done, LinearLayout.LayoutParams(px(48f), px(48f)))
        into.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, px(52f)))
        if (labels.isEmpty()) field.postDelayed({
            if (field.isAttachedToWindow && field.requestFocus()) getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }, 100)
    }

    /** Puts [label] on the task, and with [open] shows the sheet again with it ticked. */
    private fun wear(label: Named, open: Boolean) {
        val t = task ?: return
        if (label.id !in t.labels) {
            val next = t.labels + label.id
            change(JSONObject().put("labels", JSONArray(next))) { it.copy(labels = next) }
        }
        if (open && !isFinishing && !isDestroyed) labelSheet()
    }

    private fun reminderSheet() {
        val t = task ?: return
        if (t.due == null) return toast("Give the task a date first; a reminder counts from it.")
        fun add(offset: Int) {
            closeSheet()
            val api = Prefs(this).api() ?: return
            val key = UUID.randomUUID().toString()
            io.execute {
                try {
                    api.post("/reminders", JSONObject().put("task_id", id).put("kind", "relative").put("offset_minutes", offset), key)
                    runOnUiThread { toast("Reminder added") }
                    Sync.runAsync(this)
                } catch (e: ApiException) {
                    runOnUiThread { toast(e.message ?: "HTTP ${e.status}") }
                } catch (e: IOException) {
                    runOnUiThread { toast(getString(R.string.unreachable) + " The reminder was not added.") }
                }
            }
        }
        openSheet("Add a reminder") { body ->
            item(body, R.drawable.ic_alarm, R.color.subtext1, "At time of task", inset = 2f) { add(0) }
            item(body, R.drawable.ic_alarm, R.color.subtext1, "10 minutes before", inset = 2f) { add(-10) }
            item(body, R.drawable.ic_alarm, R.color.subtext1, "30 minutes before", inset = 2f) { add(-30) }
            item(body, R.drawable.ic_alarm, R.color.subtext1, "1 hour before", inset = 2f) { add(-60) }
            item(body, R.drawable.ic_alarm, R.color.subtext1, "1 day before", inset = 2f) { add(-1440) }
        }
    }

    private fun setDeadline(d: LocalDate?) {
        closeSheet()
        change(JSONObject().put("deadline", d?.toString() ?: JSONObject.NULL)) { it.copy(deadline = d?.toString()) }
    }

    private fun pickDeadline() {
        closeSheet()
        val from = task?.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        pickDate(from) { setDeadline(it) }
    }

    private fun deadlineSheet() = openSheet("Deadline") { body ->
        item(body, R.drawable.ic_hourglass, R.color.subtext1, "Pick another day…") { pickDeadline() }
        item(body, R.drawable.ic_none, R.color.muted, "No deadline") { setDeadline(null) }
    }

    private fun moreSheet() = openSheet(null) { body ->
        if (created > 0) {
            val at = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "MMM d HH:mm" else "MMM d h:mm a", Locale.ENGLISH).format(Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()))
            body.addView(text("Added on $at", R.color.muted, 14f).apply { setPadding(px(16f), px(4f), px(16f), px(12f)) })
            body.addView(View(this).apply { setBackgroundColor(getColor(R.color.surface0)) }, LinearLayout.LayoutParams(MATCH_PARENT, px(1f)))
        }
        item(body, R.drawable.ic_pencil, R.color.subtext1, getString(R.string.edit_task)) { edit(false) }
        item(body, R.drawable.ic_link, R.color.subtext1, "Copy link to task") {
            closeSheet()
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("OpenTodo task", Prefs(this).server.trimEnd('/') + OpenTodo.taskPath(id)))
        }
        item(body, R.drawable.ic_trash, R.color.red, "Delete task", color = R.color.red) { confirmDelete() }
    }

    private fun confirmDelete() = openSheet("Delete this task?") { body ->
        body.addView(text("It goes to the Trash in OpenTodo, where it can be restored.", R.color.subtext1, 15f, 3).apply { setPadding(px(16f), 0, px(16f), px(8f)) })
        item(body, R.drawable.ic_trash, R.color.red, "Delete", color = R.color.red) {
            closeSheet()
            val api = Prefs(this).api() ?: return@item
            io.execute {
                try {
                    api.delete("/tasks/${enc(id)}")
                    if (Store.onChange === changed) Store.onChange = null
                    Store.removeTask(this, id)
                    TodayWidget.redrawAll(this)
                    Sync.runAsync(this)
                    runOnUiThread { finish() }
                } catch (e: ApiException) {
                    runOnUiThread { toast(e.message ?: "HTTP ${e.status}") }
                } catch (e: IOException) {
                    runOnUiThread { toast(getString(R.string.unreachable) + " The task was not deleted.") }
                }
            }
        }
        item(body, R.drawable.ic_none, R.color.muted, "Cancel") { closeSheet() }
    }

    // ---- The name and description, on a page of their own -------------------------------------

    private fun field(value: String, hint: String, sp: Float) = QuickLine(this).apply {
        setText(value)
        this.hint = hint
        background = null
        typeface = mono
        includeFontPadding = false
        setTextColor(getColor(R.color.text))
        setHintTextColor(getColor(R.color.overlay1))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setPadding(0, px(6f), 0, px(6f))
    }

    private fun closeEditor() {
        editor?.let {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0)
            root.removeView(it)
        }
        editor = null
    }

    private fun edit(notes: Boolean) {
        val t = task ?: return
        closeSheet()
        closeEditor()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.base))
            isClickable = true
            setPadding(0, top + px(22f), 0, 0)
        }
        val title = field(t.title, getString(R.string.task_name), 20f)
        // Before the server has answered, the description is not known, and saving one would replace it unseen.
        val body = field(description, if (loaded) getString(R.string.task_description) else "Description (needs the server)", 16f).apply { isEnabled = loaded }
        val save = text(getString(R.string.save), R.color.muted, 18f).apply { setPadding(px(16f), px(12f), px(18f), px(12f)) }
        fun changed() = title.text.toString().trim() != t.title || (loaded && body.text.toString().trim() != description.trim())
        fun savable() = title.text.isNotBlank() && changed()

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(glyph(R.drawable.ic_back, R.color.text, 12f).apply { setOnClickListener { closeEditor() } }, LinearLayout.LayoutParams(px(48f), px(48f)).apply { marginStart = px(4f) })
        bar.addView(text(getString(R.string.edit_task), R.color.text, 18f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(9f) })
        bar.addView(save)
        page.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, px(56f)))

        val name = LinearLayout(this).apply { setPadding(px(16f), 0, px(24f), 0) }
        name.addView(glyph(if (t.priority == 4) R.drawable.ic_ring else R.drawable.ic_ring_priority, Palette.priority(t.priority), 9f).apply { alpha = 0.5f }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { topMargin = px(1f) })
        name.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(9.5f) })
        page.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6f) })

        val more = LinearLayout(this).apply { setPadding(px(24f), 0, px(24f), 0) }
        more.addView(glyph(R.drawable.ic_lines, R.color.subtext1), LinearLayout.LayoutParams(px(24f), px(24f)).apply { topMargin = px(5f) })
        more.addView(body, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(17.5f) })
        page.addView(more, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14f) })

        // Dates, times and tags typed into the title are read as in quick add ([TitleEdit]). What the
        // title had before is marked, and the marks move with their words: those are not read.
        val labels = Store.snapshot(this)?.labels?.values.orEmpty()
        var ready = false
        val waiting = ArrayList<() -> Unit>()
        fun readTitle(done: (Parsed?) -> Unit) {
            if (!ready) {
                waiting.add { readTitle(done) }
                return
            }
            val typed = title.text.toString()
            if (typed.isBlank() || typed.trim() == t.title) return done(null)
            readEntry(typed, title.plain(), done)
        }
        readEntry(t.title) { p ->
            for (k in p?.tokens.orEmpty()) {
                if (k.end > t.title.length || k.end > title.length()) continue
                val words = t.title.substring(k.start, k.end)
                if (title.text.substring(k.start, k.end) == words) title.keep(k.start, k.end)
            }
            ready = true
            waiting.forEach { it() }
            waiting.clear()
        }
        title.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                val typed = s.toString()
                readTitle { p -> if (title.text.toString() == typed) title.show(p?.let { TitleEdit.tokens(it, labels) }.orEmpty()) }
            }
        })

        val watch = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) = save.setTextColor(getColor(if (savable()) R.color.mauve else R.color.muted))
        }
        title.addTextChangedListener(watch)
        body.addTextChangedListener(watch)
        save.setOnClickListener {
            if (!savable()) return@setOnClickListener
            save.isEnabled = false
            val typed = title.text.toString()
            val notesNow = body.text.toString().trim()
            readTitle { p ->
                val made = TitleEdit.change(task ?: t, typed, p?.takeIf { it.line == typed }, labels, ZoneId.systemDefault())
                if (loaded && notesNow != description.trim()) {
                    description = notesNow
                    made.patch.put("description", description)
                }
                closeEditor()
                change(made.patch, made.local)
            }
        }

        root.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        editor = page
        val focus = if (notes && loaded) body else title
        focus.requestFocus()
        focus.setSelection(focus.length())
        focus.post { getSystemService(InputMethodManager::class.java).showSoftInput(focus, 0) }
    }

    // ---- Comments ---------------------------------------------------------------------------

    private fun sendComment() {
        val words = comment.text.toString().trim()
        val api = Prefs(this).api()
        if (words.isEmpty() || api == null) return
        val key = UUID.randomUUID().toString()
        comment.isEnabled = false
        io.execute {
            val result = try {
                api.post("/tasks/${enc(id)}/comments", JSONObject().put("body", words), key)
            } catch (e: ApiException) {
                e.message ?: "HTTP ${e.status}"
            } catch (e: IOException) {
                getString(R.string.unreachable) + " The comment was not saved."
            }
            runOnUiThread {
                comment.isEnabled = true
                if (result is JSONObject) {
                    comments = comments + result
                    comment.setText("")
                    render()
                    findViewById<ScrollView>(R.id.scroll).post { findViewById<ScrollView>(R.id.scroll).fullScroll(View.FOCUS_DOWN) }
                } else {
                    toast(result.toString())
                }
            }
        }
    }

    companion object {
        /** Intent extra: the id of the task to show. */
        const val ID = "id"
        const val NESTED = "nested"
    }
}
