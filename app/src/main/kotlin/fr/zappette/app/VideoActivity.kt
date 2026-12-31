package fr.zappette.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import fr.zappette.core.TvException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Une vidéo YouTube lue sur le téléphone. En haut, le lecteur officiel, dans une fenêtre sans aucun pont natif et devant laquelle rien ne passe.
 * Dessous, la page de Zappette (video.html). Téléphone couché, la vidéo prend tout l'écran.
 * Retour ou Accueil la réduit en petite fenêtre d'Android : elle continue pendant qu'on navigue. C'est pour cela qu'elle a sa propre tâche.
 */
class VideoActivity : Activity() {
    private lateinit var player: WebView
    private lateinit var page: WebView
    private var video = JSONObject()
    private var next = JSONArray()
    private var forced = false
    private var last = ""
    private var noted = 0
    private val controller get() = (application as ZappetteApp).controller
    private val tick = object : Runnable { override fun run() { read(); player.postDelayed(this, 1000) } }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!take(intent)) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = WebView(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            setWebChromeClient(WebChromeClient())
            setWebViewClient(object : WebViewClient() {
                /** Les liens du lecteur s'ouvrent dans l'appli YouTube, jamais ici. */
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame || request.url.host == "www.youtube.com" && request.url.path.orEmpty().startsWith("/embed/")) return false
                    if (request.hasGesture() && request.url.scheme == "https") try { leaving = true; startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: ActivityNotFoundException) {}
                    return true
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { finish(); return true }
            })
        }
        page = WebView(this).apply {
            setBackgroundColor(getColor(R.color.corps))
            settings.javaScriptEnabled = true
            settings.textZoom = 100
            setWebViewClient(object : WebViewClient() {
                @Deprecated("Remplacé dans les API récentes, mais appelé partout")
                override fun shouldOverrideUrlLoading(view: WebView, url: String) = true
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { finish(); return true }
            })
            addJavascriptInterface(Bridge(), "ZappetteVideo")
        }
        setContentView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF000000.toInt()); addView(player); addView(page, LinearLayout.LayoutParams(-1, 0, 1f)) })
        place()
        play(intent.getIntExtra(START, 0))
        page.loadUrl("file:///android_asset/video.html")
        player.postDelayed(tick, 1500)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(button, IntentFilter(TOGGLE), Context.RECEIVER_NOT_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(button, IntentFilter(TOGGLE))
    }

    private fun take(intent: Intent): Boolean {
        val v: JSONObject; val n: JSONArray
        try { v = JSONObject(intent.getStringExtra(ABOUT).orEmpty()); n = JSONArray(intent.getStringExtra(NEXT) ?: "[]") } catch (_: JSONException) { return false }
        if (!ID.matches(v.optString("id"))) return false
        video = v; next = n
        return true
    }
    /** Une autre vidéo est choisie pendant que celle-ci continue en petit : elle prend sa place, en grand. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::player.isInitialized) return
        note()
        if (!take(intent)) return
        play(intent.getIntExtra(START, 0))
        page.evaluateJavascript("window.__start && __start(${JSONObject().put("video", video).put("next", next)})", null)
    }

    // ---- Petite fenêtre. Une pause y reste possible : c'est la seule touche qu'Android laisse ajouter.
    private var small = false
    private var stopped = false
    private var playing = true
    private val button = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { player.evaluateJavascript("(function(){var v=document.querySelector('video');if(v)v.paused?v.play():v.pause()})()") { read() } }
    }
    private fun params(): PictureInPictureParams {
        val label = if (playing) "Pause" else "Lire"
        val tap = PendingIntent.getBroadcast(this, 0, Intent(TOGGLE).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
        return PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).setActions(listOf(RemoteAction(Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play), label, label, tap))).build()
    }
    /** Faux si ce téléphone ne le permet pas, ou si la personne l'a refusé dans ses réglages. */
    private fun shrink(): Boolean = playing && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) && try { enterPictureInPictureMode(params()) } catch (_: IllegalStateException) { false }
    override fun onUserLeaveHint() { super.onUserLeaveHint(); if (::player.isInitialized && !leaving) shrink() }
    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config)
        small = on
        if (!::player.isInitialized) return
        place()
        // Fermée par sa croix, et non remise en grand : il n'y a plus rien à garder.
        if (!on) player.postDelayed({ if (stopped && !isDestroyed) finishAndRemoveTask() }, 400)
    }
    private var leaving = false

    private fun wide() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    @Suppress("DEPRECATION")
    private fun place() {
        val wide = wide() || small
        page.visibility = if (wide) View.GONE else View.VISIBLE
        player.layoutParams = LinearLayout.LayoutParams(-1, if (wide) -1 else resources.displayMetrics.widthPixels * 9 / 16)
        window.decorView.systemUiVisibility = if (wide && !small) View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION else 0
    }
    override fun onConfigurationChanged(config: Configuration) { super.onConfigurationChanged(config); if (::player.isInitialized) place() }

    // YouTube demande aux applis de se nommer ainsi, sinon le lecteur refuse la vidéo (erreur 153).
    private fun play(at: Int) {
        last = ""
        player.loadUrl("https://www.youtube.com/embed/${video.getString("id")}?autoplay=1&playsinline=1&rel=0&fs=0&hl=fr" + if (at > 0) "&start=$at" else "", mapOf("Referer" to "https://$packageName"))
    }

    /** Position lue dans le lecteur, sauf pendant une publicité, dont la durée n'est pas celle de la vidéo. */
    private fun read() {
        val id = video.optString("id")
        player.evaluateJavascript("(function(){var v=document.querySelector('video'),p=document.querySelector('.html5-video-player');return v&&v.duration>0&&!(p&&p.classList.contains('ad-showing'))?[v.currentTime,v.duration,v.paused?0:1,v.ended?1:0].join('|'):''})()") { said ->
            val n = said.trim('"').split('|').mapNotNull { it.toDoubleOrNull() }
            if (n.size != 4 || id != video.optString("id") || isDestroyed) return@evaluateJavascript
            say("__state(" + JSONObject().put("id", id).put("at", n[0]).put("duration", n[1]).put("playing", n[2] > 0).put("ended", n[3] > 0) + ")")
            last = said.trim('"')
            if (playing != n[2] > 0) {
                playing = n[2] > 0
                if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (small) setPictureInPictureParams(params())
            }
            if (++noted % 5 == 0 || n[2] == 0.0) note()
        }
    }

    private var kept = ""
    /** Garde la place, pour reprendre ici ou sur la TV. */
    private fun note() {
        if (last.isEmpty() || last == kept) return
        kept = last
        val n = last.split('|').map { it.toDouble() }; val about = JSONObject(video.toString())
        thread { try { controller.contents.videos.watched(about, n[0], n[1]) } catch (_: TvException) {} catch (_: JSONException) {} }
    }

    private fun say(code: String) { if (!isDestroyed) page.evaluateJavascript("window.__state && $code", null) }

    /** Seulement ce que la page du lecteur demande : aucune autre commande de l'appli n'y est accessible. */
    private inner class Bridge {
        @JavascriptInterface
        fun call(id: String, method: String, args: String) {
            val a = JSONObject(args)
            val reply = { ok: Boolean, value: Any -> runOnUiThread { say("__reply(${JSONObject.quote(id)}, $ok, ${if (value is String) JSONObject.quote(value) else value.toString()})") } }
            fun ask(what: String) = controller.call("phoneVideo", a.put("what", what)) { ok, v -> reply(ok, if (ok) (v as JSONObject).opt("data") ?: JSONObject.NULL else v) }
            when (method) {
                "ready" -> runOnUiThread { reply(true, JSONObject().put("video", video).put("next", next)) }
                "play" -> runOnUiThread { note(); val v = a.getJSONObject("video"); if (ID.matches(v.optString("id"))) { video = v; play(a.optInt("at")) }; reply(true, JSONObject.NULL) }
                "seek" -> runOnUiThread { player.evaluateJavascript("(function(){var v=document.querySelector('video');if(v){v.currentTime=${a.getInt("at")};v.play()}})()", null); reply(true, JSONObject.NULL) }
                "full" -> runOnUiThread { forced = true; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; reply(true, JSONObject.NULL) }
                "around" -> ask("videoAround")
                "keep" -> ask("videoKeep")
                "follow" -> ask("videoFollow")
                "tv" -> controller.call("videoHand", a) { ok, v ->
                    reply(ok, v)
                    if (ok) runOnUiThread { note(); Toast.makeText(this@VideoActivity, "La vidéo continue sur la TV.", Toast.LENGTH_SHORT).show(); finishAndRemoveTask() }
                }
                else -> reply(false, "Commande inconnue.")
            }
        }
    }

    @Deprecated("Suffisant tant que targetSdk reste à 33")
    override fun onBackPressed() {
        // Plein écran demandé par la touche : Retour revient d'abord à la page.
        if (forced) { forced = false; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; player.postDelayed({ if (!isDestroyed && !forced) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER }, 2500) } else if (!shrink()) finishAndRemoveTask()
    }

    // La petite fenêtre est « en pause » pour Android alors qu'elle se voit : la vidéo ne s'arrête que lorsqu'elle est cachée.
    override fun onPause() { if (::player.isInitialized) note(); super.onPause() }
    override fun onResume() { super.onResume(); leaving = false }
    override fun onStop() { stopped = true; if (::player.isInitialized) { note(); player.onPause() }; super.onStop() }
    override fun onStart() { super.onStart(); stopped = false; if (::player.isInitialized) player.onResume() }
    override fun onDestroy() { if (::player.isInitialized) { try { unregisterReceiver(button) } catch (_: IllegalArgumentException) {}; player.removeCallbacks(tick); player.destroy(); page.destroy() }; super.onDestroy() }

    companion object { const val ABOUT = "about"; const val START = "start"; const val NEXT = "next"; private const val TOGGLE = "fr.zappette.app.VIDEO_TOGGLE"; private val ID = Regex("[\\w-]{11}") }
}
