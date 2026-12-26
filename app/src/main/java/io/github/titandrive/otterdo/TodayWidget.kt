package io.github.titandrive.otterdo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import android.text.SpannableString
import android.text.style.StrikethroughSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The list widget: a header (the list's name and its menu, refresh, add) over a scrolling list of
 * tasks. Each widget lists what its menu was set to: Today, Upcoming or the Inbox, all of it or
 * only some projects and labels.
 */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        draw(context, manager, ids)
        manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
        SyncJob.schedule(context)
    }

    /** Resized: the "all done" screen has a shape for a low widget. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) =
        draw(context, manager, intArrayOf(id))

    override fun onEnabled(context: Context) {
        SyncJob.schedule(context)
        if (Prefs(context).configured) SyncJob.soon(context)
    }

    override fun onDisabled(context: Context) = SyncJob.cancel(context)

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = Prefs(context)
        ids.forEach { prefs.forgetView(it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) refresh(context, goAsync()) else super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_REFRESH = "io.github.titandrive.otterdo.REFRESH"

        private fun ids(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))

        /** Redraws every widget's header and reloads its rows from the cache. */
        fun redrawAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = ids(context, manager)
            if (ids.isEmpty()) return
            draw(context, manager, ids)
            manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
        }

        /**
         * A refresh asked for by hand: the spinner shows until it ends. [pending] keeps the process
         * alive for a broadcast; the job is the fallback should the process be stopped anyway.
         */
        fun refresh(context: Context, pending: PendingResult? = null) {
            val app = context.applicationContext
            Sync.busy = true
            val manager = AppWidgetManager.getInstance(app)
            draw(app, manager, ids(app, manager))
            Sync.runAsync(app) { pending?.finish() }
            SyncJob.soon(app)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) manager.updateAppWidget(id, frame(context, id))
        }

        /** An empty Today is one that was finished: all of Today, with something ticked today, here or on another device. */
        private fun finished(context: Context, prefs: Prefs, spec: ViewSpec): Boolean =
            prefs.configured && spec.kind == ViewSpec.TODAY && !spec.filtered && Store.snapshot(context) != null &&
                AllDone.on(LocalDate.now(), ZoneId.systemDefault(), Store.pending(context).map { it.at } + prefs.lastFinished)

        /** Too low for the otter over its lines. A launcher that does not say how high the widget is gets the full one. */
        private fun low(context: Context, id: Int): Boolean {
            val upright = context.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val height = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
                .getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            return height in 1 until 230
        }

        /** The widget without its rows: background, header and its taps, and what an empty list says. */
        fun frame(context: Context, id: Int): RemoteViews {
            val prefs = Prefs(context)
            val error = prefs.lastError
            val spec = prefs.view(id)
            val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            run {
                val v = RemoteViews(context.packageName, R.layout.widget_today)
                // The background's colour carries the opacity itself: a tint laid over the picture's own
                // alpha was drawn solid. Before Android 12 there is no tint, and the picture's alpha does it.
                val alpha = prefs.opacity * 255 / 100
                // Fully transparent is no background at all, whatever the launcher makes of a clear one.
                v.setViewVisibility(R.id.background, if (alpha == 0) View.INVISIBLE else View.VISIBLE)
                val back = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Theme.both(context, R.color.base) else null
                android.util.Log.i("Otterdo", "widget: background %d%%, light %08x, dark %08x".format(prefs.opacity, back?.first ?: 0, back?.second ?: 0))
                if (back != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    fun faded(c: Int) = android.content.res.ColorStateList.valueOf((c and 0x00ffffff) or (alpha shl 24))
                    v.setInt(R.id.background, "setImageAlpha", 255)
                    v.setColorStateList(R.id.background, "setImageTintList", faded(back.first), faded(back.second))
                } else {
                    v.setInt(R.id.background, "setImageAlpha", alpha)
                }
                // The colours the layout names, said again: the launcher draws this and knows no theme.
                v.textColor(context, R.id.title, R.color.mauve)
                v.tint(context, R.id.chevron, R.color.mauve)
                v.paint(context, R.id.refresh_busy, "setIndeterminateTintList", R.color.mauve)
                v.tint(context, R.id.open, R.color.mauve)
                v.tint(context, R.id.add, R.color.mauve)
                v.tint(context, R.id.yapper, R.color.mauve)
                v.textColor(context, R.id.empty_text, R.color.subtext1)
                for (line in listOf(R.id.done_title, R.id.done_low_title)) v.textColor(context, line, R.color.text)
                for (line in listOf(R.id.done_note, R.id.done_low_note)) v.textColor(context, line, R.color.subtext1)

                // One adapter per widget: the data Uri makes the intents distinct.
                val rows = Intent(context, RowsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                rows.data = Uri.parse(rows.toUri(Intent.URI_INTENT_SCHEME))
                v.setRemoteAdapter(R.id.list, rows)
                v.setTextViewText(R.id.title, Lists.title(context, spec))
                v.setEmptyView(R.id.list, R.id.empty)
                v.setPendingIntentTemplate(R.id.list, RowAction.template(context))

                val done = finished(context, prefs, spec)
                val low = low(context, id)
                v.setViewVisibility(R.id.empty_text, if (done) View.GONE else View.VISIBLE)
                v.setViewVisibility(R.id.done, if (done && !low) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.done_low, if (done && low) View.VISIBLE else View.GONE)
                for (art in listOf(R.id.done_art, R.id.done_low_art)) {
                    v.removeAllViews(art)
                    val shown = done && prefs.otter != AllDone.NONE
                    v.setViewVisibility(art, if (shown) View.VISIBLE else View.GONE)
                    if (shown) v.addView(art, AllDone.otter(context, prefs.otter))
                }
                val (line, note) = AllDone.saying(LocalDate.now())
                for (t in listOf(R.id.done_title, R.id.done_low_title)) v.setTextViewText(t, line)
                for (t in listOf(R.id.done_note, R.id.done_low_note)) v.setTextViewText(t, note)
                v.setTextViewText(
                    R.id.empty_text,
                    when {
                        !prefs.configured -> context.getString(R.string.not_set_up)
                        Store.snapshot(context) == null && error != null -> error
                        Store.snapshot(context) == null -> ""
                        spec.filtered -> context.getString(R.string.empty_filtered)
                        spec.kind == ViewSpec.UPCOMING -> context.getString(R.string.empty_upcoming)
                        spec.kind == ViewSpec.INBOX -> context.getString(R.string.empty_inbox)
                        else -> context.getString(R.string.empty_today)
                    },
                )
                val settings = PendingIntent.getActivity(context, 1, Intent(context, SettingsActivity::class.java), immutable)
                // OpenTodo at the list this widget shows.
                val opentodo = RowAction.app(context, spec.path)
                v.setOnClickPendingIntent(R.id.open, opentodo)
                v.setOnClickPendingIntent(
                    R.id.empty,
                    if (prefs.configured && Store.snapshot(context) != null) opentodo else settings,
                )
                // The menu is told which widget it is for; the data Uri keeps one widget's intent from replacing another's.
                val menu = Intent(context, MenuActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).setData(Uri.parse("widget:$id"))
                v.setOnClickPendingIntent(R.id.heading, PendingIntent.getActivity(context, 2, menu, immutable))
                v.setOnClickPendingIntent(
                    R.id.add,
                    if (prefs.configured) PendingIntent.getActivity(context, 3, Intent(context, AddActivity::class.java), immutable) else settings,
                )
                v.setOnClickPendingIntent(
                    R.id.yapper,
                    if (prefs.configured) PendingIntent.getActivity(context, 6, Intent(context, YapperActivity::class.java), immutable) else settings,
                )
                v.setOnClickPendingIntent(R.id.refresh, RowAction.refresh(context))
                // Live updates refresh by themselves: no button for it.
                v.setViewVisibility(R.id.refresh, if (prefs.live) View.GONE else View.VISIBLE)
                v.setViewVisibility(R.id.refresh_icon, if (Sync.busy) View.GONE else View.VISIBLE)
                v.setViewVisibility(R.id.refresh_busy, if (Sync.busy) View.VISIBLE else View.GONE)
                // A refresh that failed turns the button red; the reason is in the app.
                v.tint(context, R.id.refresh_icon, if (error != null) R.color.red else R.color.mauve)
                return v
            }
        }
    }
}

