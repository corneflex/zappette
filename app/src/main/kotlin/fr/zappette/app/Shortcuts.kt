package fr.zappette.app

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.TileService
import android.widget.Toast
import fr.zappette.core.AppController
import fr.zappette.core.TvKey
import java.util.concurrent.atomic.AtomicBoolean

/** Everything that acts without opening the app: scheduled orders, quick settings tile and sharing. */
object Shortcuts {
    private const val REMINDERS = "rappels"
    private const val DUE = "fr.zappette.DUE"
    const val DAY = "fr.zappette.DAY"
    private const val ACTION = "fr.zappette.ACTION"
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    const val PAGE = "page"

    /** Opens the app on one of its screens. The link tells screens apart: Android would otherwise mix up their PendingIntents. */
    fun open(context: Context, page: String): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).also { if (page.isNotEmpty()) it.setData(Uri.fromParts("zappette", "ecran", page)).putExtra(PAGE, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }, FLAGS)

    fun setAlarm(context: Context, at: Long?) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(context, 0, Intent(context, ShortcutReceiver::class.java).setAction(DUE), FLAGS)
        if (at == null) return manager.cancel(intent)
        try {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent) // exact alarms refused: a few minutes' drift possible
        }
    }

    /** The link tells buttons apart: Android would otherwise mix up their PendingIntents. */
    fun button(context: Context, action: String, value: String): PendingIntent =
        PendingIntent.getBroadcast(context, 1, Intent(context, ShortcutReceiver::class.java).setAction(ACTION).setData(Uri.fromParts("zappette", action, value)).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), FLAGS)

    /** Reminder, evening film or update. Without notification permission, Android shows nothing. */
    fun notify(context: Context, notice: AppController.Notice) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(REMINDERS, "Rendez-vous, rappels, films du soir et mises à jour", NotificationManager.IMPORTANCE_HIGH))
        val builder = Notification.Builder(context, REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setStyle(Notification.BigTextStyle().bigText(notice.text))
            .setContentIntent(open(context, notice.page))
            .setAutoCancel(true)
        if (notice.button.isNotEmpty()) builder.addAction(Notification.Action.Builder(null as Icon?, notice.button, button(context, notice.action, notice.value)).build())
        manager.notify(notice.id, builder.build())
    }

    fun run(context: Context, action: String, value: String, done: () -> Unit = {}) {
        val app = context.applicationContext as ZappetteApp
        app.controller.shortcut(action, value) { message ->
            if (message != null) Handler(Looper.getMainLooper()).post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
            done()
        }
    }

    /** A key on the widget, lock screen or a notification feels like the app's own, even before the order leaves. */
    fun buzz(context: Context, intent: Intent) {
        if (intent.action == ACTION) Haptics.play(context, if (intent.data?.fragment == TvKey.OK.name) "ok" else "key", (context.applicationContext as ZappetteApp).controller.haptic, outside = true)
    }

    fun handle(context: Context, intent: Intent, done: () -> Unit) {
        val data = intent.data
        when {
            intent.action == DUE -> (context.applicationContext as ZappetteApp).controller.runDue(done)
            intent.action == DAY -> DayWidget.refresh(context, true, done)
            intent.action == ACTION && data != null -> { val music = data.schemeSpecificPart == "music"; run(context, data.schemeSpecificPart, data.fragment.orEmpty()) { if (music) DayWidget.refresh(context, true, done) else done() } }
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED -> { (context.applicationContext as ZappetteApp).controller.updated(); done() }
            // Phone start-up: ZappetteApp has just set the next alarm again, nothing else to do.
            else -> done()
        }
    }
}

class ShortcutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Shortcuts.buzz(context, intent)
        // Android cuts a receiver off after 10 s, and changing channel from Netflix can take as long:
        // we hand back in time and the lock keeps the phone awake until the order ends.
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zappette:ordre").apply { setReferenceCounted(false); acquire(60_000L) }
        val pending = goAsync()
        val finished = AtomicBoolean()
        val finish = { if (finished.compareAndSet(false, true)) pending.finish() }
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 9_000L)
        Shortcuts.handle(context, intent) {
            finish()
            if (wake.isHeld) wake.release()
        }
    }
}

class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        Toast.makeText(this, "Envoi à la TV…", Toast.LENGTH_SHORT).show()
        Shortcuts.run(this, "link", text)
        finish()
    }
}

/** Receives an update package, copies it to a safe place, then opens the app, which will offer it. Nothing is installed here. */
class PackageActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = (if (intent.action == Intent.ACTION_VIEW) intent.data else intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))?.takeIf { it.scheme == "content" }
        val home = applicationContext
        if (uri != null) {
            Toast.makeText(this, "Copie du paquet…", Toast.LENGTH_SHORT).show()
            kotlin.concurrent.thread {
                val ok = copy(home, uri)
                android.os.Handler(mainLooper).post {
                    if (ok) startActivity(Intent(home, MainActivity::class.java).putExtra(OPEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else Toast.makeText(home, "Ce fichier n'a pas pu être lu.", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        if (uri == null) { Toast.makeText(this, "Ce fichier n'a pas pu être lu.", Toast.LENGTH_LONG).show(); finish() }
    }

    companion object {
        const val OPEN = "paquet"
        private const val MAX = 80L * 1024 * 1024
        fun file(context: Context) = java.io.File(context.cacheDir, "paquet.zip")

        fun copy(context: Context, uri: android.net.Uri): Boolean {
            val file = file(context); val part = java.io.File(file.path + ".part")
            return try {
                var size = 0L
                (context.contentResolver.openInputStream(uri) ?: return false).use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) { val n = input.read(buffer); if (n < 0) break; size += n; if (size > MAX) return false; out.write(buffer, 0, n) }
                    }
                }
                file.delete(); part.renameTo(file)
            } catch (_: Exception) { false } finally { part.delete() }
        }
    }
}

/** "Zappette TV" shortcut: long press on the app icon, or an icon placed on the home screen. */
class LaunchTvActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shortcuts.run(this, "zappetteTv", "")
        finish()
    }
}

class LaunchTvTile : TileService() {
    override fun onClick() {
        super.onClick()
        Shortcuts.run(this, "zappetteTv", "")
    }
}

class MuteTile : TileService() {
    override fun onClick() {
        super.onClick()
        Shortcuts.run(this, "key", TvKey.MUTE.name)
    }
}
