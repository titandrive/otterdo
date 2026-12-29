package io.github.titandrive.otterdo

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * "Add toilet paper to the shopping list": finds the open task that was meant among the ones on the
 * phone. The assistant only says which name was spoken ([KEY]); no title of a task is sent to it.
 */
object Into {
    /** In a task's source: the list or task its sub-tasks are to go to, as it was spoken. */
    const val KEY = "add_to"
    /** In a task's source: the id of the one picked by hand, or [NEW]. */
    const val PICKED = "into"
    const val NEW = "new"
    /** In a task's source: the number that was said of the choices shown for it; how many of those there are, which is all the assistant is told of them; and that they were asked for with a tap. */
    const val PICK = "pick"
    const val OPTIONS = "options"
    const val OPEN = "open"

    /** A task that others can be added to. [items] are its open sub-tasks, [day] the date it is due. */
    class Target(val id: String, val title: String, val projectId: String?, val items: List<String>, val day: String? = null)

    /** The tasks a name can stand for, the likeliest first; [clear] when there is no doubt about it. */
    class Found(val all: List<Target>, val clear: Boolean)

    private val LITTLE = setOf("the", "a", "an", "my", "our", "your", "that", "this", "to", "for", "of", "and", "one", "task", "existing")
    /** Says what kind of thing it is, not which. */
    private val KIND = setOf("list", "todo")
    private val SHOP = setOf("grocery", "shopping", "food", "supermarket")

    /** The words of a name that tell it from others, each in the singular. */
    private fun words(s: String): List<String> = s.lowercase().replace(Regex("['\u2019]s?\\b"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in LITTLE }.map(::one)
    private fun one(w: String) = when {
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    /** "My list": says no more than that it is one. */
    private fun bare(name: String) = words(name).all { it in KIND }

    /** Whether two names have a word in common that tells. */
    fun akin(a: String, b: String) = words(a).any { it !in KIND && it in words(b) }

    fun same(a: String, b: String) = words(a).let { it.isNotEmpty() && it == words(b) }

    /** One letter more, less or other: as far as a recogniser may be off. */
    private fun near(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length, b.length) < 5 || kotlin.math.abs(a.length - b.length) > 1) return false
        val i = a.zip(b).takeWhile { it.first == it.second }.size
        val x = a.drop(i)
        val y = b.drop(i)
        return x.drop(1) == y.drop(1) || x == y.drop(1) || x.drop(1) == y
    }

    /** 3: the same name. 2: all that was said is in the title. 1: something like it, to be asked about. 0: another. */
    fun likeness(name: String, t: Target): Int {
        val said = words(name)
        val title = words(t.title)
        if (said.isEmpty() || title.isEmpty()) return 0
        if (said == title) return 3
        val a = said.filter { it !in KIND }
        val b = title.filter { it !in KIND }
        // "The list" alone is only one that is called just that.
        if (a.isEmpty() || b.isEmpty()) return 0
        if (a.toSet() == b.toSet()) return 3
        if (b.containsAll(a)) {
            // One word of a long title may be there for another reason: "the party", "Buy shoes for the party".
            return if (t.items.isNotEmpty() || "list" in title || b.size - a.size <= 1 && a.size > 1) 2 else 1
        }
        if (a.containsAll(b)) return 1
        fun alike(x: String, y: String) = near(x, y) || (x in SHOP && y in SHOP)
        return if (a.all { x -> b.any { alike(x, it) } }) 1 else 0
    }

    private val DAY = Regex("\\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)(?:['\u2019]?s)?\\b", RegexOption.IGNORE_CASE)

    /** "Tomorrow's grocery list" as the day and what is left of the name. English alone. */
    private fun dated(name: String, today: LocalDate): Pair<LocalDate, String>? {
        val m = DAY.findAll(name).singleOrNull() ?: return null
        val day = when (val w = m.groupValues[1].lowercase()) {
            "today", "tonight" -> today
            "tomorrow" -> today.plusDays(1)
            else -> today.with(TemporalAdjusters.nextOrSame(DayOfWeek.valueOf(w.uppercase())))
        }
        return name.removeRange(m.range).takeIf { words(it).isNotEmpty() }?.let { day to it }
    }

