package io.github.titandrive.otterdo

/** The buttons of a task's pane: which there are, the order they are kept in, and how many stand in a row. */
object TaskButtons {
    const val DESCRIPTION = "description"
    const val PRIORITY = "priority"
    const val REMINDERS = "reminders"
    const val LABELS = "labels"
    const val DEADLINE = "deadline"
    const val MOVE = "move"

    /** Every button by its name, in the order they come in. */
    val ALL = linkedMapOf(
        DESCRIPTION to "Details",
        PRIORITY to "Priority",
        REMINDERS to "Remind",
        LABELS to "Labels",
        DEADLINE to "Deadline",
        MOVE to "Move",
    )

    /** The order [saved] says; a button it does not know of (new in an update) goes at the end. */
    fun order(saved: String): List<String> {
        val kept = saved.split(',').filter { it in ALL }.distinct()
        return kept + ALL.keys.filter { it !in kept }
    }

    fun hidden(saved: String): Set<String> = saved.split(',').filterTo(LinkedHashSet()) { it in ALL }
}
