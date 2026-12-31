package io.github.titandrive.otterdo

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/** A card at the bottom of the screen over the dimmed home screen; a tap outside it closes. */
abstract class SheetActivity : Activity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Everything in sp follows, whether a layout or the code says so.
        val size = Prefs(base).fontSize
        if (size != 100) applyOverrideConfiguration(Configuration().apply { fontScale = base.resources.configuration.fontScale * size / 100f })
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        Theme.apply(this)
        super.onCreate(savedInstanceState)
        // Not when it is only redrawn.
        if (savedInstanceState != null) return
        val now = SystemClock.uptimeMillis()
        val before = latest?.get()
        twice = before != null && now - latestAt < TWICE_MS && !before.isFinishing && before.javaClass == javaClass &&
            before.intent.getStringExtra(TaskActivity.ID) == intent.getStringExtra(TaskActivity.ID)
        if (twice) {
            finish()
            return
        }
        latest = WeakReference(this)
        latestAt = now
        Haptics.opened(this)
    }

    /**
     * The same pane is opening already: a second tap got in before it was there, as the first one
     * after an update takes a moment. This one closes unseen and unfelt, and sets nothing up.
     */
    protected var twice = false
        private set

    private companion object {
        const val TWICE_MS = 1000L
        var latest: WeakReference<SheetActivity>? = null
        var latestAt = 0L
    }

    private var downX = 0f
    private var downY = 0f
    /** The finger that is down was felt already, by a long press: letting go is no tap. */
    protected var held = false

    /** Every tap on something with a tap of its own is felt; not a scroll, nor the tap outside that closes the pane. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = false
                downX = e.rawX
                downY = e.rawY
            }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                if (!held && abs(e.rawX - downX) < slop && abs(e.rawY - downY) < slop) {
                    val v = Haptics.target(window.decorView, e.rawX, e.rawY)
                    if (v != null && v.isEnabled && v.hasOnClickListeners() && v.id != R.id.scrim) Haptics.click(this)
                }
            }
        }
        return super.dispatchTouchEvent(e)
    }

    protected fun sheet(layout: Int) {
        Live.apply(this)
        setContentView(layout)
        Fonts.lay(this)
        val scrim = findViewById<View>(R.id.scrim)
        scrim.setOnClickListener { finish() }
        // Keep the card above the navigation bar and the keyboard.
        scrim.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            v.setPadding(0, 0, 0, bottom)
            insets
        }
    }

    /**
     * Makes [grip] (the pill and the strip around it) drag [sheet]: the sheet follows the finger
     * down, and let go a quarter of the way or with a flick it slides off and [down] runs; let go
     * short of that it settles back. A drag up runs [up], a touch without a drag runs [tap].
     */
    @SuppressLint("ClickableViewAccessibility")
    protected fun drag(grip: View, sheet: View, down: () -> Unit, up: (() -> Unit)? = null, tap: (() -> Unit)? = null) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var from = 0f
        var dragging = false
        var lastY = 0f
        var lastAt = 0L
        var speed = 0f
        grip.setOnTouchListener { _, e ->
            // Screen coordinates: the grip moves with the sheet it drags.
            val y = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheet.animate().cancel()
                    from = y - sheet.translationY
                    dragging = false
                    lastY = y
                    lastAt = e.eventTime
                    speed = 0f
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(y - from) > slop) dragging = true
                    if (dragging) sheet.translationY = maxOf(0f, y - from)
                    if (e.eventTime > lastAt) {
                        speed = (y - lastY) / (e.eventTime - lastAt)
                        lastY = y
                        lastAt = e.eventTime
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val moved = y - from
                    val settle = { sheet.animate().translationY(0f).setDuration(160).start() }
                    when {
                        e.actionMasked == MotionEvent.ACTION_CANCEL -> settle()
                        !dragging -> tap?.invoke()
                        // Pixels a millisecond: a flick down, or a quarter of the sheet.
                        moved > sheet.height * 0.25f || (moved > 0 && speed > 0.9f * resources.displayMetrics.density) ->
                            sheet.animate().translationY(sheet.height.toFloat() + px(16f)).setDuration(140).withEndAction { down() }.start()
                        moved < -px(20f) && up != null -> {
                            settle()
                            up()
                        }
                        else -> settle()
                    }
                }
            }
            true
        }
    }

    protected val mono: Typeface by lazy { Fonts.face(this) }

    protected fun px(dp: Float): Int = (dp * resources.displayMetrics.density).roundToInt()

    protected fun text(text: CharSequence, color: Int, sp: Float, lines: Int = 1): TextView = TextView(this).apply {
        this.text = text
        setTextColor(getColor(color))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = mono
        includeFontPadding = false
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }

    /** An icon in the colour [tint], drawn [inset] dp inside its box. */
    protected fun glyph(icon: Int, tint: Int, inset: Float = 0f): ImageView = ImageView(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(getColor(tint))
        px(inset).let { setPadding(it, it, it, it) }
    }

    protected fun ripple(): Int = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
}

