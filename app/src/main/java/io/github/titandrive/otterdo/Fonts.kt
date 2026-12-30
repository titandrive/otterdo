package io.github.titandrive.otterdo

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.StrikethroughSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlin.math.ceil

/** The font everything is written in: Inter as in OpenTodo, the phone's own, or a file of the user's, of which a copy is kept. */
object Fonts {
    const val INTER = "inter"
    const val SYSTEM = "system"
    const val FILE = "file"
    /** Percent. */
    val SIZES = 80..130
    /** Large enough for a font with all of Chinese, Japanese and Korean. */
    private const val MOST = 40L * 1024 * 1024

    /** Counts up with each change, for the settings page to be drawn anew. */
    var version by mutableIntStateOf(0)
        private set

    private val read = HashMap<String, Typeface?>()

    private fun folder(context: Context) = File(context.filesDir, "fonts")

    private fun kept(context: Context, prefs: Prefs) = prefs.fontFile.takeIf { it.isNotEmpty() }?.let { File(folder(context), it) }?.takeIf { it.isFile }

    /** The kind in use. A file that is gone or cannot be read any more leaves the default. */
    fun kind(context: Context): String = when (val k = Prefs(context).font) {
        SYSTEM -> k
        FILE -> if (own(context) != null) k else INTER
        else -> INTER
    }

    /** The font that was added, in use or not: its file and what is made of it. */
    @Synchronized
    private fun own(context: Context): Typeface? {
        val f = kept(context, Prefs(context)) ?: return null
        return read.getOrPut(f.path) { open(f) }
    }

    fun file(context: Context): File? = kept(context, Prefs(context))

    /** The kinds there are to choose from. */
    fun kinds(context: Context): List<String> = listOfNotNull(INTER, SYSTEM, FILE.takeIf { own(context) != null })

    fun name(context: Context, kind: String): String = when (kind) {
        SYSTEM -> "System font"
        FILE -> Prefs(context).fontName
        else -> "Inter (OpenTodo default)"
    }

    fun face(context: Context): Typeface = when (kind(context)) {
        SYSTEM -> Typeface.SANS_SERIF
        FILE -> own(context)
        else -> null
    } ?: context.resources.getFont(R.font.inter)

    private fun open(f: File): Typeface? = runCatching { Typeface.Builder(f).build() }.getOrNull()

    fun use(context: Context, kind: String) {
        Prefs(context).font = kind
        version++
    }

    /** Takes a copy of the font at [uri] and puts it to use. Returns what is wrong with it, or null. Not for the main thread. */
    fun add(context: Context, uri: Uri): String? {
        val dir = folder(context).apply { mkdirs() }
        // A name of its own each time: what was read from a path is remembered by it.
        val f = File(dir, "font-${System.currentTimeMillis()}")
        val wrong = try {
            val whole = context.contentResolver.openInputStream(uri)?.use { from -> f.outputStream().use { to -> copied(from, to) } }
            when {
                whole == null -> "That file can\u2019t be opened."
                !whole -> "That file is too large for a font."
                !isFont(f.inputStream().use { s -> ByteArray(4).also { s.read(it) } }) || open(f) == null -> "That isn\u2019t a TTF or OTF font."
                else -> null
            }
        } catch (e: Exception) {
            "That file can\u2019t be read."
        }
        if (wrong != null) {
            f.delete()
            return wrong
        }
        val shown = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        val prefs = Prefs(context)
        prefs.fontName = title(shown)
        prefs.fontFile = f.name
        prefs.font = FILE
        // Another widget may still have the one before.
        val used = prefs.fontFiles()
        dir.listFiles()?.forEach { if (it.name !in used) it.delete() }
        return null
    }

    fun changed() { version++ }

    private fun copied(from: java.io.InputStream, to: java.io.OutputStream): Boolean {
        val part = ByteArray(64 * 1024)
        var all = 0L
        while (true) {
            val n = from.read(part)
            if (n < 0) return true
            all += n
            if (all > MOST) return false
            to.write(part, 0, n)
        }
    }

    /** Whether a file that starts with [head] is a TrueType or OpenType font. */
    fun isFont(head: ByteArray): Boolean = head.size >= 4 && (head.copyOf(4).contentEquals(byteArrayOf(0, 1, 0, 0)) || String(head, 0, 4, Charsets.ISO_8859_1) in setOf("OTTO", "true"))

    /** The font's name after its file's: "FiraSans-Regular.ttf" is "FiraSans". */
    fun title(file: String?): String {
        val name = file.orEmpty().substringAfterLast('/').replace(Regex("\\.(ttf|otf)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[[^]]*]|[-_ ](regular|variablefont.*)$", RegexOption.IGNORE_CASE), "").replace('_', ' ').trim()
        return name.ifEmpty { "Your font" }
    }

    /** Puts the font in use on what a pane's layout wrote in the default one. */
    fun lay(activity: Activity) {
        val face = face(activity)
        fun on(v: View) {
            if (v is TextView) v.setTypeface(face, v.typeface?.style ?: Typeface.NORMAL)
            if (v is ViewGroup) for (i in 0 until v.childCount) on(v.getChildAt(i))
        }
        on(activity.window.decorView)
    }
}

