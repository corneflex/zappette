package fr.zappette.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import fr.zappette.core.AppController
import fr.zappette.core.TvKey
import kotlin.concurrent.thread

/**
 * Émission en cours, touches de la TV, flèches et chaînes favorites. Ce qui s'affiche dépend de la taille donnée au widget.
 * Trois tailles de départ existent, car certains écrans d'accueil proposent mal le redimensionnement.
 */
open class RemoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        refresh(context.applicationContext) { pending?.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = onUpdate(context, manager, intArrayOf(id))

    companion object {
        private val KINDS = listOf(RemoteWidget::class.java, SmallWidget::class.java, LargeWidget::class.java)
        private val CHANNELS = listOf(
            R.id.channel1 to R.id.name1, R.id.channel2 to R.id.name2, R.id.channel3 to R.id.name3, R.id.channel4 to R.id.name4, R.id.channel5 to R.id.name5,
        )
        private val CELLS = listOf(R.id.cell1, R.id.cell2, R.id.cell3, R.id.cell4, R.id.cell5)
        private const val WIDTH = 720
        private val KEYS = listOf(
            R.id.volume_down to TvKey.VOLUME_DOWN, R.id.volume_up to TvKey.VOLUME_UP, R.id.play to TvKey.PLAY_PAUSE, R.id.power to TvKey.POWER, R.id.mute to TvKey.MUTE,
            R.id.up to TvKey.UP, R.id.down to TvKey.DOWN, R.id.left to TvKey.LEFT, R.id.right to TvKey.RIGHT, R.id.ok to TvKey.OK,
            R.id.back to TvKey.BACK, R.id.home to TvKey.HOME, R.id.menu to TvKey.MENU,
        )
        private val STRIP = setOf(R.id.volume_down, R.id.volume_up, R.id.play, R.id.power)

        /** Le guide et la photo peuvent demander le réseau : tout se fait hors du fil principal. */
        fun refresh(context: Context, done: () -> Unit = {}) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = if (manager == null) emptyList() else KINDS.flatMap { manager.getAppWidgetIds(ComponentName(context, it))?.toList().orEmpty() }
            val lamps = manager?.getAppWidgetIds(ComponentName(context, LightsWidget::class.java))?.toList().orEmpty()
            if (ids.isEmpty() && lamps.isEmpty()) return done()
            thread {
                try {
                    val controller = (context.applicationContext as ZappetteApp).controller
                    for (id in lamps) {
                        val size = manager.getAppWidgetOptions(id)
                        val width = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                        val height = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                        manager.updateAppWidget(id, lamps(context, controller, if (width > 0) width else 320, if (height > 0) height else 70))
                    }
                    if (ids.isEmpty()) return@thread
                    val air = controller.onAir()
                    for (id in ids) {
                        val size = manager.getAppWidgetOptions(id)
                        // Téléphone debout : largeur minimale, hauteur maximale.
                        val width = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                        val height = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                        manager.updateAppWidget(id, views(context, controller, air, if (width > 0) width else 340, if (height > 0) height else 220))
                    }
                } catch (e: Exception) {
                    CrashReport.save(context, e)
                } finally {
                    done()
                }
            }
        }