/**
 * Colours by resource where the platform allows (Android 12), so a widget follows light and dark
 * without a redraw; with a theme chosen ([Theme.pair]), by its value for light and for dark.
 */
internal fun RemoteViews.tint(context: Context, view: Int, color: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) paint(context, view, "setImageTintList", color)
    else setInt(view, "setColorFilter", context.getColor(color))
}

/** A tint given through [method], which takes a list of colours. Android 12 and later; before it the layout's colour stands. */
internal fun RemoteViews.paint(context: Context, view: Int, method: String, color: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val pair = Theme.pair(context, color)
    if (pair == null) setColorStateList(view, method, color)
    else setColorStateList(view, method, android.content.res.ColorStateList.valueOf(pair.first), android.content.res.ColorStateList.valueOf(pair.second))
}

internal fun RemoteViews.textColor(context: Context, view: Int, color: Int) = ink(context, view, "setTextColor", color)

/** A colour given through [method], which takes one colour. */
internal fun RemoteViews.ink(context: Context, view: Int, method: String, color: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        setInt(view, method, context.getColor(color))
        return
    }
    val pair = Theme.pair(context, color)
    if (pair == null) setColor(view, method, color) else setColorInt(view, method, pair.first, pair.second)
}

class RowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        RowsFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))
}

