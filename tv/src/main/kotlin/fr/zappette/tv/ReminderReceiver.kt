package fr.zappette.tv

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import fr.zappette.app.CrashReport
import org.json.JSONObject

/** Réveillée par Android à l'heure d'un rappel, après un démarrage de la TV ou une mise à jour. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as TvApp
        // Après sa mise à jour, Android a fermé l'appli. La rouvrir n'est permis qu'avec l'autorisation d'affichage.
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && Settings.canDrawOverlays(app) && awake(app))
            try { app.startActivity(Intent(app, TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: RuntimeException) {}
        val pending = goAsync()
        run(app) { pending.finish() }
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "rappels").apply { isDaemon = true } }

        /** Montre ce qui est dû, relit l'agenda, puis prévoit le prochain réveil. */
        fun check(context: Context) = run(context.applicationContext as TvApp) {}

        private fun run(app: TvApp, done: () -> Unit) = worker.execute {
            try {
                tell(app)
                app.hub.refreshReminders()
                tell(app)
                app.hub.homeRows().let { (resume, tonight) -> HomeRows.publish(app, resume, tonight) }
                arm(app)
            } catch (e: Exception) { CrashReport.save(app, e) } finally { done() }
        }

        private fun awake(context: Context) = (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

        /** Écran éteint, les rappels attendent : personne ne les verrait. */
        private fun tell(app: TvApp) { if (awake(app)) for (note in app.hub.dueReminders()) if (!app.hub.announce(note)) main.post { show(app, note) } }

        /** Sans réveiller la TV : un rappel prévu pendant la veille est donné à son retour, s'il a encore un sens. */
        fun arm(context: Context) {
            val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val wake = PendingIntent.getBroadcast(context, 1, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // Même sans rappel : la rangée « Ce soir » de l'accueil doit changer de jour.
            val at = minOf((context.applicationContext as TvApp).hub.nextReminder() ?: Long.MAX_VALUE, System.currentTimeMillis() + ROWS)
            try { alarms.setExact(AlarmManager.RTC, at, wake) } catch (_: SecurityException) { alarms.set(AlarmManager.RTC, at, wake) }
        }

        fun example(context: Context) {
            val app = context.applicationContext as TvApp
            main.postDelayed({ val note = JSONObject().put("title", "Voici un rappel").put("line", "Il s'affiche même dans une autre appli"); if (!app.hub.announce(note)) show(app, note) }, 10_000)
        }

        private var turn = 0L

        /** Bandeau en haut à droite. Il ne prend ni les touches ni l'image : le programme continue. */
        private fun show(context: Context, note: JSONObject) {
            val wait = maxOf(0, turn - System.currentTimeMillis())
            turn = System.currentTimeMillis() + wait + STAY + 600
            main.postDelayed({ place(context, note) }, wait)
        }

        private fun place(context: Context, note: JSONObject) {
            val title = note.getString("title")
            val line = note.getString("line")
            // Dernier recours, si la TV refuse l'affichage par-dessus les autres applis.
            if (!Settings.canDrawOverlays(context)) return Toast.makeText(context, "$title\n$line", Toast.LENGTH_LONG).show()
            val windows = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = banner(context, title, line)
            val point = context.resources.displayMetrics.density
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.END; x = (32 * point).toInt(); y = (28 * point).toInt() }
            try { windows.addView(view, params) } catch (_: RuntimeException) { return Toast.makeText(context, "$title\n$line", Toast.LENGTH_LONG).show() }
            chime(context)
            val card = (view as LinearLayout).getChildAt(0)
            card.alpha = 0f; card.translationX = 60 * point
            card.animate().alpha(1f).translationX(0f).setDuration(320).start()
            main.postDelayed({
                card.animate().alpha(0f).setDuration(250).start()
                main.postDelayed({ try { windows.removeView(view) } catch (_: IllegalArgumentException) {} }, 300)
            }, STAY)
        }

        /** Un seul carillon, au volume choisi pour les sons de l'interface. */
        private fun chime(context: Context) {
            val volume = when ((context.applicationContext as TvApp).hub.sounds) { "off" -> return; "loud" -> .9f; else -> .45f }
            try {
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                val player = MediaPlayer.create(context, R.raw.rappel, attributes, 0) ?: return
                player.setVolume(volume, volume)
                player.setOnCompletionListener { it.release() }
                player.start()
            } catch (_: RuntimeException) {}
        }

        internal fun banner(context: Context, title: String, line: String): View {
            val point = context.resources.displayMetrics.density
            fun dp(n: Int) = (n * point).toInt()
            val font = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { text = title; textSize = 25f; typeface = font; setTextColor(0xFFFFF3DF.toInt()); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(330) })
                addView(TextView(context).apply { text = line; textSize = 16f; setTextColor(0xFFFFD23F.toInt()); setPadding(0, dp(3), 0, 0); maxWidth = dp(330) })
            }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(14), dp(24), dp(14))
                background = GradientDrawable().apply { setColor(0xF5101437.toInt()); cornerRadius = 20 * point; setStroke(dp(1), 0x40FFF3DF) }
                addView(View(context).apply { background = GradientDrawable().apply { setColor(0xFFFFD23F.toInt()); cornerRadius = 3 * point } }, LinearLayout.LayoutParams(dp(5), dp(44)).apply { marginEnd = dp(15) })
                addView(texts)
            }
            return LinearLayout(context).apply { addView(card) }
        }

        private const val STAY = 12_000L
        private const val ROWS = 4 * 3_600_000L
    }
}
