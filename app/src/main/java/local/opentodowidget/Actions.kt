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

/** What a tap on a row asks for: the ring completes the task, the rest opens it. */
object RowAction {
    private const val KIND = "kind"
    private const val ID = "id"
    const val OPEN = "open"
    const val COMPLETE = "complete"

    /**
     * The list's template is an activity, since only an activity started by the tap may open another
     * app (a broadcast may not). Mutable so each row fills in its own task.
     */
    fun template(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 10, Intent(context, RowActionActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    fun fillOpen(id: String): Intent = Intent().putExtra(KIND, OPEN).putExtra(ID, id)
    fun fillComplete(id: String): Intent = Intent().putExtra(KIND, COMPLETE).putExtra(ID, id)

    fun kind(intent: Intent?): String? = intent?.getStringExtra(KIND)
    fun id(intent: Intent?): String? = intent?.getStringExtra(ID)?.takeIf { it.isNotEmpty() }
}

/** Row taps, with no window of its own: it acts and finishes before it would draw. */
class RowActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Live.apply(this)
        val id = RowAction.id(intent)
        // A task still waiting to be sent has nothing on the server to open or tick.
        if (id != null && id.startsWith(Add.ID)) {
            Toast.makeText(this, R.string.row_waiting_tap, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        when (RowAction.kind(intent)) {
            RowAction.OPEN -> if (id != null) OpenTodo.open(this, OpenTodo.taskPath(id))
            RowAction.COMPLETE -> if (id != null) complete(id)
        }
        finish()
    }

    /** Hides the row at once, remembers the tick, and sends it: now if this process lives, else by the job. */
    private fun complete(id: String) {
        val task = Store.snapshot(this)?.task(id) ?: return
        Store.addPending(this, Pending(id, task.due?.date, task.recurring, System.currentTimeMillis()))
        TodayWidget.redrawAll(this)
        Sync.runAsync(this)
        SyncJob.soon(this)
    }
}
