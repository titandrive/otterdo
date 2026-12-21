package local.opentodowidget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.Executors
import kotlinx.coroutines.delay

/**
 * The widget's settings, laid out like the Obsidian widget's: the widget as it will look, over the
 * real wallpaper, then a card per topic and Save at the bottom. Opened from the app's icon, the
 * widget's menu, or a long press on the widget (the launcher's "configure" entry).
 *
 * The server address and API token are entered here, on the phone. Connect checks them against
 * `GET /api/v1/me` before anything is saved, and says what is wrong in words. Connecting and
 * disconnecting happen at once; the look and the refresh schedule are kept when Save is tapped.
 */
class SettingsActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    /** The widget the preview stands for: the one being configured, else the first on the home screen. */
    private var shown = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        // Opened by the launcher for one widget: nothing here has to be filled in, so the widget
        // stays however this screen is left.
        val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widget != AppWidgetManager.INVALID_APPWIDGET_ID) setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
        shown = if (widget != AppWidgetManager.INVALID_APPWIDGET_ID) widget else Lists.firstWidget(this)
        Live.apply(this)
        enableEdgeToEdge()
        setContent { AppTheme { Screen() } }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    @Composable
    private fun Screen() {
        var connected by remember { mutableStateOf(prefs.configured) }
        var server by remember { mutableStateOf(prefs.server) }
        var token by remember { mutableStateOf("") }
        var connecting by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        // Kept on Save.
        var opacity by remember { mutableIntStateOf(prefs.opacity) }
        var check by remember { mutableIntStateOf(if (prefs.live) LIVE else prefs.intervalMinutes) }
        // Counts up whenever the tasks may have changed, so the preview and the counts are read again.
        var version by remember { mutableIntStateOf(0) }
        var refreshing by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(Status.line(this)) }
        var liveState by remember { mutableStateOf(LiveService.state) }
        var previewBounds by remember { mutableStateOf<Rect?>(null) }

        // The last refresh and the live connection change on their own while the screen is open.
        LaunchedEffect(Unit) {
            var fetched = prefs.lastSync
            while (true) {
                delay(1000)
                status = Status.line(this@SettingsActivity)
                liveState = LiveService.state
                if (prefs.lastSync != fetched) {
                    fetched = prefs.lastSync
                    version++
                }
            }
        }

        fun save() {
            prefs.opacity = opacity
            prefs.live = check == LIVE
            if (check != LIVE) prefs.intervalMinutes = check
            SyncJob.schedule(this)
            Live.apply(this)
            TodayWidget.redrawAll(this)
            finish()
        }

        // The page is painted here rather than by the window, with a hole where the preview is: the
        // window shows the wallpaper, so the preview sits on the real one, as the widget does.
        val page = MaterialTheme.colorScheme.background
        Box(
            Modifier
                .fillMaxSize()
                .imePadding()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawBehind {
                    drawRect(page)
                    previewBounds?.let {
                        drawRoundRect(Color.Black, it.topLeft, it.size, CornerRadius(24.dp.toPx()), blendMode = BlendMode.Clear)
                    }
                },
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                // Transparent has no matching text colour, so give the page's own.
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = { PageHeader("Widget settings", onBack = { finish() }) },
                bottomBar = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        PrimaryButton("Save") { save() }
                    }
                },
            ) { pad ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(pad)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Preview(opacity, version) { previewBounds = it }

                    SectionCard("Server", R.drawable.ic_server) {
                        if (connected) {
                            val name = remember(version) { prefs.userName }
                            val count = remember(version) { Lists.rows(this@SettingsActivity, shown).size }
                            SettingLabel(
                                if (name != null) "Connected as $name" else "Connected",
                                "${prefs.server.removePrefix("https://")} · $count ${if (count == 1) "task" else "tasks"} in Today",
                            )
                            QuietButton("Disconnect") {
                                prefs.signOut()
                                Live.apply(this@SettingsActivity)
                                Store.clear(this@SettingsActivity)
                                TodayWidget.redrawAll(this@SettingsActivity)
                                connected = false
                                token = ""
                                problem = null
                                status = Status.line(this@SettingsActivity)
                                version++
                            }
                        } else {
                            Text(getString(R.string.token_help), style = MaterialTheme.typography.bodySmall, color = noteColor())
                            Spacer(Modifier.height(4.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Field(server, { server = it }, getString(R.string.server_label), KeyboardType.Uri)
                                Field(token, { token = it }, getString(R.string.token_label), KeyboardType.Password, secret = true)
                                problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                                PrimaryButton(getString(R.string.connect), busy = connecting) {
                                    connecting = true
                                    problem = null
                                    connect(server, token) { address, wrong ->
                                        connecting = false
                                        problem = wrong
                                        if (wrong == null) {
                                            server = address
                                            token = ""
                                            connected = true
                                            status = Status.line(this@SettingsActivity)
                                            version++
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SectionCard("Appearance", R.drawable.ic_palette) {
                        SettingLabel("Background opacity", value = "$opacity%")
                        StepSlider(opacity, 0..100, step = 5) { opacity = it }
                    }

                    SectionCard("Updates", R.drawable.ic_refresh) {
                        SettingLabel(
                            "Check for changes",
                            when (check) {
                                LIVE -> "Refreshes the moment a task changes. Keeps a silent notification"
                                60 -> "Checks every hour for changes"
                                else -> "Checks every $check minutes for changes"
                            },
                        )
                        PillSegmented(CHOICES, check, { if (it == LIVE) "Live" else if (it == 60) "1h" else "${it}m" }) { check = it }
                        if (connected) {
                            Text(
                                if (prefs.live) "$status Live updates: $liveState." else status,
                                style = MaterialTheme.typography.bodySmall, color = noteColor(),
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            QuietButton(if (refreshing) "Refreshing…" else getString(R.string.refresh_now), enabled = !refreshing) {
                                refreshing = true
                                io.execute {
                                    Sync.run(this@SettingsActivity)
                                    runOnUiThread {
                                        refreshing = false
                                        status = Status.line(this@SettingsActivity)
                                        version++
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    /** The widget as it looks now, over the real wallpaper (see the hole in the page behind it). */
    @Composable
    private fun Preview(opacity: Int, version: Int, onBounds: (Rect) -> Unit) {
        val rows = remember(version) { Lists.rows(this, shown).size.coerceAtMost(3) }
        Box(
            Modifier
                .fillMaxWidth()
                // Unclipped bounds: when scrolled partly under the header, the header covers the rest.
                .onGloballyPositioned { onBounds(Rect(it.positionInRoot(), it.size.toSize())) }
                .padding(12.dp),
        ) {
            AndroidView(
                factory = { WidgetPreview(it, shown) },
                update = { it.show(opacity, version) },
                // The header and up to three tasks, or room for the line an empty widget shows.
                modifier = Modifier.fillMaxWidth().height(if (rows == 0) 120.dp else 48.dp + 54.dp * rows),
            )
        }
    }

    /** Checks [typedAddress] and [typedToken] against the server; [done] gets the address as kept and what is wrong, or null. */
    private fun connect(typedAddress: String, typedToken: String, done: (String, String?) -> Unit) {
        var address = typedAddress.trim().trimEnd('/')
        if (address.isNotEmpty() && !address.contains("://")) address = "https://$address"
        val token = typedToken.trim()
        when {
            address.isEmpty() -> return done(address, "Enter your server's address.")
            !address.startsWith("https://") -> return done(address, "The address must start with https://, so the token is never sent in the clear.")
            token.isEmpty() -> return done(address, "Enter an API token.")
        }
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
                if (problem == null) Live.apply(this)
                done(address, problem)
            }
        }
    }

    companion object {
        /** "Live" among the refresh choices, which are otherwise minutes. */
        private const val LIVE = -1
        private val CHOICES = listOf(15, 30, 60, LIVE)
    }
}

/**
 * The widget drawn in the app: the same layouts a launcher gets, filled from the cached tasks. It
 * is only to look at, so touches pass through to the page (which scrolls) and its buttons do nothing.
 */
private class WidgetPreview(context: Context, private val shown: Int) : FrameLayout(context) {
    private var drawn = -1

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    fun show(opacity: Int, version: Int) {
        if (drawn != version) {
            drawn = version
            removeAllViews()
            val today = LocalDate.now()
            val rows = Lists.rows(context, shown).take(4)
            val widget = TodayWidget.frame(context, shown).apply(context, this)
            val list = widget.findViewById<ListView>(R.id.list)
            list.adapter = object : BaseAdapter() {
                override fun getCount() = rows.size
                override fun getItem(position: Int) = rows[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = RowViews.build(context, rows[position], today).apply(context, parent)
            }
            list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            widget.findViewById<View>(R.id.empty).visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            addView(widget, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        findViewById<ImageView>(R.id.background)?.imageAlpha = opacity * 255 / 100
    }
}
