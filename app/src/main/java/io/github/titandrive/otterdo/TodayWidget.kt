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
        Widgets.back(context)
    }

    /** Resized: the "all done" screen has a shape for a low widget. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) =
        intArrayOf(id).let {
            draw(context, manager, it)
            // Words drawn as pictures were cut to the width before.
            if (Fonts.kind(context) != Fonts.SYSTEM) manager.notifyAppWidgetViewDataChanged(it, R.id.list)
        }

    override fun onEnabled(context: Context) {
        SyncJob.schedule(context)
        if (Prefs(context).configured) SyncJob.soon(context)
    }

    override fun onDisabled(context: Context) {
        Widgets.gone(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = Prefs(context)
        ids.forEach { prefs.forgetView(it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) refresh(context, goAsync()) else super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_REFRESH = "io.github.titandrive.otterdo.REFRESH"

        fun placed(context: Context): Boolean = ids(context, AppWidgetManager.getInstance(context)).isNotEmpty()

        private fun ids(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))

        /** Redraws every widget's header and reloads its rows from the cache. */
        fun redrawAll(context: Context) {
            HabitWidget.redrawAll(context)
            IssueWidget.redrawAll(context)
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

        /** How high the widget [id] is, dp; 0 when the launcher does not say. */
        fun height(context: Context, id: Int): Int {
            val upright = context.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
            return AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
                .getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        }

        /** Too low for the otter over its lines. A launcher that does not say how high the widget is gets the full one. */
        private fun low(context: Context, id: Int): Boolean {
            return height(context, id) in 1 until if (Prefs(context).headerHidden(id)) 194 else 230
        }

        /** Whether the widget [id], with nothing on its list, has the otter over its lines, which wants more room than a line that says so. */
        fun otterOver(context: Context, id: Int): Boolean = Prefs(context).let { finished(context, it, it.view(id)) } && !low(context, id)

        /** How wide the widget [id] is, px. */
        fun width(context: Context, id: Int): Int {
            val m = context.resources.displayMetrics
            val upright = context.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val dp = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
                .getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            return if (dp > 0) minOf((dp * m.density).toInt(), maxOf(m.widthPixels, m.heightPixels)) else m.widthPixels
        }

        /** The widget without its rows: background, header and its taps, and what an empty list says. */
        fun frame(context: Context, id: Int, width: Int = width(context, id)): RemoteViews {
            val prefs = Prefs(context)
            val error = prefs.lastError
            val spec = prefs.view(id)
            val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            run {
                val pen = Pen(context)
                val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_today_drawn else R.layout.widget_today)
                back(context, v, prefs.opacity)
                v.header(prefs.headerHidden(id), pen, bare = prefs.opacity == 0, row = Lists.lines(context, id, LocalDate.now()).firstOrNull() is Line.Task)
                // The colours the layout names, said again: the launcher draws this and knows no theme.
                v.tint(context, R.id.chevron, R.color.mauve)
                v.paint(context, R.id.refresh_busy, "setIndeterminateTintList", R.color.mauve)
                v.tint(context, R.id.open, R.color.mauve)
                v.tint(context, R.id.add, R.color.mauve)
                v.tint(context, R.id.yapper, R.color.mauve)

                // One adapter per widget: the data Uri makes the intents distinct.
                val rows = Intent(context, RowsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                rows.data = Uri.parse(rows.toUri(Intent.URI_INTENT_SCHEME))
                v.setRemoteAdapter(R.id.list, rows)
                val title = Lists.title(context, spec)
                // A long one ends early in a narrow widget, or it would push the last button off the edge.
                val buttons = pen.px(if (prefs.live) 146f else 194f)
                val most = minOf(pen.px(190f), width - buttons - pen.px(38.2f)).coerceAtLeast(pen.px(40f))
                pen.write(v, R.id.title, title, R.color.mauve, 17f, most)
                if (!pen.draws && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) v.setInt(R.id.title, "setMaxWidth", most)
                val open = Lists.rows(context, spec).open()
                pen.count(v, width, title, most, buttons, if (open == 0) "" else context.resources.getQuantityString(R.plurals.tasks_count, open, open))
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
                val beside = width - pen.px(98f)
                pen.write(v, R.id.done_title, line, R.color.text, 15f, width - pen.px(40f), lines = 3, center = true)
                pen.write(v, R.id.done_note, note, R.color.subtext1, 12.5f, width - pen.px(40f), lines = 3, center = true)
                pen.write(v, R.id.done_low_title, line, R.color.text, 13.5f, beside, lines = 2)
                pen.write(v, R.id.done_low_note, note, R.color.subtext1, 12f, beside, lines = 2)
                pen.write(
                    v, R.id.empty_text,
                    when {
                        !prefs.configured -> context.getString(R.string.not_set_up)
                        Store.snapshot(context) == null && error != null -> error
                        Store.snapshot(context) == null -> ""
                        spec.filtered -> context.getString(R.string.empty_filtered)
                        spec.kind == ViewSpec.UPCOMING -> context.getString(R.string.empty_upcoming)
                        spec.kind == ViewSpec.INBOX -> context.getString(R.string.empty_inbox)
                        else -> context.getString(R.string.empty_today)
                    },
                    R.color.subtext1, 12.5f, width - pen.px(48f), lines = 6, center = true,
                )
                val settings = PendingIntent.getActivity(context, 1, Intent(context, SettingsActivity::class.java), immutable)
                // OpenTodo at the list this widget shows.
                val opentodo = RowAction.app(context, spec.path)
                v.setOnClickPendingIntent(R.id.open, opentodo)
                // The menu is told which widget it is for; the data Uri keeps one widget's intent from replacing another's.
                val menu = Intent(context, MenuActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).setData(Uri.parse("widget:$id"))
                v.setOnClickPendingIntent(R.id.heading, PendingIntent.getActivity(context, 2, menu, immutable))
                val add = if (prefs.configured) PendingIntent.getActivity(context, 3, Intent(context, AddActivity::class.java), immutable) else settings
                val yapper = if (prefs.configured) PendingIntent.getActivity(context, 6, Intent(context, YapperActivity::class.java), immutable) else settings
                v.setOnClickPendingIntent(R.id.add, add)
                v.setOnClickPendingIntent(R.id.yapper, yapper)
                v.setOnClickPendingIntent(
                    R.id.empty,
                    // Nothing read yet is not an empty list: why is in Settings.
                    if (!prefs.configured || Store.snapshot(context) == null) settings
                    else when (prefs.emptyTap) {
                        EmptyTap.OPENTODO -> opentodo
                        EmptyTap.ADD -> add
                        EmptyTap.YAPPER -> yapper
                    },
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

/** The widget's background at [opacity] percent. */
internal fun back(context: Context, v: RemoteViews, opacity: Int) {
    // The background's colour carries the opacity itself: a tint laid over the picture's own
    // alpha was drawn solid. Before Android 12 there is no tint, and the picture's alpha does it.
    val alpha = opacity * 255 / 100
    // Fully transparent is no background at all, whatever the launcher makes of a clear one.
    v.setViewVisibility(R.id.background, if (alpha == 0) View.INVISIBLE else View.VISIBLE)
    val back = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Theme.both(context, R.color.base) else null
    android.util.Log.i("Otterdo", "widget: background %d%%, light %08x, dark %08x".format(opacity, back?.first ?: 0, back?.second ?: 0))
    if (back != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        fun faded(c: Int) = android.content.res.ColorStateList.valueOf((c and 0x00ffffff) or (alpha shl 24))
        v.setInt(R.id.background, "setImageAlpha", 255)
        v.setColorStateList(R.id.background, "setImageTintList", faded(back.first), faded(back.second))
    } else {
        v.setInt(R.id.background, "setImageAlpha", alpha)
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
    private var lines: List<Line> = emptyList()
    private var today: LocalDate = LocalDate.now()
    private var width = 0

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        today = LocalDate.now()
        width = TodayWidget.width(context, widget)
        lines = Lists.lines(context, widget, today)
    }

    override fun getCount(): Int = lines.size
    override fun getItemId(position: Int): Long = when (val l = lines.getOrNull(position)) {
        is Line.Task -> l.row.id.hashCode().toLong()
        // Apart from every task's, which is an Int.
        is Line.Heading -> (1L shl 32) + l.group.hashCode()
        Line.Clear -> 1L shl 33
        is Line.Part -> (1L shl 34) + l.part.hashCode()
        else -> position.toLong()
    }
    override fun hasStableIds(): Boolean = true
    override fun getViewTypeCount(): Int = 8
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)

    override fun getViewAt(position: Int): RemoteViews =
        lines.getOrNull(position)?.let { RowViews.line(context, it, today, width) } ?: loadingView
}

/** The lines of the list. */
object RowViews {
    /** How far a sub-task stands in from its task, dp: its ring is then under the first letters of that one. */
    private const val INDENT = 21f

    fun line(context: Context, line: Line, today: LocalDate, width: Int): RemoteViews = when (line) {
        is Line.Task -> build(context, line.row, today, width)
        is Line.Heading -> heading(context, line, today, width)
        is Line.Part -> part(context, line.part, width)
        Line.Clear -> clear(context, width)
    }

    /** A part of today: its sign where a task has its ring, and its name, lighter than a day's heading. */
    fun part(context: Context, part: String, width: Int): RemoteViews {
        val pen = Pen(context)
        val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_part_drawn else R.layout.widget_part)
        val (icon, name) = when (part) {
            DayPart.MORNING -> R.drawable.ic_sunrise to R.string.morning
            DayPart.AFTERNOON -> R.drawable.ic_sun to R.string.afternoon
            DayPart.EVENING -> R.drawable.ic_moon to R.string.evening
            else -> R.drawable.ic_cal to R.string.any_time
        }
        v.setViewPadding(R.id.part, 0, pen.px(6f), pen.px(13.2f), pen.px(1f))
        v.setImageViewResource(R.id.part_icon, icon)
        v.tint(context, R.id.part_icon, R.color.muted)
        pen.write(v, R.id.part_text, context.getString(name), R.color.subtext0, 12.45f, width - pen.px(Pen.LEAD + 13.2f))
        return v
    }

    /** What stands under today when nothing is left for it. */
    private fun clear(context: Context, width: Int): RemoteViews {
        val pen = Pen(context)
        val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_clear_drawn else R.layout.widget_clear)
        pen.write(v, R.id.clear_text, context.getString(R.string.clear_today), R.color.green, 13.75f, width - pen.px(Pen.LEAD + 13.2f))
        v.tint(context, R.id.clear_icon, R.color.green)
        return v
    }

    /** The heading of a [Row.group]: Overdue, or the day as "Today · Tuesday · Dec 22". */
    private fun heading(context: Context, line: Line.Heading, today: LocalDate, width: Int): RemoteViews {
        val late = line.group == Row.OVERDUE
        val said = if (late) context.getString(R.string.overdue) else Dates.heading(context, line.group, today)
        val pen = Pen(context)
        val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_heading_drawn else R.layout.widget_heading)
        // The space over a heading sets it off from the day before.
        val d = context.resources.displayMetrics.density
        v.setViewPadding(R.id.heading_text, (16 * d).toInt(), (6 * d).toInt(), (13.2f * d).toInt(), 0)
        pen.write(
            v, R.id.heading_text, said, if (late) R.color.red else R.color.subtext1, 12.45f, width - pen.px(29.2f), bold = true,
        )
        return v
    }

    /** [width] is the widget's, px. */
    fun build(context: Context, r: Row, today: LocalDate, width: Int): RemoteViews {
        val pen = Pen(context)
        val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_row_drawn else R.layout.widget_row)
        // What is left of the line, for words that are pictures: they do not give way by themselves.
        val room = width - pen.px(Pen.LEAD + 13.2f) - pen.px(minOf(r.depth, 3) * INDENT)
        var under = room - pen.px(12f)
        // The colours the layout names, said again: the launcher draws this and knows no theme.
        v.tint(context, R.id.alarm, R.color.subtext1)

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
            under -= pen.px(15.4f) + pen.write(v, R.id.date, label, tone, 12.45f, under) + if (r.recurring) pen.px(14.8f) else 0
            v.tint(context, R.id.date_icon, tone)
            v.tint(context, R.id.repeat, tone)
        }

        v.setViewVisibility(R.id.alarm, if (r.reminders > 0) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.alarm_count, if (r.reminders > 0) View.VISIBLE else View.GONE)
        val count = pen.write(v, R.id.alarm_count, r.reminders.toString(), R.color.subtext1, 12.45f, room)
        if (r.reminders > 0) under -= count + pen.px(20.3f)

        // A sub-task is set in under its parent. With nothing to say under the title, a row is one low line.
        val d = context.resources.displayMetrics.density
        val low = label == null && r.reminders == 0 && r.labels.isEmpty() && !r.waiting
        v.setViewPadding(R.id.line, (minOf(r.depth, 3) * INDENT * d).toInt(), 0, 0, 0)
        v.setViewPadding(R.id.open, 0, ((if (low) 6f else 3f) * d).toInt(), (13.2f * d).toInt(), ((if (low) 6f else 2f) * d).toInt())
        v.setViewVisibility(R.id.details, if (low) View.GONE else View.VISIBLE)

        // The project: beside the title of a low row, else at the end of the line under it; not for a sub-task in its parent's.
        var beside = 0
        for ((name, icon, here) in listOf(Triple(R.id.project, R.id.project_icon, !low), Triple(R.id.project_beside, R.id.project_beside_icon, low))) {
            val shown = if (here && !r.sameProject) View.VISIBLE else View.GONE
            v.setViewVisibility(name, shown)
            v.setViewVisibility(icon, shown)
            if (pen.draws && shown == View.GONE) continue
            val said = r.project?.name ?: context.getString(if (r.habit) R.string.habit else R.string.inbox)
            val wide = pen.write(v, name, said, R.color.subtext1, 12.45f, if (low) pen.px(130f) else under - pen.px(14.2f))
            if (shown == View.VISIBLE) if (low) beside = wide + pen.px(22.2f) else under -= wide + pen.px(14.2f)
            v.setImageViewResource(icon, if (r.project != null) R.drawable.ic_hash else if (r.habit) R.drawable.ic_habit else R.drawable.ic_inbox)
            v.tint(context, icon, if (r.project == null) R.color.mauve else Palette.nearest(r.project.color))
        }

        pen.write(v, R.id.title, r.title, if (r.done) R.color.muted else R.color.text, 13.75f, room - beside, lines = 2, struck = r.done)
        // A task that is not on the server yet says so where its labels would be.
        pen.write(v, R.id.labels, if (r.refused) context.getString(R.string.row_refused) else if (r.waiting) context.getString(R.string.row_waiting) else r.labels.joinToString(" ") { "@" + it.name }, if (r.refused) R.color.red else R.color.muted, 12.45f, under)

        v.setOnClickFillInIntent(R.id.check, RowAction.fillComplete(r.id))
        v.setOnClickFillInIntent(R.id.open, RowAction.fillOpen(r.id))
        return v
    }
}

