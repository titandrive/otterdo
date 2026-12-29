package io.github.titandrive.otterdo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/** The widgets of this app: the refresh job runs while any of them is on a home screen, or notifications are on, which come from it too. */
object Widgets {
    enum class Kind { TASKS, HABITS, ISSUES }

    /** The looks there are beside the app's: one for each habits and issues widget. */
    fun looks(context: Context): List<Prefs> = listOf(HabitWidget::class.java, IssueWidget::class.java)
        .flatMap { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, it)).toList() }.map { Prefs(Look.of(context, it)) }

    /** Which of them the widget [id] is; the main one when Android does not know it. */
    fun kind(context: Context, id: Int): Kind = when (AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider?.className) {
        HabitWidget::class.java.name -> Kind.HABITS
        IssueWidget::class.java.name -> Kind.ISSUES
        else -> Kind.TASKS
    }

    fun placed(context: Context): Boolean = TodayWidget.placed(context) || HabitWidget.placed(context) || IssueWidget.placed(context)

    /**
     * The phone started or the app was updated. Android tells each widget and [LiveStarter], but can drop some
     * of those messages during an update; so whichever comes does it all: every widget, the refresh, the alarms.
     */
    fun back(context: Context) {
        // Each has its own look from the start, before the app's is changed.
        looks(context)
        TodayWidget.redrawAll(context)
        SyncJob.schedule(context)
        Reminders.arm(context)
        Live.apply(context)
    }

    /** The last widget may have gone: stops the refresh job if nothing else needs it. */
    fun gone(context: Context) {
        val prefs = Prefs(context)
        if (!placed(context) && !(prefs.configured && prefs.notify)) SyncJob.cancel(context)
    }
}

/** The repositories connected in OpenTodo, those without an open issue too: what there is to pick from. */
object IssueRepos {
    private const val EVERY_MS = 3_600_000L
    /** The trackers whose issues are named after what the connection lists; a board's id says nothing. */
    private val NAMED = setOf("github", "gitlab", "gitea", "jira", "linear")

    /** One to pick: [id] is its name in lower case, as trackers do not tell those apart. */
    data class Repo(val id: String, val repo: String, val provider: String?)

    fun id(repo: String): String = repo.lowercase()

    /** Those the answer of `GET /issues/connections` names, of the connections that are on. */
    fun parse(connections: org.json.JSONArray): List<Repo> = (0 until connections.length()).mapNotNull { connections.optJSONObject(it) }
        .filter { it.optBoolean("enabled") && it.str("provider") in NAMED }
        .flatMap { c ->
            val names = c.optJSONObject("filter")?.optJSONArray("repositories")
            (0 until (names?.length() ?: 0)).mapNotNull { names!!.optString(it).trim().ifEmpty { null } }.map { Repo(id(it), it, c.str("provider")) }
        }.distinctBy { it.id }

    fun keep(prefs: Prefs, connections: org.json.JSONArray) {
        val found = parse(connections)
        prefs.issueRepos = org.json.JSONArray(found.map { org.json.JSONObject().put("repo", it.repo).put("provider", it.provider) }).toString()
        prefs.issueReposAt = System.currentTimeMillis()
        val scopes = (0 until connections.length()).mapNotNull { connections.optJSONObject(it)?.optJSONObject("filter") }.map { f -> "${f.str("scope")} with ${f.optJSONArray("labels")?.length() ?: 0} labels" }
        android.util.Log.i("Otterdo", "issues: ${connections.length()} connections, ${found.size} repositories, scope $scopes")
    }

    /** With a refresh, once an hour. */
    fun refresh(prefs: Prefs, api: Api) {
        if (System.currentTimeMillis() - prefs.issueReposAt !in 0 until EVERY_MS) keep(prefs, api.list("issues/connections", "connections"))
    }

