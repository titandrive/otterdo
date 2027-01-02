package io.github.titandrive.otterdo

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** What the server says of one day of a habit (docs/api.md "Habits"). */
object DayState {
    const val DONE = "done"
    const val TINY = "tiny"
    const val PARTIAL = "partial"
    const val SKIPPED = "skipped"
    const val SLIPPED = "slipped"
    const val MISSED = "missed"
    const val REST = "rest"
    const val PENDING = "pending"
    const val UPCOMING = "upcoming"
    /** Asks the server to take a day's record back. */
    const val CLEAR = "clear"

    /** The day counts towards the streak. */
    fun kept(state: String?): Boolean = state == DONE || state == TINY || state == PARTIAL
    /** Nothing is left to do that day. */
    fun full(state: String?): Boolean = state == DONE || state == TINY
}

/** A habit with its numbers as the server works them out, and its days around the one it was read on. */
data class Habit(
    val id: String,
    val title: String,
    val unit: String = "",
    /** The colour it has in OpenTodo, `#rrggbb`. */
    val color: String? = null,
    val part: String? = null,
    /** The day it stands on: today or before while it is to be done, ahead when it is done. */
    val current: String? = null,
    val streak: Int = 0,
    /** A habit of so many times a week or month, and how many there are so far; 0 is none. */
    val target: Int = 0,
    val period: String? = null,
    val kept: Int = 0,
    /** A habit that is counted: the day's goal, what a tap adds, and whether OpenTodo asks how much instead. */
    val goal: Double = 0.0,
    val step: Double = 1.0,
    val ask: Boolean = false,
    /** Something to keep from: a day is kept unless a slip is logged. */
    val avoid: Boolean = false,
    /** State and amount by day; a day that is not one of the habit's has none. */
    val days: Map<String, Pair<String, Double>> = emptyMap(),
    /** The smallest form that still counts, in the user's words; empty for a habit without one. */
    val tiny: String = "",
    /** OpenTodo asks how it went after each check-in. */
    val askNote: Boolean = false,
    /** What was noted of a day, by day. */
    val notes: Map<String, String> = emptyMap(),
) {
    fun amount(day: String): Double = days[day]?.second ?: 0.0

    /** What [day] is when today is [today]: the server's word, read again for a day that has come or gone since. */
    fun state(day: String, today: String): String? {
        val s = days[day]?.first
        val open = s == DayState.PENDING || s == DayState.UPCOMING
        return when {
            avoid && s == DayState.UPCOMING && day <= today -> DayState.DONE
            s == null && day == today && early(today) -> DayState.DONE
            avoid || !open -> s
            day < today -> DayState.MISSED
            // One that waits since an earlier day can be done today.
            day == today && (current == null || current <= today) -> DayState.PENDING
            else -> DayState.UPCOMING
        }
    }

    /** To avoid, and counted from tomorrow only: today can be logged all the same, which has it count from today ([Habits.send]). */
    fun early(today: String): Boolean = avoid && current == LocalDate.parse(today).plusDays(1).toString()

    /** Still to do on [day]: for one to avoid there is nothing to do. */
    fun due(day: String): Boolean = !avoid && open(day) && state(day, day).let { !DayState.full(it) && it != DayState.SKIPPED && it != DayState.REST }

    /** [day] can be logged: it is one of the habit's days, and not ahead. */
    fun open(day: String, today: String = day): Boolean = day <= today && state(day, today).let { it != null && it != DayState.UPCOMING }

    /** [day] was checked in, or for one to avoid a slip was logged: there is a record of it, which can have a note. */
    fun logged(day: String, today: String = day): Boolean = state(day, today).let { if (avoid) it == DayState.SLIPPED else DayState.full(it) }

    /** [tap] leaves no record of its day, and so no note. */
    fun clears(tap: HabitTap): Boolean = if (tap.amount != null) tap.amount < goal else tap.state == DayState.CLEAR

    /** The day as it is, with [note] on it; null for a day without a record. */
    fun noted(day: String, today: String, note: String): HabitTap? = when {
        !logged(day, today) -> null
        // The whole amount again, as it may not have been sent yet. A day can be done without one, checked off as a task.
        goal > 0 && amount(day) >= goal -> HabitTap(id, day, null, amount(day), 0, 0, note)
        else -> HabitTap(id, day, state(day, today), null, 0, 0, note)
    }

    /** This habit with [tap] made: as the server will have it, near enough until it answers. What a day gone by does to the streak is left to it. */
    fun with(tap: HabitTap, today: String = tap.day): Habit {
        val before = days[tap.day]?.first
        val amount = tap.amount ?: amount(tap.day)
        val now = when {
            tap.amount != null -> if (amount >= goal) DayState.DONE else if (amount > 0) DayState.PARTIAL else DayState.PENDING
            tap.state == DayState.CLEAR -> if (avoid) DayState.DONE else DayState.PENDING
            else -> tap.state ?: return this
        }
        val past = tap.day < today
        val change = (if (DayState.kept(now)) 1 else 0) - (if (DayState.kept(before)) 1 else 0)
        return copy(
            days = days + (tap.day to (now to amount)),
            notes = if (clears(tap)) notes - tap.day else if (tap.note != null) notes + (tap.day to tap.note) else notes,
            // Taken back: it stands on that day again.
            current = if (past || avoid || DayState.full(now) || current == null || current <= tap.day) current else tap.day,
            streak = if (past) streak else if (avoid) { if (now == DayState.SLIPPED) 0 else streak } else if (target > 0) streak else maxOf(0, streak + change),
            kept = if (target > 0) maxOf(0, kept + change) else kept,
        )
    }

    /** What a tap on its ring does [today], as it stands now; null when there is nothing to log. With [round], one more at the goal starts over. */
    fun tap(today: String, at: Long, until: Long, round: Boolean = false): HabitTap? {
        if (!open(today)) return null
        // Counted: always one more, as in OpenTodo. More than the goal counts too.
        return if (goal > 0 && !(round && DayState.full(state(today, today)))) add(today, step, at, until) else toggle(today, today, at, until)
    }

    /** [day] with [by] more, or less. */
    fun add(day: String, by: Double, at: Long = 0, until: Long = 0): HabitTap =
        HabitTap(id, day, null, maxOf(0.0, Math.round((amount(day) + by) * 1000) / 1000.0), at, until)

    /** What a tap on [day] itself does: it is done, or that is taken back. Null for a day that cannot be logged. */
    fun toggle(day: String, today: String, at: Long = 0, until: Long = 0): HabitTap? {
        if (!open(day, today)) return null
        val state = state(day, today)
        return when {
            goal > 0 -> HabitTap(id, day, null, if (DayState.full(state)) 0.0 else goal, at, until)
            avoid -> HabitTap(id, day, if (state == DayState.SLIPPED) DayState.CLEAR else DayState.SLIPPED, null, at, until)
            else -> HabitTap(id, day, if (DayState.full(state)) DayState.CLEAR else DayState.DONE, null, at, until)
        }
    }

    /** [tap] asks for what is so already: tapped there and back. */
    fun already(tap: HabitTap): Boolean = (tap.note == null || tap.note == notes[tap.day]) && days[tap.day].let { was ->
        // A day can be done without an amount, checked off as a task.
        if (tap.amount != null) tap.amount == (was?.second ?: 0.0) && (tap.amount >= goal) == DayState.full(was?.first)
        else if (tap.state == DayState.CLEAR) if (avoid) was?.first != DayState.SLIPPED else !DayState.kept(was?.first) && was?.first != DayState.SKIPPED
        else tap.state == was?.first
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("unit", unit).put("color", color ?: JSONObject.NULL).put("part", part ?: JSONObject.NULL)
        .put("current", current ?: JSONObject.NULL).put("streak", streak).put("target", target).put("period", period ?: JSONObject.NULL).put("kept", kept)
        .put("goal", goal).put("step", step).put("ask", ask).put("avoid", avoid).put("tiny", tiny).put("ask_note", askNote)
        .put("days", JSONArray(days.map { (d, s) -> JSONObject().put("date", d).put("state", s.first).put("amount", s.second).apply { notes[d]?.let { put("note", it) } } }))

    companion object {
        /** The colours OpenTodo gives habits without one, by their id (web/src/app/habits/habitText.ts habitHue). */
        private val HUES = listOf("#f97316", "#eab308", "#84cc16", "#22c55e", "#14b8a6", "#06b6d4", "#3b82f6", "#6366f1", "#8b5cf6", "#ec4899", "#64748b")

        fun hue(id: String): String = HUES[id.fold(0) { h, c -> h * 31 + c.code }.toUInt().mod(HUES.size.toUInt()).toInt()]

        private fun days(a: JSONArray?): Map<String, Pair<String, Double>> = LinkedHashMap<String, Pair<String, Double>>().apply {
            if (a != null) for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                put(o.str("date") ?: continue, (o.str("state") ?: continue) to o.optDouble("amount", 0.0))
            }
        }

        /** The notes of [a]: the server has them among what people wrote, the phone's own file beside the state. */
        private fun notes(a: JSONArray?): Map<String, String> = LinkedHashMap<String, String>().apply {
            if (a != null) for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                put(o.str("date") ?: continue, o.optJSONObject("untrusted_text")?.str("note") ?: o.str("note") ?: continue)
            }
        }

        fun parse(o: JSONObject): Habit? = Habit(
            o.str("id") ?: return null, o.str("title").orEmpty(), o.str("unit").orEmpty(), o.str("color"), o.str("part"), o.str("current"), o.optInt("streak"),
            o.optInt("target"), o.str("period"), o.optInt("kept"), o.optDouble("goal", 0.0), o.optDouble("step", 1.0), o.optBoolean("ask"), o.optBoolean("avoid"), days(o.optJSONArray("days")),
            o.str("tiny").orEmpty(), o.optBoolean("ask_note"), notes(o.optJSONArray("days")),
        )

        /** The answer of `GET /habits/{id}` or of logging a day; [task] is the habit's task, which alone has its colour. */
        fun fromServer(answer: JSONObject, task: JSONObject?, project: String?): Habit? {
            val h = answer.optJSONObject("habit") ?: return null
            val id = h.str("id") ?: return null
            val words = h.optJSONObject("untrusted_text")
            val first = task?.optJSONObject("split_from")?.str("series") ?: id
            return Habit(
                id, words?.str("title").orEmpty(), words?.str("unit").orEmpty(), task?.str("habit_color") ?: project ?: hue(first), h.str("day_part"), h.str("current_date"),
                h.optInt("streak"), h.optInt("target"), h.str("period"), h.optInt("kept"), h.optDouble("amount", 0.0), h.optDouble("step", 1.0).takeIf { it > 0 } ?: 1.0,
                task?.optBoolean("habit_ask", false) == true, h.str("mode") == "avoid", days(answer.optJSONArray("days")),
                words?.str("tiny").orEmpty(), task?.optBoolean("habit_ask_note", false) == true, notes(answer.optJSONArray("days")),
            )
        }

        /** By the part of the day, as OpenTodo's own board, then by name. */
        fun sorted(habits: List<Habit>): List<Habit> = habits.sortedWith(compareBy({ DayPart.rank(it.part ?: DayPart.ANY) }, { it.title.lowercase() }))
    }
}