/**
 * Writes on the widget. The launcher draws it, and is no use for fonts: it cannot load a file of the
 * user's, and a phone with a font of its own set (Samsung's have that) puts it in place of the one a
 * layout names. So the words are drawn here and sent as pictures, to layouts that have a picture in
 * place of each text (made from the others in the build). The phone's font alone is left to the launcher.
 */
class Pen(private val context: Context) {
    private val face = if (Fonts.kind(context) == Fonts.SYSTEM) null else Fonts.face(context)
    /** The words are pictures. */
    val draws = face != null
    private val metrics = context.resources.displayMetrics
    private val size = Prefs(context).fontSize / 100f

    fun px(dp: Float): Int = (dp * metrics.density).toInt()

    /** How wide [text] comes out, roughly when the launcher writes it in a font of its own. */
    fun wide(text: String, sp: Float): Int = ceil(TextPaint().apply {
        typeface = face ?: Typeface.SANS_SERIF
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp * size, metrics)
    }.measureText(text)).toInt() + 1

    /**
     * A header's count: in the middle of the widget, or beside the buttons when the title or the buttons
     * reach there, or left out when there is no room at all. [title] is as it was written at 17 sp and
     * no wider than [most]; [buttons] is how wide those are.
     */
    fun count(v: RemoteViews, width: Int, title: String, most: Int, buttons: Int, said: String) {
        val left = px(38.2f) + minOf(wide(title, 17f), most)
        val room = wide(said, 12.45f)
        val place = place(width, left, buttons, room, px(8f))
        for ((id, at) in listOf(R.id.count to Place.MIDDLE, R.id.count_side to Place.SIDE)) {
            v.setViewVisibility(id, if (place == at && said.isNotEmpty()) View.VISIBLE else View.GONE)
            if (place == at) write(v, id, said, R.color.subtext1, 12.45f, room + px(4f), center = at == Place.MIDDLE)
        }
    }

    enum class Place { MIDDLE, SIDE, NONE }

    /** [text] in the view [id], in the colour [color]; as a picture no wider than [width]. Returns how wide that is, or 0 when it is text. */
    fun write(v: RemoteViews, id: Int, text: String, color: Int, sp: Float, width: Int, lines: Int = 1, bold: Boolean = false, center: Boolean = false, struck: Boolean = false): Int {
        val words: CharSequence = if (struck) SpannableString(text).apply { setSpan(StrikethroughSpan(), 0, length, 0) } else text
        if (face == null) {
            v.setTextViewText(id, words)
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sp * size)
            v.textColor(context, id, color)
            return 0
        }
        v.setContentDescription(id, text)
        if (text.isBlank() || width <= 0) {
            v.setImageViewBitmap(id, null)
            return 0
        }
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG).apply {
            // Drawn heavier when the file has no bold of its own.
            typeface = if (bold) Typeface.create(face, 700, false) else face
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp * size, metrics)
            density = metrics.density
        }
        val whole = ceil(Layout.getDesiredWidth(words, paint)).toInt() + 1
        val wide = minOf(whole, width)
        val said = if (lines == 1) TextUtils.ellipsize(words, paint, wide.toFloat(), TextUtils.TruncateAt.END) else words
        val layout = StaticLayout.Builder.obtain(said, 0, said.length, paint, wide)
            .setIncludePad(false).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setUseLineSpacingFromFallbacks(true)
            .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()
        fun picture(config: Bitmap.Config): Bitmap = Bitmap.createBitmap(wide, maxOf(layout.height, 1), config).also {
            it.density = metrics.densityDpi
            layout.draw(Canvas(it))
        }
        if (!coloured(text)) {
            // The shape alone, tinted by the launcher: light and dark are then its affair, as with text.
            v.setImageViewBitmap(id, picture(Bitmap.Config.ALPHA_8))
            v.tint(context, id, color)
            return wide
        }
        // An emoji has colours that a tint would flood: drawn in full, once for light and once for dark.
        fun inked(c: Int): Bitmap { paint.color = c; return picture(Bitmap.Config.ARGB_8888) }
        val both = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Theme.both(context, color) else null
        if (both != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            v.setColorStateList(id, "setImageTintList", null as ColorStateList?, null as ColorStateList?)
            v.setIcon(id, "setImageIcon", Icon.createWithBitmap(inked(both.first)), Icon.createWithBitmap(inked(both.second)))
        } else {
            v.setInt(id, "setColorFilter", 0)
            v.setImageViewBitmap(id, inked(context.getColor(color)))
        }
        return wide
    }

    companion object {
        /** Where the words of a widget's row start, after the box with its ring, dp: @dimen/row_lead. */
        const val LEAD = 41f

        /** Whether [text] has emoji or other signs that come in colours. */
        fun coloured(text: String): Boolean = text.codePoints().anyMatch { it >= 0x1F000 || it in 0x2600..0x27BF || it in 0x2B00..0x2BFF || it in 0x231A..0x23FF || it == 0xFE0F }
    }
}

/** Where something [room] wide goes in a header [width] wide, whose title ends at [left] and whose buttons take [right], with [gap] around it. */
fun place(width: Int, left: Int, right: Int, room: Int, gap: Int): Pen.Place = when {
    (width - room) / 2 >= maxOf(left, right) + gap -> Pen.Place.MIDDLE
    width - left - right >= room + 2 * gap -> Pen.Place.SIDE
    else -> Pen.Place.NONE
}
