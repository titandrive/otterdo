package io.github.titandrive.otterdo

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

/** The issue a task follows, as OpenTodo names it: [ref] is `owner/repo#7`, `group/project#7` or `ENG-123`. */
data class Issue(val ref: String, val url: String?, val provider: String?) {
    /** What it is listed under: the repository with its owner, or the tracker's project. */
    val repo: String get() = when {
        '#' in ref -> ref.substringBeforeLast('#')
        KEY.matches(ref) -> ref.substringBeforeLast('-')
        else -> provider.orEmpty()
    }.ifEmpty { provider ?: ref }
    /** `#7`, or `ENG-123`. */
    val number: String get() = if ('#' in ref) "#" + ref.substringAfterLast('#') else ref
    val order: Long get() = ref.takeLastWhile { it.isDigit() }.toLongOrNull() ?: 0

    fun toJson(): JSONObject = JSONObject().put("kind", "issue").put("id", ref).put("url", url ?: JSONObject.NULL).put("provider", provider ?: JSONObject.NULL)

    companion object {
        private val KEY = Regex("""[A-Za-z][A-Za-z0-9_]*-\d+""")

        /** The origin of a task when that is an issue; only an address of the web is kept. */
        fun of(o: JSONObject?): Issue? {
            if (o == null || o.str("kind") != "issue") return null
            return Issue(o.str("id") ?: return null, o.str("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") }, o.str("provider"))
        }

        /** What to call each of [repos]: without the owner, unless two would read the same. */
        fun names(repos: Collection<String>): Map<String, String> = repos.distinct().let { all ->
            val short = all.groupingBy { it.substringAfterLast('/').lowercase() }.eachCount()
            all.associateWith { r -> r.substringAfterLast('/').let { if (short[it.lowercase()] == 1 && it.isNotEmpty()) it else r } }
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
    /** In the Inbox, as the server's tasks said when fetched: no project, no schedule, and no parent with either. */
    val inbox: Boolean = false,
    /** A repeating task tracked as a habit. */
    val habit: Boolean = false,
    /** A habit to keep from: kept unless a slip is logged, so there is nothing to tick and no list of tasks shows it. */
    val avoid: Boolean = false,
    /** How it repeats, as OpenTodo words it (`every 2 weeks`); null when it does not, or when that is not known yet. */
    val rule: String? = null,
    /** The part of the day it was given, one of [DayPart], or null. */
    val part: String? = null,
    /** The issue it was made of, on GitHub or another tracker. */
    val issue: Issue? = null,
    /** When it was made, unix ms; 0 when that is not known. */
    val created: Long = 0,
) {
    /**
     * The date and time it is listed with on [today], on this phone's clock. A habit is never late, as in
     * OpenTodo (web/src/lib/views.ts neverLate): a day it was not kept, or only in part, is over, and it is for today.
     */
    fun stands(today: String, zone: ZoneId): Due? = due?.local(zone)?.let { if (habit && it.date < today) it.copy(date = today) else it }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("project_id", projectId ?: JSONObject.NULL).put("parent_id", parentId ?: JSONObject.NULL)
        .put("priority", priority)
        .put("due", due?.let { JSONObject().put("date", it.date).put("time", it.time ?: JSONObject.NULL).put("tz", it.tz ?: JSONObject.NULL) } ?: JSONObject.NULL)
        .put("deadline", deadline ?: JSONObject.NULL).put("start", start ?: JSONObject.NULL).put("start_time", startTime ?: JSONObject.NULL)
        .put("labels", JSONArray(labels)).put("recurrence", if (recurring) rule ?: UNKNOWN else JSONObject.NULL)
        .put("assignee_id", assigneeId ?: JSONObject.NULL).put("position", position).put("inbox", inbox).put("habit", habit).put("habit_mode", if (avoid) AVOID else "")
        .put("evening", part == DayPart.EVENING).put("day_part", part?.takeIf { it != DayPart.EVENING } ?: JSONObject.NULL)
        .put("origin", issue?.toJson() ?: JSONObject.NULL).put("created_at", created)

    companion object {
        /** Stands in the cache for a rule that was not kept. */
        private const val UNKNOWN = "x"
        const val AVOID = "avoid"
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
                inbox = o.optBoolean("inbox", false),
                habit = o.optBoolean("habit", false),
                avoid = o.optBoolean("habit", false) && o.str("habit_mode") == AVOID,
                rule = o.str("recurrence")?.takeIf { it != UNKNOWN },
                part = DayPart.of(o),
                issue = Issue.of(o.optJSONObject("origin")),
                created = o.optLong("created_at", 0),
            )
        }
    }
}

/** The parts of a day, as OpenTodo has them (web/src/lib/dayParts.ts). */
object DayPart {
    const val MORNING = "morning"
    const val AFTERNOON = "afternoon"
    const val EVENING = "evening"
    /** What today holds besides, for a list only: no task is given it. */
    const val ANY = "any"
    private val ORDER = listOf(MORNING, AFTERNOON, EVENING, ANY)

