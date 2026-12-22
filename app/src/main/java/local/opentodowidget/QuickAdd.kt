package local.opentodowidget

import android.app.DatePickerDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** One thing the server's parser recognised in the line: what it sets and where its words are. */
class Token(val kind: String, val start: Int, val end: Int)

/** What OpenTodo's own quick-add parser made of a line (`POST /api/v1/quick-add/parse`). */
class Parsed(val line: String, val title: String, val fields: JSONObject, val tokens: List<Token>) {
    fun token(kind: String): Token? = tokens.firstOrNull { it.kind == kind }

    /** Every stretch of the line [kind] was read from: a date and its time may stand apart. */
    fun tokens(kind: String): List<Token> = tokens.filter { it.kind == kind }

    companion object {
        fun from(line: String, o: JSONObject): Parsed {
            val tokens = ArrayList<Token>()
            val chips = o.optJSONArray("chips") ?: JSONArray()
            for (i in 0 until chips.length()) {
                val c = chips.optJSONObject(i) ?: continue
                val start = c.optInt("start", -1)
                val end = c.optInt("end", -1)
                // Offsets count UTF-16 units, as a Kotlin string does. "unmatched" is a #name that names nothing.
                if (start in 0 until end && end <= line.length && c.optString("kind") != "unmatched") tokens.add(Token(c.optString("kind"), start, end))
            }
            // Neighbours of one kind with only space between them ("tomorrow" "3pm") are one stretch, and one tile.
            val joined = ArrayList<Token>()
            for (t in tokens.sortedBy { it.start }) {
                val last = joined.lastOrNull()
                if (last != null && last.kind == t.kind && t.start >= last.end && line.substring(last.end, t.start).isBlank()) joined[joined.size - 1] = Token(t.kind, last.start, t.end)
                else joined.add(t)
            }
            return Parsed(line, o.str("title") ?: line, o.optJSONObject("fields") ?: JSONObject(), joined)
        }
    }
}

/** The words on the chips and the edits their menus make to the line. */
object QuickText {
    fun dueLabel(date: LocalDate, time: LocalTime?, today: LocalDate, clock24: Boolean): String {
        val day = when (val days = ChronoUnit.DAYS.between(today, date)) {
            0L -> "Today"
            1L -> "Tomorrow"
            -1L -> "Yesterday"
            in 2L..6L -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            else -> DateTimeFormatter.ofPattern(if (date.year == today.year) "MMM d" else "MMM d yyyy", Locale.ENGLISH).format(date)
        }
        return if (time == null) day else day + " " + DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a", Locale.ENGLISH).format(time)
    }

    /** Overdue red, today green, tomorrow peach, the week ahead mauve, later plain. */
    fun dueTone(date: LocalDate, today: LocalDate): Int = when (ChronoUnit.DAYS.between(today, date)) {
        in Long.MIN_VALUE..-1L -> R.color.red
        0L -> R.color.green
        1L -> R.color.peach
        in 2L..6L -> R.color.mauve
        else -> R.color.text
    }

    private fun span(minutes: Int): String = when {
        minutes % 1440 == 0 -> (minutes / 1440).let { if (it == 1) "1 day" else "$it days" }
        minutes % 60 == 0 -> (minutes / 60).let { if (it == 1) "1 hour" else "$it hours" }
        else -> "$minutes min"
    }

    /** The reminders the line sets, in a few words; null when it sets none. */
    fun reminderLabel(reminders: JSONArray?): String? {
        val n = reminders?.length() ?: 0
        if (n == 0) return null
        if (n > 1) return "$n reminders"
        val r = reminders!!.optJSONObject(0) ?: return "1 reminder"
        if (r.optString("kind") != "relative") return listOfNotNull(r.str("date"), r.str("time")).joinToString(" ").ifEmpty { "1 reminder" }
        val offset = r.optInt("offset_minutes")
        return when {
            offset == 0 -> "At time of task"
            offset < 0 -> span(-offset) + " before"
            else -> span(offset) + " after"
        }
    }

    /**
     * The edit that makes the line say [words] for a field: in place of the [token] that sets it now,
     * or at the end; without [words], the token goes, with one of the spaces around it. Returns the
     * range to replace and what with.
     */
    fun edit(text: CharSequence, token: Token?, words: String?): Triple<Int, Int, String> {
        val n = text.length
        return when {
            token != null && words != null -> Triple(token.start, token.end, words)
            token != null -> when {
                token.start > 0 && text[token.start - 1] == ' ' -> Triple(token.start - 1, token.end, "")
                token.end < n && text[token.end] == ' ' -> Triple(token.start, token.end + 1, "")
                else -> Triple(token.start, token.end, "")
            }
            words != null -> Triple(n, n, (if (n > 0 && !text[n - 1].isWhitespace()) " " else "") + words + " ")
            else -> Triple(n, n, "")
        }
    }

