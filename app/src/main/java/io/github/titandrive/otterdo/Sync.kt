package io.github.titandrive.otterdo

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * One refresh: send the completions ticked on the widget and the tasks typed while the server was
 * out of reach, then fetch the tasks, projects and labels and redraw. Serialised, so a tick is never sent twice by two refreshes that overlap.
 */
object Sync {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor()

    /** A refresh the user asked for is running: the widget shows a spinner in place of the refresh button. */
    @Volatile var busy = false

    /** Nothing waits to be sent and the last refresh is seconds old: a queued job has nothing left to do. */
    fun fresh(context: Context): Boolean =
        Store.pending(context).isEmpty() && Habits.taps(context).isEmpty() && !Habits.wanted(context) && Store.adds(context).none { it.refused == null && !it.held() } && Store.edits(context).isEmpty() && System.currentTimeMillis() - Prefs(context).lastSync in 0 until 30_000

    /** How the word on a task the server would not take begins. */
    const val REFUSED = "The server refused a task"

    /** What became of a task sent from the phone: its [id] on the server, and what could not be saved with it. */
    class Sent(val id: String?, val warning: String?)

    /** Is told, on the refresh's thread, of each waiting task by its key as soon as the server has it: quick add's pane, while it is open. */
    @Volatile var onSent: ((String, Sent) -> Unit)? = null

    /** When the newest refresh began, unix ms: one that began after a change was announced already has it. */
    @Volatile var lastStarted = 0L

    /** Null on success, otherwise why it failed, in words for the widget. */
    fun run(context: Context): String? = synchronized(lock) {
        lastStarted = System.currentTimeMillis()
        val app = context.applicationContext
        val prefs = Prefs(app)
        val api = prefs.api()
        var refused: String? = null
        val error = if (api == null) "Open the app to connect to your OpenTodo server." else try {
            push(app, api)
            sendEdits(app, api)
            Habits.send(app, api)
            refused = sendAdds(app, api)
            val me = api.get("/me")
            if (me.optJSONObject("encryption")?.optBoolean("enabled", false) == true) {
                "This account is end-to-end encrypted; the widget cannot read its tasks."
            } else {
                prefs.keepSteps = me.optBoolean("keep_open_subtasks", false)
                me.optJSONObject("user")?.let { u ->
                    prefs.userId = u.str("id")
                    prefs.userName = u.str("name") ?: u.str("email")
                }
                val tasks = api.list("tasks")
                val snapshot = Snapshot.fromServer(System.currentTimeMillis(), tasks, api.list("projects"), api.list("labels"), api.list("reminders"))
                // Only the "all done" screen wants it: a server that will not say does not fail the refresh.
                try {
                    val since = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    prefs.lastFinished = AllDone.newest(api.list("tasks?completed_after=$since", "tasks"), since, prefs.userId)
                } catch (e: ApiException) {
                    android.util.Log.i("Otterdo", "finished today: HTTP ${e.status}")
                }
                // Without the widget too, where one is to ask how it went when its task is ticked.
                if (HabitWidget.placed(app) || (0 until tasks.length()).any { tasks.optJSONObject(it)?.optBoolean("habit_ask_note") == true }) try {
                    Habits.fetch(app, api, tasks, snapshot.projects)
                } catch (e: ApiException) {
                    // A server without habits; the tasks are there all the same.
                    android.util.Log.i("Otterdo", "habits: HTTP ${e.status}")
                }
                if (IssueWidget.placed(app)) try {
                    IssueRepos.refresh(prefs, api)
                } catch (e: ApiException) {
                    // Switched off on the server; the issues there are stay.
                    android.util.Log.i("Otterdo", "issues: repositories not read (${e.status} ${e.code})")
                    prefs.issueReposAt = System.currentTimeMillis()
                }
                Store.save(app, snapshot)
                prefs.lastSync = snapshot.fetchedAt
                null
            }
        } catch (e: ApiException) {
            when {
                e.status == 401 -> "The server refused the API token. Open the app to enter a new one."
                e.code == "insufficient_scope" -> "The API token is read-only; create one with full access to tick tasks."
                else -> e.message ?: "HTTP ${e.status}"
            }
        } catch (e: IOException) {
            "Can't reach the server (${e.javaClass.simpleName.removeSuffix("Exception")})."
        } catch (e: Exception) {
            "Refresh failed: ${e.message ?: e.javaClass.simpleName}"
        }
        prefs.lastError = error ?: refused
        busy = false
        TodayWidget.redrawAll(app)
        Reminders.arm(app)
        // After the widget is drawn, which does not wait for it: only the menus show the names.
        if (error == null && api != null) try {
            Priorities.refresh(prefs, api)
        } catch (e: Exception) {
            android.util.Log.i("Otterdo", "priorities: names not read (${(e as? ApiException)?.status ?: e.javaClass.simpleName})")
        }
        // This run may have used up the job that was to send a tick still held.
        if (Store.pending(app).any { it.held() } || Habits.taps(app).any { it.held() }) SyncJob.soon(app, Tick.HOLD_MS + 1_000)
        // Or the one that was to send a task quick add still holds.
        else if (Store.adds(app).any { it.held() }) SyncJob.soon(app, Add.HOLD_MS + 1_000)
        error
    }

