package io.github.titandrive.otterdo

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
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Talk, and get tasks: Claude makes a list of what is said while the pane listens, and Add adds it
 * as it is shown. There is this one view: a tap on a task edits it, listening or not, and the
 * microphone is turned off and on by its own button. Each task is a quick-add line, read by the same
 * parser as quick add's, so what a tile marks is what will be set.
 * Added tasks go the way of quick add's: kept on the phone and sent by the refresh that follows.
 */
class YapperActivity : SheetActivity() {
    private enum class Step { LISTEN, THINK, NOTE }

    /** One task of the list. */
    private inner class Entry(var said: Said) {
        val key: String = UUID.randomUUID().toString()
        val line = QuickLine(this@YapperActivity)
        var parsed: Parsed? = null
        lateinit var view: View
        /** The task on the server its sub-tasks go to, when it stands for one; and whether that is still to be asked. */
        var into: Into.Target? = null
        var asks = false
        /** The choices as they are numbered, null for a new list; none while they are not shown. */
        var options: List<Into.Target?> = emptyList()
        /** Its sub-tasks: plain titles, not read as quick-add lines. */
        val subs = ArrayList<EditText>()
        /** The line's text that [said] stands for: another one was typed. */
        var seen = said.line
        /** The text the parser last had an answer about, if only that it has none. */
        var tried: String? = null

        /** Nothing more is to be learnt about the line as it is. */
        val ready: Boolean get() = line.text.toString().let { it.isBlank() || parser == null || tried == it || parsed?.line == it }

        fun read(done: () -> Unit = {}) {
            val text = line.text.toString()
            val p = parser
            if (parsed?.line == text || text.isBlank() || p == null) return done()
            val plain = line.plain()
            val masked = QuickText.mask(text, plain)
            val sent = QuickText.sent(masked)
            p.read(sent.text, setting.put("today", LocalDate.now().toString()).put("now", clock())) { answer ->
                if (line.text.toString() == text) tried = text
                if (answer != null && line.text.toString() == text) {
                    parsed = QuickText.unmask(QuickText.parsed(masked, sent, answer), text, plain).also { line.show(it.tokens) }
                    showPlace()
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
    /** The words whose reading Add waits for. */
    private var awaiting: String? = null
    private var missed = 0
    private val doubt = Doubt()
    /** Add was tapped: the list is added as soon as the last words are in it, without a look over it. */
    private var adding = false
    /** The microphone was tapped off: the pane stays as it is, and another tap goes on. */
    private var paused = false
    /** What was said before the microphone was last turned on. */
    private var ahead = ""
    /** The last reading made while listening: the words it was made of, and its tasks. */
    private var formed: Pair<String, List<Said>>? = null
    /** The list was changed by hand, or is about to be, and [commit] has not taken that in yet. */
    private var changed = false
    /** When a key was last typed. */
    private var typed = 0L
    /** The list and the words that made it, up to where what was said is firm: later words change this one. */
    private var kept: List<Said> = emptyList()
    private var consumed = ""
    /** What the words were each time a stretch of talk was over, bare. */
    private val firms = HashSet<String>()
    /** Counts up when the list is changed by hand: an answer about an earlier one is dropped. */
    private var round = 0
    private var mic: View? = null
    /** The tasks as [forming] shows them, one for one. */
    private val entries = ArrayList<Entry>()
    /** The open tasks that can be added to, as they were when the pane opened. */
    private var targets: List<Into.Target> = emptyList()
    private var recent: List<String> = emptyList()
    private var parser: LocalParser? = null
    private lateinit var setting: JSONObject
    private var projects: Map<String, Named> = emptyMap()
    /** Where a task goes that has no project, neither said nor by the projects' notes; null for the Inbox. The setting's, until another is picked with [put]. */
    private var home: String? = null
    /** [home] was picked on the pane: what no note covers goes there, and is not guessed at. */
    private var picked = false
    /** The projects to pick [home] from, over the pane. */
    private var picker: View? = null
    /** The button that opens it, and where it says the tasks go. */
    private var placed: LinearLayout? = null
    private var shown: Set<String?>? = null
    private var labels: List<Named> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (twice) return
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet(R.layout.activity_yapper)
        root = findViewById(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        title = findViewById(R.id.title)
        scroll = findViewById(R.id.scroll)
        body = findViewById(R.id.body)
        status = findViewById(R.id.status)
        foot = findViewById(R.id.foot)
        mic = findViewById(R.id.mic)
        mic?.setOnClickListener { if (step == Step.LISTEN && !adding) { if (paused) resume() else pause() } }
        // Where the focus goes when it leaves a task.
        body.isFocusableInTouchMode = true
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
        targets = targets()
        recent = Prefs(this).yapperInto
        setting = LocalParser.setting(this, projects.values, labels)
        parser = try { LocalParser(this) } catch (e: Exception) {
            Log.w("Otterdo", "yapper: no web view for the parser; the server reads the lines", e)
            null
        }

        val prefs = Prefs(this)
        home = if (savedInstanceState?.containsKey("home") == true) savedInstanceState.getString("home")?.takeIf { it in projects }
            else AddTo.project(prefs.yapperTo, prefs.addedTo, projects.keys)
        picked = savedInstanceState?.getBoolean("picked") == true
        words = savedInstanceState?.getString("words").orEmpty()
        when {
            !prefs.configured -> note(getString(R.string.not_set_up), "Open settings") { settings() }
            prefs.assistant == null -> note("Yapper turns what you say into tasks with ${prefs.maker.title}. Add your ${prefs.maker.company} API key in the widget\u2019s settings first.", "Open settings") { settings() }
            savedInstanceState?.getString("list") != null -> restore(savedInstanceState)
            else -> begin()
        }
    }

    /** The pane made anew by Android: the list as it was, and the microphone off. */
    private fun restore(from: Bundle) {
        val a = runCatching { JSONArray(from.getString("list")) }.getOrDefault(JSONArray())
        kept = (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { said(it) } }
        consumed = from.getString("read").orEmpty()
        formed = consumed to kept
        listen(on = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("home", home)
        outState.putBoolean("picked", picked)
        if (step == Step.NOTE) return
        if (changed) commit()
        outState.putString("words", words)
        outState.putString("read", taken())
        outState.putString("list", JSONArray(entries.map { it.said.source }).toString())
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    /** Out of sight, the microphone is off; the list stays. */
    override fun onStop() {
        super.onStop()
        if (step == Step.LISTEN && !paused && !adding && !isFinishing) {
            listener?.close()
            quiet()
        }
    }

    override fun onDestroy() {
        listener?.close()
        note("closed", "added" to saved)
        parser?.close()
        main.removeCallbacksAndMessages(null)
        liveIo.shutdown()
        super.onDestroy()
    }

    private fun note(what: String, vararg facts: Pair<String, Any?>) = YapLog.put(this, what, *facts)

    /** [tasks] for the log. */
    private fun plain(tasks: List<Said>): JSONArray = JSONArray(tasks.map { plain(it.line, it.subs, it.notes) })

    private fun plain(line: String, subs: List<String>, notes: String = ""): JSONObject = JSONObject().put("line", line).apply {
        if (subs.isNotEmpty()) put("subs", JSONArray(subs))
        if (notes.isNotEmpty()) put("notes", notes)
    }

    private fun clock(): String = LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }

    private fun settings() {
        startActivity(SettingsActivity.intent(this, if (Prefs(this).configured) Page.YAPPER else Page.HOME))
        finish()
    }

    // ---- Parts ------------------------------------------------------------------------------

    private fun clear(to: Step, heading: String) {
        closePicker()
        step = to
        if (to != Step.THINK) adding = false
        paused = false
        forming = null
        main.removeCallbacks(glance)
        hearing(false)
        entries.clear()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title.text = heading
        body.removeAllViews()
        foot(null)
        status.visibility = View.GONE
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
        if (!on) wave.rest()
    }

    /** What changes next in the size of the pane is a glide, not a jump. */
    private fun glide() {
        TransitionManager.beginDelayedTransition(root, TransitionSet().addTransition(ChangeBounds()).addTransition(Fade(Fade.IN)).setDuration(220))
    }

    private fun say(message: String?) {
        status.text = message.orEmpty()
        status.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    /** The foot of this [kind], none for null; left alone when it is there already, as a finger may be on it. */
    private fun foot(kind: String?, buttons: () -> Unit = {}) {
        if (kind != null && kind == foot.tag as String?) return
        foot.tag = kind
        foot.removeAllViews()
        foot.visibility = View.GONE
        buttons()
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

    /** The project [e] goes to as it stands, null for the Inbox. */
    private fun goes(e: Entry): String? {
        val text = e.line.text.toString()
        val f = e.parsed?.takeIf { it.line == text }?.fields
        if (f != null) return f.str("project_id") ?: base(e).takeIf { f.str("sector") == null }
        // Not read yet: as it was said.
        val named = e.said.source.str("project")?.takeIf { text == e.seen } ?: return base(e)
        return projects.values.firstOrNull { it.name.equals(named.trim(), true) }?.id ?: base(e)
    }

    /** Where [e] goes when its line has no project: the Inbox when that was asked for by name. */
    private fun base(e: Entry): String? = if (e.said.source.str("project")?.trim().equals("Inbox", true)) null else home

    /** Left of Add: where the tasks go. */
    private fun place() {
        placed = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.field_bg)
            setPadding(px(10f), 0, px(12f), 0)
            setOnClickListener { pick() }
        }
        foot.addView(placed, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        foot.visibility = View.VISIBLE
        shown = null
        showPlace()
    }

    /** The button says the one project all tasks go to, or that they go to several. */
    private fun showPlace() {
        val v = placed?.takeIf { it.parent === foot } ?: return
        // What goes under a task that is there already goes where that one is.
        val new = entries.filter { it.into == null }
        v.visibility = if (new.isEmpty() && entries.isNotEmpty()) View.GONE else View.VISIBLE
        val to = new.map { goes(it) }.distinct().ifEmpty { listOf(home) }
        // A finger may be on it: only drawn anew when it changes.
        if (to.toSet() == shown) return
        shown = to.toSet()
        val p = to.singleOrNull()?.let { projects[it] }
        val name = if (to.size > 1) "Mixed" else p?.name ?: getString(R.string.inbox)
        v.removeAllViews()
        v.contentDescription = "Add to $name"
        v.addView(
            when {
                to.size > 1 -> glyph(R.drawable.ic_hash, R.color.muted, 4.5f)
                p != null -> glyph(R.drawable.ic_hash, Palette.nearest(p.color), 4.5f)
                else -> glyph(R.drawable.ic_inbox, R.color.muted, 2.5f)
            },
            LinearLayout.LayoutParams(px(24f), px(24f)),
        )
        v.addView(text(name, R.color.text, 14f).apply { maxWidth = px(120f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(6f) })
    }

    /**
     * Another project from the button. When all tasks go to one, they all move, one that was said for them
     * making way as in quick add; when they go to several, only those without one of their own do.
     */
    private fun put(to: String?) {
        val all = entries.filter { it.into == null }.map { goes(it) }.distinct().size == 1
        note("place chosen", "from" to entries.map { e -> goes(e)?.let { projects[it]?.name } ?: "Inbox" }, "to" to (projects[to]?.name ?: "Inbox"), "list" to plain(entries.map { it.said }))
        home = to
        picked = true
        if (entries.isNotEmpty()) {
            commit()
            kept = kept.map { t ->
                val o = JSONObject(t.source.toString())
                // Marked, so that what is said next does not move it by the notes again.
                if (!all && !o.str("project").isNullOrBlank()) t else said(o.apply { remove("project"); put("by_hand", true) }) ?: t
            }
            formed = consumed to kept
            lay(kept)
            // What was said meanwhile is read against the new list.
            later(0)
        }
        showPlace()
    }

    private fun pick() {
        if (picker != null) return closePicker()
        hideKeyboard()
        unfocus()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(6f), 0, px(6f)) }
        // None is ticked while the tasks go to several.
        val now = entries.filter { it.into == null }.map { goes(it) }.distinct().let { if (it.size > 1) "" else if (it.isEmpty()) home else it[0] }
        fun item(to: Named?) {
            val v = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(ripple())
                setPadding(px(14f), 0, px(14f), 0)
                setOnClickListener {
                    closePicker()
                    put(to?.id)
                }
            }
            v.addView(
                if (to != null) glyph(R.drawable.ic_hash, Palette.nearest(to.color), 4.5f) else glyph(R.drawable.ic_inbox, R.color.muted, 2.5f),
                LinearLayout.LayoutParams(px(24f), px(24f)),
            )
            v.addView(text(to?.name ?: getString(R.string.inbox), R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(10f) })
            if (to?.id == now) v.addView(glyph(R.drawable.ic_check, R.color.mauve, 3f), LinearLayout.LayoutParams(px(24f), px(24f)))
            list.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, px(46f)))
        }
        item(null)
        ProjectOrder.sorted(this, projects.values).forEach { item(it) }
        val card = ScrollView(this).apply {
            setBackgroundResource(R.drawable.popup_raised_bg)
            clipToOutline = true
            addView(list)
        }
        val over = FrameLayout(this).apply {
            // Above the pane, whose own height above the scrim counts too.
            elevation = sheet.elevation + px(8f)
            setOnClickListener { closePicker() }
        }
        val rows = minOf(projects.size + 1, 6)
        over.addView(card, FrameLayout.LayoutParams(px(270f), px(46f * rows + (if (rows <= projects.size) 23f else 12f)), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = px(16f)
            bottomMargin = px(18f + 44f + 8f)
        })
        root.addView(over, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        picker = over
    }

    private fun closePicker() {
        picker?.let { root.removeView(it) }
        picker = null
    }

    private fun note(message: String, label: String, tap: () -> Unit) {
        clear(Step.NOTE, "Yapper")
        body.addView(text(message, R.color.subtext1, 15f, 12), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        foot("note") { button(label, true, tap) }
    }

    // ---- Listening --------------------------------------------------------------------------

    private fun begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            note("Yapper needs the microphone to hear you.", "Allow the microphone") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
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
            note("Allow the microphone for Otterdo in Android\u2019s settings, under Permissions.", "Open its settings") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                finish()
            }
        }
    }

    /** More was said: the tasks are read again right away, or as soon as [every] has passed since the last time. Nothing waits for a pause. */
    private fun heard() = later((lastAsked + every - SystemClock.elapsedRealtime()).coerceAtLeast(0))

    private fun later(ms: Long) {
        main.removeCallbacks(glance)
        main.postDelayed(glance, ms)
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
        // Not half a word: "st" was heard as far as that, and is "store" now.
        if (i < said.length && said[i].isLetterOrDigit()) while (i > 0 && said[i - 1].isLetterOrDigit()) i--
        return said.substring(i).trimStart { !it.isLetterOrDigit() }
    }

    /** The words that are in the list as last read. Those that nothing came of are not: they are sent again with what follows, so that a thought finished later is not lost. */
    private fun taken(): String = formed?.takeIf { f -> f.second.size != kept.size || f.second.indices.any { !alike(f.second[it], kept[it]) } }?.first ?: consumed

    /** Settles the list as last read, once the words it was read from are firm. */
    private fun keep() {
        val f = formed ?: return
        if (bare(f.first).length <= bare(consumed).length || bare(f.first) !in firms || taken() != f.first) return
        kept = f.second
        consumed = f.first
    }

    /**
     * Reads the words so far while they are spoken, a little behind them. What is typed goes first: once
     * the keys rest, the list as it then stands is the one the words are about.
     */
    private fun glance() {
        if (step != Step.LISTEN) return
        if (changed) {
            val since = SystemClock.elapsedRealtime() - typed
            if (since < TYPING_MS) return later(TYPING_MS - since)
            // Emptied, to be typed anew.
            if (entries.any { it.line.text.isBlank() && it.line.hasFocus() }) return later(400)
            if (since < 3 * TYPING_MS && entries.any { !it.ready }) {
                entries.forEach { it.read() }
                return later(100)
            }
            commit()
        }
        if (words.isBlank() || same(words, asking.orEmpty()) || same(words, formed?.first.orEmpty()) || missed >= 3) return
        if (flying >= 3) return later(100)
        launch(words)
    }

    /** The list is being changed by hand: answers about the one before are dropped, and [glance] takes the change in. */
    private fun touched(typing: Boolean) {
        if (step != Step.LISTEN) return
        round++
        asking = null
        changed = true
        if (typing) typed = SystemClock.elapsedRealtime()
        later(if (typing) TYPING_MS else 0)
    }

    /** The list as it stands on the pane, with what was changed by hand, is what later words are about. */
    private fun commit() {
        for (e in entries.filter { it.line.text.isBlank() }) drop(e)
        for (e in entries) {
            val text = e.line.text.toString()
            if (text == e.seen && titles(e) == e.said.subs) continue
            note("changed by hand", "from" to plain(e.said.line, e.said.subs), "to" to plain(text, titles(e)))
            said(source(e))?.let { e.said = it }
            e.seen = text
        }
        consumed = taken()
        kept = entries.map { it.said }
        formed = consumed to kept
        changed = false
        doubt.clear()
        round++
        asking = null
        settled()
    }

    /** The projects as the assistant is told of them: without their notes, and so only for tasks they are named for, unless the setting is to go by those. */
    /** Whether every task is to get a project, as Settings says. */
    private fun chooses() = Prefs(this).let { it.yapperTo == AddTo.SMART && it.yapperChooses } && !picked

    private fun told(): List<Named> = projects.values.map { if (Prefs(this).yapperTo == AddTo.SMART) it else it.copy(note = "") }

    private fun said(o: JSONObject): Said? = Claude.said(o, LocalDate.now(), projects.values.map { it.name }, labels.map { it.name })

    /** The sub-tasks of [e] as they stand. */
    private fun titles(e: Entry): List<String> = e.subs.map { it.text.toString().replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }

    /**
     * Asks what [said] makes of the list, to show the tasks taking shape. Always the quickest model
     * and without a long think. One still on its way for fewer words is not waited for: whichever
     * answer is about the most is shown.
     */
    private fun launch(said: String) {
        val assistant = Prefs(this).assistant ?: return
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
        val boxes = told()
        val tags = labels.map { it.name }
        note("asks", "n" to n, "words" to more, "before" to before, "list" to plain(list))
        var changes: JSONArray? = null
        val choose = chooses()
        liveIo.execute {
            val answer = runCatching { if (more.isBlank()) list else assistant.tasks(more, today, now, boxes, tags, list, before, choose, there = ::there) { changes = it } }
            val tasks = answer.getOrNull()
            val wrong = answer.exceptionOrNull()
            runOnUiThread {
                flying--
                if (asking == said) asking = null
                Log.i("Otterdo", "yapper: ${if (tasks == null) "no answer (${(wrong as? AssistantException)?.status ?: wrong?.javaClass?.simpleName})" else "${list.size} to ${tasks.size} tasks, ${tasks.sumOf { it.subs.size }} sub-tasks"} after ${SystemClock.elapsedRealtime() - from} ms")
                note(
                    "answer", "n" to n, "ms" to SystemClock.elapsedRealtime() - from, "changes" to changes, "list" to tasks?.let { plain(it) },
                    "error" to wrong?.let { (it as? AssistantException)?.status?.toString() ?: it.javaClass.simpleName },
                    // The list was changed meanwhile, or a later answer is there already.
                    "unused" to (r != round || (tasks != null && n < answered)).takeIf { it },
                )
                if (isFinishing || isDestroyed || r != round) return@runOnUiThread
                val problem = (wrong as? AssistantException)?.message ?: "Can\u2019t reach ${assistant.maker.title} right now."
                if (tasks != null && n >= answered) {
                    answered = n
                    missed = 0
                    if (step == Step.LISTEN) say(null)
                    if (doubt.holds(formed?.second ?: kept, tasks)) {
                        Log.i("Otterdo", "yapper: less than is shown; asked again")
                        // Add waits for the words as well; while listening, more of them may be on their way already.
                        if (step == Step.THINK && awaiting == said) launch(said) else if (step == Step.LISTEN) heard()
                        return@runOnUiThread
                    }
                    formed = said to tasks
                    keep()
                    lay(tasks)
                } else if (tasks == null && step == Step.LISTEN) {
                    if ((wrong as? AssistantException)?.status == 429) {
                        // Too many for the account's rate: slower, and these words once more.
                        every = minOf(every * 2, 8_000)
                        heard()
                    } else {
                        missed++
                        say("$problem Your words are kept.")
                        settled()
                        if (missed < 3) heard()
                    }
                }
                if (step == Step.THINK && awaiting == said) {
                    awaiting = null
                    if (tasks == null) failed("$problem Your words are kept.") else conclude()
                }
            }
        }
    }

    private fun alike(a: Said, b: Said) = a.line == b.line && a.notes == b.notes && a.subs == b.subs && a.source.optString(Into.KEY) == b.source.optString(Into.KEY) && a.source.optString(Into.PICKED) == b.source.optString(Into.PICKED) && a.source.optBoolean(Into.OPEN) == b.source.optBoolean(Into.OPEN)

    /**
     * Shows [tasks]. One that is as it was keeps its row, and with it the caret and what was typed; the
     * others get a new one, and the first of those is brought into view.
     */
    private fun lay(tasks: List<Said>) {
        val f = forming ?: return
        val before = entries.toList()
        val left = before.toMutableList()
        // The bar becomes a pane with the first task.
        if (tasks.isNotEmpty() && before.isEmpty()) glide()
        entries.clear()
        val fresh = ArrayList<Entry>()
        for (s in tasks) {
            val e = (left.firstOrNull { it.said === s } ?: left.firstOrNull { alike(it.said, s) })?.also { left.remove(it); it.said = s }
                ?: Entry(s).also { it.view = row(it); fresh.add(it) }
            entries.add(e)
        }
        var at = 0
        for (e in entries) {
            if (e.view.parent == null) f.addView(e.view, at, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8f) })
            at = f.indexOfChild(e.view) + 1
        }
        // The caret goes along when it is the task being edited that was changed by voice.
        left.firstOrNull { it.view.hasFocus() }?.let { was ->
            val now = entries.getOrNull(before.indexOf(was))?.takeIf { it in fresh }
            if (now == null) unfocus() else (now.subs.getOrNull(was.subs.indexOfFirst { it.hasFocus() }) ?: now.line).let { it.requestFocus(); it.setSelection(it.length()) }
        }
        for (e in left) f.removeView(e.view)
        for (e in fresh) e.read()
        settled()
        val first = fresh.firstOrNull()?.view ?: return
        if (!f.hasFocus()) scroll.post { if (first.parent === f) scroll.requestChildRectangleOnScreen(f, android.graphics.Rect(0, first.top, 1, first.bottom), false) }
    }

    /** Takes a task off the pane. */
    private fun drop(e: Entry) {
        note("removed by hand", "task" to plain(e.said.line, e.said.subs))
        if (e.view.hasFocus()) unfocus()
        entries.remove(e)
        forming?.removeView(e.view)
    }

    /** The foot and the heading's buttons for the list as it is: Add once there are tasks, or none could be made of what was said. */
    private fun settled() {
        if (step == Step.LISTEN && !adding) {
            if (entries.isEmpty() && missed == 0) foot(null)
            // After a failed Add its own buttons stay, until there is more to go by.
            else if (foot.tag != FAILED) foot("add") {
                place()
                button("Add", true) { closePicker(); finishListening() }
            }
            showPlace()
        }
        offer()
    }

    /** The one view: listens, or with [on] false waits for a tap on the microphone. What was already said stays in front of what comes. */
    private fun listen(on: Boolean = true) {
        clear(Step.LISTEN, "Listening\u2026")
        wave.rest()
        hearing(true)
        forming = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { body.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        lay(formed?.second ?: kept)
        lastAsked = SystemClock.elapsedRealtime()
        val boxes = told()
        val tags = labels.map { it.name }
        val now = clock()
        val choose = chooses()
        Prefs(this).assistant?.let { assistant -> liveIo.execute { runCatching { assistant.warm(LocalDate.now(), now, boxes, tags, choose) } } }
        if (words.isNotEmpty() && !same(formed?.first.orEmpty(), words)) heard()
        if (on) hear() else quiet()
    }

    /** [w], heard since the microphone was turned on, after all from before that. */
    private fun joined(w: String) = listOf(ahead, w).filter { it.isNotBlank() }.joinToString(" ")

    /** The microphone off, with the pane left as it is; the last words still find their way into the list. */
    private fun pause() {
        note("pause")
        quiet()
        listener?.finish { last ->
            if (step != Step.LISTEN) return@finish
            if (last.isNotBlank()) words = joined(last)
            // Add was tapped before the last words were in.
            if (adding) return@finish settle()
            offer()
            heard()
        }
    }

    /** The pane as it is while the microphone is off. */
    private fun quiet() {
        paused = true
        title.text = "Paused"
        micOn(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun resume() {
        paused = false
        title.text = "Listening\u2026"
        micOn(true)
        say(null)
        missed = 0
        if (foot.tag == FAILED) foot(null)
        settled()
        hear()
    }

    /** Turns the microphone on; what was already said stays in front of what comes. */
    private fun hear() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ahead = words
        missed = 0
        val prefs = Prefs(this)
        YapLog.tidy(this)
        note("start", "with" to prefs.maker.title, "smart" to (prefs.yapperTo == AddTo.SMART), "always_a_project" to chooses(), "projects" to projects.values.map { it.name }, "with_note" to projects.values.filter { it.note.isNotBlank() }.map { it.name }, "words" to words)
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
                }
            },
            // By itself: after a long silence, or because it cannot.
            onStop = { why ->
                if (step == Step.LISTEN) {
                    if (adding) settle() else {
                        quiet()
                        (why ?: "Nothing was heard. Tap the microphone to try again.".takeIf { words.isBlank() && entries.isEmpty() })?.let { say(it) }
                        heard()
                    }
                }
            },
        ).also { it.start() }
    }

    /** Add: no more listening or typing, and what there is is added. */
    private fun finishListening() {
        if (adding) return
        adding = true
        note("add tapped", "words" to words)
        title.text = "Adding\u2026"
        say(null)
        hideKeyboard()
        unfocus()
        editable(false)
        val l = listener
        // One being paused at this moment goes on to settle by itself.
        if (l == null) settle() else l.finish { settle() }
    }

    /** Listening is over: the list is added, once the last words are in it. */
    private fun settle() {
        if (step != Step.LISTEN) return
        step = Step.THINK
        main.removeCallbacks(glance)
        micOn(false)
        foot("wait") { button("Cancel", false) { awaiting = null; back() } }
        if (!changed) return last()
        // What was typed is read before it is taken in.
        val all = entries.toList()
        if (all.isEmpty()) { commit(); return last() }
        var left = all.size
        for (e in all) e.read {
            if (--left == 0 && step == Step.THINK && !isFinishing && !isDestroyed) { commit(); last() }
        }
    }

    /** Has the words that are not in the list yet read, if there are any. */
    private fun last() {
        if (words.isBlank() || same(words, formed?.first.orEmpty())) return conclude()
        if (Prefs(this).assistant == null) return note("Add your ${Prefs(this).maker.company} API key in the widget\u2019s settings first.", "Open settings") { settings() }
        // Waits for the reading on its way, if it is of all the words.
        val on = asking?.takeIf { same(it, words) }
        awaiting = on ?: words
        if (on == null) launch(words)
    }

    private fun conclude() {
        if (entries.isEmpty()) failed("There are no tasks in this.") else addAll()
    }

    /** From Add back to the list, with the microphone off. */
    private fun back() {
        adding = false
        step = Step.LISTEN
        editable(true)
        quiet()
        settled()
    }

    /** What went wrong, and the way on without Claude: the words as one task. */
    private fun failed(problem: String) {
        note("not added", "why" to problem)
        back()
        say(problem)
        foot(FAILED) {
            button("Make it one task", false) {
                if (changed) commit()
                val more = rest(words).ifBlank { words }
                val task = if (more.length <= 120) Said(more, more, "") else more.take(80).substringBeforeLast(' ').let { Said(it, it, more) }
                kept = kept.takeIf { formed == null } ?: formed!!.second
                kept = kept + task
                consumed = words
                formed = words to kept
                round++
                asking = null
                missed = 0
                say(null)
                foot(null)
                lay(kept)
            }
            button("Try again", true) { finishListening() }
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    /** No task is being edited any more. */
    private fun unfocus() {
        if (forming?.hasFocus() != true) return
        hideKeyboard()
        body.requestFocus()
    }

    private fun editable(on: Boolean) {
        for (e in entries) for (f in e.subs + e.line) f.isEnabled = on
    }

    // ---- The list ---------------------------------------------------------------------------

    /** An entry as it now stands, in the fields Claude knows. */
    private fun source(e: Entry): JSONObject {
        val line = e.line.text.toString().trim()
        val p = e.parsed?.takeIf { it.line == e.line.text.toString() }
        val o = when {
            e.line.text.toString() == e.seen -> JSONObject(e.said.source.toString())
            p == null -> JSONObject().put("title", line)
            else -> JSONObject().put("title", p.title.ifBlank { line }).apply {
                val f = p.fields
                f.optJSONObject("due")?.let { put("date", it.optString("date")); it.str("time")?.let { t -> put("time", t) } }
                f.str("recurrence")?.let { put("repeat", it) }
                f.str("deadline")?.let { put("deadline", it) }
                f.str("project_id")?.let { id -> projects[id]?.let { put("project", it.name) } }
                f.optJSONArray("labels")?.let { a -> put("labels", JSONArray((0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("name") })) }
                if (f.has("priority") && !f.isNull("priority")) put("priority", f.optInt("priority", 4))
                f.optJSONArray("reminders")?.optJSONObject(0)?.takeIf { it.optString("kind") == "relative" }?.let { put("remind_minutes_before", -it.optInt("offset_minutes")) }
            }
        }
        // Another project typed, or one taken away, stands; any other edit leaves the choice as it was.
        val was = e.said.source
        if (was.optBoolean("by_hand") || !o.str("project").orEmpty().equals(was.str("project").orEmpty(), true)) o.put("by_hand", true)
        return o.put("notes", e.said.notes).put("subtasks", JSONArray(titles(e)))
    }

    /** What the fields of a task have in common: a tap edits, Done ends it. */
    private fun edits(f: EditText) {
        f.setOnFocusChangeListener { _, on -> if (on) touched(false) }
        f.setOnEditorActionListener { _, _, _ -> unfocus(); true }
        f.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) = touched(true)
        })
    }

    private fun row(e: Entry): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.field_bg)
            setPadding(px(12f), px(10f), 0, px(10f))
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        find(e)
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
            show(e.said.tiles())
            onPlain = { e.parsed = null; e.tried = null; e.read(); touched(true) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) { e.read() }
            })
            edits(this)
        }
        if (e.into == null) column.addView(e.line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        else column.addView(text(e.into!!.title, R.color.text, 15f, 3).apply { setPadding(px(4f), px(4f), px(4f), px(4f)) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (e.said.source.str(Into.KEY) != null) whereTo(e, column)
        if (e.said.notes.isNotEmpty()) column.addView(text(e.said.notes, R.color.muted, 13f, 4), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = px(4f)
            topMargin = px(4f)
        })
        for (s in e.said.subs) column.addView(subRow(e, s, column), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        card.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(glyph(R.drawable.ic_x, R.color.muted, 11f).apply {
            contentDescription = "Remove"
            setOnClickListener {
                if (step == Step.LISTEN && !adding) {
                    glide()
                    drop(e)
                    touched(false)
                    settled()
                }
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
            edits(this)
        }
        e.subs.add(field)
        val there = e.into?.let { Into.has(it.items, title) } == true
        if (there) field.setTextColor(getColor(R.color.muted))
        row.addView(text(if (e.into == null) "\u2022" else if (there) "\u2713" else "+", if (there) R.color.muted else R.color.mauve, 14f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8f) })
        row.addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(4f) })
        if (there) row.addView(text("on it already", R.color.muted, 12f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        row.addView(glyph(R.drawable.ic_x, R.color.muted, 11f).apply {
            contentDescription = "Remove"
            setOnClickListener {
                if (step == Step.LISTEN && !adding) {
                    if (field.hasFocus()) unfocus()
                    e.subs.remove(field)
                    column.removeView(row)
                    // With nothing left to add to it, there is no need to name it.
                    if (e.into != null && e.subs.isEmpty()) drop(e)
                    touched(false)
                    settled()
                }
            }
        }, LinearLayout.LayoutParams(px(36f), px(36f)))
        return row
    }

    /** Reads what is not read yet, then keeps every task and has them sent. */
    private fun addAll() {
        val all = entries.filter { it.line.text.isNotBlank() }
        if (all.isEmpty()) return back()
        var left = all.size
        for (e in all) e.read {
            // Closed or started over meanwhile: nothing is added.
            if (--left == 0 && step == Step.THINK && !isFinishing && !isDestroyed) save(all)
        }
    }

    /** The tasks were added, for the log. */
    private var saved = false

    private fun save(all: List<Entry>) {
        val prefs = Prefs(this)
        val at = System.currentTimeMillis()
        // Counts up with each, so that a task is sent before its sub-tasks.
        var n = at
        for (e in all) {
            val text = e.line.text.toString().trim()
            val p = e.parsed?.takeIf { it.line == e.line.text.toString() }
            if (e.into != null) {
                n = under(e, p, n)
                continue
            }
            val add = Add(e.key, text, e.said.notes, LocalDate.now().toString(), clock(), p?.title, p?.fields, n++, null, base(e))
            Store.addAdd(this, add)
            note("added", "key" to e.key, "task" to plain(text, titles(e), e.said.notes), "project" to (add.task().projectId?.let { projects[it]?.name } ?: "Inbox"))
            // For "Last used", as quick add does.
            prefs.addedTo = add.task().projectId.orEmpty()
            // Where the task itself goes; unread, only the server knows.
            val project = p?.fields?.let { f -> f.str("project_id") ?: base(e).takeIf { f.str("sector") == null } }
            for (s in e.subs) {
                val sub = s.text.toString().trim()
                if (sub.isNotEmpty()) Store.addAdd(this, Add(UUID.randomUUID().toString(), sub, "", LocalDate.now().toString(), clock(), sub, JSONObject(), n++, Add.ID + e.key, project))
            }
        }
        saved = true
        TodayWidget.redrawAll(this)
        Sync.runAsync(this)
        SyncJob.soon(this)
        finish()
    }

    /** The open tasks as they are now. */
    private fun targets() = Into.targets(Store.snapshot(this), Store.adds(this).filter { it.refused == null }.map { it.task() }, Store.pending(this).mapTo(HashSet()) { it.id })

    /** Whether there is a task that [name] can stand for. */
    private fun there(name: String) = Into.find(name, targets).all.isNotEmpty()

    /** Which task [e] stands for, when it was said to be one to add to. */
    private fun find(e: Entry) {
        val name = e.said.source.str(Into.KEY) ?: return
        val found = Into.find(name, targets, recent, e.said.source.str("date"))
        val source = e.said.source
        fun settle() {
            val picked = source.str(Into.PICKED)
            e.into = if (picked == Into.NEW) null else targets.firstOrNull { it.id == picked } ?: found.all.firstOrNull()
            e.asks = picked == null && !found.clear
            // The likely ones, then, when they were asked for, others that are lists.
            val likely = found.all.take(3)
            e.options = if (e.asks) likely + null else if (!source.optBoolean(Into.OPEN)) emptyList() else {
                val more = targets.filter { it.items.isNotEmpty() && it !in likely }.sortedBy { recent.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                (listOfNotNull(e.into) + likely + more).distinct().take(6) + null
            }
        }
        settle()
        // Said by its number.
        val number = source.optInt(Into.PICK, 0)
        source.remove(Into.PICK)
        if (number in 1..e.options.size) {
            source.put(Into.PICKED, e.options[number - 1]?.id ?: Into.NEW)
            source.remove(Into.OPEN)
            settle()
        }
        if (e.options.isEmpty()) source.remove(Into.OPTIONS) else source.put(Into.OPTIONS, e.options.size)
    }

    /** Below the title of [e]: that it is a task there already, or a new one, to be changed with a tap; or the choice itself. */
    private fun whereTo(e: Entry, column: LinearLayout) {
        val to = e.into
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (e.options.isNotEmpty()) {
            box.addView(text("Add to which one?", R.color.muted, 13f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(4f); topMargin = px(2f) })
            e.options.forEachIndexed { i, t ->
                box.addView(choice(i + 1, t?.title ?: "New list", t?.projectId?.let { projects[it]?.name }, t === to) { into(e) { it.put(Into.PICKED, t?.id ?: Into.NEW).remove(Into.OPEN) } }, wide())
            }
        } else {
            val place = to?.projectId?.let { projects[it]?.name }
            val label = if (to == null) "New list" else "Adding to existing" + (place?.let { " \u00b7 $it" } ?: "")
            box.addView(text(label, R.color.mauve, 13f, 2).apply {
                setBackgroundResource(ripple())
                setPadding(px(4f), px(4f), px(8f), px(4f))
                contentDescription = "$label. Change"
                setOnClickListener { if (step == Step.LISTEN && !adding) into(e) { it.put(Into.OPEN, true) } }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            // What was said of day or priority goes to what is added; the task itself stays as it is.
            if (to != null) extra(e, to).joinToString(" ").takeIf { it.isNotEmpty() }?.let {
                box.addView(text("New items: $it", R.color.muted, 13f, 2), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(4f) })
            }
            if (to != null && to.items.isNotEmpty()) box.addView(
                text(if (to.items.size == 1) "1 item already there" else "${to.items.size} items already there", R.color.muted, 13f),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(4f); topMargin = px(2f) },
            )
        }
        column.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** What was said of day, priority or labels for the things added to [to]. The day that list is due says which one was meant, and is not theirs. */
    private fun extra(e: Entry, to: Into.Target): List<String> {
        val said = if (!thatDay(e, to)) e.said else said(JSONObject(e.said.source.toString()).apply { remove("date"); remove("when") }) ?: e.said
        return said.parts.filter { !it.startsWith("#") }
    }

    private fun thatDay(e: Entry, to: Into.Target) =
        to.day != null && e.said.source.str("date") == to.day && listOf("time", "repeat", "deadline").all { e.said.source.str(it).isNullOrBlank() }

    private fun wide() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6f) }

    private fun choice(number: Int, name: String, place: String?, on: Boolean, tap: () -> Unit): View {
        val v = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.popup_raised_bg)
            minimumHeight = px(42f)
            setPadding(px(12f), px(4f), px(8f), px(4f))
            isSelected = on
            setOnClickListener { if (step == Step.LISTEN && !adding) { Haptics.click(this@YapperActivity); tap() } }
        }
        v.addView(text("$number", R.color.mauve, 14f).apply { minWidth = px(20f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        v.addView(text(name, R.color.text, 14f, 2), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (place != null) v.addView(text(place, R.color.muted, 12f).apply { maxWidth = px(90f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(6f) })
        v.addView(if (on) glyph(R.drawable.ic_check, R.color.mauve, 3f) else View(this), LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginStart = px(4f) })
        return v
    }

    /** The choice for [e] was changed, or asked for, with a tap. */
    private fun into(e: Entry, change: (JSONObject) -> Unit) {
        val at = entries.indexOf(e)
        commit()
        if (kept.getOrNull(at) == null || entries.getOrNull(at) !== e) return
        kept = kept.mapIndexed { i, t -> if (i != at) t else said(JSONObject(t.source.toString()).also(change)) ?: t }
        note("list chosen", "said" to e.said.source.str(Into.KEY), "new" to (kept[at].source.str(Into.PICKED) == Into.NEW), "asked" to kept[at].source.optBoolean(Into.OPEN))
        formed = consumed to kept
        glide()
        lay(kept)
        later(0)
    }

    /** Puts the sub-tasks of [e] under the task they were said to go to; what is on it already is not added again. */
    private fun under(e: Entry, p: Parsed?, from: Long): Long {
        var n = from
        val was = e.into ?: return n
        val now = targets()
        // One that was waiting to be sent may have been, and then has another id.
        val to = now.firstOrNull { it.id == was.id } ?: now.firstOrNull { it.title == was.title && it.projectId == was.projectId }
        val items = titles(e).filter { !Into.has(was.items, it) }
        // Gone meanwhile: a new one of its name, rather than lose them.
        val parent = to?.id ?: UUID.randomUUID().toString().let { key ->
            if (items.isEmpty()) return n
            Store.addAdd(this, Add(key, was.title, "", LocalDate.now().toString(), clock(), was.title, JSONObject(), n++, null, was.projectId))
            Add.ID + key
        }
        val fields = p?.fields?.takeIf { !thatDay(e, was) }?.let { f -> JSONObject(f.toString()).apply { for (k in listOf("project_id", "sector", "links")) remove(k) } }
        val more = extra(e, was).joinToString(" ")
        items.forEachIndexed { i, item ->
            val key = UUID.randomUUID().toString()
            // Unread, the server reads the day from the line.
            val read = fields ?: JSONObject().takeIf { more.isEmpty() }
            Store.addAdd(this, Add(key, if (read == null) "$item $more" else item, if (i == 0) e.said.notes else "", LocalDate.now().toString(), clock(), item.takeIf { read != null }, read, n++, parent, was.projectId))
            note("added", "key" to key, "task" to plain(item, emptyList()), "to_existing" to true)
        }
        if (to != null) Prefs(this).let { it.yapperInto = listOf(to.id) + it.yapperInto }
        return n
    }

    // ---- Leaving ----------------------------------------------------------------------------

    /** Back, a swipe down or a tap outside: first the keyboard goes, then the microphone, with the list left as it is, then the pane. */
    private fun leave() {
        val typing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true else forming?.hasFocus() == true
        when {
            picker != null -> closePicker()
            step == Step.NOTE -> finish()
            typing -> { hideKeyboard(); unfocus() }
            step == Step.THINK || adding -> { awaiting = null; if (step == Step.THINK) back() }
            words.isBlank() && entries.isEmpty() -> finish()
            !paused -> pause()
            else -> finish()
        }
    }

    /** What [startOver] threw away, for as long as it can be had back. */
    private class Gone(val words: String, val kept: List<Said>, val consumed: String, val formed: Pair<String, List<Said>>?, val firms: Set<String>)

    private var gone: Gone? = null
    private val forget = Runnable {
        gone = null
        offer()
    }

    /** In the heading: Undo right after a Discard, else Discard when there is something to throw away. */
    private fun offer() {
        val some = step != Step.NOTE && (words.isNotBlank() || entries.isNotEmpty())
        undo.visibility = if (gone != null) View.VISIBLE else View.GONE
        discard.visibility = if (gone == null && some) View.VISIBLE else View.GONE
    }

    /** Throws away all that was said and made of it, and listens anew; [takeBack] undoes it for a moment. */
    private fun startOver() {
        note("discarded", "words" to words, "list" to plain(entries.map { it.said }))
        listener?.close()
        hideKeyboard()
        awaiting = null
        if (changed) commit()
        gone = Gone(words, kept, consumed, formed, firms.toSet())
        reset("", emptyList(), "", null, emptySet())
        main.removeCallbacks(forget)
        main.postDelayed(forget, UNDO_MS)
        glide()
        begin()
    }

    /** Back to where Discard was tapped; what was said since goes. */
    private fun takeBack() {
        val g = gone ?: return
        note("discard undone")
        gone = null
        main.removeCallbacks(forget)
        listener?.close()
        hideKeyboard()
        awaiting = null
        reset(g.words, g.kept, g.consumed, g.formed, g.firms)
        begin()
    }

    private fun reset(words: String, kept: List<Said>, consumed: String, formed: Pair<String, List<Said>>?, firms: Set<String>) {
        this.words = words
        this.kept = kept
        this.consumed = consumed
        this.formed = formed
        this.firms.clear()
        this.firms.addAll(firms)
        round++
        asking = null
        changed = false
        missed = 0
        doubt.clear()
    }

    private companion object {
        const val UNDO_MS = 5_000L
        /** Keys at rest this long: what was typed is taken in. */
        const val TYPING_MS = 900L
        const val FAILED = "failed"
    }
}