    /** Shorthands this app adds to the server's own (`tod`, `tdy`, `tmr`, `tmrw`), each as one the server knows of the same length. */
    private val SHORTHANDS = mapOf("tom" to "tmr", "tod" to "tdy")

    /**
     * The line as it is sent to be read: `tom` and `tod` standing alone, in any case and outside
     * double quotes, become `tmr` and `tdy`. The length is unchanged, so what the server says about
     * positions holds for the line as typed. Also returns where words were swapped.
     */
    fun shorthand(line: String): Pair<String, List<Int>> {
        val out = StringBuilder(line)
        val swapped = ArrayList<Int>()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '"') quoted = !quoted
            if (c.isLetterOrDigit() && (i == 0 || !line[i - 1].isLetterOrDigit())) {
                var end = i
                while (end < line.length && line[end].isLetterOrDigit()) end++
                val to = SHORTHANDS[line.substring(i, end).lowercase()]
                // Not `#tom` or `@tom`: those are a project and a label.
                if (to != null && !quoted && (i == 0 || line[i - 1].isWhitespace())) {
                    out.replace(i, end, to)
                    swapped.add(i)
                }
                i = end
            } else {
                i++
            }
        }
        return out.toString() to swapped
    }

    /**
     * The title for a line whose shorthands were swapped: a swapped word the server did not take as
     * a date is still in [title], and gets its typed spelling back.
     */
    fun unswap(title: String, line: String, swapped: List<Int>, tokens: List<Token>): String {
        var t = title
        var from = 0
        for (at in swapped) {
            if (tokens.any { at >= it.start && at < it.end }) continue
            val typed = line.substring(at, at + 3)
            val sent = SHORTHANDS.getValue(typed.lowercase())
            val found = Regex("(?<![\\p{L}\\p{N}])" + sent + "(?![\\p{L}\\p{N}])").find(t, from) ?: continue
            t = t.replaceRange(found.range, typed)
            from = found.range.last + 1
        }
        return t
    }

    /** A parser's [answer] about [line], which it was sent with the shorthands at [swapped] swapped. */
    fun parsed(line: String, swapped: List<Int>, answer: JSONObject): Parsed {
        val p = Parsed.from(line, answer)
        return if (swapped.isEmpty()) p else Parsed(line, unswap(p.title, line, swapped, p.tokens), p.fields, p.tokens)
    }

    /** Has the server read [line], with this app's shorthands: the way when the parser on the phone cannot run. */
    fun read(api: Api, line: String, today: String, now: String): Parsed {
        val (sent, swapped) = shorthand(line)
        return parsed(line, swapped, api.post("/quick-add/parse", JSONObject().put("line", sent).put("today", today).put("now", now)))
    }

    /** A name as `#name` and `@name` compare it: case, spaces and punctuation aside. */
    fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }
}

/**
 * OpenTodo's own quick-add parser, on the phone: the script `assets/quickadd.js` is OpenTodo's web
 * parser bundled as it stands (see `parser/build.mjs`), run in a web view that shows nothing and may
 * load nothing, so a line is read at once and without a network. It answers in the shape of the
 * server's `POST /api/v1/quick-add/parse`. Made and used on the main thread.
 */
class LocalParser(context: Context) {
    private val web = WebView(context.applicationContext)
    private var ready = false
    private val waiting = ArrayList<() -> Unit>()

    init {
        web.settings.javaScriptEnabled = true
        web.settings.blockNetworkLoads = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        val script = context.assets.open("quickadd.js").bufferedReader().use { it.readText() }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (ready) return
                web.evaluateJavascript(script) {
                    ready = true
                    waiting.forEach { it() }
                    waiting.clear()
                }
                // In the log, for telling which parser a phone is using.
                web.evaluateJavascript("typeof OpenTodoParser === 'object' && OpenTodoParser.read('x tomorrow p1', {today:'2026-01-01', now:'10:00', languages:['en'], projects:[]}).fields.priority === 1") {
                    Log.i("OpenTodoWidget", "quick-add parser on the phone: " + if (it == "true") "ready" else "not working ($it)")
                }
            }
        }
        web.loadDataWithBaseURL(null, "<!doctype html><title></title>", "text/html", "utf-8", null)
    }

    /**
     * Reads [line] in [context] (today, now, languages, projects, labels and the date habits, as
     * `parser/entry.ts` takes them); [done] gets the answer, or null if the parser could not run.
     */
    fun read(line: String, context: JSONObject, done: (JSONObject?) -> Unit) {
        val call = "JSON.stringify(OpenTodoParser.read(" + JSONObject.quote(line) + "," + context + "))"
        val run = {
            web.evaluateJavascript(call) { result ->
                // The result is the script's string as a JSON string; "null" when the script threw.
                done(runCatching { JSONObject(JSONTokener(result).nextValue() as String) }.getOrNull())
            }
        }
        if (ready) run() else waiting.add(run)
    }

    fun close() {
        waiting.clear()
        web.destroy()
    }
}

