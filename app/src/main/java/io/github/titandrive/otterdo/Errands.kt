package io.github.titandrive.otterdo

import org.json.JSONArray
import org.json.JSONObject

/**
 * A place and what is done there: one thing makes one task that names both ("Pick up the cake at
 * the bakery"), more make the place the task and the things its sub-tasks. The assistants are told
 * so and mostly do it; where one did not, it is put right here. English alone: in other languages
 * their answer stands.
 */
object Errands {
    /** In a task's source, for a title [join] made: the place's own title, the thing done there, and the title made of them. */
    const val KEY = "errand"

    private val GO = Regex("(?:go|drive|head|run|walk|stop|swing|pop)(?: over| down| back| out)? (?:to|by|at|into) (.+)", RegexOption.IGNORE_CASE)
    private val GET = Regex("(get|buy|grab|pick up) (.+)", RegexOption.IGNORE_CASE)
    private val ARTICLE = Regex("^(?:the|a|an|some|more) ", RegexOption.IGNORE_CASE)
    private val AND = Regex(",? and |, ", RegexOption.IGNORE_CASE)
    private val ALSO = Regex("^\\W*(?:and|also|plus)\\b", RegexOption.IGNORE_CASE)
    private val MORE = Regex(" (?:and|for) |,", RegexOption.IGNORE_CASE)

