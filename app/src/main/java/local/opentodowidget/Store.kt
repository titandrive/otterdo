package local.opentodowidget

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
)

/** The cached snapshot and the completions waiting to be sent. Files in the app's private storage. */
object Store {
    private val lock = Any()
    private var cached: Pair<Long, Snapshot?>? = null

    private fun snapshotFile(context: Context) = File(context.filesDir, "snapshot.json")
    private fun pendingFile(context: Context) = File(context.filesDir, "pending.json")
    private fun addsFile(context: Context) = File(context.filesDir, "adds.json")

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
    }

    fun pending(context: Context): List<Pending> = synchronized(lock) {
        val f = pendingFile(context)
        if (!f.exists()) return emptyList()
        try {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { id ->
                val p = o.optJSONObject(id) ?: return@mapNotNull null
                Pending(id, p.str("occurrence"), p.optBoolean("recurring", false), p.optLong("at", 0))
            }.toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writePending(context: Context, list: List<Pending>) {
        val o = JSONObject()
        for (p in list) o.put(p.id, JSONObject().put("occurrence", p.occurrence ?: JSONObject.NULL).put("recurring", p.recurring).put("at", p.at))
        pendingFile(context).writeText(o.toString())
    }

    fun addPending(context: Context, p: Pending) = synchronized(lock) {
        writePending(context, pending(context).filter { it.id != p.id } + p)
    }

    fun removePending(context: Context, id: String) = synchronized(lock) {
        writePending(context, pending(context).filter { it.id != id })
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

    fun removeAdd(context: Context, key: String) = synchronized(lock) {
        writeAdds(context, adds(context).filter { it.key != key })
    }

    fun clear(context: Context) = synchronized(lock) {
        snapshotFile(context).delete()
        pendingFile(context).delete()
        addsFile(context).delete()
        cached = null
    }
}