/**
 * The task name field. What the parser recognised is drawn on a rounded tile behind its words, as
 * the reference does: a date's tile hugs the words, the others stand a little wider.
 */
class QuickLine(context: Context, attrs: AttributeSet) : EditText(context, attrs) {
    private class Pill(val start: Int, val end: Int, val wide: Boolean)

    private var pills: List<Pill> = emptyList()
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.surface0) }

    /** Told whenever the caret moves. */
    var onCaret: (() -> Unit)? = null

    init {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable) {}

            // Until the line is read again, tiles before an edit stay, tiles after it move with their words, and one touched by it goes.
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                val delta = count - before
                val joins = count > 0 && start < s.length && !s[start].isWhitespace()
                pills = pills.mapNotNull { p ->
                    when {
                        p.end < start || (p.end == start && !joins) -> p
                        p.start >= start + before && !(p.start == start && before == 0 && joins) -> Pill(p.start + delta, p.end + delta, p.wide)
                        else -> null
                    }
                }
            }
        })
    }

    fun show(tokens: List<Token>) {
        pills = tokens.filter { it.end <= length() }.map { Pill(it.start, it.end, it.kind !in DATES) }
        invalidate()
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onCaret?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        val layout = layout
        if (layout != null && pills.isNotEmpty()) {
            canvas.save()
            canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
            val n = length()
            for (p in pills) {
                if (p.end > n) continue
                val pad = density * if (p.wide) 4f else 1.33f
                for (row in layout.getLineForOffset(p.start)..layout.getLineForOffset(p.end)) {
                    val from = maxOf(p.start, layout.getLineStart(row))
                    val to = minOf(p.end, layout.getLineVisibleEnd(row))
                    if (to <= from) continue
                    val left = layout.getPrimaryHorizontal(from)
                    val right = if (to == layout.getLineVisibleEnd(row) && row < layout.lineCount - 1) layout.getLineRight(row) else layout.getPrimaryHorizontal(to)
                    canvas.drawRoundRect(left - pad, layout.getLineTop(row) - 2 * density, right + pad, layout.getLineBottom(row) + 2 * density, 4 * density, 4 * density, paint)
                }
            }
            canvas.restore()
        }
        super.onDraw(canvas)
    }

    private companion object {
        val DATES = setOf("due", "deadline", "start", "recurrence", "reminder", "evening", "daypart", "someday", "sector")
    }
}

/**
 * Quick add over the home screen, after Todoist's pane: the task name, a description, a row of
 * chips and send. The line is read as it is typed by OpenTodo's own quick-add parser, run on the
 * phone ([LocalParser]; the server's copy of it is the fallback), so dates, `#project`, `@label`,
 * `p1`, `deadline …` and `remind me …` mean what they mean in OpenTodo (plus `tom` and `tod` for
 * tomorrow and today, see [QuickText.shorthand]) and are read without a network; what it
 * recognised is tiled in the line and shown on the chips. The chips' menus write
 * into the line rather than keep a state of their own, as OpenTodo's phone sheet does, so the line
 * always says what will be saved. A line that names no date is due today, since the widget shows
 * Today. The pane stays open after a task is added, ready for the next.
 */
class AddActivity : SheetActivity() {
    private class Item(val icon: Int, val tint: Int, val text: String, val inset: Float = 0f, val pick: () -> Unit)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var key = UUID.randomUUID().toString()

    private lateinit var root: FrameLayout
    private lateinit var sheet: View
    private lateinit var line: QuickLine
    private lateinit var description: EditText
    private lateinit var chips: LinearLayout
    private lateinit var send: View
    private lateinit var status: TextView
    private lateinit var font: Typeface

    private var projects: Map<String, Named> = emptyMap()
    private var labels: List<Named> = emptyList()

