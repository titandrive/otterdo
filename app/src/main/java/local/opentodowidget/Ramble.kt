package local.opentodowidget

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Talk, and get tasks: the pane listens until Done, Claude makes a list of what was said, and the
 * list is looked over before anything is added. Each task is a quick-add line, read by the same
 * parser as quick add's, so what a tile marks is what will be set, and a tap on it edits it.
 * Added tasks go the way of quick add's: kept on the phone and sent by the refresh that follows.
 */
class RambleActivity : SheetActivity() {
    private enum class Step { LISTEN, WORDS, THINK, REVIEW, NOTE }

    /** One task of the list. */
    private inner class Entry(val said: Said) {
        val key: String = UUID.randomUUID().toString()
        val line = QuickLine(this@RambleActivity)
        var parsed: Parsed? = null
        lateinit var view: View
        /** Its sub-tasks: plain titles, not read as quick-add lines. */
        val subs = ArrayList<EditText>()

        fun read(done: () -> Unit = {}) {
            val text = line.text.toString()
            val p = parser
            if (parsed?.line == text || text.isBlank() || p == null) return done()
            val plain = line.plain()
            val masked = QuickText.mask(text, plain)
            val sent = QuickText.sent(masked)
            p.read(sent.text, setting.put("today", LocalDate.now().toString()).put("now", clock())) { answer ->
                if (answer != null && line.text.toString() == text) {
                    parsed = QuickText.unmask(QuickText.parsed(masked, sent, answer), text, plain).also { line.show(it.tokens) }
                }
                done()
            }
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: FrameLayout
    private lateinit var sheet: LinearLayout
    private lateinit var title: TextView
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var foot: LinearLayout

    private var step = Step.NOTE
    private var words = ""
    private var listener: Listener? = null
    private var live: TextView? = null
    private var mic: View? = null
    private var field: EditText? = null
    private val entries = ArrayList<Entry>()
    private var parser: LocalParser? = null
    private lateinit var setting: JSONObject
    private var projects: Map<String, Named> = emptyMap()
    private var labels: List<Named> = emptyList()
    /** Counts up with each question to Claude, so an answer to one given up is dropped. */
    private var asked = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet(R.layout.activity_ramble)
        root = findViewById(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        title = findViewById(R.id.title)
        scroll = findViewById(R.id.scroll)
        body = findViewById(R.id.body)
        status = findViewById(R.id.status)
        foot = findViewById(R.id.foot)
        root.setOnClickListener { leave() }
        drag(findViewById(R.id.handle), sheet, down = {
            leave()
            if (isFinishing) @Suppress("DEPRECATION") overridePendingTransition(0, 0) else sheet.animate().translationY(0f).setDuration(160).start()
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        }
        Store.snapshot(this)?.let { s ->
            projects = s.projects.filterValues { !it.archived }
            labels = s.labels.values.sortedBy { it.name.lowercase() }
        }
        setting = LocalParser.setting(this, projects.values, labels)
        parser = try { LocalParser(this) } catch (e: Exception) {
            Log.w("OpenTodoWidget", "ramble: no web view for the parser; the server reads the lines", e)
            null
        }

        val prefs = Prefs(this)
        words = savedInstanceState?.getString("words").orEmpty()
        when {
            !prefs.configured -> note(getString(R.string.not_set_up), "Open settings") { settings() }
            prefs.claudeKey == null -> note("Ramble turns what you say into tasks with Claude. Add your Anthropic API key in the widget\u2019s settings first.", "Open settings") { settings() }
            words.isNotEmpty() -> showWords()
            else -> begin()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("words", field?.text?.toString() ?: words)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    /** Out of sight, the microphone is off; what was said stays. */
    override fun onStop() {
        super.onStop()
        if (step == Step.LISTEN && !isFinishing) {
            listener?.close()
            showWords()
        }
    }

    override fun onDestroy() {
        listener?.close()
        parser?.close()
        io.shutdown()
        super.onDestroy()
    }

    private fun clock(): String = LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }

    private fun settings() {
        startActivity(Intent(this, SettingsActivity::class.java))
        finish()
    }

    // ---- Parts ------------------------------------------------------------------------------

    private fun clear(to: Step, heading: String) {
        step = to
        live = null
        mic = null
        field = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title.text = heading
        body.removeAllViews()
        foot.removeAllViews()
        status.visibility = View.GONE
    }

    private fun say(message: String?) {
        status.text = message.orEmpty()
        status.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    /** A button of the foot, filled for the one that goes on. */
    private fun button(label: String, main: Boolean, tap: () -> Unit) {
        val b = text(label, if (main) R.color.on_accent else R.color.mauve, 15f).apply {
            gravity = Gravity.CENTER
            if (main) setBackgroundResource(R.drawable.send_bg) else setBackgroundResource(ripple())
            setPadding(px(16f), 0, px(16f), 0)
            setOnClickListener { tap() }
        }
        val p = if (main) LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) else LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
        foot.addView(b, p.apply { if (foot.childCount > 0) marginStart = px(8f) })
    }

    private fun note(message: String, label: String, tap: () -> Unit) {
        clear(Step.NOTE, "Ramble")
        body.addView(text(message, R.color.subtext1, 15f, 12), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        button(label, true, tap)
    }

    // ---- Listening --------------------------------------------------------------------------

    private fun begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            note("Ramble needs the microphone to hear you.", "Allow the microphone") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        listen()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        // An empty answer is a question cut short, not a no.
        val answer = grantResults.firstOrNull() ?: return
        if (answer == PackageManager.PERMISSION_GRANTED) return listen()
        if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // Android will not ask again.
            note("Allow the microphone for OpenTodo Widget in Android\u2019s settings, under Permissions.", "Open its settings") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                finish()
            }
        }
    }

    /** Listens; what was already said stays in front of what comes. */
    private fun listen() {
        val before = words
        clear(Step.LISTEN, "Listening\u2026")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fun joined(w: String) = listOf(before, w).filter { it.isNotBlank() }.joinToString(" ")
        val circle = FrameLayout(this).apply {
            val ring = View(this@RambleActivity).apply {
                setBackgroundResource(R.drawable.mic_bg)
                alpha = 0.35f
            }
            addView(ring, FrameLayout.LayoutParams(px(56f), px(56f), Gravity.CENTER))
            addView(glyph(R.drawable.ic_mic, R.color.mauve), FrameLayout.LayoutParams(px(28f), px(28f), Gravity.CENTER))
            mic = ring
        }
        body.addView(circle, LinearLayout.LayoutParams(MATCH_PARENT, px(96f)))
        val t = text(before, R.color.text, 17f, Int.MAX_VALUE)
        // Only the heading until there are words.
        t.visibility = if (before.isEmpty()) View.GONE else View.VISIBLE
        t.setLineSpacing(px(3f).toFloat(), 1f)
        body.addView(t, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        live = t
        button("Done", true) { finishListening() }
        listener?.close()
        listener = Listener(
            this,
            onText = { w ->
                if (step == Step.LISTEN && w.isNotBlank()) {
                    words = joined(w)
                    live?.text = words
                    live?.visibility = View.VISIBLE
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            },
            onLevel = { l -> mic?.animate()?.scaleX(1f + 0.6f * l)?.scaleY(1f + 0.6f * l)?.setDuration(80)?.start() },
            onStop = { why -> if (step == Step.LISTEN) { showWords(); say(why) } },
        ).also { it.start() }
    }

    private fun finishListening() {
        title.text = "One moment\u2026"
        val before = words
        listener?.finish { _ ->
            // The words as shown already hold all that was heard but the last correction.
            if (words.isBlank()) words = before
            if (words.isBlank()) {
                showWords()
                say("Nothing was heard.")
            } else ask()
        }
    }

    // ---- The words, to look at or mend --------------------------------------------------------

    private fun showWords() {
        clear(Step.WORDS, "What you said")
        val f = EditText(this).apply {
            background = null
            typeface = mono
            setText(words)
            hint = "Tap to type, or use the microphone"
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.overlay1))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, 0, 0, 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        body.addView(f, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        field = f
        button("Keep talking", false) { words = f.text.toString().trim(); begin() }
        button("Make tasks", true) {
            words = f.text.toString().trim()
            if (words.isNotEmpty()) ask()
        }
    }

    // ---- Claude -----------------------------------------------------------------------------

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun ask() {
        val prefs = Prefs(this)
        val key = prefs.claudeKey ?: return note("Add your Anthropic API key in the widget\u2019s settings first.", "Open settings") { settings() }
        hideKeyboard()
        clear(Step.THINK, "Making tasks\u2026")
        body.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.mauve)) }, LinearLayout.LayoutParams(MATCH_PARENT, px(36f)).apply { bottomMargin = px(12f) })
        body.addView(text(words, R.color.muted, 15f, 8), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        button("Cancel", false) { asked++; showWords() }
        val n = ++asked
        val claude = Claude(key, prefs.claudeModel)
        val said = words
        val today = LocalDate.now()
        val now = clock()
        val boxes = projects.values.map { it.name }
        val tags = labels.map { it.name }
        io.execute {
            var problem: String? = null
            val tasks = try {
                claude.tasks(said, today, now, boxes, tags)
            } catch (e: ClaudeException) {
                problem = e.message
                null
            } catch (e: IOException) {
                problem = "Can\u2019t reach Claude. Your words are kept here: try again when you are online."
                null
            } catch (e: Exception) {
                Log.w("OpenTodoWidget", "ramble: " + e.javaClass.simpleName)
                problem = "Something went wrong. Try again."
                null
            }
            runOnUiThread {
                if (n != asked || isFinishing || isDestroyed) return@runOnUiThread
                when {
                    tasks == null -> { showWords(); failed(problem) }
                    tasks.isEmpty() -> { showWords(); say("Claude found nothing to do in this.") }
                    else -> review(tasks)
                }
            }
        }
    }

    /** What went wrong, and the way on without Claude: the words as one task. */
    private fun failed(problem: String?) {
        say(problem)
        foot.removeAllViews()
        button("Add as one task", false) {
            words = field?.text?.toString()?.trim().orEmpty()
            if (words.isNotEmpty()) {
                val short = words.length <= 120
                review(listOf(if (short) Said(words, words, "") else words.take(80).substringBeforeLast(' ').let { Said(it, it, words) }))
            }
        }
        button("Try again", true) {
            words = field?.text?.toString()?.trim().orEmpty()
            if (words.isNotEmpty()) ask()
        }
    }

    // ---- The list ---------------------------------------------------------------------------

    private fun review(tasks: List<Said>) {
        clear(Step.REVIEW, "")
        entries.clear()
        for (s in tasks) entries.add(Entry(s).also { it.view = row(it); body.addView(it.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8f) }) })
        entries.forEach { it.read() }
        button("Back", false) { entries.clear(); showWords() }
        button("", true) { addAll() }
        count()
    }

    private fun count() {
        val n = entries.size
        title.text = if (n == 1) "1 task" else "$n tasks"
        (foot.getChildAt(1) as? TextView)?.text = if (n == 1) "Add task" else "Add all $n"
    }

    private fun row(e: Entry): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.field_bg)
            setPadding(px(12f), px(10f), 0, px(10f))
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        e.line.apply {
            background = null
            typeface = mono
            includeFontPadding = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setHorizontallyScrolling(false)
            maxLines = 6
            setTextColor(getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(px(4f), px(4f), px(4f), px(4f))
            setLineSpacing(px(4f).toFloat(), 1f)
            setText(e.said.line)
            // The title's words are only words, whatever they look like, until one is changed.
            Regex("\\S+").findAll(e.said.title).forEach { keep(it.range.first, it.range.last + 1) }
            onPlain = { e.parsed = null; e.read() }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) { e.read() }
            })
        }
        column.addView(e.line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (e.said.notes.isNotEmpty()) column.addView(text(e.said.notes, R.color.muted, 13f, 4), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = px(4f)
            topMargin = px(4f)
        })
        for (s in e.said.subs) column.addView(subRow(e, s, column), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        card.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(glyph(R.drawable.ic_x, R.color.muted, 11f).apply {
            contentDescription = "Remove"
            setOnClickListener {
                entries.remove(e)
                body.removeView(e.view)
                if (entries.isEmpty()) showWords() else count()
            }
        }, LinearLayout.LayoutParams(px(42f), px(42f)))
        return card
    }

    private fun subRow(e: Entry, title: String, column: LinearLayout): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val field = EditText(this).apply {
            background = null
            typeface = mono
            includeFontPadding = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setHorizontallyScrolling(false)
            maxLines = 3
            setTextColor(getColor(R.color.subtext1))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(px(4f), px(6f), px(4f), px(6f))
            setText(title)
        }
        e.subs.add(field)
        row.addView(text("\u2022", R.color.mauve, 14f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8f) })
        row.addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(4f) })
        row.addView(glyph(R.drawable.ic_x, R.color.muted, 11f).apply {
            contentDescription = "Remove"
            setOnClickListener {
                e.subs.remove(field)
                column.removeView(row)
            }
        }, LinearLayout.LayoutParams(px(36f), px(36f)))
        return row
    }

    /** Reads what is not read yet, then keeps every task and has them sent. */
    private fun addAll() {
        val all = entries.filter { it.line.text.isNotBlank() }
        if (all.isEmpty() || step != Step.REVIEW) return
        step = Step.THINK
        var left = all.size
        for (e in all) e.read {
            if (--left == 0) save(all)
        }
    }

    private fun save(all: List<Entry>) {
        val prefs = Prefs(this)
        val home = AddTo.project(prefs.addTo, prefs.addedTo, projects.keys)
        val at = System.currentTimeMillis()
        // Counts up with each, so that a task is sent before its sub-tasks.
        var n = at
        for (e in all) {
            val text = e.line.text.toString().trim()
            val p = e.parsed?.takeIf { it.line == e.line.text.toString() }
            Store.addAdd(this, Add(e.key, text, e.said.notes, LocalDate.now().toString(), clock(), p?.title, p?.fields, n++, null, home))
            // Where the task itself goes; unread, only the server knows.
            val project = p?.fields?.let { f -> f.str("project_id") ?: home.takeIf { f.str("sector") == null } }
            for (s in e.subs) {
                val sub = s.text.toString().trim()
                if (sub.isNotEmpty()) Store.addAdd(this, Add(UUID.randomUUID().toString(), sub, "", LocalDate.now().toString(), clock(), sub, JSONObject(), n++, Add.ID + e.key, project))
            }
        }
        TodayWidget.redrawAll(this)
        Sync.runAsync(this)
        SyncJob.soon(this)
        finish()
    }

    // ---- Leaving ----------------------------------------------------------------------------

    /** Closes the pane; with something said, only when that is told to go. */
    private fun leave() {
        val said = field?.text?.toString() ?: words
        if (said.isBlank() || step == Step.NOTE) return finish()
        if (step == Step.LISTEN) {
            // The first way out stops the microphone and leaves the words.
            listener?.close()
            return showWords()
        }
        if (step == Step.THINK) {
            asked++
            return showWords()
        }
        val held = (0 until foot.childCount).map { foot.getChildAt(it) }
        if (held.any { it.tag == "leave" }) return
        foot.removeAllViews()
        button("Discard", false) { finish() }
        button("Keep", true) {
            foot.removeAllViews()
            held.forEach { foot.addView(it) }
        }
        foot.getChildAt(0).tag = "leave"
    }
}
