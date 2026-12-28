package io.github.titandrive.otterdo

import android.app.Activity
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug builds only. Draws the widget exactly as a launcher would (the same RemoteViews, applied
 * here) over the wallpaper, from sample data handed in by adb, so a screenshot can be compared
 * with a reference without a server or a home screen:
 *
 *   adb shell am start -n io.github.titandrive.otterdo/.PreviewActivity --es data <base64 JSON> \
 *       --ei left 3 --ei top 796 --ei width 1242 --ei height 672
 *
 * The JSON is `{tasks, projects, labels, reminders, today?, now?, list?}` in the server's shapes. Nothing
 * here touches the settings, the cache or the network.
 */
class PreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        val data = intent.getStringExtra("data")?.let { JSONObject(String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8)) } ?: JSONObject()
        val today = data.str("today")?.let { LocalDate.parse(it) } ?: LocalDate.now()
        val now = data.str("now")?.let { LocalTime.parse(it) } ?: LocalTime.now()
        val snapshot = Snapshot.fromServer(
            0, data.optJSONArray("tasks") ?: JSONArray(), data.optJSONArray("projects") ?: JSONArray(),
            data.optJSONArray("labels") ?: JSONArray(), data.optJSONArray("reminders") ?: JSONArray(),
        )
        val spec = ViewSpec(data.str("list") ?: ViewSpec().kind, parts = data.optBoolean("parts", false))
        val rows = Line.of(snapshot.rows(spec, today, now, ZoneId.systemDefault(), null), today)

        // What this phone makes of sp sizes (font scaling is not linear on Android 14 and later).
        android.util.Log.i("OTWidget", "sp->px " + (20..40).joinToString(" ") { h ->
            val sp = h / 2f
            "$sp=" + "%.2f".format(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics))
        })
        val root = FrameLayout(this)
        val wide = intent.getIntExtra("width", resources.displayMetrics.widthPixels)
        val widget = TodayWidget.frame(this, 0, wide).apply(this, root)
        val list = widget.findViewById<ListView>(R.id.list)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = RowViews.line(this@PreviewActivity, rows[position], today, wide, first = position == 0).apply(this@PreviewActivity, parent)
        }
        widget.findViewById<View>(R.id.empty).visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        val p = FrameLayout.LayoutParams(intent.getIntExtra("width", ViewGroup.LayoutParams.MATCH_PARENT), intent.getIntExtra("height", ViewGroup.LayoutParams.MATCH_PARENT))
        p.leftMargin = intent.getIntExtra("left", 0)
        p.topMargin = intent.getIntExtra("top", 0)
        root.addView(widget, p)
        setContentView(root)
    }
}
