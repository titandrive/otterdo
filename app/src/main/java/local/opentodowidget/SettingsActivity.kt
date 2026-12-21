package local.opentodowidget

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Where the server address and API token are entered, on the phone. Connect checks them against
 * `GET /api/v1/me` before anything is saved, and says what is wrong in words.
 */
class SettingsActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_settings)
        findViewById<View>(R.id.scroll).setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        val server = findViewById<EditText>(R.id.server)
        val token = findViewById<EditText>(R.id.token)
        server.setText(prefs.server)
        if (prefs.configured) token.setHint(R.string.token_saved_hint)
        findViewById<Button>(R.id.connect).setOnClickListener { connect() }

        val interval = findViewById<RadioGroup>(R.id.interval)
        interval.check(
            when (prefs.intervalMinutes) {
                30 -> R.id.interval_30
                60 -> R.id.interval_60
                else -> R.id.interval_15
            },
        )
        interval.setOnCheckedChangeListener { _, id ->
            prefs.intervalMinutes = when (id) {
                R.id.interval_30 -> 30
                R.id.interval_60 -> 60
                else -> 15
            }
            SyncJob.schedule(this)
        }

        val live = findViewById<android.widget.Switch>(R.id.live)
        live.isChecked = prefs.live
        live.setOnCheckedChangeListener { _, on ->
            prefs.live = on
            Live.apply(this)
            live.postDelayed({ show() }, 1500)
        }
        Live.apply(this)

        val opacity = findViewById<SeekBar>(R.id.opacity)
        opacity.progress = prefs.opacity / 5
        showOpacity()
        opacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                prefs.opacity = value * 5
                showOpacity()
                TodayWidget.redrawAll(this@SettingsActivity)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })

        findViewById<Button>(R.id.refresh).setOnClickListener {
            status("Refreshing…")
            io.execute {
                Sync.run(this)
                runOnUiThread { show() }
            }
        }
        findViewById<Button>(R.id.disconnect).setOnClickListener {
            prefs.signOut()
            Live.apply(this)
            Store.clear(this)
            TodayWidget.redrawAll(this)
            token.setText("")
            token.setHint(R.string.token_hint)
            show()
        }
        show()
    }

    private fun showOpacity() {
        val o = prefs.opacity
        findViewById<TextView>(R.id.opacity_label).text = getString(R.string.opacity_label) + ": " + if (o == 0) "clear" else "$o%"
    }

    private fun status(text: String) {
        findViewById<TextView>(R.id.status).text = text
    }

    private fun show() {
        findViewById<View>(R.id.connected).visibility = if (prefs.configured) View.VISIBLE else View.GONE
        status(
            if (!prefs.configured) getString(R.string.status_never)
            else listOfNotNull(
                prefs.userName?.let { "Connected as $it." }, Status.line(this), "${Lists.today(this).size} tasks in Today.",
                if (prefs.live) "Live updates: ${LiveService.state}." else null,
            ).joinToString("\n"),
        )
    }

    private fun connect() {
        val button = findViewById<Button>(R.id.connect)
        val tokenField = findViewById<EditText>(R.id.token)
        var address = findViewById<EditText>(R.id.server).text.toString().trim().trimEnd('/')
        if (address.isNotEmpty() && !address.contains("://")) address = "https://$address"
        val token = tokenField.text.toString().trim().ifEmpty { if (address == prefs.server) prefs.token.orEmpty() else "" }
        when {
            address.isEmpty() -> return status("Enter your server's address.")
            !address.startsWith("https://") -> return status("The address must start with https://, so the token is never sent in the clear.")
            token.isEmpty() -> return status("Enter an API token.")
        }
        button.isEnabled = false
        button.setText(R.string.connecting)
        status("")
        io.execute {
            val problem = try {
                val me = Api(address, token).get("/me")
                val scope = me.optJSONObject("auth")?.str("scope")
                when {
                    me.optJSONObject("user") == null -> "That address answered, but not like an OpenTodo server."
                    me.optJSONObject("encryption")?.optBoolean("enabled", false) == true ->
                        "This account is end-to-end encrypted. The server cannot show its task titles to an API token, so the widget cannot work with it."
                    scope == "read" || scope == "agent" -> "This token is ${if (scope == "read") "read-only" else "an assistant token"}. Create one with full access so the widget can tick tasks off."
                    else -> null
                }
            } catch (e: ApiException) {
                if (e.status == 401) "The server refused that token." else e.message ?: "HTTP ${e.status}"
            } catch (e: IOException) {
                "Can't reach $address (${e.message ?: e.javaClass.simpleName})."
            } catch (e: Exception) {
                "That address does not look right (${e.message ?: e.javaClass.simpleName})."
            }
            if (problem == null) {
                prefs.server = address
                prefs.token = token
                SyncJob.schedule(this)
                Sync.run(this)
            }
            runOnUiThread {
                button.isEnabled = true
                button.setText(R.string.connect)
                if (problem == null) {
                    Live.apply(this)
                    tokenField.setText("")
                    tokenField.setHint(R.string.token_saved_hint)
                    show()
                } else {
                    status(problem)
                }
            }
        }
    }
}