/** A day of a habit logged here that the server has not got yet: the [state], or for one that is counted the day's whole [amount]; [note] is how it went, null to leave what is there. */
data class HabitTap(val id: String, val day: String, val state: String?, val amount: Double?, val at: Long, val until: Long, val note: String? = null) {
    /** More taps may follow: nothing is sent yet. */
    fun held(now: Long = System.currentTimeMillis()): Boolean = now in at until until
}

/** The habits as last read, and what was logged since. */
object Habits {
    private val lock = Any()

    private fun file(context: Context) = File(context.filesDir, "habits.json")
    private fun tapsFile(context: Context) = File(context.filesDir, "habit-taps.json")

    private fun write(f: File, a: JSONArray) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(f)
    }

    private fun <T : Any> read(f: File, one: (JSONObject) -> T?): List<T>? = if (!f.exists()) null else try {
        val a = JSONArray(f.readText())
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(one) }
    } catch (e: Exception) {
        null
    }

    /** Null before a first read. */
    private fun kept(context: Context): List<Habit>? = synchronized(lock) { read(file(context)) { Habit.parse(it) } }

    private fun keep(context: Context, habits: List<Habit>) = synchronized(lock) { write(file(context), JSONArray(habits.map { it.toJson() })) }

    fun taps(context: Context): List<HabitTap> = synchronized(lock) {
        read(tapsFile(context)) { o ->
            HabitTap(o.str("id") ?: return@read null, o.str("day") ?: return@read null, o.str("state"), if (o.isNull("amount")) null else o.optDouble("amount"), o.optLong("at"), o.optLong("until"), o.str("note"))
        }.orEmpty()
    }

    private fun writeTaps(context: Context, taps: List<HabitTap>) = write(tapsFile(context), JSONArray(taps.map {
        JSONObject().put("id", it.id).put("day", it.day).put("state", it.state ?: JSONObject.NULL).put("amount", it.amount ?: JSONObject.NULL).put("at", it.at).put("until", it.until).put("note", it.note ?: JSONObject.NULL)
    }))

    /** The habits as a widget shows them, with what was logged here; null before a first read. */
    fun list(context: Context): List<Habit>? = synchronized(lock) {
        val taps = taps(context).groupBy { it.id }
        val today = LocalDate.now().toString()
        // One ticked in a list of tasks is done too.
        val ticked = Store.pending(context).mapTo(HashSet()) { it.id }
        kept(context)?.map { h ->
            val seen = taps[h.id].orEmpty().sortedBy { it.at }.fold(h) { a, t -> a.with(t, today) }
            if (h.id in ticked && seen.state(today, today) == DayState.PENDING) seen.with(HabitTap(h.id, today, DayState.DONE, null, 0, 0)) else seen
        }
    }

    /** Those the habits widget [widget] is set to show. */
    fun shown(context: Context, widget: Int): List<Habit>? = Prefs(context).hidden(widget).let { hidden -> list(context)?.filter { it.id !in hidden } }

    /** Those tapped a moment ago: where a habit goes once it is done, it stays until then, to be taken back. */
    fun held(context: Context): Set<String> = taps(context).filter { it.held() }.mapTo(HashSet()) { it.id }

    /** Whether a habits widget is there that has nothing to show yet. */
    fun wanted(context: Context): Boolean = HabitWidget.placed(context) && !file(context).exists()

    fun clear(context: Context) = synchronized(lock) {
        file(context).delete()
        tapsFile(context).delete()
    }

    /**
     * A tap on the ring of [id]: shown at once, sent [Tick.HOLD_MS] after the last one, so taps for
     * more add up and one taken back is never sent. False when today is none of the habit's days.
     */
    fun tap(context: Context, id: String, round: Boolean = false): Boolean = LocalDate.now().toString().let { today -> log(context, id) { it.tap(today, 0, 0, round) } }

    /** [tap], and whether that was a check-in of a habit that asks how it went: then there is a note to ask for. */
    fun checkIn(context: Context, id: String, round: Boolean = false): Boolean = asks(context, id) { tap(context, id, round) }

    /** [tick] checks the task [id] off in a list: whether that was such a check-in. One that was left from an earlier day is checked in for today ([Sync]). */
    fun checkOff(context: Context, id: String, tick: () -> Unit): Boolean =
        asks(context, id, tick) && Store.pending(context).any { it.id == id && it.occurrence != null && it.occurrence <= LocalDate.now().toString() }

    private fun asks(context: Context, id: String, make: () -> Unit): Boolean {
        val today = LocalDate.now().toString()
        fun now() = list(context)?.firstOrNull { it.id == id }
        val before = now()?.logged(today)
        make()
        return before == false && now()?.let { it.askNote && it.logged(today) } == true
    }

    /**
     * The tick of a habit that was left from an earlier day is for the day it was made, as in OpenTodo
     * (web/src/lib/habitActions.ts checkIn): that day is logged, and the habit goes on from there. False for
     * any other, and on a day that is none of the habit's own: then the day it was left from is completed.
     */
    fun caughtUp(context: Context, api: Api, p: Pending): Boolean {
        val zone = ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(p.at).atZone(zone).toLocalDate().toString()
        if (p.occurrence == null || p.occurrence >= day) return false
        val h = kept(context)?.firstOrNull { it.id == p.id }?.takeIf { !it.avoid && it.open(day) } ?: return false
        return try {
            api.post("/habits/${enc(p.id)}/log", JSONObject().put("date", day).put("timezone", zone.id).apply {
                // One with an amount has all of it.
                if (h.goal > 0) put("set_amount", maxOf(h.goal, h.days[day]?.second ?: 0.0)) else put("state", DayState.DONE)
            })
            true
        } catch (e: ApiException) {
            if (e.status != 400 && e.status != 404) throw e
            false
        }
    }

    /** The tick of [id] reached the server: the day stays done until the habits are read again. */
    fun ticked(context: Context, id: String) = synchronized(lock) {
        val today = LocalDate.now().toString()
        val habits = kept(context) ?: return@synchronized
        if (habits.any { it.id == id && it.state(today, today) == DayState.PENDING })
            keep(context, habits.map { if (it.id == id) it.with(HabitTap(id, today, DayState.DONE, null, 0, 0), today) else it })
    }

    /** The tick of [id] was taken back: what was logged on top of it today goes too. */
    fun unticked(context: Context, id: String) = synchronized(lock) {
        val today = LocalDate.now().toString()
        val taps = taps(context)
        val left = taps.filterNot { it.id == id && it.day == today && it.held() }
        if (left.size < taps.size) writeTaps(context, left)
    }

    /** The same for what [what] makes of the habit as it stands: a day gone by, or an amount. */
    fun log(context: Context, id: String, what: (Habit) -> HabitTap?): Boolean {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        var until = now + Tick.HOLD_MS
        synchronized(lock) {
            val habit = list(app)?.firstOrNull { it.id == id } ?: return false
            val made = what(habit) ?: return false
            // Checked off in a list a moment ago: that tick goes first, or is taken back with the day.
            val today = made.day == LocalDate.now().toString()
            if (today && habit.clears(made)) Tick.drop(app, id)
            val tick = if (today) Store.pending(app).firstOrNull { it.id == id } else null
            if (tick != null) until = maxOf(until, tick.until)
            // A note that was not sent yet goes along with what replaces it.
            val note = made.note ?: if (habit.clears(made)) null else taps(app).firstOrNull { it.id == id && it.day == made.day }?.note
            val tap = made.copy(at = now, until = until, note = note)
            val others = taps(app).filterNot { it.id == id && it.day == tap.day }
            val base = kept(app)?.firstOrNull { it.id == id }
            // One not held any more may be on its way: what undoes it has to be sent as well.
            val sent = tick != null || taps(app).any { it.id == id && it.day == tap.day && !it.held(now) }
            writeTaps(app, if (!sent && base?.already(tap) == true) others else others + tap)
        }
        HabitWidget.redrawAll(app)
        Handler(Looper.getMainLooper()).postDelayed({ HabitWidget.redrawAll(app); if (taps(app).any { !it.held() }) Sync.runAsync(app) }, until - now + 50)
        SyncJob.soon(app, until - now + 1_000)
        return true
    }

    /** Sends what was logged. A day's state or whole amount, so a retry after a lost answer changes nothing more. */
    fun send(context: Context, api: Api) {
        val zone = ZoneId.systemDefault().id
        for (t in taps(context).sortedBy { it.at }) {
            // Before the tick of its task, it would have that complete the next day too.
            if (t.held() || Store.pending(context).any { it.id == t.id }) continue
            val was = kept(context)?.firstOrNull { it.id == t.id }
            val body = JSONObject().put("date", t.day).put("timezone", zone)
            if (t.amount != null) body.put("set_amount", t.amount) else body.put("state", t.state).apply { t.note?.let { put("note", it) } }
            try {
                if (t.state == DayState.SLIPPED && was?.early(t.day) == true) back(api, t, was.current)
                val answer = api.post("/habits/${enc(t.id)}/log", body)
                // The server takes no note with an amount: it goes on the record the goal made.
                if (t.amount != null && t.note != null && was?.clears(t) == false)
                    api.post("/habits/${enc(t.id)}/log", JSONObject().put("date", t.day).put("timezone", zone).put("state", DayState.DONE).put("note", t.note))
                if (t.state == DayState.CLEAR && was != null) back(api, t, answer.optJSONObject("habit")?.str("current_date"))
                synchronized(lock) {
                    // Kept as answered until the read that follows, so nothing flickers.
                    val now = was?.with(t, LocalDate.now().toString())
                    if (now != null) keep(context, kept(context).orEmpty().map { if (it.id == t.id) now else it })
                    writeTaps(context, taps(context).filterNot { it.id == t.id && it.day == t.day && it.at == t.at })
                }
            } catch (e: ApiException) {
                if (e.status == 401 || e.status == 429 || e.status >= 500 || e.code == "insufficient_scope") throw e
                // Refused: the habit is gone, or that day is none of its own any more. It shows as the server has it.
                synchronized(lock) { writeTaps(context, taps(context).filterNot { it.id == t.id && it.day == t.day && it.at == t.at }) }
            }
        }
    }

    /**
     * A day taken back is due again, as the web app does it (web/src/lib/habitLog.ts planUncheck):
     * the server only takes the record away, and would have the day missed. One to avoid counts from
     * its date on, so with that ahead the day would be none of its own any more. Not when a later day was
     * logged since, nor for a task whose start or deadline would have to move along.
     */
    private fun back(api: Api, t: HabitTap, current: String?) {
        if (t.day != LocalDate.now().toString() || (current ?: return) <= t.day) return
        val task = api.get("/tasks/${enc(t.id)}").let { it.optJSONObject("task") ?: it }
        val due = task.optJSONObject("due") ?: return
        if ((due.str("date") ?: return) <= t.day || !task.isNull("deadline") || !task.isNull("start")) return
        val later = api.get("/habits/${enc(t.id)}?from=${t.day}&to=${LocalDate.parse(t.day).plusDays(60)}").optJSONArray("days") ?: return
        for (i in 0 until later.length()) later.optJSONObject(i)?.let { d ->
            val state = d.str("state")
            if ((d.str("date") ?: "") > t.day && (DayState.kept(state) || state == DayState.SKIPPED)) return
        }
        api.patch("/tasks/${enc(t.id)}", JSONObject().put("due", JSONObject(due.toString()).put("date", t.day)))
    }

    /** Reads the habits and their days from a week ago to a week ahead, so a new day needs no network. [tasks] and [projects] are the server's, for the colours. */
    fun fetch(context: Context, api: Api, tasks: JSONArray, projects: Map<String, Named>) {
        val zone = "timezone=" + enc(ZoneId.systemDefault().id)
        val rows = (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }.associateBy { it.str("id") }
        val list = api.list("habits?$zone", "habits")
        val today = LocalDate.now()
        val habits = (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            try {
                Habit.fromServer(api.get("/habits/${enc(id)}?from=${today.minusDays(6)}&to=${today.plusDays(7)}&$zone"), rows[id], o.str("project_id")?.let { projects[it]?.color })
            } catch (e: ApiException) {
                // Deleted between the two questions.
                if (e.status != 404) throw e
                null
            }
        }
        keep(context, Habit.sorted(habits))
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
