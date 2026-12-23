package local.opentodowidget

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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

    /**
     * The list's template is an activity, since only an activity started by the tap may open another
     * app (a broadcast may not). Mutable so each row fills in its own task.
     */
    fun template(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 10, Intent(context, RowActionActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    /** OpenTodo at [path], by way of this app so that the tap can be felt. */
    fun app(context: Context, path: String): PendingIntent = header(context, 5, APP, path)

    fun refresh(context: Context): PendingIntent = header(context, 4, REFRESH, "")

    private fun header(context: Context, code: Int, kind: String, path: String): PendingIntent = PendingIntent.getActivity(
        // The data Uri keeps one list's path from replacing another's.
        context, code, Intent(context, RowActionActivity::class.java).setData(Uri.parse("header:" + Uri.encode(kind + path))).putExtra(KIND, kind).putExtra(ID, path),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun fillOpen(id: String): Intent = Intent().putExtra(KIND, OPEN).putExtra(ID, id)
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
            Toast.makeText(this, R.string.row_waiting_tap, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        when (RowAction.kind(intent)) {
            RowAction.OPEN -> if (id != null) startActivity(Intent(this, TaskActivity::class.java).putExtra(TaskActivity.ID, id))
            RowAction.COMPLETE -> if (id != null) Tick.task(this, id)
            RowAction.APP -> if (id != null) OpenTodo.open(this, id)
            RowAction.REFRESH -> TodayWidget.refresh(this)
        }
        finish()
    }
}

/** Completing from the widget, a task's pane or a reminder. */
object Tick {
    /** Hides the task at once, remembers the tick, and sends it: now if this process lives, else by the job. */
    /** [unlisted]: tick it even if no list or pane here holds it (a reminder's task without a date). [done] runs when it was sent or given up for now. */
    fun task(context: Context, id: String, unlisted: Boolean = false, done: (() -> Unit)? = null) {
        val snapshot = Store.snapshot(context)
        val task = snapshot?.task(id)
        // A sub-task without a date is not among the listed tasks: it is ticked by its id alone.
        if (snapshot == null || (task == null && !unlisted && snapshot.subs.none { it.id == id })) {
            done?.invoke()
            return
        }
        Haptics.click(context)
        Store.addPending(context, Pending(id, task?.due?.date, task?.recurring == true, System.currentTimeMillis()))
        TodayWidget.redrawAll(context)
        // Its reminder, if one is showing, goes with it.
        Reminders.arm(context)
        Sync.runAsync(context, done)
        SyncJob.soon(context)
    }
}