    /** The newest reading; it belongs to the line it was made from, which may no longer be the line. */
    private var parsed: Parsed? = null
    /** "No date" was picked: the line names no date and none is to be assumed. */
    private var noDate = false
    private var sending = false
    private var asked = 0
    /** When the last readings were asked for: the server allows 60 a minute. */
    private val sent = ArrayDeque<Long>()
    private var holdUntil = 0L
    private var menu: List<View> = emptyList()
    private var suggestions: View? = null
    private val read = Runnable { readNow() }
    /** The parser on the phone; null when this phone cannot run it, and the server reads the line instead. */
    private var parser: LocalParser? = null
    /** What the parser is told besides the line and the moment: the languages, projects, labels and date habits. */
    private val setting = JSONObject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened from the shortcut before the app is connected: there is nowhere to add a task to yet.
        if (!Prefs(this).configured) {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
            finish()
            return
        }
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet(R.layout.activity_add)
        root = findViewById(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        line = findViewById(R.id.line)
        description = findViewById(R.id.description)
        chips = findViewById(R.id.chips)
        send = findViewById(R.id.send)
        status = findViewById(R.id.status)
        font = resources.getFont(R.font.jetbrains_mono)
        Store.snapshot(this)?.let { s ->
            projects = s.projects.filterValues { !it.archived }
            labels = s.labels.values.sortedBy { it.name.lowercase() }
        }

        // The account's own date preferences are not in the API this app uses: the phone's stand in for them.
        setting.put("languages", JSONArray((0 until resources.configuration.locales.size()).map { resources.configuration.locales[it].toLanguageTag() } + "en"))
        setting.put("projects", JSONArray(projects.values.map { JSONObject().put("id", it.id).put("name", it.name) }))
        setting.put("labels", JSONArray(labels.map { JSONObject().put("id", it.id).put("name", it.name) }))
        setting.put("dayMonthOrder", DateFormat.getDateFormatOrder(this).let { order -> if (order.indexOf('d') < order.indexOf('M')) "DM" else "MD" })
        setting.put("weekStart", Calendar.getInstance().firstDayOfWeek - 1)
        parser = try {
            LocalParser(this)
        } catch (e: Exception) {
            Log.w("OpenTodoWidget", "no web view for the quick-add parser; the server reads the line", e)
            null
        }

        root.setOnClickListener { leave() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        }

        // One line of text that wraps, with Send on the keyboard rather than a new line.
        line.setHorizontallyScrolling(false)
        line.maxLines = 5
        line.requestFocus()
        line.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_SEND || enter) { submit(); true } else false
        }
        line.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) = changed()
        })
        line.onCaret = { suggest() }
        send.setOnClickListener { submit() }
        findViewById<View>(R.id.plus).setOnClickListener { plusMenu() }
        drawChips()
        updateSend()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        parser?.close()
        io.shutdown()
        super.onDestroy()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

    /** The reading of the line as it stands, if there is one. */
    private fun current(): Parsed? = parsed?.takeIf { it.line == line.text.toString() }

    /** Back, or a tap outside: closes what is open on top first, and asks before throwing typed text away. */
    private fun leave() {
        when {
            menu.isNotEmpty() -> closeMenu()
            suggestions != null -> hideSuggestions()
            sending -> {}
            line.text.isNotBlank() || description.text.isNotBlank() -> confirmDiscard()
            else -> finish()
        }
    }

    // ---- Reading the line -------------------------------------------------------------------

    private fun changed() {
        status.visibility = View.GONE
        updateSend()
        suggest()
        main.removeCallbacks(read)
        val text = line.text.toString()
        if (text.isBlank()) {
            parsed = null
            line.show(emptyList())
            drawChips()
            return
        }
        if (parsed?.line == text) return
        if (parser != null) {
            val n = ++asked
            readLocal(text) { p ->
                when {
                    // The parser did not run: the server reads the line from here on.
                    p == null -> if (parser != null) {
                        Log.w("OpenTodoWidget", "quick-add parser on the phone gave no answer; the server reads the line")
                        parser?.close()
                        parser = null
                        changed()
                    }
                    n == asked && !isFinishing && line.text.toString() == text -> show(p)
                }
            }
            return
        }
        // By the server: a moment after the last key, and never more often than its limit allows.
        val now = SystemClock.elapsedRealtime()
        while (sent.isNotEmpty() && now - sent.first() > 60_000) sent.removeFirst()
        var wait = 300L
        if (sent.size >= 45) wait = maxOf(wait, sent.first() + 60_000 - now)
        main.postDelayed(read, maxOf(wait, holdUntil - now))
    }

    /** Has the parser on the phone read [text]; [done] gets null if it could not. */
    private fun readLocal(text: String, done: (Parsed?) -> Unit) {
        val p = parser ?: return done(null)
        val (sent, swapped) = QuickText.shorthand(text)
        p.read(sent, setting.put("today", LocalDate.now().toString()).put("now", clock())) { answer ->
            done(answer?.let { QuickText.parsed(text, swapped, it) })
        }
    }

    private fun show(p: Parsed) {
        parsed = p
        if (p.fields.optJSONObject("due") != null) noDate = false
        line.show(p.tokens)
        drawChips()
    }

    private fun readNow() {
        val text = line.text.toString()
        val api = Prefs(this).api() ?: return
        val n = ++asked
        sent.addLast(SystemClock.elapsedRealtime())
        val today = LocalDate.now().toString()
        val now = clock()
        io.execute {
            try {
                val p = QuickText.read(api, text, today, now)
                main.post {
                    if (n == asked && !isFinishing && line.text.toString() == text) show(p)
                }
            } catch (e: ApiException) {
                // Asked too often: wait, then read what is there by then. Anything else: the line is read again when it is sent.
                if (e.status == 429) main.post {
                    holdUntil = SystemClock.elapsedRealtime() + 15_000
                    changed()
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun clock(): String = LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }

    // ---- The chips --------------------------------------------------------------------------

    private fun drawChips() {
        chips.removeAllViews()
        val f = parsed?.fields
        val today = LocalDate.now()
        val due = f?.optJSONObject("due")
        val date = due?.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val elsewhere = f != null && listOf("start", "deadline").any { f.has(it) && !f.isNull(it) }
        when {
            date != null -> {
                val time = due.str("time")?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
                val tone = QuickText.dueTone(date, today)
                chip(R.drawable.ic_cal, tone, QuickText.dueLabel(date, time, today, DateFormat.is24HourFormat(this)), tone) { dateMenu() }
            }
            noDate || elsewhere -> chip(R.drawable.ic_cal, R.color.text, "No date", R.color.text) { dateMenu() }
            else -> chip(R.drawable.ic_cal, R.color.green, getString(R.string.today), R.color.green) { dateMenu() }
        }

        val names = f?.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("name") } }.orEmpty()
        chip(R.drawable.ic_tag, R.color.text, when (names.size) { 0 -> "Labels"; 1 -> names[0]; else -> "${names.size} labels" }, R.color.text) { start("@") }

        chip(R.drawable.ic_alarm, R.color.text, QuickText.reminderLabel(f?.optJSONArray("reminders")) ?: "Reminders", R.color.text, 2.5f) { reminderMenu() }

        val priority = f?.optInt("priority", 4) ?: 4
        if (priority in 1..3) chip(R.drawable.ic_flag, Palette.priority(priority), "P$priority", Palette.priority(priority)) { priorityMenu() }

        val project = f?.str("project_id")?.let { projects[it] }
        val pick = {
            // A second #name would stay in the title: the one the line has makes way first.
            current()?.token("project")?.let { write("project", null) }
            start("#")
        }
        if (project != null) chip(R.drawable.ic_hash, Palette.nearest(project.color), project.name, R.color.text, 4.5f, pick)
        else chip(R.drawable.ic_inbox, R.color.muted, getString(R.string.inbox), R.color.text, 2.5f, pick)
    }

    private fun icon(icon: Int, tint: Int, inset: Float): ImageView = ImageView(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(getColor(tint))
        dp(inset).let { setPadding(it, it, it, it) }
    }

    private fun words(text: String, color: Int, sp: Float): TextView = TextView(this).apply {
        this.text = text
        setTextColor(getColor(color))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = font
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun chip(icon: Int, tint: Int, text: String, color: Int, inset: Float = 0f, tap: () -> Unit) {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.chip_bg)
            setPadding(dp(8f), 0, dp(8f), 0)
            setOnClickListener { tap() }
        }
        v.addView(icon(icon, tint, inset), LinearLayout.LayoutParams(dp(24f), dp(24f)))
        v.addView(words(text, color, 14f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) })
        chips.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { if (chips.childCount > 0) marginStart = dp(8f) })
    }

    private fun updateSend() {
        send.alpha = if (line.text.isBlank() || sending) 0.45f else 1f
    }

    // ---- Writing into the line --------------------------------------------------------------

    /** Makes the line say [words] for the field [kind] sets, or stop setting it. */
    private fun write(kind: String, words: String?) {
        closeMenu()
        val tokens = current()?.tokens(kind).orEmpty()
        val text = line.text
        // A date and a time that stand apart are both the due date: the later stretches go, the first is rewritten.
        for (t in tokens.drop(1).sortedByDescending { it.start }) QuickText.edit(text, t, null).let { (a, b, w) -> text.replace(a, b, w) }
        val (from, to, with) = QuickText.edit(text, tokens.firstOrNull(), words)
        text.replace(from, to, with)
        line.setSelection(line.length())
    }

    /** Starts a token at the end of the line (`#`, `@`, `deadline `), for its name to be typed or picked. */
    private fun start(sign: String) {
        closeMenu()
        val n = line.length()
        line.text.insert(n, (if (n > 0 && !line.text[n - 1].isWhitespace()) " " else "") + sign)
        line.setSelection(line.length())
        line.requestFocus()
        suggest()
    }

    // ---- Menus ------------------------------------------------------------------------------

    private fun list(items: List<Item>, header: String?, raised: Boolean): View {
        val ripple = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header?.let {
            val h = words(it, R.color.subtext1, 16f).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(17.5f), 0, dp(16f), 0)
            }
            rows.addView(h, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)))
        }
        for (item in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(if (raised) 12f else 16f), 0, dp(16f), 0)
                setBackgroundResource(ripple)
                setOnClickListener { item.pick() }
            }
            row.addView(icon(item.icon, item.tint, item.inset), LinearLayout.LayoutParams(dp(24f), dp(24f)))
            row.addView(words(item.text, R.color.text, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(if (raised) 13f else 16.8f) })
            rows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)))
        }
        return ScrollView(this).apply {
            setBackgroundResource(if (raised) R.drawable.popup_raised_bg else R.drawable.popup_bg)
            clipToOutline = true
            elevation = dp(8f).toFloat()
            isVerticalScrollBarEnabled = false
            isClickable = true
            addView(rows)
        }
    }

    /** Opens [view] over everything; a tap beside it closes it. */
    private fun open(view: View, params: FrameLayout.LayoutParams) {
        closeMenu()
        hideSuggestions()
        val catcher = View(this).apply { setOnClickListener { closeMenu() } }
        root.addView(catcher, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(view, params)
        menu = listOf(catcher, view)
    }

    private fun closeMenu() {
        menu.forEach { root.removeView(it) }
        menu = emptyList()
    }

    /** Where a menu of the chips sits: from the keyboard up, to the right of the pane's first chip. */
    private fun beside() = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { leftMargin = dp(75.4f) }

    /** How far the bottom of the screen's free part is below [y], a height inside the pane. */
    private fun above(y: Int): Int = root.height - root.paddingBottom - (sheet.top + y)

    private fun dateMenu() {
        val today = LocalDate.now()
        fun day(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        open(
            list(
                listOf(
                    Item(R.drawable.ic_cal, R.color.green, "Today · ${day(today)}") { write("due", "today") },
                    Item(R.drawable.ic_cal, R.color.peach, "Tomorrow · ${day(today.plusDays(1))}") { write("due", "tomorrow") },
                    Item(R.drawable.ic_cal, R.color.mauve, "Next week") { write("due", "next week") },
                    Item(R.drawable.ic_none, R.color.muted, "No date") {
                        noDate = true
                        write("due", null)
                        drawChips()
                    },
                    Item(R.drawable.ic_cal, R.color.text, "Pick a date…") {
                        closeMenu()
                        DatePickerDialog(this, { _, y, m, d ->
                            val picked = LocalDate.of(y, m + 1, d)
                            write("due", DateTimeFormatter.ofPattern(if (picked.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH).format(picked))
                        }, today.year, today.monthValue - 1, today.dayOfMonth).show()
                    },
                ),
                null, false,
            ),
            beside(),
        )
    }

    private fun reminderMenu() {
        fun item(text: String, words: String?) = Item(R.drawable.ic_alarm, if (words == null) R.color.muted else R.color.text, text, 2.5f) { write("reminder", words) }
        open(
            list(
                listOf(
                    item("At time of task", "remind me at due time"),
                    item("10 minutes before", "remind me 10 min before"),
                    item("30 minutes before", "remind me 30 min before"),
                    item("1 hour before", "remind me 1 hour before"),
                    item("No reminder", null),
                ),
                null, false,
            ),
            beside(),
        )
    }

    private fun priorityMenu() {
        open(
            list(
                (1..4).map { p ->
                    Item(if (p == 4) R.drawable.ic_flag_outline else R.drawable.ic_flag, Palette.priority(p), "Priority $p") { write("priority", if (p == 4) null else "p$p") }
                },
                null, false,
            ),
            beside(),
        )
    }

    private fun plusMenu() {
        val row = findViewById<View>(R.id.row)
        open(
            list(
                listOf(
                    Item(R.drawable.ic_hourglass, R.color.subtext1, "Deadline") { start("deadline ") },
                    Item(R.drawable.ic_flag_outline, R.color.subtext1, "Priority") { priorityMenu() },
                ),
                null, true,
            ),
            FrameLayout.LayoutParams(dp(280f), WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(24f)
                bottomMargin = above(row.top + dp(4f)) + dp(26.3f)
            },
        )
    }

    // ---- #project and @label as they are typed ------------------------------------------------

    private fun hideSuggestions() {
        suggestions?.let { root.removeView(it) }
        suggestions = null
    }

    /** Lists the projects or labels that fit the `#…` or `@…` the caret is in, over the line. */
    private fun suggest() {
        hideSuggestions()
        if (menu.isNotEmpty() || !line.isLaidOut) return
        val text = line.text
        val caret = line.selectionEnd
        if (caret < 0 || line.selectionStart != caret) return
        var from = caret
        while (from > 0 && !text[from - 1].isWhitespace()) from--
        val sign = text.getOrNull(from)?.takeIf { from < caret } ?: return
        if (sign != '#' && sign != '@') return
        val typed = QuickText.norm(text.substring(from + 1, caret))
        fun fits(name: String) = QuickText.norm(name).let { if (typed.isEmpty()) 0 else if (it.startsWith(typed)) 0 else if (it.contains(typed)) 1 else 2 }
        fun put(words: String) {
            text.replace(from, caret, words)
            line.setSelection(minOf(from + words.length, line.length()))
        }
        val items = ArrayList<Item>()
        if (sign == '#') {
            if ("inbox".startsWith(typed)) items.add(Item(R.drawable.ic_inbox, R.color.muted, getString(R.string.inbox), 2.5f) {
                // The Inbox is where a task goes without a #name.
                val (a, b, w) = QuickText.edit(text, Token("project", from, caret), null)
                text.replace(a, b, w)
            })
            projects.values.filter { fits(it.name) < 2 }.sortedWith(compareBy({ fits(it.name) }, { it.name.lowercase() })).forEach { p ->
                items.add(Item(R.drawable.ic_hash, Palette.nearest(p.color), p.name, 4.5f) { put("#" + p.name.filterNot { it.isWhitespace() } + " ") })
            }
        } else {
            labels.filter { fits(it.name) < 2 }.sortedBy { fits(it.name) }.forEach { l ->
                items.add(Item(R.drawable.ic_tag, Palette.nearest(l.color), l.name) { put("@" + l.name.filterNot { it.isWhitespace() } + " ") })
            }
        }
        if (items.isEmpty()) return
        val view = list(items, if (sign == '#') "My Projects" else "Labels", false)
        val height = minOf(dp(48f) * (items.size + 1), dp(201f))
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, height, Gravity.BOTTOM).apply {
            leftMargin = dp(75.4f)
            bottomMargin = above(line.top + line.totalPaddingTop)
        })
        suggestions = view
    }

    // ---- Leaving with text typed ------------------------------------------------------------

    private fun confirmDiscard() {
        closeMenu()
        hideSuggestions()
        val dim = FrameLayout(this).apply {
            setBackgroundColor(0x73000000)
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_bg)
            setPadding(dp(24.8f), dp(26f), dp(23f), dp(15f))
            isClickable = true
        }
        card.addView(words(getString(R.string.discard_title), R.color.text, 20f))
        card.addView(
            words(getString(R.string.discard_body), R.color.text, 16f).apply {
                maxLines = 4
                setLineSpacing(-dp(3f).toFloat(), 1f)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) },
        )
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        fun button(label: Int, tap: () -> Unit) = words(getString(label), R.color.mauve, 15f).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            setOnClickListener { tap() }
        }
        buttons.addView(button(R.string.discard_cancel) { closeMenu() })
        buttons.addView(button(R.string.discard_confirm) { finish() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
        card.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(23f) })
        dim.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply {
            marginStart = dp(36.2f)
            marginEnd = dp(36.5f)
        })
        root.addView(dim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        menu = listOf(dim)
    }

    // ---- Sending ----------------------------------------------------------------------------

    private fun submit() {
        val text = line.text.toString()
        val api = Prefs(this).api()
        if (text.isBlank() || api == null || sending) return
        closeMenu()
        hideSuggestions()
        main.removeCallbacks(read)
        sending = true
        updateSend()
        status.visibility = View.GONE
        val known = current()
        if (known == null && parser != null) readLocal(text) { send(api, text, it) } else send(api, text, known)
    }

    private fun send(api: Api, text: String, known: Parsed?) {
        val notes = description.text.toString().trim()
        val today = LocalDate.now().toString()
        val now = clock()
        val undated = noDate
        io.execute {
            var warning: String? = null
            val error = try {
                warning = create(api, text, known, notes, today, now, undated)
                null
            } catch (e: ApiException) {
                e.message ?: "HTTP ${e.status}"
            } catch (e: IOException) {
                "Can't reach the server. Nothing was added."
            }
            runOnUiThread {
                sending = false
                if (error == null) {
                    // Ready for the next task, as the reference's pane is.
                    key = UUID.randomUUID().toString()
                    parsed = null
                    noDate = false
                    line.setText("")
                    description.setText("")
                    line.requestFocus()
                    Toast.makeText(this, warning ?: getString(R.string.task_added), if (warning == null) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                    Sync.runAsync(this)
                    SyncJob.soon(this)
                } else {
                    status.text = error
                    status.visibility = View.VISIBLE
                }
                updateSend()
            }
        }
    }

    /** Adds the task the line describes; returns what could not be saved with it, if anything. */
    private fun create(api: Api, text: String, known: Parsed?, notes: String, today: String, now: String, undated: Boolean): String? {
        val p = known ?: try {
            QuickText.read(api, text, today, now)
        } catch (e: ApiException) {
            // A server without the parser, or a line it refuses: the line is the title. A token problem is reported.
            if (e.status == 401 || e.status == 403) throw e
            Parsed(text, text.trim(), JSONObject(), emptyList())
        }
        val fields = p.fields
        val body = JSONObject().put("title", p.title.ifBlank { text.trim() })
        for (k in listOf("due", "deadline", "start", "evening", "day_part", "energy", "sector", "project_id", "priority", "estimate_minutes", "recurrence")) {
            if (fields.has(k) && !fields.isNull(k)) body.put(k, fields.get(k))
        }
        if (notes.isNotEmpty()) body.put("description", notes)
        fields.optJSONArray("labels")?.let { labels ->
            val ids = JSONArray()
            for (i in 0 until labels.length()) {
                val l = labels.optJSONObject(i) ?: continue
                // A label the line names that does not exist yet is created first, as the app does.
                val id = l.str("id") ?: l.str("name")?.let { api.post("/labels", JSONObject().put("name", it), "$key-label-$i").str("id") }
                if (id != null) ids.put(id)
            }
            if (ids.length() > 0) body.put("labels", ids)
        }
        if (!undated && !body.has("due") && !body.has("start") && !body.has("deadline")) body.put("due", JSONObject().put("date", today))

        // Reminders the line asks for are saved after the task; without any, the account's default one applies.
        val reminders = fields.optJSONArray("reminders")?.takeIf { it.length() > 0 }
        val task = api.post("/tasks?default_reminder=${reminders == null}", body, key)
        val id = task.str("id") ?: task.optJSONObject("task")?.str("id")
        val links = fields.optJSONArray("links")
        var missed = 0
        if (id != null) {
            for (i in 0 until (reminders?.length() ?: 0)) {
                val r = reminders!!.optJSONObject(i) ?: continue
                val b = JSONObject().put("task_id", id)
                if (r.optString("kind") == "relative") {
                    b.put("kind", "relative").put("offset_minutes", r.optInt("offset_minutes"))
                } else {
                    val at = runCatching {
                        LocalDate.parse(r.optString("date")).atTime(r.str("time")?.let { LocalTime.parse(it) } ?: LocalTime.of(9, 0)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }.getOrNull()
                    if (at == null) { missed++; continue }
                    b.put("kind", "absolute").put("fire_at", at)
                }
                try { api.post("/reminders", b, "$key-reminder-$i") } catch (e: IOException) { missed++ }
            }
            for (i in 0 until (links?.length() ?: 0)) {
                val url = links!!.optString(i).takeIf { it.isNotEmpty() } ?: continue
                try { api.post("/tasks/$id/attachments", JSONObject().put("url", url), "$key-link-$i") } catch (e: IOException) { missed++ }
            }
        } else if (reminders != null || (links?.length() ?: 0) > 0) {
            missed = (reminders?.length() ?: 0) + (links?.length() ?: 0)
        }
        return if (missed > 0) "Task added, but $missed of its reminders or links could not be saved." else null
    }
}
