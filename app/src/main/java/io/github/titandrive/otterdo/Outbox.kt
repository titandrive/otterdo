package io.github.titandrive.otterdo

import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * A task typed into quick add, as it is sent to the server; kept in [Store] while the server
 * cannot be reached, and sent by the next refresh. It holds the reading the phone made when it was
 * typed ([title], [fields], in the shape of the server's parse answer) and the day and time it was
 * typed, so "tomorrow" means what it meant then whenever it is sent.
 */
class Add(
    /** Names this task to the server (`Idempotency-Key`), so a send that is tried again adds it once. */
    val key: String,
    val line: String,
    val notes: String,
    val today: String,
    val now: String,
    /** Null when the phone could not read the line: the server reads it when it is sent. */
    val title: String?,
    val fields: JSONObject?,
    /** When it was typed, unix ms: the order the waiting ones are sent in. */
    val at: Long,
    /** The task this is a sub-task of ([ID] and a key while that one waits here too); and the project it goes to when its line names none: its parent's, or quick add's default. */
    val parent: String? = null,
    val parentProject: String? = null,
    /** Why the server would not take it, in words; null while it is still to be sent. It then stays here until it is changed or deleted. */
    val refused: String? = null,
    /** Not sent before this, unix ms: until then it can be taken back as if it was never typed. */
    val until: Long = 0,
) {
    /** Held back for a moment, for an undo; a clock that was set back does not hold it for longer. */
    fun held(now: Long = System.currentTimeMillis()): Boolean = until - now in 1..HOLD_MS

    fun refused(why: String): Add = Add(key, line, notes, today, now, title, fields, at, parent, parentProject, why)

    /** As [task], but in every list, under today and by itself: a task the server refused has to be seen wherever it was to go. */
    fun stuck(day: String): Task = task().copy(parentId = null, due = Due(day, null, null), start = null, inbox = true)

    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("line", line).put("notes", notes).put("today", today).put("now", now)
        .put("title", title ?: JSONObject.NULL).put("fields", fields ?: JSONObject.NULL).put("at", at)
        .put("parent", parent ?: JSONObject.NULL).put("parent_project", parentProject ?: JSONObject.NULL).put("refused", refused ?: JSONObject.NULL).put("until", until)

    /** The same task under [id], or under none: for one whose parent was itself waiting. */
    fun under(id: String?): Add = Add(key, line, notes, today, now, title, fields, at, id, parentProject, refused)

    /** The line alone as the title: what is sent when the server refuses the task as it was read. */
    fun plain(): Add = Add("$key-plain", line, notes, today, now, line.trim(), JSONObject(), at, parent, parentProject.takeIf { parent != null })

    /** The line as a task by itself: what is sent when there is nothing to put it under any more. */
    fun alone(): Add = Add("$key-alone", line, notes, today, now, title ?: line.trim(), fields ?: JSONObject(), at, null, parentProject)

    /** [parentProject] unless the line itself says where the task goes. */
    private fun home(f: JSONObject): String? = parentProject.takeIf { f.str("project_id") == null && (parent != null || f.str("sector") == null) }

    /**
     * How the task will stand once sent, for the widget's lists while it waits: the fields the
     * lists read, with [ID] before its key in place of an id.
     */
    fun task(): Task {
        val f = fields ?: JSONObject()
        val due = f.optJSONObject("due")?.let { d -> d.str("date")?.let { Due(it, d.str("time"), null) } }
        val project = f.str("project_id") ?: home(f)
        val start = f.str("start")
        return Task(
            id = ID + key,
            title = title?.takeIf { it.isNotBlank() } ?: line.trim(),
            projectId = project,
            parentId = parent,
            priority = f.optInt("priority", 4).coerceIn(1, 4),
            due = due,
            deadline = f.str("deadline"),
            start = start,
            startTime = null,
            labels = f.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("id") } }.orEmpty(),
            recurring = f.str("recurrence") != null,
            assigneeId = null,
            // A new task's place in a list is the moment it was made, as the server has it.
            position = at.toDouble(),
            inbox = parent == null && project == null && due == null && start == null && f.str("sector") == null,
            rule = f.str("recurrence"),
            part = DayPart.of(f),
        )
    }

    /**
     * Adds the task on the server; returns what could not be saved with it, if anything. An
     * [IOException] means the server was not reached and the task may be sent again as it is.
     * [made] is told the new task's id as soon as there is one.
     */
    fun send(api: Api, made: (String) -> Unit = {}): String? {
        val p = if (fields != null) Parsed(line, title.orEmpty(), fields, emptyList()) else try {
            QuickText.read(api, line, today, now)
        } catch (e: ApiException) {
            // A server without the parser, or a line it refuses: the line is the title. A token problem is reported.
            if (e.status == 401 || e.status == 403) throw e
            Parsed(line, line.trim(), JSONObject(), emptyList())
        }
        val f = p.fields
        val body = JSONObject().put("title", p.title.ifBlank { line.trim() })
        for (k in listOf("due", "deadline", "start", "evening", "day_part", "energy", "sector", "project_id", "priority", "estimate_minutes", "recurrence")) {
            if (f.has(k) && !f.isNull(k)) body.put(k, f.get(k))
        }
        if (notes.isNotEmpty()) body.put("description", notes)
        if (parent != null) {
            body.put("parent_id", parent)
        }
        home(f)?.let { body.put("project_id", it) }
        f.optJSONArray("labels")?.let { labels ->
            val ids = JSONArray()
            for (i in 0 until labels.length()) {
                val l = labels.optJSONObject(i) ?: continue
                // A label the line names that does not exist yet is created first, as the app does.
                val id = l.str("id") ?: l.str("name")?.let { api.post("/labels", JSONObject().put("name", it), "$key-label-$i").str("id") }
                if (id != null) ids.put(id)
            }
            if (ids.length() > 0) body.put("labels", ids)
        }

        // Reminders the line asks for are saved after the task; without any, the account's default one applies.
        val reminders = f.optJSONArray("reminders")?.takeIf { it.length() > 0 }
        val task = api.post("/tasks?default_reminder=${reminders == null}", body, key)
        val id = task.str("id") ?: task.optJSONObject("task")?.str("id")
        if (id != null) made(id)
        val links = f.optJSONArray("links")
        var missed = 0
        if (id != null) {
            for (i in 0 until (reminders?.length() ?: 0)) {
                val r = reminders!!.optJSONObject(i) ?: continue
                val b = JSONObject().put("task_id", id)
                if (r.optString("kind") == "relative") {
                    b.put("kind", "relative").put("offset_minutes", r.optInt("offset_minutes"))
                } else {
                    val at = runCatching {
                        LocalDate.parse(r.optString("date")).atTime(r.str("time")?.let { LocalTime.parse(it) } ?: LocalTime.of(9, 0)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }.getOrNull()
                    if (at == null) { missed++; continue }
                    b.put("kind", "absolute").put("fire_at", at)
                }
                try { api.post("/reminders", b, "$key-reminder-$i") } catch (e: IOException) { missed++ }
            }
            for (i in 0 until (links?.length() ?: 0)) {
                val url = links!!.optString(i).takeIf { it.isNotEmpty() } ?: continue
                try { api.post("/tasks/$id/attachments", JSONObject().put("url", url), "$key-link-$i") } catch (e: IOException) { missed++ }
            }
        } else if (reminders != null || (links?.length() ?: 0) > 0) {
            missed = (reminders?.length() ?: 0) + (links?.length() ?: 0)
        }
        return if (missed > 0) "Task added, but $missed of its reminders or links could not be saved." else null
    }

    companion object {
        /** Before the key of a waiting task, where a row carries an id. */
        const val ID = "add:"

        /** How long quick add shows what it added, with Undo; and how long that task is held, a little longer so the two never meet. */
        const val SHOWN_MS = 2000L
        const val HOLD_MS = 2500L

        fun parse(o: JSONObject): Add? {
            val key = o.str("key") ?: return null
            val line = o.str("line") ?: return null
            return Add(
                key, line, o.optString("notes"), o.str("today") ?: return null, o.str("now") ?: "09:00",
                o.str("title"), o.optJSONObject("fields"), o.optLong("at", 0), o.str("parent"), o.str("parent_project"), o.str("refused"), o.optLong("until", 0),
            )
        }
    }
}
