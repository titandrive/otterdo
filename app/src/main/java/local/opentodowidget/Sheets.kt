package local.opentodowidget

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** A card at the bottom of the screen over the dimmed home screen; a tap outside it closes. */
abstract class SheetActivity : Activity() {
    protected fun sheet(layout: Int) {
        Live.apply(this)
        setContentView(layout)
        val scrim = findViewById<View>(R.id.scrim)
        scrim.setOnClickListener { finish() }
        // Keep the card above the navigation bar and the keyboard.
        scrim.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            v.setPadding(0, 0, 0, bottom)
            insets
        }
    }
}

/**
 * Quick add over the home screen. The line is read by the server's own quick-add parser, so dates,
 * `#project`, `@label` and `p1` work as in OpenTodo; a line that names no date is due today, since
 * the widget shows Today.
 */
class AddActivity : SheetActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val key = UUID.randomUUID().toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet(R.layout.activity_add)
        val line = findViewById<EditText>(R.id.line)
        line.requestFocus()
        line.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_SEND || enter) { submit(); true } else false
        }
        findViewById<View>(R.id.send).setOnClickListener { submit() }
    }

    private fun submit() {
        val line = findViewById<EditText>(R.id.line)
        val send = findViewById<View>(R.id.send)
        val status = findViewById<TextView>(R.id.status)
        val text = line.text.toString().trim()
        val api = Prefs(this).api()
        if (text.isEmpty() || api == null || !send.isEnabled) return
        send.isEnabled = false
        line.isEnabled = false
        status.visibility = View.VISIBLE
        status.setText(R.string.adding)
        val now = LocalTime.now()
        val today = LocalDate.now().toString()
        io.execute {
            val error = try {
                create(api, text, today, "%02d:%02d".format(now.hour, now.minute))
                null
            } catch (e: ApiException) {
                e.message ?: "HTTP ${e.status}"
            } catch (e: IOException) {
                "Can't reach the server. Nothing was added."
            }
            runOnUiThread {
                if (error == null) {
                    Sync.runAsync(this)
                    SyncJob.soon(this)
                    finish()
                } else {
                    status.text = error
                    send.isEnabled = true
                    line.isEnabled = true
                }
            }
        }
    }

    private fun create(api: Api, line: String, today: String, now: String) {
        var title = line
        var fields = JSONObject()
        try {
            val parsed = api.post("/quick-add/parse", JSONObject().put("line", line).put("today", today).put("now", now))
            parsed.str("title")?.let { title = it }
            fields = parsed.optJSONObject("fields") ?: fields
        } catch (e: ApiException) {
            // A server without the parser, or a line it refuses: the line is the title. A token problem is reported.
            if (e.status == 401 || e.status == 403) throw e
        }
        val body = JSONObject().put("title", title)
        for (k in listOf("due", "deadline", "start", "evening", "day_part", "energy", "project_id", "priority", "estimate_minutes", "recurrence")) {
            if (fields.has(k) && !fields.isNull(k)) body.put(k, fields.get(k))
        }
        fields.optJSONArray("labels")?.let { labels ->
            val ids = JSONArray()
            for (i in 0 until labels.length()) {
                val l = labels.optJSONObject(i) ?: continue
                // A label the line names that does not exist yet is created first, as the app does.
                val id = l.str("id") ?: l.str("name")?.let { api.post("/labels", JSONObject().put("name", it), "$key-label-$i").str("id") }
                if (id != null) ids.put(id)
            }
            if (ids.length() > 0) body.put("labels", ids)
        }
        if (!body.has("due") && !body.has("start") && !body.has("deadline")) body.put("due", JSONObject().put("date", today))
        api.post("/tasks?default_reminder=true", body, key)
    }
}

/** The header's menu: the list in the app, a refresh, the settings, and when the data is from. */
class MenuActivity : SheetActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sheet(R.layout.activity_menu)
        findViewById<View>(R.id.open_today).setOnClickListener { OpenTodo.open(this, "/today"); finish() }
        findViewById<View>(R.id.refresh).setOnClickListener { TodayWidget.refresh(this); finish() }
        findViewById<View>(R.id.settings).setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
            finish()
        }
        findViewById<TextView>(R.id.status).text = Status.line(this)
    }
}

/** When the tasks were last fetched and whether the last try failed, in one line. */
object Status {
    fun line(context: android.content.Context): String {
        val prefs = Prefs(context)
        if (!prefs.configured) return context.getString(R.string.status_never)
        val at = prefs.lastSync
        val fetched = if (at == 0L) "Not refreshed yet." else {
            val d = Date(at)
            "Last refreshed " + DateFormat.getMediumDateFormat(context).format(d) + " " + DateFormat.getTimeFormat(context).format(d) + "."
        }
        return prefs.lastError?.let { "$fetched $it" } ?: fetched
    }
}
