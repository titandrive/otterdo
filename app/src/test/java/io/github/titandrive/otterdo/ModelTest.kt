package io.github.titandrive.otterdo

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {
    private val zone = ZoneId.of("America/Chicago")
    private val today = LocalDate.parse("2026-12-20")
    private val noon = LocalTime.of(12, 0)

    private fun task(id: String, vararg fields: Pair<String, Any?>): JSONObject {
        val o = JSONObject().put("id", id).put("title", id).put("priority", 4).put("position", 1.0)
            .put("project_id", JSONObject.NULL).put("completed_at", JSONObject.NULL).put("deleted_at", JSONObject.NULL)
        for ((k, v) in fields) o.put(k, v ?: JSONObject.NULL)
        return o
    }

    private fun due(date: String, time: String? = null, tz: String? = null) =
        JSONObject().put("date", date).apply { if (time != null) put("time", time); if (tz != null) put("tz", tz) }

    private fun snapshot(vararg tasks: JSONObject, projects: JSONArray = JSONArray(), reminders: JSONArray = JSONArray()) =
        Snapshot.fromServer(1, JSONArray(tasks.toList()), projects, JSONArray(), reminders)

    private fun ids(s: Snapshot, me: String? = null, hidden: Set<String> = emptySet()) = s.today(today, noon, zone, me, hidden).map { it.id }

    @Test fun aPickedDayAndTimeInWords() {
        val at = LocalTime.of(21, 0)
        assertEquals(
            listOf("today", "tomorrow", "29 Dec", "19 Dec 2026", "1 Jan 2027"),
            listOf("2026-12-20", "2026-12-21", "2026-12-29", "2026-12-19", "2027-01-01").map { QuickText.dayWords(LocalDate.parse(it), today) },
        )
        assertEquals("tomorrow 9:00 PM", QuickText.dueWords("tomorrow", at, false))
        assertEquals("21:00", QuickText.dueWords(null, at, true))
        assertEquals("today", QuickText.dueWords("today", null, false))
        assertEquals(null, QuickText.dueWords(null, null, false))
        assertEquals(listOf(true, true, true, false, false), listOf("9pm", "9:00 PM", "21:00", "tomorrow 9pm", "29 Dec").map { TitleEdit.clock(it) })
    }

    @Test fun aLabelMadeHereIsKept() {
        val s = Snapshot(1, emptyList(), emptyMap(), emptyMap(), emptyMap()).with(Named("l1", "errands", "#f59e0b"))
        assertEquals("errands", Snapshot.parse(s.toJson().toString())?.labels?.get("l1")?.name)
    }

    @Test fun aRepeatSaysHow() {
        val fresh = snapshot(task("r", "due" to due("2026-12-20"), "recurrence" to "every 2 weeks"), task("once", "due" to due("2026-12-20")), task("old", "due" to due("2026-12-20"), "recurrence" to "x"))
        // Kept in the cache; one from before rules were kept still repeats.
        for (s in listOf(fresh, Snapshot.parse(fresh.toJson().toString())!!)) {
            assertEquals(listOf("every 2 weeks", null, null), listOf("r", "once", "old").map { s.task(it)!!.rule })
            assertEquals(listOf(true, false, true), listOf("r", "once", "old").map { s.task(it)!!.recurring })
        }
        assertEquals("Every 2nd Tuesday until Dec 31, 2026", Repeat.words("every 2nd tuesday until 2026-12-31"))
        assertEquals("Every 3 days after completion", Repeat.words("every 3 days after completion"))
        val friday = LocalDate.parse("2026-12-25")
        assertEquals(
            listOf(null, null, "on Friday", "on Friday", "on the 25th", "on Dec 25", null),
            (Repeat.CHOICES + "every monday").map { Repeat.on(it, friday) },
        )
        assertEquals("on the 1st", Repeat.on("every 6 months", LocalDate.parse("2027-01-01")))
        assertEquals("on the 12th", Repeat.on("every month", LocalDate.parse("2027-01-12")))
    }

    @Test fun projectsInEachOrder() {
        fun project(id: String, position: Double, parent: String? = null) =
            JSONObject().put("id", id).put("name", id).put("position", position).put("parent_id", parent ?: JSONObject.NULL)
        val sent = JSONArray().put(project("work", 1.0)).put(project("Home", 2.0)).put(project("garden", 2.0, "Home")).put(project("attic", 1.0, "Home"))
            .put(project("books", 0.5, "gone")).put(project("x", 1.0, "y")).put(project("y", 1.0, "x"))
        val fresh = snapshot(
            task("1", "project_id" to "garden", "created_at" to 10), task("2", "project_id" to "work", "created_at" to 30, "completed_at" to 40),
            task("3", "project_id" to "garden", "created_at" to 20), projects = sent,
        )
        // The cache keeps what the orders need.
        for (s in listOf(fresh, Snapshot.parse(fresh.toJson().toString())!!)) {
            val all = s.projects.values
            assertEquals(listOf("attic", "books", "garden", "Home", "work", "x", "y"), ProjectOrder.ALPHA.sort(all).map { it.id })
            assertEquals(listOf("books", "work", "Home", "attic", "garden", "x", "y"), ProjectOrder.SERVER.sort(all).map { it.id })
            assertEquals(listOf("work", "garden", "attic", "books", "Home", "x", "y"), ProjectOrder.RECENT.sort(all).map { it.id })
            assertEquals(listOf("Home", "work", "garden"), ProjectOrder.RECENT.sort(all, mapOf("Home" to 50L, "garden" to 5L)).map { it.id }.take(3))
        }
        assertEquals(ProjectOrder.ALPHA, ProjectOrder.of(null))
    }

    @Test fun todayHoldsDueTodayOrEarlierDeadlinesAndStartsThatHaveCome() {
        val s = snapshot(
            task("today", "due" to due("2026-12-20")),
            task("overdue", "due" to due("2026-12-18")),
            task("tomorrow", "due" to due("2026-12-21")),
            task("deadline", "deadline" to "2026-12-19"),
            task("deadline-ahead", "deadline" to "2026-12-25"),
            task("started", "start" to "2026-12-19"),
            task("starts-later-today", "start" to "2026-12-20", "start_time" to "18:00"),
            task("deferred", "start" to "2026-12-24"),
            task("someday", "start" to "someday"),
            task("someday-but-due", "start" to "someday", "due" to due("2026-12-20")),
            task("undated"),
            task("done", "due" to due("2026-12-20"), "completed_at" to 5L),
            task("deleted", "due" to due("2026-12-20"), "deleted_at" to 5L),
        )
        assertEquals(setOf("today", "overdue", "deadline", "started", "someday-but-due"), ids(s).toSet())
    }

    @Test fun orderIsDueDateThenTimeThenPriorityThenPosition() {
        val s = snapshot(
            task("c", "due" to due("2026-12-20")),
            task("b", "due" to due("2026-12-20", "19:00")),
            task("a", "due" to due("2026-12-20", "10:00")),
            task("p1", "due" to due("2026-12-20"), "priority" to 1),
            task("late", "due" to due("2026-12-01")),
            task("undated-deadline", "deadline" to "2026-12-01"),
            task("d", "due" to due("2026-12-20"), "position" to 0.5),
        )
        // What is overdue comes first, by a deadline too.
        assertEquals(listOf("late", "undated-deadline", "a", "b", "p1", "d", "c"), ids(s))
    }

    @Test fun overdueIsBeforeTodayOrATimeThatHasPassed() {
        val rows = snapshot(
            task("past", "due" to due("2026-12-19")),
            task("morning", "due" to due("2026-12-20", "10:00")),
            task("evening", "due" to due("2026-12-20", "19:00")),
            task("all-day", "due" to due("2026-12-20")),
        ).today(today, noon, zone, null).associateBy { it.id }
        assertTrue(rows.getValue("past").overdue)
        assertTrue(rows.getValue("morning").overdue)
        assertFalse(rows.getValue("evening").overdue)
        assertFalse(rows.getValue("all-day").overdue)
    }

    @Test fun aZonedTimeIsShownOnThisPhonesClock() {
        // 01:00 on the 21st in Zurich is 18:00 on the 20th in Chicago.
        val row = snapshot(task("z", "due" to due("2026-12-21", "01:00", "Europe/Zurich"))).today(today, noon, zone, null).single()
        assertEquals("2026-12-20", row.date)
        assertEquals("18:00", row.time)
        assertEquals("2026-12-21", row.occurrence)
    }

    @Test fun othersTasksArchivedProjectsAndTickedRowsStayOut() {
        val projects = JSONArray()
            .put(JSONObject().put("id", "live").put("name", "Home").put("color", "#ec4899"))
            .put(JSONObject().put("id", "old").put("name", "Old").put("archived", true))
        val s = snapshot(
            task("mine", "due" to due("2026-12-20"), "assignee_id" to "me", "project_id" to "live"),
            task("theirs", "due" to due("2026-12-20"), "assignee_id" to "bob"),
            task("archived", "due" to due("2026-12-20"), "project_id" to "old"),
            task("ticked", "due" to due("2026-12-20")),
            projects = projects,
        )
        assertEquals(listOf("mine"), ids(s, me = "me", hidden = setOf("ticked")))
        val row = s.today(today, noon, zone, "me").first { it.id == "mine" }
        assertEquals("Home", row.project?.name)
        assertNull(s.today(today, noon, zone, "me").first { it.id == "ticked" }.project)
    }

    @Test fun remindersCountOnlyLiveOnesAndTheCacheRoundTrips() {
        val reminders = JSONArray()
            .put(JSONObject().put("task_id", "r"))
            .put(JSONObject().put("task_id", "r").put("deleted_at", 3))
            .put(JSONObject().put("task_id", "r").put("dismissed_at", 3))
            .put(JSONObject().put("task_id", "elsewhere"))
        val s = snapshot(task("r", "due" to due("2026-12-20", "10:00"), "recurrence" to "every day"), reminders = reminders)
        val again = Snapshot.parse(s.toJson().toString())!!
        for (x in listOf(s, again)) {
            val row = x.today(today, noon, zone, null).single()
            assertEquals(1, row.reminders)
            assertTrue(row.recurring)
            assertEquals("10:00", row.time)
        }
    }

    @Test fun projectColoursSnapToTheNearestAccent() {
        assertEquals(R.color.red, Palette.nearest("#ef4444"))
        assertEquals(R.color.peach, Palette.nearest("#f97316"))
        assertEquals(R.color.green, Palette.nearest("#22c55e"))
        assertEquals(R.color.blue, Palette.nearest("#3b82f6"))
        assertEquals(R.color.violet, Palette.nearest("#8b5cf6"))
        assertEquals(R.color.pink, Palette.nearest("#f5bde6"))
        assertEquals(R.color.blue, Palette.nearest("#8aadf4"))
        assertEquals(R.color.muted, Palette.nearest("#64748b"))
        assertEquals(R.color.mauve, Palette.nearest(null))
        assertEquals(R.color.mauve, Palette.nearest("tomato"))
    }

    @Test
    fun quickAddReadsTheServersChips() {
        val line = "Sample tomorrow 3pm p1 #nope"
        val p = Parsed.from(line, JSONObject("""{"title":"Sample #nope","fields":{"due":{"date":"2026-12-21","time":"15:00"},"priority":1},
            "chips":[{"kind":"due","text":"x","start":7,"end":19},{"kind":"priority","text":"P1","start":20,"end":22},
                     {"kind":"unmatched","text":"#nope","start":23,"end":28},{"kind":"label","text":"bad","start":30,"end":40}]}"""))
        assertEquals("Sample #nope", p.title)
        assertEquals(listOf("due", "priority"), p.tokens.map { it.kind })
        assertEquals("tomorrow 3pm", line.substring(p.token("due")!!.start, p.token("due")!!.end))
        assertEquals(1, p.fields.getInt("priority"))
    }

    @Test
    fun quickAddChipWordsAndEdits() {
        val today = LocalDate.parse("2026-12-20")
        assertEquals("Tomorrow 15:00", QuickText.dueLabel(today.plusDays(1), LocalTime.of(15, 0), today, true))
        assertEquals("Today", QuickText.dueLabel(today, null, today, true))
        assertEquals("Wednesday 3:00 PM", QuickText.dueLabel(today.plusDays(3), LocalTime.of(15, 0), today, false))
        assertEquals("Jan 9 2027", QuickText.dueLabel(LocalDate.parse("2027-01-09"), null, today, true))
        assertEquals(R.color.red, QuickText.dueTone(today.minusDays(2), today))
        assertEquals(R.color.peach, QuickText.dueTone(today.plusDays(1), today))
        assertEquals("At time of task", QuickText.reminderLabel(JSONArray("""[{"kind":"relative","offset_minutes":0}]""")))
        assertEquals("30 min before", QuickText.reminderLabel(JSONArray("""[{"kind":"relative","offset_minutes":-30}]""")))
        assertEquals("2 hours before", QuickText.reminderLabel(JSONArray("""[{"kind":"relative","offset_minutes":-120}]""")))
        assertEquals(null, QuickText.reminderLabel(JSONArray()))

        fun apply(text: String, token: Token?, words: String?) = QuickText.edit(text, token, words).let { (a, b, w) -> text.replaceRange(a, b, w) }
        assertEquals("Sample today p1", apply("Sample tomorrow 3pm p1", Token("due", 7, 19), "today"))
        assertEquals("Sample p1", apply("Sample tomorrow 3pm p1", Token("due", 7, 19), null))
        assertEquals("Sample tomorrow ", apply("Sample", null, "tomorrow"))
        assertEquals("tomorrow ", apply("", null, "tomorrow"))
        assertEquals("sideproject", QuickText.norm("Side-Project "))
    }

    @Test
    fun quickAddShorthands() {
        assertEquals("Call mum tmr 3pm" to listOf(9), QuickText.shorthand("Call mum tom 3pm"))
        assertEquals("Tmr gym, tdy rest" to listOf(0, 9), QuickText.shorthand("Tom gym, tod rest").let { it.first.replaceFirst("tmr", "Tmr") to it.second })
        // Longer words, quoted words, projects and labels are left alone.
        assertEquals("tomato today atom \"tom\" #tom @tod" to emptyList<Int>(), QuickText.shorthand("tomato today atom \"tom\" #tom @tod"))
        // A swapped word the server kept in the title (a second date) reads as typed again.
        assertEquals("Ask tom", QuickText.unswap("Ask tmr", "Ask tom friday", listOf(4), listOf(Token("due", 8, 14))))
        assertEquals("Ask", QuickText.unswap("Ask", "Ask tom", listOf(4), listOf(Token("due", 4, 7))))
    }

    private fun rows(s: Snapshot, spec: ViewSpec) = s.rows(spec, today, noon, zone, null).map { it.id }

    @Test
    fun upcomingHoldsWhatIsAheadByDay() {
        val s = snapshot(
            task("today", "due" to due("2026-12-20")),
            task("later", "due" to due("2026-12-28")),
            task("tomorrow-late", "due" to due("2026-12-21", "18:00")),
            task("tomorrow", "due" to due("2026-12-21", "09:00")),
            task("deadline", "deadline" to "2026-12-22"),
            task("someday", "due" to due("2026-12-23"), "start" to "someday", "project_id" to "p"),
            task("waiting", "due" to due("2026-12-23"), "start" to "2026-12-22", "project_id" to "p"),
            task("unplaced", "start" to "2026-12-24"),
            projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")),
        )
        assertEquals(listOf("today", "tomorrow", "tomorrow-late", "deadline", "unplaced", "later"), rows(s, ViewSpec(ViewSpec.UPCOMING)))
        assertEquals(listOf("today"), rows(s, ViewSpec()))
    }

    @Test
    fun aHabitIsNeverLate() {
        val s = snapshot(
            task("part", "due" to due("2026-12-19"), "habit" to true), task("nine", "due" to due("2026-12-17", "09:00"), "habit" to true),
            task("chore", "due" to due("2026-12-19")), task("tomorrow", "due" to due("2026-12-21"), "habit" to true),
        )
        for (kind in listOf(ViewSpec.UPCOMING, ViewSpec.TODAY)) {
            val rows = s.rows(ViewSpec(kind), today, noon, zone, null).associateBy { it.id }
            assertEquals("overdue", rows.getValue("chore").group)
            for (id in listOf("part", "nine")) rows.getValue(id).let { assertEquals(listOf("2026-12-20", "2026-12-20", false), listOf(it.group, it.date, it.overdue)) }
        }
        // What a tick names is still the server's own date.
        assertEquals("2026-12-19", s.rows(ViewSpec(), today, noon, zone, null).first { it.id == "part" }.occurrence)
        assertEquals("2026-12-21", s.rows(ViewSpec(ViewSpec.UPCOMING), today, noon, zone, null).first { it.id == "tomorrow" }.group)
    }

    @Test
    fun upcomingStartsWithWhatIsOverdueAndToday() {
        val s = snapshot(
            task("ahead", "due" to due("2026-12-21")),
            task("today", "due" to due("2026-12-20")),
            task("passed", "due" to due("2026-12-20", "09:00")),
            task("late-deadline", "deadline" to "2026-12-18"),
            task("late", "due" to due("2026-12-19")),
            task("started", "start" to "2026-12-19", "due" to due("2026-12-22")),
            task("deadline-today", "due" to due("2026-12-23"), "deadline" to "2026-12-20"),
        )
        val all = s.rows(ViewSpec(ViewSpec.UPCOMING), today, noon, zone, null)
        assertEquals(
            listOf("late" to "overdue", "late-deadline" to "overdue", "passed" to "2026-12-20", "today" to "2026-12-20", "deadline-today" to "2026-12-20", "ahead" to "2026-12-21", "started" to "2026-12-22"),
            all.map { it.id to it.group },
        )
        // Today has headings too, while something is overdue.
        assertEquals(
            listOf("late" to "overdue", "late-deadline" to "overdue", "passed" to "2026-12-20", "today" to "2026-12-20", "started" to "2026-12-20", "deadline-today" to "2026-12-20"),
            s.rows(ViewSpec(), today, noon, zone, null).map { it.id to it.group },
        )
        val hidden = setOf("late", "late-deadline")
        assertTrue(s.rows(ViewSpec(), today, noon, zone, null, hidden).let { r -> r.size == 4 && r.all { it.group == null } })
        assertTrue(s.rows(ViewSpec(ViewSpec.INBOX), today, noon, zone, null).all { it.group == null })
    }

    @Test
    fun yapperLogLinesAreReadableAndOldOnesGo() {
        val lines = listOf("2026-12-01", "2026-12-10", "2026-12-19", "2026-12-20").map { YapLog.line("${it}T10:00:00.000", "hears", "words" to "say \"hi\"\nnow", "none" to null, "list" to listOf("a", "b")) }
        val o = JSONObject(lines[0])
        assertEquals("2026-12-01T10:00:00.000", o.getString("at"))
        assertEquals("say \"hi\"\nnow", o.getString("words"))
        assertEquals("b", o.getJSONArray("list").getString(1))
        assertTrue(!o.has("none") && lines.none { '\n' in it })
        assertEquals(lines.drop(1), YapLog.trimmed(lines, "2026-12-06T10:00:00.000", false))
        assertEquals(lines.drop(2), YapLog.trimmed(lines, "2026-11-01T00:00:00.000", true))
        assertEquals(emptyList<String>(), YapLog.trimmed(lines, "2027-01-01T00:00:00.000", false))
    }

    private fun habit(id: String, vararg days: Pair<String, String>, task: JSONObject? = null, more: JSONObject.() -> Unit = {}) = Habit.fromServer(
        JSONObject().put("habit", JSONObject().put("id", id).put("untrusted_text", JSONObject().put("title", id).put("unit", "glasses")).put("current_date", "2026-12-20").put("streak", 4).apply(more))
            .put("days", JSONArray(days.map { (d, s) -> JSONObject().put("date", d).put("state", s) })), task, null,
    )!!

    @Test
    fun aHabitsTinyVersionAndNotesAreKept() {
        val day = today.toString()
        val o = JSONObject().put("habit", JSONObject().put("id", "r").put("untrusted_text", JSONObject().put("title", "r").put("tiny", "One page")).put("current_date", day))
            .put("days", JSONArray().put(JSONObject().put("date", "2026-12-19").put("state", "tiny").put("untrusted_text", JSONObject().put("note", "Late"))).put(JSONObject().put("date", day).put("state", "pending")))
        val h = Habit.fromServer(o, JSONObject().put("habit_ask_note", true), null)!!
        assertEquals(Triple("One page", true, mapOf("2026-12-19" to "Late")), Triple(h.tiny, h.askNote, h.notes))
        assertEquals(h, Habit.parse(h.toJson()))
        // Nothing to note of a day that was not checked in.
        assertEquals(null, h.noted(day, day, "Well"))
        val tiny = h.with(HabitTap("r", day, "tiny", null, 0, 0))
        assertTrue(tiny.logged(day) && tiny.streak == 1)
        val note = tiny.noted(day, day, "Well")!!
        assertEquals("tiny" to "Well", note.state to note.note)
        assertTrue(!tiny.already(note) && tiny.with(note).already(note))
        assertEquals("Well", tiny.with(note).notes[day])
        // Done after all keeps the note; taken back, it goes with the day.
        assertEquals("Well", tiny.with(note).with(HabitTap("r", day, "done", null, 0, 0)).notes[day])
        assertEquals(null, tiny.with(note).with(HabitTap("r", day, "clear", null, 0, 0)).notes[day])
    }

    @Test
    fun aNoteOnACountedHabitKeepsItsAmount() {
        val day = today.toString()
        val water = habit("water", day to "pending") { put("amount", 2.0) }
        val one = water.with(water.tap(day, 0, 0)!!)
        assertTrue(!one.logged(day) && one.noted(day, day, "x") == null)
        val two = one.with(one.tap(day, 0, 0)!!)
        val note = two.noted(day, day, "Easy")!!
        assertEquals(2.0 to "Easy", note.amount to note.note)
        assertTrue(!two.clears(note) && two.clears(two.add(day, -1.0)))
        assertEquals(null, two.with(note).with(two.add(day, -1.0)).notes[day])
        // Checked off as a task, without an amount: the note must not set it to none.
        val task = habit("water", day to "done") { put("amount", 2.0) }.noted(day, day, "x")!!
        assertEquals("done" to null, task.state to task.amount)
    }

    @Test
    fun aTapLogsAHabitAndTakesItBack() {
        val day = today.toString()
        val read = habit("read", "2026-12-19" to "done", day to "pending", "2026-12-21" to "upcoming")
        val done = read.with(read.tap(day, 0, 0)!!)
        assertEquals("done" to 5, done.state(day, day) to done.streak)
        val back = done.tap(day, 0, 0)!!
        assertEquals("clear", back.state)
        assertTrue(read.already(back) && !read.already(read.tap(day, 0, 0)!!))
        assertEquals("pending" to 4, done.with(back).let { it.state(day, day) to it.streak })
        // Done on the server, which moved it on: taken back, it stands on today again.
        val moved = done.copy(current = "2026-12-21")
        assertEquals("pending", moved.with(back).state(day, day))
        assertEquals(day, moved.with(back).current)

        // Counted: each tap adds its step, past the goal too; the pane takes one back.
        var water = habit("water", day to "pending") { put("amount", 2).put("step", 1) }
        val seen = (1..3).map { water = water.with(water.tap(day, 0, 0)!!); Triple(water.state(day, day), water.amount(day), water.streak) }
        assertEquals(listOf(Triple("partial", 1.0, 5), Triple("done", 2.0, 5), Triple("done", 3.0, 5)), seen)
        assertEquals(listOf(2.0, 0.0), listOf(-1.0, -9.0).map { water.add(day, it).amount })

        // Or, where the widget is set so, one more at the goal clears the day, and the next starts over.
        water = habit("water", day to "pending") { put("amount", 2).put("step", 1) }
        val round = (1..4).map { water = water.with(water.tap(day, 0, 0, true)!!); Triple(water.state(day, day), water.amount(day), water.streak) }
        assertEquals(listOf(Triple("partial", 1.0, 5), Triple("done", 2.0, 5), Triple("pending", 0.0, 4), Triple("partial", 1.0, 5)), round)
        val over = water.with(water.add(day, 4.0))
        assertEquals(0.0, over.tap(day, 0, 0, true)!!.amount)
        // Checked off as a task, without an amount: cleared as well, and that is something to send.
        val task = water.copy(days = mapOf(day to ("done" to 0.0)))
        assertTrue(task.tap(day, 0, 0, true)!!.let { it.amount == 0.0 && !task.already(it) })

        val bare = water.copy(days = mapOf("2026-12-19" to ("done" to 0.0)))
        assertFalse(bare.already(bare.toggle("2026-12-19", day)!!))
        assertEquals("missed", bare.with(bare.toggle("2026-12-19", day)!!, day).state("2026-12-19", day))

        // A day that was forgotten is done, or that is taken back; the streak is for the server to say.
        val gap = habit("read", "2026-12-18" to "missed", "2026-12-19" to "missed", day to "pending")
        val filled = gap.with(gap.toggle("2026-12-19", day)!!, day)
        assertEquals(listOf("done", "pending", 4, day), listOf(filled.state("2026-12-19", day), filled.state(day, day), filled.streak, filled.current))
        assertEquals("missed", filled.with(filled.toggle("2026-12-19", day)!!, day).state("2026-12-19", day))
        assertEquals(2.0, water.copy(days = water.days + ("2026-12-19" to ("missed" to 0.0))).toggle("2026-12-19", day)!!.amount)
        assertEquals(listOf(null, null), listOf("2026-12-17", "2026-12-21").map { gap.toggle(it, day) })

        // To keep from: a tap logs a slip, another clears it.
        val sugar = habit("sugar", day to "done") { put("mode", "avoid") }
        val slip = sugar.with(sugar.tap(day, 0, 0)!!)
        assertEquals("slipped" to 0, slip.state(day, day) to slip.streak)
        assertEquals("done", slip.with(slip.tap(day, 0, 0)!!).state(day, day))

        // It counts from tomorrow only: today can be logged there and back all the same, but not one that starts later.
        val early = habit("early") { put("mode", "avoid").put("current_date", today.plusDays(1).toString()) }
        assertEquals("done", early.state(day, day))
        val slipped = early.with(early.tap(day, 0, 0)!!)
        assertEquals("slipped", slipped.state(day, day))
        assertEquals("done", slipped.with(slipped.tap(day, 0, 0)!!).state(day, day))
        assertNull(early.state(today.minusDays(1).toString(), day))
        assertNull(habit("later") { put("mode", "avoid").put("current_date", today.plusDays(3).toString()) }.tap(day, 0, 0))

        // So many times a week: the count goes up, not the streak of weeks.
        val gym = habit("gym", day to "rest") { put("target", 3).put("period", "week").put("kept", 1) }
        assertEquals(2 to 4, gym.with(gym.tap(day, 0, 0)!!).let { it.kept to it.streak })
        assertTrue(gym.already(HabitTap("gym", day, "clear", null, 0, 0)))
    }

    @Test
    fun issuesAreKeptAndListedUnderTheirRepositories() {
        fun origin(id: String, url: String? = "https://example.org/$id", kind: String = "issue") = JSONObject().put("kind", kind).put("provider", "github").put("id", id).put("url", url ?: JSONObject.NULL)
        val fresh = snapshot(
            task("a", "project_id" to "p", "origin" to origin("me/zoo#9")), task("b", "project_id" to "p", "origin" to origin("me/zoo#12")),
            task("c", "project_id" to "p", "origin" to origin("me/app#3", "javascript:alert(1)")), task("d", "project_id" to "p", "origin" to origin("ENG-7", null)),
            task("page", "project_id" to "p", "origin" to origin("x", kind = "url")), task("closed", "project_id" to "p", "origin" to origin("me/zoo#1"), "completed_at" to 5),
        )
        for (s in listOf(fresh, Snapshot.parse(fresh.toJson().toString())!!)) {
            // Without a date they are in no list of tasks.
            assertEquals(emptyList<String>(), rows(s, ViewSpec()) + rows(s, ViewSpec(ViewSpec.UPCOMING)) + rows(s, ViewSpec(ViewSpec.INBOX)))
            val lines = IssueWidget.Line.of(s.tasks.map { IssueWidget.Row(it.id, it.title, it.issue!!, it.projectId) })
            assertEquals(listOf("app", "#3", "ENG", "ENG-7", "zoo", "#12", "#9"), lines.map { if (it is IssueWidget.Line.Repo) it.name else (it as IssueWidget.Line.One).row.issue.number })
            assertEquals(listOf("https://example.org/me/zoo#9", null), listOf("a", "c").map { s.task(it)!!.issue!!.url })
        }
        assertEquals(listOf("me/app", "you/app", "zoo"), Issue.names(listOf("me/app", "you/app", "me/zoo")).values.toList())
    }

    @Test
    fun issuesAreFilteredSortedAndCut() {
        val day = 86_400_000L
        val now = 100 * day
        fun row(ref: String, priority: Int = 4, created: Long = now, vararg labels: String) = IssueWidget.Row(ref, ref, Issue(ref, null, "github"), "p", false, priority, labels.toList(), created)
        val rows = listOf(row("me/app#1", 4, now - 40 * day, "bug"), row("me/app#2", 1, now - 8 * day, "bug", "later"), row("me/app#3", 2, now), row("me/app#4", 4, 0, "idea"), row("Me/Zoo#5"))
        fun taken(f: IssueFilter, known: Set<String> = setOf("bug", "later", "idea")) = rows.filter { f.takes(it, known, now) }.map { it.issue.number }
        assertEquals(listOf("#1", "#2", "#3", "#4", "#5"), taken(IssueFilter()))
        assertEquals(listOf("#1", "#2", "#4"), taken(IssueFilter(only = setOf("bug", "idea"))))
        assertEquals(listOf("#1"), taken(IssueFilter(only = setOf("bug"), not = setOf("later"))))
        // A label deleted since does not empty the widget.
        assertEquals(5, taken(IssueFilter(only = setOf("gone"))).size)
        // One whose day is not known stays.
        assertEquals(listOf("#3", "#4", "#5"), taken(IssueFilter(days = 7)))
        assertEquals(listOf("#2", "#3", "#4", "#5"), taken(IssueFilter(days = 30)))

        fun lines(f: IssueFilter, folded: Set<String> = emptySet(), opened: Set<String> = emptySet()) = IssueWidget.Line.of(rows, f, folded, opened).map {
            when (it) {
                is IssueWidget.Line.Repo -> it.name + if (it.folded) " ${it.count}" else ""
                is IssueWidget.Line.One -> it.row.issue.number
                is IssueWidget.Line.More -> "+${it.count}"
            }
        }
        assertEquals(listOf("app", "#4", "#3", "#2", "#1", "Zoo", "#5"), lines(IssueFilter()))
        assertEquals(listOf("app", "#1", "#2", "#3", "+1", "Zoo", "#5"), lines(IssueFilter(max = 3, sort = IssueFilter.Sort.OLDEST)))
        assertEquals(listOf("app", "#2", "#3", "#4", "+1", "Zoo", "#5"), lines(IssueFilter(max = 3, sort = IssueFilter.Sort.PRIORITY)))
        assertEquals(listOf("app", "#4", "#3", "#2", "#1", "+0", "Zoo 1"), lines(IssueFilter(max = 3), setOf("me/zoo"), setOf("me/app")))
        val kept = snapshot(task("a", "project_id" to "p", "created_at" to 5, "origin" to JSONObject().put("kind", "issue").put("id", "me/app#1")))
        assertEquals(5L, Snapshot.parse(kept.toJson().toString())!!.task("a")!!.created)
    }

    @Test
    fun connectedRepositoriesCanBePickedWithoutIssues() {
        fun connection(provider: String, enabled: Boolean, vararg names: String) = JSONObject().put("provider", provider).put("enabled", enabled).put("filter", JSONObject().put("scope", "all").put("repositories", JSONArray(names.toList())))
        val found = IssueRepos.parse(JSONArray(listOf(connection("github", true, "Me/Zoo", "me/app", "me/zoo"), connection("trello", true, "5f1c"), connection("gitlab", false, "me/off"), JSONObject().put("provider", "github").put("enabled", true))))
        assertEquals(listOf("me/zoo", "me/app"), found.map { it.id })
        // One with issues is the same however it was typed.
        assertEquals(listOf("app", "other", "zoo"), IssueRepos.named(listOf("me/zoo", "you/other").map { IssueRepos.Repo(IssueRepos.id(it), it, "github") } + found).map { it.second })
    }

    @Test
    fun aCountGoesWhereTheHeaderHasRoom() {
        // A short title and three buttons, then four, then a long title, then no room.
        assertEquals(Pen.Place.MIDDLE, place(410, 90, 146, 60, 8))
        assertEquals(Pen.Place.SIDE, place(410, 90, 194, 60, 8))
        assertEquals(Pen.Place.SIDE, place(410, 180, 146, 60, 8))
        assertEquals(Pen.Place.NONE, place(250, 90, 146, 60, 8))
    }

    @Test
    fun aSmallHabitsWidgetShowsWhatIsStillToDo() {
        val day = today.toString()
        fun one(id: String, state: String, avoid: Boolean = false) = Habit(id, id, avoid = avoid, current = day, days = mapOf(day to (state to 0.0)))
        val habits = listOf(one("a", DayState.DONE), one("no", DayState.DONE, avoid = true), one("b", DayState.PENDING), one("c", DayState.PENDING))
        assertEquals("b", HabitWidget.next(habits, day, emptySet())?.id)
        // Done a moment ago: it stays, to be taken back.
        assertEquals("a", HabitWidget.next(habits, day, setOf("a"))?.id)
        assertNull(HabitWidget.next(habits.take(2), day, setOf("no")))
        assertEquals(listOf("a", "no", "b", "c"), HabitWidget.row(habits, day, emptySet(), 240, 70).map { it.id })
        assertEquals(listOf("b", "c", "a", "no"), HabitWidget.row(habits, day, emptySet(), 180, 70).map { it.id })
        // Under each other, there is room for all four.
        assertEquals(listOf("a", "no", "b", "c"), HabitWidget.row(habits, day, emptySet(), 90, 250).map { it.id })
        assertEquals(listOf(4, 3, 1, 1), listOf(473, 180, 90, 40).map { HabitWidget.columns(4, it) })
        assertEquals(listOf("WIDE", "NARROW", "ROW", "ROW", "TINY", "ROW", "WIDE"), listOf(473 to 158, 173 to 126, 173 to 70, 473 to 70, 80 to 90, 100 to 200, 473 to 0).map { (w, h) -> HabitWidget.shape(w, h).name })
    }

    @Test
    fun habitsStandUnderTheirTimeOfDay() {
        val habits = listOf(Habit("a", "Stretch", part = DayPart.MORNING), Habit("b", "Read", part = DayPart.EVENING), Habit("c", "Walk"))
        fun said(all: List<Habit>, split: Boolean) = HabitWidget.lines(all, split).map { if (it is HabitLine.One) it.habit.id else (it as HabitLine.Part).part }
        assertEquals(listOf("morning", "a", "evening", "b", "any", "c"), said(habits, true))
        assertEquals(listOf("a", "b", "c"), said(habits, false))
        // None is for any time of day: nothing to split.
        assertEquals(listOf("c"), said(habits.drop(2), true))
    }

    @Test
    fun habitDotsAreTheLastDaysOrThisWeek() {
        val wednesday = java.time.LocalDate.of(2026, 7, 29)
        fun ends(today: java.time.LocalDate, start: java.time.DayOfWeek?) = HabitWidget.dates(today, start).let { Triple(it.first().toString(), it.last().toString(), it.size) }
        assertEquals(Triple("2026-07-23", "2026-07-29", 7), ends(wednesday, null))
        assertEquals(Triple("2026-07-27", "2026-08-02", 7), ends(wednesday, java.time.DayOfWeek.MONDAY))
        assertEquals(Triple("2026-07-26", "2026-08-01", 7), ends(wednesday, java.time.DayOfWeek.SUNDAY))
        // On its first day the week is that day and six to come.
        assertEquals(Triple("2026-07-29", "2026-08-04", 7), ends(wednesday, java.time.DayOfWeek.WEDNESDAY))
    }

    @Test
    fun onlyNewIssuesAreToldOf() {
        fun rows(vararg refs: String) = refs.map { IssueWidget.Row(it, it, Issue(it, null, "github"), "p") }
        fun told(seen: List<String>?, vararg refs: String) = IssueNews.plan(seen, rows(*refs)).let { (news, after) -> news.map { it.id } to after }
        // The first look tells of nothing.
        val (none, first) = told(null, "me/zoo#1", "me/zoo#2")
        assertEquals(emptyList<String>(), none)
        val (one, second) = told(first, "me/zoo#1", "me/zoo#2", "me/zoo#3")
        assertEquals(listOf("me/zoo#3"), one)
        assertEquals(emptyList<String>(), told(second, "me/zoo#1", "me/zoo#3").first)
        // Closed meanwhile and open again.
        assertEquals(emptyList<String>(), told(told(second).second, "me/zoo#2").first)
        // A repository that was just connected comes with all it has; the first issue of an empty one is news.
        assertEquals(emptyList<String>(), told(second, "me/app#1", "me/app#2").first)
        assertEquals(listOf("me/app#1", "me/zoo#4"), told(second, "me/zoo#4", "me/app#1").first)
        assertEquals(listOf("me/app#3"), told(told(second, "me/app#1", "me/app#2").second, "me/app#1", "me/app#2", "me/app#3").first)
    }

    @Test
    fun aHabitsDaysTurnOverWithoutTheServer() {
        val h = habit("read", "2026-12-20" to "pending", "2026-12-21" to "upcoming", "2026-12-22" to "upcoming")
        assertEquals(listOf("missed", "pending", "upcoming"), listOf("2026-12-20", "2026-12-21", "2026-12-22").map { h.state(it, "2026-12-21") })
        // Done ahead of today, or none of its days: nothing to log.
        assertEquals(null, h.copy(current = "2026-12-22").tap("2026-12-21", 0, 0))
        assertEquals(null, h.tap("2026-12-25", 0, 0))
        assertEquals(h, Habit.parse(h.toJson()))
        assertEquals("#123456", habit("x", task = JSONObject().put("habit_color", "#123456")).color)
        // As the web app picks them.
        assertEquals(listOf("#ec4899", "#06b6d4"), listOf("a", "3f2b8c1e-9d47-4a6b-8e21-5c7d9f0a1b2c").map(Habit::hue))
        assertEquals(listOf("b", "c", "a"), Habit.sorted(listOf(h.copy(title = "a"), h.copy(title = "c", part = "evening"), h.copy(title = "b", part = "morning"))).map { it.title })
    }

    @Test
    fun todayIsSplitByTimeOfDay() {
        val now = "due" to due("2026-12-20")
        val s = snapshot(
            task("evening-flag", now, "evening" to true),
            task("at-nine", "due" to due("2026-12-20", "09:00")),
            task("at-noon", "due" to due("2026-12-20", "12:00")),
            task("at-six", "due" to due("2026-12-20", "18:00")),
            task("no-part", now),
            task("part-over-time", "due" to due("2026-12-20", "20:00"), "day_part" to "morning"),
            task("late", "due" to due("2026-12-19", "08:00"), "day_part" to "morning"),
            task("sub-dated", now, "parent_id" to "at-noon"),
            task("sub-step", "parent_id" to "at-noon"),
            task("sub-later", "due" to due("2026-12-20", "19:00"), "parent_id" to "at-noon"),
        )
        fun lines(s: Snapshot, spec: ViewSpec, hidden: Set<String> = emptySet()) = Line.of(s.rows(spec, today, noon, zone, null, hidden), today)
            .map { l -> when (l) { is Line.Task -> "-".repeat(l.row.depth + 1) + l.row.id; is Line.Heading -> l.group; is Line.Part -> l.part; Line.Clear -> "clear" } }
        val split = listOf(
            "morning", "-at-nine", "-part-over-time", "afternoon", "-at-noon", "--sub-dated", "--sub-step",
            "evening", "-at-six", "-sub-later", "-evening-flag", "any", "-no-part",
        )
        assertEquals(listOf("overdue", "-late", "2026-12-20") + split, lines(s, ViewSpec(parts = true)))
        // Without anything overdue there is no heading for the day, only the parts.
        assertEquals(split, lines(s, ViewSpec(parts = true), setOf("late")))
        // Nothing with a time: one list, as it was.
        assertEquals(listOf("-a", "-b"), lines(snapshot(task("a", now), task("b", now)), ViewSpec(parts = true)))
        // Kept in the cache, and off unless asked for, in Today alone.
        assertEquals(split, lines(Snapshot.parse(s.toJson().toString())!!, ViewSpec(parts = true), setOf("late")))
        for (spec in listOf(ViewSpec(), ViewSpec(ViewSpec.UPCOMING, parts = true))) assertTrue(lines(s, spec).none { it == "morning" || it == "evening" })
        assertEquals(ViewSpec(parts = true), ViewSpec.parse(ViewSpec(parts = true).toJson().toString()))
    }

    @Test
    fun listsSayWhenTodayIsClear() {
        fun lines(kind: String, vararg due: String) = snapshot(*due.map { task(it, "due" to due(it)) }.toTypedArray())
            .let { Line.of(it.rows(ViewSpec(kind), today, noon, zone, null), today) }
            .map { l -> when (l) { is Line.Task -> "- " + l.row.id; is Line.Heading -> l.group; is Line.Part -> l.part; Line.Clear -> "clear" } }
        assertEquals(listOf("2026-12-20", "clear", "2026-12-21", "- 2026-12-21"), lines(ViewSpec.UPCOMING, "2026-12-21"))
        assertEquals(listOf("overdue", "- 2026-12-19", "2026-12-20", "clear", "2026-12-21", "- 2026-12-21"), lines(ViewSpec.UPCOMING, "2026-12-19", "2026-12-21"))
        assertEquals(listOf("overdue", "- 2026-12-19", "2026-12-20", "clear"), lines(ViewSpec.UPCOMING, "2026-12-19"))
        assertEquals(listOf("2026-12-20", "- 2026-12-20"), lines(ViewSpec.UPCOMING, "2026-12-20"))
        assertEquals(emptyList<String>(), lines(ViewSpec.UPCOMING))
        assertEquals(listOf("overdue", "- 2026-12-19", "2026-12-20", "clear"), lines(ViewSpec().kind, "2026-12-19"))
        assertEquals(listOf("overdue", "- 2026-12-19", "2026-12-20", "- 2026-12-20"), lines(ViewSpec().kind, "2026-12-19", "2026-12-20"))
        assertEquals(emptyList<String>(), lines(ViewSpec().kind))
        assertEquals(emptyList<String>(), lines(ViewSpec.INBOX))
        assertEquals(listOf("- 2026-12-20"), lines(ViewSpec().kind, "2026-12-20"))
    }

    @Test
    fun subTasksStandUnderTheirParent() {
        val s = snapshot(
            task("milk", "parent_id" to "shop", "position" to 1.0),
            task("oat", "parent_id" to "milk", "position" to 1.0),
            task("call", "position" to 2.0),
            task("shop", "position" to 3.0),
            task("eggs", "parent_id" to "shop", "position" to 4.0),
            task("x", "parent_id" to "y", "position" to 5.0),
            task("y", "parent_id" to "x", "position" to 6.0),
            task("trip", "due" to due("2026-12-21"), "project_id" to "p"),
            task("pack", "due" to due("2026-12-21"), "parent_id" to "trip", "priority" to 1, "project_id" to "p"),
            task("fly", "due" to due("2026-12-22"), "parent_id" to "trip", "project_id" to "p"),
            projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")),
        )
        fun shape(kind: String, hidden: Set<String> = emptySet()) = s.rows(ViewSpec(kind), today, noon, zone, null, hidden).map { it.id to it.depth }
        assertEquals(listOf("call" to 0, "shop" to 0, "milk" to 1, "oat" to 2, "eggs" to 1, "x" to 0, "y" to 1), shape(ViewSpec.INBOX))
        // Without its parent in the list, a sub-task is a row like any other.
        assertEquals(listOf("milk" to 0, "oat" to 1, "call" to 0, "eggs" to 0), shape(ViewSpec.INBOX, setOf("shop", "x", "y")))
        // Due another day than its parent, it stays under its own day.
        assertEquals(listOf("trip" to 0, "pack" to 1, "fly" to 0), shape(ViewSpec.UPCOMING))
        assertTrue(s.rows(ViewSpec(ViewSpec.UPCOMING), today, noon, zone, null)[1].sameProject)
    }

    @Test
    fun aSubTaskShownForItsParentIsNotCounted() {
        val s = snapshot(
            task("trip", "due" to due("2026-12-18")), task("step", "parent_id" to "trip"),
            task("own", "parent_id" to "trip", "due" to due("2026-12-18")), task("milk", "due" to due("2026-12-18")),
        )
        val rows = s.rows(ViewSpec(), LocalDate.parse("2026-12-18"), noon, zone, null)
        assertEquals(4, rows.size)
        assertEquals(3, rows.open())
        assertEquals(2, rows.map { if (it.id == "milk") it.copy(done = true) else it }.open())
    }

    @Test
    fun tasksWithoutATimeCanComeFirst() {
        fun at(date: String, time: String) = JSONObject().put("date", date).put("time", time)
        val s = snapshot(
            task("ten", "due" to at("2026-12-18", "10:00")), task("nine", "due" to at("2026-12-18", "09:00")),
            task("plain", "due" to due("2026-12-18"), "position" to 2.0), task("urgent", "due" to due("2026-12-18"), "priority" to 1),
            task("late", "due" to due("2026-12-10")), task("late-timed", "due" to at("2026-12-09", "08:00")),
            task("next", "due" to due("2026-12-19")), task("next-timed", "due" to at("2026-12-19", "08:00")),
        )
        fun ids(spec: ViewSpec) = s.rows(spec, LocalDate.parse("2026-12-18"), LocalTime.of(7, 0), zone, null).map { it.id }
        assertEquals(listOf("late-timed", "late", "nine", "ten", "urgent", "plain"), ids(ViewSpec()))
        val first = ViewSpec(untimedFirst = true)
        // What is overdue stays on top, the oldest day first.
        assertEquals(listOf("late-timed", "late", "urgent", "plain", "nine", "ten"), ids(first))
        assertEquals(listOf("late-timed", "late", "urgent", "plain", "nine", "ten", "next", "next-timed"), ids(first.copy(kind = ViewSpec.UPCOMING)))
        assertEquals(first, ViewSpec.parse(first.toJson().toString()))
    }

    @Test
    fun inboxHoldsTheUnplacedAndFollowsParents() {
        val s = snapshot(
            task("b", "position" to 2.0),
            task("a", "position" to 1.0),
            task("dated", "due" to due("2026-12-20")),
            task("placed", "project_id" to "p"),
            task("child-of-placed", "parent_id" to "placed"),
            task("done-parent", "project_id" to "p", "completed_at" to 5),
            task("child-of-done", "parent_id" to "done-parent"),
            task("child-of-a", "parent_id" to "a", "position" to 3.0),
            task("deadline-only", "deadline" to "2026-12-30", "position" to 4.0),
            task("week", "sector" to "2026-W52"),
            task("someday", "start" to "someday"),
            projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")),
        )
        assertEquals(listOf("a", "child-of-a", "b", "deadline-only"), rows(s, ViewSpec(ViewSpec.INBOX)))
        // The cache keeps the answer, and a ticked project does not empty the Inbox.
        val again = Snapshot.parse(s.toJson().toString())!!
        assertEquals(listOf("a", "child-of-a", "b", "deadline-only"), rows(again, ViewSpec(ViewSpec.INBOX, projects = setOf("p"))))
        assertEquals("a", again.task("a")?.id)
    }

    @Test
    fun theInboxCanKeepDatedTasksAndShowWhatIsLacking() {
        val tag = JSONArray().put("l1")
        val s = snapshot(
            task("plain", "position" to 1.0),
            task("tagged", "position" to 2.0, "labels" to tag),
            task("dated", "position" to 3.0, "due" to due("2026-12-20")),
            task("both", "position" to 4.0, "due" to due("2026-12-20"), "labels" to tag),
            // Goes where its parent goes, whatever it has or lacks itself.
            task("step", "position" to 5.0, "parent_id" to "both"),
            task("someday", "position" to 6.0, "start" to "someday"),
            task("placed", "project_id" to "p"),
            task("child-of-placed", "parent_id" to "placed"),
            task("habit", "due" to due("2026-12-20"), "habit" to true),
            projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")),
        )
        fun inbox(spec: ViewSpec, dated: Boolean = true) = Snapshot.parse(s.toJson().toString())!!.rows(spec, today, noon, zone, null, dated = dated)
        val all = ViewSpec(ViewSpec.INBOX)
        assertEquals(listOf("plain", "tagged", "dated", "both", "step", "someday"), inbox(all).map { it.id })
        assertEquals("2026-12-20", inbox(all)[2].date)
        assertEquals(listOf("plain", "tagged"), inbox(all, dated = false).map { it.id })
        val noLabel = all.copy(labels = setOf(ViewSpec.NO_LABEL))
        assertEquals(listOf("plain", "dated", "someday"), inbox(noLabel).map { it.id })
        assertEquals(listOf("plain", "tagged", "someday"), inbox(all.copy(noDate = true)).map { it.id })
        assertEquals(listOf("plain", "someday"), inbox(noLabel.copy(noDate = true)).map { it.id })
        // A label and none at once; and a view is stored whole.
        assertEquals(6, inbox(all.copy(labels = setOf(ViewSpec.NO_LABEL, "l1"))).size)
        assertEquals(noLabel.copy(noDate = true), ViewSpec.parse(noLabel.copy(noDate = true).toJson().toString()))
        // Hidden dates go without a word in the title, as hidden habits do.
        assertFalse(all.copy(noDate = true).filtered)
        assertTrue(noLabel.filtered)
    }

    @Test
    fun aViewIsNarrowedToTickedProjectsAndLabels() {
        val s = snapshot(
            task("home", "due" to due("2026-12-20"), "project_id" to "h", "labels" to JSONArray().put("l1")),
            task("work", "due" to due("2026-12-20"), "project_id" to "w", "labels" to JSONArray().put("l2")),
            task("none", "due" to due("2026-12-20")),
            projects = JSONArray().put(JSONObject().put("id", "h").put("name", "Home")).put(JSONObject().put("id", "w").put("name", "Work")),
        )
        assertEquals(setOf("home", "work", "none"), rows(s, ViewSpec()).toSet())
        assertEquals(listOf("home"), rows(s, ViewSpec(projects = setOf("h"))))
        assertEquals(setOf("home", "none"), rows(s, ViewSpec(projects = setOf("h", ViewSpec.NO_PROJECT))).toSet())
        assertEquals(listOf("work"), rows(s, ViewSpec(labels = setOf("l2"))))
        assertEquals(emptyList<String>(), rows(s, ViewSpec(projects = setOf("h"), labels = setOf("l2"))))

        val spec = ViewSpec(ViewSpec.UPCOMING, setOf("h", ViewSpec.NO_PROJECT), setOf("l1"))
        assertEquals(spec, ViewSpec.parse(spec.toJson().toString()))
        assertEquals(ViewSpec(), ViewSpec.parse("nonsense"))

        // A ticked task takes its open sub-tasks along, at every level; a repeating one leaves them for its next date.
        val tree = snapshot(
            task("shop", "due" to due("2026-12-20")),
            task("milk", "parent_id" to "shop"),
            task("oat", "parent_id" to "milk"),
            task("eggs", "parent_id" to "shop", "completed_at" to 1L),
            task("bread", "parent_id" to "shop", "due" to due("2026-12-21")),
            task("other"),
            task("weekly", "due" to due("2026-12-20"), "recurrence" to "every week"),
            task("step", "parent_id" to "weekly"),
        )
        assertEquals(setOf("milk", "oat", "bread"), tree.doneWith("shop").toSet())
        assertEquals(listOf("oat"), tree.doneWith("milk"))
        assertEquals(emptyList<String>(), tree.doneWith("weekly"))
        assertEquals(emptyList<String>(), tree.doneWith("other"))

        // A day of a habit that was ticked and taken back stands apart from it, and is a habit all the same.
        val apart = snapshot(
            task("read", "due" to due("2026-12-21"), "recurrence" to "every day", "habit" to true),
            task("read-today", "due" to due("2026-12-20"), "series_id" to "read"),
            task("bins", "due" to due("2026-12-21"), "recurrence" to "every day"),
            task("bins-today", "due" to due("2026-12-20"), "series_id" to "bins"),
        )
        assertEquals(mapOf("read-today" to true, "bins-today" to false), apart.rows(ViewSpec(), today, noon, zone, null).associate { it.id to it.habit })
        assertEquals(listOf("bins-today"), rows(apart, ViewSpec(hideHabits = true)))

        // Habits are left out where a widget hides them, also from the cache; the choice is kept.
        val h = snapshot(task("run", "due" to due("2026-12-20"), "recurrence" to "every day", "habit" to true), task("bins", "due" to due("2026-12-20"), "recurrence" to "every day"))
        val hiding = ViewSpec(hideHabits = true)
        assertEquals(setOf("run", "bins"), rows(h, ViewSpec()).toSet())
        assertEquals(mapOf("run" to true, "bins" to false), h.rows(ViewSpec(), today, noon, zone, null).associate { it.id to it.habit })
        assertEquals(listOf("bins"), rows(h, hiding))
        assertEquals(listOf("bins"), rows(Snapshot.parse(h.toJson().toString())!!, hiding))
        assertEquals(hiding, ViewSpec.parse(hiding.toJson().toString()))

        // One to keep from has nothing to tick: no list shows it, nor a day of it, also from the cache.
        val kept = snapshot(
            task("sugar", "due" to due("2026-12-20"), "recurrence" to "every day", "habit" to true, "habit_mode" to "avoid"),
            task("sugar-day", "due" to due("2026-12-20"), "series_id" to "sugar"),
            task("run", "due" to due("2026-12-20"), "recurrence" to "every day", "habit" to true, "habit_mode" to ""),
        )
        for (s in listOf(kept, Snapshot.parse(kept.toJson().toString())!!)) for (kind in listOf(ViewSpec.TODAY, ViewSpec.UPCOMING)) assertEquals(listOf("run"), rows(s, ViewSpec(kind)))
        assertEquals(ViewSpec(), ViewSpec.parse(null))
        assertTrue(spec.filtered)
        assertFalse(ViewSpec(ViewSpec.INBOX, projects = setOf("h")).filtered)
        assertEquals("/inbox", ViewSpec(ViewSpec.INBOX).path)
    }

    @Test
    fun quickAddJoinsNeighbouringStretchesOfOneKind() {
        // The parser on the phone reports a date and its time apart.
        val line = "Sample tomorrow 3pm p1 then 5pm"
        val p = Parsed.from(line, JSONObject("""{"title":"Sample then","fields":{},
            "chips":[{"kind":"priority","start":20,"end":22},{"kind":"due","start":16,"end":19},{"kind":"due","start":7,"end":15},{"kind":"due","start":28,"end":31}]}"""))
        assertEquals(listOf("due" to "tomorrow 3pm", "priority" to "p1", "due" to "5pm"), p.tokens.map { it.kind to line.substring(it.start, it.end) })
        assertEquals(2, p.tokens("due").size)
        val q = QuickText.parsed("Ask tom friday", QuickText.Sent("Ask tmr friday", listOf(4), emptyList()), JSONObject("""{"title":"Ask tmr","fields":{},"chips":[{"kind":"due","start":8,"end":14}]}"""))
        assertEquals("Ask tom", q.title)
    }

    @Test
    fun aTaskWaitingToBeSentShowsWhereItWillBe() {
        var typed = 10L
        fun add(key: String, fields: String?) =
            Add(key, "line $key", "", "2026-12-20", "12:00", fields?.let { "title $key" }, fields?.let { JSONObject(it) }, typed++)
        val s = snapshot(task("there", "due" to due("2026-12-20")), projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")))
            .with(listOf(
                add("plain", "{}"),
                add("tomorrow", """{"due":{"date":"2026-12-21","time":"15:00"},"priority":1,"project_id":"p","labels":[{"id":"l1","name":"a"},{"name":"new"}]}"""),
                add("today", """{"due":{"date":"2026-12-20"}}"""),
                add("unread", null),
                add("deadline", """{"deadline":"2026-12-30"}"""),
            ).map { it.task() })
        val today = s.rows(ViewSpec(), today, noon, zone, null)
        assertEquals(listOf("there", "add:today"), today.map { it.id })
        assertEquals(listOf(false, true), today.map { it.waiting })
        val upcoming = s.rows(ViewSpec(ViewSpec.UPCOMING), today = this.today, now = noon, zone = zone, me = null)
        assertEquals(listOf("there", "add:today", "add:tomorrow", "add:deadline"), upcoming.map { it.id })
        assertEquals("title tomorrow", upcoming[2].title)
        assertEquals(1, upcoming[2].priority)
        assertEquals("P", upcoming[2].project?.name)
        // No date named: no due date, so it waits in the Inbox. Unread by the phone: its line is the title. In the order typed.
        val inbox = s.rows(ViewSpec(ViewSpec.INBOX), this.today, noon, zone, null)
        assertEquals(listOf("add:plain", "add:unread", "add:deadline"), inbox.map { it.id })
        assertEquals("line unread", inbox[1].title)
        assertNull(add("plain", "{}").task().due)
        assertEquals(listOf("add:tomorrow"), rows(s, ViewSpec(ViewSpec.UPCOMING, projects = setOf("p"))))

        val kept = Add.parse(add("tomorrow", """{"due":{"date":"2026-12-21"}}""").toJson())!!
        assertEquals("2026-12-21", kept.task().due?.date)
        assertEquals("title tomorrow", kept.title)
        assertNull(Add.parse(add("unread", null).toJson())!!.fields)
        assertEquals("line plain", add("plain", """{"project_id":"gone"}""").plain().task().title)
        assertNull(add("plain", """{"project_id":"gone"}""").plain().task().projectId)
    }

    @Test
    fun subTasksAndChangesMadeInThePane() {
        val s = snapshot(
            task("parent", "due" to due("2026-12-20"), "project_id" to "p"),
            task("kid-b", "parent_id" to "parent", "project_id" to "p", "position" to 2.0),
            task("kid-a", "parent_id" to "parent", "project_id" to "p", "position" to 1.0, "priority" to 1),
            task("kid-done", "parent_id" to "parent", "project_id" to "p", "completed_at" to 5),
            task("other", "due" to due("2026-12-20")),
            projects = JSONArray().put(JSONObject().put("id", "p").put("name", "P")),
        )
        // Sub-tasks without a date stand under their parent, uncounted; its pane has them, and the cache keeps them.
        assertEquals(listOf("other", "parent", "kid-a", "kid-b"), rows(s, ViewSpec()))
        assertEquals(listOf(false, false, true, true), s.rows(ViewSpec(), today, noon, zone, null).map { it.along })
        assertEquals(listOf(0, 0, 1, 1), s.rows(ViewSpec(), today, noon, zone, null).map { it.depth })
        assertEquals("kid-a", Snapshot.parse(s.toJson().toString())!!.task("kid-a")?.title)
        assertEquals(listOf("kid-a", "kid-b"), s.children("parent").map { it.id })
        assertEquals(listOf("kid-b"), s.children("parent", setOf("kid-a")).map { it.id })
        val again = Snapshot.parse(s.toJson().toString())!!
        assertEquals(listOf(Sub("kid-a", "parent", "kid-a", 1), Sub("kid-b", "parent", "kid-b", 4)), again.children("parent"))

        // A change shows before the server confirms it; a deleted task takes its sub-tasks along.
        val moved = again.replace(again.task("parent")!!.copy(title = "renamed", due = Due("2026-12-25", null, null), priority = 2))
        assertEquals(listOf("other"), rows(moved, ViewSpec()))
        moved.rows(ViewSpec(ViewSpec.UPCOMING), today, noon, zone, null).let { r ->
            assertEquals(listOf("kid-a", "kid-b", "other", "renamed"), r.map { it.title }.sorted())
            assertEquals(listOf("renamed", "kid-a", "kid-b"), r.takeLast(3).map { it.title })
            assertEquals(setOf("2026-12-25"), r.takeLast(3).map { it.group }.toSet())
        }
        assertEquals(2, moved.children("parent").size)
        val gone = moved.without("parent")
        assertNull(gone.task("parent"))
        assertTrue(gone.children("parent").isEmpty())

        // A sub-task typed offline: under its parent, in its project, and without a date.
        val sub = Add("k", "buy screws", "", "2026-12-20", "12:00", "buy screws", JSONObject(), 1, "parent", "p")
        assertEquals("parent", sub.task().parentId)
        assertEquals("p", sub.task().projectId)
        assertNull(sub.task().due)
        assertFalse(sub.task().inbox)
        assertEquals("parent", Add.parse(sub.toJson())!!.plain().parent)
    }

    @Test
    fun timesTypedWithoutAColon() {
        fun sent(line: String) = QuickText.sent(line, 2026).text
        assertEquals("call mom 21:30", sent("call mom 2130"))
        assertEquals("call mom 9:30pm", sent("call mom 930pm"))
        assertEquals("gym tmr 09:30, then 11:30 AM and 12:05 pm.", sent("gym tom 0930, then 1130 AM and 1205 pm."))
        assertEquals("fri 18:00", sent("fri 1800"))
        // A lone a or p on an hour is am or pm.
        assertEquals("call mom 9pm", sent("call mom 9p"))
        assertEquals("gym 9am, lunch 12:30pm then 9:30PM and 11:05am.", sent("gym 9a, lunch 1230p then 9:30P and 1105a."))
        for (line in listOf("gate 13a", "row 0p", "9:75p", "1375p", "9pa", "a9p", "\"9p\"", "#9a", "9 p")) assertEquals(line, sent(line))
        val half = QuickText.sent("nap 930p or 9a", 2026)
        assertEquals("nap 9:30pm or 9am", half.text)
        assertEquals("nap 930p", QuickText.parsed("nap 930p or 9a", half, JSONObject("""{"title":"nap 9:30pm","fields":{},"chips":[{"kind":"due","start":14,"end":17}]}""")).title)
        assertEquals("nap or 9a", QuickText.parsed("nap 930p or 9a", half, JSONObject("""{"title":"nap or 9am","fields":{},"chips":[{"kind":"due","start":4,"end":10}]}""")).title)

        // Not times: no such hour or minute, three bare digits, part of a word, quoted, a project, a year.
        for (line in listOf("buy 500 nails", "flight 2460", "room 2475 at 1330pm", "a2130 2130b 21300", "\"2130\" #2130 @0930", "taxes 2026", "plan 2027", "trip dec 25 2030", "trip 25th december, 2031", "9pm 21:30 9:30pm")) {
            assertEquals(line, sent(line))
        }
        // A past year is no date to come, so after a date it is a time; and so is a year far off standing alone.
        assertEquals("dinner dec 25 20:15", sent("dinner dec 25 2015"))
        assertEquals("call 20:30", sent("call 2030"))

        // What the parser says about the line it was sent is told of the line as typed.
        val line = "call mom tom 2130 p1 and 0930"
        val s = QuickText.sent(line, 2026)
        assertEquals("call mom tmr 21:30 p1 and 09:30", s.text)
        assertEquals(listOf(15, 27), s.colons)
        val p = QuickText.parsed(line, s, JSONObject("""{"title":"call mom and 09:30","fields":{},
            "chips":[{"kind":"due","start":9,"end":12},{"kind":"due","start":13,"end":18},{"kind":"priority","start":19,"end":21}]}"""))
        assertEquals(listOf("due" to "tom 2130", "priority" to "p1"), p.tokens.map { it.kind to line.substring(it.start, it.end) })
        assertEquals("call mom and 0930", p.title)
    }

    @Test
    fun aDescriptionInPlainWords() {
        assertEquals("", Notes.plain(" \n "))
        assertEquals("Call 2 * 3 * 4 snake_case_name", Notes.plain("Call 2 * 3 * 4 snake_case_name"))
        assertEquals(
            "Plan\n\nSee the site and code\n• one\n  • two\n☐ open\n☑ done\nquoted",
            Notes.plain("## Plan\r\n\r\n\r\n\r\nSee [the site](https://example.com/a) and `code`\n- one\n  * two\n- [ ] open\n- [x] done\n> quoted\n\n---\n"),
        )
        assertEquals("Plan", Notes.firstLine("Plan\n\nmore"))
        assertEquals("", Notes.firstLine(""))
        assertEquals("Due now · Home" to null, Notes.under("Due now", "Home", ""))
        assertEquals("Home · Plan" to "Home\nPlan\n\nmore", Notes.under(null, "Home", "Plan\n\nmore"))
        assertEquals("Tomorrow · Home · Plan" to "Tomorrow · Home\nPlan", Notes.under("Tomorrow", "Home", "Plan"))
        assertEquals(null to null, Notes.under(null, null, ""))
    }

    @Test
    fun remindersToShowAndTheNextToWakeFor() {
        val hour = 3_600_000L
        val now = 1_000 * hour
        fun reminder(id: String, task: String, at: Long?, vararg more: Pair<String, Any>) =
            JSONObject().put("id", id).put("task_id", task).put("fire_at", at ?: JSONObject.NULL).apply { more.forEach { put(it.first, it.second) } }
        val s = Snapshot.fromServer(
            now,
            JSONArray().put(task("a", "due" to due("2026-12-20"), "description" to "Bring **the** form\n\nand a pen")).put(task("undated")).put(task("done", "completed_at" to 5)),
            JSONArray(), JSONArray(),
            JSONArray()
                .put(reminder("r-late", "a", now - hour))
                .put(reminder("r-soon", "a", now + hour))
                .put(reminder("r-later", "undated", now + 2 * hour))
                .put(reminder("r-old", "a", now - 80 * hour))
                .put(reminder("r-done", "done", now + hour))
                .put(reminder("r-dismissed", "a", now + hour, "dismissed_at" to now + hour))
                .put(reminder("r-deleted", "a", now + hour, "deleted_at" to 9))
                .put(reminder("r-untimed", "a", null)),
        )
        // Live reminders of open tasks, dated or not, soonest first; the cache keeps them.
        assertEquals(listOf("r-late", "r-soon", "r-later"), s.alarms.map { it.id })
        assertEquals("undated", s.alarms.last().title)
        // With the description, for the notification.
        assertEquals("Bring the form\n\nand a pen", s.alarms.first().notes)
        assertEquals("", s.alarms.last().notes)
        val again = Snapshot.parse(s.toJson().toString())!!
        assertEquals(s.alarms, again.alarms)
        assertEquals("renamed", again.replace(again.task("a")!!.copy(title = "renamed")).alarms.first().title)
        assertEquals(listOf("r-later"), again.without("a").alarms.map { it.id })

        // One an hour late is still shown; the next alarm is for the soonest ahead.
        val grace = 12 * hour
        val p = ReminderPlan.plan(s.alarms, emptySet(), emptySet(), 0, now, grace)
        assertEquals(listOf("r-late"), p.show.map { it.id })
        assertEquals(now + hour, p.next)
        assertEquals(3, p.live.size)
        // Not twice, not from before notifications were turned on, not past the grace, not for a task ticked here.
        val shown = setOf(ReminderPlan.key(s.alarms[0]))
        assertTrue(ReminderPlan.plan(s.alarms, emptySet(), shown, 0, now, grace).show.isEmpty())
        assertTrue(ReminderPlan.plan(s.alarms, emptySet(), emptySet(), now - 60_000, now, grace).show.isEmpty())
        assertTrue(ReminderPlan.plan(s.alarms, emptySet(), emptySet(), 0, now + 13 * hour, grace).show.none { it.id == "r-late" })
        val ticked = ReminderPlan.plan(s.alarms, setOf("a"), emptySet(), 0, now, grace)
        assertTrue(ticked.show.isEmpty())
        assertEquals(now + 2 * hour, ticked.next)
        assertEquals(setOf(ReminderPlan.key(s.alarms[2])), ticked.live)
        // A reminder that moved fires again at its new time.
        val moved = s.alarms.map { if (it.id == "r-late") it.copy(fireAt = now + 30 * 60_000) else it }
        assertEquals(now + 30 * 60_000, ReminderPlan.plan(moved, emptySet(), shown, 0, now, grace).next)
        assertEquals(setOf("x@" + (now - hour)), ReminderPlan.pruned(setOf("x@" + (now - hour), "y@" + (now - 100 * hour)), now))

        // A dismissal from before the firing time was of an earlier firing.
        val earlier = Snapshot.fromServer(now, JSONArray().put(task("a", "due" to due("2026-12-20"))), JSONArray(), JSONArray(), JSONArray().put(reminder("r", "a", now + hour, "dismissed_at" to now - hour)))
        assertEquals(listOf("r"), earlier.alarms.map { it.id })

        // Set for a time already gone: not a reminder. Set before it: one, however late.
        val set = Snapshot.fromServer(
            now, JSONArray().put(task("a", "due" to due("2026-12-20"))), JSONArray(), JSONArray(),
            JSONArray().put(reminder("r-past", "a", now - hour / 2, "created_at" to now)).put(reminder("r-missed", "a", now - hour / 2, "created_at" to now - hour)),
        )
        assertEquals(listOf("r-missed"), set.alarms.map { it.id })
        // Moved to a time gone before the last refresh: as good as shown. Known then, or passed since: still shown.
        val known = setOf(ReminderPlan.key(s.alarms[0]))
        assertTrue(ReminderPlan.past(s.alarms, known, now - 60_000).isEmpty())
        assertEquals(known, ReminderPlan.past(s.alarms, setOf("r-late@" + (now + hour)), now - 60_000))
        assertTrue(ReminderPlan.past(s.alarms, emptySet(), now - 2 * hour).isEmpty())
        assertTrue(ReminderPlan.past(s.alarms, emptySet(), 0).isEmpty())

        // Snoozed here: fires again later, until the reminder moves or goes, or the later time is long past.
        val late = s.alarms[0]
        val z = ReminderPlan.Snoozed(late.copy(fireAt = now + 10 * 60_000), late.fireAt)
        assertEquals(1, ReminderPlan.standing(listOf(z), s.alarms, now, grace).size)
        assertTrue(ReminderPlan.standing(listOf(z), moved, now, grace).isEmpty())
        assertTrue(ReminderPlan.standing(listOf(z), s.alarms.drop(1), now, grace).isEmpty())
        assertTrue(ReminderPlan.standing(listOf(z), s.alarms, now + 13 * hour, grace).isEmpty())
        assertEquals(now + 10 * 60_000, ReminderPlan.plan(s.alarms + z.alarm, emptySet(), shown, 0, now, grace).next)

        // A due date given to a task asks for the account's default reminder; other changes do not.
        assertEquals("/tasks/a%2Fb?default_reminder=true", Edits.path("a/b", JSONObject().put("due", JSONObject().put("date", "2026-12-25"))))
        assertEquals("/tasks/a", Edits.path("a", JSONObject().put("due", JSONObject.NULL)))
        assertEquals("/tasks/a", Edits.path("a", JSONObject().put("priority", 1)))
    }

    @Test
    fun openTodoThemesBecomeThisAppsColours() {
        // The themes OpenTodo ships, as its own code derived them (parser/themes.mjs).
        val shipped = Skin.list(JSONObject(java.io.File("src/main/assets/themes.json").readText()).getJSONArray("themes").toString(), "builtin:")
        assertEquals(16, shipped.size)
        assertEquals(listOf("builtin:opentodo-dark", "builtin:opentodo-light"), shipped.take(2).map { it.key })
        assertEquals(7, shipped.count { !it.dark })
        for (s in shipped) {
            val c = Skins.colors(s.tokens)
            // Every colour this app has takes one of the theme's.
            assertEquals(s.name, Skins.TOKENS.keys, c.keys)
            assertEquals(s.name, 3, Skins.swatch(s.tokens)!!.dots.size)
        }
        val mocha = shipped.first { it.key == "builtin:catppuccin-mocha" }
        assertEquals("Catppuccin Mocha", mocha.name)
        assertTrue(mocha.dark)
        val c = Skins.colors(mocha.tokens)
        assertEquals(0xff1e1e2e.toInt(), c["base"])
        assertEquals(0xff181825.toInt(), c["mantle"])
        assertEquals(0xff313244.toInt(), c["surface0"])
        assertEquals(0xffcdd6f4.toInt(), c["text"])
        assertEquals(0xffcba6f7.toInt(), c["mauve"])
        assertEquals(0xff181825.toInt(), c["on_accent"])
        // Kept and read back as chosen; a theme edited in OpenTodo takes its new colours, one that is gone stays.
        assertEquals(mocha, Skin.parse(mocha.toJson().toString()))
        val edited = mocha.copy(tokens = mocha.tokens + ("surface" to "#000000"))
        assertEquals(edited, Skin.parse(ThemeStore.refreshed(mocha.toJson().toString(), listOf(edited))))
        assertEquals(mocha, Skin.parse(ThemeStore.refreshed(mocha.toJson().toString(), emptyList())))
        assertEquals("", ThemeStore.refreshed("", listOf(edited)))
        // The theme chosen in OpenTodo, by its key and side.
        assertEquals(mocha, Skin.parse(ThemeStore.pick(shipped, "builtin:catppuccin-mocha", true)))
        assertEquals("", ThemeStore.pick(shipped, "builtin:catppuccin-mocha", false))
        assertEquals("", ThemeStore.pick(shipped, "user:gone", true))
        assertEquals(null, Skins.rgb("oklch(1 0 0)"))
        assertEquals(null, Skin.parse("{}"))

        // Chosen as families: a light and a dark variant, as OpenTodo pairs them; Nord and Dracula are dark only.
        val families = Families.of(shipped)
        assertEquals(listOf("OpenTodo", "Catppuccin", "Dracula", "Gruvbox", "Nord", "One", "Ros\u00e9 Pine", "Solarized", "Tokyo Night"), families.map { it.name })
        assertEquals(listOf("Dracula", "Nord"), families.filter { it.light == null }.map { it.name })
        assertEquals("Dark only", families.first { it.name == "Nord" }.detail)
        val cat = families.first { it.name == "Catppuccin" }
        assertEquals("builtin:catppuccin-latte" to "builtin:catppuccin-mocha", cat.light!!.key to cat.dark!!.key)
        assertEquals("Light and dark", cat.detail)
        assertTrue(cat.isChosen("builtin:catppuccin-latte", "builtin:catppuccin-mocha"))
        assertEquals(mocha.key, cat.side(true)!!.key)
        assertEquals("builtin:nord", families.first { it.name == "Nord" }.side(false)!!.key)
        // The account's own are paired by name: the same but for the word that says the side.
        fun mine(id: String, name: String, kind: String) = mocha.copy(key = "user:$id", name = name, kind = kind, family = null)
        val own = Families.of(listOf(mine("a", "Forest (light)", "light"), mine("b", "Forest Dark", "dark"), mine("c", "Sand", "light"), mine("d", "Ink Night", "dark"), mine("e", "Ink Dark", "dark"), mine("f", "Ink Light", "light")))
        assertEquals(listOf("Forest", "Sand", "Ink Night", "Ink Dark", "Ink Light"), own.map { it.name })
        assertEquals("user:a" to "user:b", own[0].light!!.key to own[0].dark!!.key)
        assertEquals("Light only", own[1].detail)
        assertEquals("user", own[0].source)
        // The server's and the account's are never paired with each other.
        assertEquals(2, Families.of(listOf(mine("a", "Forest Light", "light"), mine("b", "Forest Dark", "dark").copy(key = "instance:b"))).size)
    }

    @Test
    fun theColourTableAndroidLaysOverTheApps() {
        val names = mapOf(3 to "base", 7 to "text", 9 to "mauve")
        val table = Arsc.table("io.github.titandrive.otterdo", 0x7f, 5, names, mapOf(3 to 0xff112233.toInt(), 7 to 0xff445566.toInt()), mapOf(9 to 0xffaabbcc.toInt()))
        val b = java.nio.ByteBuffer.wrap(table).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun kind(at: Int) = b.getShort(at).toInt() and 0xffff
        fun head(at: Int) = b.getShort(at + 2).toInt() and 0xffff
        fun size(at: Int) = b.getInt(at + 4)
        // The table: one package, after an empty pool of strings.
        assertEquals(0x0002, kind(0))
        assertEquals(table.size, size(0))
        assertEquals(1, b.getInt(8))
        assertEquals(0x0001, kind(12))
        val pkg = 12 + size(12)
        assertEquals(0x0200, kind(pkg))
        assertEquals(288, head(pkg))
        assertEquals(table.size, pkg + size(pkg))
        assertEquals(0x7f, b.getInt(pkg + 8))
        assertEquals("io.github.titandrive.otterdo", (0 until 128).map { b.getChar(pkg + 12 + 2 * it) }.joinToString("").trimEnd('\u0000'))
        // Its chunks, in order: type names, entry names, the type's spec, then light and dark values.
        val chunks = ArrayList<Int>()
        var at = pkg + 288
        while (at < table.size) {
            chunks.add(at)
            at += size(at)
        }
        assertEquals(table.size, at)
        assertEquals(listOf(0x0001, 0x0001, 0x0202, 0x0201, 0x0201), chunks.map { kind(it) })
        assertEquals(pkg + b.getInt(pkg + 268), chunks[0])
        assertEquals(pkg + b.getInt(pkg + 276), chunks[1])
        assertEquals(5, b.getInt(chunks[0] + 8))
        assertEquals(3, b.getInt(chunks[1] + 8))
        assertEquals(10, b.getInt(chunks[2] + 12))
        for ((chunk, dark, values) in listOf(Triple(chunks[3], false, mapOf(3 to 0xff112233.toInt(), 7 to 0xff445566.toInt())), Triple(chunks[4], true, mapOf(9 to 0xffaabbcc.toInt())))) {
            assertEquals(5, b.get(chunk + 8).toInt())
            assertEquals(10, b.getInt(chunk + 12))
            val start = b.getInt(chunk + 16)
            assertEquals(84 + 40, start)
            assertEquals(64, b.getInt(chunk + 20))
            assertEquals(if (dark) 0x20 else 0, b.get(chunk + 20 + 29).toInt())
            assertEquals(if (dark) 8 else 0, b.getShort(chunk + 20 + 24).toInt())
            for (i in 0 until 10) {
                val offset = b.getInt(chunk + 84 + 4 * i)
                if (i !in values) {
                    assertEquals(-1, offset)
                    continue
                }
                val e = chunk + start + offset
                assertEquals(8, b.getShort(e).toInt())
                assertEquals(0x1c, b.get(e + 8 + 3).toInt())
                assertEquals(values[i], b.getInt(e + 12))
            }
            assertEquals(size(chunk), start + 16 * values.size)
        }
        // One side only: one set of values.
        val light = Arsc.table("p", 0x7f, 2, names, mapOf(3 to 1), null)
        assertTrue(light.size < table.size)
    }

    @Test
    fun theTaskPanesButtonsKeepTheirOrder() {
        val all = TaskButtons.ALL.keys.toList()
        assertEquals(all, TaskButtons.order(""))
        // Kept order first, unknown and repeated names dropped, the rest behind.
        assertEquals(listOf("move", "labels") + (all - setOf("move", "labels")), TaskButtons.order("move,gone,labels,move"))
        val days = TaskButtons.DAYS
        assertEquals(setOf("deadline") + days, TaskButtons.hidden("deadline,gone", ""))
        // An order kept before there were any for a day leaves them hidden; once it has them it is as chosen.
        assertEquals(days, TaskButtons.hidden("", "move,labels"))
        assertEquals(setOf("weekend"), TaskButtons.hidden("weekend", all.joinToString(",")))
    }

    @Test
    fun theButtonsForADayMeanTheSameAsTheDatePane() {
        fun on(today: String) = TaskButtons.DAYS.map { TaskButtons.day(it, LocalDate.parse(today), 1, 6).toString().drop(5) }
        // Tomorrow, weekend, next week, next weekend.
        assertEquals(listOf("01-02", "01-02", "01-04", "01-09"), on("2027-01-01"))
        assertEquals(listOf("01-05", "01-09", "01-11", "01-16"), on("2027-01-04"))
        // On the Saturday itself the weekend to come is the next one.
        assertEquals(listOf("01-03", "01-09", "01-04", "01-09"), on("2027-01-02"))
    }

    @Test
    fun aTaskGoesToTheDefaultLocationUnlessItsLineNamesOne() {
        val there = setOf("p", "q")
        assertNull(AddTo.project(AddTo.INBOX, "p", there))
        assertEquals("q", AddTo.project("q", "p", there))
        assertEquals("p", AddTo.project(AddTo.LAST, "p", there))
        assertNull(AddTo.project(AddTo.LAST, "", there))
        assertNull(AddTo.project("gone", "p", there))
        assertNull(AddTo.project(AddTo.SMART, "p", there))

        fun add(fields: String) = Add("k", "buy screws", "", "2026-12-20", "12:00", "buy screws", JSONObject(fields), 1, null, "p")
        assertEquals("p", add("{}").task().projectId)
        assertFalse(add("{}").task().inbox)
        assertEquals("q", add("""{"project_id":"q"}""").task().projectId)
        assertNull(add("""{"sector":"s"}""").task().projectId)
        // Kept for later it still goes there; refused by the server, it goes to the Inbox.
        assertEquals("p", Add.parse(add("{}").toJson())!!.task().projectId)
        assertNull(add("{}").plain().task().projectId)
    }

    @Test
    fun wordsTypedIntoATitleChangeTheTask() {
        val labels = listOf(Named("l1", "home", null))
        fun task(due: Due?) = Task("t", "call bob", null, null, 4, due, null, null, null, listOf("l0"), false, null, 0.0)
        fun read(line: String, fields: String, vararg words: Pair<String, String>) =
            Parsed(line, "", JSONObject(fields), words.map { (kind, w) -> line.indexOf(w).let { Token(kind, it, it + w.length) } })
        fun change(t: Task, p: Parsed) = TitleEdit.change(t, p.line, p, labels, zone)

        // A time alone: on the day the task has, else on the day the parser says.
        val time = read("call bob 1727", """{"due":{"date":"2026-12-20","time":"17:27"}}""", "due" to "1727")
        val dated = change(task(Due("2026-12-25", null, null)), time)
        assertEquals("""{"date":"2026-12-25","time":"17:27"}""", dated.patch.getJSONObject("due").toString())
        assertFalse(dated.patch.has("title"))
        assertEquals("17:27", dated.local(task(null)).due?.time)
        assertEquals("2026-12-20", change(task(null), time).patch.getJSONObject("due").getString("date"))
        for (w in listOf("at 5pm", "9p", "9:30a", "noon")) {
            val p = read("call bob $w", """{"due":{"date":"2026-12-20","time":"09:00"}}""", "due" to w)
            assertEquals(w, "2026-12-25", change(task(Due("2026-12-25", "08:00", null)), p).patch.getJSONObject("due").getString("date"))
        }

        // A day alone keeps the time; the rest goes where it belongs, and what a title cannot set stays in it.
        val all = change(
            task(Due("2026-12-20", "08:00", null)),
            read("call ann friday p1 @home @new remind me", """{"due":{"date":"2026-12-25"},"priority":1,"labels":[{"id":"l1","name":"home"},{"name":"new"}]}""",
                "due" to "friday", "priority" to "p1", "label" to "@home", "label" to "@new", "reminder" to "remind me"),
        )
        assertEquals("call ann @new remind me", all.patch.getString("title"))
        assertEquals("""{"date":"2026-12-25","time":"08:00"}""", all.patch.getJSONObject("due").toString())
        assertEquals(1, all.patch.getInt("priority"))
        assertEquals("""["l0","l1"]""", all.patch.getJSONArray("labels").toString())

        // Nothing but a date is a name; nothing read is a plain rename.
        assertEquals("friday", change(task(null), read("friday", """{"due":{"date":"2026-12-25"}}""", "due" to "friday")).patch.getString("title"))
        assertEquals("""{"title":"call ann"}""", TitleEdit.change(task(null), "call ann ", null, labels, zone).patch.toString())

        // Words that are only words: masked in place for the parser, back in the title it answers with.
        val line = "Ask tom about May friday"
        val plain = listOf(14..16, 4..6)
        val masked = QuickText.mask(line, plain)
        assertEquals(line.length, masked.length)
        assertFalse(masked.contains("tom") || masked.contains("May"))
        val p = QuickText.unmask(Parsed(masked, masked.removeSuffix(" friday"), JSONObject(), listOf(Token("due", 18, 24))), line, plain)
        assertEquals("Ask tom about May", p.title)
        assertEquals(line, p.line)
    }

    @Test
    fun aTickIsHeldForAMoment() {
        val p = Pending("a", null, false, 1_000, 6_000)
        assertTrue(p.held(1_000) && p.held(5_999))
        assertFalse(p.held(6_000))
        // The clock set back: sent rather than held for as long as that is.
        assertFalse(p.held(500))
        // One from a reminder, or from before ticks were held.
        assertFalse(Pending("a", null, false, 1_000).held(1_000))
    }

    @Test
    fun whatIsSaidBecomesQuickAddLines() {
        val today = LocalDate.of(2026, 12, 22)
        fun said(json: String) = Claude.said(JSONObject(json), today, listOf("Home Lab", "R&D / Misc"), listOf("errand"))
        assertEquals(
            "Call Bob tomorrow 17:00 remind me 30 min before #HomeLab @errand p2",
            said("""{"title":" Call  Bob","notes":"","date":"2026-12-23","time":"17:00","repeat":"","deadline":"","remind_minutes_before":30,"priority":2,"project":"home lab","labels":["Errand","nope"]}""")!!.line,
        )
        assertEquals("Water plants every monday 09:00", said("""{"title":"Water plants","date":"","time":"09:00","repeat":"every Monday","remind_minutes_before":-1,"priority":4,"project":"","labels":[]}""")!!.line)
        assertEquals("Taxes 5 Jan 2027 deadline 31 Dec #RDMisc", said("""{"title":"Taxes","date":"2027-01-05","deadline":"2026-12-31","project":"R&D / Misc"}""")!!.line)
        val shop = said("""{"title":"Go to the store","date":"2026-12-23","subtasks":["Milk"," Eggs ",""]}""")!!
        assertEquals("Go to the store tomorrow", shop.line)
        assertEquals(listOf("Milk", "Eggs"), shop.subs)
        assertEquals("Call mom 17:00", said("""{"when":"at five","title":"Call mom","date":"","time":"17:00"}""")!!.line)
        // The day said but no date given for it, or left in the title: it is never lost.
        assertEquals("Go to the store tomorrow", said("""{"when":"tomorrow","title":"Go to the store","date":""}""")!!.line)
        val left = said("""{"when":"tomorrow","title":"Go to the store tomorrow","date":"2026-12-23"}""")!!
        assertEquals("Go to the store", left.title)
        assertEquals("Go to the store tomorrow", left.line)
        assertEquals("Tomorrow", said("""{"when":"tomorrow","title":"Tomorrow"}""")!!.title)
        assertEquals(listOf("tomorrow"), shop.tiles().map { shop.line.substring(it.start, it.end) })
        assertEquals("The list is empty.\n\nSaid now:\nwords", Claude.about(emptyList(), "", "words"))
        val told = Claude.about(listOf(shop), "go to the store", "make that friday")
        assertTrue(told.contains("\n1: {") && told.contains("\"Milk\"") && told.contains("on the list:\ngo to the store\n") && told.endsWith("Said now:\nmake that friday"))

        // Changes to the list: only what they name.
        fun change(list: List<Said>, json: String) = Claude.apply(list, org.json.JSONArray(json), today, listOf("Home Lab"), emptyList())
        var list = change(emptyList(), """[{"task":0,"title":"Go to the store","add_subtasks":["Milk","Eggs"]},{"task":0,"title":"Call mom","when":"friday","date":"2026-12-25"}]""")
        list = change(list, """[{"task":1,"when":"tomorrow","date":"2026-12-23"}]""")
        assertEquals(listOf("Go to the store tomorrow", "Call mom 25 Dec"), list.map { it.line })
        assertEquals(listOf("Milk", "Eggs"), list[0].subs)
        list = change(list, """[{"task":1,"add_subtasks":["Bagels","milk"],"remove_subtasks":["eggs"]},{"task":2,"time":"10:00"}]""")
        assertEquals(listOf("Milk", "Bagels"), list[0].subs)
        assertEquals("Call mom 25 Dec 10:00", list[1].line)
        // Moved to a day nothing was made of: the old one does not stand.
        assertEquals("Call mom next week", change(list, """[{"task":2,"when":"next week"}]""")[1].line)
        // A sub-task that gets a time of its own becomes a task, and the one it was under keeps its time.
        val gas = change(emptyList(), """[{"task":0,"title":"Go to the store","time":"09:00","add_subtasks":["Buy gas"]}]""")
        val apart = change(gas, """[{"task":1,"remove_subtasks":["Buy gas"]},{"task":0,"title":"Buy gas","when":"at 11am","time":"11:00"}]""")
        assertEquals(listOf("Go to the store 09:00", "Buy gas 11:00"), apart.map { it.line })
        assertTrue(apart.all { it.subs.isEmpty() })
        // A day said ahead goes on for the tasks after it, a time does not; one said after its task is that task's alone.
        fun days(heard: String, json: String) = Claude.apply(emptyList(), org.json.JSONArray(json), today, emptyList(), emptyList(), heard).map { it.line }
        assertEquals(
            listOf("Get gas 1 Jan 2027 09:00", "Return the books 1 Jan 2027", "Get a haircut 1 Jan 2027 16:00", "Water the garden 29 Dec", "Wash the dog 29 Dec"),
            days(
                "next friday get gas at 9 return the books and get a haircut at 4 and on tuesday water the garden and wash the dog",
                """[{"title":"Get gas","when":"next friday at 9","date":"2026-12-25","time":"09:00"},{"title":"Return the books"},{"title":"Get a haircut","when":"at 4","date":"2026-12-22","time":"16:00"},{"title":"Water the garden","when":"on tuesday","date":"2026-12-29"},{"title":"Wash the dog"}]""",
            ),
        )
        // Next friday is not the one just ahead, whichever Claude took it for; on a tuesday next monday is six days off.
        assertEquals(java.time.DayOfWeek.entries.map { LocalDate.of(2026, 12, 28).plusDays(it.ordinal.toLong()) }, java.time.DayOfWeek.entries.map { Claude.next(it, today) })
        assertEquals(LocalDate.of(2027, 1, 4), Claude.next(java.time.DayOfWeek.MONDAY, LocalDate.of(2026, 12, 27)))
        assertEquals(LocalDate.of(2027, 1, 1), Claude.next(java.time.DayOfWeek.FRIDAY, LocalDate.of(2026, 12, 25)))
        assertEquals(listOf("Call mom 25 Dec", "Call dad"), days("call mom friday and call dad", """[{"title":"Call mom","when":"friday","date":"2026-12-25"},{"title":"Call dad"}]"""))
        // Nothing said, nothing of it there, and a task taken back.
        assertEquals(list.map { it.line }, change(list, """[{"task":9,"title":"x"},{"task":1,"title":""}]""").map { it.line })
        assertEquals(listOf("Call mom 25 Dec 10:00"), change(list, """[{"task":1,"remove":true}]""").map { it.line })
        // Waiting under a task that waits too, then under the one the server made of it.
        // One the server refused is in every list, whatever day and place it was for, until it is put right.
        val stuck = Add.parse(Add("r", "eggs", "", "2026-12-22", "12:00", "eggs", JSONObject("""{"due":{"date":"2027-03-01"},"project_id":"p"}"""), 3, "gone").refused("no such parent").toJson())!!
        assertEquals("no such parent", stuck.under("x").refused)
        val none = Snapshot(0, listOf(stuck.stuck("2026-12-22")), emptyMap(), emptyMap(), emptyMap())
        for (kind in listOf(ViewSpec.TODAY, ViewSpec.UPCOMING, ViewSpec.INBOX)) {
            assertEquals(kind, listOf("eggs"), none.rows(ViewSpec(kind, setOf("other"), setOf("label")), LocalDate.of(2026, 12, 22), LocalTime.NOON, ZoneId.of("UTC"), null, emptySet(), 7, setOf(Add.ID + "r")).map { it.title })
        }
        val milk = Add.parse(Add("s", "Milk", "", "2026-12-22", "12:00", "Milk", JSONObject(), 2, Add.ID + "k", "p").toJson())!!
        assertEquals("add:k", milk.task().parentId)
        assertEquals("t1", milk.under("t1").task().parentId)
        assertEquals("p", milk.under("t1").task().projectId)
        assertNull(milk.under(null).task().parentId)
        // Not in the shape asked for: left out.
        assertEquals("Buy milk", said("""{"title":"Buy milk","date":"soon","time":"5pm","repeat":"often","priority":9,"project":"Other"}""")!!.line)
        assertNull(said("""{"title":"  "}"""))

        fun answer(stop: String, text: String) = JSONObject().put("stop_reason", stop).put(
            "content", org.json.JSONArray().put(JSONObject().put("type", "thinking").put("thinking", "")).put(JSONObject().put("type", "text").put("text", text)),
        )
        assertEquals(2, Claude.changes(answer("end_turn", """{"changes":[{"task":0},{"task":1}]}""")).length())
        assertEquals(1, Claude.changes(answer("end_turn", "```json\n{\"changes\":[{\"task\":1}]}\n```")).length())
        for (bad in listOf(answer("refusal", ""), answer("max_tokens", """{"changes":["""), answer("end_turn", "hello"))) {
            assertTrue(runCatching { Claude.changes(bad) }.exceptionOrNull() is AssistantException)
        }

        val system = Claude.request("words", today, "21:40", listOf(Named("p", "Home Lab", null, note = "Servers and \"wires\""), Named("q", "Bare", null)), emptyList()).getJSONArray("system").getJSONObject(0).getString("text")
        assertTrue(system.contains("2026-12-22 Tuesday (today)") && system.contains("2026-12-28 Monday") && system.contains("""{"name":"Bare"}"""))
        assertTrue(system.contains(JSONObject().put("name", "Home Lab").put("note", "Servers and \"wires\"").toString()))
    }

    /** The titles and sub-tasks of what Yapper has after each piece: what was said, then the answer to it. */
    private fun yap(vararg said: Pair<String, String>, choose: Boolean = false): List<Said> {
        var list = emptyList<Said>()
        var heard = ""
        for ((now, json) in said) {
            heard = "$heard $now".trim()
            list = Claude.apply(list, org.json.JSONArray(json), LocalDate.of(2026, 12, 23), listOf("Home", "Office"), emptyList(), heard, setOf("home", "office"), now, choose)
        }
        return list
    }

    private fun List<Said>.told() = map { listOf(it.title) + it.subs }

    @Test
    fun onePlaceAndOneThingAreOneTask() {
        val tulips = "and get some tulips" to """[{"task":1,"add_subtasks":["Tulips"]}]"""
        val florist = "go to the florist" to """[{"task":0,"title":"Go to the florist"}]"""
        assertEquals(listOf(listOf("Get tulips at the florist")), yap(florist, tulips).told())
        // Another one: the place is the task again.
        assertEquals(listOf(listOf("Go to the florist", "Tulips", "Roses")), yap(florist, tulips, "and roses" to """[{"task":1,"add_subtasks":["Roses"]}]""").told())
        assertEquals(listOf(listOf("Go to the florist", "Tulips", "Roses")), yap(florist, tulips, "and roses" to """[{"task":1,"title":"Get tulips and roses at the florist"}]""").told())
        assertEquals(listOf(listOf("Return the drill at the hardware store")), yap("go to the hardware store and return the drill" to """[{"task":0,"title":"Go to the hardware store","add_subtasks":["Return the drill"]}]""").told())
        assertEquals(listOf(listOf("Go to the pharmacy", "Pills", "Cough syrup")), yap("buy pills at the pharmacy" to """[{"task":0,"title":"Buy pills at the pharmacy"}]""", "and cough syrup" to """[{"task":1,"add_subtasks":["Cough syrup"]}]""").told())
        assertEquals(listOf(listOf("Stop at the florist for tulips")), yap("stop at the florist" to "[]", "and get tulips" to """[{"task":0,"title":"Stop at the florist for tulips","add_subtasks":["Tulips"]}]""").told())
        assertEquals(listOf(listOf("Go to the store", "Buy gas")), yap("go to the store at 9" to """[{"task":0,"title":"Go to the store","when":"at 9","time":"09:00"}]""", "and buy gas" to """[{"task":1,"add_subtasks":["Buy gas"]}]""").told())
        assertEquals(listOf(listOf("Return books at the library")), yap("go to the library" to """[{"task":0,"title":"Go to the library"}]""", "and return my books" to """[{"task":1,"title":"Return books at the library","add_subtasks":["Return my books"]}]""").told())
        // What it is made of is no second thing, a job is no place, and two are left as they are.
        assertEquals(listOf(listOf("Buy groceries at the store", "Milk", "Eggs")), yap("buy groceries at the store" to """[{"task":0,"title":"Buy groceries at the store"}]""", "milk eggs" to """[{"task":1,"add_subtasks":["Milk","Eggs"]}]""").told())
        assertEquals(listOf(listOf("Plan the party", "Book a band")), yap("plan the party book a band" to """[{"task":0,"title":"Plan the party","add_subtasks":["Book a band"]}]""").told())
        assertEquals(listOf(listOf("Go to the store", "Milk", "Eggs")), yap("go to the store for milk and eggs" to """[{"task":0,"title":"Go to the store","add_subtasks":["Milk","Eggs"]}]""").told())
    }

    @Test
    fun whatStoodInTheTitleIsNotLost() {
        val aspirin = "get aspirin at the pharmacy" to """[{"task":0,"title":"Get aspirin at the pharmacy"}]"""
        fun after(now: String, json: String) = yap(aspirin, now to json).told()
        assertEquals(listOf(listOf("Go to the pharmacy", "Aspirin", "Thermometer")), after("and a thermometer", """[{"task":1,"title":"Go to the pharmacy","add_subtasks":["Thermometer"]}]"""))
        assertEquals(listOf(listOf("Go to the pharmacy", "Aspirin", "Thermometer")), after("and a thermometer", """[{"task":1,"title":"Go to the pharmacy","add_subtasks":["Aspirin","Thermometer"]}]"""))
        assertEquals(listOf(listOf("Groceries", "Milk", "Eggs")), yap("get milk and eggs at the store" to """[{"task":0,"title":"Buy milk and eggs at the store"}]""", "call it groceries instead" to """[{"task":1,"title":"Groceries"}]""").told())
        assertEquals(listOf(listOf("Go to the shop", "Return the drill", "Paint")), yap("return the drill at the shop" to """[{"task":0,"title":"Return the drill at the shop"}]""", "and get paint" to """[{"task":1,"title":"Go to the shop","add_subtasks":["Paint"]}]""").told())
        // Taken back, it goes.
        assertEquals(listOf(listOf("Go to the pharmacy")), after("forget the aspirin", """[{"task":1,"title":"Go to the pharmacy"}]"""))
        assertEquals(listOf(listOf("Get bandages at the pharmacy")), after("no get bandages", """[{"task":1,"title":"Get bandages at the pharmacy"}]"""))
        assertTrue(after("no a thermometer instead", """[{"task":1,"title":"Go to the pharmacy","add_subtasks":["Thermometer"]}]""").single().none { it == "Aspirin" })
    }

    @Test
    fun aTimeBelongsToTheTaskNamedLast() {
        val tailor = "go to the tailor at 5" to """[{"task":0,"title":"Go to the tailor","when":"at 5","time":"17:00"}]"""
        val three = "at 3" to """[{"task":1,"when":"at 3","time":"15:00"}]"""
        fun times(l: List<Said>) = l.map { it.source.optString("time") }
        assertEquals(listOf("17:00", "15:00"), times(yap(tailor, "and call the bank" to """[{"task":0,"title":"Call the bank"}]""", three)))
        assertEquals(listOf("17:00", ""), times(yap(tailor, "and call the bank" to """[{"task":0,"title":"Call the bank","when":"at 5","time":"17:00"}]""")))
        val gas = yap("go to the store at 9" to """[{"task":0,"title":"Go to the store","when":"at 9","time":"09:00"}]""", "and buy gas" to """[{"task":1,"title":"Go to the store and buy gas"}]""", "at 11" to """[{"task":2,"when":"at 11","time":"11:00"}]""")
        assertEquals(listOf(listOf("Go to the store"), listOf("Buy gas")), gas.told())
        assertEquals(listOf("09:00", "11:00"), times(gas))
        val kids = yap("go to the store at 9" to """[{"task":0,"title":"Go to the store","when":"at 9","time":"09:00"}]""", "and pick up the kids" to """[{"task":1,"add_subtasks":["Pick up the kids"]}]""", "at 3" to """[{"task":1,"when":"at 3","time":"15:00"}]""")
        assertEquals(listOf(listOf("Go to the store"), listOf("Pick up the kids")), kids.told())
        assertEquals(listOf("09:00", "15:00"), times(kids))
        // Said again of the only one, it is a correction.
        assertEquals(listOf("15:00"), times(yap(tailor, three)))
    }

    @Test
    fun aDayNobodySaidIsNotTaken() {
        fun days(l: List<Said>) = l.map { it.source.optString("date") }
        val car = "tomorrow wash the car" to """[{"task":0,"title":"Wash the car","when":"tomorrow","date":"2026-12-24"}]"""
        assertEquals(listOf("2026-12-24", "2026-12-24"), days(yap(car, "and see the dentist at 2" to """[{"task":0,"title":"See the dentist","when":"today at 2","date":"2026-12-23","time":"14:00"}]""")))
        assertEquals(listOf("2026-12-23"), days(yap("see the dentist today" to """[{"task":0,"title":"See the dentist","when":"today","date":"2026-12-23"}]""")))
        // A weekend goes on for the next task as a day does, and is the one ahead.
        assertEquals(listOf("this weekend", "this weekend"), yap("this weekend stain the deck" to """[{"task":0,"title":"Stain the deck","when":"this weekend"}]""", "bake bread" to """[{"task":0,"title":"Bake bread"}]""").map { it.source.optString("when") })
        assertEquals(listOf("2026-12-26"), days(yap("this weekend stain the deck" to """[{"task":0,"title":"Stain the deck","when":"this weekend","date":"2027-01-02"}]""")))
        assertEquals(listOf("2026-12-26"), days(yap("on saturday stain the deck" to """[{"task":0,"title":"Stain the deck","when":"on saturday","date":"2026-01-03"}]""")))
    }

    @Test
    fun aProjectCanBeSaidWithAHash() {
        fun put(said: String, before: String = "") = Claude.hashed(said, listOf("Home", "Home Lab", "Work"), before)
        for (s in listOf("hash", "hashtag", "hash tag", "Hash", "#")) assertEquals("buy milk put it in the project Work", put("buy milk $s work"))
        assertEquals("buy milk put it in the project Work", put("buy milk #work"))
        assertEquals("fix it put it in the project Home Lab and call Bob", put("fix it hash homelab and call Bob"))
        assertEquals("fix it put it in the project Home Lab", put("fix it hashtag home lab"))
        // The name came later than the sign.
        assertEquals("put it in the project Work", put("work", "buy milk hash"))
        for (s in listOf("make corned beef hash", "buy hash browns", "hash workshop", "work on the hash")) assertEquals(s, put(s))
        assertEquals("call Bob", put("call Bob", "buy corned beef hash"))
    }

    @Test
    fun aProjectWithoutANoteIsTakenByItsName() {
        fun where(said: String, title: String, project: String) = Claude.apply(emptyList(), org.json.JSONArray("""[{"task":0,"title":"$title","project":"$project"}]"""), LocalDate.of(2026, 12, 23), listOf("Life", "Boat", "Work"), emptyList(), said, setOf("Life", "Boat", "Work"), said, true, setOf("Boat", "Work"))[0].source.optString("project")
        assertEquals("Boat", where("wax the boat", "Wax the boat", "Life"))
        assertEquals("Life", where("get to work on the fence", "Work on the fence", "Life"))
        assertEquals("Life", where("wax the boat put that in life", "Wax the boat", "Life"))
        assertEquals("Inbox", where("wax the boat put that in the inbox", "Wax the boat", "Inbox"))
    }

    @Test
    fun aGuessedProjectMovesWithWhatIsSaidLater() {
        val dana = "call dana" to """[{"task":0,"title":"Call Dana","project":"Home"}]"""
        fun where(l: List<Said>) = l.map { it.source.optString("project") }
        val list = yap(dana, choose = true)
        assertEquals(0, Claude.guessed(list, "call dana"))
        assertEquals(null, Claude.guessed(list, "call dana put that in home"))
        val told = Claude.about(list, "call dana", "about the claim", 0)
        assertTrue(!told.contains("Home") && told.contains("The project of task 1 is still open"))
        assertEquals(listOf("Office"), where(yap(dana, "about the claim" to """[{"task":1,"title":"Call Dana about the claim","project":"Office"}]""", choose = true)))
        assertEquals(listOf("Office"), where(yap(dana, "about the claim" to """[{"task":1,"project":"Office"}]""", choose = true)))
        // Nothing more about the task: it stays where it is, unless told to move.
        assertEquals(listOf("Home"), where(yap(dana, "tomorrow" to """[{"task":1,"when":"tomorrow","date":"2026-12-24","project":"Office"}]""", choose = true)))
        assertEquals(listOf("Office"), where(yap(dana, "put it in office" to """[{"task":1,"project":"Office"}]""", choose = true)))
    }

    @Test
    fun aProjectsNoteIsKeptForYapper() {
        fun list(json: String) = org.json.JSONArray(json)
        val s = Snapshot.fromServer(
            0, list("[]"),
            list("""[{"id":"a","name":"Work","description":"Otterdo: **Only** for\nmy job","deleted_at":null},{"id":"b","name":"Bare","description":"","deleted_at":null},{"id":"c","name":"Long","description":"Otterdo: ${"x".repeat(2_500)}","deleted_at":null}]"""),
            list("[]"), list("[]"),
        )
        assertEquals(listOf("Only for my job", "", "x".repeat(2_000)), s.projects.values.map { it.note })
        // From the cache too.
        assertEquals(s.projects, Snapshot.parse(s.toJson().toString())!!.projects)
        // Put somewhere by hand: Claude is told, and a later change keeps the mark.
        val put = Claude.said(JSONObject("""{"title":"Call Dave","by_hand":true}"""), LocalDate.of(2026, 12, 22), listOf("Work"), emptyList())!!
        assertTrue(Claude.about(listOf(put), "", "x").contains("\"by_hand\":true"))
        val later = Claude.apply(listOf(put), list("""[{"task":1,"time":"10:00"}]"""), LocalDate.of(2026, 12, 22), listOf("Work"), emptyList())
        assertTrue(later[0].source.optBoolean("by_hand"))
        // Asked for by name, the Inbox is no tag on the line.
        assertEquals("Call Dave", Claude.apply(listOf(put), list("""[{"task":1,"project":"Inbox"}]"""), LocalDate.of(2026, 12, 22), listOf("Work"), emptyList())[0].line)
    }

    @Test
    fun onlyWhatFollowsOtterdoIsReadOfANote() {
        val old = "x".repeat(3_000)
        assertEquals("Repairs and guests.", Notes.forYapper("Links and plans\n$old\n\nOtterdo: Repairs and **guests**.\n\n- [ ] sell the car"))
        for (mark in listOf("otterdo:", "OTTERDO :", "**Otterdo:**", "**Otterdo**:", "## Otterdo:", "- Otterdo:", "  otterdo:", "**otterdo:**")) {
            assertEquals(mark, "Work things", Notes.forYapper("a\n\n$mark Work things\n\nb"))
        }
        // On the lines below it, up to an empty line or a heading.
        assertEquals("Work • Clients • Taxes", Notes.forYapper("Otterdo:\r\n\r\nWork\r\n- Clients\r\n- Taxes\r\n\r\nother"))
        assertEquals("Work", Notes.forYapper("Otterdo: Work\n## Log\nother"))
        assertEquals("One Two", Notes.forYapper("Otterdo: One\notterdo: Two\n\nthree"))
        // Only at the start of a line; without it, or with nothing after it.
        assertEquals("", Notes.forYapper("Notes on Otterdo: how it works"))
        assertEquals("", Notes.forYapper("Anything for my job."))
        assertEquals("", Notes.forYapper("Yapper: Anything for my job."))
        assertEquals("", Notes.forYapper("My plans\n\nOtterdo:\n"))
        assertEquals(2_000, Notes.forYapper("Otterdo: $old").length)
    }

    @Test
    fun aShorterListIsTakenOnlyWhenItIsSaidAgain() {
        fun list(vararg subs: Int) = subs.map { n -> Said("t", "t", "", List(n) { "s$it" }) }
        val d = Doubt()
        // The one that made the pane vanish: a task, nothing, the task again.
        assertFalse(d.holds(list(), list(0)))
        assertTrue(d.holds(list(0), list()))
        assertFalse(d.holds(list(0), list(1)))
        // Really taken back: the third time in a row it is so.
        assertEquals(listOf(true, true, false), List(3) { d.holds(list(0), list()) })
        // One of two, or a sub-task: the second time.
        assertEquals(listOf(true, false), List(2) { d.holds(list(0, 0), list(0)) })
        assertEquals(listOf(true, false), List(2) { d.holds(list(2), list(1)) })
        // Two tasks made one with a sub-task, and longer lists, show at once.
        assertFalse(d.holds(list(0, 0), list(1)))
        assertFalse(d.holds(list(1), list(1, 0)))
        // A change by hand begins anew.
        assertTrue(d.holds(list(0, 0), list(0)))
        d.clear()
        assertTrue(d.holds(list(0, 0), list(0)))
    }

    @Test
    fun aRefusedKeyIsToldApartByItsLooks() {
        assertTrue("password" in Claude.refused("correct horse"))
        assertTrue("admin" in Claude.refused("sk-ant-admin01-x"))
        assertTrue("incomplete" in Claude.refused("sk-ant-api03-x"))
        assertTrue("another kind" in Claude.refused("sk-ant-oat01-x"))
    }

    @Test
    fun nothingHeardIsLost() {
        fun heard(vararg said: Pair<String, Long>) = Heard().apply { said.forEach { partial(it.first, it.second) } }
        val h = heard("call bob" to 0, "call bob tomorrow" to 200)
        assertEquals("call bob tomorrow", h.text)
        h.settle("Call Bob tomorrow")
        h.partial("buy milk", 5_000)
        // Cut off before it was settled.
        h.settle(null)
        h.settle(null)
        assertEquals("Call Bob tomorrow buy milk", h.text)

        // The recogniser begins again after a pause, within one phrase.
        val store = arrayOf("go to the store" to 0L, "go to the store and buy milk eggs and bread" to 900L)
        val more = heard(*store, "and" to 3_000, "and also" to 3_200, "and also bagels" to 3_400)
        assertEquals("go to the store and buy milk eggs and bread and also bagels", more.text)
        // It ends with the last words alone, or with all of them: neither lost nor said twice.
        more.settle("and also bagels")
        assertEquals("go to the store and buy milk eggs and bread and also bagels", more.text)
        val all = heard(*store, "and also bagels" to 3_400).apply { settle("Go to the store and buy milk, eggs and bread and also bagels") }
        assertEquals("Go to the store and buy milk, eggs and bread and also bagels", all.text)
        // The same start, but another errand.
        assertEquals("go to the store and buy milk eggs and bread go to the bank", heard(*store, "go" to 3_000, "go to the bank" to 3_500).text)
        assertEquals("bagels milk", heard("bagels" to 0, "milk" to 2_000).text)
        // A word heard better is not said twice.
        assertEquals("call mom on friday", heard("call mum" to 0, "call mom on friday" to 300).text)
        assertEquals("by the way", heard("buy" to 0, "by the way" to 200).text)
    }

    @Test fun aSubTaskKnowsTheTasksItIsUnderThoughTheyAreInNoList() {
        val s = snapshot(
            task("trip", "project_id" to "p"),
            task("bag", "project_id" to "p", "parent_id" to "trip"),
            task("socks", "project_id" to "p", "parent_id" to "bag", "due" to due("2026-12-20")),
            task("alone", "project_id" to "p"),
        )
        assertEquals(listOf("trip", "bag"), s.above(s.task("socks")!!).map { it.id })
        assertEquals(emptyList<String>(), s.above(s.task("trip")!!).map { it.id })
        assertNull(s.task("alone"))
        assertEquals(listOf("socks"), ids(s))
        // Each other's parent: it ends.
        val loop = snapshot(task("a", "parent_id" to "b"), task("b", "parent_id" to "a"))
        assertEquals(listOf("b"), loop.above(loop.task("a")!!).map { it.id })
    }

    @Test fun upcomingEndsTheDaysAheadThatAreSet() {
        val s = snapshot(
            task("late", "due" to due("2026-12-10")),
            task("today", "due" to due("2026-12-20")),
            task("third", "due" to due("2026-12-23")),
            task("fourth", "due" to due("2026-12-24")),
            task("deadline", "deadline" to "2027-01-10"),
        )
        fun upcoming(ahead: Int) = s.rows(ViewSpec(ViewSpec.UPCOMING), today, noon, zone, null, ahead = ahead).map { it.id }
        assertEquals(listOf("late", "today", "third", "fourth", "deadline"), upcoming(0))
        assertEquals(listOf("late", "today", "third"), upcoming(3))
        assertEquals(listOf("late", "today", "third", "fourth", "deadline"), upcoming(30))
    }

    @Test fun eachSayingComesOnceBeforeAnyComesAgain() {
        val n = AllDone.SAYINGS.size
        assertEquals(n, (0 until n).map { AllDone.saying(today.plusDays(it.toLong())) }.toSet().size)
    }

    @Test fun finishedTodayIsMineNotSkippedAndNotFromBefore() {
        fun newest(vararg t: JSONObject) = AllDone.newest(JSONArray(t.toList()), 100, "me")
        assertEquals(0, newest())
        assertEquals(0, newest(task("open"), task("before", "completed_at" to 99L)))
        assertEquals(0, newest(task("skipped", "completed_at" to 150L, "skipped" to true)))
        assertEquals(0, newest(task("theirs", "completed_at" to 150L, "completed_by" to "you")))
        assertEquals(160, newest(task("a", "completed_at" to 150L, "completed_by" to "me"), task("b", "completed_at" to 160L)))
        val noonMs = today.atTime(noon).atZone(zone).toInstant().toEpochMilli()
        assertTrue(AllDone.on(today, zone, listOf(0, noonMs)))
        assertFalse(AllDone.on(today.plusDays(1), zone, listOf(0, noonMs)))
        assertFalse(AllDone.on(today, zone, listOf(0)))
    }

    @Test
    fun aNotificationShowsUpToThreeButtonsInTheirOrder() {
        assertEquals(NotifButtons.ALL.keys.toList(), NotifButtons.order(null))
        assertEquals(setOf("complete", "schedule", "snooze"), NotifButtons.shown(null))
        assertTrue(NotifButtons.shown("").isEmpty())
        assertEquals(setOf("tomorrow", "complete", "snooze_for"), NotifButtons.shown("tomorrow,gone,complete,snooze_for,weekend"))
        assertEquals(listOf("weekend", "snooze", "complete", "schedule", "tomorrow", "snooze_for"), NotifButtons.order("weekend,gone,snooze,weekend"))
    }

    @Test
    fun aNotificationsButtonsMoveATaskToTheRightDay() {
        val friday = java.time.LocalDate.of(2026, 7, 10)
        assertEquals(friday.plusDays(1), NotifButtons.day("tomorrow", friday, 6))
        assertEquals(friday.plusDays(1), NotifButtons.day("weekend", friday, 6))
        assertEquals("This weekend", NotifButtons.label("weekend", friday, 6))
        // On the day itself it is the next one, and says so.
        assertEquals(friday.plusDays(8), NotifButtons.day("weekend", friday.plusDays(1), 6))
        assertEquals("Next weekend", NotifButtons.label("weekend", friday.plusDays(1), 6))
        assertNull(NotifButtons.day("complete", friday, 6))
    }

    @Test
    fun snoozeForOffersTheEveningOnlyWhileItIsAhead() {
        val noon = java.time.LocalDateTime.of(2026, 7, 10, 12, 0)
        assertEquals(noon.withHour(18), NotifButtons.snoozes(noon).toMap()["This evening"])
        assertEquals(noon.plusDays(1).withHour(9), NotifButtons.snoozes(noon).toMap()["Tomorrow morning"])
        assertNull(NotifButtons.snoozes(noon.withHour(17).withMinute(45)).toMap()["This evening"])
        assertTrue(NotifButtons.snoozes(noon).all { it.second.isAfter(noon) })
    }

    @Test
    fun chatGptIsAskedAsClaudeIsAndItsAnswerIsRead() {
        val today = LocalDate.of(2026, 12, 22)
        val asked = ChatGpt.request("words", today, "21:40", listOf(Named("p", "Home Lab", null, note = "Servers")), listOf("errand"))
        val messages = asked.getJSONArray("messages")
        assertEquals("none", asked.getString("reasoning_effort"))
        assertFalse(asked.getBoolean("store"))
        // The same instructions, and the clock apart from them, so they stay the same from one question to the next.
        assertEquals(Claude.request("words", today, "21:40", listOf(Named("p", "Home Lab", null, note = "Servers")), listOf("errand")).getJSONArray("system").getJSONObject(0).getString("text"), messages.getJSONObject(0).getString("content"))
        assertFalse("21:40" in messages.getJSONObject(0).getString("content"))
        assertEquals("words", messages.getJSONObject(2).getString("content"))

        fun answer(reason: String, content: String?, refusal: String? = null) = JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("finish_reason", reason)
            .put("message", JSONObject().put("content", content ?: JSONObject.NULL).put("refusal", refusal ?: JSONObject.NULL))))
        assertEquals(1, ChatGpt.changes(answer("stop", """{"changes":[{"task":0,"title":"Buy milk"}]}""")).length())
        for (bad in listOf(answer("length", "{"), answer("stop", null, "No."), answer("content_filter", null), answer("stop", "hello"), JSONObject())) {
            assertTrue(runCatching { ChatGpt.changes(bad) }.exceptionOrNull() is AssistantException)
        }
    }

    @Test
    fun chatGptsRefusalsAreToldApart() {
        assertTrue("credit" in ChatGpt.problem(429, "credit_balance_exhausted", "insufficient_quota", "x"))
        assertTrue("credit" in ChatGpt.problem(429, "project_spend_limit_exceeded", null, "x"))
        assertTrue("Too many" in ChatGpt.problem(429, "rate_limit_exceeded", "requests", "x"))
        assertTrue("allowed" in ChatGpt.problem(401, null, null, "You have insufficient permissions for this operation. Missing scopes: model.read"))
        assertTrue("refused the API key" in ChatGpt.problem(401, "invalid_api_key", null, "Incorrect API key provided"))
        assertTrue("Choose Claude" in ChatGpt.refused("sk-ant-api03-x"))
        assertTrue("password" in ChatGpt.refused("correct horse"))
        assertTrue("admin" in ChatGpt.refused("sk-admin-x"))
        assertEquals(Maker.CLAUDE, Maker.of(null))
        assertEquals(Maker.CHATGPT, Maker.of("CHATGPT"))
    }

    @Test
    fun aWeekdayByItselfIsTheOneAhead() {
        val today = LocalDate.of(2026, 12, 23) // a wednesday
        fun day(on: String, taken: String) = Claude.nearest(on, LocalDate.parse(taken), today).toString()
        assertEquals("2026-12-24", day("thursday at 2", "2026-12-31"))
        assertEquals("2026-12-25", day("on Friday at 5pm", "2027-01-01"))
        assertEquals("2026-12-24", day("this thursday", "2026-12-24"))
        // Said to be another one, or today's own.
        for (on in listOf("next thursday", "thursday next week", "thursday after next", "thursday the 31st", "a week from thursday")) assertEquals(on, "2026-12-31", day(on, "2026-12-31"))
        assertEquals("2026-12-30", day("wednesday", "2026-12-30"))
        val made = Claude.apply(emptyList(), org.json.JSONArray("""[{"task":0,"title":"Go to the dentist","when":"thursday at 2","date":"2026-12-31","time":"14:00"}]"""), today, emptyList(), emptyList())
        assertEquals("Go to the dentist tomorrow 14:00", made.single().line)
    }

    @Test
    fun whatWasNotSaidIsNotTakenFromAnAssistant() {
        val today = LocalDate.of(2026, 12, 22)
        fun made(list: List<Said>, json: String, heard: String) =
            Claude.apply(list, org.json.JSONArray(json), today, listOf("Home", "Home Lab", "Garden"), listOf("errand"), heard, setOf("Garden")).map { it.line }
        // No note and not named, or a label nobody asked for.
        assertEquals(listOf("Mow the lawn"), made(emptyList(), """[{"task":0,"title":"Mow the lawn","project":"Home","labels":["errand"]}]""", "mow the lawn"))
        assertEquals(listOf("Call the vet #Home @errand"), made(emptyList(), """[{"task":0,"title":"Call the vet","project":"Home","labels":["errand"]}]""", "add call the vet to home label it errand"))
        for (heard in listOf("in home lab", "in homelab", "for the lab")) assertEquals(listOf("Buy a switch #HomeLab"), made(emptyList(), """[{"task":0,"title":"Buy a switch","project":"Home Lab"}]""", "buy a switch $heard"))
        // One with a note is the assistant's to choose, but not for a task put somewhere by hand.
        assertEquals(listOf("Order pots #Garden"), made(emptyList(), """[{"task":0,"title":"Order pots","project":"Garden"}]""", "order pots"))
        val put = Claude.said(JSONObject("""{"title":"Order pots","by_hand":true}"""), today, emptyList(), emptyList())!!
        assertEquals(listOf("Order pots"), made(listOf(put), """[{"task":1,"project":"Garden"}]""", "order pots for the plants"))
        assertEquals(listOf("Order pots #Garden"), made(listOf(put), """[{"task":1,"project":"Garden"}]""", "order pots put that in garden"))
    }

    @Test
    fun aNewTaskIsNotWrittenOverAnother() {
        val today = LocalDate.of(2026, 12, 22)
        val mom = Claude.said(JSONObject("""{"title":"Call mom","when":"tomorrow","date":"2026-12-23"}"""), today, emptyList(), emptyList())!!
        fun made(json: String) = Claude.apply(listOf(mom), org.json.JSONArray(json), today, emptyList(), emptyList(), "", emptySet()).map { it.title }
        assertEquals(listOf("Call mom", "Clean the garage"), made("""[{"task":1,"title":"Clean the garage","when":"on saturday","date":"2026-12-26"}]"""))
        // A new name, or the same thing on another day, is still a change.
        assertEquals(listOf("Family"), made("""[{"task":1,"title":"Family"}]"""))
        assertEquals(listOf("Call mom back"), made("""[{"task":1,"title":"Call mom back","when":"on saturday","date":"2026-12-26"}]"""))
    }

    @Test
    fun anAndWithNothingAfterItIsNotSent() {
        fun sent(words: String) = Claude.about(emptyList(), "", words).substringAfter("Said now:\n")
        for (w in listOf("call mom and", "call mom, and then", "call mom And ")) assertEquals("call mom", sent(w))
        for (w in listOf("call mom and dad", "find the band", "and")) assertEquals(w, sent(w))
    }

    @Test
    fun aFontFileIsKnownByItsStartAndNamedAfterItself() {
        assertTrue(Fonts.isFont(byteArrayOf(0, 1, 0, 0)) && Fonts.isFont("OTTO".toByteArray()))
        for (other in listOf("wOF2", "ttcf", "PK\u0003\u0004", "", "OT")) assertFalse(other, Fonts.isFont(other.toByteArray()))
        for ((file, name) in listOf(
            "FiraSans-Regular.ttf" to "FiraSans", "Comic_Neue.OTF" to "Comic Neue", "Inter[opsz,wght].ttf" to "Inter",
            "Lora-VariableFont_wght.ttf" to "Lora", "Rubik-Bold.ttf" to "Rubik-Bold", "" to "Your font", ".ttf" to "Your font",
        )) assertEquals(name, Fonts.title(file))
        assertEquals("Your font", Fonts.title(null))
    }

    @Test
    fun wordsWithEmojiAreDrawnInColour() {
        for (t in listOf("Buy \uD83C\uDF4E", "\u2600 trip", "\u2764\uFE0F")) assertTrue(t, Pen.coloured(t))
        for (t in listOf("Buy apples", "Caf\u00e9 \u2013 \u201cnow\u201d", "\u65e5\u672c")) assertFalse(t, Pen.coloured(t))
    }

    @Test
    fun anEmptyWidgetOpensOpenTodoUntilAnotherIsChosen() {
        assertEquals(EmptyTap.OPENTODO, EmptyTap.of(null))
        assertEquals(EmptyTap.OPENTODO, EmptyTap.of("gone"))
        for (tap in EmptyTap.entries) assertEquals(tap, EmptyTap.of(tap.name))
    }

    @Test
    fun prioritiesAreCalledWhatTheAccountCallsThem() {
        val row = JSONObject().put("priority_name_1", "  Must \n do ").put("priority_name_2", "").put("priority_name_3", "abcdefghijklmnopqrstuvwxyz")
        assertEquals(listOf("Must do", "", "abcdefghijklmnopqrstuvwx\u2026", ""), Priorities.of(row))
    }

    @Test
    fun onlyARenamedPriorityHasTheNamesReadAgain() {
        fun op(entity: String, field: String) = JSONObject().put("entity", entity).put("field", field)
        assertEquals(false, Priorities.renamed(JSONArray()))
        assertEquals(false, Priorities.renamed(JSONArray(listOf(op("task", "priority"), op("user_prefs", "theme_light")))))
        assertEquals(true, Priorities.renamed(JSONArray(listOf(op("task", "title"), op("user_prefs", "priority_name_2")))))
    }

    @Test
    fun yapperIsToldToChooseAProjectOnlyWhenAskedAndWithANoteToGoBy() {
        val day = LocalDate.of(2026, 12, 22)
        val noted = listOf(Named("p", "Garden", null, note = "Plants"), Named("q", "Bare", null))
        fun told(projects: List<Named>, choose: Boolean) = Claude.steady(day, projects, emptyList(), choose)
        assertTrue(told(noted, false).contains("the task then goes to the inbox"))
        assertFalse(told(noted, true).contains("the task then goes to the inbox"))
        assertTrue(told(noted, true).contains("Every new task gets a project"))
        assertEquals(told(listOf(noted[1]), false), told(listOf(noted[1]), true))
        for (choose in listOf(true, false)) assertFalse(told(noted, choose).contains("{un"))
        assertEquals(told(noted, true), ChatGpt.request("words", day, "9:00", noted, emptyList(), true).getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun withoutAnOtterdoNoteATaskGoesToTheInbox() {
        val day = LocalDate.of(2026, 12, 22)
        val projects = listOf("Anything about the car.", "").mapIndexed { i, d -> Named("$i", listOf("Car", "Garden")[i], null, note = Notes.forYapper(d)) }
        assertFalse(Claude.chooses(true, projects))
        assertNull(AddTo.project(AddTo.SMART, "0", projects.map { it.id }.toSet()))
        fun line(said: String, noted: Set<String>) =
            Claude.apply(emptyList(), JSONArray("""[{"task":0,"title":"Change the oil","project":"Car"}]"""), day, listOf("Car", "Garden"), emptyList(), said, noted, said, noted.isNotEmpty(), setOf("Car", "Garden") - noted).single().line
        assertEquals("Change the oil", line("change the oil", emptySet()))
        // Nor when another project has one; named aloud it is taken all the same.
        assertEquals("Change the oil", line("change the oil", setOf("Garden")))
        assertEquals("Change the oil #Car", line("change the oil in the car project", emptySet()))
    }

    @Test
    fun aTaskLeftWithoutAProjectIsGivenOneAndNothingElseChanges() {
        val day = LocalDate.of(2026, 12, 22)
        val list = Claude.apply(emptyList(), JSONArray("""[{"task":0,"title":"Go for a run"},{"task":0,"title":"Plant bulbs","project":"Garden"},{"task":0,"title":"Call Sue","project":"Inbox"}]"""), day, listOf("Garden", "Car"), emptyList())
        assertEquals(listOf(true, false, false), list.map { Claude.unplaced(it) })
        val placed = Claude.place(list, JSONArray("""[{"task":1,"project":"car","title":"No"},{"task":2,"project":"Car"},{"task":3,"project":"Car"},{"task":0,"title":"New"}]"""), day, listOf("Garden", "Car"), emptyList())
        assertEquals(listOf("Go for a run #Car", "Plant bulbs #Garden", "Call Sue"), placed.map { it.line })
        assertEquals(list.map { it.line }, Claude.place(list, JSONArray("""[{"task":1,"project":"Nowhere"}]"""), day, listOf("Garden", "Car"), emptyList()).map { it.line })
    }

    private fun target(title: String, vararg items: String) = Into.Target(title, title, null, items.toList())

    @Test
    fun theListThatWasMeantIsFound() {
        fun found(name: String, vararg t: Into.Target) = Into.find(name, t.toList()).let { f -> f.all.map { it.title } to f.clear }
        assertEquals(listOf("Shopping list") to true, found("shopping list", target("Shopping list"), target("Call Bob")))
        assertEquals(listOf("Shopping list") to true, found("the shopping list", target("Shopping list", "Milk"), target("Shopping for shoes and a coat")).let { it.first.take(1) to it.second })
        assertEquals(listOf("Beach packing list") to true, found("packing list", target("Beach packing list")))
        // Two that fit alike: asked, the one with things on it first.
        assertEquals(listOf("Camping packing list", "Beach packing list") to false, found("packing list", target("Beach packing list"), target("Camping packing list", "Tent")))
        assertEquals(listOf("Camping packing list") to true, found("camping one", target("Beach packing list"), target("Camping packing list", "Tent")))
        // The very name wins over a longer one.
        assertTrue(found("packing list", target("Beach packing list"), target("Packing list")).let { it.first[0] == "Packing list" && it.second })
        // Another word for it, or one misheard: asked.
        assertEquals(listOf("Shopping list") to false, found("groceries", target("Shopping list")))
        assertEquals(listOf("Costco run") to false, found("cosco run", target("Costco run")))
        assertEquals(listOf("Buy shoes for the party") to false, found("party", target("Buy shoes for the party")))
        assertEquals(emptyList<String>() to true, found("shopping list", target("Call Bob"), target("Packing list")))
        assertEquals(emptyList<String>() to true, found("my list", target("Packing list")))
        assertEquals(listOf("list") to true, found("my list", target("list")))
        val two = listOf(target("Beach packing list"), target("Camping packing list"))
        assertEquals("Camping packing list", Into.find("packing list", two, listOf("Camping packing list")).all[0].title)
        assertTrue(Into.has(listOf("Paper towels"), "the paper towel"))
        assertFalse(Into.has(listOf("Paper towels"), "Towels"))
    }

    @Test
    fun aDayTellsWhichListWasMeant() {
        val today = LocalDate.of(2026, 12, 22)
        fun on(title: String, day: String?) = Into.Target("$title $day", title, null, listOf("Milk"), day)
        val lists = listOf(on("Grocery list", "2026-12-22"), on("Grocery list", "2026-12-23"), on("Packing list", "2026-12-25"))
        fun found(name: String, of: List<Into.Target> = lists, day: String? = null) = Into.find(name, of, emptyList(), day, today).let { it.all.firstOrNull()?.id to it.clear }
        assertEquals("Grocery list 2026-12-23" to true, found("tomorrow's grocery list"))
        assertEquals("Grocery list 2026-12-22" to true, found("grocery list for today"))
        assertEquals("Packing list 2026-12-25" to true, found("friday\u2019s packing list"))
        // The day said apart from the name.
        assertEquals("Grocery list 2026-12-23" to true, found("grocery list", day = "2026-12-23"))
        assertEquals(false, found("grocery list").second)
        // None on that day, or only something like it: asked.
        assertEquals("Packing list 2026-12-25" to false, found("tomorrow's packing list"))
        assertEquals("Shopping list 2026-12-23" to false, found("tomorrow's grocery list", listOf(on("Shopping list", "2026-12-23"))))
        assertEquals(null to true, found("tomorrow's reading list"))
        // A list that is called that.
        assertEquals("Friday list null" to true, found("friday list", listOf(on("Friday list", null), on("Grocery list", "2026-12-25"))))
    }

    @Test
    fun anyOpenTaskCanBeAddedTo() {
        val projects = JSONArray("""[{"id":"p","name":"Home"},{"id":"old","name":"Old","archived_at":1}]""")
        val s = snapshot(
            task("plain", "project_id" to "p"), task("done", "project_id" to "p", "completed_at" to 5), task("parent", "project_id" to "p"),
            task("child", "parent_id" to "parent", "project_id" to "p"), task("ticked", "project_id" to "p"), task("habit", "habit" to true, "due" to due("2026-12-20")),
            projects = projects,
        )
        assertFalse(s.tasks.any { it.id == "plain" })
        for (x in listOf(s, Snapshot.parse(s.toJson().toString())!!)) {
            val t = Into.targets(x, emptyList(), setOf("ticked"))
            assertEquals(setOf("plain", "parent"), t.map { it.id }.toSet())
            assertEquals(listOf("child"), t.first { it.id == "parent" }.items)
        }
        assertFalse(Into.targets(s.without("plain"), emptyList(), emptySet()).any { it.id == "plain" })
    }

    @Test
    fun aDayGoesOnForWhatComesAfter() {
        val day = LocalDate.of(2026, 12, 23)
        fun dates(said: String, vararg changes: String) = Claude.apply(emptyList(), JSONArray(changes.joinToString(",", "[", "]")), day, emptyList(), emptyList(), said, emptySet(), said).map { it.source.optString("date") to it.source.optString("time") }
        val drill = """{"task":0,"title":"Return the drill","when":"tomorrow at 9","date":"2026-12-24","time":"09:00"}"""
        val bakery = """{"task":0,"title":"Go to the bakery","add_subtasks":["Rolls"]}"""
        val sue = """{"task":0,"title":"Call Sue"}"""
        assertEquals(listOf("2026-12-24" to "09:00", "2026-12-24" to ""), dates("return the drill tomorrow at 9, then the bakery for rolls", drill, bakery))
        assertEquals(listOf("2026-12-24" to "09:00", "2026-12-24" to "", "2026-12-24" to ""), dates("return the drill tomorrow at 9 then the bakery for rolls and after that call Sue", drill, bakery, sue))
        // Only what follows it: not a thing that is merely named next, nor one with a day of its own.
        assertEquals(listOf("2026-12-24" to "09:00", "" to ""), dates("return the drill tomorrow at 9 and call Sue", drill, sue))
        assertEquals(listOf("2026-12-24" to "09:00", "2026-12-25" to ""), dates("return the drill tomorrow at 9 then on friday call Sue", drill, """{"task":0,"title":"Call Sue","when":"on friday","date":"2026-12-25"}"""))
    }

    @Test
    fun thingsForANamedListStayTogether() {
        fun next(list: List<Said>, said: String, changes: String) = Claude.apply(list, JSONArray(changes), LocalDate.of(2026, 12, 23), listOf("Home"), emptyList(), said, emptySet(), said)
        val a = next(emptyList(), "add glue to the craft list", """[{"task":0,"title":"Glue","add_to":"the craft list"}]""")
        assertEquals("Craft list", a.single().title)
        assertEquals(listOf("Glue"), a.single().subs)
        assertEquals("craft list", a.single().source.optString(Into.KEY))
        // Named again, as if for a new task.
        val b = next(a, "and add tape to the craft list", """[{"task":0,"add_to":"craft list","add_subtasks":["Tape"]}]""")
        assertEquals(listOf("Glue", "Tape"), b.single().subs)
        // What was picked holds until another list is named, and is not told.
        val picked = listOf(Claude.said(JSONObject(b[0].source.toString()).put(Into.PICKED, "x"), LocalDate.of(2026, 12, 23), emptyList(), emptyList())!!)
        assertFalse(Claude.about(picked, "", "x").contains(Into.PICKED + "\""))
        assertEquals("x", next(picked, "and string", """[{"task":1,"add_subtasks":["String"]}]""").single().source.optString(Into.PICKED))
        val c = next(picked, "the winter craft one", """[{"task":1,"add_to":"winter craft list"}]""").single()
        assertEquals("Winter craft list", c.title)
        assertEquals("", c.source.optString(Into.PICKED))
        assertEquals(listOf("Glue", "Tape"), c.subs)
        // The fuller name alone, as if for a new task.
        assertEquals("Winter craft list", next(a, "the winter one", """[{"task":0,"add_to":"winter craft list"}]""").single().title)
        assertEquals(listOf("Winter craft list"), next(a, "the winter one", """[{"task":0,"add_to":"winter craft list","add_subtasks":["Glue"]}]""").map { it.title })
        // Said for both.
        assertEquals(2, next(a, "and glue to the winter craft list", """[{"task":0,"add_to":"winter craft list","add_subtasks":["Glue"]}]""").size)
        // By the number it is shown under: with the task's own number, without one, or in one breath with the list.
        val shown = listOf(Claude.said(JSONObject(a[0].source.toString()).put(Into.OPTIONS, 3), LocalDate.of(2026, 12, 23), emptyList(), emptyList())!!)
        assertTrue(Claude.about(shown, "", "x").contains("\"options\":3"))
        for (c2 in listOf("""{"task":1,"pick":2}""", """{"task":0,"pick":2}""", """{"task":1,"pick":2,"title":"Two","time":"14:00"}""")) next(shown, "number two", "[$c2]").single().let {
            assertEquals(2, it.source.optInt(Into.PICK))
            assertEquals("Craft list", it.line)
            assertEquals(listOf("Glue"), it.subs)
        }
        assertEquals(1, next(emptyList(), "add glue to the craft list number one", """[{"task":0,"add_to":"craft list","add_subtasks":["Glue"],"pick":1}]""").single().source.optInt(Into.PICK))
        assertEquals("Call Bob", next(listOf(Said("Call Bob", "Call Bob", "")), "two", """[{"task":0,"pick":2}]""").single().title)
        // Passed over by the assistant.
        assertEquals(3, next(shown, "the last one", "[]").single().source.optInt(Into.PICK))
        for ((said, n) in listOf("number two" to 2, "uh option 3 and a hat" to 3, "The second one." to 2, "number two pencils" to null, "the red one" to null, "number nine" to null)) assertEquals(said, n, Into.number(said, 3))
        assertNull(Into.number("the second one", 0))
        // No list in particular.
        val e = """[{"task":0,"add_to":"my list","add_subtasks":["Milk","eggs"]}]"""
        assertEquals(listOf("Milk", "Eggs"), next(emptyList(), "add milk and eggs to my list", e).map { it.title })
        assertEquals("List", Claude.apply(emptyList(), JSONArray(e), LocalDate.of(2026, 12, 23), emptyList(), emptyList(), there = { true }).single().title)
        // A project is where it goes, not a list.
        val d = next(emptyList(), "add buy paint to home", """[{"task":0,"add_to":"home","add_subtasks":["Buy paint"]}]""").single()
        assertEquals("Buy paint #Home", d.line)
        assertEquals("", d.source.optString(Into.KEY))
    }

    /** A unit written for one is said for more than one when the number is. */
    @Test fun unitFollowsItsNumber() {
        assertEquals("bottle", Units.of(1.0, "bottle"))
        assertEquals("bottle", Units.of(0.5, "bottle"))
        assertEquals("bottles", Units.of(2.0, "bottle"))
        assertEquals("bottles", Units.of(2.0, "bottles"))
        assertEquals("glasses", Units.of(8.0, "glass"))
        assertEquals("protein", Units.of(100.0, "protein"))
        assertEquals("ml", Units.of(500.0, "ml"))
    }
}