/** The widget's rows, read from the cache each time the launcher is told the data changed. */
class RowsFactory(private val context: Context, private val widget: Int) : RemoteViewsService.RemoteViewsFactory {
    /** Each a [Row], or a String: the [Row.group] whose heading stands there. */
    private var rows: List<Any> = emptyList()
    private var today: LocalDate = LocalDate.now()

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        today = LocalDate.now()
        val out = ArrayList<Any>()
        var group: String? = null
        for (r in Lists.rows(context, widget)) {
            if (r.group != null && r.group != group) out.add(r.group)
            group = r.group
            out.add(r)
        }
        rows = out
    }

    override fun getCount(): Int = rows.size
    override fun getItemId(position: Int): Long = when (val r = rows.getOrNull(position)) {
        is Row -> r.id.hashCode().toLong()
        // Apart from every task's, which is an Int.
        is String -> (1L shl 32) + r.hashCode()
        else -> position.toLong()
    }
    override fun hasStableIds(): Boolean = true
    override fun getViewTypeCount(): Int = 2
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)

    override fun getViewAt(position: Int): RemoteViews = when (val r = rows.getOrNull(position)) {
        is Row -> RowViews.build(context, r, today)
        is String -> RowViews.heading(context, r, today, first = position == 0)
        else -> loadingView
    }
}

