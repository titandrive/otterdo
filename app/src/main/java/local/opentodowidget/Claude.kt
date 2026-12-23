package local.opentodowidget

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Claude could not turn the words into tasks; [message] says why, for the pane. */
class ClaudeException(message: String) : IOException(message)

/** One task Claude made of what was said, written out as a quick-add line. */
class Said(
    val title: String,
    /** The title, then what it sets in the words quick add knows: `Call Bob tomorrow 17:00 #Work p2`. */
    val line: String,
    val notes: String,
    /** Titles of its sub-tasks. */
    val subs: List<String> = emptyList(),
    /** What stands after the title in [line], piece by piece. */
    val parts: List<String> = emptyList(),
) {
    /** Where the [parts] stand in the line, to be tiled. */
    fun tiles(): List<Token> {
        var at = title.length
        return parts.mapNotNull { p ->
            val i = line.indexOf(p, at)
            if (i < 0) null else Token("due", i, i + p.length).also { at = it.end }
        }
    }
}

/**
 * Anthropic's Messages API with the user's own key, for one thing: spoken words in, a list of tasks
 * out. It is sent the words, the date and the names of the projects and labels; no existing tasks.
 */
class Claude(private val key: String, private val model: String) {
    fun tasks(words: String, today: LocalDate, now: String, projects: List<String>, labels: List<String>, list: List<Said> = emptyList()): List<Said> {
        val answer = call("POST", "/messages", request(model, about(list, words), today, now, projects, labels))
        return read(answer, today, projects, labels)
    }

    /** Asks for the model by name, which costs nothing: throws when the key or the model is no good. */
    fun check() {
        call("GET", "/models/$model", null)
    }

