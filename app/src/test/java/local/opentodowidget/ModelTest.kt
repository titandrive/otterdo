package local.opentodowidget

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
        assertEquals(listOf("late", "a", "b", "p1", "d", "c", "undated-deadline"), ids(s))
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
        assertEquals(R.color.mauve, Palette.nearest("#8b5cf6"))
        assertEquals(R.color.pink, Palette.nearest("#f5bde6"))
        assertEquals(R.color.blue, Palette.nearest("#8aadf4"))
        assertEquals(R.color.muted, Palette.nearest("#64748b"))
        assertEquals(R.color.mauve, Palette.nearest(null))
        assertEquals(R.color.mauve, Palette.nearest("tomato"))
    }
}