        /** [width] et [height] en dp. */
        fun views(context: Context, controller: AppController, air: AppController.OnAir, width: Int, height: Int): RemoteViews {
            val strip = height < 95
            val pad = height >= 270
            val channels = height >= 165 && !pad || height >= 380
            // Les ambiances demandent une rangée de plus : elles n'apparaissent que si le widget est assez haut.
            val lights = width >= 180 && controller.lightChoices().isNotEmpty() && (height >= 225 && !pad || height >= 440)
            val views = RemoteViews(context.packageName, if (strip) R.layout.widget_strip else R.layout.widget)
            for ((id, key) in KEYS) if (!strip || id in STRIP) views.setOnClickPendingIntent(id, Shortcuts.button(context, "key", key.name))
            views.setOnClickPendingIntent(R.id.air, PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

            // Place de la photo et du titre, marges des fichiers de mise en page déduites.
            val shown: Int
            val wide: Int
            if (strip) {
                val keys = when { width >= 330 -> 4; width >= 240 -> 3; else -> 2 }
                views.setViewVisibility(R.id.power, shown(keys == 4 || keys == 2))
                views.setViewVisibility(R.id.volume_down, shown(keys >= 3))
                views.setViewVisibility(R.id.volume_up, shown(keys >= 3))
                views.setViewVisibility(R.id.air, shown(width >= 180)) // plus étroit, le titre serait illisible
                shown = height - 16
                wide = width - 16 - 50 * keys
            } else {
                val parts = 3 + (if (pad) 3 else 0) + (if (channels) 1 else 0) + (if (lights) 1 else 0)
                shown = (height - 12) * 2 / parts - 6
                wide = width - 18
                views.setViewVisibility(R.id.pad, shown(pad))
                views.setViewVisibility(R.id.channels, shown(channels))
                views.setViewVisibility(R.id.lights, shown(lights))
                if (lights) choices(context, views, controller, width)
                // Étroit, le widget garde le volume et la lecture ; plus large, il ajoute les chaînes puis le son coupé.
                // Minuscule, il ne garde que deux grandes touches : lecture et arrêt.
                views.setViewVisibility(R.id.volume_down, shown(wide >= 120))
                views.setViewVisibility(R.id.volume_up, shown(wide >= 120))
                views.setViewVisibility(R.id.power_key, shown(wide < 120))
                views.setOnClickPendingIntent(R.id.power_key, Shortcuts.button(context, "key", "POWER"))
                views.setViewVisibility(R.id.previous, shown(width >= 230))
                views.setViewVisibility(R.id.next, shown(width >= 230))
                views.setViewVisibility(R.id.mute, shown(width >= 300))
                views.setOnClickPendingIntent(R.id.previous, Shortcuts.button(context, "step", "-1"))
                views.setOnClickPendingIntent(R.id.next, Shortcuts.button(context, "step", "1"))
                views.setOnClickPendingIntent(R.id.live, Shortcuts.button(context, "live", ""))
            }
            views.setImageViewBitmap(R.id.photo, scene(air.photo, WIDTH * shown.coerceAtLeast(30) / wide.coerceAtLeast(60)))

            // Le titre prend toute la place qu'il peut : deux lignes si la hauteur le permet, et une taille accordée à sa longueur.
            val tiny = !strip && wide < 120
            val lines = if (shown >= (if (tiny) 55 else if (wide >= 230) 90 else 84)) 2 else 1
            val detail = shown >= 44 && !tiny
            // Bas, le bloc met l'interrupteur à côté du titre et non au-dessus.
            val side = if (!strip && shown < 104 && wide >= 120) 52 else 12
            val fit = (wide - 12 - side) * (if (lines == 2) 1.8f else 1f) / (air.title.length.coerceAtLeast(6) * 0.47f)
            views.setInt(R.id.title, "setMaxLines", lines)
            // Un mot trop long pour la ligne serait coupé en plein milieu.
            val word = (wide - 12 - side) / (air.title.split(' ').maxOf { it.length }.coerceAtLeast(4) * 0.52f)
            val size = minOf(minOf(fit, word), (shown - 14 - if (detail) 19 else 0) / (1.2f * lines), 28f).coerceAtLeast(if (wide >= 180) 17f else 14f)
            views.setTextViewTextSize(R.id.title, TypedValue.COMPLEX_UNIT_DIP, size)
            views.setTextViewText(R.id.title, air.title)
            views.setTextViewText(R.id.detail, air.detail)
            views.setViewVisibility(R.id.detail, shown(detail))
            if (!strip) {
                val dp = context.resources.displayMetrics.density
                views.setViewPadding(R.id.words, (12 * dp).toInt(), 0, (side * dp).toInt(), (11 * dp).toInt())
                views.setViewVisibility(R.id.power, shown(wide >= 120))
                val inner = ((if (shown < 88 && !pad) 6 else 9) * dp).toInt()
                for (id in listOf(R.id.volume_down, R.id.volume_up, R.id.play, R.id.power_key, R.id.previous, R.id.next, R.id.mute)) views.setViewPadding(id, inner, inner, inner, inner)
                val logo = decode(air.logo)
                views.setViewVisibility(R.id.logo, shown(logo != null && shown - 34 - size * 1.2f * (if (air.title.length * 0.47f * size > wide - 12 - side) lines else 1) >= 46))
                if (logo != null) views.setImageViewBitmap(R.id.logo, logo)
            }
            val known = air.end > air.start
            views.setViewVisibility(R.id.progress, if (known) View.VISIBLE else View.INVISIBLE)
            if (known) views.setProgressBar(R.id.progress, 100, ((System.currentTimeMillis() - air.start) * 100 / (air.end - air.start)).toInt().coerceIn(0, 100), false)
            if (channels) channels(context, views, controller, if (width >= 300) 5 else if (width >= 200) 4 else 3)
            return views
        }

        private val LIGHTS = listOf("normal" to R.id.light_normal, "dim" to R.id.light_dim, "cinema" to R.id.light_cinema, "sunset" to R.id.light_sunset, "off" to R.id.light_off)

        /** Étroit, le widget garde les ambiances les plus utiles devant la TV. */
        private fun choices(context: Context, views: RemoteViews, controller: AppController, width: Int) {
            val left = if (width >= 300) emptySet() else if (width >= 235) setOf("sunset") else if (width >= 150) setOf("sunset", "normal") else setOf("sunset", "normal", "cinema")
            val now = controller.lightAct
            for ((act, id) in LIGHTS) {
                views.setViewVisibility(id, shown(act !in left))
                views.setInt(id, "setBackgroundResource", if (act == now && act != "off") R.drawable.widget_lit else R.drawable.widget_key)
                views.setTextColor(id, if (act == now && act != "off") 0xFF141735.toInt() else 0xFFFFF3DF.toInt())
                views.setOnClickPendingIntent(id, Shortcuts.button(context, "light", act))
            }
        }

        /** Widget des lumières seules. */
        fun lamps(context: Context, controller: AppController, width: Int, height: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_lights)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.lights_title, open)
            val ready = controller.lightChoices().isNotEmpty()
            val on = controller.lightsOn
            views.setTextViewText(R.id.lights_title, if (!ready) "Relie tes lumières dans Zappette" else controller.lightRoom.ifEmpty { "Lumières" } + if (on > 1) ", $on allumées" else if (on == 1) ", 1 allumée" else "")
            views.setViewVisibility(R.id.lights_title, shown(height >= 96 || !ready))
            views.setViewVisibility(R.id.lights, shown(ready))
            if (ready) choices(context, views, controller, width)
            return views
        }

        private fun shown(yes: Boolean) = if (yes) View.VISIBLE else View.GONE

        private fun channels(context: Context, views: RemoteViews, controller: AppController, count: Int) {
            val channels = controller.shortcutChannels(count)
            CHANNELS.forEachIndexed { i, (image, name) ->
                val (channel, logo) = channels.getOrNull(i) ?: run {
                    views.setViewVisibility(CELLS[i], View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(CELLS[i], View.VISIBLE)
                val bitmap = decode(logo)
                val shown = if (bitmap != null) image else name
                views.setViewVisibility(image, if (bitmap != null) View.VISIBLE else View.GONE)
                views.setViewVisibility(name, if (bitmap != null) View.GONE else View.VISIBLE)
                if (bitmap != null) views.setImageViewBitmap(image, bitmap) else views.setTextViewText(name, channel.name)
                views.setContentDescription(shown, channel.name)
                views.setOnClickPendingIntent(shown, Shortcuts.button(context, "tune", channel.number.toString()))
            }
        }

        private fun decode(bytes: ByteArray?): Bitmap? = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

        /** Photo recadrée, assombrie vers le bas pour le texte, coins arrondis : un widget ne sait pas le faire lui-même. */
        private fun scene(photo: ByteArray?, wanted: Int): Bitmap {
            val tall = wanted.coerceIn(120, WIDTH)
            val result = Bitmap.createBitmap(WIDTH, tall, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawRoundRect(0f, 0f, WIDTH.toFloat(), tall.toFloat(), 36f, 36f, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            val picture = decode(photo)
            if (picture == null) {
                paint.shader = LinearGradient(0f, 0f, WIDTH.toFloat(), tall.toFloat(), 0xFF39439A.toInt(), 0xFF0A0D2B.toInt(), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, WIDTH.toFloat(), tall.toFloat(), paint)
                return result
            }
            // Les visages sont plutôt dans le tiers haut de l'image.
            val high = minOf(picture.height, picture.width * tall / WIDTH)
            val wide = minOf(picture.width, high * WIDTH / tall)
            val top = (picture.height - high) * 28 / 100
            val left = (picture.width - wide) / 2
            canvas.drawBitmap(picture, Rect(left, top, left + wide, top + high), Rect(0, 0, WIDTH, tall), paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            paint.shader = LinearGradient(0f, 0f, 0f, tall.toFloat(), 0x4D0A0D2B, 0xFF0A0D2B.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), tall.toFloat(), paint)
            return result
        }
    }
}

/** Deux cases sur deux : le titre, le volume et la lecture. */
class SmallWidget : RemoteWidget()

/** Avec les flèches, OK et les chaînes favorites. */
class LargeWidget : RemoteWidget()

/** Ambiances de la pièce de la TV. */
class LightsWidget : RemoteWidget()
