package io.github.titandrive.otterdo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Turning "Live updates" on and off: the service runs exactly while the setting is on and the app is connected. */
object Live {
    /**
     * Starts or stops the service to match the settings. Android lets an app start a foreground
     * service only at certain moments (its screen is open, a tap on its widget, after a reboot);
     * at any other it refuses, which is ignored here: the next such moment starts it.
     */
    fun apply(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val intent = Intent(app, LiveService::class.java)
        if (prefs.live && prefs.configured) {
            if (!LiveService.running) try { app.startForegroundService(intent) } catch (e: Exception) { /* not now */ }
        } else {
            app.stopService(intent)
        }
    }
}

class LiveStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Live.apply(context)
        // After an update the launcher still holds the old build's layout: draw the new one over it.
        TodayWidget.redrawAll(context)
        if (Prefs(context).let { it.configured && it.notify }) SyncJob.schedule(context)
        // Alarms do not survive a reboot.
        Reminders.arm(context)
    }
}

/**
 * Holds the server's event stream open and refreshes the widget when it says something changed
 * (docs/sync.md "Live updates"). The stream carries no task data, only "there is something new";
 * the refresh is the same one the schedule runs. Reconnects with backoff, at once when the network
 * returns, and refreshes when the phone is unlocked, since a sleeping phone may have missed events.
 *
 * A sleeping phone also loses the connection without being told: the server's pings stop coming
 * and the read only gives up after its timeout. So when the screen comes on, a stream that has
 * been quiet for longer than a ping is dropped and opened again at once, and one that is waiting
 * to reconnect stops waiting; a change made in the first minute awake is then heard, not missed.
 */
class LiveService : Service() {
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var reader: Thread? = null
    private var queued: ScheduledFuture<*>? = null
    @Volatile private var stopped = false
    @Volatile private var connection: HttpURLConnection? = null
    private val wake = Object()
    /** Set under [wake]: reconnect now, not after the backoff. */
    private var hurry = false
    /** When the stream last said anything, a ping included. */
    @Volatile private var heard = 0L

    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = System.currentTimeMillis()
            val quiet = now - heard
            val open = connection
            if (open == null || quiet > QUIET_MS) {
                Log.i(TAG, "live: screen on, stream " + (if (open == null) "not connected" else "quiet ${quiet / 1000} s") + ", reconnecting")
                hurry()
                // Closing it ends the reader's blocked read; the new connection refreshes.
                if (open != null) Thread { open.disconnect() }.start()
            } else if (now - Prefs(context).lastSync > 60_000) {
                changed()
            }
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = hurry()
    }

    private fun hurry() = synchronized(wake) {
        hurry = true
        wake.notifyAll()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        state = "connecting"
        val notification = notification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION, notification)
        // The screen coming on (a notification answered on the lock screen) and the unlock after it.
        val awake = IntentFilter(Intent.ACTION_USER_PRESENT).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(unlocked, awake, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(unlocked, awake)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        reader = Thread({ listen() }, "live").apply { start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        stopped = true
        running = false
        state = "off"
        runCatching { unregisterReceiver(unlocked) }
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        scheduler.shutdownNow()
        // Closing the connection from another thread ends the reader's blocked read.
        Thread { connection?.disconnect() }.start()
        synchronized(wake) { wake.notifyAll() }
        super.onDestroy()
    }

    /** Something changed (or may have): one refresh shortly, however many events arrive meanwhile. */
    private fun changed() {
        val at = System.currentTimeMillis()
        synchronized(this) {
            if (stopped || queued?.isDone == false) return
            queued = scheduler.schedule({
                // A refresh that began after the event already fetched the change (this widget's own tick, say).
                if (Sync.lastStarted <= at) Log.i(TAG, "live: refreshed" + if (Sync.run(this) == null) "" else ", with an error")
            }, 600, TimeUnit.MILLISECONDS)
        }
    }

    private fun listen() {
        var backoff = 1_000L
        while (!stopped) {
            val prefs = Prefs(this)
            val api = prefs.api()
            if (api == null || !prefs.live) { stopSelf(); return }
            var wait = backoff
            try {
                val c = api.openEvents(prefs.device)
                connection = c
                heard = System.currentTimeMillis()
                state = "connected"
                Log.i(TAG, "live: connected")
                backoff = 1_000L
                wait = 1_000L
                changed() // covers whatever happened while not connected
                var event = ""
                c.inputStream.bufferedReader().use { lines ->
                    while (!stopped) {
                        val line = lines.readLine() ?: break
                        heard = System.currentTimeMillis()
                        when {
                            line.startsWith("event:") -> event = line.substring(6).trim()
                            line.startsWith("data:") && event == "ops" -> {
                                Log.i(TAG, "live: the server says something changed")
                                changed()
                            }
                            line.isEmpty() -> event = ""
                        }
                    }
                }
            } catch (e: ApiException) {
                if (e.status == 401) {
                    // The token was revoked: nothing to listen to until a new one is entered.
                    prefs.lastError = "The server refused the API token. Open the app to enter a new one."
                    TodayWidget.redrawAll(this)
                    state = "stopped (token refused)"
                    stopSelf()
                    return
                }
                e.code?.removePrefix("retry:")?.toLongOrNull()?.let { wait = maxOf(wait, it.coerceAtMost(300) * 1000) }
            } catch (e: Exception) {
                // Dropped, timed out or offline: try again below.
                if (!stopped) Log.i(TAG, "live: connection lost (${e.javaClass.simpleName})")
            } finally {
                connection?.disconnect()
                connection = null
            }
            if (stopped) return
            state = "reconnecting"
            backoff = (backoff * 2).coerceAtMost(30_000L)
            // Until the backoff passes, or at once when the network or the screen comes back.
            synchronized(wake) {
                if (!hurry) runCatching { wake.wait(wait + (0..500).random()) }
                if (hurry) backoff = 1_000L
                hurry = false
            }
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.live_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 20, SettingsActivity.intent(this, Page.UPDATES), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_otter_face)
            .setContentTitle(getString(R.string.live_label))
            .setContentText(getString(R.string.live_running))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "live"
        private const val NOTIFICATION = 1
        private const val TAG = "Otterdo"
        /** The server pings every 25 s; quiet for longer than this, the connection is taken for dead. */
        private const val QUIET_MS = 35_000L
        @Volatile var running = false
        /** In words, for the settings screen. */
        @Volatile var state = "off"
    }
}