    /**
     * For the "as soon as possible" job: waits for a refresh already under way in this process, then
     * refreshes only if something is still waiting to be sent or the data is not seconds old.
     */
    fun runIfStale(context: Context, done: () -> Unit) {
        val app = context.applicationContext
        executor.execute {
            try { if (!fresh(app)) run(app) } finally { done() }
        }
    }

    /** A refresh on a background thread of this process; [done] runs after it, on that thread. */
    fun runAsync(context: Context, done: (() -> Unit)? = null) {
        val app = context.applicationContext
        executor.execute {
            try { run(app) } finally { done?.invoke() }
        }
    }

    /**
     * Sends each waiting completion once. A repeating task is completed by its occurrence date, which
     * the server applies at most once per date; where that route does not apply (a rule that repeats
     * after completion) the task is read first and completed only if it still has the date it was
     * ticked with, so a retry after a lost answer never completes the next occurrence too.
     * A network failure leaves the rest waiting and ends the refresh.
     */
    private fun push(context: Context, api: Api) {
        val refused = HashSet<String>()
        for (p in Store.pending(context)) {
            if (p.along in refused) continue
            // Crossed out, and may yet be taken back.
            if (p.held()) continue
            try {
                val done = JSONObject().put("completed_at", p.at)
                if (p.recurring && Habits.caughtUp(context, api, p)) {
                    // A habit, for today.
                } else if (p.recurring && p.occurrence != null) {
                    try {
                        api.post("/tasks/${enc(p.id)}/occurrences/${p.occurrence}/complete", done)
                    } catch (e: ApiException) {
                        if (e.status != 400) throw e
                        val now = api.get("/tasks/${enc(p.id)}")
                        val still = now.isNull("completed_at") && now.optJSONObject("due")?.str("date") == p.occurrence
                        if (still) api.patch("/tasks/${enc(p.id)}", done)
                    }
                } else {
                    api.patch("/tasks/${enc(p.id)}", done)
                }
                Habits.ticked(context, p.id)
                Store.removePending(context, p.id)
            } catch (e: ApiException) {
                // The server said no (gone, forbidden, read-only token): the tick is dropped and the task shows again.
                if (e.status in 400..499 && e.status != 401) {
                    Store.dropPending(context, p.id)
                    refused.add(p.id)
                }
                if (e.status == 401 || e.status >= 500 || e.code == "insufficient_scope") throw e
            }
        }
    }

    /**
     * Sends the changes made in a task's pane while the server was out of reach, oldest first. One
     * the server refuses (the task is gone, a label is) is dropped, and the fetch that follows shows
     * the task as the server has it.
     */
    private fun sendEdits(context: Context, api: Api) {
        for (e in Store.edits(context)) {
            try {
                api.patch(Edits.path(e.id, e.patch), e.patch)
            } catch (x: ApiException) {
                if (x.status == 401 || x.status == 429 || x.status >= 500 || x.code == "insufficient_scope") throw x
            }
            Store.removeEdit(context, e)
        }
    }

