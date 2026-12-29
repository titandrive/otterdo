package io.github.titandrive.otterdo

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A theme of OpenTodo's as its web app shows it: [tokens] are its colours by OpenTodo's names
 * (`surface`, `muted`, `accent`, `hue-red-solid`, …), each `#rrggbb`, all of them derived by
 * OpenTodo's own code (see `parser/themes.mjs`). [key] is the theme as OpenTodo names a choice:
 * `builtin:<id>`, `instance:<id>` (the server's) or `user:<id>` (one of the account's own).
 */
data class Skin(val key: String, val name: String, val author: String, val kind: String, val tokens: Map<String, String>, val family: String? = null) {
    val dark get() = kind == "dark"

    fun toJson(): JSONObject = JSONObject().put("key", key).put("name", name).put("author", author).put("kind", kind)
        .put("colors", JSONObject().apply { tokens.forEach { (k, v) -> put(k, v) } }).apply { family?.let { put("family", it) } }

    companion object {
        /** From the theme script's answer or the cache; [key] names it when the object does not. */
        fun parse(o: JSONObject?, key: String? = null): Skin? {
            o ?: return null
            val colors = o.optJSONObject("colors") ?: return null
            val kind = o.optString("kind").takeIf { it == "light" || it == "dark" } ?: return null
            val tokens = LinkedHashMap<String, String>()
            for (k in colors.keys()) tokens[k] = colors.optString(k)
            val name = o.optString("name").ifEmpty { o.optString("id") }
            return Skin(key ?: o.optString("key").ifEmpty { return null }, name, o.optString("author"), kind, tokens, o.optString("family").ifEmpty { null })
        }

        fun parse(text: String?): Skin? = if (text.isNullOrEmpty()) null else try { parse(JSONObject(text)) } catch (e: Exception) { null }

        fun list(text: String?, prefix: String? = null): List<Skin> = try {
            val a = JSONArray(text.orEmpty())
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { parse(it, prefix?.let { p -> p + it.optString("id") }) } }
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/** How an OpenTodo theme's colours become this app's. */
object Skins {
    /**
     * This app's colours, named after the Catppuccin palette it was drawn in, and the OpenTodo
     * colour each takes. The panes and the widget stand on OpenTodo's `surface`, where its lists
     * do; `mauve` is the accent as text and icons, `accent_fill` the accent as a filled button.
     */
    val TOKENS: Map<String, String> = linkedMapOf(
        "base" to "surface", "mantle" to "canvas", "crust" to "sunken",
        "surface0" to "raised", "surface1" to "selected", "surface2" to "border-input",
        "overlay0" to "faint", "overlay1" to "faint", "overlay2" to "faint",
        "subtext0" to "muted", "subtext1" to "muted", "muted" to "faint", "text" to "text",
        "mauve" to "accent-text", "accent_fill" to "accent", "on_accent" to "on-accent",
        "red" to "danger", "peach" to "p2", "yellow" to "hue-yellow-solid", "green" to "success",
        "teal" to "hue-teal-solid", "sky" to "hue-cyan-solid", "blue" to "p3", "lavender" to "hue-indigo-solid",
        "pink" to "hue-pink-solid", "violet" to "hue-violet-solid",
    )

    /** `#rrggbb` as an opaque colour. */
    fun rgb(hex: String?): Int? {
        val h = hex?.trim()?.removePrefix("#") ?: return null
        if (h.length != 6) return null
        return h.toIntOrNull(16)?.let { it or (0xff shl 24) }
    }

    /** This app's colours for a theme's [tokens]; one the theme lacks is left out and keeps its own value. */
    fun colors(tokens: Map<String, String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((mine, theirs) in TOKENS) rgb(tokens[theirs])?.let { out[mine] = it }
        return out
    }

    /** A theme in miniature: its page, the edge around it, its text and three of its colours. */
    fun swatch(tokens: Map<String, String>): Swatch? {
        fun c(name: String) = rgb(tokens[name])
        return Swatch(c("surface") ?: return null, c("canvas") ?: return null, c("text") ?: return null, listOfNotNull(c("accent"), c("p2"), c("p3")))
    }
}

class Swatch(val page: Int, val edge: Int, val text: Int, val dots: List<Int>)

/**
 * A theme as it is chosen: its light and its dark variant, as OpenTodo pairs them. A theme
 * published for one side only has the other null, and that side keeps this app's own colours.
 */
class Family(val name: String, val light: Skin?, val dark: Skin?) {
    val detail get() = if (light != null && dark != null) "Light and dark" else if (dark != null) "Dark only" else "Light only"
    val source get() = (light ?: dark)?.key?.substringBefore(':').orEmpty()

    /** The variant for [dark], else the one there is. */
    fun side(dark: Boolean): Skin? = (if (dark) this.dark else light) ?: light ?: this.dark

    fun isChosen(lightKey: String?, darkKey: String?) = light?.key == lightKey && dark?.key == darkKey
}

object Families {
    private val SIDE = Regex("[\\s\\-_(\\[]*\\b(light|dark|day|night|dawn|dusk)\\b[)\\]]*", RegexOption.IGNORE_CASE)

    /** A theme's name without the word that says its side: "Mine (dark)" and "Mine Light" are both "Mine". */
    fun stem(name: String): String = SIDE.replace(name, "").trim().ifEmpty { name.trim() }

    /**
     * [skins] as families, in their order. OpenTodo's own name their family; a theme of the
     * server's or the account's is paired with the one of the other side that has its name but
     * for the word "light" or "dark", when there is exactly one.
     */
    fun of(skins: List<Skin>): List<Family> {
        fun group(s: Skin) = s.key.substringBefore(':') + ":" + (s.family ?: stem(s.name).lowercase())
        val groups = LinkedHashMap<String, MutableList<Skin>>()
        for (s in skins) groups.getOrPut(group(s)) { ArrayList() }.add(s)
        val out = ArrayList<Family>()
        for (members in groups.values) {
            val light = members.filter { !it.dark }
            val dark = members.filter { it.dark }
            if (light.size == 1 && dark.size == 1) out.add(Family(shared(light[0].name, dark[0].name), light[0], dark[0]))
            else members.forEach { out.add(Family(it.name, it.takeIf { s -> !s.dark }, it.takeIf { s -> s.dark })) }
        }
        return out
    }

    /** The words two names begin with alike ("Catppuccin Latte", "Catppuccin Mocha"), else what is left of the first without its side. */
    private fun shared(a: String, b: String): String {
        val x = a.split(' ')
        val y = b.split(' ')
        var n = 0
        while (n < x.size && n < y.size && x[n].equals(y[n], ignoreCase = true)) n++
        return if (n > 0) x.take(n).joinToString(" ") else stem(a)
    }
}

/**
 * A resource table of colours, in the format of an APK's `resources.arsc`, that Android lays over
 * this app's own: the values in [day] apply in light mode and those in [night] in dark. Entries
 * are by index into the colour type [type] of the package [id] (a resource id is
 * `0xPPTTEEEE`); [names] are the entries' names by index.
 */
object Arsc {
    private const val NO_ENTRY = -1
    private const val TYPE_INT_COLOR_ARGB8 = 0x1c
    private const val SPEC_PUBLIC = 0x40000000
    private const val UI_MODE_NIGHT_YES = 0x20

    fun table(packageName: String, id: Int, type: Int, names: Map<Int, String>, day: Map<Int, Int>?, night: Map<Int, Int>?): ByteArray {
        val count = (names.keys.maxOrNull() ?: -1) + 1
        val keys = names.values.distinct()
        val typePool = pool((1..type).map { if (it == type) "color" else "?$it" })
        val keyPool = pool(keys)
        val spec = chunk(0x0202, 16, 4 * count) {
            put(type.toByte()); put(0); putShort(0); putInt(count)
            repeat(count) { putInt(SPEC_PUBLIC) }
        }
        fun values(of: Map<Int, Int>, dark: Boolean): ByteArray {
            val present = (0 until count).filter { it in of && it in names }
            return chunk(0x0201, 84, 4 * count + 16 * present.size) {
                put(type.toByte()); put(0); putShort(0); putInt(count); putInt(84 + 4 * count)
                // The configuration these values are for: any, or night (which the build tools file under API 8).
                val config = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
                config.putInt(0, 64)
                if (dark) {
                    config.putShort(24, 8)
                    config.put(29, UI_MODE_NIGHT_YES.toByte())
                }
                put(config.array())
                for (i in 0 until count) putInt(if (i in present) 16 * present.indexOf(i) else NO_ENTRY)
                for (i in present) {
                    putShort(8); putShort(0); putInt(keys.indexOf(names.getValue(i)))
                    putShort(8); put(0); put(TYPE_INT_COLOR_ARGB8.toByte()); putInt(of.getValue(i))
                }
            }
        }
        val types = listOfNotNull(day?.let { values(it, false) }, night?.let { values(it, true) })
        val body = typePool.size + keyPool.size + spec.size + types.sumOf { it.size }
        val pkg = chunk(0x0200, 288, body) {
            putInt(id)
            val name = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
            packageName.take(127).forEach { name.putChar(it) }
            put(name.array())
            putInt(288); putInt(0); putInt(288 + typePool.size); putInt(0); putInt(0)
            put(typePool); put(keyPool); put(spec)
            types.forEach { put(it) }
        }
        val global = pool(emptyList())
        return chunk(0x0002, 12, global.size + pkg.size) {
            putInt(1)
            put(global); put(pkg)
        }
    }

    /** A chunk: its 8-byte head (kind, header size, whole size), then what [write] puts. */
    private fun chunk(kind: Int, header: Int, rest: Int, write: ByteBuffer.() -> Unit): ByteArray {
        val b = ByteBuffer.allocate(header + rest).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(kind.toShort()); b.putShort(header.toShort()); b.putInt(header + rest)
        b.write()
        check(!b.hasRemaining()) { "chunk $kind: ${b.remaining()} bytes unwritten" }
        return b.array()
    }

    /** A string pool in UTF-8. */
    private fun pool(strings: List<String>): ByteArray {
        val data = ByteArrayOutputStream()
        val at = IntArray(strings.size)
        strings.forEachIndexed { i, s ->
            val bytes = s.toByteArray(Charsets.UTF_8)
            require(s.length < 128 && bytes.size < 128) { "too long a name: $s" }
            at[i] = data.size()
            data.write(s.length); data.write(bytes.size); data.write(bytes); data.write(0)
        }
        while (data.size() % 4 != 0) data.write(0)
        return chunk(0x0001, 28, 4 * strings.size + data.size()) {
            putInt(strings.size); putInt(0); putInt(0x100); putInt(28 + 4 * strings.size); putInt(0)
            at.forEach { putInt(it) }
            put(data.toByteArray())
        }
    }
}

/**
 * The themes chosen in Settings, laid over this app's colour resources, so every pane, drawable
 * and style takes them without knowing. The widget is drawn by the launcher, which reads this
 * app's resources itself and sees none of that: it is given each colour by value, for light and
 * for dark ([pair]). From Android 12, where both are possible.
 */
object Theme {
    private const val TAG = "Otterdo"

    val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** This app's colours by name. */
    val IDS: Map<String, Int> by lazy {
        mapOf(
            "base" to R.color.base, "mantle" to R.color.mantle, "crust" to R.color.crust,
            "surface0" to R.color.surface0, "surface1" to R.color.surface1, "surface2" to R.color.surface2,
            "overlay0" to R.color.overlay0, "overlay1" to R.color.overlay1, "overlay2" to R.color.overlay2,
            "subtext0" to R.color.subtext0, "subtext1" to R.color.subtext1, "muted" to R.color.muted, "text" to R.color.text,
            "mauve" to R.color.mauve, "accent_fill" to R.color.accent_fill, "on_accent" to R.color.on_accent,
            "red" to R.color.red, "peach" to R.color.peach, "yellow" to R.color.yellow, "green" to R.color.green,
            "teal" to R.color.teal, "sky" to R.color.sky, "blue" to R.color.blue, "lavender" to R.color.lavender,
            "pink" to R.color.pink, "violet" to R.color.violet,
        )
    }

    private var loader: Any? = null
    /** This app's own colours, light and dark, by resource id: read before anything is laid over them. */
    private var own: Pair<Map<Int, Int>, Map<Int, Int>>? = null
    private var day: Map<Int, Int>? = null
    private var night: Map<Int, Int>? = null
    /** What a widget with a look of its own ([Look]) has chosen; [from] is what it was read from. */
    private class Sides(val from: List<String>, val day: Map<Int, Int>?, val night: Map<Int, Int>?, val mode: String)
    private val looks = HashMap<Int, Sides>()

    /** `system`, or the side the app and the widget always show: `light` or `dark`. */
    private var mode = "system"

    /** Light or dark as Settings says, whatever the phone is in; `system` follows the phone. Kept by Android across restarts. */
    fun night(context: Context, mode: String) {
        if (!supported) return
        val ui = context.getSystemService(android.app.UiModeManager::class.java) ?: return
        try {
            nightMode(ui, mode)
        } catch (e: Exception) {
            Log.w(TAG, "theme: mode not set (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun nightMode(ui: android.app.UiModeManager, mode: String) = ui.setApplicationNightMode(
        when (mode) {
            "light" -> android.app.UiModeManager.MODE_NIGHT_NO
            "dark" -> android.app.UiModeManager.MODE_NIGHT_YES
            else -> android.app.UiModeManager.MODE_NIGHT_AUTO
        },
    )

    /** Lays the chosen themes over [context]'s resources: the application's once, and each activity's before it draws. */
    @Synchronized
    fun apply(context: Context) {
        if (!supported) return
        try {
            start(context.applicationContext)
            applyTo(context)
        } catch (e: Exception) {
            Log.w(TAG, "theme: not applied (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun applyTo(context: Context) {
        // One already there is not added twice.
        context.resources.addLoaders(loader as ResourcesLoader)
    }

    /** The themes in Settings changed. */
    @Synchronized
    fun changed(context: Context) {
        if (!supported) return
        try {
            start(context.applicationContext)
            build(context.applicationContext)
        } catch (e: Exception) {
            Log.w(TAG, "theme: not changed (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    /**
     * The colour [resource] for light and for dark, for the widget; null while no theme is chosen
     * (or before Android 12), when the launcher reads the resource itself.
     */
    @Synchronized
    fun pair(context: Context, resource: Int): Pair<Int, Int>? {
        if (!supported) return null
        try { start(context.applicationContext) } catch (e: Exception) { return null }
        val look = Look.id(context)?.let { sides(it, Prefs(context)) }
        val day = if (look != null) look.day else day
        val night = if (look != null) look.night else night
        val mode = look?.mode ?: mode
        // A look of its own is always given by value: the resources may be in the app's theme.
        if (look == null && day == null && night == null && mode == "system") return null
        val (light, dark) = own ?: return null
        val a = day?.get(resource) ?: light[resource] ?: return null
        val b = night?.get(resource) ?: dark[resource] ?: return null
        // The launcher follows the phone; a side fixed in Settings is given for both.
        return when (mode) {
            "light" -> a to a
            "dark" -> b to b
            else -> a to b
        }
    }

    /** As [pair], but with this app's own colours when no theme is chosen. */
    @Synchronized
    fun both(context: Context, resource: Int): Pair<Int, Int>? {
        pair(context, resource)?.let { return it }
        val (light, dark) = own ?: return null
        return (light[resource] ?: return null) to (dark[resource] ?: return null)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun start(app: Context) {
        if (loader != null) return
        fun side(night: Boolean): Map<Int, Int> {
            val c = app.createConfigurationContext(Configuration().apply { uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO })
            return IDS.values.associateWith { c.getColor(it) }
        }
        own = side(false) to side(true)
        check(app)
        loader = ResourcesLoader()
        build(app)
        applyTo(app)
    }

    /** In the log: whether this phone takes a table of this app's making, for light and for dark, on resources of their own. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun check(app: Context) {
        try {
            val id = R.color.base
            val names = mapOf((id and 0xffff) to "base")
            val light = 0xff010203.toInt()
            val dark = 0xff040506.toInt()
            val probe = ResourcesLoader()
            probe.addProvider(provider(Arsc.table(app.packageName, id ushr 24, (id ushr 16) and 0xff, names, mapOf((id and 0xffff) to light), mapOf((id and 0xffff) to dark))))
            fun got(night: Boolean): Int {
                val c = app.createConfigurationContext(Configuration().apply { uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO })
                c.resources.addLoaders(probe)
                return c.getColor(id)
            }
            val a = got(false)
            val b = got(true)
            Log.i(TAG, "theme: self-check " + if (a == light && b == dark) "passed" else "failed (light %08x, dark %08x)".format(a, b))
        } catch (e: Exception) {
            Log.w(TAG, "theme: self-check failed (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    private fun ints(skin: Skin?): Map<Int, Int>? = skin?.let { s -> Skins.colors(s.tokens).mapNotNull { (name, c) -> IDS[name]?.let { it to c } }.toMap() }?.takeIf { it.isNotEmpty() }

    private fun sides(id: Int, prefs: Prefs): Sides {
        val from = listOf(prefs.themeLight, prefs.themeDark, prefs.themeMode)
        looks[id]?.let { if (it.from == from) return it }
        return Sides(from, ints(Skin.parse(from[0])), ints(Skin.parse(from[1])), from[2]).also { looks[id] = it }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun build(app: Context) {
        val prefs = Prefs(app)
        day = ints(Skin.parse(prefs.themeLight))
        night = ints(Skin.parse(prefs.themeDark))
        mode = prefs.themeMode
        val l = loader as ResourcesLoader
        if (day == null && night == null) {
            l.providers = emptyList()
            return
        }
        val any = IDS.values.first()
        val names = IDS.entries.associate { (name, id) -> (id and 0xffff) to name }
        fun entries(of: Map<Int, Int>?) = of?.mapKeys { it.key and 0xffff }
        val table = Arsc.table(app.packageName, any ushr 24, (any ushr 16) and 0xff, names, entries(day), entries(night))
        l.providers = listOf(provider(table))
        Log.i(TAG, "theme: " + listOfNotNull(Skin.parse(prefs.themeLight)?.name?.let { "light $it" }, Skin.parse(prefs.themeDark)?.name?.let { "dark $it" }).joinToString(", "))
    }

    /** Android reads a table from a file; this one lives in memory only. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun provider(table: ByteArray): ResourcesProvider {
        val fd = Os.memfd_create("theme.arsc", 0)
        try {
            FileOutputStream(fd).use { out ->
                out.write(table)
                ParcelFileDescriptor.dup(fd).use { return ResourcesProvider.loadFromTable(it, null) }
            }
        } finally {
            runCatching { Os.close(fd) }
        }
    }
}

/** The themes there are to choose from: OpenTodo's own, which ship with this app, and those read from the server. */
object ThemeStore {
    private const val FILE = "themes.json"

    /** The themes OpenTodo ships, as `parser/themes.mjs` derived them. */
    fun shipped(context: Context): List<Skin> = try {
        val o = JSONObject(context.assets.open("themes.json").bufferedReader().use { it.readText() })
        Skin.list(o.optJSONArray("themes")?.toString(), "builtin:")
    } catch (e: Exception) {
        emptyList()
    }

    /** The server's themes and the account's own, as last read ([Themes.fetch]). */
    fun fetched(context: Context): List<Skin> = try {
        Skin.list(File(context.filesDir, FILE).readText())
    } catch (e: Exception) {
        emptyList()
    }

    fun keep(context: Context, skins: List<Skin>) {
        File(context.filesDir, FILE).writeText(JSONArray(skins.map { it.toJson() }).toString())
    }

    /** The theme with [key] of the side [dark], as kept in Settings; empty when [all] has none. */
    fun pick(all: List<Skin>, key: String, dark: Boolean): String = all.firstOrNull { it.key == key && it.dark == dark }?.toJson()?.toString().orEmpty()

    /** A chosen theme, brought up to date from [all] when it is still there (a theme edited in OpenTodo). */
    fun refreshed(chosen: String, all: List<Skin>): String {
        val key = Skin.parse(chosen)?.key ?: return chosen
        return all.firstOrNull { it.key == key }?.toJson()?.toString() ?: chosen
    }
}

/** A theme document read from the server, not yet derived. */
class ThemeDoc(val key: String, val doc: JSONObject)

/** What the server has: the themes' documents, the theme the account uses for light and for dark, as keys, and its names for the priorities. */
class Fetched(val docs: List<ThemeDoc>, val light: String, val dark: String, val priorities: List<String> = emptyList())

/** Reading the server's themes, the account's own, and the theme chosen in OpenTodo. */
object Themes {
    /**
     * The themes the server offers everyone (`GET /themes/instance`), the account's own and its
     * choice for each side. Those two have no route of their own: they come in the account's
     * export, read here as a stream that skips everything else in it. An empty choice is the
     * server's default for the side, else OpenTodo's own theme, as in the web app. Not on the main thread.
     */
    fun fetch(api: Api): Fetched {
        val docs = ArrayList<ThemeDoc>()
        val instance = api.get("/themes/instance")
        val server = instance.optJSONArray("themes") ?: JSONArray()
        for (i in 0 until server.length()) {
            val t = server.optJSONObject(i) ?: continue
            val id = t.str("id") ?: continue
            docs.add(ThemeDoc("instance:$id", (t.optJSONObject("doc") ?: continue).put("id", id)))
        }
        var mine = Fetched(emptyList(), "", "")
        api.read("/export") { mine = export(it) }
        val standard = instance.optJSONObject("default")
        fun side(own: String, name: String) = own.ifEmpty { standard?.optString(name).orEmpty() }.ifEmpty { "builtin:opentodo-$name" }
        return Fetched(docs + mine.docs, side(mine.light, "light"), side(mine.dark, "dark"))
    }

    /** From an export: the live themes in `themes`, in their order, and the sides' choices in `user_prefs` (empty when not made). */
    fun export(export: Reader): Fetched {
        val found = ArrayList<Pair<Double, ThemeDoc>>()
        var light = ""
        var dark = ""
        var priorities = emptyList<String>()
        val r = JsonReader(export)
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if ((name != "themes" && name != "user_prefs") || r.peek() != JsonToken.BEGIN_ARRAY) {
                r.skipValue()
                continue
            }
            r.beginArray()
            while (r.hasNext()) {
                val o = value(r) as? JSONObject ?: continue
                if (name == "user_prefs") {
                    o.str("theme_light")?.let { light = it }
                    o.str("theme_dark")?.let { dark = it }
                    priorities = Priorities.of(o)
                    continue
                }
                val id = o.str("id") ?: continue
                val doc = o.optJSONObject("doc") ?: continue
                if (!o.isNull("deleted_at")) continue
                found.add(o.optDouble("position", 0.0) to ThemeDoc("user:$id", doc.put("id", id)))
            }
            r.endArray()
        }
        r.endObject()
        return Fetched(found.sortedBy { it.first }.map { it.second }, light, dark, priorities)
    }

    private fun value(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o ->
            r.beginObject()
            while (r.hasNext()) o.put(r.nextName(), value(r) ?: JSONObject.NULL)
            r.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a ->
            r.beginArray()
            while (r.hasNext()) a.put(value(r) ?: JSONObject.NULL)
            r.endArray()
        }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextDouble()
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> { r.skipValue(); null }
    }
}

/**
 * OpenTodo's theme derivation on the phone: `assets/themes.js`, its own code bundled as it stands
 * (see `parser/themes.mjs`), run in a web view that shows nothing and may load nothing. Made and
 * used on the main thread.
 */
@SuppressLint("SetJavaScriptEnabled")
class ThemeKit(context: Context) {
    private val web = WebView(context.applicationContext)
    private var ready = false
    private val waiting = ArrayList<() -> Unit>()

    init {
        web.settings.javaScriptEnabled = true
        web.settings.blockNetworkLoads = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        val script = context.assets.open("themes.js").bufferedReader().use { it.readText() }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (ready) return
                web.evaluateJavascript(script) {
                    ready = true
                    waiting.forEach { it() }
                    waiting.clear()
                }
            }
        }
        web.loadDataWithBaseURL(null, "<!doctype html><title></title>", "text/html", "utf-8", null)
    }

    /** Derives each of [docs] in turn; [done] gets those that are valid themes. */
    fun resolve(docs: List<ThemeDoc>, done: (List<Skin>) -> Unit) {
        val out = ArrayList<Skin>()
        fun next(i: Int) {
            if (i >= docs.size) return done(out)
            val d = docs[i]
            web.evaluateJavascript("JSON.stringify(OpenTodoThemes.resolve(" + d.doc + "))") { result ->
                // The result is the script's string as a JSON string; "null" when the script threw.
                runCatching { Skin.parse(JSONObject(JSONTokener(result).nextValue() as String), d.key) }.getOrNull()?.let { out.add(it) }
                next(i + 1)
            }
        }
        val run = { next(0) }
        if (ready) run() else waiting.add(run)
    }

    fun close() {
        waiting.clear()
        web.destroy()
    }
}

/** The application: the chosen themes are over its resources before anything draws. */
class App : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        Theme.apply(this)
    }
}
