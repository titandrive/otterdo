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
            manager.notifyAppWidgetViewDataChanged(ids, R.id.rings_small)
        }

        /** How a widget of its size shows the habits: as set, a line each, a row of rings, or the next one alone. */
        enum class Shape { WIDE, NARROW, ROW, TINY }

        /** The shape for a widget [width] by [height] dp; a [height] of 0 is one the launcher does not say. */
        fun shape(width: Int, height: Int): Shape = when {
            height in 1 until 130 && width < 130 -> Shape.TINY
            // One row high, or as narrow as an icon: then the rings stand under each other.
            height in 1 until 90 || width < 130 -> Shape.ROW
            width < 260 -> Shape.NARROW
            else -> Shape.WIDE
        }

        fun shape(context: Context, id: Int, width: Int): Shape = shape((width / context.resources.displayMetrics.density).toInt(), TodayWidget.height(context, id))

        /** How high a small ring with its name is, and the least it is wide, dp. */
        private const val RING = 55
        private const val RING_WIDE = 54

        /** How many of [count] small rings stand beside each other in a widget [width] dp wide. */
        fun columns(count: Int, width: Int): Int = ((width - 12) / RING_WIDE).coerceIn(1, maxOf(count, 1))

        /** The small rings a widget [width] by [height] dp shows: when they do not all fit, those still to do come first. One in [held] keeps its place. */
        fun row(habits: List<Habit>, day: String, held: Set<String>, width: Int, height: Int): List<Habit> =
            if (habits.size <= columns(habits.size, width) * maxOf(1, height / (RING + 6))) habits else habits.sortedBy { !(it.due(day) || (it.id in held && !it.avoid)) }

        /** The habit a tiny widget shows: the next to do, or one just done for as long as that can be taken back. */
        fun next(habits: List<Habit>, day: String, held: Set<String>): Habit? = habits.firstOrNull { it.due(day) || (it.id in held && !it.avoid) }

        private fun tiny(context: Context, id: Int, habits: List<Habit>, width: Int): RemoteViews {
            val pen = Pen(context)
            val day = LocalDate.now().toString()
            val h = next(habits, day, Habits.held(context))
            val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_habits_tiny_drawn else R.layout.widget_habits_tiny)
            back(context, v, Prefs(context).opacity)
            val done = h == null || DayState.full(h.state(day, day))
            if (h == null) {
                v.setImageViewResource(R.id.ring, R.drawable.ic_ring_done)
                v.tint(context, R.id.ring, R.color.mauve)
            } else ring(context, v, h, h.state(day, day), true, Palette.nearest(h.color), pen.px(38f))
            val name = if (h == null) context.getString(R.string.habits_done) else h.title.ifBlank { context.getString(R.string.habit) }
            // Too low for both, the ring alone.
            v.setViewVisibility(R.id.habit_title, if (TodayWidget.height(context, id) in 1 until 58) View.GONE else View.VISIBLE)
            pen.write(v, R.id.habit_title, name, if (done) R.color.muted else R.color.text, 11.5f, width - pen.px(12f), center = true, struck = h != null && done)
            v.setContentDescription(R.id.root, if (h == null) name else context.getString(if (done) R.string.habit_undo else R.string.habit_log, name))
            v.setOnClickPendingIntent(R.id.root, if (h == null) RowAction.app(context, "/habits") else if (h.ask) RowAction.app(context, "/habits/" + Uri.encode(h.id)) else RowAction.habit(context, h.id, round(context)))
            return v
        }

        /** A tap at the goal clears the day in the widget [context] draws. */
        private fun round(context: Context): Boolean = Look.id(context)?.let { Prefs(context).habitRound(it) } == true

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
            val shape = if (preview) Shape.WIDE else shape(context, id, width)
            if (shape == Shape.TINY && !habits.isNullOrEmpty()) return tiny(context, id, habits, width)
            val row = shape == Shape.ROW
            val rings = !row && prefs.habitRings(id)
            val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_habits_drawn else R.layout.widget_habits)
            back(context, v, prefs.opacity)
            // A small one has no room for it.
            v.header(prefs.headerHidden(id) || shape != Shape.WIDE, pen, bare = prefs.opacity == 0, row = !rings && lines(habits.orEmpty(), prefs.habitParts(id)).firstOrNull() is HabitLine.One)
            if (row) {
                v.setViewVisibility(R.id.no_header, View.GONE)
                v.setInt(R.id.rings_small, "setNumColumns", columns(habits.orEmpty().size, (width / context.resources.displayMetrics.density).toInt()))
                // One row stands in the middle of the height, and nothing of the next shows under it.
                val above = pen.px(((TodayWidget.height(context, id) - RING) / 2f).coerceIn(0f, if (TodayWidget.height(context, id) < 90) 20f else 8f))
                v.setViewPadding(R.id.rings_small, pen.px(6f), above, pen.px(6f), above)
            }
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
            v.setViewVisibility(R.id.list, if (some && !rings && !row) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.rings, if (some && rings) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.rings_small, if (some && row) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.empty_text, if (some) View.GONE else View.VISIBLE)
            if (!preview) for ((view, kind) in listOf(R.id.list to HabitsService.LIST, R.id.rings to HabitsService.RINGS, R.id.rings_small to HabitsService.ROW)) {
                val rows = Intent(context, HabitsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(HabitsService.KIND, kind)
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

        /** One habit, in the look [context] has ([Look]): a row with its last days, or with [rings] a large ring over its name. [small] is for a widget with little room: a line, or a smaller ring in one of [columns]. [streaks] is the room each row of the list leaves for its streak, px. */
        fun habit(context: Context, h: Habit, today: LocalDate, width: Int, rings: Boolean, week: java.time.DayOfWeek? = null, small: Boolean = false, columns: Int = 1, streaks: Int = 0): RemoteViews {
            val pen = Pen(context)
            val day = today.toString()
            val layout = if (small && rings) (if (pen.draws) R.layout.widget_ring_small_drawn else R.layout.widget_ring_small)
            else if (small) (if (pen.draws) R.layout.widget_habit_line_drawn else R.layout.widget_habit_line)
            else if (rings) (if (pen.draws) R.layout.widget_ring_drawn else R.layout.widget_ring) else if (pen.draws) R.layout.widget_habit_drawn else R.layout.widget_habit
            val v = RemoteViews(context.packageName, layout)
            val color = Palette.nearest(h.color)
            val state = h.state(day, day)
            val open = h.open(day)

            ring(context, v, h, state, open, color, pen.px(if (!rings) 18f else if (small) 34f else 46f))
            val round = round(context)
            v.setContentDescription(R.id.check, context.getString(if ((h.goal == 0.0 || round) && (DayState.full(state) != h.avoid)) R.string.habit_undo else R.string.habit_log, h.title))
            // How much is asked for in OpenTodo, whose page for the habit has the field.
            val page = RowAction.fillApp("/habits/" + Uri.encode(h.id))
            v.setOnClickFillInIntent(R.id.check, if (!open) RowAction.fillWeek(h.id) else if (h.ask) page else RowAction.fillHabit(h.id, round))
            // The large rings and a small widget have no days to tap, so there the name leads to them.
            v.setOnClickFillInIntent(R.id.open, if (rings || small) RowAction.fillWeek(h.id) else page)
            if (small) {
                val name = h.title.ifBlank { context.getString(R.string.habit) }
                val checked = checked(h, state, open)
                val ink = if (checked) R.color.muted else if (open) R.color.text else R.color.subtext0
                if (rings) {
                    pen.write(v, R.id.habit_title, name, ink, 11f, (width - pen.px(12f)) / columns - pen.px(4f), center = true, struck = checked)
                    return v
                }
                val streak = h.streak > 0
                v.setViewVisibility(R.id.flame, if (streak) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.habit_facts, if (streak) View.VISIBLE else View.GONE)
                v.tint(context, R.id.flame, R.color.peach)
                val said = h.streak.toString()
                if (streak) pen.write(v, R.id.habit_facts, said, R.color.subtext1, 13.75f, pen.px(40f))
                pen.write(v, R.id.habit_title, name, ink, 13.75f, width - pen.px(Pen.LEAD + 13.2f) - if (streak) pen.px(20f) + pen.wide(said, 13.75f) else 0, struck = checked)
                return v
            }
            if (!rings) v.setOnClickFillInIntent(R.id.days, RowAction.fillWeek(h.id))

            val checked = checked(h, state, open)
            val name = h.title.ifBlank { context.getString(R.string.habit) }
            val ink = if (checked) R.color.muted else if (open) R.color.text else R.color.subtext0
            v.tint(context, R.id.flame, if (h.streak > 0) R.color.peach else R.color.muted)
            if (rings) {
                val room = pen.px(76f)
                pen.write(v, R.id.habit_title, name, ink, 12.45f, room, center = true, struck = checked)
                // There is room for one thing: how far today is, for a habit that is counted.
                val facts = facts(context, h, day, true)
                v.setViewVisibility(R.id.flame, if (facts == null) View.VISIBLE else View.GONE)
                pen.write(v, R.id.habit_facts, facts ?: if (h.streak > 0) h.streak.toString() else context.getString(R.string.habit_no_streak), R.color.subtext1, 11.5f, room - if (facts == null) pen.px(15.4f) else 0)
                return v
            }
            val shown = days(width, pen)
            val streak = pen.wide(h.streak.toString(), 13.75f)
            val column = maxOf(streak, streaks)
            pen.write(v, R.id.habit_facts, h.streak.toString(), if (h.streak > 0) R.color.subtext1 else R.color.muted, 13.75f, column)
            // Less the space after the streak: with a bullet in it, unless the names need that room.
            val most = width - pen.px(Pen.LEAD + 13.2f + shown * DAY + 6f + 14f) - column
            val bullet = most >= pen.px(105f)
            val room = most - pen.px(if (bullet) 15f else 8f)
            v.setViewPadding(R.id.streak, 0, 0, column - streak + pen.px(if (bullet) 6f else 8f), 0)
            v.setViewVisibility(R.id.bullet, if (bullet) View.VISIBLE else View.GONE)
            v.tint(context, R.id.bullet, R.color.muted)
            // The numbers alone where the whole name would not stand beside it, and nothing where it still would not.
            val says = if (state == DayState.SLIPPED) listOf(context.getString(R.string.habit_slipped)) else listOf(false, true).mapNotNull { facts(context, h, day, it) }
            val amount = says.map { "($it)" }.firstOrNull { pen.wide(name, 13.75f) + pen.px(6f) + pen.wide(it, 13.75f) <= room }
            v.setViewVisibility(R.id.habit_amount, if (amount == null) View.GONE else View.VISIBLE)
            val said = if (amount == null) 0 else pen.wide(amount, 13.75f)
            if (amount != null) pen.write(v, R.id.habit_amount, amount, R.color.subtext1, 13.75f, said)
            pen.write(v, R.id.habit_title, name, ink, 13.75f, room - if (amount == null) 0 else said + pen.px(6f), lines = 2, struck = checked)

            v.setViewVisibility(R.id.days, if (shown > 0) View.VISIBLE else View.GONE)
            // A day ahead is not there yet, whatever it will be.
            for ((dot, d) in DOTS.zip(dates(today, week))) dot(context, v, dot, if (d > today) null else h.state(d.toString(), day), color)
            return v
        }

        /** How wide the widest streak of [lines] is, px: what each leaves for its own, for the names to line up. */
        fun streaks(context: Context, lines: List<HabitLine>): Int = Pen(context).let { pen -> lines.maxOfOrNull { if (it is HabitLine.One) pen.wide(it.habit.streak.toString(), 13.75f) else 0 } ?: 0 }

        /** Checked today: done, or for one to avoid, slipped. */
        private fun checked(h: Habit, state: String?, open: Boolean): Boolean = open && if (h.avoid) state == DayState.SLIPPED else DayState.full(state)

        /** The streak, and how far today or the week is. */
        fun said(context: Context, h: Habit, day: String): String = listOfNotNull(if (h.streak > 0) h.streak.toString() else context.getString(R.string.habit_no_streak), facts(context, h, day, false)).joinToString(" · ")

        /** "5 of 8 glasses", or "2 of 3 this week", and past the goal "10 glasses" or "4 this week"; [short] is the numbers alone. */
        private fun facts(context: Context, h: Habit, day: String, short: Boolean): String? = when {
            h.goal > 0 -> amount(context, h, day, short)
            h.target > 0 && h.kept > h.target -> if (short) h.kept.toString() else context.getString(if (h.period == "month") R.string.habit_goal_month else R.string.habit_goal_week, h.kept)
            h.target > 0 && short -> context.getString(R.string.habit_amount, h.kept.toString(), h.target.toString(), "").trim()
            h.target > 0 -> context.getString(if (h.period == "month") R.string.habit_month else R.string.habit_week, h.kept, h.target)
            else -> null
        }

        /** How much of its goal a habit that is counted has on [day]; past it, how much there is. */
        fun amount(context: Context, h: Habit, day: String, short: Boolean = false): String {
            val n = h.amount(day)
            // As it is shown: 2.04 of 2 is not past it.
            if (Math.round((n - h.goal) * 10) <= 0) return context.getString(R.string.habit_amount, number(n), number(h.goal), if (short) "" else Units.of(h.goal, h.unit)).trim()
            return if (short) number(n) else "${number(n)} ${Units.of(n, h.unit)}".trim()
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

        /** The list's lines: the habits, and with [split] the time of day over those that are for it. When none is for any, there is nothing to split. */
        fun lines(habits: List<Habit>, split: Boolean): List<HabitLine> {
            if (!split || habits.all { it.part == null }) return habits.map { HabitLine.One(it) }
            return habits.groupBy { it.part ?: DayPart.ANY }.toSortedMap(compareBy({ DayPart.rank(it) }, { it })).flatMap { (part, own) -> listOf(HabitLine.Part(part)) + own.map { HabitLine.One(it) } }
        }

        /** One of [lines]. */
        fun line(context: Context, line: HabitLine, today: LocalDate, width: Int, rings: Boolean, week: java.time.DayOfWeek?, small: Boolean = false, columns: Int = 1, streaks: Int = 0): RemoteViews = when (line) {
            is HabitLine.Part -> RowViews.part(context, line.part, width)
            is HabitLine.One -> habit(context, line.habit, today, width, rings, week, small, columns, streaks)
        }

        /** The days the dots stand for: the seven up to [today], or the week it is in from its [start] on. */
        fun dates(today: LocalDate, start: java.time.DayOfWeek?): List<LocalDate> {
            val first = if (start == null) today.minusDays(DAYS - 1L) else today.with(java.time.temporal.TemporalAdjusters.previousOrSame(start))
            return List(DAYS) { first.plusDays(it.toLong()) }
        }

        /** A day: full when kept, faint for a part of it, an outline for today still to do, a cross for a slip, a speck for a day off. */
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
        HabitsFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID), intent.getIntExtra(KIND, LIST))

    companion object {
        /** Which of the widget's lists it is for. */
        const val KIND = "list"
        const val LIST = 0
        const val RINGS = 1
        const val ROW = 2
    }
}

