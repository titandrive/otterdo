package io.github.titandrive.otterdo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The account's own names for the four priorities (OpenTodo's Settings, General, Priorities). A level
 * without one keeps its number (4, what every task starts at, is no priority), and a task's priority is the number whatever it is called.
 */
object Priorities {
    /** The longest name shown, as in OpenTodo. */
    private const val LONGEST = 24
    private const val FIELD = "priority_name_"

    /** The name of [p]: the account's own, or the default while it has none, or one that shows nothing. */
    fun name(context: Context, p: Int): String =
        Prefs(context).priorityNames.getOrNull(p - 1)?.takeIf { shows(it) } ?: if (p == 4) "No priority" else "Priority $p"

    /** What stands for no letter or picture. */
    private val BLANK = setOf(
        Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
        Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
    ).mapTo(HashSet()) { it.toInt() }

    /** Whether there is anything to see in [name]. Some characters are letters by kind and drawn as nothing, so it is measured too. */
    private fun shows(name: String): Boolean {
        if (name.codePoints().toArray().all { Character.getType(it) in BLANK }) return false
        val bounds = android.graphics.Rect()
        android.graphics.Paint().apply { textSize = 40f }.getTextBounds(name, 0, name.length, bounds)
        return !bounds.isEmpty
    }

    /** The four names in a row of the account's preferences, each on one line; empty for a level without one. */
    fun of(prefs: JSONObject): List<String> = (1..4).map { n ->
        val name = prefs.str(FIELD + n).orEmpty().replace(Regex("\\s+"), " ").trim()
        if (name.codePointCount(0, name.length) > LONGEST) name.substring(0, name.offsetByCodePoints(0, LONGEST)) + "\u2026" else name
    }

    /** Whether one of [ops], what changed on the server, renames a priority. */
    fun renamed(ops: JSONArray): Boolean = (0 until ops.length()).mapNotNull { ops.optJSONObject(it) }
        .any { it.optString("entity") == "user_prefs" && it.optString("field").startsWith(FIELD) }

    /**
     * Reads the names if they may have changed. No route gives them alone: they come in the account's
     * export, too much to fetch at every refresh. So that is read once, and from then on the server is
     * asked only what changed since; a name among it has the export read again. Sends no changes itself.
     */
    fun refresh(prefs: Prefs, api: Api) {
        fun ask(cursor: Long, head: Boolean) = api.post(
            "/sync",
            JSONObject().put("device", prefs.device).put("cursor", cursor).put("ops", JSONArray()).apply { if (head) put("features", JSONArray(listOf("push_only"))) },
        )
        val since = prefs.namesCursor
        if (since >= 0) {
            val answer = ask(since, head = false)
            val same = answer.optString("generation") == prefs.namesGeneration
            if (same && !answer.optBoolean("hasMore", false) && !renamed(answer.optJSONArray("ops") ?: JSONArray())) {
                prefs.namesCursor = answer.optLong("cursor", since)
                return
            }
        }
        // Where the log stands before the export is read: a name changed meanwhile is seen next time.
        val head = ask(0, head = true)
        var names = emptyList<String>()
        api.read("/export") { names = Themes.export(it).priorities }
        prefs.priorityNames = names
        prefs.namesGeneration = head.optString("generation")
        prefs.namesCursor = head.optLong("cursor", -1)
        android.util.Log.i("Otterdo", "priorities: names read, ${names.count { it.isNotEmpty() }} set")
    }
}