/**
 * The header's menu, for the widget whose header was tapped: which list it shows (Today, Upcoming,
 * the Inbox), which projects and labels of it, then the list in the app, a refresh, the settings,
 * and when the data is from. A choice is saved and drawn at once; picking a list closes the menu,
 * ticking projects and labels leaves it open for more.
 */
class MenuActivity : SheetActivity() {
    private lateinit var prefs: Prefs
    private lateinit var items: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var font: Typeface
    private var widget = AppWidgetManager.INVALID_APPWIDGET_ID
    private var spec = ViewSpec()
    private var projectsOpen = false
    private var labelsOpen = false
    private var pickOpen = false
    /** Which filter of an issues widget is open, by its name: one at a time. */
    private var filterOpen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (twice) return
        sheet(R.layout.activity_menu)
        prefs = Prefs(this)
        items = findViewById(R.id.items)
        scroll = findViewById(R.id.sheet)
        font = mono
        widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widget == AppWidgetManager.INVALID_APPWIDGET_ID) widget = Lists.firstWidget(this)
        if (intent.getBooleanExtra(HABITS, false)) return habits()
        if (intent.getBooleanExtra(ISSUES, false)) return issues()
        spec = prefs.view(widget)
        // A project or label that is gone would narrow the list to nothing, unseen: it is unticked.
        Store.snapshot(this)?.let { s ->
            val kept = spec.copy(
                projects = spec.projects.filterTo(LinkedHashSet()) { it == ViewSpec.NO_PROJECT || s.projects[it]?.archived == false },
                labels = spec.labels.filterTo(LinkedHashSet()) { it == ViewSpec.NO_LABEL || it in s.labels },
            )
            if (kept != spec) set(kept)
        }
        render()
    }

    /** The menu of a habits widget: how it shows them, then what every menu ends with. */
    private fun habits() {
        val at = scroll.scrollY
        items.removeAllViews()
        items.addView(words(getString(R.string.menu_layout), R.color.muted, 12f).apply { setPadding(dp(16f), dp(8f), dp(16f), dp(6f)) })
        for ((rings, icon, name) in listOf(Triple(false, R.drawable.ic_lines, R.string.menu_days), Triple(true, R.drawable.ic_ring, R.string.menu_rings))) {
            row(icon, R.color.subtext1, getString(name), inset = 2f, ticked = prefs.habitRings(widget) == rings) {
                prefs.setHabitRings(widget, rings)
                HabitWidget.redrawAll(this)
                finish()
            }
        }
        val all = Habits.list(this).orEmpty()
        if (all.isNotEmpty()) rule()
        if (!prefs.habitRings(widget)) {
            if (all.isEmpty()) rule()
            row(R.drawable.ic_sun, R.color.subtext1, getString(R.string.menu_parts), ticked = prefs.habitParts(widget)) {
                prefs.setHabitParts(widget, !prefs.habitParts(widget))
                HabitWidget.redrawAll(this)
                habits()
            }
        }
        pick(R.string.menu_habits, R.drawable.ic_habit, all.map { Choice(it.id, it.title.ifBlank { getString(R.string.habit) }, R.drawable.ic_ring, Palette.nearest(it.color)) }, HabitWidget::redrawAll) { habits() }
        rule()
        row(0, 0, getString(R.string.menu_open, getString(R.string.habits))) { OpenTodo.open(this, "/habits"); finish() }
        foot()
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** The menu of an issues widget: which repositories and issues it shows, and in which order. */
    private fun issues() {
        val at = scroll.scrollY
        items.removeAllViews()
        val rows = IssueWidget.all(this).orEmpty()
        val repos = IssueRepos.all(this)
        pick(R.string.menu_repos, R.drawable.ic_repo, repos.map { (r, name) -> Choice(r.id, name, if (r.provider == "github") R.drawable.ic_github else R.drawable.ic_repo, R.color.muted) }, IssueWidget::redrawAll) { issues() }
        filters()
        rule()
        row(0, 0, getString(R.string.menu_open, getString(R.string.issues))) { OpenTodo.open(this, IssueWidget.path(rows)); finish() }
        foot()
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** A row for each filter of an issues widget, which opens to what there is to pick. */
    private fun filters() {
        val f = prefs.issueFilter(widget)
        fun set(new: IssueFilter) {
            prefs.setIssueFilter(widget, new)
            IssueWidget.redrawAll(this)
            issues()
        }
        /** Whether it is open. */
        fun head(title: Int, icon: Int, note: String): Boolean {
            row(icon, R.color.subtext1, getString(title), arrow = filterOpen == title, note = note) {
                filterOpen = if (filterOpen == title) 0 else title
                pickOpen = false
                issues()
            }
            return filterOpen == title
        }
        fun <T> one(title: Int, icon: Int, all: List<T>, now: T, name: (T) -> String, pick: (T) -> IssueFilter) {
            if (head(title, icon, name(now))) for (c in all) row(0, 0, name(c), indent = true, ticked = c == now) {
                filterOpen = 0
                set(pick(c))
            }
        }
        val labels = IssueWidget.labels(this, widget)
        fun some(title: Int, icon: Int, now: Set<String>, none: Int, pick: (Set<String>) -> IssueFilter) {
            if (labels.isNotEmpty() && head(title, icon, IssueFilter.labels(this, labels, now, none))) for ((id, name) in labels) row(0, 0, name, indent = true, ticked = id in now) { set(pick(toggle(now, id))) }
        }
        some(R.string.issues_only, R.drawable.ic_tag, f.only, R.string.issues_any) { f.copy(only = it) }
        some(R.string.issues_not, R.drawable.ic_eye_off, f.not, R.string.issues_none) { f.copy(not = it) }
        one(R.string.issues_added, R.drawable.ic_cal, IssueFilter.DAYS, f.days, { IssueFilter.days(this, it) }) { f.copy(days = it) }
        one(R.string.issues_sort, R.drawable.ic_lines, IssueFilter.Sort.entries.toList(), f.sort, { IssueFilter.sort(this, it) }) { f.copy(sort = it) }
        one(R.string.issues_max, R.drawable.ic_hash, IssueFilter.MAX, f.max, { IssueFilter.max(this, it) }) { f.copy(max = it) }
    }

    private class Choice(val id: String, val name: String, val icon: Int, val tint: Int)

    /** A row that opens to tick which of [all] this widget shows. [again] draws the menu anew. */
    private fun pick(title: Int, icon: Int, all: List<Choice>, redraw: (android.content.Context) -> Unit, again: () -> Unit) {
        if (all.isEmpty()) return
        // Repositories are kept in lower case ([IssueRepos.id]); a habit's id is as it is.
        val hidden = prefs.hidden(widget).let { h -> if (intent.getBooleanExtra(ISSUES, false)) h.mapTo(HashSet()) { IssueRepos.id(it) } else h }
        fun hide(ids: Set<String>) {
            prefs.setHidden(widget, ids)
            redraw(this)
            again()
        }
        val shown = all.count { it.id !in hidden }
        row(icon, R.color.subtext1, getString(title), arrow = pickOpen, note = if (shown == all.size) getString(R.string.menu_all) else getString(R.string.menu_some, shown, all.size)) {
            pickOpen = !pickOpen
            filterOpen = 0
            again()
        }
        if (!pickOpen) return
        val every = shown == all.size
        row(0, 0, getString(if (every) R.string.menu_none else R.string.menu_every), indent = true, act = true) { hide(if (every) all.mapTo(HashSet()) { it.id } else emptySet()) }
        for (c in all) row(c.icon, c.tint, c.name, inset = 3f, indent = true, ticked = c.id !in hidden) { hide(toggle(hidden, c.id)) }
    }

    /** Refresh, the settings and when the data is from. [of] is the widget the settings show. */
    private fun foot() {
        if (!Prefs(this).live) row(0, 0, getString(R.string.menu_refresh)) { TodayWidget.refresh(this); finish() }
        row(0, 0, getString(R.string.menu_settings)) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
            finish()
        }
        items.addView(words(Status.line(this), R.color.muted, 11.5f).apply {
            maxLines = 4
            setPadding(dp(16f), dp(6f), dp(16f), dp(8f))
        })
    }

    companion object {
        /** The menu is for a habits widget. */
        const val HABITS = "habits"
        /** The menu is for an issues widget. */
        const val ISSUES = "issues"
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun set(next: ViewSpec) {
        spec = next
        prefs.setView(widget, next)
        TodayWidget.redrawAll(this)
    }

    private fun words(text: String, color: Int, sp: Float) = TextView(this).apply {
        this.text = text
        setTextColor(getColor(color))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = font
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun image(icon: Int, tint: Int, inset: Float = 0f) = ImageView(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(getColor(tint))
        dp(inset).let { setPadding(it, it, it, it) }
    }

    /** One row: an icon, words, then on the right a note, a tick or an arrow. */
    private fun row(icon: Int, tint: Int, text: String, inset: Float = 0f, indent: Boolean = false, note: String? = null, ticked: Boolean = false, arrow: Boolean? = null, act: Boolean = false, tap: () -> Unit) {
        val ripple = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(if (indent) 30f else 16f), 0, dp(14f), 0)
            setBackgroundResource(ripple)
            setOnClickListener { tap() }
        }
        if (icon != 0) r.addView(image(icon, tint, inset), LinearLayout.LayoutParams(dp(24f), dp(24f)))
        r.addView(words(text, if (act || (ticked && arrow == null)) R.color.mauve else R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(if (icon != 0) 14f else 0f) })
        if (note != null) r.addView(words(note, R.color.muted, 13f).apply { maxWidth = dp(150f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
        when {
            arrow != null -> r.addView(image(R.drawable.ic_chevron_down, R.color.muted).apply { rotation = if (arrow) 180f else 0f }, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(4f) })
            ticked -> r.addView(image(R.drawable.ic_check, R.color.mauve), LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(8f) })
            else -> r.addView(View(this), LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(8f) })
        }
        items.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)))
    }

    private fun rule() {
        items.addView(View(this).apply { setBackgroundColor(getColor(R.color.surface0)) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1f)).apply {
            topMargin = dp(6f)
            bottomMargin = dp(6f)
        })
    }

    /** What a narrowing row says on its right: All, the one name, or how many. */
    private fun summary(picked: Set<String>, name: (String) -> String?): String = when (picked.size) {
        0 -> getString(R.string.menu_all)
        1 -> name(picked.first()) ?: "1"
        else -> picked.size.toString()
    }

    private fun toggle(set: Set<String>, id: String): Set<String> = if (id in set) set - id else set + id

    private fun render() {
        val at = scroll.scrollY
        items.removeAllViews()
        val snapshot = Store.snapshot(this)

        items.addView(words(getString(R.string.menu_show), R.color.muted, 12f).apply { setPadding(dp(16f), dp(8f), dp(16f), dp(6f)) })
        for ((kind, icon, tint) in listOf(
            Triple(ViewSpec.TODAY, R.drawable.ic_cal, R.color.green),
            Triple(ViewSpec.UPCOMING, R.drawable.ic_upcoming, R.color.mauve),
            Triple(ViewSpec.INBOX, R.drawable.ic_inbox, R.color.blue),
        )) {
            val count = if (snapshot == null) null else Lists.rows(this, spec.copy(kind = kind)).open().toString()
            row(icon, tint, Lists.name(this, kind), inset = if (kind == ViewSpec.INBOX) 2.5f else 0f, note = count, ticked = spec.kind == kind) {
                set(spec.copy(kind = kind))
                finish()
            }
        }

        if (snapshot != null) {
            val projects = ProjectOrder.sorted(this, snapshot.projects.values.filter { !it.archived })
            val labels = snapshot.labels.values.sortedBy { it.name.lowercase() }
            rule()
            // Every Inbox task is without a project, so there is nothing to pick there.
            if (spec.kind != ViewSpec.INBOX) {
                row(R.drawable.ic_hash, R.color.subtext1, getString(R.string.menu_projects), inset = 4.5f, arrow = projectsOpen,
                    note = summary(spec.projects) { if (it == ViewSpec.NO_PROJECT) getString(R.string.no_project) else snapshot.projects[it]?.name }) {
                    projectsOpen = !projectsOpen
                    render()
                }
                if (projectsOpen) {
                    row(0, 0, getString(R.string.menu_all), indent = true, ticked = spec.projects.isEmpty()) { set(spec.copy(projects = emptySet())); render() }
                    row(R.drawable.ic_inbox, R.color.muted, getString(R.string.no_project), inset = 2.5f, indent = true, ticked = ViewSpec.NO_PROJECT in spec.projects) {
                        set(spec.copy(projects = toggle(spec.projects, ViewSpec.NO_PROJECT))); render()
                    }
                    for (p in projects) row(R.drawable.ic_hash, Palette.nearest(p.color), p.name, inset = 4.5f, indent = true, ticked = p.id in spec.projects) {
                        set(spec.copy(projects = toggle(spec.projects, p.id))); render()
                    }
                }
            }
            if (labels.isNotEmpty()) {
                row(R.drawable.ic_tag, R.color.subtext1, getString(R.string.menu_labels), arrow = labelsOpen, note = summary(spec.labels) { if (it == ViewSpec.NO_LABEL) getString(R.string.no_label) else snapshot.labels[it]?.name }) {
                    labelsOpen = !labelsOpen
                    render()
                }
                if (labelsOpen) {
                    row(0, 0, getString(R.string.menu_all), indent = true, ticked = spec.labels.isEmpty()) { set(spec.copy(labels = emptySet())); render() }
                    row(R.drawable.ic_none, R.color.muted, getString(R.string.no_label), indent = true, ticked = ViewSpec.NO_LABEL in spec.labels) {
                        set(spec.copy(labels = toggle(spec.labels, ViewSpec.NO_LABEL))); render()
                    }
                    for (l in labels) row(R.drawable.ic_tag, Palette.nearest(l.color), l.name, indent = true, ticked = l.id in spec.labels) {
                        set(spec.copy(labels = toggle(spec.labels, l.id))); render()
                    }
                }
            }
        }

        val inbox = spec.kind == ViewSpec.INBOX && prefs.inboxDated
        if (inbox) row(R.drawable.ic_cal, R.color.subtext1, getString(R.string.menu_no_date), ticked = spec.noDate) {
            set(spec.copy(noDate = !spec.noDate)); render()
        }

        // Says what a tap does. An Inbox with dated tasks has no habits anyway.
        if (snapshot != null && !inbox) row(if (spec.hideHabits) R.drawable.ic_eye else R.drawable.ic_eye_off, R.color.subtext1, getString(if (spec.hideHabits) R.string.menu_show_habits else R.string.menu_hide_habits)) {
            set(spec.copy(hideHabits = !spec.hideHabits)); render()
        }

        if (spec.kind == ViewSpec.TODAY) row(R.drawable.ic_sun, R.color.subtext1, getString(R.string.menu_parts), ticked = spec.parts) {
            set(spec.copy(parts = !spec.parts)); render()
        }

        // The Inbox is not by day.
        if (spec.kind != ViewSpec.INBOX) row(R.drawable.ic_clock, R.color.subtext1, getString(R.string.menu_untimed), ticked = spec.untimedFirst) {
            set(spec.copy(untimedFirst = !spec.untimedFirst)); render()
        }

        rule()
        row(0, 0, getString(R.string.menu_open, Lists.name(this, spec.kind))) { OpenTodo.open(this, spec.path); finish() }
        foot()
        scroll.post { scroll.scrollTo(0, at) }
    }
}

/** When the tasks were last fetched and whether the last try failed, in one line. */
object Status {
    fun line(context: android.content.Context): String {
        val prefs = Prefs(context)
        if (!prefs.configured) return context.getString(R.string.status_never)
        val at = prefs.lastSync
        val fetched = if (at == 0L) "Not refreshed yet." else {
            val d = Date(at)
            "Last refreshed " + DateFormat.getMediumDateFormat(context).format(d) + " " + DateFormat.getTimeFormat(context).format(d) + "."
        }
        val waiting = Store.adds(context).count { it.refused == null }.let { if (it == 0) "" else context.resources.getQuantityString(R.plurals.status_waiting, it, it) + " " }
        return waiting + (prefs.lastError?.let { "$fetched $it" } ?: fetched)
    }
}
