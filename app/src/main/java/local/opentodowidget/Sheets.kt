package local.opentodowidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Date
import kotlin.math.roundToInt

/** A card at the bottom of the screen over the dimmed home screen; a tap outside it closes. */
abstract class SheetActivity : Activity() {
    protected fun sheet(layout: Int) {
        Live.apply(this)
        setContentView(layout)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sheet(R.layout.activity_menu)
        prefs = Prefs(this)
        items = findViewById(R.id.items)
        scroll = findViewById(R.id.sheet)
        font = resources.getFont(R.font.jetbrains_mono)
        widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widget == AppWidgetManager.INVALID_APPWIDGET_ID) widget = Lists.firstWidget(this)
        spec = prefs.view(widget)
        // A project or label that is gone would narrow the list to nothing, unseen: it is unticked.
        Store.snapshot(this)?.let { s ->
            val kept = spec.copy(
                projects = spec.projects.filterTo(LinkedHashSet()) { it == ViewSpec.NO_PROJECT || s.projects[it]?.archived == false },
                labels = spec.labels.filterTo(LinkedHashSet()) { it in s.labels },
            )
            if (kept != spec) set(kept)
        }
        render()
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
    private fun row(icon: Int, tint: Int, text: String, inset: Float = 0f, indent: Boolean = false, note: String? = null, ticked: Boolean = false, arrow: Boolean? = null, tap: () -> Unit) {
        val ripple = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(if (indent) 30f else 16f), 0, dp(14f), 0)
            setBackgroundResource(ripple)
            setOnClickListener { tap() }
        }
        if (icon != 0) r.addView(image(icon, tint, inset), LinearLayout.LayoutParams(dp(24f), dp(24f)))
        r.addView(words(text, if (ticked && arrow == null) R.color.mauve else R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(if (icon != 0) 14f else 0f) })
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
            val count = if (snapshot == null) null else Lists.rows(this, spec.copy(kind = kind)).size.toString()
            row(icon, tint, Lists.name(this, kind), inset = if (kind == ViewSpec.INBOX) 2.5f else 0f, note = count, ticked = spec.kind == kind) {
                set(spec.copy(kind = kind))
                finish()
            }
        }

        if (snapshot != null) {
            val projects = snapshot.projects.values.filter { !it.archived }.sortedBy { it.name.lowercase() }
            val labels = snapshot.labels.values.sortedBy { it.name.lowercase() }
            if (spec.kind != ViewSpec.INBOX || labels.isNotEmpty()) rule()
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
                row(R.drawable.ic_tag, R.color.subtext1, getString(R.string.menu_labels), arrow = labelsOpen, note = summary(spec.labels) { snapshot.labels[it]?.name }) {
                    labelsOpen = !labelsOpen
                    render()
                }
                if (labelsOpen) {
                    row(0, 0, getString(R.string.menu_all), indent = true, ticked = spec.labels.isEmpty()) { set(spec.copy(labels = emptySet())); render() }
                    for (l in labels) row(R.drawable.ic_tag, Palette.nearest(l.color), l.name, indent = true, ticked = l.id in spec.labels) {
                        set(spec.copy(labels = toggle(spec.labels, l.id))); render()
                    }
                }
            }
        }

        rule()
        row(0, 0, getString(R.string.menu_open, Lists.name(this, spec.kind))) { OpenTodo.open(this, spec.path); finish() }
        row(0, 0, getString(R.string.menu_refresh)) { TodayWidget.refresh(this); finish() }
        row(0, 0, getString(R.string.menu_settings)) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
            finish()
        }
        items.addView(words(Status.line(this), R.color.muted, 11.5f).apply {
            maxLines = 4
            setPadding(dp(16f), dp(6f), dp(16f), dp(8f))
        })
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
        val waiting = Store.adds(context).size.let { if (it == 0) "" else context.resources.getQuantityString(R.plurals.status_waiting, it, it) + " " }
        return waiting + (prefs.lastError?.let { "$fetched $it" } ?: fetched)
    }
}