/** The habits, read from the cache each time the launcher is told the data changed. */
class HabitsFactory(private val context: Context, private val widget: Int, private val kind: Int) : RemoteViewsService.RemoteViewsFactory {
    private var lines: List<HabitLine> = emptyList()
    private var today: LocalDate = LocalDate.now()
    private var width = 0
    private val rings = kind != HabitsService.LIST
    private var small = false
    private var columns = 1
    private var streaks = 0

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        today = LocalDate.now()
        width = TodayWidget.width(context, widget)
        val shape = HabitWidget.shape(context, widget, width)
        small = kind == HabitsService.ROW || (!rings && shape == HabitWidget.Companion.Shape.NARROW)
        val habits = Habits.shown(context, widget).orEmpty()
        val wide = (width / context.resources.displayMetrics.density).toInt()
        columns = HabitWidget.columns(habits.size, wide)
        lines = when {
            kind == HabitsService.ROW -> HabitWidget.row(habits, today.toString(), Habits.held(context), wide, TodayWidget.height(context, widget)).map { HabitLine.One(it) }
            // The headings are left out where they would take the room of the habits.
            else -> HabitWidget.lines(habits, !rings && Prefs(context).habitParts(widget) && !(small && TodayWidget.height(context, widget) in 1 until 200))
        }
        streaks = HabitWidget.streaks(Look.of(context, widget), lines)
    }

    override fun getCount(): Int = lines.size
    override fun getItemId(position: Int): Long = lines.getOrNull(position)?.let { if (it is HabitLine.One) it.habit.id else "part:" + (it as HabitLine.Part).part }?.hashCode()?.toLong() ?: position.toLong()
    override fun hasStableIds(): Boolean = true
    // A habit in each of its ways and a time of day, each with the phone's font and with words drawn as pictures.
    override fun getViewTypeCount(): Int = 11
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)
    override fun getViewAt(position: Int): RemoteViews = lines.getOrNull(position)?.let { HabitWidget.line(Look.of(context, widget), it, today, width, rings, Prefs(context).habitWeek(widget), small, columns, streaks) } ?: loadingView
}

