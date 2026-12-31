package io.github.titandrive.otterdo

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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

/** The pages of [SettingsActivity]: the first one, a widget's, those of what all widgets share, which the first lists, and those of the main widget: its ways to add a task, and the calendar its dates are picked from. */
enum class Page(val title: String, val icon: Int) {
    HOME("", 0),
    WIDGET("", 0),
    SERVER("Server", R.drawable.ic_server),
    YAPPER("Yapper", R.drawable.ic_yapper),
    QUICK_ADD("Quick add", R.drawable.ic_add_circle),
    NOTIFICATIONS("Notifications", R.drawable.ic_alarm),
    CALENDAR("Calendar", R.drawable.ic_cal),
    UPDATES("Updates", R.drawable.ic_refresh),
}

/**
 * The app: a first page that lists the widgets and the settings they share, and a page for each of
 * those ([Page]), every one an instance of this. A widget's page shows it as it looks, over the real
 * wallpaper, then its own settings; the widget's menu and a long press on it (the launcher's
 * "configure" entry) open that page directly.
 *
 * The server address and API token are entered here, on the phone. Connect checks them against
 * `GET /api/v1/me` before anything is saved, and says what is wrong in words. Everything else is
 * kept as it is changed.
 */
class SettingsActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private var page = Page.HOME
    /** Counts up when this page is come back to: another may have changed what it says. */
    private val returned = mutableIntStateOf(0)
    /** The app's theme this page was drawn in. */
    private var drawnIn = ""

    private fun theme() = prefs.themeLight + prefs.themeDark + prefs.themeMode

    /** The widget the preview stands for: the one being configured, else the first on the home screen. */
    private var shown = AppWidgetManager.INVALID_APPWIDGET_ID
    /** What that widget is: its preview and its own settings follow. */
    private var kind = Widgets.Kind.TASKS
    /** A habits or an issues widget: this page is about it alone, and changes its own look. */
    private val alone get() = kind != Widgets.Kind.TASKS
    /** Whose look this page changes: that widget's, or the app's. */
    private lateinit var styled: Context
    private lateinit var look: Prefs
    /** Counts up when a widget's own colours changed, for its preview. */
    private val painted = mutableIntStateOf(0)
    private val themeLight = mutableStateOf<Skin?>(null)
    private val themeDark = mutableStateOf<Skin?>(null)
    /** The themes to choose from: OpenTodo's own, then those read from the server. */
    private val skins = mutableStateOf<List<Skin>>(emptyList())
    private val themeMode = mutableStateOf("system")
    private val themeFollow = mutableStateOf(true)
    private val picking = mutableStateOf(false)
    private val reading = mutableStateOf(false)
    private val themeNote = mutableStateOf<String?>(null)
    private var kit: ThemeKit? = null
    /** What was wrong with the font file last picked. */
    private val fontNote = mutableStateOf<String?>(null)
    private val fontFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        io.execute {
            val wrong = Fonts.add(styled, uri)
            runOnUiThread {
                fontNote.value = wrong
                if (wrong == null) {
                    Fonts.changed()
                    TodayWidget.redrawAll(this)
                }
            }
        }
    }
    /** The themes were read while this page was open. */
    private var themesRead = false

    /** Light, dark, or as the phone is. */
    private fun setMode(mode: String) {
        look.themeMode = mode
        themeMode.value = mode
        if (alone) return repaint()
        Theme.changed(this)
        TodayWidget.redrawAll(this)
        // Android redraws this page itself when that changes its side.
        Theme.night(this, mode)
    }

    /** Every theme there is to resolve a choice from: OpenTodo's own, which ship with this app, and those read. */
    private fun allSkins() = skins.value

    /** The theme of each side as [look] now has it: the one chosen in OpenTodo, or [family]'s. True if that changed the colours. */
    private fun use(family: Family?, look: Prefs = this.look): Boolean {
        val before = look.themeLight to look.themeDark
        look.themeFollow = family == null
        if (family == null) {
            val all = allSkins()
            // Before a first read there is nothing to follow: what is shown stays.
            if (prefs.accountLight.isNotEmpty()) look.themeLight = ThemeStore.pick(all, prefs.accountLight, false)
            if (prefs.accountDark.isNotEmpty()) look.themeDark = ThemeStore.pick(all, prefs.accountDark, true)
        } else {
            look.themeLight = family.light?.toJson()?.toString().orEmpty()
            look.themeDark = family.dark?.toJson()?.toString().orEmpty()
        }
        return before != look.themeLight to look.themeDark
    }

    private fun repaint() {
        if (alone) {
            themeLight.value = Skin.parse(look.themeLight)
            themeDark.value = Skin.parse(look.themeDark)
            painted.intValue++
            TodayWidget.redrawAll(this)
            return
        }
        Theme.changed(this)
        TodayWidget.redrawAll(this)
        // This page was drawn in the old colours.
        recreate()
    }

    /** A theme's light and dark variant; null is the theme chosen in OpenTodo. */
    private fun choose(family: Family?) {
        picking.value = false
        // Picking the theme OpenTodo is set to goes on following OpenTodo.
        val same = family == null || listOfNotNull(family.light?.key, family.dark?.key).any { it == prefs.accountLight || it == prefs.accountDark }
        themeFollow.value = same
        if (use(if (same) null else family)) repaint()
    }

    /** Reads the server's themes, the account's own and its choice, and derives their colours as OpenTodo does. [quiet]: without a word when that fails. */
    private fun readThemes(quiet: Boolean = false) {
        val api = prefs.api()
        if (api == null) {
            themeNote.value = "Connect to your server first."
            return
        }
        reading.value = true
        themeNote.value = null
        themesRead = true
        io.execute {
            val fetched = try {
                Themes.fetch(api)
            } catch (e: Exception) {
                android.util.Log.w("Otterdo", "themes: not read (${e.javaClass.simpleName}: ${e.message})")
                runOnUiThread {
                    reading.value = false
                    // Not asked for, it is no news either: opening the list tries again and says so.
                    if (quiet) themesRead = false
                    else themeNote.value = "Could not read the themes: " + (e.message ?: e.javaClass.simpleName)
                }
                return@execute
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val k = kit ?: ThemeKit(this).also { kit = it }
                k.resolve(fetched.docs) { found ->
                    ThemeStore.keep(this, found)
                    skins.value = ThemeStore.shipped(this) + found
                    reading.value = false
                    prefs.accountLight = fetched.light
                    prefs.accountDark = fetched.dark
                    android.util.Log.i("Otterdo", "themes: read ${fetched.docs.size} from OpenTodo, ${found.size} usable; chosen there: light ${fetched.light}, dark ${fetched.dark}")
                    themeNote.value = if (found.size < fetched.docs.size) "${fetched.docs.size - found.size} of the themes could not be used." else null
                    // For the app and for each widget with a look of its own.
                    fun fresh(p: Prefs): Boolean = if (p.themeFollow) use(null, p) else {
                        // One in use that was edited in OpenTodo takes its new colours.
                        val light = ThemeStore.refreshed(p.themeLight, found)
                        val dark = ThemeStore.refreshed(p.themeDark, found)
                        (light != p.themeLight || dark != p.themeDark).also {
                            p.themeLight = light
                            p.themeDark = dark
                        }
                    }
                    val widgets = Widgets.looks(this).map { fresh(it) }.any { it }
                    val app = fresh(prefs)
                    if (app && alone) Theme.changed(this)
                    if (app || (alone && widgets)) repaint() else if (widgets) TodayWidget.redrawAll(this)
                }
            }
        }
    }

    private val weekStart = mutableIntStateOf(1)
    private val weekend = mutableIntStateOf(6)
    /** Reminder notifications are on; a field, since the answer to the permission question sets it too. */
    private val notify = mutableStateOf(false)

    private fun allowed() = getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()

    /** Allowed or refused in Android's own settings while this screen was behind them. */
    override fun onResume() {
        super.onResume()
        notify.value = prefs.notify && allowed()
        returned.intValue++
        Reminders.arm(this)
        // The theme was changed on a page opened from this one.
        if (theme() != drawnIn) recreate()
    }

    /** Turns reminder notifications on or off; on asks for the notification permission first when it is missing. */
    private fun setNotify(on: Boolean) {
        if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
            return
        }
        // Reminders from before this moment are not this app's to show.
        prefs.notify = on
        notify.value = on
        if (on && prefs.configured) SyncJob.schedule(this) else Widgets.gone(this)
        Reminders.arm(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) setNotify(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Theme.apply(this)
        super.onCreate(savedInstanceState)
        // The launcher opens this inside its own home task, where a password manager's pop-up over a
        // text field brings down the whole of Android ("Can't change activity type once set", seen on
        // Samsung's Android 17). So the page is shown from a task of its own, and the launcher gets its answer now.
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            startActivity(
                Intent(this, SettingsActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            finish()
            return
        }
        prefs = Prefs(this)
        maker = prefs.maker
        keySaved = prefs.key(maker) != null
        skins.value = ThemeStore.shipped(this) + ThemeStore.fetched(this)
        // Opened by the launcher for one widget: nothing here has to be filled in, so the widget
        // stays however this screen is left.
        val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widget != AppWidgetManager.INVALID_APPWIDGET_ID) setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
        shown = if (widget != AppWidgetManager.INVALID_APPWIDGET_ID) widget else Lists.firstWidget(this)
        kind = Widgets.kind(this, shown)
        page = intent.getStringExtra(PAGE).let { p -> Page.entries.find { it.name == p } } ?: if (widget != AppWidgetManager.INVALID_APPWIDGET_ID) Page.WIDGET else Page.HOME
        drawnIn = theme()
        styled = if (alone) Look.of(this, shown) else this
        look = Prefs(styled)
        themeLight.value = Skin.parse(look.themeLight)
        themeDark.value = Skin.parse(look.themeDark)
        themeMode.value = look.themeMode
        themeFollow.value = look.themeFollow
        // What was changed in OpenTodo since, the theme chosen or its colours, shows from here on.
        if (savedInstanceState == null && Theme.supported && prefs.configured && !intent.getBooleanExtra(FROM_HOME, false)) readThemes(quiet = true)
        notify.value = prefs.notify && allowed()
        weekStart.intValue = prefs.weekStart
        weekend.intValue = prefs.weekend
        Live.apply(this)
        enableEdgeToEdge()
        setContent { AppTheme { Screen() } }
    }

    override fun onDestroy() {
        kit?.close()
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
        var opacity by remember { mutableIntStateOf(look.opacity) }
        var fontSize by remember { mutableIntStateOf(look.fontSize) }
        var check by remember { mutableIntStateOf(if (prefs.live) LIVE else prefs.intervalMinutes) }
        // Counts up whenever the tasks may have changed, so the preview and the counts are read again.
        var version by remember { mutableIntStateOf(0) }
        var refreshing by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(Status.line(this)) }
        var liveState by remember { mutableStateOf(LiveService.state) }
        var previewBounds by remember { mutableStateOf<Rect?>(null) }

        LaunchedEffect(returned.intValue) {
            connected = prefs.configured
            version++
        }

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

        fun signIn() {
            if (connecting) return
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

        @Composable
        fun ServerCard() {
            SectionCard(if (page == Page.SERVER) "Connection" else "Server", R.drawable.ic_server, action = if (!connected) null else ({
                CompactButton("Disconnect") {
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
            })) {
                if (connected) {
                    val name = remember(version) { prefs.userName }
                    val host = prefs.server.removePrefix("https://")
                    Text(
                        if (name != null) "Signed in as $name on $host" else "Signed in on $host",
                        style = MaterialTheme.typography.bodySmall, color = noteColor(),
                    )
                } else {
                    Text(getString(R.string.token_help), style = MaterialTheme.typography.bodySmall, color = noteColor())
                    Spacer(Modifier.height(4.dp))
                    Form {
                        Field(server, { server = it }, getString(R.string.server_label), KeyboardType.Uri)
                        Field(token, { token = it }, getString(R.string.token_label), KeyboardType.Password, secret = true) { signIn() }
                        problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                        PrimaryButton(getString(R.string.connect), busy = connecting) { signIn() }
                    }
                }
            }
        }

        @Composable
        fun AppearanceCard() {
            SectionCard("Appearance", R.drawable.ic_palette) {
                if (!alone) Text("Also the look of this app and its pop-ups", style = MaterialTheme.typography.bodySmall, color = noteColor())
                ThemeRows(
                    themeLight.value, themeDark.value, themeFollow.value, themeMode.value, skins.value, picking.value, reading.value, themeNote.value,
                    // The list opens with the server's themes and the account's own in it, read then.
                    onOpen = {
                        picking.value = it
                        if (it && !themesRead && !reading.value && prefs.configured) readThemes()
                    },
                    onChoose = { choose(it) }, onMode = { setMode(it) },
                )
                FontRow(styled, fontNote.value, onPick = { fontFile.launch(arrayOf("*/*")) }) {
                    fontNote.value = null
                    Fonts.use(styled, it)
                    TodayWidget.redrawAll(this@SettingsActivity)
                }
                SettingLabel("Font size", value = "$fontSize%")
                // The preview follows the finger; this page and the widget once it is lifted, or the slider would move away under it.
                StepSlider(fontSize, Fonts.SIZES, step = 5, onDone = {
                    Fonts.changed()
                    TodayWidget.redrawAll(this@SettingsActivity)
                }) {
                    look.fontSize = it
                    fontSize = it
                }
                SettingLabel("Background opacity", value = "$opacity%")
                StepSlider(opacity, 0..100, step = 5, onDone = {
                    look.opacity = opacity
                    TodayWidget.redrawAll(this@SettingsActivity)
                }) { opacity = it }
                // Of the one widget this page was opened for; there is none yet when the app was opened first.
                if (shown != AppWidgetManager.INVALID_APPWIDGET_ID) Row(verticalAlignment = Alignment.CenterVertically) {
                    var bare by remember { mutableStateOf(prefs.headerHidden(shown)) }
                    Box(Modifier.weight(1f)) { SettingLabel("Hide header", "Long-press the widget to get back here") }
                    Switch(checked = bare, onCheckedChange = {
                        bare = it
                        prefs.setHeaderHidden(shown, it)
                        Haptics.click(this@SettingsActivity)
                        TodayWidget.redrawAll(this@SettingsActivity)
                        version++
                    })
                }
                // Only the tasks widget has one.
                if (!alone) {
                    var otter by remember { mutableStateOf(prefs.otter) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SettingLabel("Otter", "Shows once everything for today is finished") }
                        // The very view the widget gets, so the choice can be seen with tasks still open.
                        androidx.compose.runtime.key(otter, version) {
                            Box(Modifier.size(64.dp)) {
                                if (otter != AllDone.NONE) AndroidView(
                                    factory = { c -> FrameLayout(c).apply { addView(AllDone.otter(c, otter).apply(c, this)) } },
                                    modifier = Modifier.size(64.dp),
                                )
                            }
                        }
                    }
                    PillSegmented(AllDone.OTTERS, otter, { it.replaceFirstChar(Char::uppercase) }) {
                        otter = it
                        prefs.otter = it
                        // The preview above shows it too while the list is empty.
                        version++
                        TodayWidget.redrawAll(this@SettingsActivity)
                    }
                }
            }
        }

        /** What the main widget has of its own. */
        @Composable
        fun TasksCard() {
            SectionCard("This widget", R.drawable.ic_lines) {
                if (shown != AppWidgetManager.INVALID_APPWIDGET_ID) ListOptions(version) { version++ }
                var ahead by remember { mutableIntStateOf(prefs.daysAhead) }
                var picking by remember { mutableStateOf(false) }
                val name = { d: Int -> if (d == 0) "No limit" else if (d == 1) "1 day" else "$d days" }
                NavRow(title = name(ahead), subtitle = "Days shown in Upcoming") { picking = true }
                if (picking) PickerSheet(title = "Days ahead", options = AHEAD, selected = ahead, name = name, onDismiss = { picking = false }) {
                    picking = false
                    ahead = it
                    prefs.daysAhead = it
                    TodayWidget.redrawAll(this@SettingsActivity)
                    version++
                }
                var emptyTap by remember { mutableStateOf(prefs.emptyTap) }
                SettingLabel("Tap on empty widget", "What opens when there are no tasks to show")
                PillSegmented(EmptyTap.entries, emptyTap, { it.title }) {
                    emptyTap = it
                    prefs.emptyTap = it
                    TodayWidget.redrawAll(this@SettingsActivity)
                }
            }
        }

        // The page is painted here rather than by the window, with a hole where the preview is: the
        // window shows the wallpaper, so the preview sits on the real one, as the widget does.
        val paper = MaterialTheme.colorScheme.background
        Box(
            Modifier
                .fillMaxSize()
                .imePadding()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawBehind {
                    drawRect(paper)
                    previewBounds?.let {
                        drawRoundRect(Color.Black, it.topLeft, it.size, CornerRadius(24.dp.toPx()), blendMode = BlendMode.Clear)
                    }
                },
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                // Transparent has no matching text colour, so give the page's own.
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = {
                    PageHeader(
                        when (page) {
                            Page.HOME -> getString(R.string.app_name)
                            Page.WIDGET -> "${kind.title} widget"
                            else -> page.title
                        },
                        // Opened from the app's settings, back leads there.
                        onSettings = if (page != Page.WIDGET || intent.getBooleanExtra(FROM_HOME, false)) null else ({
                            startActivity(Intent(this@SettingsActivity, SettingsActivity::class.java))
                            finish()
                        }),
                        onBack = { finish() },
                    )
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
                    when (page) {
                        Page.HOME -> {
                            // First of all until it is done: nothing else has anything to show before.
                            if (!connected) ServerCard()
                            WidgetRows(version)
                            AppRows(version, connected)
                            VersionFoot(BuildInfo.VERSION) {
                                try {
                                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(BuildInfo.PAGE)))
                                } catch (e: android.content.ActivityNotFoundException) {
                                    android.widget.Toast.makeText(this@SettingsActivity, R.string.no_browser, android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        Page.WIDGET -> {
                            Preview(opacity, version, fontSize) { previewBounds = it }
                            if (shown == AppWidgetManager.INVALID_APPWIDGET_ID) QuietButton("Add to home screen") { add(kind) }
                            if (!connected) ServerCard()
                            if (alone) OwnCard(version) { version++ } else {
                                PlainCard { for (p in listOf(Page.QUICK_ADD, Page.YAPPER, Page.CALENDAR)) PageRow(p, version) }
                                TasksCard()
                            }
                            AppearanceCard()
                            // All is kept as it is changed: this only leaves.
                            PrimaryButton("Done") { finish() }
                        }
                        Page.SERVER -> ServerCard()
                        Page.YAPPER -> YapperCard(remember(version) { projects() })
                        Page.QUICK_ADD -> PlainCard {
                            var addTo by remember { mutableStateOf(prefs.addTo) }
                            var order by remember { mutableStateOf(prefs.projectOrder) }
                            val boxes = remember(version, order) { projects() }
                            LocationRow(addTo, boxes, smart = false) {
                                addTo = it
                                prefs.addTo = it
                            }
                            ProjectOrderRow(order) {
                                prefs.projectOrder = it
                                order = it
                            }
                        }
                        Page.NOTIFICATIONS -> NotificationsCard()
                        Page.CALENDAR -> CalendarCard()
                        Page.UPDATES -> PlainCard {
                            SettingLabel(
                                "Check for changes",
                                when (check) {
                                    LIVE -> "Refreshes the moment a task changes. Keeps a silent notification"
                                    60 -> "Checks every hour for changes"
                                    else -> "Checks every $check minutes for changes"
                                },
                            )
                            PillSegmented(CHOICES, check, { if (it == LIVE) "Live" else if (it == 60) "1h" else "${it}m" }) {
                                check = it
                                prefs.live = it == LIVE
                                if (it != LIVE) prefs.intervalMinutes = it
                                SyncJob.schedule(this@SettingsActivity)
                                Live.apply(this@SettingsActivity)
                                TodayWidget.redrawAll(this@SettingsActivity)
                            }
                            if (connected) {
                                Text(
                                    if (prefs.live) "$status Live updates: $liveState." else status,
                                    style = MaterialTheme.typography.bodySmall, color = noteColor(),
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                                if (check != LIVE) QuietButton(if (refreshing) "Refreshing…" else getString(R.string.refresh_now), enabled = !refreshing) {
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
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    /** The projects there are to choose from, in the order they are listed in. */
    private fun projects(): List<Named> = ProjectOrder.sorted(this, Store.snapshot(this)?.projects?.values?.filter { !it.archived }.orEmpty())

    private fun open(page: Page, widget: Int = AppWidgetManager.INVALID_APPWIDGET_ID) {
        startActivity(intent(this, page).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget).putExtra(FROM_HOME, true))
    }

    /** Asks the launcher to put a widget on the home screen. */
    private fun add(kind: Widgets.Kind) {
        val manager = AppWidgetManager.getInstance(this)
        if (!manager.isRequestPinAppWidgetSupported || !manager.requestPinAppWidget(ComponentName(this, kind.provider), null, null)) {
            Toast.makeText(this, "Add it from your launcher\u2019s list of widgets", Toast.LENGTH_LONG).show()
        }
    }

    /** The first page's widgets: a row for each on the home screen, and for each kind there is none of. */
    @Composable
    private fun WidgetRows(version: Int) {
        val placed = remember(version, returned.intValue) { Widgets.Kind.entries.map { it to Widgets.ids(this, it) } }
        RowsCard("Widgets") {
            for ((kind, ids) in placed) {
                val tile: @Composable () -> Unit = { IconTile(kind.icon) }
                ids.forEachIndexed { i, id ->
                    val says = remember(version, returned.intValue, id) {
                        when (kind) {
                            Widgets.Kind.TASKS -> Lists.title(this@SettingsActivity, prefs.view(id))
                            Widgets.Kind.HABITS -> getString(if (prefs.habitRings(id)) R.string.menu_rings else R.string.menu_days)
                            Widgets.Kind.ISSUES -> getString(R.string.issues_count, IssueWidget.shown(this@SettingsActivity, id).orEmpty().count { !it.done })
                        }
                    }
                    NavRow(title = if (ids.size > 1) "${kind.title} ${i + 1}" else kind.title, subtitle = says, leading = tile) { open(Page.WIDGET, id) }
                }
                if (ids.isEmpty()) NavRow(title = kind.title, subtitle = "Not on your home screen", leading = tile, action = { CompactButton("Add") { add(kind) } }) {
                    // The look of the app itself is on the main one's page, so that opens without the widget too.
                    if (kind == Widgets.Kind.TASKS) open(Page.WIDGET) else add(kind)
                }
            }
        }
    }

    /** A row that opens [p], with what is set there. */
    @Composable
    private fun PageRow(p: Page, version: Int) {
        val says = remember(version, returned.intValue, notify.value) {
            when (p) {
                Page.SERVER -> "Connected"
                Page.YAPPER -> prefs.maker.let { if (prefs.key(it) != null) it.title else "Not set up" }
                Page.QUICK_ADD -> "Default location, project order"
                Page.NOTIFICATIONS -> if (notify.value) "On" else "Off"
                Page.CALENDAR -> "Week starts ${java.time.DayOfWeek.of(prefs.weekStart).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}"
                Page.UPDATES -> if (prefs.live) "Live" else if (prefs.intervalMinutes == 60) "Every hour" else "Every ${prefs.intervalMinutes} minutes"
                else -> null
            }
        }
        NavRow(title = p.title, subtitle = says, leading = { IconTile(p.icon) }) { open(p) }
    }

    /** The first page's rows for what all the widgets share. */
    @Composable
    private fun AppRows(version: Int, connected: Boolean) {
        RowsCard("App") {
            if (connected) PageRow(Page.SERVER, version)
            for (p in listOf(Page.NOTIFICATIONS, Page.UPDATES)) PageRow(p, version)
            var haptics by remember { mutableStateOf(prefs.haptics) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(R.drawable.ic_vibrate)
                Spacer(Modifier.width(12.dp))
                Text("Haptics", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = haptics, onCheckedChange = {
                    haptics = it
                    prefs.haptics = it
                    Haptics.click(this@SettingsActivity)
                })
            }
        }
    }

    @Composable
    private fun NotificationsCard() {
        SectionCard("Show notifications", R.drawable.ic_alarm, action = { Switch(checked = notify.value, onCheckedChange = { setNotify(it) }) }) {
            if (notify.value) {
                var buttons by remember { mutableStateOf(NotifButtons.order(prefs.notifButtons)) }
                var on by remember { mutableStateOf(NotifButtons.shown(prefs.notifButtonsShown)) }
                var editing by remember { mutableStateOf(false) }
                NavRow(
                    title = "Buttons",
                    subtitle = buttons.filter { it in on }.joinToString(" \u00b7 ") { NotifButtons.ALL.getValue(it) }.ifEmpty { "None" },
                ) { editing = true }
                if (editing) NotifButtonsSheet(buttons, on, onDismiss = { editing = false }) { order, shown ->
                    prefs.notifButtons = order?.joinToString(",")
                    prefs.notifButtonsShown = shown?.joinToString(",")
                    buttons = NotifButtons.order(prefs.notifButtons)
                    on = NotifButtons.shown(prefs.notifButtonsShown)
                }
                var snooze by remember { mutableIntStateOf(prefs.snoozeMinutes) }
                var picking by remember { mutableStateOf(false) }
                val length = { m: Int -> if (m < 60) "$m minutes" else if (m == 60) "1 hour" else "${m / 60} hours" }
                // How long the plain Snooze button puts one off.
                if (NotifButtons.SNOOZE in on) NavRow(title = "Snooze for", subtitle = null, value = length(snooze)) { picking = true }
                if (picking) PickerSheet(title = "Snooze for", options = Reminders.SNOOZES, selected = snooze, name = length, onDismiss = { picking = false }) {
                    picking = false
                    snooze = it
                    prefs.snoozeMinutes = it
                }
                var issues by remember { mutableStateOf(prefs.notifyIssues) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SettingLabel("New issues", "Shows each new issue that OpenTodo imports") }
                    Switch(checked = issues, onCheckedChange = {
                        issues = it
                        prefs.notifyIssues = it
                        Haptics.click(this@SettingsActivity)
                        Reminders.arm(this@SettingsActivity)
                    })
                }
            }
        }
    }

    @Composable
    private fun CalendarCard() {
        PlainCard {
            val days = listOf(1, 2, 3, 4, 5, 6, 7)
            val dayName = { d: Int -> java.time.DayOfWeek.of(d).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).take(2) }
            SettingLabel("Week starts on", "The calendar's first column, and the day Next week means")
            PillSegmented(days, weekStart.intValue, dayName) {
                weekStart.intValue = it
                prefs.weekStart = it
            }
            Spacer(Modifier.height(4.dp))
            SettingLabel("Weekend", "The day This weekend and Next weekend mean")
            PillSegmented(days, weekend.intValue, dayName) {
                weekend.intValue = it
                prefs.weekend = it
            }
        }
    }

    /** Who Yapper asks. */
    private var maker by mutableStateOf(Maker.CLAUDE)
    /** The key for it as it stands on the page: typed, saved, and what checking and testing it came to. */
    private var typedKey by mutableStateOf("")
    private var keySaved by mutableStateOf(false)
    private var keyChecking by mutableStateOf(false)
    private var keyProblem by mutableStateOf<String?>(null)
    private var keyTesting by mutableStateOf(false)
    /** Null before a test, empty when all is well, else what is wrong. */
    private var keyTested by mutableStateOf<String?>(null)

    /** Keeps the typed key if its company knows it, then tests it. */
    private fun saveKey() {
        val typed = typedKey.trim()
        val whose = maker
        if (keyChecking) return
        // Only what can go in a header.
        if (typed.isEmpty() || typed.any { it.code !in 33..126 }) { keyProblem = "Enter an API key."; return }
        keyChecking = true
        keyProblem = null
        io.execute {
            var status = 200
            val wrong = try {
                whose.with(typed).check()
                null
            } catch (e: AssistantException) {
                status = e.status
                if (status == 401) whose.refused(typed) else e.message ?: "${whose.company} did not accept the key."
            } catch (e: IOException) {
                status = 0
                "Can\u2019t reach ${whose.company} to check the key."
            }
            if (wrong == null) prefs.setKey(whose, typed)
            android.util.Log.i("Otterdo", "yapper: ${whose.title} key ${if (wrong == null) "saved" else "not saved (HTTP $status, ${if (typed.startsWith("sk-")) "looks like a key" else "does not look like a key"})"}")
            runOnUiThread {
                keyChecking = false
                keyProblem = wrong
                if (wrong == null) {
                    keySaved = true
                    typedKey = ""
                    testKey()
                }
            }
        }
    }

    private fun testKey() {
        val whose = maker
        val stored = prefs.key(whose)
        if (stored == null) { keyTested = "The saved key can\u2019t be read. Remove it and enter it again."; return }
        keyTesting = true
        keyTested = null
        io.execute {
            val wrong = try {
                whose.with(stored).test()
                ""
            } catch (e: AssistantException) {
                e.message ?: "${whose.title} did not answer the test."
            } catch (e: IOException) {
                "Can\u2019t reach ${whose.company} to test the key."
            }
            android.util.Log.i("Otterdo", "yapper: key test ${if (wrong.isEmpty()) "passed" else "failed"}")
            runOnUiThread {
                keyTesting = false
                keyTested = wrong
            }
        }
    }

    /** Yapper's card: who it asks, the key for that, checked before it is kept, and where its tasks go. */
    @Composable
    private fun YapperCard(projects: List<Named>) {
        var to by remember { mutableStateOf(prefs.yapperTo) }
        PlainCard {
            PillSegmented(Maker.entries.toList(), maker, { it.title }) {
                // Not from under a key that is being looked at.
                if (it != maker && !keyChecking && !keyTesting) {
                    maker = it
                    prefs.maker = it
                    keySaved = prefs.key(it) != null
                    typedKey = ""
                    keyProblem = null
                    keyTested = null
                }
            }
            if (keySaved) {
                SettingLabel("${maker.title} is set up", "Tap the microphone and start yapping")
                LocationRow(to, projects, smart = true, label = "Default task location") {
                    to = it
                    prefs.yapperTo = it
                }
                if (to == AddTo.SMART) {
                    var chooses by remember { mutableStateOf(prefs.yapperChooses) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SettingLabel("Always pick a project", "Uses the closest match instead of the Inbox") }
                        Switch(checked = chooses, onCheckedChange = {
                            chooses = it
                            prefs.yapperChooses = it
                            Haptics.click(this@SettingsActivity)
                        })
                    }
                }
                if (keyTesting) Text("Testing the key\u2026", style = MaterialTheme.typography.bodyMedium, color = noteColor(), modifier = Modifier.padding(top = 8.dp))
                keyTested?.let {
                    Text(
                        if (it.isEmpty()) "The key works." else it,
                        style = MaterialTheme.typography.bodyMedium, color = if (it.isEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                if (YapLog.possible) {
                    var log by remember { mutableStateOf(prefs.yapLog) }
                    var logged by remember { mutableStateOf(YapLog.kept(this@SettingsActivity)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SettingLabel("Keep a log", "Saves what you say and what comes of it on this phone for ${YapLog.DAYS} days") }
                        Switch(checked = log, onCheckedChange = {
                            log = it
                            prefs.yapLog = it
                            Haptics.click(this@SettingsActivity)
                        })
                    }
                    if (logged) QuietButton("Delete the log") {
                        YapLog.delete(this@SettingsActivity)
                        logged = false
                    }
                }
                QuietButton("Remove API key", enabled = !keyTesting) {
                    prefs.setKey(maker, null)
                    keySaved = false
                    keyTested = null
                }
            } else {
                Text(
                    "${maker.title} turns what you say into tasks, with your own API key from ${maker.keysAt}.",
                    style = MaterialTheme.typography.bodySmall, color = noteColor(),
                )
                Spacer(Modifier.height(4.dp))
                Form {
                    Field(typedKey, { typedKey = it }, "${maker.company} API key", KeyboardType.Password, secret = true) { saveKey() }
                    keyProblem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                    PrimaryButton("Save key", busy = keyChecking) { saveKey() }
                }
                // Nothing to choose for until it is set up.
                LocationRow(to, projects, smart = true, enabled = false, label = "Default task location") {}
            }
        }
    }

    /** What the one tasks widget this page was opened for lists, as its menu has it. */
    @Composable
    private fun ListOptions(version: Int, changed: () -> Unit) {
        var spec by remember(version) { mutableStateOf(prefs.view(shown)) }
        var open by remember { mutableStateOf("") }
        val snapshot = remember(version) { Store.snapshot(this) }
        val projects = remember(snapshot) {
            if (snapshot == null) emptyList()
            else listOf(ViewSpec.NO_PROJECT to getString(R.string.no_project)) + ProjectOrder.sorted(this, snapshot.projects.values.filter { !it.archived }).map { it.id to it.name }
        }
        val labels = remember(snapshot) { snapshot?.labels?.values.orEmpty().sortedBy { it.name.lowercase() }.map { it.id to it.name }.let { if (it.isEmpty()) it else listOf(ViewSpec.NO_LABEL to getString(R.string.no_label)) + it } }
        fun set(new: ViewSpec) {
            spec = new
            prefs.setView(shown, new)
            TodayWidget.redrawAll(this)
            changed()
        }
        /** All, the one name, or how many; one that is gone does not count. */
        fun picked(all: List<Pair<String, String>>, some: Set<String>): String = all.filter { it.first in some }.let { if (it.isEmpty()) getString(R.string.menu_all) else it.singleOrNull()?.second ?: "${it.size}" }

        SettingLabel("List shown")
        PillSegmented(listOf(ViewSpec.TODAY, ViewSpec.UPCOMING, ViewSpec.INBOX), spec.kind, { Lists.name(this, it) }) { set(spec.copy(kind = it)) }
        // Every Inbox task is without a project.
        if (projects.size > 1 && spec.kind != ViewSpec.INBOX) NavRow(title = getString(R.string.menu_projects), subtitle = null, value = picked(projects, spec.projects)) { open = "projects" }
        if (labels.isNotEmpty()) NavRow(title = getString(R.string.menu_labels), subtitle = null, value = picked(labels, spec.labels)) { open = "labels" }
        var dated by remember(version) { mutableStateOf(prefs.inboxDated) }
        if (spec.kind == ViewSpec.INBOX) SwitchRow("Show tasks with a date", dated) {
            dated = it
            prefs.inboxDated = it
            set(prefs.view(shown))
        }
        if (spec.kind == ViewSpec.INBOX && dated) SwitchRow(getString(R.string.menu_no_date), spec.noDate) { set(spec.copy(noDate = it)) }
        else SwitchRow(getString(R.string.menu_hide_habits), spec.hideHabits) { set(spec.copy(hideHabits = it)) }
        if (spec.kind == ViewSpec.TODAY) SwitchRow(getString(R.string.menu_parts), spec.parts) { set(spec.copy(parts = it)) }
        // The Inbox is not by day.
        if (spec.kind != ViewSpec.INBOX) {
            SettingLabel("Show first each day")
            PillSegmented(listOf(false, true), spec.untimedFirst, { if (it) "Without a time" else "With a time" }) { set(spec.copy(untimedFirst = it)) }
        }
        // The sheet ticks what is not hidden: here, what was picked.
        val ids = projects.mapTo(HashSet()) { it.first }
        val tags = labels.mapTo(HashSet()) { it.first }
        when (open) {
            "projects" -> ChecksSheet(
                getString(R.string.menu_projects), projects, ids - spec.projects, icon = { if (it == ViewSpec.NO_PROJECT) R.drawable.ic_inbox else R.drawable.ic_hash },
                // With every one ticked there is no narrowing, and a project made later is shown too.
                onDismiss = { open = ""; if (spec.projects.containsAll(ids)) set(spec.copy(projects = emptySet())) },
            ) { set(spec.copy(projects = ids - it)) }
            "labels" -> ChecksSheet(getString(R.string.menu_labels), labels, tags - spec.labels, icon = { null }, onDismiss = { open = ""; if (spec.labels.containsAll(tags)) set(spec.copy(labels = emptySet())) }) { set(spec.copy(labels = tags - it)) }
        }
    }

    @Composable
    private fun SwitchRow(label: String, on: Boolean, set: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SettingLabel(label) }
            Switch(checked = on, onCheckedChange = {
                Haptics.click(this@SettingsActivity)
                set(it)
            })
        }
    }

    /** What is set for this widget alone: how a habits widget shows them and which, or an issues widget's repositories. */
    @Composable
    private fun IssueFilters(version: Int, changed: () -> Unit) {
        var filter by remember { mutableStateOf(prefs.issueFilter(shown)) }
        var open by remember { mutableStateOf("") }
        val labels = remember(version) { IssueWidget.labels(this, shown) }
        fun set(f: IssueFilter) {
            filter = f
            prefs.setIssueFilter(shown, f)
            IssueWidget.redrawAll(this)
            changed()
        }
        val ids = labels.mapTo(HashSet()) { it.first }
        if (labels.isNotEmpty()) {
            NavRow(title = getString(R.string.issues_only), subtitle = null, value = IssueFilter.labels(this, labels, filter.only, R.string.issues_any)) { open = "only" }
            NavRow(title = getString(R.string.issues_not), subtitle = null, value = IssueFilter.labels(this, labels, filter.not, R.string.issues_none)) { open = "not" }
        }
        val days = { n: Int -> IssueFilter.days(this, n) }
        val sort = { s: IssueFilter.Sort -> IssueFilter.sort(this, s) }
        val max = { n: Int -> IssueFilter.max(this, n) }
        NavRow(title = getString(R.string.issues_added), subtitle = null, value = days(filter.days)) { open = "days" }
        NavRow(title = getString(R.string.issues_sort), subtitle = null, value = sort(filter.sort)) { open = "sort" }
        NavRow(title = getString(R.string.issues_max), subtitle = null, value = max(filter.max)) { open = "max" }
        val close = { open = "" }
        when (open) {
            // The sheet ticks what is not hidden: here, what was picked.
            "only" -> ChecksSheet(getString(R.string.issues_only), labels, ids - filter.only, icon = { null }, onDismiss = close) { set(filter.copy(only = ids - it)) }
            "not" -> ChecksSheet(getString(R.string.issues_not), labels, ids - filter.not, icon = { null }, onDismiss = close) { set(filter.copy(not = ids - it)) }
            "days" -> PickerSheet(title = getString(R.string.issues_added), options = IssueFilter.DAYS, selected = filter.days, name = days, onDismiss = close) { close(); set(filter.copy(days = it)) }
            "sort" -> PickerSheet(title = getString(R.string.issues_sort), options = IssueFilter.Sort.entries.toList(), selected = filter.sort, name = sort, onDismiss = close) { close(); set(filter.copy(sort = it)) }
            "max" -> PickerSheet(title = getString(R.string.issues_max), options = IssueFilter.MAX, selected = filter.max, name = max, onDismiss = close) { close(); set(filter.copy(max = it)) }
        }
    }

    @Composable
    private fun OwnCard(version: Int, changed: () -> Unit) {
        val habits = kind == Widgets.Kind.HABITS
        val all = remember(version) {
            if (habits) Habits.list(this).orEmpty().map { it.id to it.title.ifBlank { getString(R.string.habit) } }
            else IssueRepos.all(this).map { (r, name) -> r.id to name }
        }
        val onGithub = remember(version) { if (habits) emptySet() else IssueRepos.all(this).filter { it.first.provider == "github" }.mapTo(HashSet()) { it.first.id } }
        SectionCard("This widget", if (habits) R.drawable.ic_habit else R.drawable.ic_issue) {
            if (habits) {
                var rings by remember { mutableStateOf(prefs.habitRings(shown)) }
                var weekly by remember { mutableStateOf(prefs.habitWeekly(shown)) }
                var start by remember { mutableIntStateOf(prefs.habitWeekStart(shown)) }
                var starting by remember { mutableStateOf(false) }
                SettingLabel("Layout")
                PillSegmented(listOf(false, true), rings, { getString(if (it) R.string.menu_rings else R.string.menu_days) }) {
                    rings = it
                    prefs.setHabitRings(shown, it)
                    HabitWidget.redrawAll(this@SettingsActivity)
                    changed()
                }
                if (!rings) {
                    SettingLabel("Days shown")
                    PillSegmented(listOf(false, true), weekly, { getString(if (it) R.string.menu_this_week else R.string.menu_week) }) {
                        weekly = it
                        prefs.setHabitWeekly(shown, it)
                        HabitWidget.redrawAll(this@SettingsActivity)
                        changed()
                    }
                }
                val name = { day: Int -> java.time.DayOfWeek.of(day).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) }
                if (!rings && weekly) NavRow(title = "Week starts on", subtitle = null, value = name(start)) { starting = true }
                if (!rings) Row(verticalAlignment = Alignment.CenterVertically) {
                    var parts by remember { mutableStateOf(prefs.habitParts(shown)) }
                    Box(Modifier.weight(1f)) { SettingLabel(getString(R.string.menu_parts)) }
                    Switch(checked = parts, onCheckedChange = {
                        parts = it
                        prefs.setHabitParts(shown, it)
                        Haptics.click(this@SettingsActivity)
                        HabitWidget.redrawAll(this@SettingsActivity)
                        changed()
                    })
                }
                var round by remember { mutableStateOf(prefs.habitRound(shown)) }
                SwitchRow("Tap past the goal to clear", round) {
                    round = it
                    prefs.setHabitRound(shown, it)
                    HabitWidget.redrawAll(this@SettingsActivity)
                    changed()
                }
                if (starting) PickerSheet(title = "Week starts on", options = (1..7).toList(), selected = start, name = name, onDismiss = { starting = false }) {
                    starting = false
                    start = it
                    prefs.setHabitWeekStart(shown, it)
                    HabitWidget.redrawAll(this@SettingsActivity)
                    changed()
                }
            }
            if (!habits && notify.value) {
                var told by remember { mutableStateOf(prefs.notifyIssues) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SettingLabel("Notify about new issues") }
                    Switch(checked = told, onCheckedChange = {
                        told = it
                        prefs.notifyIssues = it
                        Haptics.click(this@SettingsActivity)
                        Reminders.arm(this@SettingsActivity)
                    })
                }
            }
            var hidden by remember { mutableStateOf(prefs.hidden(shown).let { if (habits) it else it.mapTo(HashSet()) { r -> IssueRepos.id(r) } }) }
            var open by remember { mutableStateOf(false) }
            val count = all.count { it.first !in hidden }
            if (all.isNotEmpty()) NavRow(
                title = getString(if (habits) R.string.menu_habits else R.string.menu_repos), subtitle = null,
                value = if (count == all.size) getString(R.string.menu_all) else getString(R.string.menu_some, count, all.size),
            ) { open = true }
            if (open) ChecksSheet(
                getString(if (habits) R.string.menu_habits else R.string.menu_repos), all, hidden,
                icon = { id -> if (habits) null else if (id in onGithub) R.drawable.ic_github else R.drawable.ic_repo }, onDismiss = { open = false },
            ) {
                hidden = it
                prefs.setHidden(shown, it)
                if (habits) HabitWidget.redrawAll(this@SettingsActivity) else IssueWidget.redrawAll(this@SettingsActivity)
                changed()
            }
            if (!habits) IssueFilters(version, changed)
        }
    }

    /** The widget as it looks now, over the real wallpaper (see the hole in the page behind it). */
    @Composable
    private fun Preview(opacity: Int, version: Int, fontSize: Int, onBounds: (Rect) -> Unit) {
        // The header and up to three lines, or room for what an empty widget shows.
        val tall = remember(version) {
            when (kind) {
                Widgets.Kind.TASKS -> {
                    val lines = Lists.lines(this, shown, LocalDate.now()).take(3)
                    if (lines.isNotEmpty()) lines.sumOf { if (it is Line.Task) 54.0 else 32.0 } else if (TodayWidget.otterOver(this, shown)) 190.0 else null
                }
                Widgets.Kind.HABITS -> Habits.shown(this, shown)?.takeIf { it.isNotEmpty() }?.let { all -> if (prefs.habitRings(shown)) 112.0 else HabitWidget.lines(all, prefs.habitParts(shown)).take(4).sumOf { if (it is HabitLine.One) 34.0 else 28.0 } }
                Widgets.Kind.ISSUES -> IssueWidget.lines(this, shown).take(4).takeIf { it.isNotEmpty() }?.sumOf { if (it is IssueWidget.Line.One) 46.0 else 28.0 }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                // Unclipped bounds: when scrolled partly under the header, the header covers the rest.
                .onGloballyPositioned { onBounds(Rect(it.positionInRoot(), it.size.toSize())) }
                .padding(12.dp),
        ) {
            AndroidView(
                factory = { WidgetPreview(it, shown, kind) },
                update = { it.show(opacity, listOf(version, Fonts.version, fontSize, painted.intValue)) },
                modifier = Modifier.fillMaxWidth().height(if (tall == null) 120.dp else (if (prefs.headerHidden(shown)) 14.dp else 48.dp) + tall.dp * maxOf(1f, fontSize / 100f)),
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
        private const val PAGE = "page"
        /** Opened from another page, which is behind it. */
        private const val FROM_HOME = "fromHome"

        fun intent(context: Context, page: Page): Intent = Intent(context, SettingsActivity::class.java).putExtra(PAGE, page.name)
        private val CHOICES = listOf(15, 30, 60, LIVE)
    }
}

/**
 * The widget drawn in the app: the same layouts a launcher gets, filled from the cached tasks. It
 * is only to look at, so touches pass through to the page (which scrolls) and its buttons do nothing.
 */
private class WidgetPreview(context: Context, private val shown: Int, private val kind: Widgets.Kind) : FrameLayout(context) {
    private var drawn: List<Int>? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    private fun fill(list: android.widget.AbsListView, rows: List<android.widget.RemoteViews>) {
        list.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = rows[position].apply(context, parent)
        }
    }

    fun show(opacity: Int, version: List<Int>) {
        if (drawn != version) {
            drawn = version
            removeAllViews()
            val today = LocalDate.now()
            // As wide as the page, less its own space at the sides and the preview's.
            val wide = resources.displayMetrics.let { it.widthPixels - (2 * (16 + 12) * it.density).toInt() }
            val widget: View
            when (kind) {
                Widgets.Kind.TASKS -> {
                    val rows = Lists.lines(context, shown, today).take(4)
                    widget = TodayWidget.frame(context, shown, wide).apply(context, this)
                    fill(widget.findViewById(R.id.list), rows.map { RowViews.line(context, it, today, wide) })
                    widget.findViewById<View>(R.id.list).visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
                    widget.findViewById<View>(R.id.empty).visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                }
                Widgets.Kind.HABITS -> {
                    val rings = Prefs(context).habitRings(shown)
                    widget = HabitWidget.frame(context, shown, wide, preview = true).apply(context, this)
                    fill(widget.findViewById(if (rings) R.id.rings else R.id.list), HabitWidget.lines(Habits.shown(context, shown).orEmpty(), !rings && Prefs(context).habitParts(shown)).take(4).let { all -> all.map { l -> HabitWidget.line(Look.of(context, shown), l, today, wide, rings, Prefs(context).habitWeek(shown), streaks = HabitWidget.streaks(Look.of(context, shown), all)) } })
                }
                Widgets.Kind.ISSUES -> {
                    widget = IssueWidget.frame(context, shown, wide, preview = true).apply(context, this)
                    fill(widget.findViewById(R.id.list), IssueWidget.lines(context, shown).take(5).map { IssueWidget.line(Look.of(context, shown), shown, it, wide) })
                }
            }
            addView(widget, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val base = (if (kind == Widgets.Kind.TASKS) null else Theme.both(Look.of(context, shown), R.color.base))?.let { if (dark) it.second else it.first } ?: context.getColor(R.color.base)
        // As the widget does it: the colour carries the opacity.
        findViewById<ImageView>(R.id.background)?.apply {
            visibility = View.VISIBLE
            imageAlpha = 255
            imageTintList = android.content.res.ColorStateList.valueOf((base and 0x00ffffff) or ((opacity * 255 / 100) shl 24))
        }
    }
}
