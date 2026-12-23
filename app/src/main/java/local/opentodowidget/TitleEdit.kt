package local.opentodowidget

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * What is typed into the title of a task that exists, read as quick add reads a line: "call bob
 * 1727" gives the task that time. Only what is typed now counts; words the title already had stay
 * words, so a task called "Monday meeting" does not move when its name is changed.
 */
object TitleEdit {
    /** What a title can change. Anything else the parser knows (reminders, someday, …) stays in the title as words. */
    private val KINDS = setOf("due", "recurrence", "deadline", "priority", "project", "label")
    private val CLOCK = Regex("(?:at |@ ?)?(?:\\d{1,2}(?:[:.h]\\d{2})?|\\d{3,4}) ?(?:[ap]m?)?|(?:at )?(?:noon|midnight)", RegexOption.IGNORE_CASE)

    /** [text] with the [old] stretches made into words that mean nothing, each character for one, so positions hold. */
    fun mask(text: String, old: List<IntRange>): String {
        val out = StringBuilder(text)
        for (r in old) for (i in r) if (i in out.indices && !out[i].isWhitespace()) out[i] = 'x'
        return out.toString()
    }

    /** The tokens of [p] that change the task: those of a kind a title can set, and of labels (neighbours are one token) only the ones there are. */
    fun tokens(p: Parsed, labels: Collection<Named>): List<Token> {
        val names = labels.mapTo(HashSet()) { QuickText.norm(it.name) }
        return p.tokens.filter { it.kind in KINDS && it.end <= p.line.length && (it.kind != "label" || p.line.substring(it.start, it.end).split(' ').filter(String::isNotBlank).all { w -> QuickText.norm(w) in names }) }
    }

    /** [typed] without the words of [tokens]. */
    fun title(typed: String, tokens: List<Token>): String {
        val out = StringBuilder(typed)
        for (t in tokens.sortedByDescending { it.start }) QuickText.edit(out, t, null).let { (a, b, w) -> out.replace(a, b, w) }
        return out.toString().trim()
    }

    class Change(val patch: JSONObject, val local: (Task) -> Task)

    /** What saving [typed] as the title of [task] changes, [p] being what was read in it (null: nothing). */
    fun change(task: Task, typed: String, p: Parsed?, labels: Collection<Named>, zone: ZoneId): Change {
        val f = p?.fields ?: JSONObject()
        var tokens = p?.let { tokens(it, labels) }.orEmpty()
        var title = title(typed, tokens)
        // Nothing but a date is a name after all.
        if (title.isEmpty()) {
            tokens = emptyList()
            title = typed.trim()
        }
        val kinds = tokens.mapTo(HashSet()) { it.kind }
        val patch = JSONObject()
        if (title != task.title) patch.put("title", title)

        var due = task.due
        if ("due" in kinds || "recurrence" in kinds) f.optJSONObject("due")?.let { d ->
            val was = task.due?.local(zone)
            // A time alone is that time on the day the task has; a day alone keeps the task's time.
            val clockOnly = "recurrence" !in kinds && tokens.filter { it.kind == "due" }.all { CLOCK.matches(typed.substring(it.start, it.end).trim()) }
            val day = (if (clockOnly) was?.date else null) ?: d.str("date")
            val time = d.str("time") ?: was?.time
            if (day != null) {
                due = Edits.due(task.due, LocalDate.parse(day), time?.let { LocalTime.parse(it) }, zone)
                patch.put("due", Edits.dueJson(due))
            }
        }
        val rule = if ("recurrence" in kinds && f.has("recurrence") && !f.isNull("recurrence")) f.get("recurrence") else null
        if (rule != null) patch.put("recurrence", rule)
        val priority = if ("priority" in kinds) f.optInt("priority", task.priority).coerceIn(1, 4) else task.priority
        if (priority != task.priority) patch.put("priority", priority)
        val project = (if ("project" in kinds) f.str("project_id") else null) ?: task.projectId
        if (project != task.projectId) patch.put("project_id", project)
        val deadline = (if ("deadline" in kinds) f.str("deadline") else null) ?: task.deadline
        if (deadline != task.deadline) patch.put("deadline", deadline)
        val named = if ("label" in kinds) f.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("id") } }.orEmpty() else emptyList()
        val all = (task.labels + named).distinct()
        if (all != task.labels) patch.put("labels", JSONArray(all))
        return Change(patch) {
            it.copy(title = title, due = due, recurring = it.recurring || rule != null, priority = priority, projectId = project, deadline = deadline, labels = all)
        }
    }
}