/**
 * Shows the header of any of the widgets, or leaves it out. What stands above the list then keeps it
 * off the edge of the background; with none to be seen ([bare]) the list starts at the very top, and
 * one that starts with a [row] a little above that. The layouts draw the list up by 12dp, which comes
 * off this: a heading has 6dp of its own over it, a row next to nothing.
 */
fun RemoteViews.header(hidden: Boolean, pen: Pen, bare: Boolean, row: Boolean) {
    setViewPadding(R.id.no_header, 0, pen.px((if (!bare) 12f else if (row) 2f else 6f) + if (row) 6f else 0f), 0, 0)
    setViewVisibility(R.id.header, if (hidden) View.GONE else View.VISIBLE)
    setViewVisibility(R.id.no_header, if (hidden) View.VISIBLE else View.GONE)
}

/** The lists a widget shows, from the cache and this phone's clock. */
object Lists {
    /** The most rows a widget is given: a list in a launcher is not for hundreds. */
    private const val MOST = 150

    /** The rows of the widget [id]. */
    fun rows(context: Context, id: Int): List<Row> = rows(context, Prefs(context).view(id))

    /** The same with their headings. */
    fun lines(context: Context, id: Int, today: LocalDate): List<Line> = Line.of(rows(context, id), today)

    fun rows(context: Context, spec: ViewSpec): List<Row> {
        val snapshot = Store.snapshot(context) ?: return emptyList()
        val (held, gone) = Store.pending(context).partition { it.held() }
        val hidden = gone.mapTo(HashSet()) { it.id }
        val crossed = held.mapTo(HashSet()) { it.id }
        val adds = Store.adds(context)
        val refused = adds.filter { it.refused != null }.mapTo(HashSet()) { Add.ID + it.key }
        // Quick add holds a new one for a moment: too soon to call it not sent.
        val fresh = adds.filter { it.held() }.mapTo(HashSet()) { Add.ID + it.key }
        return snapshot.with(adds.map { if (it.refused != null) it.stuck(LocalDate.now().toString()) else it.task() })
            .rows(spec, LocalDate.now(), LocalTime.now(), ZoneId.systemDefault(), Prefs(context).userId, hidden, Prefs(context).daysAhead, refused, Prefs(context).inboxDated).take(MOST).map { if (it.id in crossed) it.copy(done = true) else if (it.id in refused) it.copy(refused = true) else if (it.id in fresh) it.copy(waiting = false) else it }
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
            spec.kind == ViewSpec.INBOX && spec.noDate -> if (spec.labels.isEmpty()) context.getString(R.string.no_date) else null
            projects.size == 1 && spec.labels.isEmpty() -> projects.first().let { if (it == ViewSpec.NO_PROJECT) context.getString(R.string.no_project) else snapshot?.projects?.get(it)?.name?.let { n -> "#$n" } }
            projects.isEmpty() && spec.labels.size == 1 -> spec.labels.first().let { if (it == ViewSpec.NO_LABEL) context.getString(R.string.no_label) else snapshot?.labels?.get(it)?.name?.let { n -> "@$n" } }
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
            when (date) { today -> context.getString(R.string.today); today.plusDays(1) -> context.getString(R.string.tomorrow); else -> null },
            date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault()),
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), Locale.getDefault()).format(date),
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