    /** The part a task's fields give it: evening has a flag of its own, which wins. */
    fun of(o: JSONObject): String? = if (o.optBoolean("evening", false)) EVENING else o.str("day_part")?.takeIf { it == MORNING || it == AFTERNOON }

    /** The part of the time [time], `HH:MM`. */
    fun at(time: String): String = if (time < "12:00") MORNING else if (time < "18:00") AFTERNOON else EVENING

    /** What has a time to it comes first. */
    fun rank(part: String): Int = ORDER.indexOf(part)
}

/** A project or label; [note] is what a project's note tells Yapper of what belongs in it ([Notes.forYapper]). */
data class Named(
    val id: String, val name: String, val color: String?, val archived: Boolean = false, val note: String = "",
    /** Of a project: its place among those under the same [parent], and when a task was last added to it, unix ms (0: never). */
    val position: Double = 0.0, val parent: String? = null, val used: Long = 0,
)

/** An open sub-task, as much as its parent's pane shows of it. */
data class Sub(val id: String, val parentId: String, val title: String, val priority: Int)

/** An open task no list here shows, by name alone: Yapper can still add to it. */
data class Other(val id: String, val title: String, val projectId: String?)

/**
 * What one widget lists: Today, Upcoming or the Inbox, narrowed to the ticked projects and labels.
 * Nothing ticked is no narrowing. With [hideHabits], habits are left out. With [parts], Today is split into the parts of the day. With [untimedFirst], a day starts with its tasks that have no time, not with those that do. [NO_PROJECT] among the projects stands for tasks without one, [NO_LABEL] among the labels too. With [noDate], tasks with a date are left out of the Inbox.
 */
data class ViewSpec(val kind: String = TODAY, val projects: Set<String> = emptySet(), val labels: Set<String> = emptySet(), val hideHabits: Boolean = false, val parts: Boolean = false, val untimedFirst: Boolean = false, val noDate: Boolean = false) {
    /** Narrowed to projects or labels, which the title says; hidden habits and dates are not worth a word there. */
    val filtered: Boolean get() = (kind != INBOX && projects.isNotEmpty()) || labels.isNotEmpty()

    /** The page of the OpenTodo app that shows this list. */
    val path: String get() = when (kind) { UPCOMING -> "/upcoming"; INBOX -> "/inbox"; else -> "/today" }

    /** Whether [t] is something to tick, and not a habit when those are hidden. */
    fun shows(t: Task): Boolean = !t.avoid && !(hideHabits && t.habit)

    /** Whether [t] passes the ticked projects and labels, and is no hidden habit nor one to keep from. Every Inbox task is without a project, so projects do not narrow the Inbox. What is lacking goes by [top], the task it is a sub-task of: those stay together. */
    fun keeps(t: Task, top: Task = t): Boolean =
        shows(t) && (kind == INBOX || projects.isEmpty() || (t.projectId ?: NO_PROJECT) in projects) && (labels.isEmpty() || t.labels.any { it in labels } || (NO_LABEL in labels && (top.labels.isEmpty() || t.labels.isEmpty() && top.labels.any { it in labels }))) &&
            (kind != INBOX || !noDate || (top.due == null && (top.start == null || top.start == "someday")))

    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("projects", JSONArray(projects.toList())).put("labels", JSONArray(labels.toList())).put("hideHabits", hideHabits).put("parts", parts).put("untimedFirst", untimedFirst).put("noDate", noDate)

    companion object {
        const val TODAY = "today"
        const val UPCOMING = "upcoming"
        const val INBOX = "inbox"
        const val NO_PROJECT = "none"
        const val NO_LABEL = "none"

        fun parse(json: String?): ViewSpec {
            if (json.isNullOrEmpty()) return ViewSpec()
            return try {
                val o = JSONObject(json)
                fun set(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNullTo(LinkedHashSet()) { a.optString(it).takeIf { s -> s.isNotEmpty() } } }.orEmpty()
                ViewSpec(o.optString("kind").takeIf { it == UPCOMING || it == INBOX } ?: TODAY, set("projects"), set("labels"), o.optBoolean("hideHabits", false), o.optBoolean("parts", false), o.optBoolean("untimedFirst", false), o.optBoolean("noDate", false))
            } catch (e: Exception) {
                ViewSpec()
            }
        }
    }
}

/** A reminder of the task [taskId] that fires at [fireAt] (unix ms), with the task's name and its description ([Notes.plain]) for its notification. */
data class Alarm(val id: String, val taskId: String, val fireAt: Long, val title: String, val notes: String = "")

