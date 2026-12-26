package io.github.titandrive.otterdo

import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Toast
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** The buttons of a reminder's notification: which there are, the order they are kept in, and which are shown. */
object NotifButtons {
    const val COMPLETE = "complete"
    const val SCHEDULE = "schedule"
    const val SNOOZE = "snooze"
    const val TOMORROW = "tomorrow"
    const val WEEKEND = "weekend"
    const val SNOOZE_FOR = "snooze_for"

    /** Android shows no more than this on a notification. */
    const val MOST = 3

    /** Every button by its name, in the order they come in; the first three are shown until others are chosen. */
    val ALL = linkedMapOf(
        COMPLETE to "Complete",
        SCHEDULE to "Schedule",
        SNOOZE to "Snooze",
        TOMORROW to "Tomorrow",
        WEEKEND to "This weekend",
        SNOOZE_FOR to "Snooze for\u2026",
    )
    val FIRST = setOf(COMPLETE, SCHEDULE, SNOOZE)

    /** The order [saved] says; a button it does not know of (new in an update) goes at the end. */
    fun order(saved: String?): List<String> {
        val kept = saved.orEmpty().split(',').filter { it in ALL }.distinct()
        return kept + ALL.keys.filter { it !in kept }
    }

    /** The ones to show: [FIRST] until chosen (null), and none when all were hidden. */
    fun shown(saved: String?): Set<String> = if (saved == null) FIRST else saved.split(',').filter { it in ALL }.distinct().take(MOST).toSet()

    /** What a notification gets, in order. */
    fun of(prefs: Prefs): List<String> = shown(prefs.notifButtonsShown).let { on -> order(prefs.notifButtons).filter { it in on } }

    /** The day [TOMORROW] or [WEEKEND] moves a task to: the weekend's own day (Settings) is next week's once it is here, as in the date pane. */
    fun day(which: String, today: LocalDate, weekend: Int): LocalDate? = when (which) {
        TOMORROW -> today.plusDays(1)
        WEEKEND -> today.with(TemporalAdjusters.next(DayOfWeek.of(weekend)))
        else -> null
    }

    /** What the button says [today]. */
    fun label(which: String, today: LocalDate, weekend: Int): String =
        if (which == WEEKEND && today.dayOfWeek.value == weekend) "Next weekend" else ALL.getValue(which)

    /** The clock times "this evening" and "tomorrow morning" mean. */
    val EVENING: LocalTime = LocalTime.of(18, 0)
    val MORNING: LocalTime = LocalTime.of(9, 0)

    /** The choices of "Snooze for\u2026" at [now]: the words and when each brings the reminder back. */
    fun snoozes(now: LocalDateTime): List<Pair<String, LocalDateTime>> = listOfNotNull(
        "10 minutes" to now.plusMinutes(10),
        "30 minutes" to now.plusMinutes(30),
        "1 hour" to now.plusHours(1),
        "3 hours" to now.plusHours(3),
        // Not when it is as good as here.
        ("This evening" to now.toLocalDate().atTime(EVENING)).takeIf { now.toLocalTime() < EVENING.minusMinutes(30) },
        "Tomorrow morning" to now.toLocalDate().plusDays(1).atTime(MORNING),
    )
}

/** "Snooze for\u2026" on a reminder's notification: how long, or until when. The notification stays until one is picked. */
class SnoozeActivity : PickerActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (twice) return
        sheet(R.layout.activity_menu)
        val items = findViewById<LinearLayout>(R.id.items)
        items.addView(text(getString(R.string.notif_snooze_for), R.color.muted, 12f).apply { setPadding(px(16f), px(8f), px(16f), px(6f)) })
        fun row(icon: Int, label: String, note: String?, tap: () -> Unit) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16f), 0, px(16f), 0)
                setBackgroundResource(ripple())
                setOnClickListener { tap() }
            }
            r.addView(glyph(icon, R.color.mauve), LinearLayout.LayoutParams(px(22f), px(22f)))
            r.addView(text(label, R.color.text, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(14f) })
            if (note != null) r.addView(text(note, R.color.muted, 13f))
            items.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, px(48f)))
        }
        val now = LocalDateTime.now()
        val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", Locale.ENGLISH)
        for ((words, at) in NotifButtons.snoozes(now)) {
            val length = java.time.Duration.between(now, at)
            val named = at.toLocalTime() == NotifButtons.EVENING || at.toLocalTime() == NotifButtons.MORNING
            row(if (named) R.drawable.ic_sun else R.drawable.ic_clock, words, clock.format(at)) {
                // A length counts from the tap.
                until(if (named) at else LocalDateTime.now().plus(length))
            }
        }
        row(R.drawable.ic_cal, "Choose Date/Time", null) {
            pickWhen(LocalDate.now(), null) { day, time ->
                val at = day.atTime(time ?: NotifButtons.MORNING)
                if (at.isAfter(LocalDateTime.now())) until(at) else Toast.makeText(this, R.string.time_passed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun until(at: LocalDateTime) {
        Reminders.snooze(this, intent, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        finish()
    }
}
