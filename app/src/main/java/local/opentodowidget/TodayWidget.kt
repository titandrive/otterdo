package local.opentodowidget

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

/** The Today list widget: a header (menu, refresh, add) over a scrolling list of tasks. */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        draw(context, manager, ids)
        manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
        SyncJob.schedule(context)
    }

    override fun onEnabled(context: Context) {
        SyncJob.schedule(context)
        if (Prefs(context).configured) SyncJob.soon(context)
    }

    override fun onDisabled(context: Context) = SyncJob.cancel(context)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) refresh(context, goAsync()) else super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_REFRESH = "local.opentodowidget.REFRESH"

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

        /** The widget without its rows: background, header and its taps, and what an empty list says. */
        fun frame(context: Context, id: Int): RemoteViews {
            val prefs = Prefs(context)
            val error = prefs.lastError
            val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            run {
                val v = RemoteViews(context.packageName, R.layout.widget_today)
                v.setInt(R.id.background, "setImageAlpha", prefs.opacity * 255 / 100)

                // One adapter per widget: the data Uri makes the intents distinct.
                val rows = Intent(context, RowsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                rows.data = Uri.parse(rows.toUri(Intent.URI_INTENT_SCHEME))
                v.setRemoteAdapter(R.id.list, rows)
                v.setEmptyView(R.id.list, R.id.empty)
                v.setPendingIntentTemplate(R.id.list, RowAction.template(context))

                v.setTextViewText(
                    R.id.empty,
                    when {
                        !prefs.configured -> context.getString(R.string.not_set_up)
                        Store.snapshot(context) == null && error != null -> error
                        Store.snapshot(context) == null -> ""
                        else -> context.getString(R.string.empty_today)
                    },
                )
                val settings = PendingIntent.getActivity(context, 1, Intent(context, SettingsActivity::class.java), immutable)
                v.setOnClickPendingIntent(
                    R.id.empty,
                    if (prefs.configured && Store.snapshot(context) != null) PendingIntent.getActivity(context, 5, OpenTodo.intent("/today"), immutable) else settings,
                )
                v.setOnClickPendingIntent(R.id.heading, PendingIntent.getActivity(context, 2, Intent(context, MenuActivity::class.java), immutable))
                v.setOnClickPendingIntent(
                    R.id.add,
                    if (prefs.configured) PendingIntent.getActivity(context, 3, Intent(context, AddActivity::class.java), immutable) else settings,
                )
                v.setOnClickPendingIntent(
                    R.id.refresh,
                    PendingIntent.getBroadcast(context, 4, Intent(context, TodayWidget::class.java).setAction(ACTION_REFRESH), immutable),
                )
                v.setViewVisibility(R.id.refresh_icon, if (Sync.busy) View.GONE else View.VISIBLE)
                v.setViewVisibility(R.id.refresh_busy, if (Sync.busy) View.VISIBLE else View.GONE)
                // A refresh that failed turns the button red; the reason is in the app.
                v.tint(context, R.id.refresh_icon, if (error != null) R.color.red else R.color.mauve)
                return v
            }
        }
    }
}

/** Colours by resource where the platform allows (Android 12), so a widget follows light and dark without a redraw. */
internal fun RemoteViews.tint(context: Context, view: Int, color: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setColorStateList(view, "setImageTintList", color)
    else setInt(view, "setColorFilter", context.getColor(color))
}

internal fun RemoteViews.textColor(context: Context, view: Int, color: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setColor(view, "setTextColor", color)
    else setTextColor(view, context.getColor(color))
}

class RowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = RowsFactory(applicationContext)
}

/** The widget's rows, read from the cache each time the launcher is told the data changed. */
class RowsFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
    private var rows: List<Row> = emptyList()
    private var today: LocalDate = LocalDate.now()

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        today = LocalDate.now()
        rows = Lists.today(context)
    }

    override fun getCount(): Int = rows.size
    override fun getItemId(position: Int): Long = rows.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
    override fun hasStableIds(): Boolean = true
    override fun getViewTypeCount(): Int = 1
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)

    override fun getViewAt(position: Int): RemoteViews = rows.getOrNull(position)?.let { RowViews.build(context, it, today) } ?: loadingView
}

/** One task as a row of the list. */
object RowViews {
    fun build(context: Context, r: Row, today: LocalDate): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_row)
        v.setTextViewText(R.id.title, r.title)

        // The ring: thin and muted without a priority, heavier and tinted with one.
        v.setImageViewResource(R.id.ring, if (r.priority == 4) R.drawable.ic_ring else R.drawable.ic_ring_priority)
        v.tint(context, R.id.ring, Palette.priority(r.priority))

        val label = Dates.label(context, r, today)
        val tone = if (r.overdue) R.color.red else R.color.green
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

        v.setTextViewText(R.id.labels, r.labels.joinToString(" ") { "@" + it.name })

        if (r.project == null) {
            v.setTextViewText(R.id.project, context.getString(R.string.inbox))
            v.setImageViewResource(R.id.project_icon, R.drawable.ic_inbox)
            v.tint(context, R.id.project_icon, R.color.mauve)
        } else {
            v.setTextViewText(R.id.project, r.project.name)
            v.setImageViewResource(R.id.project_icon, R.drawable.ic_hash)
            v.tint(context, R.id.project_icon, Palette.nearest(r.project.color))
        }

        v.setOnClickFillInIntent(R.id.check, RowAction.fillComplete(r.id))
        v.setOnClickFillInIntent(R.id.open, RowAction.fillOpen(r.id))
        return v
    }
}

/** The lists a widget shows, from the cache and this phone's clock. */
object Lists {
    fun today(context: Context): List<Row> {
        val snapshot = Store.snapshot(context) ?: return emptyList()
        val hidden = Store.pending(context).mapTo(HashSet()) { it.id }
        return snapshot.today(LocalDate.now(), LocalTime.now(), ZoneId.systemDefault(), Prefs(context).userId, hidden)
    }
}

/** A row's date in words: the time alone for today, Yesterday, else the day and month; null without a due date. */
object Dates {
    fun label(context: Context, row: Row, today: LocalDate): String? {
        val date = row.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val time = row.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }?.let { t ->
            DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.getDefault()).format(t)
        }
        val day = when {
            date == today -> if (time != null) return time else context.getString(R.string.today)
            date == today.minusDays(1) -> context.getString(R.string.yesterday)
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
        192f to R.color.sky, 218f to R.color.blue, 238f to R.color.lavender, 268f to R.color.mauve, 318f to R.color.pink,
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
