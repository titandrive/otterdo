package io.github.titandrive.otterdo

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * What was said to Yapper, what it made of it and what was changed by hand, to find out later why
 * something went wrong. Only while the user has it switched on, as it holds their words. A file on
 * the phone, one JSON object a line, never sent anywhere and without any key. It is in the app's
 * folder on the shared storage, where a computer with adb can read it and, since Android 11, no
 * other app can; before that there is no log.
 */
object YapLog {
    /** The file is cut back to its newer half when it is larger. */
    private const val MOST = 4_000_000L
    const val DAYS = 14L
    private val io = Executors.newSingleThreadExecutor()
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS")

    val possible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun file(context: Context): File? = context.getExternalFilesDir(null)?.let { File(it, "yapper-log.jsonl") }

    private fun on(context: Context) = possible && Prefs(context).yapLog

    fun kept(context: Context): Boolean = possible && file(context)?.exists() == true

    fun delete(context: Context) {
        val app = context.applicationContext
        io.execute { file(app)?.delete() }
    }

    /** Notes that [what] happened, with [facts] about it. */
    fun put(context: Context, what: String, vararg facts: Pair<String, Any?>) {
        if (!on(context)) return
        val app = context.applicationContext
        val line = line(LocalDateTime.now().format(stamp), what, *facts)
        write { file(app)?.appendText(line + "\n") }
    }

    /** The task added under [key] is [id] on the server. */
    fun sent(context: Context, key: String, id: String) = about(context, key) { put(context, "sent", "key" to key, "id" to id) }

    /** The task [id] was changed later on: kept when it is one of Yapper's. */
    fun changed(context: Context, id: String, before: Task?, patch: JSONObject) {
        // Copied: it is written on another thread.
        val p = JSONObject(patch.toString())
        val project = p.str("project_id")?.let { Store.snapshot(context)?.projects?.get(it)?.name }
        about(context, id) { put(context, "changed later", "id" to id, "title" to before?.title, "patch" to p, "to_project" to project) }
    }

    /** Runs [then] when [name] is in the log already. */
    private fun about(context: Context, name: String, then: () -> Unit) {
        if (!on(context)) return
        val app = context.applicationContext
        write { if (file(app)?.takeIf { it.exists() }?.useLines { all -> all.any { "\"$name\"" in it } } == true) then() }
    }

    /** Lets go of what is old, or too much. */
    fun tidy(context: Context) {
        if (!on(context)) return
        val app = context.applicationContext
        write {
            val f = file(app)?.takeIf { it.exists() } ?: return@write
            val all = f.readLines()
            val left = trimmed(all, LocalDateTime.now().minusDays(DAYS).format(stamp), f.length() > MOST)
            if (left.size < all.size) f.writeText(left.joinToString("") { it + "\n" })
        }
    }

    private fun write(what: () -> Unit) = io.execute {
        // A log that cannot be written is no reason to disturb anything.
        try { what() } catch (e: Exception) { Log.w("Otterdo", "yapper: log not written", e) }
    }

    internal fun line(at: String, what: String, vararg facts: Pair<String, Any?>): String =
        // The time in front, for [trimmed].
        "{\"at\":\"$at\"," + JSONObject().put("what", what).apply { for ((k, v) in facts) if (v != null) put(k, JSONObject.wrap(v)) }.toString().drop(1)

    /** The [lines] from [since] on, and only the newer half of them when that is [much]. */
    internal fun trimmed(lines: List<String>, since: String, much: Boolean): List<String> =
        lines.dropWhile { it.removePrefix("{\"at\":\"").take(since.length) < since }.let { if (much) it.drop(it.size / 2) else it }
}