/** One task as a row of the list. */
object RowViews {
    /** The heading of a [Row.group] in Upcoming: Overdue, or the day as "Dec 22 · Today · Tuesday". */
    fun heading(context: Context, group: String, today: LocalDate, first: Boolean = false): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_heading)
        // The space over a heading sets it off from the day before; the first has the header over it.
        val d = context.resources.displayMetrics.density
        v.setViewPadding(R.id.heading_text, (16 * d).toInt(), if (first) 0 else (12 * d).toInt(), (13.2f * d).toInt(), (5 * d).toInt())
        v.setTextViewText(R.id.heading_text, if (group == Row.OVERDUE) context.getString(R.string.overdue) else Dates.heading(context, group, today))
        v.textColor(context, R.id.heading_text, if (group == Row.OVERDUE) R.color.red else R.color.subtext1)
        v.ink(context, R.id.divider, "setBackgroundColor", R.color.divider)
        return v
    }

    fun build(context: Context, r: Row, today: LocalDate): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_row)
        v.setTextViewText(R.id.title, if (r.done) SpannableString(r.title).apply { setSpan(StrikethroughSpan(), 0, length, 0) } else r.title)
        // The colours the layout names, said again: the launcher draws this and knows no theme.
        v.textColor(context, R.id.title, if (r.done) R.color.muted else R.color.text)
        v.tint(context, R.id.alarm, R.color.subtext1)
        v.textColor(context, R.id.alarm_count, R.color.subtext1)
        v.textColor(context, R.id.labels, R.color.muted)

        // The ring: thin and muted without a priority, heavier and tinted with one.
        v.setContentDescription(R.id.check, context.getString(if (r.done) R.string.undo_complete else R.string.complete))
        v.setImageViewResource(R.id.ring, if (r.done) R.drawable.ic_ring_done else if (r.priority == 4) R.drawable.ic_ring else R.drawable.ic_ring_priority)
        v.tint(context, R.id.ring, Palette.priority(r.priority))

        val label = Dates.label(context, r, today)
        // Red when late, green for today, and the days ahead as quick add colours them.
        val ahead = r.date?.takeIf { it > today.toString() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val tone = if (r.overdue) R.color.red else if (ahead != null) QuickText.dueTone(ahead, today) else R.color.green
        v.setViewVisibility(R.id.date_icon, if (label != null) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.date, if (label != null) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.repeat, if (label != null && r.recurring) View.VISIBLE else View.GONE)
        if (label != null) {
            v.setTextViewText(R.id.date, label)
            v.textColor(context, R.id.date, tone)
            v.tint(context, R.id.date_icon, tone)
            v.tint(context, R.id.repeat, tone)
        }

        v.setViewVisibility(R.id.alarm, if (r.reminders > 0) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.alarm_count, if (r.reminders > 0) View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.alarm_count, r.reminders.toString())

        // A task that is not on the server yet says so where its labels would be.
        v.setTextViewText(R.id.labels, if (r.waiting) context.getString(R.string.row_waiting) else r.labels.joinToString(" ") { "@" + it.name })

        // A sub-task is set in under its parent. With nothing to say under the title, a row is one low line.
        val d = context.resources.displayMetrics.density
        val low = label == null && r.reminders == 0 && r.labels.isEmpty() && !r.waiting
        v.setViewPadding(R.id.line, (minOf(r.depth, 3) * 28 * d).toInt(), 0, 0, 0)
        v.setViewPadding(R.id.open, 0, ((if (low) 6.5f else 3.5f) * d).toInt(), (13.2f * d).toInt(), ((if (low) 6.5f else 2.5f) * d).toInt())
        v.setViewVisibility(R.id.details, if (low) View.GONE else View.VISIBLE)

        // The project: beside the title of a low row, else at the end of the line under it; not for a sub-task in its parent's.
        for ((name, icon, here) in listOf(Triple(R.id.project, R.id.project_icon, !low), Triple(R.id.project_beside, R.id.project_beside_icon, low))) {
            val shown = if (here && !r.sameProject) View.VISIBLE else View.GONE
            v.setViewVisibility(name, shown)
            v.setViewVisibility(icon, shown)
            v.textColor(context, name, R.color.subtext1)
            v.setTextViewText(name, r.project?.name ?: context.getString(if (r.habit) R.string.habit else R.string.inbox))
            v.setImageViewResource(icon, if (r.project != null) R.drawable.ic_hash else if (r.habit) R.drawable.ic_habit else R.drawable.ic_inbox)
            v.tint(context, icon, if (r.project == null) R.color.mauve else Palette.nearest(r.project.color))
        }

        v.setOnClickFillInIntent(R.id.check, RowAction.fillComplete(r.id))
        v.setOnClickFillInIntent(R.id.open, RowAction.fillOpen(r.id))
        return v
    }
}

/** The lists a widget shows, from the cache and this phone's clock. */
object Lists {
    /** The most rows a widget is given: a list in a launcher is not for hundreds. */
    private const val MOST = 150

    /** The rows of the widget [id]. */
    fun rows(context: Context, id: Int): List<Row> = rows(context, Prefs(context).view(id))

    fun rows(context: Context, spec: ViewSpec): List<Row> {
        val snapshot = Store.snapshot(context) ?: return emptyList()
        val (held, gone) = Store.pending(context).partition { it.held() }
        val hidden = gone.mapTo(HashSet()) { it.id }
        val crossed = held.mapTo(HashSet()) { it.id }
        return snapshot.with(Store.adds(context).map { it.task() })
            .rows(spec, LocalDate.now(), LocalTime.now(), ZoneId.systemDefault(), Prefs(context).userId, hidden, Prefs(context).daysAhead).take(MOST).map { if (it.id in crossed) it.copy(done = true) else it }
    }

