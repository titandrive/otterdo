package io.github.titandrive.otterdo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What a tap on a widget with nothing on its list opens. */
enum class EmptyTap(val title: String) {
    OPENTODO("OpenTodo"), ADD("Quick add"), YAPPER("Yapper");

    companion object {
        /** The one stored as [name]; OpenTodo until another is chosen. */
        fun of(name: String?): EmptyTap = entries.firstOrNull { it.name == name } ?: OPENTODO
    }
}

/** The choices for [Prefs.daysAhead]; 0 is no limit. */
val AHEAD = listOf(0, 1, 3, 7, 14, 30, 90)

/**
 * The app's settings. The API token never leaves the phone except as the Authorization header to
 * the configured server; at rest it is encrypted with a key held in the Android Keystore.
 */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val look = Look.id(context)

    /** Where the look's setting [name] is kept: the app's, or the one of the widget this was made for ([Look]). */
    private fun own(name: String) = if (look == null) name else "$name@$look"

    /** Gives the widget [id] its own copy of the app's look, once. */
    fun settle(id: Int) {
        if (p.getBoolean("look@$id", false)) return
        val all = p.all
        val e = p.edit().putBoolean("look@$id", true)
        for (k in Look.KEYS) when (val v = all[k]) {
            is String -> e.putString("$k@$id", v)
            is Int -> e.putInt("$k@$id", v)
            is Boolean -> e.putBoolean("$k@$id", v)
        }
        e.apply()
    }

    /** The font files in use, the app's and the widgets'. */
    fun fontFiles(): Set<String> = p.all.filterKeys { it.substringBefore('@') == "fontFile" }.values.filterIsInstance<String>().toSet()

    /** The server's address without a trailing slash, e.g. `https://todo.example.com`; empty until set up. */
    var server: String
        get() = p.getString("server", "").orEmpty()
        set(v) = p.edit().putString("server", v.trim().trimEnd('/')).apply()

    var token: String?
        get() = p.getString("token", null)?.let { Sealed.open(it) }
        // Another token may be another account: its names are read anew.
        set(v) = p.edit().putString("token", v?.takeIf { it.isNotBlank() }?.let { Sealed.seal(it.trim()) }).remove("namesCursor").apply()

    val configured: Boolean get() = server.isNotEmpty() && p.contains("token")

    /** The user's own Anthropic API key, for Yapper: kept as the token is, and sent to Anthropic alone. */
    var claudeKey: String?
        get() = p.getString("claudeKey", null)?.let { Sealed.open(it) }
        set(v) = p.edit().putString("claudeKey", v?.takeIf { it.isNotBlank() }?.let { Sealed.seal(it.trim()) }).apply()

    /** The same for OpenAI. */
    var openaiKey: String?
        get() = p.getString("openaiKey", null)?.let { Sealed.open(it) }
        set(v) = p.edit().putString("openaiKey", v?.takeIf { it.isNotBlank() }?.let { Sealed.seal(it.trim()) }).apply()

    /** Who Yapper asks. */
    var maker: Maker
        get() = Maker.of(p.getString("maker", null))
        set(v) = p.edit().putString("maker", v.name).apply()

    fun key(of: Maker): String? = if (of == Maker.CHATGPT) openaiKey else claudeKey

    fun setKey(of: Maker, key: String?) {
        if (of == Maker.CHATGPT) openaiKey = key else claudeKey = key
    }

    /** The one chosen, with its key, or null while it has none. */
    val assistant: Assistant? get() = maker.let { m -> key(m)?.let { m.with(it) } }

    /** The signed-in account's id, to leave out tasks assigned to someone else as the app's Today does. */
    var userId: String?
        get() = p.getString("userId", null)
        set(v) = p.edit().putString("userId", v).apply()

    var userName: String?
        get() = p.getString("userName", null)
        set(v) = p.edit().putString("userName", v).apply()

    /** The account has "Complete subtasks with parent" turned off, as the last refresh said. */
    var keepSteps: Boolean
        get() = p.getBoolean("keepSteps", false)
        set(v) = p.edit().putBoolean("keepSteps", v).apply()

    /** The account's names for priorities 1 to 4, empty for one without ([Priorities]), and up to where in the server's log they are known; -1 before a first read. */
    var priorityNames: List<String>
        get() = p.getString("priorityNames", null)?.split('\n').orEmpty()
        set(v) = p.edit().putString("priorityNames", v.joinToString("\n")).apply()
    var namesCursor: Long
        get() = p.getLong("namesCursor", -1)
        set(v) = p.edit().putLong("namesCursor", v).apply()
    var namesGeneration: String
        get() = p.getString("namesGeneration", null).orEmpty()
        set(v) = p.edit().putString("namesGeneration", v).apply()

    /** When the last task finished today was, unix ms, as of the last refresh; 0 for none. */
    var lastFinished: Long
        get() = p.getLong("lastFinished", 0)
        set(v) = p.edit().putLong("lastFinished", v).apply()

    /** When the last refresh succeeded, unix ms; 0 before the first. */
    var lastSync: Long
        get() = p.getLong("lastSync", 0)
        set(v) = p.edit().putLong("lastSync", v).apply()

    /** Why the last refresh failed, in words for the widget and the settings screen; null after a success. */
    var lastError: String?
        get() = p.getString("lastError", null)
        set(v) = p.edit().putString("lastError", v).apply()

    /** Minutes between background refreshes; Android runs periodic jobs no more often than every 15. */
    var intervalMinutes: Int
        get() = p.getInt("interval", 15)
        set(v) = p.edit().putInt("interval", v.coerceAtLeast(15)).apply()

    /** The widget's background, 0 (clear, the wallpaper shows through) to 100 (solid). */
    var opacity: Int
        get() = p.getInt(own("opacity"), 0)
        set(v) = p.edit().putInt(own("opacity"), v.coerceIn(0, 100)).apply()

    /** The Inbox has every task without a project, those with a date too; else only what OpenTodo has in its own. */
    var inboxDated: Boolean
        get() = p.getBoolean("inboxDated", true)
        set(v) = p.edit().putBoolean("inboxDated", v).apply()

    /** Keep a connection to the server open and refresh the moment something changes (off unless turned on). */
    var live: Boolean
        get() = p.getBoolean("live", false)
        set(v) = p.edit().putBoolean("live", v).apply()

    /** A click for every tap on the widget, in its panes and in Settings ([Haptics]). */
    var haptics: Boolean
        get() = p.getBoolean("haptics", true)
        set(v) = p.edit().putBoolean("haptics", v).apply()

    /** Show the account's reminders as this app's own notifications (off unless turned on). */
    var notify: Boolean
        get() = p.getBoolean("notify", true)
        set(v) = p.edit().putBoolean("notify", v).apply()

    /** Tell of new issues too, while [notify] is on. */
    var notifyIssues: Boolean
        get() = p.getBoolean("notifyIssues", true)
        set(v) = p.edit().putBoolean("notifyIssues", v).apply()

    /** How many minutes Snooze on a notification puts a reminder off. */
    var snoozeMinutes: Int
        get() = p.getInt("snoozeMinutes", 10).takeIf { it in Reminders.SNOOZES } ?: 10
        set(v) = p.edit().putInt("snoozeMinutes", v).apply()

    /** How many days after today Upcoming goes; 0 for all there are. */
    var daysAhead: Int
        get() = p.getInt("daysAhead", 0).takeIf { it in AHEAD } ?: 0
        set(v) = p.edit().putInt("daysAhead", v).apply()

    /** The font the user added: the file it is kept in and its name, and which font is in use, of [Fonts]' kinds. */
    var fontFile: String
        get() = p.getString(own("fontFile"), null).orEmpty()
        set(v) = p.edit().putString(own("fontFile"), v).apply()
    var fontName: String
        get() = p.getString(own("fontName"), null).orEmpty()
        set(v) = p.edit().putString(own("fontName"), v).apply()
    var font: String
        get() = p.getString(own("font"), null) ?: Fonts.INTER
        set(v) = p.edit().putString(own("font"), v).apply()

    /** How large the words are, in percent of what they are by the phone's own setting. */
    var fontSize: Int
        get() = p.getInt(own("fontSize"), 100)
        set(v) = p.edit().putInt(own("fontSize"), v.coerceIn(Fonts.SIZES)).apply()

    /** Which otter an all-finished Today shows, of [AllDone.OTTERS]. */
    var otter: String
        get() = p.getString("otter", null)?.takeIf { it in AllDone.OTTERS } ?: AllDone.BROWN
        set(v) = p.edit().putString("otter", v).apply()

    var emptyTap: EmptyTap
        get() = EmptyTap.of(p.getString("emptyTap", null))
        set(v) = p.edit().putString("emptyTap", v.name).apply()

    /** When [notify] was turned on, unix ms: reminders from before it are not this app's to show. */
    var notifySince: Long
        get() = p.getLong("notifySince", 0)
        set(v) = p.edit().putLong("notifySince", v).apply()

    /** The reminders the last refresh brought, as [ReminderPlan.key]s, and when that was (0: none yet). */
    val known: Set<String>
        get() = p.getStringSet("known", null)?.toSet().orEmpty()
    val knownAt: Long
        get() = p.getLong("knownAt", 0)

    fun setKnown(keys: Set<String>, at: Long) = p.edit().putStringSet("known", keys).putLong("knownAt", at).apply()

    /** The reminders already shown, as [ReminderPlan.key]s. */
    var shown: Set<String>
        get() = p.getStringSet("shown", null)?.toSet().orEmpty()
        set(v) = p.edit().putStringSet("shown", v).apply()

    /** The theme for light and for dark: a [Skin] as JSON, or empty for this app's own colours. */
    var themeLight: String
        get() = p.getString(own("themeLight"), null).orEmpty()
        set(v) = p.edit().putString(own("themeLight"), v).apply()

    var themeDark: String
        get() = p.getString(own("themeDark"), null).orEmpty()
        set(v) = p.edit().putString(own("themeDark"), v).apply()

    /** The theme is the one chosen in OpenTodo ([accountLight], [accountDark]), not one picked here. */
    var themeFollow: Boolean
        get() = p.getBoolean(own("themeFollow"), true)
        set(v) = p.edit().putBoolean(own("themeFollow"), v).apply()

    /** The account's theme for light and for dark as last read, as keys (`user:<id>`, …); empty before a first read. */
    var accountLight: String
        get() = p.getString("accountLight", null).orEmpty()
        set(v) = p.edit().putString("accountLight", v).apply()

    var accountDark: String
        get() = p.getString("accountDark", null).orEmpty()
        set(v) = p.edit().putString("accountDark", v).apply()

    /** `system` (as the phone), `light` or `dark`. */
    var themeMode: String
        get() = p.getString(own("themeMode"), null)?.takeIf { it == "light" || it == "dark" } ?: "system"
        set(v) = p.edit().putString(own("themeMode"), v).apply()

    /** Reminders snoozed on this phone, as JSON: `[{id, of, task, title, at}]` (see [Reminders.snooze]). */
    var snoozed: String
        get() = p.getString("snoozed", null) ?: "[]"
        set(v) = p.edit().putString("snoozed", v).apply()

    /** Where quick add puts a task whose line names no project ([AddTo]), and the project the last one went to (empty: the Inbox). */
    var addTo: String
        get() = p.getString("addTo", null).orEmpty()
        set(v) = p.edit().putString("addTo", v).apply()

    /** The same for Yapper, which can also go by the projects' notes, as it does until another is chosen. */
    // Stored under the name the feature had first, so what was chosen stays.
    var yapperTo: String
        get() = p.getString("blatherTo", null) ?: AddTo.SMART
        set(v) = p.edit().putString("blatherTo", v).apply()

    /** The tasks Yapper last added to, by id, the latest first. */
    var yapperInto: List<String>
        get() = p.getString("yapperInto", null).orEmpty().split(' ').filter { it.isNotEmpty() }
        set(v) = p.edit().putString("yapperInto", v.distinct().take(20).joinToString(" ")).apply()

    /** With [AddTo.SMART]: a task no project's note covers goes to the likeliest project all the same, not to the Inbox. */
    var yapperChooses: Boolean
        get() = p.getBoolean("yapperChooses", true)
        set(v) = p.edit().putBoolean("yapperChooses", v).apply()

    /** Whether [YapLog] keeps what is said. */
    var yapLog: Boolean
        get() = p.getBoolean("yapLog", false)
        set(v) = p.edit().putBoolean("yapLog", v).apply()

    /** Quick add stays open after a task is added, for the next one. */
    var addStays: Boolean
        get() = p.getBoolean("addStays", true)
        set(v) = p.edit().putBoolean("addStays", v).apply()

    var addedTo: String
        get() = p.getString("addedTo", null).orEmpty()
        set(v) {
            p.edit().putString("addedTo", v).apply()
            used(v)
        }

    /** The order projects are listed in. */
    var projectOrder: ProjectOrder
        get() = ProjectOrder.of(p.getString("projectOrder", null))
        set(v) = p.edit().putString("projectOrder", v.name).apply()

    /** When a task was last put in each project on this phone, unix ms. */
    val projectsUsed: Map<String, Long>
        get() = try {
            val o = org.json.JSONObject(p.getString("projectsUsed", null) ?: "{}")
            o.keys().asSequence().associateWith { o.optLong(it, 0) }
        } catch (e: org.json.JSONException) {
            emptyMap()
        }

    /** A task went to [project] just now. */
    fun used(project: String?) {
        if (project.isNullOrEmpty()) return
        p.edit().putString("projectsUsed", org.json.JSONObject(projectsUsed + (project to System.currentTimeMillis())).toString()).apply()
    }

    /** The buttons of a reminder's notification in their order, and those shown ([NotifButtons]), as names with commas; null until changed. */
    var notifButtons: String?
        get() = p.getString("notifButtons", null)
        set(v) = p.edit().putString("notifButtons", v).apply()

    var notifButtonsShown: String?
        get() = p.getString("notifButtonsShown", null)
        set(v) = p.edit().putString("notifButtonsShown", v).apply()

    /** The buttons of a task's pane in their order, and those left out ([TaskButtons]), as names with commas. */
    var taskButtons: String
        get() = p.getString("taskButtons", null).orEmpty()
        set(v) = p.edit().putString("taskButtons", v).apply()

    var taskButtonsHidden: String
        get() = p.getString("taskButtonsHidden", null).orEmpty()
        set(v) = p.edit().putString("taskButtonsHidden", v).apply()

    /** The day weeks begin with where a task's date is picked, and "Next week" means, 1 (Monday) to 7 (Sunday); the phone's own until chosen. */
    var weekStart: Int
        get() = p.getInt("weekStart", java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).firstDayOfWeek.value)
        set(v) {
            // The habits widgets went by this one too until they chose: they stay with what it was.
            val before = weekStart
            p.edit().apply { if (!p.contains("habitWeekStart")) putInt("habitWeekStart", before) }.putInt("weekStart", v.coerceIn(1, 7)).apply()
        }

    /** The day "This weekend" means, 1 (Monday) to 7 (Sunday); Saturday until chosen. */
    var weekend: Int
        get() = p.getInt("weekend", 6)
        set(v) = p.edit().putInt("weekend", v.coerceIn(1, 7)).apply()

    /** What the widget [id] lists; Today, unnarrowed, until its menu says otherwise. */
    /** Where the Inbox has no dated tasks, there is nothing for [ViewSpec.noDate] to leave out. */
    fun view(id: Int): ViewSpec = ViewSpec.parse(p.getString("view.$id", null)).let { if (inboxDated) it else it.copy(noDate = false) }

    fun setView(id: Int, spec: ViewSpec) = p.edit().putString("view.$id", spec.toJson().toString()).apply()

    fun forgetView(id: Int) = p.edit().remove("view.$id").remove("habits.$id").remove("weekly.$id").remove("issueMax.$id").remove("issueSort.$id").remove("issueDays.$id").remove("issueOnly.$id").remove("issueNot.$id").remove("issueFolded.$id").remove("issueOpened.$id").remove("noHeader.$id").remove("habitParts.$id").remove("habitRound.$id").remove("weekFrom.$id").remove("hidden.$id").remove("look@$id").apply { Look.KEYS.forEach { remove("$it@$id") } }.apply()

    /** The widget [id] is its list alone, without the title and the buttons over it. */
    fun headerHidden(id: Int): Boolean = p.getBoolean("noHeader.$id", false)

    fun setHeaderHidden(id: Int, on: Boolean) = p.edit().putBoolean("noHeader.$id", on).apply()

    /** The habits widget [id] shows today alone, as large rings, not seven days. */
    fun habitRings(id: Int): Boolean = p.getBoolean("habits.$id", false)

    fun setHabitRings(id: Int, on: Boolean) = p.edit().putBoolean("habits.$id", on).apply()

    /** Its habits stand under the time of day they are for, when it shows seven days. */
    fun habitParts(id: Int): Boolean = p.getBoolean("habitParts.$id", false)

    fun setHabitParts(id: Int, on: Boolean) = p.edit().putBoolean("habitParts.$id", on).apply()

    /** A tap on a habit with an amount that is at its goal clears the day, where it counts on otherwise. */
    fun habitRound(id: Int): Boolean = p.getBoolean("habitRound.$id", false)

    fun setHabitRound(id: Int, on: Boolean) = p.edit().putBoolean("habitRound.$id", on).apply()

    /** Its seven days are those of this week, not the last seven. */
    fun habitWeekly(id: Int): Boolean = p.getBoolean("weekly.$id", false)

    fun setHabitWeekly(id: Int, on: Boolean) = p.edit().putBoolean("weekly.$id", on).apply()

    /** The day its week starts on, 1 for Monday, whatever the tasks' calendar has. */
    fun habitWeekStart(id: Int): Int = p.getInt("weekFrom.$id", p.getInt("habitWeekStart", weekStart)).coerceIn(1, 7)

    fun setHabitWeekStart(id: Int, day: Int) = p.edit().putInt("weekFrom.$id", day).apply()

    /** The day the dots of the widget [id] start on, or null when they are the last seven days. */
    fun habitWeek(id: Int): java.time.DayOfWeek? = if (habitWeekly(id)) java.time.DayOfWeek.of(habitWeekStart(id)) else null

    /** What the issues widget [id] shows of the repositories picked for it, and in which order. */
    fun issueFilter(id: Int): IssueFilter = IssueFilter(
        max = p.getInt("issueMax.$id", 0),
        sort = IssueFilter.Sort.entries.find { it.name == p.getString("issueSort.$id", null) } ?: IssueFilter.Sort.NEWEST,
        days = p.getInt("issueDays.$id", 0),
        only = p.getStringSet("issueOnly.$id", null)?.toSet().orEmpty(),
        not = p.getStringSet("issueNot.$id", null)?.toSet().orEmpty(),
    )

    fun setIssueFilter(id: Int, f: IssueFilter) {
        val e = p.edit().putInt("issueMax.$id", f.max).putString("issueSort.$id", f.sort.name).putInt("issueDays.$id", f.days).putStringSet("issueOnly.$id", f.only).putStringSet("issueNot.$id", f.not)
        // Another number starts with every repository cut to it.
        if (f.max != issueFilter(id).max) e.remove("issueOpened.$id")
        e.apply()
    }

    /** The repositories ([IssueRepos.id]) folded to their name in the issues widget [id], and those that show all they have. */
    fun issueFolded(id: Int): Set<String> = p.getStringSet("issueFolded.$id", null)?.toSet().orEmpty()

    fun setIssueFolded(id: Int, repos: Set<String>) = p.edit().putStringSet("issueFolded.$id", repos).apply()

    fun issueOpened(id: Int): Set<String> = p.getStringSet("issueOpened.$id", null)?.toSet().orEmpty()

    fun setIssueOpened(id: Int, repos: Set<String>) = p.edit().putStringSet("issueOpened.$id", repos).apply()

    /** The repositories connected in OpenTodo ([IssueRepos]), as JSON, and when they were read, unix ms. */
    var issueRepos: String
        get() = p.getString("issueRepos", null) ?: "[]"
        set(v) = p.edit().putString("issueRepos", v).apply()
    var issueReposAt: Long
        get() = p.getLong("issueReposAt", 0)
        set(v) = p.edit().putLong("issueReposAt", v).apply()

    /** What the widget [id] leaves out: habits by id, or repositories. Those and not the picked ones, so a new one shows. */
    fun hidden(id: Int): Set<String> = p.getStringSet("hidden.$id", null)?.toSet().orEmpty()

    fun setHidden(id: Int, hidden: Set<String>) = p.edit().putStringSet("hidden.$id", hidden).apply()

    /** This install's name on the server's event stream: random, made once. */
    val device: String
        get() = p.getString("device", null) ?: ("widget-" + java.util.UUID.randomUUID().toString()).also { p.edit().putString("device", it).apply() }

    fun api(): Api? {
        val t = token ?: return null
        return if (server.isEmpty()) null else Api(server, t)
    }

    fun signOut() {
        p.edit().remove("issueRepos").remove("issueReposAt").remove("token").remove("userId").remove("userName").remove("priorityNames").remove("namesCursor").remove("lastSync").remove("lastFinished").remove("lastError").apply()
    }
}

/** AES-256-GCM with a Keystore key that cannot be exported: `base64(iv || ciphertext)`. */
private object Sealed {
    private const val ALIAS = "otterdo-secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    /** Null when the stored value cannot be read (a restored backup without the key): the user enters the token again. */
    fun open(sealed: String): String? = try {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
        String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}
