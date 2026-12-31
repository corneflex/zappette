package fr.zappette.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import fr.zappette.core.TvException
import kotlin.concurrent.thread

/** Garde le serveur MCP joignable quand l'appli n'est plus à l'écran. */
class McpService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val controller get() = (application as ZappetteApp).controller

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            thread { controller.stopMcp() }
            stopSelf()
            return START_NOT_STICKY
        }
        // Obligatoire dès le démarrage, même si on s'arrête juste après : sinon Android tue l'application.
        try {
            startForeground(1, notification())
        } catch (_: IllegalStateException) {
            // Android refuse parfois de relancer un service en arrière-plan : il repartira à l'ouverture de l'appli.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!controller.mcpWanted) {
            stopSelf()
            return START_NOT_STICKY
        }
        acquireLocks()
        thread { try { controller.startMcp() } catch (_: TvException) { stopSelf() } }
        return START_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun acquireLocks() {
        if (wake != null) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zappette:mcp").apply { acquire() }
        val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zappette:mcp").apply { acquire() }
    }

    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Serveur MCP", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Les IA du réseau peuvent piloter la TV")
            .setContentText(controller.mcpUrl())
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Arrêter", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "mcp"
        private const val ACTION_STOP = "fr.zappette.STOP"

        fun start(context: Context) { context.startForegroundService(Intent(context, McpService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, McpService::class.java)) }
    }
}