/** A line of the habits list: a time of day, or a habit under it. */
sealed interface HabitLine {
    data class Part(val part: String) : HabitLine
    data class One(val habit: Habit) : HabitLine
}

/** The units people count a habit in, as they wrote them. */
object Units {
    /** Not said with an s: short forms, and what is not counted by the piece. */
    private val SAME = setOf("min", "mins", "sec", "cal", "kcal", "gal", "tsp", "tbsp", "kms", "lbs", "mph", "kph", "bpm", "feet", "water", "milk", "juice", "food", "fruit", "work", "time", "sleep", "exercise", "reading", "people", "percent",
        "men", "women", "children", "teeth", "protein", "sugar", "fiber", "fibre", "salt", "sodium", "caffeine", "tea", "money", "cash", "homework", "practice", "cardio", "yoga", "meditation", "writing", "running", "walking", "studying", "training")

    /** [unit] as it goes with [n]: "1 of 1 bottle", "1 of 2 bottles". */
    fun of(n: Double, unit: String): String = if (n > 1) many(unit) else unit.trim()

    /** [unit] for more than one: "cup" as "cups". Only a plain English word; any other stays as it is. */
    fun many(unit: String): String {
        val u = unit.trim()
        val low = u.lowercase()
        if (java.util.Locale.getDefault().language != "en" || low in SAME || u.length < 3 || u.any { it !in 'a'..'z' && it !in 'A'..'Z' } || u == u.uppercase()) return u
        return when {
            low.endsWith("ss") || low.endsWith("x") || low.endsWith("ch") || low.endsWith("sh") -> u + "es"
            low.endsWith("s") -> u
            low.endsWith("y") && low[low.length - 2] !in "aeiou" -> u.dropLast(1) + "ies"
            else -> u + "s"
        }
    }
}
