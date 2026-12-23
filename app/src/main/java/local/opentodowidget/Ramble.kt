package local.opentodowidget

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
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
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Talk, and get tasks: Claude makes a list of what is said while the pane listens, and Add adds it
 * as it is shown. Left with Back instead, the list can be mended by hand first. Each task is a quick-add line, read by the same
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

    private lateinit var root: FrameLayout
    private lateinit var sheet: LinearLayout
    private lateinit var title: TextView
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var foot: LinearLayout
    private lateinit var discard: View
    private lateinit var undo: View
    private lateinit var wave: Wave

    private var step = Step.NOTE
    private var words = ""
    private var listener: Listener? = null
    /** Where the tasks as they stand so far are shown. */
    private var forming: LinearLayout? = null
    private val main = Handler(Looper.getMainLooper())
    private val liveIo = Executors.newCachedThreadPool()
    private val glance = Runnable { glance() }
    private var lastAsked = 0L
    /** The least time between two readings, ms. */
    private var every = 500L
    /** Readings on their way, how many there have been, and the last of them that was answered. */
    private var flying = 0
    private var glances = 0
    private var answered = 0
    /** The words the last reading was asked for, while it is on its way. */
    private var asking: String? = null
    /** Those same words, when Done waits for that reading rather than ask again. */
    private var awaiting: String? = null
    private var missed = 0
    /** Add was tapped: the list is added as soon as the last words are in it, without a look over it. */
    private var adding = false
    /** The microphone was tapped off: the pane stays as it is, and another tap goes on. */
    private var paused = false
    /** What was said before the microphone was last turned on. */
    private var ahead = ""
    /** The last reading made while listening: the words it was made of, and its tasks. */
    private var formed: Pair<String, List<Said>>? = null
    /** What [forming] shows. */
    private var shown: List<String> = emptyList()
    /** The list as it was left in the review when talking went on: what is said now is said about it. */
    private var base: List<Said> = emptyList()
    /** The list and the words that made it, up to where what was said is firm: later words change this one. */
    private var kept: List<Said> = emptyList()
    private var consumed = ""
    /** What the words were each time a stretch of talk was over, bare. */
    private val firms = HashSet<String>()
    /** Counts up when the list is changed by hand: an answer about an earlier one is dropped. */
    private var round = 0
    private var mic: View? = null
    private var field: EditText? = null
    private val entries = ArrayList<Entry>()
    private var parser: LocalParser? = null
    private lateinit var setting: JSONObject
    private var projects: Map<String, Named> = emptyMap()
    private var labels: List<Named> = emptyList()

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
        mic = findViewById(R.id.mic)
        mic?.setOnClickListener { if (step == Step.LISTEN && !adding) { if (paused) resume() else pause() } }
        discard = findViewById(R.id.discard)
        undo = findViewById(R.id.undo)
        wave = findViewById(R.id.wave)
        undo.setOnClickListener { Haptics.click(this); takeBack() }
        discard.setOnClickListener { Haptics.click(this); startOver() }
        findViewById<View>(R.id.close).setOnClickListener { Haptics.click(this); finish() }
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
        if (step == Step.LISTEN && !paused && !isFinishing) {
            pauseListening()
        }
    }

    /** The microphone off, and what there is so far to look over. */
    private fun pauseListening() {
        listener?.close()
        val done = formed?.takeIf { same(it.first, words) }?.second.orEmpty().ifEmpty { if (words.isBlank()) base else emptyList() }
        if (done.isNotEmpty()) review(done) else if (words.isNotBlank()) ask() else showWords()
    }

    override fun onDestroy() {
        listener?.close()
        parser?.close()
        main.removeCallbacksAndMessages(null)
        liveIo.shutdown()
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
        if (to != Step.THINK) adding = false
        paused = false
        forming = null
        main.removeCallbacks(glance)
        hearing(false)
        field = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title.text = heading
        body.removeAllViews()
        foot.removeAllViews()
        foot.visibility = View.GONE
        status.visibility = View.GONE
        // Moved on: what was discarded stays so.
        if (to != Step.LISTEN && to != Step.NOTE) {
            gone = null
            main.removeCallbacks(forget)
        }
        offer()
    }

    /** The microphone and the voice in the heading while the pane listens. */
    private fun hearing(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        mic?.visibility = v
        micOn(true)
        wave.visibility = v
        // Over the wave the buttons stand in the corner, level with the heading; else the row is theirs and the heading's alone.
        val up = if (on) 0 else px(10f)
        for (b in listOf(discard, findViewById<View>(R.id.close))) b.setPadding(px(10f), up, px(10f), px(20f) - up)
        (undo as TextView).gravity = if (on) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        for (b in listOf(discard, undo, findViewById<View>(R.id.close))) {
            b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply { gravity = if (on) Gravity.TOP else Gravity.CENTER_VERTICAL }
        }
    }

    private fun micOn(on: Boolean) {
        mic?.alpha = if (on) 1f else 0.4f
        mic?.contentDescription = if (on) "Pause" else "Go on listening"
        if (!on) {
            wave.rest()
            findViewById<View>(R.id.mic_ring).animate().scaleX(1f).scaleY(1f).setDuration(80).start()
        }
    }

    /** What changes next in the size of the pane is a glide, not a jump. */
    private fun glide() {
        TransitionManager.beginDelayedTransition(root, TransitionSet().addTransition(ChangeBounds()).addTransition(Fade(Fade.IN)).setDuration(220))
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
        foot.visibility = View.VISIBLE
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

    /** More was said: the tasks are read again right away, or as soon as [every] has passed since the last time. Nothing waits for a pause. */
    private fun heard() {
        main.removeCallbacks(glance)
        main.postDelayed(glance, (lastAsked + every - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }

    /** Letters and digits alone: the recogniser mends capitals and commas afterwards. */
    private fun bare(s: String) = QuickText.norm(s)
    private fun same(a: String, b: String) = bare(a) == bare(b)

    /** What of [said] is not in [kept] yet. */
    private fun rest(said: String): String {
        val n = bare(consumed).length
        if (!bare(said).startsWith(bare(consumed))) {
            // Mended further back: as many words on.
            return said.split(' ').drop(consumed.split(' ').count { it.isNotEmpty() }).joinToString(" ").trim()
        }
        var seen = 0
        var i = 0
        while (i < said.length && seen < n) if (said[i++].isLetterOrDigit()) seen++
        return said.substring(i).trimStart { !it.isLetterOrDigit() }
    }

    /** Settles the list as last read, once the words it was read from are firm. */
    private fun keep() {
        val f = formed ?: return
        if (bare(f.first).length <= bare(consumed).length || bare(f.first) !in firms) return
        kept = f.second
        consumed = f.first
    }

    /** Reads the words so far while they are spoken, a little behind them. */
    private fun glance() {
        if (step != Step.LISTEN || words.isBlank() || same(words, asking.orEmpty()) || same(words, formed?.first.orEmpty()) || missed >= 3) return
        if (flying >= 3) {
            main.postDelayed(glance, 100)
            return
        }
        launch(words)
    }

    /**
     * Asks what [said] makes of the list, to show the tasks taking shape. Always the quickest model
     * and without a long think. One still on its way for fewer words is not waited for: whichever
     * answer is about the most is shown.
     */
    private fun launch(said: String) {
        val key = Prefs(this).claudeKey ?: return
        val more = rest(said)
        val list = kept
        val before = consumed
        val r = round
        val n = ++glances
        asking = said
        flying++
        lastAsked = SystemClock.elapsedRealtime()
        val from = lastAsked
        val today = LocalDate.now()
        val now = clock()
        val boxes = projects.values.map { it.name }
        val tags = labels.map { it.name }
        liveIo.execute {
            val answer = runCatching { if (more.isBlank()) list else Claude(key).tasks(more, today, now, boxes, tags, list, before) }
            val tasks = answer.getOrNull()
            val wrong = answer.exceptionOrNull()
            runOnUiThread {
                flying--
                if (asking == said) asking = null
                Log.i("OpenTodoWidget", "ramble: ${if (tasks == null) "no answer (${(wrong as? ClaudeException)?.status ?: wrong?.javaClass?.simpleName})" else "${list.size} to ${tasks.size} tasks, ${tasks.sumOf { it.subs.size }} sub-tasks"} after ${SystemClock.elapsedRealtime() - from} ms")
                if (isFinishing || isDestroyed || r != round) return@runOnUiThread
                val problem = (wrong as? ClaudeException)?.message ?: "Can\u2019t reach Claude right now."
                if (tasks != null && n >= answered) {
                    answered = n
                    missed = 0
                    if (step == Step.LISTEN) say(null)
                    formed = said to tasks
                    keep()
                    showForming(tasks)
                } else if (tasks == null && step == Step.LISTEN) {
                    if ((wrong as? ClaudeException)?.status == 429) {
                        // Too many for the account's rate: slower, and these words once more.
                        every = minOf(every * 2, 8_000)
                        heard()
                    } else {
                        missed++
                        say("$problem Your words are kept.")
                        listenFoot()
                        if (missed < 3) heard()
                    }
                }
                if (step == Step.THINK && awaiting == said) {
                    awaiting = null
                    if (tasks == null) { showWords(); failed("$problem Your words are kept here.") } else conclude(tasks)
                }
            }
        }
    }

    /** The tasks as they stand, nothing to tap: they change with the next words. */
    private fun card(s: Said): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.field_bg)
            setPadding(px(12f), px(10f), px(12f), px(10f))
        }
        card.addView(QuickLine(this).apply {
            background = null
            typeface = mono
            includeFontPadding = false
            keyListener = null
            isFocusable = false
            isClickable = false
            isCursorVisible = false
            setHorizontallyScrolling(false)
            setTextColor(getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(px(4f), px(4f), px(4f), px(4f))
            setLineSpacing(px(4f).toFloat(), 1f)
            setText(s.line)
            show(s.tiles())
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (s.notes.isNotEmpty()) card.addView(text(s.notes, R.color.muted, 13f, 4), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginStart = px(4f) })
        for (sub in s.subs) card.addView(text("\u2022 $sub", R.color.subtext1, 14f, 3), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = px(8f)
            topMargin = px(5f)
        })
        return card
    }

    /** Lays out the tasks so far, and brings the first that is new or changed into view. */
    private fun showForming(tasks: List<Said>) {
        val f = forming ?: return
        val now = tasks.map { it.line + "\n" + it.notes + "\n" + it.subs.joinToString("\n") }
        if (now == shown) return
        val changed = now.indexOfFirst { it !in shown }
        shown = now
        // The bar becomes a pane with the first task.
        if (tasks.isNotEmpty() && foot.childCount == 0) {
            glide()
            listenFoot()
        }
        f.removeAllViews()
        for (s in tasks) f.addView(card(s), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8f) })
        scroll.post { f.getChildAt(changed)?.let { scroll.requestChildRectangleOnScreen(f, android.graphics.Rect(0, it.top, 1, it.bottom), false) } }
    }

    /** What can be done once there are tasks, or none could be made of what was said. */
    private fun listenFoot() {
        foot.removeAllViews()
        button("Add", true) { finishListening() }
        offer()
    }

    /** Listens; what was already said stays in front of what comes. */
    private fun listen() {
        val before = words
        clear(Step.LISTEN, "Listening\u2026")
        wave.rest()
        hearing(true)
        forming = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { body.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        shown = emptyList()
        (formed?.second ?: base).takeIf { it.isNotEmpty() }?.let { showForming(it) }
        lastAsked = SystemClock.elapsedRealtime()
        val boxes = projects.values.map { it.name }
        val tags = labels.map { it.name }
        val now = clock()
        Prefs(this).claudeKey?.let { key -> liveIo.execute { runCatching { Claude(key).warm(LocalDate.now(), now, boxes, tags) } } }
        if (before.isNotEmpty() && !same(formed?.first.orEmpty(), before)) heard()
        hear()
    }

    /** [w], heard since the microphone was turned on, after all from before that. */
    private fun joined(w: String) = listOf(ahead, w).filter { it.isNotBlank() }.joinToString(" ")

    /** The microphone off, with the pane left as it is; the last words still find their way into the list. */
    private fun pause() {
        paused = true
        title.text = "Paused"
        micOn(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        listener?.finish { last ->
            if (step != Step.LISTEN) return@finish
            if (last.isNotBlank()) words = joined(last)
            // Add was tapped before the last words were in.
            if (adding) return@finish settle()
            offer()
            heard()
        }
    }

    private fun resume() {
        paused = false
        title.text = "Listening\u2026"
        micOn(true)
        hear()
    }

    /** Turns the microphone on; what was already said stays in front of what comes. */
    private fun hear() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ahead = words
        missed = 0
        val ring = findViewById<View>(R.id.mic_ring)
        listener?.close()
        listener = Listener(
            this,
            onText = { w ->
                if (step == Step.LISTEN && w.isNotBlank()) {
                    val first = words.isBlank()
                    words = joined(w)
                    if (first) offer()
                    firms.add(bare(joined(listener?.firm.orEmpty())))
                    keep()
                    heard()
                }
            },
            onLevel = { l ->
                if (!paused) {
                    wave.hear(l)
                    ring.animate().scaleX(1f + 0.5f * l).scaleY(1f + 0.5f * l).setDuration(80).start()
                }
            },
            onStop = { why -> if (step == Step.LISTEN) { if (why == null) settle() else { showWords(); say(why) } } },
        ).also { it.start() }
    }

    /** Add: no more listening, and what there is is added. */
    private fun finishListening() {
        if (adding) return
        adding = true
        title.text = "Adding\u2026"
        val before = words
        listener?.finish { _ ->
            // The words as shown already hold all that was heard but the last correction.
            if (words.isBlank()) words = before
            settle()
        }
    }

    /** Listening is over: on to the review, by way of Claude if the last words are not in the list yet. */
    private fun settle() {
        when {
            words.isNotBlank() -> ask()
            base.isNotEmpty() -> conclude(base)
            else -> {
                showWords()
                say("Nothing was heard.")
            }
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
        button("Keep talking", false) { retype(f.text.toString()); begin() }
        button("Make tasks", true) {
            retype(f.text.toString())
            if (words.isNotEmpty()) ask()
        }
    }

    /** The words as mended by hand: read from the start if that changed them. */
    private fun retype(text: String) {
        val new = text.trim()
        if (!same(new, words)) afresh()
        words = new
    }

    /** Nothing has been read yet but [base]. */
    private fun afresh() {
        round++
        kept = base
        consumed = ""
        formed = null
        asking = null
        firms.clear()
    }

    // ---- Claude -----------------------------------------------------------------------------

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun ask() {
        hideKeyboard()
        // Read already while it was said.
        formed?.takeIf { same(it.first, words) }?.let { return conclude(it.second) }
        if (Prefs(this).claudeKey == null) return note("Add your Anthropic API key in the widget\u2019s settings first.", "Open settings") { settings() }
        clear(Step.THINK, if (adding) "Adding\u2026" else "Making tasks\u2026")
        body.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.mauve)) }, LinearLayout.LayoutParams(MATCH_PARENT, px(36f)).apply { bottomMargin = px(12f) })
        // The list so far, until the last words are in it.
        for (s in formed?.second.orEmpty().ifEmpty { base }) body.addView(card(s), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8f) })
        button("Cancel", false) { awaiting = null; showWords() }
        // Waits for the reading on its way, if it is of all the words.
        val on = asking?.takeIf { same(it, words) }
        awaiting = on ?: words
        if (on == null) launch(words)
    }

    private fun conclude(tasks: List<Said>) {
        if (tasks.isNotEmpty() && adding) {
            entries.clear()
            for (s in tasks) entries.add(Entry(s).also { it.view = row(it) })
            step = Step.THINK
            return addAll()
        }
        if (tasks.isNotEmpty()) return review(tasks)
        showWords()
        say("There are no tasks in this.")
    }

    /** What went wrong, and the way on without Claude: the words as one task. */
    private fun failed(problem: String?) {
        say(problem)
        foot.removeAllViews()
        button("Add as one task", false) {
            words = field?.text?.toString()?.trim().orEmpty()
            if (words.isNotEmpty()) {
                val short = words.length <= 120
                review(base + (if (short) Said(words, words, "") else words.take(80).substringBeforeLast(' ').let { Said(it, it, words) }))
            }
        }
        button("Try again", true) {
            retype(field?.text?.toString().orEmpty())
            if (words.isNotEmpty()) ask()
        }
    }

    // ---- The list ---------------------------------------------------------------------------

    private fun review(tasks: List<Said>) {
        clear(Step.REVIEW, "")
        entries.clear()
        for (s in tasks) entries.add(Entry(s).also { it.view = row(it); body.addView(it.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8f) }) })
        entries.forEach { it.read() }
        button("Keep talking", false) {
            // As it stands now, with what was changed by hand.
            base = standing()
            words = ""
            afresh()
            entries.clear()
            hideKeyboard()
            begin()
        }
        button("Add", true) { if (step == Step.REVIEW) addAll() }
        count()
    }

    /** The list in the review as it now stands, with what was changed by hand. */
    private fun standing(): List<Said> {
        val boxes = projects.values.map { it.name }
        val tags = labels.map { it.name }
        return entries.filter { it.line.text.isNotBlank() }.mapNotNull { Claude.said(source(it), LocalDate.now(), boxes, tags) }
    }

    /** An entry as it now stands, in the fields Claude knows. */
    private fun source(e: Entry): JSONObject {
        val line = e.line.text.toString().trim()
        val p = e.parsed?.takeIf { it.line == e.line.text.toString() }
        val o = when {
            line == e.said.line -> JSONObject(e.said.source.toString())
            p == null -> JSONObject().put("title", line)
            else -> JSONObject().put("title", p.title.ifBlank { line }).apply {
                val f = p.fields
                f.optJSONObject("due")?.let { put("date", it.optString("date")); it.str("time")?.let { t -> put("time", t) } }
                f.str("recurrence")?.let { put("repeat", it) }
                f.str("deadline")?.let { put("deadline", it) }
                f.str("project_id")?.let { id -> projects[id]?.let { put("project", it.name) } }
                f.optJSONArray("labels")?.let { a -> put("labels", org.json.JSONArray((0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("name") })) }
                if (f.has("priority") && !f.isNull("priority")) put("priority", f.optInt("priority", 4))
                f.optJSONArray("reminders")?.optJSONObject(0)?.takeIf { it.optString("kind") == "relative" }?.let { put("remind_minutes_before", -it.optInt("offset_minutes")) }
            }
        }
        return o.put("notes", e.said.notes).put("subtasks", org.json.JSONArray(e.subs.map { it.text.toString().trim() }.filter { it.isNotEmpty() }))
    }

    private fun count() {
        val n = entries.size
        title.text = if (n == 1) "1 task" else "$n tasks"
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
        if (all.isEmpty()) return
        step = Step.THINK
        var left = all.size
        for (e in all) e.read {
            // Closed or started over meanwhile: nothing is added.
            if (--left == 0 && step == Step.THINK && !isFinishing && !isDestroyed) save(all)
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

    /** Back, a swipe down or a tap outside: first out of listening, to what there is, then out of the pane. */
    private fun leave() {
        val said = field?.text?.toString() ?: words
        if ((said.isBlank() && base.isEmpty()) || step == Step.NOTE) return finish()
        if (step == Step.LISTEN) {
            // The first way out stops the microphone and leaves what there is.
            return pauseListening()
        }
        if (step == Step.THINK) {
            awaiting = null
            return showWords()
        }
        finish()
    }

    /** What [startOver] threw away, for as long as it can be had back. */
    private class Gone(val step: Step, val words: String, val base: List<Said>, val kept: List<Said>, val consumed: String, val formed: Pair<String, List<Said>>?, val firms: Set<String>)

    private var gone: Gone? = null
    private val forget = Runnable {
        gone = null
        offer()
    }

    /** In the heading: Undo right after a Discard, else Discard when there is something to throw away. */
    private fun offer() {
        val some = step != Step.NOTE && (words.isNotBlank() || base.isNotEmpty())
        undo.visibility = if (gone != null) View.VISIBLE else View.GONE
        discard.visibility = if (gone == null && some) View.VISIBLE else View.GONE
    }

    /** Throws away all that was said and made of it, and listens anew; [takeBack] undoes it for a moment. */
    private fun startOver() {
        listener?.close()
        hideKeyboard()
        awaiting = null
        val list = if (step == Step.REVIEW) standing() else base
        gone = Gone(step, field?.text?.toString() ?: words, list, kept, consumed, formed, firms.toSet())
        entries.clear()
        base = emptyList()
        words = ""
        afresh()
        main.removeCallbacks(forget)
        main.postDelayed(forget, UNDO_MS)
        glide()
        begin()
    }

    /** Back to where Discard was tapped; what was said since goes. */
    private fun takeBack() {
        val g = gone ?: return
        gone = null
        main.removeCallbacks(forget)
        listener?.close()
        awaiting = null
        base = g.base
        afresh()
        // The list in the review had all the words in it.
        words = if (g.step == Step.REVIEW) "" else g.words
        if (g.step == Step.REVIEW) return review(base)
        kept = g.kept
        consumed = g.consumed
        formed = g.formed
        firms.addAll(g.firms)
        if (g.step == Step.LISTEN) begin() else showWords()
    }

    private companion object {
        const val UNDO_MS = 5_000L
    }
}
