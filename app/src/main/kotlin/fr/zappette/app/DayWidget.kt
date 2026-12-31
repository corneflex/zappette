package fr.zappette.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import fr.zappette.core.Guide
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** « Ma journée » : météo, prochains rendez-vous et musique en cours. Tout vient des comptes du téléphone, la TV peut dormir. */
class DayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) { val pending = goAsync(); refresh(context.applicationContext, true) { pending?.finish() } }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = onUpdate(context, manager, intArrayOf(id))

    companion object {
        private val LINES = listOf(listOf(R.id.day_e1, R.id.day_h1, R.id.day_t1, R.id.day_b1), listOf(R.id.day_e2, R.id.day_h2, R.id.day_t2, R.id.day_b2), listOf(R.id.day_e3, R.id.day_h3, R.id.day_t3, R.id.day_b3))
        /** Aujourd'hui puis demain, comme sur l'écran Agenda. */
        private const val TODAY = 0xFFFF9F43.toInt()
        private const val TOMORROW = 0xFFFFD23F.toInt()
        private const val DAY = 24 * 3_600_000L
        @Volatile private var last = 0L

        /** Demande le réseau. Sans [now], au plus une fois par minute : la TV change souvent d'état, pas la journée. */
        fun refresh(context: Context, now: Boolean = false, done: () -> Unit = {}) {
            val manager = AppWidgetManager.getInstance(context) ?: return done()
            val ids = manager.getAppWidgetIds(ComponentName(context, DayWidget::class.java))?.toList().orEmpty()
            if (ids.isEmpty() || !now && System.currentTimeMillis() - last < 60_000) return done()
            last = System.currentTimeMillis()
            thread {
                try {
                    val day = (context.applicationContext as ZappetteApp).controller.contents.day()
                    for (id in ids) {
                        val size = manager.getAppWidgetOptions(id)
                        val width = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH); val height = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                        manager.updateAppWidget(id, views(context, day, if (width > 0) width else 320, if (height > 0) height else 170))
                    }
                    again(context, day)
                } catch (e: Exception) { CrashReport.save(context, e) } finally { done() }
            }
        }

        /** Prochaine relecture : la fin du titre en cours ou le début d'un rendez-vous. Elle ne réveille pas le téléphone. */
        private fun again(context: Context, day: JSONObject) {
            val now = System.currentTimeMillis()
            val song = day.optJSONObject("music")?.takeIf { it.optBoolean("playing") }?.let { now + (it.optLong("duration") - it.optLong("progress")).coerceIn(30_000, 600_000) + 2000 }
            val events = day.getJSONArray("events").let { l -> (0 until l.length()).map(l::getJSONObject) }.flatMap { listOf(it.getLong("start"), it.getLong("end")) }.filter { it > now }.minOrNull()
            val at = listOfNotNull(song, events, day.getLong("midnight") + DAY + 5000).minOrNull() ?: return
            val intent = PendingIntent.getBroadcast(context, 2, Intent(context, ShortcutReceiver::class.java).setAction(Shortcuts.DAY), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC, at, intent)
        }

        /** [width] et [height] en dp. */
        fun views(context: Context, day: JSONObject, width: Int, height: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_day)
            fun shown(id: Int, yes: Boolean) = views.setViewVisibility(id, if (yes) View.VISIBLE else View.GONE)
            val now = System.currentTimeMillis(); val midnight = day.getLong("midnight")
            views.setOnClickPendingIntent(R.id.day_sky, Shortcuts.open(context, "meteo"))
            views.setOnClickPendingIntent(R.id.day_events, Shortcuts.open(context, "agenda"))
            views.setOnClickPendingIntent(R.id.day_song, Shortcuts.open(context, "musique"))

            val w = day.optJSONObject("weather")
            shown(R.id.day_icon, w != null)
            views.setTextViewText(R.id.day_temp, if (w == null) "" else "${w.getInt("temp")}°")
            views.setTextViewText(R.id.day_date, SimpleDateFormat(if (width >= 250) "EEEE d MMMM" else "EEE d MMM", Locale.FRANCE).apply { timeZone = Guide.PARIS }.format(Date(now)).replaceFirstChar { it.uppercase() })
            val today = w?.optJSONArray("days")?.optJSONObject(0)
            views.setTextViewText(R.id.day_words, if (w == null) "Météo indisponible" else listOfNotNull(day.optString("city").ifEmpty { null }, today?.let { "${it.getInt("min")}° à ${it.getInt("max")}°" }, today?.getInt("rain")?.takeIf { it >= 40 && width >= 250 }?.let { "pluie $it %" }).joinToString(", "))
            if (w != null) views.setImageViewResource(R.id.day_icon, sky(w.getInt("code"), w.optBoolean("day", true)))

            val music = day.optJSONObject("music")
            shown(R.id.day_song, music != null && height >= 100)
            if (music != null) {
                views.setTextViewText(R.id.day_title, music.getString("title")); views.setTextViewText(R.id.day_artist, music.optString("detail"))
                views.setImageViewResource(R.id.day_play, if (music.optBoolean("playing")) R.drawable.ic_day_pause else R.drawable.ic_day_play)
                views.setContentDescription(R.id.day_play, if (music.optBoolean("playing")) "Pause" else "Lecture")
                views.setOnClickPendingIntent(R.id.day_play, Shortcuts.button(context, "music", "toggle"))
                views.setOnClickPendingIntent(R.id.day_next, Shortcuts.button(context, "music", "next"))
            }

            val events = day.getJSONArray("events")
            val room = ((height - 84 - if (music != null) 60 else 0) / 27).coerceIn(if (height >= 100) 1 else 0, 3)
            shown(R.id.day_events, height >= 100)
            val none = events.length() == 0
            shown(R.id.day_none, none)
            views.setTextViewText(R.id.day_none, if (day.optBoolean("agenda")) "Rien de prévu d'ici demain soir" else "Relie ton agenda dans Zappette")
            LINES.forEachIndexed { i, (row, hour, title, bar) ->
                val e = events.optJSONObject(i)?.takeIf { i < room }
                shown(row, e != null)
                if (e == null) return@forEachIndexed
                val start = e.getLong("start")
                views.setTextViewText(hour, (if (start >= midnight + DAY) "demain " else "") + if (e.optBoolean("allDay")) (if (start >= midnight + DAY) "" else "journée") else if (start <= now) "en cours" else Guide.hour(start))
                views.setTextViewText(title, e.getString("title"))
                views.setInt(bar, "setColorFilter", if (start >= midnight + DAY) TOMORROW else TODAY)
            }
            return views
        }

        private fun sky(code: Int, day: Boolean) = when (code) {
            0, 1 -> if (day) R.drawable.sky_sun else R.drawable.sky_moon; 2, 3 -> R.drawable.sky_cloud; 45, 48 -> R.drawable.sky_fog
            in 71..77, 85, 86 -> R.drawable.sky_snow; in 95..99 -> R.drawable.sky_storm; else -> R.drawable.sky_rain
        }
    }
}
