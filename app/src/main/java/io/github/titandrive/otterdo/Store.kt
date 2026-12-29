package io.github.titandrive.otterdo

import android.content.Context
import java.io.File
import org.json.JSONObject

/** A task ticked on the widget that the server has not confirmed yet. */
data class Pending(
    val id: String,
    /** The due date the task had when ticked, as the server holds it: names the occurrence of a repeating task. */
    val occurrence: String?,
    val recurring: Boolean,
    /** When it was ticked, unix ms: the completion time sent to the server. */
    val at: Long,
    /** Until then, unix ms, it is only crossed out here and can be taken back; it is sent after. */
    val until: Long = 0,
    /** The task whose tick took this one along; taking that back, or its refusal, takes this back too. */
    val along: String? = null,
) {
    /** Still to be taken back. Not before it was ticked either, should the clock be set back meanwhile. */
    fun held(now: Long = System.currentTimeMillis()): Boolean = now in at until until
}

/** A change made to a task in its pane that the server has not got yet: the fields to PATCH. */
class Edit(val id: String, val patch: JSONObject, val at: Long)

/** The cached snapshot and what waits to be sent: completions, new tasks, changes. Files in the app's private storage. */
object Store {
    private val lock = Any()
    private var cached: Pair<Long, Snapshot?>? = null

    private fun snapshotFile(context: Context) = File(context.filesDir, "snapshot.json")
    private fun pendingFile(context: Context) = File(context.filesDir, "pending.json")
    private fun addsFile(context: Context) = File(context.filesDir, "adds.json")
    private fun editsFile(context: Context) = File(context.filesDir, "edits.json")

    /** Told, on whatever thread saved it, that the snapshot changed: an open pane redraws from it. */
    @Volatile var onChange: (() -> Unit)? = null

    fun snapshot(context: Context): Snapshot? = synchronized(lock) {
        val f = snapshotFile(context)
        val stamp = f.lastModified()
        cached?.takeIf { it.first == stamp }?.let { return it.second }
        val s = if (f.exists()) Snapshot.parse(runCatching { f.readText() }.getOrNull()) else null
        cached = stamp to s
        s
    }

    fun save(context: Context, snapshot: Snapshot) = synchronized(lock) {
        val f = snapshotFile(context)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(snapshot.toJson().toString())
        tmp.renameTo(f)
        cached = f.lastModified() to snapshot
        onChange?.invoke()
    }

    /** Shows a change made here at once, ahead of the refresh that brings the server's word. */
    fun replaceTask(context: Context, task: Task) = synchronized(lock) { snapshot(context)?.let { save(context, it.replace(task)) } }

    fun addLabel(context: Context, label: Named) = synchronized(lock) { snapshot(context)?.let { save(context, it.with(label)) } }

    fun removeTask(context: Context, id: String) = synchronized(lock) { snapshot(context)?.let { save(context, it.without(id)) } }

    /** The changes waiting to be sent, oldest first. */
    fun edits(context: Context): List<Edit> = synchronized(lock) {
        val f = editsFile(context)
        if (!f.exists()) return emptyList()
        try {
            val a = org.json.JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                Edit(o.str("id") ?: return@mapNotNull null, o.optJSONObject("patch") ?: return@mapNotNull null, o.optLong("at", 0))
            }.sortedBy { it.at }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeEdits(context: Context, list: List<Edit>) {
        val f = editsFile(context)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(org.json.JSONArray(list.map { JSONObject().put("id", it.id).put("patch", it.patch).put("at", it.at) }).toString())
        tmp.renameTo(f)
    }

    fun addEdit(context: Context, edit: Edit) = synchronized(lock) { writeEdits(context, edits(context) + edit) }

    fun removeEdit(context: Context, edit: Edit) = synchronized(lock) {
        writeEdits(context, edits(context).filterNot { it.id == edit.id && it.at == edit.at })
    }

    fun pending(context: Context): List<Pending> = synchronized(lock) {
        val f = pendingFile(context)
        if (!f.exists()) return emptyList()
        try {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { id ->
                val p = o.optJSONObject(id) ?: return@mapNotNull null
                Pending(id, p.str("occurrence"), p.optBoolean("recurring", false), p.optLong("at", 0), p.optLong("until", 0), p.str("along"))
            }.toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writePending(context: Context, list: List<Pending>) {
        val o = JSONObject()
        for (p in list) o.put(p.id, JSONObject().put("occurrence", p.occurrence ?: JSONObject.NULL).put("recurring", p.recurring).put("at", p.at).put("until", p.until).put("along", p.along ?: JSONObject.NULL))
        pendingFile(context).writeText(o.toString())
    }

    /** Adds [ticks] in one go; one already waiting stays as it is. */
    fun addPending(context: Context, ticks: List<Pending>) = synchronized(lock) {
        val list = pending(context)
        val there = list.mapTo(HashSet()) { it.id }
        writePending(context, list + ticks.filter { it.id !in there })
    }

    /** Takes back a tick that is still held; false when there is none (it is on its way, or was never made). */
    fun takeBack(context: Context, id: String): Boolean = synchronized(lock) {
        val list = pending(context)
        if (list.none { it.id == id && it.held() }) return false
        writePending(context, list.filterNot { it.id == id || (it.along == id && it.held()) })
        true
    }

    fun removePending(context: Context, id: String) = synchronized(lock) {
        writePending(context, pending(context).filter { it.id != id })
    }

    /** The server refused the tick of [id]: it is dropped, and with it those it took along. */
    fun dropPending(context: Context, id: String) = synchronized(lock) {
        writePending(context, pending(context).filter { it.id != id && it.along != id })
    }

    /** The tasks typed into quick add that the server has not got yet, oldest first. */
    fun adds(context: Context): List<Add> = synchronized(lock) {
        val f = addsFile(context)
        if (!f.exists()) return emptyList()
        try {
            val a = org.json.JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Add.parse(it) } }.sortedBy { it.at }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeAdds(context: Context, list: List<Add>) {
        val f = addsFile(context)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(org.json.JSONArray(list.map { it.toJson() }).toString())
        tmp.renameTo(f)
    }

    fun addAdd(context: Context, add: Add) = synchronized(lock) {
        writeAdds(context, adds(context).filter { it.key != add.key } + add)
    }

    /** The waiting task [key] is now [id] on the server: its waiting sub-tasks are told. */
    fun adopt(context: Context, key: String, id: String) = synchronized(lock) {
        writeAdds(context, adds(context).map { if (it.parent == Add.ID + key) it.under(id) else it })
    }

    /** The server will not take the waiting task [key]: it is kept, with the reason, to be put right or deleted. */
    fun refuse(context: Context, key: String, why: String) = synchronized(lock) {
        writeAdds(context, adds(context).map { if (it.key == key) it.refused(why) else it })
    }

    /** The held task [key] is to be sent now. */
    fun release(context: Context, key: String) = synchronized(lock) {
        writeAdds(context, adds(context).map { if (it.key == key) Add(it.key, it.line, it.notes, it.today, it.now, it.title, it.fields, it.at, it.parent, it.parentProject, it.refused) else it })
    }

    fun removeAdd(context: Context, key: String) = synchronized(lock) {
        writeAdds(context, adds(context).filter { it.key != key })
    }

    fun clear(context: Context) = synchronized(lock) {
        snapshotFile(context).delete()
        pendingFile(context).delete()
        addsFile(context).delete()
        editsFile(context).delete()
        Habits.clear(context)
        IssueNews.clear(context)
        cached = null
    }
}