/** A description, which is Markdown, as the plain words of a notification. */
object Notes {
    /** More than a notification has room for, and enough to say what a project is for: that goes along with every question to Claude. */
    private const val MOST = 2_000
    private val RULES = listOf(
        Regex("""!\[([^\]\n]*)\]\([^)\n]*\)""") to "$1",
        Regex("""\[([^\]\n]+)\]\([^)\n]*\)""") to "$1",
        Regex("""(?m)^[ \t]*(?:```.*|(?:[-*_][ \t]*){3,})$""") to "",
        Regex("""(?m)^[ \t]*#{1,6}[ \t]+""") to "",
        Regex("""(?m)^[ \t]*>[ \t]?""") to "",
        Regex("""(?m)^([ \t]*)[-*+][ \t]+\[ \][ \t]+""") to "$1☐ ",
        Regex("""(?m)^([ \t]*)[-*+][ \t]+\[[xX]\][ \t]+""") to "$1☑ ",
        Regex("""(?m)^([ \t]*)[-*+][ \t]+""") to "$1• ",
        Regex("""\*\*(\S(?:[^\n]*?\S)?)\*\*""") to "$1",
        Regex("""~~(\S(?:[^\n]*?\S)?)~~""") to "$1",
        Regex("""`([^`\n]+)`""") to "$1",
        Regex("""\n[ \t]*(?:\n[ \t]*)+(?=\n|\S)""") to "\n\n",
    )

    fun plain(markdown: String): String =
        RULES.fold(markdown.take(MOST).replace("\r\n", "\n")) { s, (what, with) -> what.replace(s, with) }.trim()

    /** "Otterdo:" at the start of a line, in any case, also as a heading, a list item or in bold. */
    private val MARK = Regex("""^[ \t]*(?:#{1,6}[ \t]+|>[ \t]?|[-*+][ \t]+)?[*_]{0,3}otterdo[*_]{0,3}[ \t]*:[*_]{0,3}[ \t]*""", RegexOption.IGNORE_CASE)
    private val HEADING = Regex("""^[ \t]*#{1,6}[ \t]+\S.*""")

    /**
     * What a project's note tells Yapper, on one line: the paragraph after each "Otterdo:", which may
     * begin on a line below it, and nothing else of the note. Without one, nothing.
     */
    fun forYapper(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").split('\n')
        val parts = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val m = MARK.find(lines[i])
            if (m == null) { i++; continue }
            val part = arrayListOf(lines[i++].substring(m.range.last + 1))
            if (part[0].isBlank()) while (i < lines.size && lines[i].isBlank()) i++
            while (i < lines.size && lines[i].isNotBlank() && !HEADING.matches(lines[i]) && MARK.find(lines[i]) == null) part.add(lines[i++])
            parts.add(part.joinToString("\n"))
        }
        return plain(parts.joinToString("\n")).replace(Regex("\\s+"), " ").trim()
    }

    /** What a closed notification has room for. */
    fun firstLine(plain: String): String = plain.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /**
     * What a reminder says under the task's title, closed and opened: when it is due and its project
     * [where], and the description [plain]. None of it beside the title, which would be cut short for it.
     */
    fun under(due: String?, where: String?, plain: String): Pair<String?, String?> {
        val facts = listOfNotNull(due, where).joinToString(" · ").ifEmpty { null }
        if (plain.isBlank()) return facts to null
        return listOfNotNull(facts, firstLine(plain)).joinToString(" · ") to listOfNotNull(facts, plain).joinToString("\n")
    }
}

/**
 * Which reminders to show now and when to wake next. A reminder is shown once per firing time
 * ([key]): a moved one (the task was rescheduled, a repeating task went on) fires again at its
 * new time.
 */
object ReminderPlan {
    class Plan(val show: List<Alarm>, val next: Long?, val live: Set<String>)

    fun key(a: Alarm): String = a.id + "@" + a.fireAt

    /**
     * [hidden] are tasks ticked here that the server has not confirmed; [shown] the keys already
     * shown; [since] when notifications were turned on. One whose time passed while the phone was
     * off is still shown, up to [grace] late.
     */
    fun plan(alarms: List<Alarm>, hidden: Set<String>, shown: Set<String>, since: Long, now: Long, grace: Long): Plan {
        val live = alarms.filter { it.taskId !in hidden && it.fireAt > 0 }
        val from = maxOf(since, now - grace)
        return Plan(
            live.filter { it.fireAt in from..now && key(it) !in shown },
            live.filter { it.fireAt > now && key(it) !in shown }.minOfOrNull { it.fireAt },
            live.mapTo(HashSet()) { key(it) },
        )
    }

    /**
     * The keys of reminders that were moved to a time already gone: not among those [known] at the
     * refresh of [knownAt], and with a firing time before it. One [known] then and passed since is
     * only late, and one set and passed between two refreshes may have been missed: both still show.
     */
    fun past(alarms: List<Alarm>, known: Set<String>, knownAt: Long): Set<String> =
        alarms.filter { it.fireAt <= knownAt && key(it) !in known }.mapTo(HashSet()) { key(it) }

    /** A reminder put off on this phone: [alarm] fires at the later time, for the reminder as it was when it fired at [of]. */
    class Snoozed(val alarm: Alarm, val of: Long)