    /**
     * Sends the tasks that were typed while the server was out of reach, oldest first. Each goes
     * under the key it was first tried with, so one the server did get that time is not added twice.
     * A task the server refuses as it was read is sent as its line alone, so it is not lost to a
     * project or label that has gone since; refused even so, it stays, marked, and is named in the answer.
     * A network failure, a refused token or a server error leaves the rest waiting and ends the refresh.
     */
    private fun sendAdds(context: Context, api: Api): String? {
        fun stops(e: ApiException) = e.status == 401 || e.status == 429 || e.status >= 500 || e.code == "insufficient_scope"
        var refused: String? = null
        while (true) {
            // Read again each time: sending a task gives its waiting sub-tasks their parent.
            val next = Store.adds(context).firstOrNull { it.refused == null && !it.held() } ?: break
            // A parent that was refused is not coming: its sub-tasks are kept as tasks.
            val add = if (next.parent?.startsWith(Add.ID) == true) next.under(null) else next
            var made: String? = null
            var warning: String? = null
            val adopt = { id: String -> made = id; Store.adopt(context, add.key, id); YapLog.sent(context, add.key, id) }
            try {
                warning = add.send(api, adopt)
            } catch (e: ApiException) {
                if (stops(e)) throw e
                try {
                    add.plain().send(api, adopt)
                } catch (again: ApiException) {
                    if (stops(again)) throw again
                    // The task it was to go under was deleted meanwhile: better by itself than not at all.
                    if (add.parent != null) try {
                        add.alone().send(api, adopt)
                        Store.removeAdd(context, add.key)
                        continue
                    } catch (last: ApiException) {
                        if (stops(last)) throw last
                    }
                    val why = again.message ?: "HTTP ${again.status}"
                    refused = "$REFUSED ($why): ${add.line.take(60)}"
                    Store.refuse(context, add.key, why)
                    continue
                }
            }
            // On the lists under its own id until the fetch that follows brings it, so it does not blink out in between.
            made?.let { Store.replaceTask(context, add.task().copy(id = it)) }
            Store.removeAdd(context, add.key)
            if (made != null) onSent?.invoke(add.key, Sent(made, warning))
        }
        return refused
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}

/** Background refreshes through the platform's JobScheduler: a periodic one, and one "as soon as possible". */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == NOW) Sync.runIfStale(this) { jobFinished(params, false) }
        else Sync.runAsync(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        private const val PERIODIC = 1
        private const val NOW = 2

        /** The repeating refresh, kept across reboots; called again when the interval changes. */
        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java)
            val minutes = Prefs(context).intervalMinutes.toLong()
            val existing = js.getPendingJob(PERIODIC)
            if (existing != null && existing.intervalMillis == minutes * 60_000) return
            js.schedule(
                JobInfo.Builder(PERIODIC, ComponentName(context, SyncJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(minutes * 60_000)
                    .setPersisted(true)
                    .build(),
            )
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(PERIODIC)

        /** A refresh as soon as there is a network, for when this process may not live long enough to do it itself. */
        /** With [after], not before that many ms: a tick that is held first. */
        fun soon(context: Context, after: Long = 0) {
            if (after > 0) {
                context.getSystemService(JobScheduler::class.java).schedule(
                    JobInfo.Builder(NOW, ComponentName(context, SyncJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(after).build(),
                )
                return
            }
            val b = JobInfo.Builder(NOW, ComponentName(context, SyncJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) b.setExpedited(true) else b.setOverrideDeadline(0)
            val js = context.getSystemService(JobScheduler::class.java)
            // The expedited quota can run out; an ordinary job then does the same a little later.
            if (js.schedule(b.build()) != JobScheduler.RESULT_SUCCESS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                js.schedule(JobInfo.Builder(NOW, ComponentName(context, SyncJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
            }
        }
    }
}