    /** All there is to pick from: those with open issues and the connected ones, by name. */
    fun all(context: Context): List<Pair<Repo, String>> {
        val kept = try {
            org.json.JSONArray(Prefs(context).issueRepos).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o -> o.str("repo")?.let { Repo(id(it), it, o.str("provider")) } } }
        } catch (e: Exception) {
            emptyList()
        }
        return named(IssueWidget.all(context).orEmpty().map { Repo(id(it.issue.repo), it.issue.repo, it.issue.provider) } + kept)
    }

    fun named(repos: List<Repo>): List<Pair<Repo, String>> {
        val all = repos.distinctBy { it.id }
        val names = Issue.names(all.map { it.repo })
        return all.map { it to names.getValue(it.repo) }.sortedBy { it.second.lowercase() }
    }
}

/** Has the server ask GitHub (and what else is connected) for issues now, not at its next round. */
object IssueCheck {
    /** Longer than any check takes: one that a killed process left behind is over. */
    private const val GIVE_UP_MS = 120_000L
    private const val SAY_MS = 5_000L

    @Volatile private var since = 0L
    @Volatile private var said: Pair<Int, Long>? = null

    fun running(): Boolean = since != 0L && System.currentTimeMillis() - since < GIVE_UP_MS

    /** What went wrong with the last one, for a moment after it. */
    fun problem(): Int? = said?.takeIf { System.currentTimeMillis() - it.second < SAY_MS }?.first

    fun start(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val token = prefs.token
        if (!prefs.configured || token == null || running()) return
        since = System.currentTimeMillis()
        said = null
        IssueWidget.redrawAll(app)
        Thread {
            val problem = try {
                ask(prefs, Api(prefs.server, token))
            } catch (e: Exception) {
                android.util.Log.i("Otterdo", "issues: not checked (${(e as? ApiException)?.let { "${it.status} ${it.code}" } ?: e.javaClass.simpleName})")
                problem(e)
            }
            // The new issues are tasks on the server now.
            Sync.runAsync(app) {
                since = 0
                if (problem != null) {
                    said = problem to System.currentTimeMillis()
                    Handler(Looper.getMainLooper()).postDelayed({ IssueWidget.redrawAll(app) }, SAY_MS + 50)
                }
                IssueWidget.redrawAll(app)
            }
        }.start()
    }

    private fun problem(e: Exception): Int = when {
        e !is ApiException -> R.string.issues_offline
        e.status == 429 || e.code == "provider_rate_limited" -> R.string.issues_limit
        e.code == "issues_disabled" -> R.string.issues_none_connected
        else -> R.string.issues_failed
    }

    /** Every connection that is on; the first thing that went wrong, or null. One that fails does not keep the others from being asked. */
    private fun ask(prefs: Prefs, api: Api): Int? {
        val all = api.list("issues/connections", "connections")
        IssueRepos.keep(prefs, all)
        val on = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter { it.optBoolean("enabled") }
        if (on.isEmpty()) return R.string.issues_none_connected
        return on.mapNotNull { c ->
            try {
                val answer = api.post("/issues/connections/${c.str("id")}/sync", null)
                android.util.Log.i("Otterdo", "issues: checked, ok ${answer.optBoolean("ok")} ${answer.str("reason").orEmpty()}")
                if (answer.optBoolean("ok")) null else if (answer.str("reason") == "provider_rate_limited") R.string.issues_limit else R.string.issues_failed
            } catch (e: Exception) {
                android.util.Log.i("Otterdo", "issues: not checked (${(e as? ApiException)?.let { "${it.status} ${it.code}" } ?: e.javaClass.simpleName})")
                problem(e)
            }
        }.firstOrNull()
    }
}

/**
 * The issues widget: the open issues OpenTodo made tasks of, under their repositories. A tap on an
 * issue opens it where it is tracked, a tap on its circle ticks the task, which leaves the issue open.
 */
class IssueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.back(context)
    }

    override fun onEnabled(context: Context) {
        SyncJob.schedule(context)
        if (Prefs(context).configured) SyncJob.soon(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) = draw(context, manager, intArrayOf(id))

    override fun onDisabled(context: Context) {
        Widgets.gone(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = Prefs(context)
        ids.forEach { prefs.forgetView(it) }
    }

    companion object {
        private fun ids(context: Context, manager: AppWidgetManager): IntArray = manager.getAppWidgetIds(ComponentName(context, IssueWidget::class.java))

        fun placed(context: Context): Boolean = ids(context, AppWidgetManager.getInstance(context)).isNotEmpty()

        fun redrawAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = ids(context, manager)
            if (ids.isNotEmpty()) draw(context, manager, ids)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) manager.updateAppWidget(id, frame(context, id))
            manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
        }

        /** Every open issue, those ticked a moment ago crossed out; null before a first read. */
        fun all(context: Context): List<Row>? {
            val snapshot = Store.snapshot(context) ?: return null
            val (held, gone) = Store.pending(context).partition { it.held() }
            val hidden = gone.mapTo(HashSet()) { it.id }
            val crossed = held.mapTo(HashSet()) { it.id }
            return snapshot.tasks.filter { it.issue != null && it.id !in hidden && snapshot.projects[it.projectId]?.archived != true }.map { Row(it.id, it.title, it.issue!!, it.projectId, it.id in crossed) }
        }

        /** Those of the repositories the widget [id] is set to show. */
        fun shown(context: Context, id: Int): List<Row>? = Prefs(context).hidden(id).mapTo(HashSet()) { IssueRepos.id(it) }.let { hidden -> all(context)?.filter { IssueRepos.id(it.issue.repo) !in hidden } }

        /** The widget; for the [preview] in Settings without its list, which that fills itself. */
        fun frame(base: Context, id: Int, width: Int = TodayWidget.width(base, id), preview: Boolean = false): RemoteViews {
            val context = Look.of(base, id)
            val prefs = Prefs(context)
            val pen = Pen(context)
            val rows = shown(context, id)
            val left = rows != null && rows.isEmpty() && !all(context).isNullOrEmpty()
            val v = RemoteViews(context.packageName, if (pen.draws) R.layout.widget_issues_drawn else R.layout.widget_issues)
            back(context, v, prefs.opacity)
            v.header(prefs.headerHidden(id))
            for (icon in listOf(R.id.chevron, R.id.open)) v.tint(context, icon, R.color.mauve)
            v.tint(context, R.id.refresh, if (IssueCheck.running()) R.color.muted else R.color.mauve)
            pen.write(v, R.id.title, context.getString(R.string.issues), R.color.mauve, 17f, pen.px(150f))
            val problem = IssueCheck.problem()
            val count = rows.orEmpty().count { !it.done }
            val said = when {
                IssueCheck.running() -> context.getString(R.string.issues_checking)
                problem != null -> context.getString(problem)
                count == 0 -> ""
                else -> context.getString(R.string.issues_count, count)
            }
            pen.count(v, width, context.getString(R.string.issues), pen.px(150f), pen.px(98f), said)

            val some = !rows.isNullOrEmpty()
            v.setViewVisibility(R.id.list, if (some) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.empty_text, if (some) View.GONE else View.VISIBLE)
            if (!preview) {
                val list = Intent(context, IssuesService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                list.data = Uri.parse(list.toUri(Intent.URI_INTENT_SCHEME))
                v.setRemoteAdapter(R.id.list, list)
                v.setPendingIntentTemplate(R.id.list, RowAction.template(context))
            }
            pen.write(
                v, R.id.empty_text,
                when {
                    !prefs.configured -> context.getString(R.string.not_set_up)
                    rows == null -> prefs.lastError ?: context.getString(R.string.issues_loading)
                    left -> context.getString(R.string.issues_hidden)
                    else -> context.getString(R.string.empty_issues)
                },
                R.color.subtext1, 12.5f, width - pen.px(48f), lines = 6, center = true,
            )
            val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val menu = Intent(context, MenuActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(MenuActivity.ISSUES, true).setData(Uri.parse("widget:$id"))
            val choose = PendingIntent.getActivity(context, 2, menu, immutable)
            val page = RowAction.app(context, path(rows.orEmpty()))
            v.setOnClickPendingIntent(R.id.heading, choose)
            v.setOnClickPendingIntent(R.id.open, page)
            v.setOnClickPendingIntent(R.id.refresh, RowAction.checkIssues(context))
            v.setOnClickPendingIntent(R.id.empty_text, if (!prefs.configured) PendingIntent.getActivity(context, 1, Intent(context, SettingsActivity::class.java), immutable) else if (left) choose else page)
            return v
        }

        /** Where the issues are in OpenTodo: the project they are all in, or the projects. */
        fun path(rows: List<Row>): String = rows.map { it.projectId }.distinct().singleOrNull()?.let { "/project/" + Uri.encode(it) } ?: "/projects"

        fun line(context: Context, line: Line, width: Int, first: Boolean): RemoteViews {
            val pen = Pen(context)
            return when (line) {
                is Line.Repo -> RemoteViews(context.packageName, if (pen.draws) R.layout.widget_part_drawn else R.layout.widget_part).also { v ->
                    v.setViewPadding(R.id.part, 0, if (first) 0 else pen.px(6f), pen.px(13.2f), pen.px(1f))
                    v.setImageViewResource(R.id.part_icon, if (line.provider == "github") R.drawable.ic_github else R.drawable.ic_repo)
                    v.tint(context, R.id.part_icon, R.color.muted)
                    pen.write(v, R.id.part_text, line.name, R.color.subtext0, 12.45f, width - pen.px(48f + 13.2f))
                }
                is Line.One -> RemoteViews(context.packageName, if (pen.draws) R.layout.widget_issue_drawn else R.layout.widget_issue).also { v ->
                    val r = line.row
                    val room = width - pen.px(48f + 13.2f)
                    v.setImageViewResource(R.id.ring, if (r.done) R.drawable.ic_ring_done else R.drawable.ic_issue)
                    v.tint(context, R.id.ring, if (r.done) R.color.muted else R.color.green)
                    v.setContentDescription(R.id.check, context.getString(if (r.done) R.string.habit_undo else R.string.issue_done, r.title))
                    v.setOnClickFillInIntent(R.id.check, RowAction.fillComplete(r.id))
                    // One without an address opens as the task it is.
                    v.setOnClickFillInIntent(R.id.open, r.issue.url?.let { RowAction.fillWeb(it) } ?: RowAction.fillOpen(r.id))
                    pen.write(v, R.id.issue_title, r.title, if (r.done) R.color.muted else R.color.text, 13.75f, room, lines = 2, struck = r.done)
                    pen.write(v, R.id.issue_number, r.issue.number, R.color.subtext1, 12.45f, room)
                }
            }
        }
    }

    data class Row(val id: String, val title: String, val issue: Issue, val projectId: String?, val done: Boolean = false)

    /** A line of the list: a repository's name, or an issue of it. */
    sealed interface Line {
        data class Repo(val name: String, val provider: String?) : Line
        data class One(val row: Row) : Line

        companion object {
            fun of(rows: List<Row>): List<Line> {
                val names = Issue.names(rows.map { it.issue.repo })
                return rows.groupBy { it.issue.repo }.toSortedMap(compareBy({ names[it]?.lowercase() }, { it })).flatMap { (repo, own) ->
                    listOf(Repo(names.getValue(repo), own.first().issue.provider)) + own.sortedWith(compareByDescending<Row> { it.issue.order }.thenBy { it.id }).map { One(it) }
                }
            }
        }
    }
}

class IssuesService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        IssuesFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))
}

/** The issues, read from the cache each time the launcher is told the data changed. */
class IssuesFactory(private val context: Context, private val widget: Int) : RemoteViewsService.RemoteViewsFactory {
    private var lines: List<IssueWidget.Line> = emptyList()
    private var width = 0

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        width = TodayWidget.width(context, widget)
        // A list in a launcher is not for hundreds.
        lines = IssueWidget.Line.of(IssueWidget.shown(context, widget).orEmpty()).take(150)
    }

    override fun getCount(): Int = lines.size
    override fun getItemId(position: Int): Long = when (val l = lines.getOrNull(position)) {
        is IssueWidget.Line.Repo -> "repo ${l.name}".hashCode().toLong()
        is IssueWidget.Line.One -> l.row.id.hashCode().toLong()
        null -> position.toLong()
    }
    override fun hasStableIds(): Boolean = true
    // A repository and an issue, each with the phone's font and with words drawn as pictures, and the loading row.
    override fun getViewTypeCount(): Int = 5
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)
    override fun getViewAt(position: Int): RemoteViews = lines.getOrNull(position)?.let { IssueWidget.line(Look.of(context, widget), it, width, position == 0) } ?: loadingView
}
