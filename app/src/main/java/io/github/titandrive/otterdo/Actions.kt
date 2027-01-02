package io.github.titandrive.otterdo

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/** Opening things in the official OpenTodo app, which this widget sits beside. */
object OpenTodo {
    const val PACKAGE = "app.opentodo"

    /**
     * The app at [path] of its web app (`/today`, `/?task=<id>`): its main activity reads
     * `opentodo-open:<path>`, the link its own widgets and shortcuts use.
     */
    fun intent(path: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("opentodo-open:" + Uri.encode(path)))
        .setClassName(PACKAGE, "$PACKAGE.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun taskPath(id: String): String = "/?task=" + java.net.URLEncoder.encode(id, "UTF-8")

    fun open(context: Context, path: String) {
        try {
            context.startActivity(intent(path))
        } catch (e: Exception) {
            // The link was refused or the app is missing: open the app plainly if it is there.
            val plain = context.packageManager.getLaunchIntentForPackage(PACKAGE)
            if (plain != null) context.startActivity(plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else Toast.makeText(context, R.string.opentodo_missing, Toast.LENGTH_SHORT).show()
        }
    }
}

/** What a tap on a row asks for: the ring completes the task, the rest opens its pane. */
object RowAction {
    private const val KIND = "kind"
    private const val ID = "id"
    const val OPEN = "open"
    const val COMPLETE = "complete"
    /** The header's buttons that open no pane of this app: OpenTodo at the path in [ID], and a refresh. */
    const val APP = "app"
    const val REFRESH = "refresh"
    /** The ring of a habit, in the habits widget. */
    const val HABIT = "habit"
    /** The same in a widget where a tap at the goal clears the day ([Prefs.habitRound]). */
    const val ROUND = "round"
    /** The pane of a habit's last days. */
    const val WEEK = "week"
    /** An issue where it is tracked, at the address in [ID], and a look for new ones. */
    const val WEB = "web"
    const val ISSUES = "issues"
    /** A repository of the issues widget, folded or not, and all its issues or the first few. */
    const val FOLD = "fold"
    const val MORE = "more"

    /**
     * The list's template is an activity, since only an activity started by the tap may open another
     * app (a broadcast may not). Mutable so each row fills in its own task.
     */
    fun template(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 10, Intent(context, RowActionActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    /** OpenTodo at [path], by way of this app so that the tap can be felt. */
    fun app(context: Context, path: String): PendingIntent = header(context, 5, APP, path)

    /** The ring of the habit [id], outside a list. */
    fun habit(context: Context, id: String, round: Boolean): PendingIntent = header(context, 7, if (round) ROUND else HABIT, id)

    /** The pane of the habit [id], outside a list. */
    fun week(context: Context, id: String): PendingIntent = header(context, 8, WEEK, id)

    fun refresh(context: Context): PendingIntent = header(context, 4, REFRESH, "")

    fun checkIssues(context: Context): PendingIntent = header(context, 6, ISSUES, "")

    private fun header(context: Context, code: Int, kind: String, path: String): PendingIntent = PendingIntent.getActivity(
        // The data Uri keeps one list's path from replacing another's.
        context, code, Intent(context, RowActionActivity::class.java).setData(Uri.parse("header:" + Uri.encode(kind + path))).putExtra(KIND, kind).putExtra(ID, path),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun fillOpen(id: String): Intent = Intent().putExtra(KIND, OPEN).putExtra(ID, id)
    fun fillHabit(id: String, round: Boolean): Intent = Intent().putExtra(KIND, if (round) ROUND else HABIT).putExtra(ID, id)
    fun fillWeek(id: String): Intent = Intent().putExtra(KIND, WEEK).putExtra(ID, id)
    fun fillApp(path: String): Intent = Intent().putExtra(KIND, APP).putExtra(ID, path)
    fun fillWeb(url: String): Intent = Intent().putExtra(KIND, WEB).putExtra(ID, url)
    /** [kind] is [FOLD] or [MORE], for the repository [repo] in the widget [widget]. */
    fun fillRepo(kind: String, widget: Int, repo: String): Intent = Intent().putExtra(KIND, kind).putExtra(ID, "$widget $repo")
    fun fillComplete(id: String): Intent = Intent().putExtra(KIND, COMPLETE).putExtra(ID, id)

    fun kind(intent: Intent?): String? = intent?.getStringExtra(KIND)
    fun id(intent: Intent?): String? = intent?.getStringExtra(ID)?.takeIf { it.isNotEmpty() }
}

/** Taps on rows and on the header's own buttons, with no window of its own: it acts and finishes before it would draw. */
class RowActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Haptics.click(this)
        Live.apply(this)
        val id = RowAction.id(intent)
        // A task still waiting to be sent has nothing on the server to open or tick.
        if (id != null && id.startsWith(Add.ID)) {
            val key = id.removePrefix(Add.ID)
            if (Store.adds(this).any { it.key == key && it.refused != null }) startActivity(Haptics.inside(Intent(this, AddActivity::class.java).putExtra(AddActivity.FIX, key)))
            else Toast.makeText(this, R.string.row_waiting_tap, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        when (RowAction.kind(intent)) {
            RowAction.OPEN -> if (id != null) startActivity(Haptics.inside(Intent(this, TaskActivity::class.java).putExtra(TaskActivity.ID, id)))
            // The ring of a task crossed out a moment ago takes that back.
            RowAction.COMPLETE -> if (id != null && !Tick.undo(this, id) && Habits.checkOff(this, id) { Tick.task(this, id) }) startActivity(Haptics.inside(HabitActivity.asking(this, id)))
            RowAction.HABIT, RowAction.ROUND -> if (id != null && Habits.checkIn(this, id, RowAction.kind(intent) == RowAction.ROUND)) startActivity(Haptics.inside(HabitActivity.asking(this, id)))
            RowAction.WEEK -> if (id != null) startActivity(Haptics.inside(Intent(this, HabitActivity::class.java).putExtra(TaskActivity.ID, id)))
            RowAction.APP -> if (id != null) OpenTodo.open(this, id)
            RowAction.WEB -> if (id != null) web(id)
            RowAction.ISSUES -> IssueCheck.start(this)
            RowAction.FOLD, RowAction.MORE -> if (id != null) id.substringBefore(' ').toIntOrNull()?.let { IssueWidget.toggle(this, it, id.substringAfter(' '), RowAction.kind(intent) == RowAction.FOLD) }
            RowAction.REFRESH -> TodayWidget.refresh(this)
        }
        finish()
    }

    private fun web(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }
}

/** Completing from the widget, a task's pane or a reminder. */
object Tick {
    /** How long a ticked task stays, crossed out, to be taken back. */
    const val HOLD_MS = 2_000L

    /**
     * Crosses the task out, and after [HOLD_MS] hides it and sends the tick: by this process if it
     * lives, else by the job. Nothing is sent before, so taking it back ([undo]) leaves no trace,
     * for a repeating task too.
     *
     * Its open sub-tasks go with it ([Snapshot.doneWith]), unless the account keeps them.
     *
     * [unlisted] is for a reminder's Complete: its task may be in no list here (it has no date), and
     * there is no row to take it back on, so it is sent at once. [done] runs when that was tried.
     */
    fun task(context: Context, id: String, unlisted: Boolean = false, done: (() -> Unit)? = null) {
        val snapshot = Store.snapshot(context)
        val task = snapshot?.task(id)
        // A sub-task without a date is not among the listed tasks: it is ticked by its id alone.
        if (snapshot == null || (task == null && !unlisted && snapshot.subs.none { it.id == id })) {
            done?.invoke()
            return
        }
        // Ticked already, and on its way.
        if (Store.pending(context).any { it.id == id }) {
            done?.invoke()
            return
        }
        Haptics.click(context)
        val now = System.currentTimeMillis()
        val until = if (unlisted) 0 else now + HOLD_MS
        val steps = if (Prefs(context).keepSteps) emptyList() else snapshot.doneWith(id)
        Store.addPending(context, listOf(Pending(id, task?.due?.date, task?.recurring == true, now, until)) + steps.map {
            val step = snapshot.task(it)
            Pending(it, step?.due?.date, step?.recurring == true, now, until, along = id)
        })
        TodayWidget.redrawAll(context)
        // Its reminder, if one is showing, goes with it.
        Reminders.arm(context)
        if (unlisted) {
            Sync.runAsync(context, done)
            SyncJob.soon(context)
            return
        }
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            // Taken back meanwhile: nothing to send.
            if (Store.pending(app).any { !it.held() }) {
                TodayWidget.redrawAll(app)
                Sync.runAsync(app)
            }
        }, HOLD_MS + 50)
        SyncJob.soon(app, HOLD_MS + 1_000)
    }

    /** Takes back a tick made less than [HOLD_MS] ago; false when there is none to take back. */
    fun undo(context: Context, id: String): Boolean = drop(context, id).also { if (it) Haptics.click(context) }

    /** The same, unfelt: for a tap that was felt already. */
    fun drop(context: Context, id: String): Boolean {
        if (!Store.takeBack(context, id)) return false
        Habits.unticked(context, id)
        TodayWidget.redrawAll(context)
        Reminders.arm(context)
        return true
    }
}
