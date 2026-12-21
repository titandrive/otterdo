package local.opentodowidget

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** A task's due value as the API gives it: a floating date, optionally a time, optionally a zone for that time. */
data class Due(val date: String, val time: String?, val tz: String?) {
    /** The date and time on this phone's clock: a zoned time is the same instant here, anything else is as written. */
    fun local(zone: ZoneId): Due {
        if (tz == null || time == null) return this
        return try {
            val z = LocalDateTime.of(LocalDate.parse(date), LocalTime.parse(time)).atZone(ZoneId.of(tz)).withZoneSameInstant(zone)
            Due(z.toLocalDate().toString(), "%02d:%02d".format(z.hour, z.minute), null)
        } catch (e: Exception) {
            this
        }
    }
}

/** The fields of an OpenTodo task this widget reads (docs/api.md "Task fields"). */
data class Task(
    val id: String,
    val title: String,
    val projectId: String?,
    val parentId: String?,
    val priority: Int,
    val due: Due?,
    val deadline: String?,
    /** `someday`, a date, or null. */
    val start: String?,
    val startTime: String?,
    val labels: List<String>,
    val recurring: Boolean,
    val assigneeId: String?,
    val position: Double,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("project_id", projectId ?: JSONObject.NULL).put("parent_id", parentId ?: JSONObject.NULL)
        .put("priority", priority)
        .put("due", due?.let { JSONObject().put("date", it.date).put("time", it.time ?: JSONObject.NULL).put("tz", it.tz ?: JSONObject.NULL) } ?: JSONObject.NULL)
        .put("deadline", deadline ?: JSONObject.NULL).put("start", start ?: JSONObject.NULL).put("start_time", startTime ?: JSONObject.NULL)
        .put("labels", JSONArray(labels)).put("recurrence", if (recurring) "x" else JSONObject.NULL)
        .put("assignee_id", assigneeId ?: JSONObject.NULL).put("position", position)

    companion object {
        private val DATE = Regex("""\d{4}-\d\d-\d\d""")
        private val TIME = Regex("""\d\d:\d\d""")

        /**
         * An open task the lists show, or null: completed, deleted and "graduated" habits are left out
         * here, so the cache holds only what a widget can draw.
         */
        fun parseOpen(o: JSONObject): Task? {
            val id = o.str("id") ?: return null
            if (!o.isNull("completed_at") || !o.isNull("deleted_at") || !o.isNull("habit_graduated_at")) return null
            val due = o.optJSONObject("due")?.let { d ->
                val date = d.str("date")?.takeIf { DATE.matches(it) } ?: return@let null
                val time = d.str("time")?.takeIf { TIME.matches(it) }
                Due(date, time, if (time != null) d.str("tz") else null)
            }
            val labels = o.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() } } }.orEmpty()
            return Task(
                id = id,
                title = o.str("title").orEmpty(),
                projectId = o.str("project_id"),
                parentId = o.str("parent_id"),
                priority = o.optInt("priority", 4).coerceIn(1, 4),
                due = due,
                deadline = o.str("deadline")?.takeIf { DATE.matches(it) },
                start = o.str("start")?.takeIf { it == "someday" || DATE.matches(it) },
                startTime = o.str("start_time")?.takeIf { TIME.matches(it) },
                labels = labels,
                recurring = o.str("recurrence") != null,
                assigneeId = o.str("assignee_id"),
                position = o.optDouble("position", 0.0),
            )
        }
    }
}

data class Named(val id: String, val name: String, val color: String?, val archived: Boolean = false)

/** One line of the widget. */
data class Row(
    val id: String,
    val title: String,
    val priority: Int,
    /** The due date and time on this phone's clock; null for a task that is here by its deadline or start alone. */
    val date: String?,
    val time: String?,
    /** Due before today, due today at a time that has passed, or past its deadline: drawn in red. */
    val overdue: Boolean,
    val recurring: Boolean,
    /** The due date as the server holds it: the occurrence a tick on a repeating task completes. */
    val occurrence: String?,
    val deadline: String?,
    val project: Named?,
    val labels: List<Named>,
    /** The task's live reminders, the number beside the alarm clock. */
    val reminders: Int,
)

/**
 * What the last refresh fetched: every open task that carries a date of some kind, with the
 * projects and labels to name them. The lists are computed from it when drawn, so a widget turns
 * over at midnight without the network.
 */
class Snapshot(val fetchedAt: Long, val tasks: List<Task>, val projects: Map<String, Named>, val labels: Map<String, Named>, private val reminderCounts: Map<String, Int>) {