    /**
     * The snoozed reminders that still stand: the reminder is live and has not moved since (the
     * task was not rescheduled, ticked or its reminder removed), and its later time is not more
     * than [grace] gone.
     */
    fun standing(snoozed: List<Snoozed>, alarms: List<Alarm>, now: Long, grace: Long): List<Snoozed> {
        val at = alarms.associate { it.id to it.fireAt }
        return snoozed.filter { at[it.alarm.id] == it.of && it.alarm.fireAt > now - grace }
    }

    /** [shown] without the keys of firing times more than three days gone. */
    fun pruned(shown: Set<String>, now: Long): Set<String> =
        shown.filterTo(HashSet()) { (it.substringAfterLast('@').toLongOrNull() ?: 0) > now - 3 * 86_400_000L }
}

/** One line of the widget. */
data class Row(
    val id: String,
    val title: String,
    val priority: Int,
    /** The due date and time on this phone's clock; null for a task that is here by its deadline or start alone, or has no date. */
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
    /** Typed into quick add and not on the server yet ([Add]): shown, marked, and not to be ticked or opened. */
    val waiting: Boolean = false,
    /** The server would not take it: marked, and a tap opens it to be put right. */
    val refused: Boolean = false,
    /** The heading it stands under: a day, or [OVERDUE]. In Upcoming, and in Today when something is overdue. */
    val group: String? = null,
    /** Ticked a moment ago: crossed out, and its ring takes that back. */
    val done: Boolean = false,
    /** How far it is set in: under the task above it that it is a sub-task of, or 0. */
    val depth: Int = 0,
    /** A sub-task in its parent's project, which need not be named again. */
    val sameProject: Boolean = false,
    /** A sub-task without a day of its own, shown for its parent: not one of the tasks the list counts. */
    val along: Boolean = false,
    /** Tracked as a habit: without a project it is named that, not Inbox, where it never is. */
    val habit: Boolean = false,
    /** The [DayPart] it stands under, in a Today that is split into them. */
    val part: String? = null,
) {
    companion object {
        const val OVERDUE = "overdue"
    }
}

/** How many tasks these rows are, as the header and the menu say it: not those ticked here, nor sub-tasks only shown for their parent. */
fun List<Row>.open(): Int = count { !it.done && !it.along }

/** What a widget's list is made of, from the top: each a [Row], a [Heading], a [Part] or [Clear]. */
sealed interface Line {
    data class Task(val row: Row) : Line
    /** Over the rows of [group], a [Row.group]. */
    data class Heading(val group: String) : Line
    /** Over the rows of today that are for [part], a [DayPart]. */
    data class Part(val part: String) : Line
    /** Under today's heading, when nothing is left for today. */
    data object Clear : Line

    companion object {
        /** [rows] with their headings. Where there are headings, today always has its own, after what is overdue. */
        fun of(rows: List<Row>, today: LocalDate): List<Line> {
            val out = ArrayList<Line>()
            val day = today.toString()
            var clear = rows.isNotEmpty() && rows.none { it.group == null || it.group == day }
            fun sayClear() {
                if (clear) { out.add(Heading(day)); out.add(Clear) }
                clear = false
            }
            var group: String? = null
            var part: String? = null
            for (r in rows) {
                if (r.group != Row.OVERDUE) sayClear()
                if (r.group != null && r.group != group) out.add(Heading(r.group))
                group = r.group
                if (r.part != null && r.part != part) out.add(Part(r.part))
                part = r.part
                out.add(Task(r))
            }
            sayClear()
            return out
        }
    }
}

/**
 * What the last refresh fetched: every open task that carries a date of some kind, is in the
 * Inbox, is a sub-task or was made of an issue, with the projects and labels to name them. The lists are computed from it when drawn, so a widget turns
 * over at midnight without the network.
 */
