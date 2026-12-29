package io.github.titandrive.otterdo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import org.json.JSONArray

/**
 * A notification for each issue that is new since the last refresh. OpenTodo asks the tracker at its
 * own rounds, so one comes as soon as this app hears of the task made of it. A tap opens the issue.
 */
object IssueNews {
    private const val CHANNEL = "issues"
    private const val PREFIX = "i:"
    private const val MANY = "many"
    /** More than this at once are told in one notification. */
    private const val EACH = 4
    private const val KEPT = 3000

    private fun file(context: Context) = File(context.filesDir, "issues.json")

    fun key(i: Issue): String = i.provider.orEmpty() + " " + i.ref

    /**
     * Which of [open] to tell of, given those [seen] before, and what is seen after. Null: the first look, which
     * tells of nothing. Neither does a repository not seen before that comes with several: it was just connected.
     * One that was closed and is open again was seen.
     */
    fun plan(seen: List<String>?, open: List<IssueWidget.Row>): Pair<List<IssueWidget.Row>, List<String>> {
        val was = seen.orEmpty().toHashSet()
        val fresh = open.filter { key(it.issue) !in was }.distinctBy { key(it.issue) }
        val after = (seen.orEmpty() + fresh.map { key(it.issue) }).takeLast(maxOf(KEPT, open.size))
        if (seen == null) return emptyList<IssueWidget.Row>() to after
        fun place(k: String) = k.substringBefore(' ') to Issue(k.substringAfter(' '), null, k.substringBefore(' ').ifEmpty { null }).repo
        val places = was.mapTo(HashSet()) { place(it) }
        val news = fresh.groupBy { place(key(it.issue)) }.filter { (at, own) -> at in places || own.size == 1 }.values.flatten()
        return news.sortedBy { it.issue.order } to after
    }

    /** Tells of the new ones and takes away the notifications of those closed or ticked. Run with [Reminders.arm]. */
    fun check(context: Context): Unit = synchronized(this) {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.issues_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = IssueWidget.all(app)?.filter { !it.done } ?: return
        val f = file(app)
        val seen = if (!f.exists()) null else try {
            JSONArray(f.readText()).let { a -> (0 until a.length()).map { a.getString(it) } }
        } catch (e: Exception) {
            null
        }
        val (news, after) = plan(seen, open)
        // Kept while it is switched off too, so switching it on does not bring what is old by then.
        if (after != seen) {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(JSONArray(after).toString())
            tmp.renameTo(f)
        }
        val prefs = Prefs(app)
        val on = prefs.notify && prefs.notifyIssues && manager.areNotificationsEnabled()
        val there = open.mapTo(HashSet()) { PREFIX + it.id }
        try {
            for (n in manager.activeNotifications) {
                val tag = n.tag?.takeIf { it.startsWith(PREFIX) } ?: continue
                if (!on || (tag != PREFIX + MANY && tag !in there)) manager.cancel(tag, n.id)
            }
            if (!on || news.isEmpty()) return
            if (news.size > EACH) {
                manager.notify(PREFIX + MANY, 0, many(app, news))
            } else {
                val names = Issue.names(open.map { it.issue.repo })
                for (r in news) manager.notify(PREFIX + r.id, 0, one(app, r, names[r.issue.repo] ?: r.issue.repo))
            }
            Log.i("Otterdo", "issues: told of ${news.size}")
        } catch (e: Exception) {
            Log.w("Otterdo", "issues: not shown (${e.javaClass.simpleName})")
        }
    }

    fun clear(context: Context) {
        file(context).delete()
        val manager = context.getSystemService(NotificationManager::class.java)
        try { manager.activeNotifications.filter { it.tag?.startsWith(PREFIX) == true }.forEach { manager.cancel(it.tag, it.id) } } catch (e: Exception) {}
    }

    private fun base(app: Context): Notification.Builder = Notification.Builder(app, CHANNEL)
        .setSmallIcon(R.drawable.ic_otter_face)
        .setColor(app.getColor(R.color.mauve))
        .setShowWhen(true)
        .setAutoCancel(true)

    private fun one(app: Context, r: IssueWidget.Row, repo: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = r.issue.url?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
            // Without an address it opens as the task it is.
            ?: Intent(app, TaskActivity::class.java).setData(Uri.parse("open:" + Uri.encode(r.id))).putExtra(TaskActivity.ID, r.id)
        return base(app)
            // The issue's own title goes below, where a long one can be opened up.
            .setContentTitle(app.getString(R.string.issues_new, if (r.issue.number.startsWith("#")) "$repo ${r.issue.number}" else r.issue.number))
            .setContentText(r.title)
            .setStyle(Notification.BigTextStyle().bigText(r.title))
            .setContentIntent(PendingIntent.getActivity(app, 40, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags))
            .build()
    }

    private fun many(app: Context, news: List<IssueWidget.Row>): Notification {
        val lines = Notification.InboxStyle()
        news.takeLast(6).reversed().forEach { lines.addLine(it.issue.number + " " + it.title) }
        return base(app)
            .setContentTitle(app.getString(R.string.issues_new_many, news.size))
            .setContentText(news.map { it.issue.repo.substringAfterLast('/') }.distinct().joinToString(", "))
            .setStyle(lines)
            .setContentIntent(RowAction.app(app, IssueWidget.path(news)))
            .build()
    }
}