    private fun texts(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it).trim() }.filter { it.isNotEmpty() }
    /**
     * Named for the place alone, or anew ("call it groceries"), the task [old] keeps what was to be done
     * there: it stood in the title and nowhere else. Not when it is what was taken back.
     */
    private fun kept(o: JSONObject, old: String, title: String, subs: List<String>, now: String): Boolean {
        val at = old.lastIndexOf(" at ").takeIf { it > 0 } ?: return false
        val place = GO.matchEntire(title)?.groupValues?.get(1)
        val head = old.take(at)
        val get = GET.matchEntire(head)?.groupValues?.get(2)
        val there = place != null && plain(place) == plain(old.drop(at + 4)) && subs.isNotEmpty() && !BACK.containsMatchIn(now)
        if (!there && !(get != null && CALL.containsMatchIn(now))) return false
        val things = get?.split(AND)?.map { it.trim().replace(ARTICLE, "") }?.filter { it.isNotEmpty() } ?: listOf(head)
        val said = plain(title) + subs.flatMap { plain(it) }
        val lost = things.filter { t -> plain(t).none { it in said } }
        if (lost.isEmpty()) return false
        put(o, title, lost.map(::capital) + subs)
        return true
    }

    private val BACK = Regex("\\b(?:no|not|don't|instead|forget|never|scratch|skip|actually|rather|without)\\b", RegexOption.IGNORE_CASE)
    private val CALL = Regex("\\b(?:call|name|rename) (?:it|that|this)\\b", RegexOption.IGNORE_CASE)
    private fun plain(s: String) = s.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() && it !in LITTLE }
    private val LITTLE = setOf("the", "a", "an", "some", "more", "my", "our", "his", "her", "their")
    private fun capital(s: String) = s.replaceFirstChar { it.uppercase() }
    private fun put(o: JSONObject, title: String, subs: List<String>) {
        o.put("title", title).put("subtasks", JSONArray(subs.distinctBy { it.lowercase().replace(ARTICLE, "") }))
        o.remove(KEY)
    }

    /** A place with the one thing just put under it becomes that thing at the place. [heard] tells "get tulips" from "Tulips". */
    fun join(o: JSONObject, heard: String) {
        val title = o.optString("title").trim()
        // The title says it already: "Return books at the library", "Return my books".
        texts(o.optJSONArray("subtasks")).singleOrNull()?.let { only ->
            val at = title.lastIndexOf(" at ")
            if (at > 0 && plain(only) == plain(title.take(at))) o.put("subtasks", JSONArray())
        }
        val place = GO.matchEntire(title)?.groupValues?.get(1) ?: return
        val sub = texts(o.optJSONArray("subtasks")).singleOrNull() ?: return
        // In the title as well: "Stop at the florist for tulips", "Tulips".
        if (Regex("\\b" + Regex.escape(sub) + "$", RegexOption.IGNORE_CASE).containsMatchIn(place)) {
            o.put("subtasks", JSONArray())
            return
        }
        if (MORE.containsMatchIn(place)) return
        val words = sub.split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
        val verb = Regex("\\b(get|buy|grab|pick up|for)\\s+(?:(?:the|a|an|some|more)\\s+)?$words\\b", RegexOption.IGNORE_CASE).find(heard)?.groupValues?.get(1)?.lowercase()
        // As it was heard, a name keeps its capital.
        val small = if (Regex("\\b" + Regex.escape(sub.substringBefore(' ').lowercase()) + "\\b").containsMatchIn(heard)) sub.replaceFirstChar { it.lowercase() } else sub
        val thing = when {
            verb != null -> (if (verb == "for") "get" else verb) + " " + small
            ' ' !in sub -> "get $small"
            else -> small
        }
        val whole = capital(if (thing.contains(place, true)) thing else "$thing at $place")
        o.put("title", whole).put("subtasks", JSONArray()).put(KEY, JSONArray(listOf(title, sub, whole)))
    }

    /** The other way about: with the words [now] another thing came to the one at a place, [task], as a sub-task beside it or into its title. */
    fun part(o: JSONObject, task: Said, now: String) {
        val old = task.title
        val title = o.optString("title").trim()
        val subs = texts(o.optJSONArray("subtasks"))
        // Made by [join], and not renamed since.
        val made = texts(o.optJSONArray(KEY)).takeIf { it.size == 3 && it[2] == old }
        if (made == null) o.remove(KEY)
        if (title == old) {
            if (subs.isEmpty()) return
            if (made != null) put(o, made[0], listOf(made[1]) + subs)
            // "Buy pills at the pharmacy", "and cough syrup". Without the "and" it may be what the thing is made of: "groceries", "milk, eggs".
            else if (task.subs.isEmpty() && ALSO.containsMatchIn(now)) {
                val at = old.lastIndexOf(" at ")
                val on = GO.matchEntire(old)?.let { old.indexOf(" for ") } ?: -1
                val thing = GET.matchEntire(if (at > 0) old.take(at) else "")?.groupValues?.get(2)
                if (on > 0) put(o, old.take(on), listOf(capital(old.drop(on + 5).replace(ARTICLE, ""))) + subs)
                else if (thing != null) put(o, "Go to " + old.drop(at + 4), listOf(capital(thing.replace(ARTICLE, ""))) + subs)
            }
            return
        }
        o.remove(KEY)
        if (kept(o, old, title, subs, now)) return
        val at = old.lastIndexOf(" at ")
        val on = GO.matchEntire(old)?.let { old.indexOf(" for ") } ?: -1
        val (head, goal, all) = when {
            on > 0 && title.startsWith(old.take(on + 5), true) -> Triple(old.drop(on + 5), old.take(on), title.drop(on + 5))
            at > 0 && title.endsWith(old.drop(at), true) -> Triple(old.take(at), "Go to " + old.drop(at + 4), title.dropLast(old.length - at))
            else -> return
        }
        if (!all.startsWith(head, true)) return
        val rest = all.drop(head.length)
        val more = AND.matchAt(rest, 0)?.let { rest.drop(it.value.length).split(AND) }?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (more.isEmpty()) return
        val get = GET.matchEntire(head)
        val things = if (get != null || on > 0) (listOf(get?.groupValues?.get(2) ?: head) + more).map { it.replace(ARTICLE, "") } else listOf(head) + more
        put(o, made?.get(0) ?: goal, things.map(::capital) + subs)
    }
}
