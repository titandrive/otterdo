package io.github.titandrive.otterdo

import android.content.Context
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray

/** What Today says once everything on it is finished. */
object AllDone {
    /** The line and the smaller one under it. */
    val SAYINGS = listOf(
        "You finished everything!" to "Float on, friend.",
        "Nothing left to do." to "Just float.",
        "You otter be proud." to "Every single one, done.",
        "All clear!" to "The day is yours.",
        "Smooth sailing from here." to "See you tomorrow.",
        "Look at you go!" to "Now go lie down.",
        "That's the whole list." to "Snack time.",
        "Done and done." to "Go with the flow.",
        "You did it all!" to "Belly up, feet up.",
        "Nice work today." to "Tomorrow can wait.",
        "Not a task in sight." to "Just calm water.",
        "List: zero. You: one." to "Well played.",
        "Everything's done!" to "Treat yourself to a clam.",
        "You cracked it." to "Like a clam on a rock.",
        "Look, an empty list!" to "You made that happen.",
        "That's a wrap." to "Drift off somewhere nice.",
        "Otterly finished." to "Not one thing left.",
        "You're all caught up." to "Enjoy the quiet.",
        "Every last one!" to "Take the win.",
        "Off the clock." to "Go do something fun.",
        "Sea you tomorrow." to "Nothing left today.",
        "Whatever floats your boat." to "The rest of today is yours.",
        "Water you still doing here?" to "You're finished.",
        "Current status: done." to "Drift accordingly.",
        "Tide's out, tasks are too." to "Go relax.",
        "Your list is empty." to "Your day doesn't have to be.",
        "Smooth waters ahead." to "Nothing on the horizon.",
        "Go with the float." to "You've got nowhere to be.",
        "The coast is clear." to "So is your list.",
        "You're off the hook." to "Nothing left to catch.",
        "Dive into something fun." to "The work's all done.",
        "Still waters." to "Still nothing to do.",
    )

    /** The otters to choose from ([Prefs.otter]): in its own brown, in the theme's colours, or as an outline in the accent. */
    const val BROWN = "brown"
    const val THEME = "theme"
    const val OUTLINE = "outline"
    /** The words alone. */
    const val NONE = "none"
    val OTTERS = listOf(BROWN, THEME, OUTLINE, NONE)

    /** The chosen otter, as large as what it is put in. */
    fun otter(context: Context, which: String): RemoteViews = when (which) {
        THEME -> RemoteViews(context.packageName, R.layout.otter_theme).apply {
            tint(context, R.id.otter_back, R.color.mauve)
            tint(context, R.id.otter_body, R.color.mauve)
            tint(context, R.id.otter_shell, R.color.blue)
        }
        OUTLINE -> RemoteViews(context.packageName, R.layout.otter_outline).apply { tint(context, R.id.otter_line, R.color.mauve) }
        else -> RemoteViews(context.packageName, R.layout.otter_brown)
    }

    /** One a day, so a redraw does not change it, and each comes round once before any does again. */
    fun saying(day: LocalDate): Pair<String, String> =
        SAYINGS[Math.floorMod(day.toEpochDay() * 7, SAYINGS.size.toLong()).toInt()]

    /**
     * When the newest of [tasks] was finished, unix ms, or 0: completed at [since] or later, by [me],
     * and not a habit's day that was skipped. Checked here too, for a server that does not know the range asked for.
     */
    fun newest(tasks: JSONArray, since: Long, me: String?): Long =
        (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
            .filter { it.isNull("deleted_at") && !it.optBoolean("skipped", false) }
            .filter { o -> me == null || (o.str("completed_by") ?: o.str("assignee_id") ?: me) == me }
            .maxOfOrNull { it.optLong("completed_at", 0) }?.takeIf { it >= since } ?: 0

    /** Whether one of [times], unix ms, is on [day]. */
    fun on(day: LocalDate, zone: ZoneId, times: List<Long>): Boolean =
        times.any { it > 0 && Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == day }
}