class Snapshot(
    val fetchedAt: Long,
    val tasks: List<Task>,
    val projects: Map<String, Named>,
    val labels: Map<String, Named>,
    private val reminderCounts: Map<String, Int>,
    /** Every open sub-task, dated or not, for the pane of its parent. */
    val subs: List<Sub> = emptyList(),
    /** The live reminders of open tasks that have a time to fire at, for this app's own notifications. */
    val alarms: List<Alarm> = emptyList(),
    /** The open tasks that are not among [tasks], as they have no date and no sub-tasks. */
    val others: List<Other> = emptyList(),
) {

    /**
     * Today as the OpenTodo app lists it (web/src/lib/views.ts inToday, dayLists.ts todayList): open
     * tasks due today or earlier, whose deadline is today or past, or whose start has come; not those
     * assigned to someone else or in an archived project; by due date and time, priority, position.
     * [hidden] are the tasks ticked here that the server has not confirmed yet.
     */
    fun today(today: LocalDate, now: LocalTime, zone: ZoneId, me: String?, hidden: Set<String> = emptySet()): List<Row> =
        rows(ViewSpec(), today, now, zone, me, hidden)

    /** The list [spec] names, narrowed to its projects and labels. Upcoming ends [ahead] days after today; 0 is no end. The tasks [always] are not narrowed away. The Inbox is OpenTodo's own, which a task leaves once it has a date, or with [dated] all that has no project, but for habits. */
    fun rows(spec: ViewSpec, today: LocalDate, now: LocalTime, zone: ZoneId, me: String?, hidden: Set<String> = emptySet(), ahead: Int = 0, always: Set<String> = emptySet(), dated: Boolean = false): List<Row> {
        val open = tasks.asSequence()
            .filter { it.id !in hidden }
            .filter { me == null || it.assigneeId == null || it.assigneeId == me }
            .filter { it.projectId == null || projects[it.projectId]?.archived != true || it.id in always }
        val by = if (spec.kind == ViewSpec.INBOX) tasks.associateBy { it.id } else emptyMap()
        /** [t], what it is a sub-task of, and so on up; not for ever with tasks that are each other's parent. */
        fun up(t: Task) = generateSequence(t) { by[it.parentId] }.take(64)
        val mine = open.filter { it.id in always || spec.keeps(it, if (it.parentId == null) it else up(it).last()) }
        // Steps without a day of their own go where their parent goes.
        val steps = if (spec.kind == ViewSpec.INBOX) emptyList() else open
            .filter { it.parentId != null && it.due == null && it.deadline == null && it.start == null && spec.shows(it) }
            .sortedWith(compareBy({ it.position }, { it.id })).toList()
        return nested(steps, when (spec.kind) {
            ViewSpec.UPCOMING -> agenda(mine.toList(), today, now, zone, spec.untimedFirst).let { rows ->
                val last = today.plusDays(ahead.toLong()).toString()
                if (ahead <= 0) rows else rows.filter { it.group == Row.OVERDUE || it.group == null || it.group <= last }
            }
            ViewSpec.INBOX -> if (!dated) mine.filter { it.inbox }.sortedWith(compareBy({ it.position }, { it.id })).map { row(it, null, false) }.toList()
            else mine.filter { t -> !t.habit && (t.inbox || up(t).all { it.projectId == null }) }.sortedWith(compareBy({ it.position }, { it.id })).map { line(it, today, now, zone) }.toList()
            else -> today(mine, today, now, zone, spec.untimedFirst).let { rows -> grouped(rows, today).takeIf { all -> all.any { it.group == Row.OVERDUE } } ?: rows }.let { if (spec.parts) parted(it) else it }
        })
    }

    /**
     * Today's [rows] by the part of the day: the task's own, else that of its time. A sub-task with
     * neither goes with its parent, and what is overdue has none. What is for no part comes last, as
     * [DayPart.ANY]; when that is everything, there is nothing to split. In a part the order stays as it was.
     */
    private fun parted(rows: List<Row>): List<Row> {
        val by = rows.associateBy { it.id }
        val own = tasks.associateBy { it.id }
        fun part(r: Row, depth: Int = 0): String? {
            if (r.group == Row.OVERDUE) return null
            val t = own[r.id]
            return t?.part ?: r.time?.let { DayPart.at(it) }
                // Not for ever with tasks that are each other's parent.
                ?: t?.parentId?.let { by[it] }?.takeIf { depth < 20 }?.let { part(it, depth + 1) }
        }
        val (late, due) = rows.partition { it.group == Row.OVERDUE }
        val placed = due.map { it.copy(part = part(it) ?: DayPart.ANY) }
        return if (placed.all { it.part == DayPart.ANY }) rows else late + placed.sortedBy { DayPart.rank(it.part!!) }
    }

    /**
     * [listed], and the [steps] whose parent is in it, with each sub-task right under its parent and set in, when the parent is in the list
     * too and under the same heading; one listed without its parent stays where it is.
     */
    private fun nested(steps: List<Task>, listed: List<Row>): List<Row> {
        val rows = ArrayList(listed)
        val groups = listed.associateTo(HashMap()) { it.id to (it.group to it.part) }
        // Again while some were added: a step may have steps.
        var left = steps.filter { it.id !in groups }
        while (true) {
            val (now, later) = left.partition { it.parentId in groups }
            if (now.isEmpty()) break
            for (t in now) {
                rows.add(row(t, null, false).copy(group = groups.getValue(t.parentId!!).first, part = groups.getValue(t.parentId).second, along = true))
                groups[t.id] = groups.getValue(t.parentId)
            }
            left = later
        }
        val parents = tasks.associate { it.id to it.parentId }
        val at = rows.associateBy { it.id }
        fun above(r: Row): Row? = parents[r.id]?.let { at[it] }?.takeIf { it.group == r.group && it.part == r.part && it.id != r.id }
        val under = rows.filter { above(it) != null }.groupBy { above(it)!!.id }
        if (under.isEmpty()) return rows
        val out = LinkedHashMap<String, Row>()
        fun put(r: Row, depth: Int) {
            if (r.id in out) return
            out[r.id] = if (depth == 0) r else r.copy(depth = depth, sameProject = above(r)?.project?.id == r.project?.id)
            for (c in under[r.id].orEmpty()) put(c, depth + 1)
        }
        for (r in rows) if (above(r) == null) put(r, 0)
        // Tasks that are each other's parent: listed all the same.
        for (r in rows) put(r, 0)
        return out.values.toList()
    }

    /** The open task [id], whatever list it is in. */
    fun task(id: String): Task? = tasks.firstOrNull { it.id == id }

    /** The open tasks [task] is a sub-task of, the outermost first. */
    fun above(task: Task): List<Task> {
        val out = ArrayList<Task>()
        var next = task.parentId?.let { task(it) }
        // Not for ever with tasks that are each other's parent.
        while (next != null && next.id != task.id && out.none { it.id == next.id }) {
            out.add(0, next)
            next = next.parentId?.let { task(it) }
        }
        return out
    }

    /** [t] as a line by itself, on this phone's clock. */
    private fun line(t: Task, today: LocalDate, now: LocalTime, zone: ZoneId): Row {
        val day = today.toString()
        val local = t.stands(day, zone)
        val clock = "%02d:%02d".format(now.hour, now.minute)
        val late = !t.habit && local != null && (local.date < day || (local.date == day && local.time != null && local.time < clock))
        return row(t, local, late || (t.deadline != null && t.deadline < day))
    }

    private fun row(t: Task, local: Due?, overdue: Boolean) = Row(
        id = t.id, title = t.title, priority = t.priority, date = local?.date, time = local?.time, overdue = overdue,
        recurring = t.recurring, occurrence = t.due?.date, deadline = t.deadline,
        project = t.projectId?.let { projects[it] }, labels = t.labels.mapNotNull { labels[it] },
        reminders = reminderCounts[t.id] ?: 0,
        waiting = t.id.startsWith(Add.ID),
        habit = t.habit,
    )

    /** This snapshot with [extra] tasks among its own: the ones waiting to be sent, so the lists show them where they will be. */
    fun with(extra: List<Task>): Snapshot = if (extra.isEmpty()) this else Snapshot(fetchedAt, tasks + extra, projects, labels, reminderCounts, subs, alarms, others)

    /** This snapshot with [task] as it was just changed here, ahead of the server's word on it. */
    fun replace(task: Task): Snapshot = Snapshot(
        fetchedAt, if (tasks.any { it.id == task.id }) tasks.map { if (it.id == task.id) task else it } else tasks + task, projects, labels, reminderCounts,
        subs.map { if (it.id == task.id) it.copy(title = task.title, priority = task.priority) else it },
        alarms.map { if (it.taskId == task.id) it.copy(title = task.title) else it }, others.filter { it.id != task.id },
    )

    /** This snapshot with [label], just made here. */
    fun with(label: Named): Snapshot = Snapshot(fetchedAt, tasks, projects, labels + (label.id to label), reminderCounts, subs, alarms, others)

    /** This snapshot without the task [id], deleted here. */
    fun without(id: String): Snapshot =
        Snapshot(fetchedAt, tasks.filter { it.id != id }, projects, labels, reminderCounts, subs.filter { it.id != id && it.parentId != id }, alarms.filter { it.taskId != id }, others.filter { it.id != id })

    /** The open sub-tasks of [parent], in the server's order. */
    fun children(parent: String, hidden: Set<String> = emptySet()): List<Sub> = subs.filter { it.parentId == parent && it.id !in hidden }

    /**
     * The open sub-tasks that are done with the task [id], at every level, as the OpenTodo app does it
     * (web/src/lib/ops.ts planCompletePlain): none for a repeating task, whose steps wait for its next
     * date. The API completes only the task it is told, so each is ticked by itself.
     */
    fun doneWith(id: String): List<String> {
        if (task(id)?.recurring == true) return emptyList()
        val out = LinkedHashSet<String>()
        var level = listOf(id)
        while (level.isNotEmpty()) {
            level = subs.filter { it.parentId in level && it.id != id && it.id !in out }.map { it.id }
            out.addAll(level)
        }
        return out.toList()
    }

    /** How many live reminders the task [id] has. */
    fun reminders(id: String): Int = reminderCounts[id] ?: 0

    /**
     * Upcoming as Todoist has it: what is overdue, then today, then the days ahead, each row with
     * its [Row.group]. A task due today whose time has passed stays under today. One that Today
     * lists only because it has started is under the day it is due, when that is ahead.
     */
    private fun agenda(tasks: List<Task>, today: LocalDate, now: LocalTime, zone: ZoneId, untimedFirst: Boolean): List<Row> {
        val day = today.toString()
        val ahead = upcoming(tasks.asSequence(), today, now, zone, untimedFirst)
        val later = ahead.mapTo(HashSet()) { it.id }
        val due = today(tasks.asSequence(), today, now, zone, untimedFirst)
            .filter { it.id !in later || (it.deadline != null && it.deadline <= day) }
        val here = due.mapTo(HashSet()) { it.id }
        return grouped(due, today) + ahead.filter { it.id !in here }
    }

    /** Today's [rows] under Overdue, those due before today, and today. */
    private fun grouped(rows: List<Row>, today: LocalDate): List<Row> {
        val day = today.toString()
        val (late, due) = rows.partition { r -> if (r.date != null && r.date <= day) r.date < day else r.deadline != null && r.deadline < day }
        return late.map { it.copy(group = Row.OVERDUE) } + due.map { it.copy(group = day) }
    }

    /**
     * The days ahead as the OpenTodo app lists them (web/src/lib/views.ts inUpcoming, upcomingDate): open
     * tasks due after today, undated ones whose deadline is ahead, and tasks without a project that
     * wait for a start date, under that date; not those parked in Someday or waiting for a start
     * otherwise. By the day they are listed under, then time, priority, position.
     */
    private fun upcoming(tasks: Sequence<Task>, today: LocalDate, now: LocalTime, zone: ZoneId, untimedFirst: Boolean): List<Row> {
        val day = today.toString()
        val clock = "%02d:%02d".format(now.hour, now.minute)
        return tasks.mapNotNull { t ->
            val local = t.due?.local(zone)
            val deferred = t.start != null && t.start != "someday" && (t.start > day || (t.start == day && t.startTime != null && t.startTime > clock))
            val on = when {
                t.projectId == null && deferred -> if (local == null) t.start else local.date.takeIf { it > day }
                t.start == "someday" || deferred -> null
                local != null -> local.date.takeIf { it > day }
                else -> t.deadline?.takeIf { it > day }
            } ?: return@mapNotNull null
            Triple(t, on, row(t, local, false))
        }
            .sortedWith(compareBy({ it.second }, { it.third.time ?: untimed(untimedFirst) }, { it.first.priority }, { it.first.position }, { it.first.id }))
            .map { it.third.copy(group = it.second) }
            .toList()
    }

    /** Where a task without a time sorts among the times of its day. */
    private fun untimed(first: Boolean): String = if (first) "" else "99:99"

    private fun today(tasks: Sequence<Task>, today: LocalDate, now: LocalTime, zone: ZoneId, untimedFirst: Boolean): List<Row> {
        val day = today.toString()
        val clock = "%02d:%02d".format(now.hour, now.minute)
        return tasks
            .mapNotNull { t ->
                val local = t.stands(day, zone)
                val hard = (local != null && local.date <= day) || (t.deadline != null && t.deadline <= day)
                val started = t.start != null && t.start != "someday" && t.start <= day && !(t.start == day && t.startTime != null && t.startTime > clock)
                if (!hard && !started) return@mapNotNull null
                val late = !t.habit && local != null && (local.date < day || (local.date == day && local.time != null && local.time < clock))
                val overdue = late || (t.deadline != null && t.deadline < day && local?.date != day)
                t to row(t, local, overdue)
            }
            .sortedWith(
                compareBy<Pair<Task, Row>>({ it.second.date ?: if (untimedFirst) day else "9999-99-99" }, { it.second.time ?: untimed(untimedFirst) }, { it.first.priority }, { it.first.position }, { it.first.id }),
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
        .put("subs", JSONArray(subs.map { JSONObject().put("id", it.id).put("parent", it.parentId).put("title", it.title).put("priority", it.priority) }))
        .put("alarms", JSONArray(alarms.map { JSONObject().put("id", it.id).put("task", it.taskId).put("at", it.fireAt).put("title", it.title).put("notes", it.notes) }))
        .put("others", JSONArray(others.map { JSONObject().put("id", it.id).put("title", it.title).put("project", it.projectId ?: JSONObject.NULL) }))

    companion object {
        private fun named(n: Named) = JSONObject().put("id", n.id).put("name", n.name).put("color", n.color ?: JSONObject.NULL).put("archived", n.archived).apply {
            if (n.note.isNotEmpty()) put("note", n.note)
            if (n.position != 0.0) put("position", n.position)
            if (n.parent != null) put("parent_id", n.parent)
            if (n.used != 0L) put("used", n.used)
        }

        private fun names(a: JSONArray?): Map<String, Named> {
            val out = LinkedHashMap<String, Named>()
            if (a != null) for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (!o.isNull("deleted_at")) continue
                val id = o.str("id") ?: continue
                out[id] = Named(id, o.str("name").orEmpty(), o.str("color"), o.optBoolean("archived", false), o.str("note") ?: Notes.forYapper(o.str("description").orEmpty()),
                    o.optDouble("position", 0.0).takeIf { it.isFinite() } ?: 0.0, o.str("parent_id"), o.optLong("used", 0))
            }
            return out
        }

        /**
         * From the server's answers: keeps the open tasks that have a due date, a deadline or a start
         * date, those in the Inbox, sub-tasks and their parents and those made of issues, and counts their reminders that are neither deleted nor dismissed.
         *
         * The Inbox is decided here, while every task is at hand (web/src/lib/inbox.ts): open, without
         * a project or a schedule (a due date, a start, Someday, a time sector), and no parent that has
         * either, whether that parent is open or done.
         */
        fun fromServer(now: Long, tasks: JSONArray, projects: JSONArray, labels: JSONArray, reminders: JSONArray): Snapshot {
            val all = (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
            fun placed(o: JSONObject) = o.str("project_id") != null || !o.isNull("due") || o.str("start") != null || o.str("sector") != null
            val byId = all.mapNotNull { o -> o.str("id")?.let { it to o } }.toMap()
            fun inInbox(o: JSONObject): Boolean {
                if (placed(o)) return false
                var parent = o.str("parent_id")
                var depth = 0
                while (parent != null && depth++ < 64) {
                    val p = byId[parent] ?: break
                    if (placed(p)) return false
                    parent = p.str("parent_id")
                }
                return true
            }
            // One day of a habit, open apart from it (ticked and taken back), is a task of its own that only names its series.
            fun ofHabit(o: JSONObject) = o.str("series_id")?.let { byId[it] }?.optBoolean("habit", false) == true
            fun ofAvoid(o: JSONObject) = ofHabit(o) && byId[o.str("series_id")]?.str("habit_mode") == Task.AVOID
            // The parents of open sub-tasks too, whatever they lack: a sub-task's pane names them and goes back to them.
            val parents = all.mapNotNullTo(HashSet()) { o -> Task.parseOpen(o)?.parentId }
            val dated = all.mapNotNull { o -> Task.parseOpen(o)?.let { it.copy(inbox = inInbox(o), habit = it.habit || ofHabit(o), avoid = it.avoid || ofAvoid(o)) } }
                .filter { it.inbox || it.projectId == null || it.due != null || it.deadline != null || (it.start != null && it.start != "someday") || it.parentId != null || it.id in parents || it.issue != null }
            val ids = dated.mapTo(HashSet()) { it.id }
            val counts = HashMap<String, Int>()
            val open = all.mapNotNull { o -> Task.parseOpen(o) }.associateBy { it.id }
            val notes = HashMap<String, String>()
            val alarms = ArrayList<Alarm>()
            for (i in 0 until reminders.length()) {
                val r = reminders.optJSONObject(i) ?: continue
                val task = r.str("task_id") ?: continue
                // A dismissal from before the firing time was of an earlier firing (a snooze, a task that moved).
                if (!r.isNull("deleted_at") || (!r.isNull("dismissed_at") && r.optLong("dismissed_at", 0) >= r.optLong("fire_at", 0))) continue
                if (task in ids) counts.merge(task, 1, Int::plus)
                // One whose time is days gone is of no use to a notification.
                val at = r.optLong("fire_at", 0)
                val id = r.str("id")
                val of = open[task]
                // Set when its time had already passed (a task added at 7:30 for 7:00): nothing to remind of.
                val stale = !r.isNull("created_at") && r.optLong("created_at", 0) >= at
                if (id != null && of != null && !stale && at > now - 2 * 86_400_000L) alarms.add(Alarm(id, task, at, of.title, notes.getOrPut(task) { Notes.plain(byId[task]?.str("description").orEmpty()) }))
            }
            val subs = all.mapNotNull { o -> Task.parseOpen(o)?.takeIf { it.parentId != null } }
                .sortedWith(compareBy({ it.position }, { it.id }))
                .map { Sub(it.id, it.parentId!!, it.title, it.priority) }
            // Done ones too: what counts is when something was put there.
            val used = HashMap<String, Long>()
            for (o in all) o.str("project_id")?.let { used.merge(it, o.optLong("created_at", 0), ::maxOf) }
            return Snapshot(now, dated, names(projects).mapValues { (id, p) -> p.copy(used = used[id] ?: 0) }, names(labels), counts, subs, alarms.sortedWith(compareBy({ it.fireAt }, { it.id })), open.values.filter { it.id !in ids }.map { Other(it.id, it.title, it.projectId) })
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
                    o.optJSONArray("subs")?.let { s ->
                        (0 until s.length()).mapNotNull { i ->
                            val x = s.optJSONObject(i) ?: return@mapNotNull null
                            Sub(x.str("id") ?: return@mapNotNull null, x.str("parent") ?: return@mapNotNull null, x.optString("title"), x.optInt("priority", 4))
                        }
                    }.orEmpty(),
                    o.optJSONArray("alarms")?.let { s ->
                        (0 until s.length()).mapNotNull { i ->
                            val x = s.optJSONObject(i) ?: return@mapNotNull null
                            Alarm(x.str("id") ?: return@mapNotNull null, x.str("task") ?: return@mapNotNull null, x.optLong("at", 0), x.optString("title"), x.optString("notes"))
                        }
                    }.orEmpty(),
                    o.optJSONArray("others")?.let { s ->
                        (0 until s.length()).mapNotNull { i -> s.optJSONObject(i)?.let { x -> x.str("id")?.let { Other(it, x.optString("title"), x.str("project")) } } }
                    }.orEmpty(),
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/** A string member, or null when it is absent, JSON null or empty. */
internal fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
