package io.github.titandrive.otterdo

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executors
import java.time.LocalDateTime
import org.json.JSONObject

/**
 * The account's reminders as this app's own notifications, for a phone where the OpenTodo app is
 * not told of a change in time: the widget already holds every live reminder (the refresh brings
 * them, the live connection within a second of a change), so it sets the phone's alarm for the
 * next one itself. Nothing is pushed from anywhere.
 *
 * A notification names the task and shows the first line of its description, all of it when opened
 * up, or without one when the task is due; it has the buttons chosen in Settings ([NotifButtons]); a
 * tap opens the task's pane. It goes away when its task is ticked or its reminder moves or is removed,
 * here or on another device.
 */
object Reminders {
    private const val TAG = "Otterdo"
    private const val CHANNEL = "reminders"
    /** Notification tags of this kind; the rest of the tag is the reminder's [ReminderPlan.key]. */
    private const val PREFIX = "r:"
    /** A reminder whose time passed while the phone was off still shows, up to this late. */
    private const val GRACE_MS = 12 * 3_600_000L
    /** The minutes Snooze can put a reminder off, to choose from in Settings. */
    val SNOOZES = listOf(5, 10, 15, 30, 60, 120, 180)
    const val EXTRA_TASK = "task"
    const val EXTRA_TAG = "tag"
    const val EXTRA_NID = "nid"
    const val EXTRA_ID = "reminder"
    const val EXTRA_AT = "at"
    const val EXTRA_TITLE = "title"
    /** Which of [NotifButtons] was tapped. */
    const val EXTRA_BUTTON = "button"

