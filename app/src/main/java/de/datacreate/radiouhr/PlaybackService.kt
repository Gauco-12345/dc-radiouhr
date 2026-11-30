package de.datacreate.radiouhr

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Hält die App während der Wiedergabe im Vordergrund. Ohne das drosselt Android (besonders Samsung)
 * die App bei ausgeschaltetem Bildschirm oder in einer anderen App – dann gibt es Aussetzer,
 * auch bei heruntergeladenen Folgen.
 */
class PlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = current ?: run { stopSelf(); return START_NOT_STICKY }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NowPlaying.NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NowPlaying.NOTIF_ID, n)
        } catch (_: Exception) { stopSelf() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Benachrichtigung stehen lassen (z. B. „Weiter“-Taste bei Pause)
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH) else @Suppress("DEPRECATION") stopForeground(false)
        super.onDestroy()
    }

    companion object {
        @Volatile var current: Notification? = null
        private var running = false

        fun start(ctx: Context, n: Notification) {
            current = n
            if (running) {
                // nur die Anzeige aktualisieren
                ctx.startServiceSafe()
                return
            }
            running = true
            ctx.startServiceSafe()
        }

        private fun Context.startServiceSafe() {
            try {
                val i = Intent(this, PlaybackService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            } catch (_: Exception) { running = false }
        }

        fun stop(ctx: Context) {
            if (!running) return
            running = false
            try { ctx.stopService(Intent(ctx, PlaybackService::class.java)) } catch (_: Exception) { }
        }
    }
}
