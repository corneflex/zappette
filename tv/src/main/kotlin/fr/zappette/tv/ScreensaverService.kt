package fr.zappette.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import fr.zappette.core.Guide
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Écran de veille de la TV : les photos de l'album, l'heure, la météo et le prochain rendez-vous. Sans page web, pour ménager la mémoire. */
class ScreensaverService : DreamService() {
    private var scene: Scene? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        scene = Scene(this) { (application as TvApp).hub.ambient() }.also { setContentView(it.view) }
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); scene?.start() }
    override fun onDreamingStopped() { scene?.stop(); super.onDreamingStopped() }
    override fun onDetachedFromWindow() { scene?.stop(); scene = null; super.onDetachedFromWindow() }

    /** [source] est appelée hors du fil principal, au début puis tous les quarts d'heure. */
    class Scene(private val context: Context, private val source: () -> JSONObject) {
        private val main = Handler(Looper.getMainLooper())
        private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "veille").apply { isDaemon = true } }
        private val point = context.resources.displayMetrics.density
        private fun dp(n: Int) = (n * point).toInt()
        private val faces = Array(2) { ImageView(context).apply { alpha = 0f; scaleType = ImageView.ScaleType.CENTER_CROP } }
        private val time = text(92f, 0xFFFFF3DF.toInt())
        private val date = text(25f, 0xFFFFF3DF.toInt())
        private val weather = text(25f, 0xFFFFD23F.toInt())
        private val event = text(22f, 0xFFFFF3DF.toInt())
        private val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            listOf(time, date, weather, event).forEach { addView(it) }
        }
        private var face = 0
        private var photos = JSONArray()
        private var order = emptyList<Int>()
        private var at = -1
        private var pace = 20_000L
        private var failed = 0
        private var side = 0
        @Volatile private var running = false

        val view: View = FrameLayout(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF101437.toInt(), 0xFF2B2F7E.toInt(), 0xFF7D4A86.toInt()))
            faces.forEach { addView(it, FrameLayout.LayoutParams(-1, -1)) }
            addView(View(context).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xD0070918.toInt(), 0x00070918)) }, FrameLayout.LayoutParams(-1, dp(330), Gravity.BOTTOM))
            addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(48), 0, dp(48), dp(36)) })
        }

        private fun text(size: Float, color: Int) = TextView(context).apply {
            textSize = size; setTextColor(color); typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); includeFontPadding = false
            setShadowLayer(8 * point, 0f, 2 * point, 0x99000000.toInt()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(620); setPadding(0, dp(5), dp(8), 0)
        }

        fun start() { if (running) return; running = true; tick(); refresh() }

        fun stop() { running = false; main.removeCallbacksAndMessages(null); work.shutdownNow() }

        private fun tick() {
            if (!running) return
            val now = System.currentTimeMillis()
            time.text = Guide.hour(now)
            date.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).apply { timeZone = Guide.PARIS }.format(Date(now)).replaceFirstChar { it.uppercase() }
            main.postDelayed(::tick, 60_000 - now % 60_000 + 50)
        }

        private fun refresh() {
            later {
                val o = source()
                main.post { if (running) show(o) }
            }
            main.postDelayed(::refresh, 15 * 60_000L)
        }

        private fun later(block: () -> Unit) { try { work.execute { try { block() } catch (e: RuntimeException) { fr.zappette.app.CrashReport.save(context, e) } } } catch (_: java.util.concurrent.RejectedExecutionException) {} }

        private fun show(o: JSONObject) {
            line(weather, o.optJSONObject("weather")?.let { "${it.getInt("temp")}° ${sky(it.getInt("code"))}, ${it.getString("city")}" })
            line(event, o.optJSONObject("event")?.let { e -> "${day(e.getLong("start"))} à ${Guide.hour(e.getLong("start"))} : ${e.getString("title")}" })
            pace = o.optLong("pace", 10).coerceIn(10, 120) * 1000
            val l = o.optJSONArray("photos") ?: JSONArray()
            if (l.length() == photos.length()) return
            photos = l
            order = (0 until l.length()).toList().let { if (o.optBoolean("shuffle", true)) it.shuffled() else it }
            at = -1
            next()
        }

        private fun line(v: TextView, t: String?) { v.text = t.orEmpty(); v.visibility = if (t == null) View.GONE else View.VISIBLE }

        private fun day(start: Long): String {
            val f = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = Guide.PARIS }
            val now = System.currentTimeMillis()
            return when (f.format(Date(start))) {
                f.format(Date(now)) -> "Aujourd'hui"; f.format(Date(now + 24 * 3_600_000L)) -> "Demain"
                else -> SimpleDateFormat("EEEE", Locale.FRANCE).apply { timeZone = Guide.PARIS }.format(Date(start)).replaceFirstChar { it.uppercase() }
            }
        }

        private fun next() {
            if (!running || order.isEmpty()) return
            at = (at + 1) % order.size
            val p = photos.getJSONObject(order[at])
            later {
                val image = load(p.getString("url") + "=w1920-h1080")
                main.post {
                    if (!running) { image?.recycle(); return@post }
                    // Wi-Fi absent : on espace les essais, l'heure reste affichée.
                    if (image == null) { failed++; main.postDelayed(::next, minOf(60_000L, 3000L * failed)); return@post }
                    failed = 0
                    swap(image)
                    main.postDelayed(::next, pace)
                }
            }
        }

        private fun swap(image: Bitmap) {
            val old = faces[face]; face = face xor 1; val new = faces[face]
            new.scaleType = if (image.height > image.width * .95) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            new.setImageBitmap(image)
            new.animate().alpha(1f).setDuration(1200).start()
            old.animate().alpha(0f).setDuration(1200).withEndAction { old.setImageDrawable(null) }.start()
            // Le texte change de place de temps en temps : rien ne doit rester des heures au même endroit de l'écran.
            if (at % 6 == 5) { side = side xor 1; info.animate().alpha(0f).setDuration(500).withEndAction {
                (info.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.BOTTOM or (if (side == 0) Gravity.START else Gravity.END); info.requestLayout(); info.animate().alpha(1f).setDuration(500).start()
            }.start() }
        }

        private fun load(url: String): Bitmap? {
            if (!url.startsWith("https://")) return null
            val c = try { URL(url).openConnection() as HttpURLConnection } catch (_: IOException) { return null }
            return try {
                c.connectTimeout = 8000; c.readTimeout = 15_000
                c.inputStream.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) }
            } catch (_: IOException) { null } catch (_: OutOfMemoryError) { null } finally { c.disconnect() }
        }

        private fun sky(code: Int) = when (code) {
            0, 1 -> "ciel clair"; 2 -> "quelques nuages"; 3 -> "couvert"; 45, 48 -> "brouillard"; in 51..57 -> "bruine"; in 61..67, in 80..82 -> "pluie"
            in 71..77, 85, 86 -> "neige"; in 95..99 -> "orage"; else -> ""
        }
    }
}
