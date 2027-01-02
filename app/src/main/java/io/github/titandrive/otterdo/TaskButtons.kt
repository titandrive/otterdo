package io.github.titandrive.otterdo

import java.time.LocalDate

/** The buttons of a task's pane: which there are, the order they are kept in, and how many stand in a row. */
object TaskButtons {
    const val DESCRIPTION = "description"
    const val PRIORITY = "priority"
    const val REMINDERS = "reminders"
    const val LABELS = "labels"
    const val DEADLINE = "deadline"
    const val MOVE = "move"
    const val TOMORROW = "tomorrow"
    const val WEEKEND = "weekend"
    const val NEXT_WEEK = "next_week"
    const val NEXT_WEEKEND = "next_weekend"

    /** No more than this are shown at once. */
    const val MOST = 6

    /** Every button by its name, in the order they come in. */
    val ALL = linkedMapOf(
        DESCRIPTION to "Details",
        PRIORITY to "Priority",
        REMINDERS to "Remind",
        LABELS to "Labels",
        DEADLINE to "Deadline",
        MOVE to "Move",
        TOMORROW to "Tomorrow",
        WEEKEND to "Weekend",
        NEXT_WEEK to "Next week",
        NEXT_WEEKEND to "Next weekend",
    )

    /** Those that put the task on a day; hidden until they are chosen. */
    val DAYS = setOf(TOMORROW, WEEKEND, NEXT_WEEK, NEXT_WEEKEND)

    /** The order [saved] says; a button it does not know of (new in an update) goes at the end. */
    fun order(saved: String): List<String> {
        val kept = saved.split(',').filter { it in ALL }.distinct()
        return kept + ALL.keys.filter { it !in kept }
    }

    /** Those left out: as [saved] says, and the ones for a day as long as the order kept with it, [known], has none of them. */
    fun hidden(saved: String, known: String): Set<String> = saved.split(',').filterTo(LinkedHashSet()) { it in ALL } + (DAYS - known.split(',').toSet())

    /** What the pane shows, in order. */
    fun shown(prefs: Prefs): List<String> = hidden(prefs.taskButtonsHidden, prefs.taskButtons).let { off -> order(prefs.taskButtons).filter { it !in off }.take(MOST) }

    /**
     * The day [which] means, as in the date pane: weeks begin on [week], the weekend is [weekend] (1 Monday to 7 Sunday).
     * On that very day the weekend to come is the next one already, so both go there.
     */
    fun day(which: String, today: LocalDate, week: Int, weekend: Int): LocalDate? = when (which) {
        TOMORROW -> today.plusDays(1)
        WEEKEND -> NotifButtons.day(NotifButtons.WEEKEND, today, weekend)
        NEXT_WEEK -> NotifButtons.day(NotifButtons.WEEKEND, today, week)
        NEXT_WEEKEND -> NotifButtons.day(NotifButtons.WEEKEND, today, weekend)?.plusWeeks(if (today.dayOfWeek.value == weekend) 0 else 1)
        else -> null
    }
}