    private fun snoozed(prefs: Prefs): List<ReminderPlan.Snoozed> = try {
        val a = org.json.JSONArray(prefs.snoozed)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            ReminderPlan.Snoozed(Alarm(o.str("id") ?: return@mapNotNull null, o.str("task") ?: return@mapNotNull null, o.optLong("at", 0), o.optString("title")), o.optLong("of", 0))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun keep(prefs: Prefs, list: List<ReminderPlan.Snoozed>) {
        prefs.snoozed = org.json.JSONArray(list.map { JSONObject().put("id", it.alarm.id).put("task", it.alarm.taskId).put("at", it.alarm.fireAt).put("title", it.alarm.title).put("of", it.of) }).toString()
    }

    /**
     * Snooze on a reminder's notification: it goes, and comes back at [until], unix ms. On this phone
     * only: the API this app uses cannot move a reminder that counts from the due time.
     */
    fun snooze(context: Context, intent: Intent, until: Long) {
        val app = context.applicationContext
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val task = intent.getStringExtra(EXTRA_TASK) ?: return
        val prefs = Prefs(app)
        // The reminder as the server holds it now names the firing this snooze belongs to.
        val of = Store.snapshot(app)?.alarms?.firstOrNull { it.id == id }?.fireAt ?: intent.getLongExtra(EXTRA_AT, 0)
        synchronized(this) {
            keep(prefs, snoozed(prefs).filter { it.alarm.id != id } + ReminderPlan.Snoozed(Alarm(id, task, until, intent.getStringExtra(EXTRA_TITLE).orEmpty()), of))
        }
        cancel(app, intent)
        arm(app)
    }

    /**
     * Tomorrow and This weekend: the task goes to that day at the time it has. A reminder that counts from
     * the due time goes with it; one at a fixed time does not, so it is also put off to that day
     * here, which falls away by itself once the reminder is seen to have moved ([ReminderPlan.standing]).
     */
    fun move(context: Context, intent: Intent, day: LocalDate, done: () -> Unit) {
        val app = context.applicationContext
        val id = intent.getStringExtra(EXTRA_TASK) ?: return done()
        val zone = ZoneId.systemDefault()
        val before = Store.snapshot(app)?.task(id)?.due
        val time = before?.local(zone)?.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val due = Edits.due(before, day, time, zone)
        val clock = java.time.Instant.ofEpochMilli(intent.getLongExtra(EXTRA_AT, 0)).atZone(zone).toLocalTime()
        snooze(app, intent, day.atTime(clock).atZone(zone).toInstant().toEpochMilli())
        Toast.makeText(app, app.getString(R.string.notif_moved, QuickText.dueLabel(day, time, LocalDate.now(), DateFormat.is24HourFormat(app))), Toast.LENGTH_SHORT).show()
        if (due == before) return done()
        Edits.change(app, id, JSONObject().put("due", Edits.dueJson(due)), done) { it.copy(due = due) }
    }

    private fun wake(app: Context): PendingIntent =
        PendingIntent.getBroadcast(app, 30, Intent(app, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /**
     * Shows the reminders whose time has come, takes away the notifications whose reminder is no
     * longer there, and sets the alarm for the next one. Run after every refresh, when an alarm
     * fires, after a reboot, and when a task is ticked here.
     */
    fun arm(context: Context): Unit = synchronized(this) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val alarms = app.getSystemService(AlarmManager::class.java)
        val manager = app.getSystemService(NotificationManager::class.java)
        // From the start, not with the first reminder: Android then lists it among the app's categories.
        channel(app, manager)
        val ours = try { manager.activeNotifications.filter { it.tag?.startsWith(PREFIX) == true } } catch (e: Exception) { emptyList() }
        // On unless switched off in Settings, and only once Android lets this app notify.
        if (!prefs.notify || !manager.areNotificationsEnabled()) {
            alarms.cancel(wake(app))
            ours.forEach { manager.cancel(it.tag, it.id) }
            Log.i(TAG, "reminders: off (" + (if (!prefs.notify) "switched off in Settings" else "Android does not allow notifications") + ")")
            return
        }
        val snapshot = Store.snapshot(app) ?: return
        val now = System.currentTimeMillis()
        // Reminders from before this app first could notify are not its to show.
        if (prefs.notifySince == 0L) prefs.notifySince = now
        var shown = prefs.shown
        if (snapshot.fetchedAt != prefs.knownAt) {
            // Moved to a time already gone: as good as shown.
            val past = ReminderPlan.past(snapshot.alarms, prefs.known, prefs.knownAt) - shown
            if (past.isNotEmpty()) {
                shown = ReminderPlan.pruned(shown + past, now)
                prefs.shown = shown
            }
            prefs.setKnown(snapshot.alarms.mapTo(HashSet()) { ReminderPlan.key(it) }, snapshot.fetchedAt)
        }
        val all = snoozed(prefs)
        val later = ReminderPlan.standing(all, snapshot.alarms, now, GRACE_MS)
        if (later.size != all.size) keep(prefs, later)
        val plan = ReminderPlan.plan(snapshot.alarms + later.map { it.alarm }, Store.pending(app).mapTo(HashSet()) { it.id }, shown, prefs.notifySince, now, GRACE_MS)
        for (n in ours) if (n.tag.removePrefix(PREFIX) !in plan.live) manager.cancel(n.tag, n.id)
        if (plan.show.isNotEmpty()) {
            for (a in plan.show) {
                try { manager.notify(PREFIX + ReminderPlan.key(a), a.id.hashCode(), notification(app, snapshot, a)) } catch (e: Exception) { Log.w(TAG, "reminder: not shown (${e.javaClass.simpleName})") }
            }
            prefs.shown = ReminderPlan.pruned(shown + plan.show.map { ReminderPlan.key(it) }, now)
            Log.i(TAG, "reminder: showed ${plan.show.size}")
        }
        val next = plan.next
        Log.i(TAG, "reminders: ${snapshot.alarms.size} known, ${plan.show.size} shown now, next " + (next?.let { "in ${(it - now) / 1000}s" } ?: "none"))
        if (next == null) {
            alarms.cancel(wake(app))
        } else try {
            // On the minute where the phone allows it; otherwise when Android gets to it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake(app))
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake(app))
        } catch (e: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake(app))
        }
    }