    fun name(context: Context, kind: String): String = context.getString(
        when (kind) { ViewSpec.UPCOMING -> R.string.upcoming; ViewSpec.INBOX -> R.string.inbox; else -> R.string.today },
    )

    /** The header: the list's name, and the one project or label it is narrowed to, or a mark that it is narrowed. */
    fun title(context: Context, spec: ViewSpec): String {
        val name = name(context, spec.kind)
        if (!spec.filtered) return name
        val snapshot = Store.snapshot(context)
        val projects = if (spec.kind == ViewSpec.INBOX) emptySet() else spec.projects
        val one = when {
            projects.size == 1 && spec.labels.isEmpty() -> projects.first().let { if (it == ViewSpec.NO_PROJECT) context.getString(R.string.no_project) else snapshot?.projects?.get(it)?.name?.let { n -> "#$n" } }
            projects.isEmpty() && spec.labels.size == 1 -> snapshot?.labels?.get(spec.labels.first())?.name?.let { "@$it" }
            else -> null
        }
        return "$name · " + (one ?: context.getString(R.string.filtered))
    }

    /** The widget a screen without one of its own stands for: the first on the home screen. */
    fun firstWidget(context: Context): Int =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, TodayWidget::class.java)).firstOrNull() ?: AppWidgetManager.INVALID_APPWIDGET_ID
}

/** A row's date in words: the time alone for today, Yesterday, else the day and month; null without a due date. */
object Dates {
    fun heading(context: Context, day: String, today: LocalDate): String {
        val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day
        val skeleton = if (date.year == today.year) "MMMd" else "yMMMd"
        return listOfNotNull(
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), Locale.getDefault()).format(date),
            when (date) { today -> context.getString(R.string.today); today.plusDays(1) -> context.getString(R.string.tomorrow); else -> null },
            date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault()),
        ).joinToString(" · ")
    }

    fun label(context: Context, row: Row, today: LocalDate): String? {
        val date = row.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val time = row.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }?.let { t ->
            DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.getDefault()).format(t)
        }
        val day = when {
            date == today -> if (time != null) return time else context.getString(R.string.today)
            date == today.minusDays(1) -> context.getString(R.string.yesterday)
            date == today.plusDays(1) -> context.getString(R.string.tomorrow)
            else -> {
                val skeleton = if (date.year == today.year) "MMMd" else "yMMMd"
                DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), Locale.getDefault()).format(date)
            }
        }
        return if (time != null) "$day $time" else day
    }
}

/** Catppuccin for the things OpenTodo colours freely: priorities, and project colours snapped to the nearest accent. */
object Palette {
    fun priority(p: Int): Int = when (p) {
        1 -> R.color.red
        2 -> R.color.peach
        3 -> R.color.blue
        else -> R.color.muted
    }

    private val ACCENTS = listOf(
        355f to R.color.red, 22f to R.color.peach, 42f to R.color.yellow, 115f to R.color.green, 172f to R.color.teal,
        192f to R.color.sky, 218f to R.color.blue, 238f to R.color.lavender, 268f to R.color.violet, 318f to R.color.pink,
    )

    /** The accent whose hue is closest to [css] (`#rgb` or `#rrggbb`); greys are muted, anything unreadable is mauve. */
    fun nearest(css: String?): Int {
        val hex = css?.trim()?.removePrefix("#")?.let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
        val rgb = hex?.takeIf { it.length >= 6 }?.substring(0, 6)?.toIntOrNull(16) ?: return R.color.mauve
        val r = (rgb shr 16 and 0xff) / 255f
        val g = (rgb shr 8 and 0xff) / 255f
        val b = (rgb and 0xff) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val chroma = max - min
        if (chroma < 0.2f) return R.color.muted
        val hue = 60f * when (max) {
            r -> ((g - b) / chroma).mod(6f)
            g -> (b - r) / chroma + 2f
            else -> (r - g) / chroma + 4f
        }
        return ACCENTS.minBy { (h, _) -> minOf(Math.abs(hue - h), 360f - Math.abs(hue - h)) }.second
    }
}