    private fun call(method: String, path: String, body: JSONObject?): JSONObject {
        val c = URL(ROOT + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 90_000
            // The key goes to this address and no other.
            c.instanceFollowRedirects = false
            c.setRequestProperty("x-api-key", key)
            c.setRequestProperty("anthropic-version", "2023-06-01")
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.bufferedReader().readText() }.orEmpty()
            if (status != 200) throw ClaudeException(problem(status, runCatching { JSONObject(text).optJSONObject("error")?.str("message") }.getOrNull()))
            return try { JSONObject(text) } catch (e: Exception) { throw ClaudeException("Claude\u2019s answer could not be read.") }
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val ROOT = "https://api.anthropic.com/v1"
        const val DEFAULT = "claude-haiku-5-5"
        /** What Settings offers, with what to say of each. */
        val MODELS = listOf("claude-haiku-5-5" to "Haiku 5.5", "claude-sonnet-5-6" to "Sonnet 5.6", "claude-opus-5-6" to "Opus 5.6")

        fun problem(status: Int, message: String?): String = when {
            status == 401 -> "Anthropic refused the API key. Check it in the widget\u2019s settings."
            message?.contains("credit balance", true) == true -> "Your Anthropic account is out of credit."
            status == 429 -> "Too many requests to Claude just now. Try again in a minute."
            status == 529 || status >= 500 -> "Claude is not available right now. Try again in a minute."
            else -> "Claude refused the request (HTTP $status)" + (message?.let { ": ${it.take(200)}" } ?: ".")
        }

        private const val RULES = """You turn a spoken brain dump into tasks for a to-do list. The user message holds the words as a speech recogniser heard them: expect missing punctuation, filler words, false starts and misheard names.

- Make one task for each separate thing to do. Things that are parts of one bigger thing are one task with subtasks. Never invent a task or a subtask that was not said.
- The speaker sees the list while talking and changes it by voice: "make that friday", "actually at ten", "add eggs to the store one", "take the dentist off", "call it groceries instead", "that one's urgent", "split those up". Do what is asked to the task it is about ("that" and "it" mean the one last talked about) and give the list as it then stands. An instruction about the list is never a task. The last thing said wins; what was taken back is gone.
- The message may open with the list so far, corrected by hand, where #name is a project, @name a label and p1 to p3 a priority. Give every task of it again just as it is, with its date, time and subtasks in their fields, except for what the words after it change or add.
- Keep the tasks in the order they were first said.
- when: first of all, copy the words that say when this task is to be done, exactly as spoken: "tomorrow", "friday at 5", "every monday", "by the end of the month". Look for them anywhere in what was said about the task, before or after its items. A day said for the whole belongs to the task, not to one of its parts. Empty only when nothing was said about when.
- title: short, starting with a verb where that is natural, in the speaker's language. Leave out what the other fields hold (dates, times, priority, project, subtasks).
- subtasks: the parts of a task that has two or more of them, each a short title of its own; otherwise empty. The test: would ticking all of them off finish one bigger thing the speaker has in mind? Then that bigger thing is the task and they are its subtasks. It holds for anything: steps of a job, things to buy, pack or bring, rooms to clean, people to contact about one matter, topics for one meeting, parts of a project, things to do in one place or on one trip.
  - Signs of it: a goal followed by how ("get the car ready for winter, so change the oil, check the tires and get new wipers"); a list after a verb ("email Sam, Priya and Lee about the offsite"); words like "for that I need to", "which means", "first, then, after that", "and also while I'm there".
  - Name the task for the goal or the place as it was said. If only the parts were said and they plainly belong together, give the whole a short plain name, like "Clean the house" or "Buy groceries".
  - An item added later in the talk goes under the task it belongs to.
  - Not subtasks: things that merely come one after another, share a day or a kind ("call the dentist and pay the rent" is two tasks), and a part with its own day or time, which is a task of its own. One thing alone is just a task: "buy milk".
  - "Go to the store tomorrow and buy milk, eggs and bread" is the task "Go to the store", when "tomorrow", with tomorrow's date and the subtasks "Milk", "Eggs" and "Bread". "Finish the garage this weekend, sweep it, hang the shelves and take the old paint to the dump" is the task "Finish the garage", when "this weekend", with the subtasks "Sweep", "Hang the shelves" and "Take the old paint to the dump".
- notes: only details that do not fit the title; otherwise empty.
- date: the day in "when", YYYY-MM-DD, looked up in the calendar below. Always fill it in when "when" names a day; empty when it does not. A time without a day means the next time that hour comes.
- time: HH:MM on the 24-hour clock, or empty. Read a bare hour as the likely one: "at 5" for a call is 17:00.
- repeat: for something repeating, in English as "every day", "every weekday", "every monday", "every 2 weeks", "every month"; otherwise empty.
- deadline: YYYY-MM-DD, only when it was said to be due by, or no later than, a day; otherwise empty.
- remind_minutes_before: only when a reminder was asked for, 0 for at the time itself; otherwise -1.
- priority: 1 is urgent, 2 high, 3 medium; 4 unless importance was said.
- project and labels: exact names from the lists below, only when the speaker named them or clearly meant them; otherwise empty.

If the words hold nothing to do, return no tasks."""

        /** The [words] as they are sent: after the [list] they are about, when there is one. */
        fun about(list: List<Said>, words: String): String = if (list.isEmpty()) words else
            "The list so far, corrected by hand:\n" + list.joinToString("\n") { s ->
                "- " + s.line + (if (s.notes.isEmpty()) "" else " (notes: ${s.notes})") + s.subs.joinToString("") { "\n  - $it" }
            } + "\n\nSaid after that:\n" + words

        fun request(model: String, words: String, today: LocalDate, now: String, projects: List<String>, labels: List<String>): JSONObject {
            // Counting weekdays is where a date goes wrong, so they are written out.
            val calendar = (0L..20L).joinToString("\n") {
                val d = today.plusDays(it)
                "$d ${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}" + when (it) { 0L -> " (today)"; 1L -> " (tomorrow)"; else -> "" }
            }
            val system = RULES + "\n\nIt is $now now.\n\nCalendar:\n$calendar\n\nProjects: ${JSONArray(projects)}\nLabels: ${JSONArray(labels)}"
            fun type(t: String) = JSONObject().put("type", t)
            val fields = JSONObject()
                // First, so that the words are found before a date is made of them.
                .put("when", type("string")).put("title", type("string")).put("notes", type("string")).put("subtasks", type("array").put("items", type("string"))).put("date", type("string")).put("time", type("string"))
                .put("repeat", type("string")).put("deadline", type("string")).put("remind_minutes_before", type("integer"))
                .put("priority", type("integer").put("enum", JSONArray(listOf(1, 2, 3, 4))))
                .put("project", type("string")).put("labels", type("array").put("items", type("string")))
            val task = type("object").put("properties", fields).put("required", JSONArray(fields.keys().asSequence().toList())).put("additionalProperties", false)
            val schema = type("object").put("properties", JSONObject().put("tasks", type("array").put("items", task)))
                .put("required", JSONArray(listOf("tasks"))).put("additionalProperties", false)
            return JSONObject()
                .put("model", model)
                .put("max_tokens", 16_000)
                .put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", words)))
                .put("output_config", JSONObject().put("effort", "medium").put("format", JSONObject().put("type", "json_schema").put("schema", schema)))
        }

        /** The tasks in an [answer] of the Messages API. */
        fun read(answer: JSONObject, today: LocalDate, projects: List<String>, labels: List<String>): List<Said> {
            when (answer.str("stop_reason")) {
                "end_turn" -> {}
                "refusal" -> throw ClaudeException("Claude declined to read this.")
                "max_tokens" -> throw ClaudeException("That was too much at once. Try it in two parts.")
                else -> throw ClaudeException("Claude did not finish its answer. Try again.")
            }
            val content = answer.optJSONArray("content") ?: JSONArray()
            // Its thinking may come first, as blocks of another type.
            val text = (0 until content.length()).mapNotNull { content.optJSONObject(it) }.filter { it.str("type") == "text" }.joinToString("") { it.optString("text") }
            val tasks = try { JSONObject(text).getJSONArray("tasks") } catch (e: Exception) { throw ClaudeException("Claude\u2019s answer could not be read.") }
            return (0 until tasks.length()).mapNotNull { i -> tasks.optJSONObject(i)?.let { said(it, today, projects, labels) } }
        }

        private fun date(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

        private fun day(d: LocalDate, today: LocalDate): String = when (d) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            else -> DateTimeFormatter.ofPattern(if (d.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH).format(d)
        }

        /** A name after `#` or `@`: the parser compares letters and digits alone. */
        private fun tag(name: String) = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

        /** One task as a line; anything that is not in the shape asked for is left out rather than guessed at. */
        fun said(o: JSONObject, today: LocalDate, projects: List<String>, labels: List<String>): Said? {
            val whole = o.optString("title").replace(Regex("\\s+"), " ").trim()
            if (whole.isEmpty()) return null
            val spoken = o.str("when")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            // The words that say when do not belong in the title, unless they are all of it.
            val title = if (spoken.isNotEmpty() && whole.endsWith(" $spoken", true)) whole.dropLast(spoken.length + 1).trim() else whole
            val date = date(o.str("date"))
            val time = o.str("time")?.takeIf { Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(it) }
            val repeat = o.str("repeat")?.trim()?.takeIf { it.startsWith("every ", true) }
            val words = ArrayList<String>()
            // A time without a day is left alone: the parser takes the next time it comes.
            date?.let { words.add(day(it, today)) }
            repeat?.let { words.add(it.lowercase()) }
            time?.let { words.add(it) }
            date(o.str("deadline"))?.let { words.add("deadline " + day(it, today)) }
            // Words that say when, and nothing made of them: the parser reads them as if typed.
            if (words.isEmpty() && spoken.isNotEmpty()) words.add(spoken)
            val before = o.optInt("remind_minutes_before", -1)
            // Reminders count from the task's time, so without one there is nothing to count from.
            if (time != null && before == 0) words.add("remind me at due time")
            if (time != null && before > 0) words.add("remind me $before min before")
            val project = o.str("project")?.let { p -> projects.firstOrNull { it.equals(p.trim(), true) } }
            if (project != null && tag(project).isNotEmpty()) words.add("#" + tag(project))
            val named = o.optJSONArray("labels") ?: JSONArray()
            for (i in 0 until named.length()) labels.firstOrNull { it.equals(named.optString(i).trim(), true) }?.let { l -> if (tag(l).isNotEmpty()) words.add("@" + tag(l)) }
            val priority = o.optInt("priority", 4)
            if (priority in 1..3) words.add("p$priority")
            val steps = o.optJSONArray("subtasks") ?: JSONArray()
            val subs = (0 until steps.length()).map { steps.optString(it).replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
            return Said(title, (listOf(title) + words.distinct()).joinToString(" "), o.optString("notes").trim(), subs, words.distinct())
        }
    }
}