    /** Takes a reminder's notification away: its button was used. */
    fun cancel(context: Context, intent: Intent?) {
        val tag = intent?.getStringExtra(EXTRA_TAG) ?: return
        context.getSystemService(NotificationManager::class.java).cancel(tag, intent.getIntExtra(EXTRA_NID, 0))
    }

    private fun channel(app: Context, manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setShowBadge(true)
            },
        )
    }

    private fun notification(app: Context, snapshot: Snapshot, a: Alarm): Notification {
        val tag = PREFIX + ReminderPlan.key(a)
        val nid = a.id.hashCode()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun to(target: Class<*>, kind: String) = Intent(app, target)
            // The data keeps one task's intents apart from another's.
            .setData(Uri.parse("$kind:" + Uri.encode(a.taskId)))
            .putExtra(EXTRA_TASK, a.taskId).putExtra(TaskActivity.ID, a.taskId).putExtra(EXTRA_TAG, tag).putExtra(EXTRA_NID, nid)
            .putExtra(EXTRA_ID, a.id).putExtra(EXTRA_AT, a.fireAt).putExtra(EXTRA_TITLE, a.title)
        val open = PendingIntent.getActivity(app, nid, to(TaskActivity::class.java, "open").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        fun button(which: String): PendingIntent = when (which) {
            NotifButtons.SCHEDULE -> PendingIntent.getActivity(app, nid, to(ScheduleActivity::class.java, which).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            NotifButtons.SNOOZE_FOR -> PendingIntent.getActivity(app, nid, to(SnoozeActivity::class.java, which).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            else -> PendingIntent.getBroadcast(app, nid, to(ReminderActionReceiver::class.java, which).putExtra(EXTRA_BUTTON, which), flags)
        }

        val task = snapshot.task(a.taskId)
        val today = LocalDate.now()
        val due = task?.due?.local(ZoneId.systemDefault())
        val day = due?.let { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        val time = due?.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val where = if (task == null) null else task.projectId?.let { snapshot.projects[it]?.name } ?: app.getString(R.string.inbox)
        // At the due time itself the words are Todoist's; a reminder ahead of it says when the task is due.
        val dueAt = if (day != null && time != null) java.time.LocalDateTime.of(day, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() else null
        val text = when {
            day == null -> null
            dueAt != null && dueAt <= a.fireAt + 60_000 -> app.getString(R.string.notif_due_now)
            else -> QuickText.dueLabel(day, time, today, DateFormat.is24HourFormat(app))
        }
        // Looked up, so a snoozed one has it too, as it is now.
        val notes = snapshot.alarms.firstOrNull { it.id == a.id }?.notes ?: a.notes
        // The description stands where the due date would; one still ahead goes up beside the project.
        val ahead = text?.takeIf { notes.isNotEmpty() && it != app.getString(R.string.notif_due_now) }
        return Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_otter_face)
            .setColor(app.getColor(R.color.mauve))
            .setContentTitle(a.title)
            .setContentText(if (notes.isEmpty()) text else Notes.firstLine(notes))
            .setStyle(if (notes.isEmpty()) null else Notification.BigTextStyle().bigText(notes))
            .setSubText(listOfNotNull(where, ahead).joinToString(" · ").ifEmpty { null })
            .setWhen(a.fireAt)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .apply {
                val prefs = Prefs(app)
                for (b in NotifButtons.of(prefs)) addAction(Notification.Action.Builder(null, NotifButtons.label(b, today, prefs.weekend), button(b)).build())
            }
            .build()
    }
}

/** The alarm for the next reminder went off. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Reminders.arm(context)
}

/** A button on a reminder's notification that opens nothing. Complete: the task is ticked as a tap on its ring ticks it. The others: see [Reminders.snooze] and [Reminders.move]. */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val which = intent.getStringExtra(Reminders.EXTRA_BUTTON).orEmpty()
        val prefs = Prefs(context)
        if (which == NotifButtons.SNOOZE) return Reminders.snooze(context, intent, System.currentTimeMillis() + prefs.snoozeMinutes * 60_000L)
        NotifButtons.day(which, LocalDate.now(), prefs.weekend)?.let { day ->
            // Held until the change is sent or kept.
            val held = goAsync()
            return Reminders.move(context, intent, day) { held.finish() }
        }
        if (which != NotifButtons.COMPLETE) return
        val id = intent.getStringExtra(Reminders.EXTRA_TASK) ?: return
        Reminders.cancel(context, intent)
        // Held until the tick is sent, or kept for the job when it cannot be.
        val held = goAsync()
        Tick.task(context.applicationContext, id, unlisted = true) { held.finish() }
    }
}

/**
 * A change to a task made here: shown at once in the cache and on the widgets, then sent; kept
 * ([Edit]) for the next refresh when the server cannot be reached.
 */
object Edits {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** A due date given to a task brings the account's default reminder with it, as in the app. */
    fun path(id: String, patch: JSONObject): String =
        "/tasks/" + java.net.URLEncoder.encode(id, "UTF-8") + if (patch.has("due") && !patch.isNull("due")) "?default_reminder=true" else ""

    /** [day] and [time] on this phone's clock, for a task that had [before]: a time fixed to a zone stays in that zone. */
    fun due(before: Due?, day: LocalDate, time: LocalTime?, zone: ZoneId): Due {
        if (before?.tz != null && time != null) try {
            val z = LocalDateTime.of(day, time).atZone(zone).withZoneSameInstant(ZoneId.of(before.tz))
            return Due(z.toLocalDate().toString(), "%02d:%02d".format(z.hour, z.minute), before.tz)
        } catch (e: Exception) {
        }
        return Due(day.toString(), time?.let { "%02d:%02d".format(it.hour, it.minute) }, null)
    }

    fun dueJson(d: Due?): Any = if (d == null) JSONObject.NULL else JSONObject().put("date", d.date).apply {
        if (d.time != null) put("time", d.time)
        if (d.time != null && d.tz != null) put("tz", d.tz)
    }

    /** The task as it is after [local], or null when no list here holds it (the change is sent all the same). [done] runs once it is sent or kept. */
    fun change(context: Context, id: String, patch: JSONObject, done: () -> Unit = {}, local: (Task) -> Task): Task? {
        val app = context.applicationContext
        val was = Store.snapshot(app)?.task(id)
        YapLog.changed(app, id, was, patch)
        val now = was?.let(local)?.let { it.copy(inbox = it.projectId == null && it.due == null && it.start == null && it.parentId == null) }
        if (now != null) {
            Store.replaceTask(app, now)
            TodayWidget.redrawAll(app)
        }
        send(app, id, patch, done)
        return now
    }

    private fun say(app: Context, words: CharSequence) = main.post { Toast.makeText(app, words, Toast.LENGTH_LONG).show() }

    private fun send(app: Context, id: String, patch: JSONObject, done: () -> Unit) {
        val api = Prefs(app).api() ?: return done()
        val edit = Edit(id, patch, System.currentTimeMillis())
        val keep = {
            Store.addEdit(app, edit)
            say(app, app.getString(R.string.edit_kept))
            SyncJob.soon(app)
        }
        if (app.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) {
            keep()
            return done()
        }
        io.execute {
            try {
                api.patch(path(id, patch), patch)
                Sync.runAsync(app)
            } catch (e: ApiException) {
                // A token or server problem can pass: kept, as without a network.
                if (e.status == 401 || e.status == 429 || e.status >= 500 || e.code == "insufficient_scope") return@execute keep()
                // Refused: say why, and let a refresh put back what the server has.
                say(app, e.message ?: "HTTP ${e.status}")
                Sync.runAsync(app)
            } catch (e: IOException) {
                keep()
            } finally {
                done()
            }
        }
    }
}
