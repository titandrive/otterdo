package io.github.titandrive.otterdo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.view.ViewGroup

/**
 * A click under the finger for every tap on the widget and in its panes, unless switched off in
 * Settings. Through the vibrator, since a tap on the widget has no view of this app's to ask; as
 * touch feedback, so it follows the phone's setting for that.
 */
object Haptics {
    /** Two clicks closer than this are one tap felt twice (a button, then what it does). */
    private const val ONCE_MS = 120L
    /** Marks a pane opened by a tap in this app, not one on the widget: that tap mostly clicked already. */
    private const val INSIDE = "inside"
    /** A pane opened from [inside] this soon after a click was opened by it. */
    private const val OPENED_MS = 1500L

    @Volatile private var last = -OPENED_MS

    fun click(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (now - last < ONCE_MS || !Prefs(context).haptics) return
        last = now
        try {
            val click = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            val vibrator = context.getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(click, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(click, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
            }
        } catch (e: Exception) {
            // The tap matters, not the click.
        }
    }

    fun inside(intent: Intent): Intent = intent.putExtra(INSIDE, true)

    /**
     * A pane opened: a click, unless a tap in this app opened it and already gave one. A tap on the
     * widget comes straight here, so it always clicks, however soon after the tap before.
     */
    fun opened(activity: Activity) {
        if (!activity.intent.getBooleanExtra(INSIDE, false) || SystemClock.uptimeMillis() - last >= OPENED_MS) click(activity)
    }

    /** The view under [x], [y] (on the screen) that takes a tap there, among [v] and what it holds. */
    fun target(v: View, x: Float, y: Float): View? {
        if (v.visibility != View.VISIBLE) return null
        val at = IntArray(2).also { v.getLocationOnScreen(it) }
        if (x < at[0] || y < at[1] || x >= at[0] + v.width || y >= at[1] + v.height) return null
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) target(v.getChildAt(i), x, y)?.let { return it }
        return v.takeIf { it.isClickable }
    }
}
