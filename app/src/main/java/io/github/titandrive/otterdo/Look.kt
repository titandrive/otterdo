package io.github.titandrive.otterdo

import android.content.Context
import android.content.ContextWrapper

/**
 * A context that knows which widget is drawn with it. A habits or an issues widget has a look of its
 * own: with this, [Prefs], [Theme], [Fonts] and [Pen] give that widget's theme, font, size and opacity.
 * With any other context they give the app's, which the panes and the main widget have.
 */
class Look private constructor(base: Context, val id: Int) : ContextWrapper(base) {
    companion object {
        /** The settings a look is made of, by the names [Prefs] keeps them under. */
        val KEYS = listOf("opacity", "fontSize", "font", "fontFile", "fontName", "themeLight", "themeDark", "themeFollow", "themeMode")

        /** The look of the widget [id]. The first time it is the app's as it is then; from there on they change apart. */
        fun of(context: Context, id: Int): Look {
            if (context is Look && context.id == id) return context
            Prefs(context).settle(id)
            return Look(context, id)
        }

        /** The widget [context] draws, or null for the app. */
        fun id(context: Context): Int? {
            var c: Context? = context
            while (c is ContextWrapper) {
                if (c is Look) return c.id
                c = c.baseContext
            }
            return null
        }
    }
}
