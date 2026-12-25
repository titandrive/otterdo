package io.github.titandrive.otterdo

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** OpenTodo's repeat rules as they read on screen. A rule is a phrase in English (docs/recurrence.md), kept as the server has it. */
object Repeat {
    val CHOICES = listOf("every day", "every weekday", "every week", "every 2 weeks", "every month", "every year")
    private val NAMES = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday|january|february|march|april|may|june|july|august|september|october|november|december)\\b")
    private val DATE = Regex("\\b\\d{4}-\\d\\d-\\d\\d\\b")

    private fun day(pattern: String, d: LocalDate) = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).format(d)

    /** `every 2nd tuesday until 2026-12-31` as "Every 2nd Tuesday until Dec 31, 2026". */
    fun words(rule: String): String = rule.replace(NAMES) { it.value.replaceFirstChar { c -> c.uppercase() } }
        .replace(DATE) { m -> runCatching { day("MMM d, yyyy", LocalDate.parse(m.value)) }.getOrDefault(m.value) }
        .replaceFirstChar { it.uppercase() }

    /** What a rule that only counts takes from the day the task is due: "on Friday", "on the 25th", "on Dec 25"; null for one that says it all. */
    fun on(rule: String, due: LocalDate): String? = when (rule.replace(Regex("^every \\d+ (\\w+?)s$"), "every $1")) {
        "every week" -> "on " + day("EEEE", due)
        "every month" -> "on the " + ordinal(due.dayOfMonth)
        "every year" -> "on " + day("MMM d", due)
        else -> null
    }

    private fun ordinal(n: Int) = "$n" + when {
        n in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }
}