    /**
     * The [targets] that [name] can stand for. A day in the name, or else the one said with it, [day], tells
     * the list due then from others alike. Among equals one with sub-tasks comes first, then the one added to last, by [recent].
     */
    fun find(name: String, targets: List<Target>, recent: List<String> = emptyList(), day: String? = null, today: LocalDate = LocalDate.now()): Found {
        // Unless the day is part of what a list is called.
        val named = dated(name, today)?.takeIf { targets.none { t -> likeness(name, t) > 1 } }
        if (named != null) {
            val rest = find(named.second, targets, recent, named.first.toString(), today)
            // None on that day: it may be another that was meant.
            return Found(rest.all, rest.clear && (rest.all.isEmpty() || rest.all[0].day == named.first.toString()))
        }
        val by = targets.map { it to likeness(name, it) }.filter { it.second > 0 }.sortedWith(
            compareByDescending<Pair<Target, Int>> { it.second }.thenByDescending { day != null && it.first.day == day }.thenByDescending { it.first.items.isNotEmpty() }
                .thenBy { recent.indexOf(it.first.id).let { i -> if (i < 0) Int.MAX_VALUE else i } },
        )
        val best = by.firstOrNull()?.second ?: return Found(emptyList(), true)
        return Found(by.map { it.first }, best > 1 && (by.count { it.second == best } == 1 || day != null && by.count { it.second == best && it.first.day == day } == 1))
    }

    /** Whether [item] is among the [there] already. */
    fun has(there: List<String>, item: String) = there.any { same(it, item) }

    /** The open tasks of [s], with those waiting to be sent; none that is ticked, a habit, a sub-task or in an archived project. */
    fun targets(s: Snapshot?, waiting: List<Task>, ticked: Set<String>): List<Target> {
        val subs = s?.subs.orEmpty().filter { it.id !in ticked }.groupBy({ it.parentId }, { it.title })
        val more = waiting.filter { it.parentId != null }.groupBy({ it.parentId!! }, { it.title })
        val days = (s?.tasks.orEmpty() + waiting).associate { it.id to it.due?.date }
        fun target(id: String, title: String, project: String?) = Target(id, title, project, subs[id].orEmpty() + more[id].orEmpty(), days[id])
        return (s?.tasks.orEmpty() + waiting).filter { it.parentId == null && !it.habit }.map { Triple(it.id, it.title, it.projectId) }
            .plus(s?.others.orEmpty().map { Triple(it.id, it.title, it.projectId) })
            .filter { it.first !in ticked && it.second.isNotBlank() && s?.projects?.get(it.third)?.archived != true }
            .distinctBy { it.first }.map { target(it.first, it.second, it.third) }
    }

    private val NUMBERS = listOf("one|1|first", "two|2|second", "three|3|third", "four|4|fourth", "five|5|fifth", "six|6|sixth", "seven|7|seventh")
    private const val ENDS = "(?=\\W*(?:$|please\\b|and\\b|also\\b|then\\b|plus\\b))"
    private val COUNTED = Regex("\\b(?:number|option|choice) (\\w+)$ENDS", RegexOption.IGNORE_CASE)
    private val PLACED = Regex("\\bthe (\\w+) (?:one|option|choice|list)$ENDS", RegexOption.IGNORE_CASE)

    /**
     * The number of a choice in the words [now], when an assistant passed over it: "number two" and, of
     * [options] that are shown, "the second one" or "the last one". Not "number two pencils". English alone.
     */
    fun number(now: String, options: Int): Int? {
        val counted = COUNTED.findAll(now).lastOrNull()?.groupValues?.get(1)?.lowercase()
        val word = counted ?: PLACED.findAll(now).lastOrNull()?.groupValues?.get(1)?.lowercase()?.takeIf { options > 0 } ?: return null
        if (counted == null && word == "last") return options
        return (NUMBERS.indexOfFirst { word in it.split('|') } + 1).takeIf { it > 0 && (options == 0 || it <= options) }
    }

    private fun texts(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it).trim() }.filter { it.isNotEmpty() }

    /**
     * Puts a change [c] that names a list to add to in one shape: the list in the title, the things in
     * add_subtasks. A name that is a project's ("add it to Home") is where the task goes, not a list:
     * such a change becomes a plain task for each thing, returned in its place. So does one for "my list",
     * unless there is a task called that, as [there] tells.
     */
    fun tidy(c: JSONObject, projects: List<String>, there: (String) -> Boolean = { false }): List<JSONObject> {
        val name = c.str(KEY)?.replace(Regex("\\s+"), " ")?.trim()?.replace(Regex("^(?:the|my|our) ", RegexOption.IGNORE_CASE), "").orEmpty()
        if (name.isEmpty()) return listOf(c)
        val title = c.optString("title").trim()
        var things = texts(c.optJSONArray("add_subtasks"))
        // The thing in the title, the list only named.
        if (things.isEmpty() && title.isNotEmpty() && !same(title, name) && c.optInt("task", 0) == 0) things = listOf(title)
        val project = projects.firstOrNull { p -> same(p, name) || same("$p list", name) || same("$p project", name) }
        if ((project != null || (bare(name) && !there(name))) && c.optInt("task", 0) == 0) return things.map { t ->
            JSONObject(c.toString()).put("title", t.replaceFirstChar { it.uppercase() }).apply { if (project != null) put("project", project) }.apply { remove(KEY); remove("add_subtasks") }
        }
        return listOf(c.put(KEY, name).put("title", name.replaceFirstChar { it.uppercase() }).put("add_subtasks", JSONArray(things)))
    }
}
