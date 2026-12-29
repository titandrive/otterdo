package io.github.titandrive.otterdo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.time.LocalDate

/**
 * The habits widget: a row for each habit with its ring, its streak and its last seven days, or a
 * large ring for each with today alone, as its menu was set to. A tap on a ring logs today.
 */
class HabitWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.back(context)
        if (Habits.wanted(context) && Prefs(context).configured) SyncJob.soon(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) = draw(context, manager, intArrayOf(id))

    override fun onDisabled(context: Context) {
        Widgets.gone(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = Prefs(context)
        ids.forEach { prefs.forgetView(it) }
    }

    companion object {
        /** How many days a row shows, and the width of each, dp. */
        private const val DAYS = 7
        private const val DAY = 19f

        private fun ids(context: Context, manager: AppWidgetManager): IntArray = manager.getAppWidgetIds(ComponentName(context, HabitWidget::class.java))

        fun placed(context: Context): Boolean = ids(context, AppWidgetManager.getInstance(context)).isNotEmpty()

        fun redrawAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = ids(context, manager)
            if (ids.isNotEmpty()) draw(context, manager, ids)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) manager.updateAppWidget(id, frame(context, id))
            manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
            manager.notifyAppWidgetViewDataChanged(ids, R.id.rings)
        }

        /** The days a widget [width] px wide has room for beside the names. */
        fun days(width: Int, pen: Pen): Int = if (width < pen.px(260f)) 0 else DAYS

        val DOTS = listOf(R.id.day1, R.id.day2, R.id.day3, R.id.day4, R.id.day5, R.id.day6, R.id.day7)

        /** The widget; for the [preview] in Settings without its lists, which that fills itself. */
        fun frame(base: Context, id: Int, width: Int = TodayWidget.width(base, id), preview: Boolean = false): RemoteViews {
            val context = Look.of(base, id)
            val prefs = Prefs(context)
            val pen = Pen(context)
            val today = LocalDate.now()
            val habits = Habits.shown(context, id)
            val rings = prefs.habitRings(id)
            val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_habits_drawn else R.layout.widget_habits)
            back(context, v, prefs.opacity)
            v.header(prefs.headerHidden(id))
            v.tint(context, R.id.chevron, R.color.mauve)
            v.tint(context, R.id.open, R.color.mauve)
            pen.write(v, R.id.title, context.getString(R.string.habits), R.color.mauve, 17f, pen.px(150f))

            // Not one that is off today or has its week's count. One to keep from is done until a slip is logged.
            val due = habits.orEmpty().filter { it.open(today.toString()) && it.state(today.toString(), today.toString()) !in setOf(DayState.REST, DayState.SKIPPED) }
            val done = due.count { DayState.full(it.state(today.toString(), today.toString())) }
            val said = if (due.isEmpty()) "" else context.getString(R.string.habits_count, done, due.size)
            // In the middle of the widget, where the title leaves room for it there.
            val middle = width - 2 * pen.px(105f)
            val fits = middle >= pen.px(95f)
            v.setViewVisibility(R.id.count, if (fits) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.count_side, if (fits) View.GONE else View.VISIBLE)
            if (fits) pen.write(v, R.id.count, said, R.color.subtext1, 12.45f, middle, center = true)
            else pen.write(v, R.id.count_side, said, R.color.subtext1, 12.45f, (width - pen.px(180f)).coerceIn(pen.px(40f), pen.px(170f)))

            val some = !habits.isNullOrEmpty()
            // There are habits, and this widget was set to show none of them.
            val left = !some && !Habits.list(context).isNullOrEmpty()
            v.setViewVisibility(R.id.list, if (some && !rings) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.rings, if (some && rings) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.empty_text, if (some) View.GONE else View.VISIBLE)
            if (!preview) for ((view, ringed) in listOf(R.id.list to false, R.id.rings to true)) {
                val rows = Intent(context, HabitsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(HabitsService.RINGS, ringed)
                rows.data = Uri.parse(rows.toUri(Intent.URI_INTENT_SCHEME))
                v.setRemoteAdapter(view, rows)
                v.setPendingIntentTemplate(view, RowAction.template(context))
            }
            pen.write(
                v, R.id.empty_text,
                when {
                    !prefs.configured -> context.getString(R.string.not_set_up)
                    habits == null -> prefs.lastError ?: context.getString(R.string.habits_loading)
                    left -> context.getString(R.string.habits_hidden)
                    else -> context.getString(R.string.empty_habits)
                },
                R.color.subtext1, 12.5f, width - pen.px(48f), lines = 6, center = true,
            )
            val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val page = RowAction.app(context, "/habits")
            val menu = Intent(context, MenuActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(MenuActivity.HABITS, true).setData(Uri.parse("widget:$id"))
            val choose = PendingIntent.getActivity(context, 2, menu, immutable)
            v.setOnClickPendingIntent(R.id.open, page)
            v.setOnClickPendingIntent(R.id.empty_text, if (prefs.configured) (if (left) choose else page) else PendingIntent.getActivity(context, 1, Intent(context, SettingsActivity::class.java), immutable))
            v.setOnClickPendingIntent(R.id.heading, choose)
            return v
        }

        /** One habit, in the look [context] has ([Look]): a row with its last days, or with [rings] a large ring over its name. */
        fun habit(context: Context, h: Habit, today: LocalDate, width: Int, rings: Boolean, week: java.time.DayOfWeek? = null): RemoteViews {
            val pen = Pen(context)
            val day = today.toString()
            val layout = if (rings) (if (pen.draws) R.layout.widget_ring_drawn else R.layout.widget_ring) else if (pen.draws) R.layout.widget_habit_drawn else R.layout.widget_habit
            val v = RemoteViews(context.packageName, layout)
            val color = Palette.nearest(h.color)
            val state = h.state(day, day)
            val open = h.open(day)

            ring(context, v, h, state, open, color, pen.px(if (rings) 46f else 18f))
            v.setContentDescription(R.id.check, context.getString(if (h.goal == 0.0 && (DayState.full(state) != h.avoid)) R.string.habit_undo else R.string.habit_log, h.title))
            // How much is asked for in OpenTodo, whose page for the habit has the field.
            val page = RowAction.fillApp("/habits/" + Uri.encode(h.id))
            v.setOnClickFillInIntent(R.id.check, if (!open) RowAction.fillWeek(h.id) else if (h.ask) page else RowAction.fillHabit(h.id))
            // The large rings have no days to tap, so there the name leads to them.
            v.setOnClickFillInIntent(R.id.open, if (rings) RowAction.fillWeek(h.id) else page)
            if (!rings) v.setOnClickFillInIntent(R.id.days, RowAction.fillWeek(h.id))

            val shown = if (rings) 0 else days(width, pen)
            val room = if (rings) pen.px(76f) else width - pen.px(48f + 13.2f + shown * DAY + 6f)
            // Checked today: done, or for one to avoid, slipped.
            val checked = open && if (h.avoid) state == DayState.SLIPPED else DayState.full(state)
            pen.write(v, R.id.habit_title, h.title.ifBlank { context.getString(R.string.habit) }, if (checked) R.color.muted else if (open) R.color.text else R.color.subtext0, if (rings) 12.45f else 13.75f, room, lines = if (rings) 1 else 2, center = rings, struck = checked)
            val facts = facts(context, h, day, rings)
            val streak = if (h.streak > 0) h.streak.toString() else context.getString(R.string.habit_no_streak)
            // The large rings have room for one thing: how far today is, for a habit that is counted.
            val said = if (rings) facts ?: streak else said(context, h, day)
            val flame = !rings || facts == null
            v.setViewVisibility(R.id.flame, if (flame) View.VISIBLE else View.GONE)
            v.tint(context, R.id.flame, if (h.streak > 0) R.color.peach else R.color.muted)
            pen.write(v, R.id.habit_facts, said, R.color.subtext1, if (rings) 11.5f else 12.45f, room - if (flame) pen.px(15.4f) else 0)

            if (!rings) {
                v.setViewVisibility(R.id.days, if (shown > 0) View.VISIBLE else View.GONE)
                // A day ahead is not there yet, whatever it will be.
                for ((dot, d) in DOTS.zip(dates(today, week))) dot(context, v, dot, if (d > today) null else h.state(d.toString(), day), color)
            }
            return v
        }

        /** The streak, and how far today or the week is. */
        fun said(context: Context, h: Habit, day: String): String = listOfNotNull(if (h.streak > 0) h.streak.toString() else context.getString(R.string.habit_no_streak), facts(context, h, day, false)).joinToString(" · ")

        /** "5 of 8 glasses", or "2 of 3 this week"; [short] is the numbers alone. */
        private fun facts(context: Context, h: Habit, day: String, short: Boolean): String? = when {
            h.goal > 0 -> context.getString(R.string.habit_amount, number(h.amount(day)), number(h.goal), if (short) "" else h.unit).trim()
            h.target > 0 && short -> context.getString(R.string.habit_amount, h.kept.toString(), h.target.toString(), "").trim()
            h.target > 0 -> context.getString(if (h.period == "month") R.string.habit_month else R.string.habit_week, h.kept, h.target)
            else -> null
        }

        fun number(n: Double): String = if (n == Math.floor(n)) n.toLong().toString() else "%.1f".format(n)

        private fun ring(context: Context, v: RemoteViews, h: Habit, state: String?, open: Boolean, color: Int, size: Int) {
            val part = if (h.goal > 0) (h.amount(LocalDate.now().toString()) / h.goal).toFloat() else 0f
            when {
                !open -> v.setImageViewResource(R.id.ring, R.drawable.ic_ring)
                state == DayState.SLIPPED -> v.setImageViewResource(R.id.ring, R.drawable.ic_ring_slip)
                DayState.full(state) -> v.setImageViewResource(R.id.ring, R.drawable.ic_ring_done)
                part > 0 -> v.setImageViewBitmap(R.id.ring, arc(part, size))
                else -> v.setImageViewResource(R.id.ring, R.drawable.ic_ring_priority)
            }
            v.tint(context, R.id.ring, if (!open) R.color.surface2 else if (state == DayState.SLIPPED) R.color.red else color)
        }

        /** A ring filled round to [part], white to be tinted: the rest of it is faint. */
        private fun arc(part: Float, size: Int): Bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            val w = size * 0.1f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w; color = Color.argb(80, 255, 255, 255) }
            c.drawCircle(size / 2f, size / 2f, (size - w) / 2, p)
            p.color = Color.WHITE
            p.strokeCap = Paint.Cap.ROUND
            c.drawArc(w / 2, w / 2, size - w / 2, size - w / 2, -90f, 360f * part.coerceIn(0f, 1f), false, p)
        }

        /** A day of the week behind: full when kept, faint for a part of it, an outline for today still to do, a speck for a day off. */
        /** The list's lines: the habits, and with [split] the time of day over those that are for it. When none is for any, there is nothing to split. */
        fun lines(habits: List<Habit>, split: Boolean): List<HabitLine> {
            if (!split || habits.all { it.part == null }) return habits.map { HabitLine.One(it) }
            return habits.groupBy { it.part ?: DayPart.ANY }.toSortedMap(compareBy({ DayPart.rank(it) }, { it })).flatMap { (part, own) -> listOf(HabitLine.Part(part)) + own.map { HabitLine.One(it) } }
        }

        /** One of [lines]. */
        fun line(context: Context, line: HabitLine, today: LocalDate, width: Int, rings: Boolean, week: java.time.DayOfWeek?, first: Boolean): RemoteViews = when (line) {
            is HabitLine.Part -> RowViews.part(context, line.part, width, first)
            is HabitLine.One -> habit(context, line.habit, today, width, rings, week)
        }

        /** The days the dots stand for: the seven up to [today], or the week it is in from its [start] on. */
        fun dates(today: LocalDate, start: java.time.DayOfWeek?): List<LocalDate> {
            val first = if (start == null) today.minusDays(DAYS - 1L) else today.with(java.time.temporal.TemporalAdjusters.previousOrSame(start))
            return List(DAYS) { first.plusDays(it.toLong()) }
        }

        private fun dot(context: Context, v: RemoteViews, id: Int, state: String?, color: Int) {
            val (picture, tint) = when (state) {
                DayState.DONE, DayState.TINY, DayState.PARTIAL -> R.drawable.ic_dot to color
                DayState.PENDING -> R.drawable.ic_dot_ring to color
                DayState.MISSED -> R.drawable.ic_dot to R.color.surface1
                DayState.SLIPPED -> R.drawable.ic_dot_slip to R.color.red
                else -> R.drawable.ic_dot_small to R.color.surface2
            }
            v.setImageViewResource(id, picture)
            v.setInt(id, "setImageAlpha", if (state == DayState.TINY || state == DayState.PARTIAL) 130 else 255)
            v.tint(context, id, tint)
        }
    }
}

class HabitsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        HabitsFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID), intent.getBooleanExtra(RINGS, false))

    companion object {
        const val RINGS = "rings"
    }
}

/** The habits, read from the cache each time the launcher is told the data changed. */
class HabitsFactory(private val context: Context, private val widget: Int, private val rings: Boolean) : RemoteViewsService.RemoteViewsFactory {
    private var lines: List<HabitLine> = emptyList()
    private var today: LocalDate = LocalDate.now()
    private var width = 0

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        today = LocalDate.now()
        width = TodayWidget.width(context, widget)
        lines = HabitWidget.lines(Habits.shown(context, widget).orEmpty(), !rings && Prefs(context).habitParts(widget))
    }

    override fun getCount(): Int = lines.size
    override fun getItemId(position: Int): Long = lines.getOrNull(position)?.let { if (it is HabitLine.One) it.habit.id else "part:" + (it as HabitLine.Part).part }?.hashCode()?.toLong() ?: position.toLong()
    override fun hasStableIds(): Boolean = true
    // A habit and a time of day, each with the phone's font and with words drawn as pictures.
    override fun getViewTypeCount(): Int = 5
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)
    override fun getViewAt(position: Int): RemoteViews = lines.getOrNull(position)?.let { HabitWidget.line(Look.of(context, widget), it, today, width, rings, Prefs(context).habitWeek(widget), position == 0) } ?: loadingView
}

/** A line of the habits list: a time of day, or a habit under it. */
sealed interface HabitLine {
    data class Part(val part: String) : HabitLine
    data class One(val habit: Habit) : HabitLine
}
