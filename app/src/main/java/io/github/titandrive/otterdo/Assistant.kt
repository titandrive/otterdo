package io.github.titandrive.otterdo

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Who makes the tasks of what is said, as chosen in Settings: each with a key of its own. */
enum class Maker(val title: String, val company: String, val keysAt: String) {
    CLAUDE("Claude", "Anthropic", "platform.claude.com"),
    CHATGPT("ChatGPT", "OpenAI", "platform.openai.com");

    fun with(key: String): Assistant = if (this == CHATGPT) ChatGpt(key) else Claude(key)

    /** Why the company does not know the [key] that was entered, as far as its looks tell. */
    fun refused(key: String): String = if (this == CHATGPT) ChatGpt.refused(key) else Claude.refused(key)

    companion object {
        fun of(name: String?): Maker = entries.firstOrNull { it.name == name } ?: CLAUDE
    }
}

/** The assistant could not turn the words into tasks; [message] says why, for the pane. */
class AssistantException(message: String, val status: Int = 0) : IOException(message)

/**
 * An assistant asked with the user's own key, for one thing: spoken words in, tasks out. It
 * answers with changes to the list so far rather than with the list, so nothing on it is lost by
 * being left out, and the answer is short. It is sent the words, this list, the date, the names
 * of the projects and labels and the projects' notes; no tasks from OpenTodo: which one is
 * added to is found on the phone, by the name that was spoken ([Into]).
 */
abstract class Assistant(protected val key: String) {
    abstract val maker: Maker
    protected abstract val root: String
    protected abstract val model: String
    /** Where questions go, below [root]. */
    protected abstract val path: String

    /** Puts the key on a request. */
    protected abstract fun sign(c: HttpURLConnection)
    protected abstract fun ask(words: String, today: LocalDate, now: String, projects: List<Named>, labels: List<String>, choose: Boolean): JSONObject
    /** The changes in an answer. */
    protected abstract fun read(answer: JSONObject): JSONArray
    protected abstract fun wrong(status: Int, error: JSONObject?): AssistantException

    /** The [list] with what the words [said] make of it; [earlier] is what was said ahead of them and is in it already. With [choose] each new task gets a project, however unclear. What is [there] already needs none. [onAnswer] sees the changes as they were answered. */
    fun tasks(said: String, today: LocalDate, now: String, projects: List<Named>, labels: List<String>, list: List<Said> = emptyList(), earlier: String = "", choose: Boolean = false, there: (String) -> Boolean = { false }, onAnswer: (JSONArray) -> Unit = {}): List<Said> {
        val names = projects.map { it.name }
        val words = Claude.hashed(said, names, earlier)
        val before = Claude.hashed(earlier, names)
        val must = Claude.chooses(choose, projects)
        val answer = call("POST", path, ask(Claude.about(list, before, words, if (must) Claude.guessed(list, before) else null), today, now, projects, labels, choose))
        val changes = read(answer).also(onAnswer)
        // One without a note is taken too when there has to be one: better than none.
        val free = if (must) projects else projects.filter { it.note.isNotBlank() }
        val made = Claude.apply(list, changes, today, projects.map { it.name }, labels, "$before $words", free.mapTo(HashSet()) { it.name }, words, must, projects.filter { it.note.isBlank() }.mapTo(HashSet()) { it.name }, there)
        if (!must || made.none { Claude.unplaced(it) && !(it.source.str(Into.PICKED) != Into.NEW && it.source.str(Into.KEY)?.let(there) == true) }) return made
        // Now and then one is left out all the same: asked for once more, by itself. Without an answer the list is as good as it was.
        return try {
            Claude.place(made, read(call("POST", path, ask(Claude.about(made, "$before $words", Claude.PLACE), today, now, projects, labels, true))), today, projects.map { it.name }, labels)
        } catch (e: IOException) {
            made
        }
    }

    /** A question of no consequence, just like those that follow: the connection and the instructions are then ready when the first words come. */
    fun warm(today: LocalDate, now: String, projects: List<Named>, labels: List<String>, choose: Boolean) {
        call("POST", path, ask(Claude.about(emptyList(), "", "um"), today, now, projects, labels, choose))
    }

    /** Asks for the model by name, which costs nothing: throws when the key or the model is no good. */
    open fun check() {
        call("GET", "/models/$model", null)
    }

    /** Has a task made of a few words, as Yapper does: an account without credit passes [check] but not this. */
    fun test() {
        if (tasks("buy milk tomorrow", LocalDate.now(), "12:00", emptyList(), emptyList()).isEmpty()) throw AssistantException("${maker.title} answered, but made no task of the test.")
    }

    private fun call(method: String, path: String, body: JSONObject?): JSONObject {
        val c = URL(root + path).openConnection() as HttpURLConnection
        var kept = false
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 90_000
            // The key goes to this address and no other.
            c.instanceFollowRedirects = false
            sign(c)
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.bufferedReader().readText() }.orEmpty()
            if (status != 200) throw wrong(status, runCatching { JSONObject(text).optJSONObject("error") }.getOrNull())
            // Read to its end: the connection is left open for the next question, which then need not wait for one.
            kept = true
            return try { JSONObject(text) } catch (e: Exception) { throw AssistantException("${maker.title}\u2019s answer could not be read.") }
        } finally {
            if (!kept) c.disconnect()
        }
    }
}
