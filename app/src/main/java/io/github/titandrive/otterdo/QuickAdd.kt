package io.github.titandrive.otterdo

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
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
        /** [at] turns a position the parser gives into one in [line], when the parser was sent the line changed. */
        fun from(line: String, o: JSONObject, at: (Int) -> Int = { it }): Parsed {
            val tokens = ArrayList<Token>()
            val chips = o.optJSONArray("chips") ?: JSONArray()
            for (i in 0 until chips.length()) {
                val c = chips.optJSONObject(i) ?: continue
                val start = c.optInt("start", -1).let { if (it < 0) it else at(it) }
                val end = c.optInt("end", -1).let { if (it < 0) it else at(it) }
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

    /** A day in words the parser reads as that day; the year where another could be meant. */
    fun dayWords(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> DateTimeFormatter.ofPattern(if (date.year == today.year && date > today) "d MMM" else "d MMM yyyy", Locale.ENGLISH).format(date)
    }

    /** [day] and [time] as the line says them, null for neither. */
    fun dueWords(day: String?, time: LocalTime?, clock24: Boolean): String? =
        listOfNotNull(day, time?.let { DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a", Locale.ENGLISH).format(it) }).joinToString(" ").ifEmpty { null }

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

    /**
     * A line as the parser is sent it: [text] is the typed line with the shorthands at [swapped]
     * swapped and a character put in at each of [colons] (positions in the typed line): a colon
     * before the minutes, or the m of am and pm after a lone a or p.
     */
    class Sent(val text: String, val swapped: List<Int>, val colons: List<Int>) {
        /** Where a position in [text] is in the line as typed: each colon before it is one character too many. */
        fun typed(p: Int): Int = p - colons.indices.count { colons[it] + it < p }
    }

    private val TIME = Regex("(?<!\\S)(\\d{3,4})(?:( ?[aApP][mM])(?![\\p{L}\\p{N}])|(?=[\\s.,;!?)]|$))")
    /** An hour, with or without minutes, and a lone a or p: `9p`, `9:30a`, `930p`. */
    private val HALF = Regex("(?<!\\S)(\\d{1,2}(?::\\d{2})?|\\d{3,4})([aApP])(?![\\p{L}\\p{N}])")
    private val MONTHS = setOf(
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
    )
    private val DAY = Regex("\\d{1,2}(st|nd|rd|th)?")

    /**
     * Where a time typed without its colon has its minutes: `2130`, `0930`, `930pm`, `1130 am`. The
     * parser reads a time only with the colon, so one is put in before the line is sent.
     *
     * With am or pm, three or four digits that make an hour of 1 to 12 and minutes. Without, only
     * four digits that make a time of day, standing alone, since a bare number is as often a count;
     * and not a year: [year] and the one after it, or a later one that follows a date ("dec 25
     * 2030"), which the parser reads as that date's year. Inside double quotes nothing is a time.
     *
     * Also where am or pm is typed as a lone a or p on an hour of 1 to 12 (`9p`, `9:30a`, `930p`):
     * the place after the letter, where the m goes.
     */
    fun times(line: String, year: Int): List<Int> {
        val quoted = BooleanArray(line.length)
        var q = false
        for (i in line.indices) {
            if (line[i] == '"') q = !q
            quoted[i] = q
        }
        val at = ArrayList<Int>()
        for (m in TIME.findAll(line)) {
            val digits = m.groupValues[1]
            val start = m.range.first
            if (quoted[start] || digits.takeLast(2).toInt() > 59) continue
            val hours = digits.dropLast(2).toInt()
            val time = if (m.groupValues[2].isNotEmpty()) hours in 1..12 else digits.length == 4 && hours <= 23 && !isYear(line, start, digits.toInt(), year)
            if (time) at.add(start + digits.length - 2)
        }
        for (m in HALF.findAll(line)) {
            val digits = m.groupValues[1]
            val start = m.range.first
            if (quoted[start]) continue
            val bare = ':' !in digits && digits.length > 2
            val hours = if (bare) digits.dropLast(2).toInt() else digits.substringBefore(':').toInt()
            val minutes = if (bare) digits.takeLast(2).toInt() else digits.substringAfter(':', "0").toInt()
            if (hours !in 1..12 || minutes > 59) continue
            if (bare) at.add(start + digits.length - 2)
            at.add(m.range.last + 1)
        }
        return at.sorted()
    }

    /** What goes in at [c], one of [times]: the m after a lone a or p, in its case, else the colon. */
    private fun put(line: String, c: Int): Char = when (line.getOrNull(c - 1)) {
        'a', 'p' -> 'm'
        'A', 'P' -> 'M'
        else -> ':'
    }

    private fun isYear(line: String, start: Int, n: Int, year: Int): Boolean {
        if (n == year || n == year + 1) return true
        if (n < year || n > 2059) return false
        val before = line.substring(0, start).trimEnd().substringAfterLast(' ').lowercase().trimEnd(',', '.')
        return before in MONTHS || DAY.matches(before)
    }

    /** [line] as the parser is sent it: shorthands swapped, and times typed without a colon given one. */
    fun sent(line: String, year: Int = LocalDate.now().year): Sent {
        val (text, swapped) = shorthand(line)
        val colons = times(text, year)
        val out = StringBuilder(text)
        for (c in colons.asReversed()) out.insert(c, put(text, c))
        return Sent(out.toString(), swapped, colons)
    }

    /** The title for a line that was sent with colons put in: a time the parser left in [title] reads as typed again. */
    fun uncolon(title: String, line: String, colons: List<Int>, tokens: List<Token>): String {
        var t = title
        var from = 0
        for (c in colons) {
            if (tokens.any { c >= it.start && c < it.end } || tokens.any { c == it.end }) continue
            val put = put(line, c)
            if (put != ':') {
                // "9p" was sent as "9pm": the digit and the letter find it, from where the last fix ended or just before.
                val typed = line.substring(maxOf(0, c - 2), c)
                val found = t.indexOf(typed + put, maxOf(0, from - 1))
                if (found < 0) continue
                t = t.replaceRange(found, found + typed.length + 1, typed)
                from = found + typed.length
                continue
            }
            var start = c
            while (start > 0 && line[start - 1].isDigit()) start--
            val typed = line.substring(start, c + 2)
            val was = line.substring(start, c) + ":" + line.substring(c, c + 2)
            val found = t.indexOf(was, from)
            if (found < 0) continue
            t = t.replaceRange(found, found + was.length, typed)
            from = found + typed.length
        }
        return t
    }

    /** A parser's [answer] about [line], which it was sent as [sent]: positions and title are those of the line as typed. */
    fun parsed(line: String, sent: Sent, answer: JSONObject): Parsed {
        val p = Parsed.from(line, answer, sent::typed)
        if (sent.swapped.isEmpty() && sent.colons.isEmpty()) return p
        return Parsed(line, uncolon(unswap(p.title, line, sent.swapped, p.tokens), line, sent.colons, p.tokens), p.fields, p.tokens)
    }

    /** A letter nobody types, for words that are not to be read. */
    private const val BLANK = '\u01bf'

    /** [line] with the [plain] stretches made into words that mean nothing, each character for one, so positions hold. */
    fun mask(line: String, plain: List<IntRange>): String {
        val out = StringBuilder(line)
        for (r in plain) for (i in r) if (i in out.indices && !out[i].isWhitespace()) out[i] = BLANK
        return out.toString()
    }

    /** What was read in [line] while its [plain] stretches were masked: about the line as typed, their words back in the title. */
    fun unmask(p: Parsed, line: String, plain: List<IntRange>): Parsed {
        if (plain.isEmpty()) return p
        val words = plain.sortedBy { it.first }.flatMap { r -> r.filter { it in line.indices && !line[it].isWhitespace() } }.map { line[it] }.iterator()
        val title = p.title.map { if (it == BLANK && words.hasNext()) words.next() else it }.joinToString("")
        return Parsed(line, title, p.fields, p.tokens)
    }

    /** Has the server read [line], with this app's shorthands: the way when the parser on the phone cannot run. */
    fun read(api: Api, line: String, today: String, now: String): Parsed {
        val sent = sent(line)
        return parsed(line, sent, api.post("/quick-add/parse", JSONObject().put("line", sent.text).put("today", today).put("now", now)))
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
                    Log.i("Otterdo", "quick-add parser on the phone: " + if (it == "true") "ready" else "not working ($it)")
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

    companion object {
        /** What [read] is told besides the line and the moment. The account's own date preferences are not in the API this app uses: the phone's stand in for them. */
        fun setting(context: Context, projects: Collection<Named>, labels: Collection<Named>): JSONObject {
            val locales = context.resources.configuration.locales
            fun names(of: Collection<Named>) = JSONArray(of.map { JSONObject().put("id", it.id).put("name", it.name) })
            return JSONObject()
                .put("languages", JSONArray((0 until locales.size()).map { locales[it].toLanguageTag() } + "en"))
                .put("projects", names(projects))
                .put("labels", names(labels))
                .put("dayMonthOrder", DateFormat.getDateFormatOrder(context).let { order -> if (order.indexOf('d') < order.indexOf('M')) "DM" else "MD" })
                .put("weekStart", Prefs(context).weekStart % 7)
        }
    }
}

/**
 * The task name field. What the parser recognised is drawn on a rounded tile behind its words, as
 * the reference does: a date's tile hugs the words, the others stand a little wider.
 */
class QuickLine(context: Context, attrs: AttributeSet? = null) : EditText(context, attrs) {
    private class Pill(val start: Int, val end: Int, val wide: Boolean)

    private var pills: List<Pill> = emptyList()
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.surface0) }

    /** Told whenever the caret moves. */
    var onCaret: (() -> Unit)? = null
    /** Told when Backspace made a recognised word plain: the text is what it was, its reading is not. */
    var onPlain: (() -> Unit)? = null

    /** Marks words that are not to be read; it moves with them and counts only while they are whole. */
    private class Plain(val words: String)

    /** The words from [start] to [end] are only words. */
    fun keep(start: Int, end: Int) = text.setSpan(Plain(text.substring(start, end)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    /** The stretches that are only words. */
    fun plain(): List<IntRange> = text.getSpans(0, text.length, Plain::class.java).mapNotNull { p ->
        val a = text.getSpanStart(p)
        val b = text.getSpanEnd(p)
        val whole = b > a && text.substring(a, b) == p.words && text.getOrNull(a - 1)?.isLetterOrDigit() != true && text.getOrNull(b)?.isLetterOrDigit() != true
        if (whole) a until b else null
    }

    init {
        addTextChangedListener(object : TextWatcher {
            private var before = ""
            /** The tile the caret stood right behind before the change. */
            private var behind: Pill? = null
            private var restoring = false

            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                if (restoring) return
                before = s.toString()
                behind = pills.firstOrNull { it.end == selectionEnd && selectionStart == selectionEnd }
            }

            // Backspace right behind a recognised word takes back what was made of it, not its last letter. However
            // a keyboard deletes (a key, or its word written again shorter), the text is one character less there.
            override fun afterTextChanged(s: Editable) {
                if (restoring) return
                val p = behind ?: return
                behind = null
                if (p.end > before.length || s.length != before.length - 1 || !s.contentEquals(before.removeRange(p.end - 1, p.end))) return
                val words = before.substring(p.start, p.end)
                restoring = true
                try {
                    s.replace(p.start, p.end - 1, SpannableString(words).apply { setSpan(Plain(words), 0, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) })
                    setSelection(p.end)
                } finally {
                    restoring = false
                }
                pills = pills.filter { it.end <= p.start || it.start >= p.end }
                invalidate()
                // The keyboard believes the letter is gone.
                context.getSystemService(InputMethodManager::class.java)?.restartInput(this@QuickLine)
                onPlain?.invoke()
            }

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

/** A card that is swiped away, down or to either side: it follows the finger, and [away] runs once it is off. Its own taps, and those of what is in it, stay taps. */
@SuppressLint("ViewConstructor")
private class SwipeCard(context: Context, private val away: () -> Unit) : LinearLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flick = 600 * resources.displayMetrics.density
    private var fromX = 0f
    private var fromY = 0f
    private var sideways = false
    private var dragging = false
    private var gone = false
    private var speed: VelocityTracker? = null

    /** Screen coordinates: the card moves under the finger. */
    private fun track(e: MotionEvent) {
        val at = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            speed?.recycle()
            speed = VelocityTracker.obtain()
            fromX = e.rawX
            fromY = e.rawY
            dragging = false
        }
        speed?.addMovement(at)
        at.recycle()
        if (e.actionMasked != MotionEvent.ACTION_MOVE || dragging || gone) return
        val x = abs(e.rawX - fromX)
        val y = e.rawY - fromY
        if (x > slop || y > slop) {
            dragging = true
            sideways = x > y
            isPressed = false
            cancelLongPress()
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        track(e)
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // A touch on the card itself comes only here after its first moment.
        if (e.actionMasked != MotionEvent.ACTION_DOWN) track(e)
        if (!dragging) return super.onTouchEvent(e)
        if (gone) return true
        val moved = if (sideways) e.rawX - fromX else maxOf(0f, e.rawY - fromY)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (sideways) translationX = moved else translationY = moved
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val v = speed?.run { computeCurrentVelocity(1000); if (sideways) xVelocity else yVelocity } ?: 0f
                val far = abs(moved) > if (sideways) width * 0.25f else height * 0.5f
                if (e.actionMasked == MotionEvent.ACTION_UP && (far || (abs(v) > flick && v * moved > 0))) {
                    gone = true
                    val off = if (sideways) (if (moved > 0) width else -width) * 1.1f else height * 1.5f
                    animate().run { if (sideways) translationX(off) else translationY(off) }.alpha(0f).setDuration(140).withEndAction { away() }.start()
                } else {
                    animate().translationX(0f).translationY(0f).setDuration(160).start()
                }
                // Let go of the press the drag began with.
                val end = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.onTouchEvent(end)
                end.recycle()
                dragging = false
            }
        }
        return true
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
 * always says what will be saved. The pane stays open after a task is added, ready for the next. A task is
 * kept on the phone first ([Add], [Store.addAdd]) and sent by a refresh, so nothing waits for the server.
 */
class AddActivity : PickerActivity() {
    private class Item(val icon: Int, val tint: Int, val text: String, val inset: Float = 0f, val pick: () -> Unit)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var key = UUID.randomUUID().toString()

    private lateinit var root: FrameLayout
    private lateinit var sheet: View
    private lateinit var line: QuickLine
    private lateinit var description: EditText
    private lateinit var chips: LinearLayout
    private lateinit var scroll: View
    private lateinit var send: View
    private lateinit var status: TextView
    private lateinit var font: Typeface

    private var projects: Map<String, Named> = emptyMap()
    private var labels: List<Named> = emptyList()

    /** The newest reading; it belongs to the line it was made from, which may no longer be the line. */
    private var parsed: Parsed? = null
    /** The project a task goes to when the line names none, null for the Inbox: the one Settings says, until the Inbox is picked here. */
    private var home: String? = null
    private var sending = false
    /** The task the server refused that this pane was opened to put right. */
    private var fixing: Add? = null
    private var asked = 0
    /** When the last readings were asked for: the server allows 60 a minute. */
    private val sent = ArrayDeque<Long>()
    private var holdUntil = 0L
    private var menu: List<View> = emptyList()
    private var suggestions: View? = null
    /** The task just added, over the pane for a moment: a tap opens it. */
    private var added: View? = null
    /** That task, under [Add.ID] and its key until the server has it; and the one of those that was tapped already. */
    private var shown: Task? = null
    private var opening: String? = null

    /** What the pane held: the line, the words in it that are only words, the description and where it goes. */
    private class Typed(val line: String, val plain: List<IntRange>, val notes: String, val home: String?)
    /** What was typed for the task the card is about, for Undo; and what was typed after it when that was undone, for once it is saved again. */
    private var saved: Typed? = null
    private var aside: Typed? = null
    /** The pane is put away after a task was added, as the pin says: only the card is left, and with it this goes too. */
    private var leaving = false
    private val fade = Runnable { cardDone() }
    private val told: (String, Sync.Sent) -> Unit = { key, sent -> main.post { arrived(key, sent) } }
    private val read = Runnable { readNow() }
    /** The parser on the phone; null when this phone cannot run it, and the server reads the line instead. */
    private var parser: LocalParser? = null
    /** What the parser is told besides the line and the moment: the languages, projects, labels and date habits. */
    private lateinit var setting: JSONObject

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Folded or turned while only the card was left.
        if (savedInstanceState?.getBoolean(LEAVING) == true) return finish()
        if (twice) return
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
        scroll = findViewById(R.id.scroll)
        // How wide the row is decides how much of the project's name fits.
        scroll.addOnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ -> if (r - l != oldR - oldL) v.post { if (!isFinishing) drawChips() } }
        send = findViewById(R.id.send)
        status = findViewById(R.id.status)
        font = mono
        Store.snapshot(this)?.let { s ->
            projects = s.projects.filterValues { !it.archived }
            labels = s.labels.values.sortedBy { it.name.lowercase() }
        }
        home = defaultHome()
        Sync.onSent = told
        // The pane grows with its text and moves with the keyboard: what is above it follows.
        sheet.addOnLayoutChangeListener { _, _, top, _, _, _, before, _, _ ->
            if (top != before && !leaving) added?.let { card -> card.post { card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = above(0) + dp(8f) } } }
        }

        setting = LocalParser.setting(this, projects.values, labels)
        parser = try {
            LocalParser(this)
        } catch (e: Exception) {
            Log.w("Otterdo", "no web view for the quick-add parser; the server reads the line", e)
            null
        }

        root.setOnClickListener { leave() }
        // The pill dragged down leaves as Back does: with text typed it asks first, and the pane comes back up for the answer.
        drag(findViewById(R.id.handle), sheet, down = {
            leave()
            if (isFinishing) @Suppress("DEPRECATION") overridePendingTransition(0, 0) else sheet.animate().translationY(0f).setDuration(160).start()
        })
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
        line.onPlain = {
            parsed = null
            changed()
        }
        send.setOnClickListener { submit() }
        intent.getStringExtra(FIX)?.let { key -> Store.adds(this).firstOrNull { it.key == key && it.refused != null } }?.let { fix(it) }
        findViewById<View>(R.id.plus).setOnClickListener { plusMenu() }
        findViewById<ImageView>(R.id.pin).apply {
            setOnClickListener {
                val prefs = Prefs(this@AddActivity)
                prefs.addStays = !prefs.addStays
                drawPin()
            }
            // Held, it says what it does; that is no tap.
            setOnLongClickListener {
                held = true
                Haptics.click(this@AddActivity)
                false
            }
        }
        drawPin()
        drawChips()
        updateSend()
    }

    /** The pin in the accent while the pane stays open. A refused task is put right alone: there is no next one. */
    private fun drawPin() = findViewById<ImageView>(R.id.pin).run {
        val stays = Prefs(this@AddActivity).addStays
        imageTintList = android.content.res.ColorStateList.valueOf(getColor(if (stays) R.color.mauve else R.color.overlay1))
        contentDescription = getString(if (stays) R.string.pin_on else R.string.pin_off)
        tooltipText = contentDescription
        visibility = if (fixing == null) View.VISIBLE else View.GONE
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(LEAVING, leaving)
    }

    /** The field the caret was in when the finger went down. */
    private var typing: View? = null

    /** A long press on a chip leaves the caret in the field it was in. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) typing = currentFocus
        val taken = super.dispatchTouchEvent(e)
        if (held && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)) typing?.requestFocus()
        return taken
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    override fun onDestroy() {
        if (Sync.onSent === told) Sync.onSent = null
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
            leaving -> finish()
            menu.isNotEmpty() -> closeMenu()
            suggestions != null -> hideSuggestions()
            sending -> {}
            // A refused task left as it was stays where it is.
            fixing?.let { it.line == line.text.toString() && it.notes == description.text.toString().trim() } == true -> finish()
            line.text.isNotBlank() || description.text.isNotBlank() -> confirmDiscard()
            else -> finish()
        }
    }

    /** Opens [add], which the server refused, as it was typed, with the reason and a way to delete it. */
    private fun fix(add: Add) {
        fixing = add
        drawPin()
        home = add.parentProject?.takeIf { it in projects }
        line.setText(add.line)
        line.setSelection(line.text.length)
        description.setText(add.notes)
        status.text = getString(R.string.fix_why, add.refused)
        status.visibility = View.VISIBLE
        findViewById<View>(R.id.delete).apply {
            visibility = View.VISIBLE
            setOnClickListener {
                ask(R.string.fix_delete_title, R.string.fix_delete_body, R.string.fix_delete_confirm) {
                    Store.removeAdd(this@AddActivity, add.key)
                    TodayWidget.redrawAll(this@AddActivity)
                    finish()
                }
            }
        }
    }

    // ---- Reading the line -------------------------------------------------------------------

    private fun changed() {
        if (fixing == null) status.visibility = View.GONE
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
                        Log.w("Otterdo", "quick-add parser on the phone gave no answer; the server reads the line")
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
        val plain = line.plain()
        val masked = QuickText.mask(text, plain)
        val sent = QuickText.sent(masked)
        p.read(sent.text, setting.put("today", LocalDate.now().toString()).put("now", clock())) { answer ->
            done(answer?.let { QuickText.unmask(QuickText.parsed(masked, sent, it), text, plain) })
        }
    }

    private fun show(p: Parsed) {
        parsed = p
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
        val plain = line.plain()
        io.execute {
            try {
                val p = QuickText.unmask(QuickText.read(api, QuickText.mask(text, plain), today, now), text, plain)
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

    private fun defaultHome(): String? = Prefs(this).let { AddTo.project(it.addTo, it.addedTo, projects.keys) }

    private fun drawChips() {
        chips.removeAllViews()
        val f = parsed?.fields
        // Where it goes comes first.
        val project = (f?.str("project_id") ?: home.takeIf { f?.str("sector") == null })?.let { projects[it] }
        val pick = {
            // A second #name would stay in the title: the one the line has makes way first.
            current()?.token("project")?.let { write("project", null) }
            start("#")
        }
        val today = LocalDate.now()
        val due = f?.optJSONObject("due")
        val date = due?.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val rule = f?.str("recurrence")
        val names = f?.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("name") } }.orEmpty()
        val reminder = QuickText.reminderLabel(f?.optJSONArray("reminders"))
        val priority = f?.optInt("priority", 4) ?: 4

        // Only the project has its name on it, as long as leaves room for the rest; those are icons, in colour once the line sets them.
        val room = scroll.width - 5 * dp(46f) - dp(46f)
        if (project != null) chip(R.drawable.ic_hash, Palette.nearest(project.color), project.name, true, 4.5f, room, tap = pick)
        else chip(R.drawable.ic_inbox, R.color.muted, getString(R.string.inbox), true, 2.5f, room, tap = pick)

        val time = due?.str("time")?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val tone = if (date == null) R.color.subtext1 else QuickText.dueTone(date, today).let { if (it == R.color.text) R.color.mauve else it }
        chip(R.drawable.ic_cal, tone, if (date == null) "Date" else QuickText.dueLabel(date, time, today, DateFormat.is24HourFormat(this)), hold = { setToday() }) { dateMenu() }
        fun set(on: Boolean) = if (on) R.color.mauve else R.color.subtext1
        chip(R.drawable.ic_repeat, set(rule != null), rule?.let { Repeat.words(it) } ?: "Repeat", inset = 1.5f) { repeatMenu(rule, date ?: today) }
        chip(R.drawable.ic_tag, set(names.isNotEmpty()), if (names.isEmpty()) "Labels" else names.joinToString(), inset = 1.5f) { start("@") }
        chip(R.drawable.ic_alarm, set(reminder != null), reminder ?: "Reminders", inset = 2.5f) { reminderMenu() }
        if (priority in 1..3) chip(R.drawable.ic_flag, Palette.priority(priority), Priorities.name(this, priority, "P$priority")) { priorityMenu() }
        else chip(R.drawable.ic_flag_outline, R.color.subtext1, "Priority") { priorityMenu() }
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

    /** A chip that says [text]: on it when [worded], in at most [room], else to a screen reader alone. */
    private fun chip(icon: Int, tint: Int, text: String, worded: Boolean = false, inset: Float = 0f, room: Int = 0, hold: (() -> Unit)? = null, tap: () -> Unit) {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.chip_bg)
            contentDescription = text
            setPadding(dp(8f), 0, dp(8f), 0)
            setOnClickListener { tap() }
            if (hold != null) {
                // The app's own click instead, which its setting can turn off.
                isHapticFeedbackEnabled = false
                setOnLongClickListener {
                    held = true
                    Haptics.click(this@AddActivity)
                    hold()
                    typing?.requestFocus()
                    true
                }
            }
        }
        v.addView(icon(icon, tint, inset), LinearLayout.LayoutParams(dp(24f), dp(24f)))
        if (worded) v.addView(words(text, R.color.text, 14f).apply { maxWidth = room.coerceAtLeast(dp(48f)) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) })
        chips.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { if (chips.childCount > 0) marginStart = dp(6f) })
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

    /** A long press on the date: today. */
    private fun setToday() = setDay("today")

    private fun due() = current()?.fields?.optJSONObject("due")

    private fun dueTime(): LocalTime? = due()?.str("time")?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

    /** Makes the line say the day [words], at the time it has, if any. */
    private fun setDay(words: String) = write("due", QuickText.dueWords(words, dueTime(), DateFormat.is24HourFormat(this)))

    /** Asks for a day and a time on one card. A day that only follows from the repeat is not written out unless another is picked. */
    private fun pickWhen() {
        closeMenu()
        val today = LocalDate.now()
        val was = due()?.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        pickWhen(was ?: today, dueTime()) { day, time ->
            val p = current()
            val named = p?.tokens("due")?.any { !TitleEdit.clock(p.line.substring(it.start, it.end)) } == true
            val follows = !named && day == was && p?.fields?.str("recurrence") != null
            write("due", QuickText.dueWords(if (follows) null else QuickText.dayWords(day, today), time, DateFormat.is24HourFormat(this)))
        }
    }

    private fun pickDay(from: LocalDate, done: (LocalDate) -> Unit) {
        closeMenu()
        pickDate(from, done)
    }

    private fun dateMenu() {
        val today = LocalDate.now()
        val prefs = Prefs(this)
        fun day(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        // As in a task's own date pane: the next such day.
        fun next(d: Int) = today.with(TemporalAdjusters.next(DayOfWeek.of(d)))
        fun choice(icon: Int, tint: Int, name: String, d: LocalDate) = Item(icon, tint, "$name · ${day(d)}") { setDay(QuickText.dayWords(d, today)) }
        open(
            list(
                listOfNotNull(
                    choice(R.drawable.ic_cal, R.color.green, "Today", today),
                    choice(R.drawable.ic_cal, R.color.peach, "Tomorrow", today.plusDays(1)),
                    choice(R.drawable.ic_cal, R.color.mauve, "Next week", next(prefs.weekStart)),
                    choice(R.drawable.ic_couch, R.color.mauve, "Weekend", next(prefs.weekend)),
                    Item(R.drawable.ic_clock, R.color.text, "Choose Date/Time") { pickWhen() },
                    if (due()?.str("date") == null) null else Item(R.drawable.ic_none, R.color.muted, "No date") { write("due", null) },
                ),
                null, false,
            ),
            beside(),
        )
    }

    private fun deadlineMenu() {
        val today = LocalDate.now()
        val now = current()?.fields?.str("deadline")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        fun pick() = pickDay(now ?: today) { write("deadline", "deadline " + QuickText.dayWords(it, today)) }
        // Without one there is nothing to choose between.
        if (now == null) return pick()
        open(
            list(
                listOf(
                    Item(R.drawable.ic_hourglass, R.color.subtext1, "Pick another day…") { pick() },
                    Item(R.drawable.ic_none, R.color.muted, "No deadline") { write("deadline", null) },
                ),
                null, false,
            ),
            beside(),
        )
    }

    /** How the task repeats, [now] being what the line says; the day and time the line has stay. */
    private fun repeatMenu(now: String?, due: LocalDate) {
        val rules = listOfNotNull(now?.takeIf { it !in Repeat.CHOICES }) + Repeat.CHOICES
        open(
            list(
                rules.map { rule ->
                    val text = listOfNotNull(Repeat.words(rule), Repeat.on(rule, due)).joinToString(" · ")
                    Item(R.drawable.ic_repeat, if (rule == now) R.color.mauve else R.color.text, text, 2f) { write("recurrence", rule) }
                } + listOfNotNull(if (now == null) null else Item(R.drawable.ic_none, R.color.muted, "No repeat") { write("recurrence", null) }),
                null, false,
            ),
            beside(),
        )
    }

    private fun reminderMenu() {
        fun item(text: String, words: String?) = Item(R.drawable.ic_alarm, if (words == null) R.color.muted else R.color.text, text, 2.5f) { write("reminder", words) }
        open(
            list(
                listOfNotNull(
                    item("At time of task", "remind me at due time"),
                    item("10 minutes before", "remind me 10 min before"),
                    item("30 minutes before", "remind me 30 min before"),
                    item("1 hour before", "remind me 1 hour before"),
                    item("1 day before", "remind me 1 day before"),
                    if (current()?.tokens("reminder").isNullOrEmpty()) null else item("No reminder", null),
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
                    Item(if (p == 4) R.drawable.ic_flag_outline else R.drawable.ic_flag, Palette.priority(p), Priorities.name(this, p, if (p == 4) "No priority" else "Priority $p")) { write("priority", if (p == 4) null else "p$p") }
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
                    Item(R.drawable.ic_hourglass, R.color.subtext1, "Deadline") { deadlineMenu() },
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
                // The Inbox is where a task goes without a #name, once the default is set aside for this one.
                home = null
                val (a, b, w) = QuickText.edit(text, Token("project", from, caret), null)
                text.replace(a, b, w)
                drawChips()
            })
            ProjectOrder.sorted(this, projects.values.filter { fits(it.name) < 2 }).sortedBy { fits(it.name) }.forEach { p ->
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
            bottomMargin = above((line.parent as View).top + line.top + line.totalPaddingTop)
        })
        suggestions = view
    }

    // ---- Leaving with text typed ------------------------------------------------------------

    private fun confirmDiscard() = ask(R.string.discard_title, R.string.discard_body, R.string.discard_confirm) { finish() }

    private fun ask(title: Int, body: Int, confirm: Int, go: () -> Unit) {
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
        card.addView(words(getString(title), R.color.text, 20f))
        card.addView(
            words(getString(body), R.color.text, 16f).apply {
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
        buttons.addView(button(confirm) { go() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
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
        if (text.isBlank() || Prefs(this).api() == null || sending) return
        closeMenu()
        hideSuggestions()
        main.removeCallbacks(read)
        sending = true
        updateSend()
        status.visibility = View.GONE
        val known = current()
        if (known == null && parser != null) readLocal(text) { keep(text, it) } else keep(text, known)
    }

    /** Keeps the task on the phone, shows it at once and leaves the sending to a refresh: the pane does not wait for the server. */
    private fun keep(text: String, known: Parsed?) {
        val add = Add(
            key, text, description.text.toString().trim(), LocalDate.now().toString(), clock(), known?.title, known?.fields, System.currentTimeMillis(),
            fixing?.parent?.takeIf { !it.startsWith(Add.ID) }, home,
            until = if (fixing == null) System.currentTimeMillis() + Add.HOLD_MS else 0,
        )
        Store.addAdd(this, add)
        val typed = typed()
        val fixed = fixing
        if (fixed != null) Store.removeAdd(this, fixed.key)
        val task = add.task()
        // For "Last used".
        Prefs(this).addedTo = task.projectId.orEmpty()
        sending = false
        val offline = getSystemService(ConnectivityManager::class.java)?.activeNetwork == null
        next(if (offline) getString(R.string.task_kept) else null)
        updateSend()
        if (fixed == null) {
            showAdded(task)
            saved = typed
            // What was typed since is not done with: the pane stays for it.
            if (aside == null && !Prefs(this).addStays) putAway()
            aside?.let { put(it) }
            aside = null
        }
        TodayWidget.redrawAll(this)
        // Held while Undo is up. The job sends it should this process be gone by then.
        if (fixed != null) push(task) else later.postDelayed({ if (Store.adds(applicationContext).any { it.key == add.key }) push(task) }, Add.HOLD_MS)
        SyncJob.soon(this, if (fixed != null) 0 else Add.HOLD_MS + 1_000)
        if (fixed != null) finish()
    }

    /** Has a refresh send what waits, [task] with it. */
    private fun push(task: Task) {
        val app = applicationContext
        Sync.runAsync(app) {
            val refused = Prefs(app).lastError?.takeIf { it.startsWith(Sync.REFUSED) }
            main.post {
                // Not reached, or refused: a card that was tapped has nothing to open.
                val tapped = opening == task.id && !isDestroyed
                if (refused != null) Toast.makeText(app, refused, Toast.LENGTH_LONG).show()
                else if (tapped) Toast.makeText(app, R.string.row_waiting_tap, Toast.LENGTH_SHORT).show()
                if (tapped) cardDone()
            }
        }
    }

    /** Only the card stays, at the bottom, for as long as it has: the pane, the keyboard and the dimmed screen go. */
    private fun putAway() {
        leaving = true
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(line.windowToken, 0)
        sheet.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        added?.let { card -> card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = resources.getDimensionPixelSize(R.dimen.pane_gap) } }
    }

    /** The pane again, as it was before [putAway]. */
    private fun bringBack() {
        if (!leaving) return
        leaving = false
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        sheet.visibility = View.VISIBLE
        line.requestFocus()
        line.post { getSystemService(InputMethodManager::class.java)?.showSoftInput(line, 0) }
    }

    /** The card has been up for long enough. */
    private fun cardDone() {
        val card = added
        if (!leaving || card == null) return hideAdded()
        // Closing sends what it held.
        card.animate().alpha(0f).setDuration(160).withEndAction { if (leaving) finish() }.start()
    }

    /** The card was swiped away, and Undo with it: what it held goes now. */
    private fun swiped() {
        if (leaving) return finish()
        sendHeld()
        hideAdded(now = true)
    }

    /** The pane is closing, and Undo with it: the task that was held for it goes now. */
    private fun sendHeld() {
        val task = shown?.takeIf { it.id.startsWith(Add.ID) && opening != it.id } ?: return
        hideAdded(now = true)
        Store.release(this, task.id.removePrefix(Add.ID))
        push(task)
        SyncJob.soon(this)
    }

    override fun finish() {
        sendHeld()
        super.finish()
    }

    /** Left with Home, or for another app. */
    override fun onStop() {
        sendHeld()
        super.onStop()
    }

    private fun typed() = Typed(line.text.toString(), line.plain(), description.text.toString(), home)

    private fun put(t: Typed) {
        home = t.home
        parsed = null
        line.setText(t.line)
        for (r in t.plain) line.keep(r.first, r.last + 1)
        line.setSelection(line.text.length)
        description.setText(t.notes)
        line.requestFocus()
        changed()
        drawChips()
    }

    /** Takes back the task the card is about, into the pane as it was typed: it was held, so the server never heard of it. */
    private fun undo() {
        val key = shown?.id?.takeIf { it.startsWith(Add.ID) }?.removePrefix(Add.ID) ?: return
        val back = saved ?: return
        Store.removeAdd(this, key)
        hideAdded()
        closeMenu()
        hideSuggestions()
        bringBack()
        if (line.text.isNotBlank() || description.text.isNotBlank()) aside = typed()
        put(back)
        TodayWidget.redrawAll(this)
    }

    /** The server has the task that waited under [key]. */
    private fun arrived(key: String, sent: Sync.Sent) {
        if (isFinishing || isDestroyed) return
        sent.warning?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        val task = shown?.takeIf { it.id == Add.ID + key } ?: return
        val open = opening == task.id
        shown = task.copy(id = sent.id ?: return)
        if (open) openAdded()
    }

    /** Says which task was added, just above the pane, for [Add.SHOWN_MS], with a way to take it back and one to open it. */
    private fun showAdded(task: Task) {
        if (isFinishing || isDestroyed) return
        hideAdded(now = true)
        val today = LocalDate.now()
        val due = task.due?.let { d -> runCatching { LocalDate.parse(d.date) }.getOrNull()?.let { QuickText.dueLabel(it, d.time?.let { t -> runCatching { LocalTime.parse(t) }.getOrNull() }, today, DateFormat.is24HourFormat(this)) } }
        val place = task.projectId?.let { projects[it]?.name }
        val card = SwipeCard(this) { swiped() }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.quick_bg)
            setPadding(dp(16f), dp(6f), dp(4f), dp(6f))
            minimumHeight = dp(52f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { openAdded() }
        }
        card.addView(icon(R.drawable.ic_check, R.color.green, 0f), LinearLayout.LayoutParams(dp(20f), dp(20f)))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(words(task.title, R.color.text, 15f))
        val note = listOfNotNull(due, place).joinToString(" · ")
        if (note.isNotEmpty()) text.addView(words(note, R.color.subtext1, 12.5f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(2f) })
        card.addView(text, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12f); marginEnd = dp(4f) })
        fun action(label: Int, tap: () -> Unit) = card.addView(
            words(getString(label), R.color.mauve, 14f).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), 0, dp(12f), 0)
                setOnClickListener { tap() }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, dp(40f)),
        )
        action(R.string.undo_complete) { undo() }
        action(R.string.added_open) { openAdded() }
        val gap = resources.getDimensionPixelSize(R.dimen.pane_gap)
        root.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(gap, 0, gap, above(0) + dp(8f)) })
        added = card
        shown = task
        card.alpha = 0f
        card.translationY = dp(12f).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(160).start()
        main.postDelayed(fade, Add.SHOWN_MS)
    }

    private fun hideAdded(now: Boolean = false) {
        main.removeCallbacks(fade)
        val card = added ?: return
        added = null
        shown = null
        opening = null
        card.isClickable = false
        if (now) root.removeView(card) else card.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(card) }.start()
    }

    /** The pane of [task], in place of this one, or over it when the next task is half typed. */
    private fun openAdded() {
        val task = shown ?: return
        // Still on its way to the server: it opens when it is there.
        if (task.id.startsWith(Add.ID)) {
            if (opening == task.id) return
            opening = task.id
            main.removeCallbacks(fade)
            Store.release(this, task.id.removePrefix(Add.ID))
            push(task)
            return
        }
        // The refresh that brings it may still be on its way.
        if (Store.snapshot(this)?.task(task.id) == null) Store.replaceTask(this, task)
        val typed = line.text.isNotBlank() || description.text.isNotBlank()
        hideAdded(now = true)
        startActivity(Haptics.inside(android.content.Intent(this, TaskActivity::class.java).putExtra(TaskActivity.ID, task.id).putExtra(TaskActivity.NESTED, typed)))
        if (!typed) finish()
    }

    /** Ready for the next task, as the reference's pane is. The cleared line says the last one was added; [message] is for what did not go as usual. */
    private fun next(message: String?) {
        key = UUID.randomUUID().toString()
        parsed = null
        home = defaultHome()
        line.setText("")
        description.setText("")
        line.requestFocus()
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        /** The key of a waiting task the server refused, to open it here. */
        const val FIX = "fix"
        private const val LEAVING = "leaving"
        /** Outlives the pane, which may be closed before a held task is sent. */
        private val later = Handler(Looper.getMainLooper())
    }
}
