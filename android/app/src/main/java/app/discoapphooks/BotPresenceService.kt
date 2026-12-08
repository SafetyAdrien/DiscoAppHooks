package app.discoapphooks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the user's bot online while the app is in the background: the
 * Discord Gateway connection lives in the (process-wide) Rust engine, and
 * this foreground service keeps the process running, with an ongoing
 * notification to take the bot offline.
 */
class BotPresenceService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as DiscoApp).engine
        if (intent?.action == ACTION_STOP) {
            engine.botGoOffline()
            runCatching { engine.updateSettings(engine.settings().copy(botOnline = false)) }
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        // Also restarts the connection after the system recreated the service.
        if (!engine.hasBot() || !engine.settings().botOnline) {
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching { engine.botGoOnline() }
        return START_STICKY
    }

    override fun onDestroy() {
        // Leaving the service (bot switched off / disconnected) closes the connection.
        val engine = (application as DiscoApp).engine
        if (!engine.settings().botOnline || !engine.hasBot()) engine.botGoOffline()
        super.onDestroy()
    }

    private fun notification(): android.app.Notification {
        // the Class overload of getSystemService is API 23+: the app supports Android 5
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Bot en ligne", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Garde ton bot Discord en ligne pendant que l'app tourne"
                },
            )
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, BotPresenceService::class.java).setAction(ACTION_STOP), flags)
        val name = runCatching { (application as DiscoApp).engine.botUser()?.name }.getOrNull() ?: "Ton bot"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ch_text)
            .setContentTitle("$name est en ligne")
            .setContentText("Connecté à Discord par Dishooks : il répond à ses boutons et modaux.")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Mettre hors ligne", stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL = "bot_presence"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "app.discoapphooks.BOT_OFFLINE"

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, BotPresenceService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, BotPresenceService::class.java))
        }
    }
}