    /**
     * Today as the OpenTodo app lists it (web/src/lib/views.ts inToday, dayLists.ts todayList): open
     * tasks due today or earlier, whose deadline is today or past, or whose start has come; not those
     * assigned to someone else or in an archived project; by due date and time, priority, position.
     * [hidden] are the tasks ticked here that the server has not confirmed yet.
     */
    fun today(today: LocalDate, now: LocalTime, zone: ZoneId, me: String?, hidden: Set<String> = emptySet()): List<Row> {
        val day = today.toString()
        val clock = "%02d:%02d".format(now.hour, now.minute)
        return tasks.asSequence()
            .filter { it.id !in hidden }
            .filter { me == null || it.assigneeId == null || it.assigneeId == me }
            .filter { it.projectId == null || projects[it.projectId]?.archived != true }
            .mapNotNull { t ->
                val local = t.due?.local(zone)
                val hard = (local != null && local.date <= day) || (t.deadline != null && t.deadline <= day)
                val started = t.start != null && t.start != "someday" && t.start <= day && !(t.start == day && t.startTime != null && t.startTime > clock)
                if (!hard && !started) return@mapNotNull null
                val late = local != null && (local.date < day || (local.date == day && local.time != null && local.time < clock))
                val overdue = late || (t.deadline != null && t.deadline < day && local?.date != day)
                t to Row(
                    id = t.id, title = t.title, priority = t.priority, date = local?.date, time = local?.time, overdue = overdue,
                    recurring = t.recurring, occurrence = t.due?.date, deadline = t.deadline,
                    project = t.projectId?.let { projects[it] }, labels = t.labels.mapNotNull { labels[it] },
                    reminders = reminderCounts[t.id] ?: 0,
                )
            }
            .sortedWith(
                compareBy<Pair<Task, Row>>({ it.second.date ?: "9999-99-99" }, { it.second.time ?: "99:99" }, { it.first.priority }, { it.first.position }, { it.first.id }),
            )
            .map { it.second }
            .toList()
    }

    fun toJson(): JSONObject = JSONObject()
        .put("fetchedAt", fetchedAt)
        .put("tasks", JSONArray(tasks.map { it.toJson() }))
        .put("projects", JSONArray(projects.values.map { named(it) }))
        .put("labels", JSONArray(labels.values.map { named(it) }))
        .put("reminders", JSONObject(reminderCounts))

    companion object {
        private fun named(n: Named) = JSONObject().put("id", n.id).put("name", n.name).put("color", n.color ?: JSONObject.NULL).put("archived", n.archived)

        private fun names(a: JSONArray?): Map<String, Named> {
            val out = LinkedHashMap<String, Named>()
            if (a != null) for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (!o.isNull("deleted_at")) continue
                val id = o.str("id") ?: continue
                out[id] = Named(id, o.str("name").orEmpty(), o.str("color"), o.optBoolean("archived", false))
            }
            return out
        }

        /**
         * From the server's answers: keeps the open tasks that have a due date, a deadline or a start
         * date, and counts their reminders that are neither deleted nor dismissed.
         */
        fun fromServer(now: Long, tasks: JSONArray, projects: JSONArray, labels: JSONArray, reminders: JSONArray): Snapshot {
            val dated = (0 until tasks.length()).mapNotNull { i -> tasks.optJSONObject(i)?.let { Task.parseOpen(it) } }
                .filter { it.due != null || it.deadline != null || (it.start != null && it.start != "someday") }
            val ids = dated.mapTo(HashSet()) { it.id }
            val counts = HashMap<String, Int>()
            for (i in 0 until reminders.length()) {
                val r = reminders.optJSONObject(i) ?: continue
                val task = r.str("task_id") ?: continue
                if (task in ids && r.isNull("deleted_at") && r.isNull("dismissed_at")) counts.merge(task, 1, Int::plus)
            }
            return Snapshot(now, dated, names(projects), names(labels), counts)
        }

        /** From the cache; null when there is none or it does not parse. */
        fun parse(json: String?): Snapshot? {
            if (json.isNullOrEmpty()) return null
            return try {
                val o = JSONObject(json)
                val a = o.getJSONArray("tasks")
                val c = o.optJSONObject("reminders")
                Snapshot(
                    o.optLong("fetchedAt", 0),
                    (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Task.parseOpen(it) } },
                    names(o.optJSONArray("projects")),
                    names(o.optJSONArray("labels")),
                    c?.keys()?.asSequence()?.associateWith { c.optInt(it, 0) }.orEmpty(),
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/** A string member, or null when it is absent, JSON null or empty. */
internal fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
