package fr.zappette.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Lecteur de vidéos : le lecteur officiel de YouTube, habillé et commandé par player.js, dans une fenêtre posée sur l'interface.
 * En grand, il couvre tout. En petit, il reste dans un coin et la vidéo continue pendant qu'on parcourt Zappette : YouTube veut une image toujours visible, et rien ne passe devant.
 * Sa page contient du code de YouTube : elle n'a aucun pont natif. C'est l'appli qui l'interroge, et n'exécute que des actions connues.
 * À utiliser depuis le fil principal. [changed] prévient l'interface.
 */
class Player(private val activity: Activity, private val room: ViewGroup, private val hub: TvHub, private val changed: () -> Unit) : TvHub.Player {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var ready = false
    private var last = JSONObject()
    private var savedAt = 0L
    private var told: Boolean? = null
    private var load = ""
    var full = false
        private set
    val on get() = web != null
    val state: JSONObject get() = JSONObject().put("on", on).put("full", full).put("title", last.optJSONObject("video")?.optString("title").orEmpty())

    fun load(json: String) {
        load = json; last = JSONObject()
        if (web == null) open() else { note(); if (ready) run("__load($load)") }
        size(true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open() {
        val view = WebView(activity)
        web = view; ready = false; told = null; open = true
        view.setBackgroundColor(0xFF000000.toInt())
        view.isFocusable = false; view.isVerticalScrollBarEnabled = false; view.isHorizontalScrollBarEnabled = false
        view.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false; textZoom = 100
            useWideViewPort = true; setSupportZoom(false) // l'échelle de la page reste à 1, en grand comme dans le coin
        }
        view.setWebChromeClient(WebChromeClient())
        view.setWebViewClient(object : LocalPages(activity) {
            override fun onPageFinished(view: WebView, url: String) {
                if (ready || web !== view) return
                ready = true
                run("__load($load)"); run("__mini(${!full})")
                main.post(pulse)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { close(); return true }
        })
        room.addView(view)
        view.loadUrl("https://${activity.packageName}/player.html")
        hub.playing(this)
    }

    /** En grand, ou dans le coin en bas à droite, au tiers de l'écran. */
    fun size(big: Boolean) {
        val view = web ?: return
        full = big
        if (big) high = false
        val edge = room.width * 20 / 960
        view.layoutParams = if (big || room.width == 0) FrameLayout.LayoutParams(-1, -1) else FrameLayout.LayoutParams(room.width / 3, room.width * 3 / 16, (if (high) Gravity.TOP else Gravity.BOTTOM) or Gravity.END).apply { setMargins(0, edge, edge, edge) }
        view.bringToFront()
        // La page n'est prévenue qu'une fois la fenêtre à sa nouvelle taille.
        if (big) view.post { if (web === view && full) run("__mini(false)") } else run("__mini(true)")
        changed()
    }

    private var high = false
    /** En haut ou en bas, à droite : l'interface choisit le coin qui ne cache rien d'utile. */
    fun corner(top: Boolean) { val view = web ?: return; if (full || high == top) return; high = top; (view.layoutParams as? FrameLayout.LayoutParams)?.let { it.gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.END; view.layoutParams = it } }

    private val pulse = object : Runnable { override fun run() { ask("__state()"); main.postDelayed(this, 1000) } }

    private fun run(code: String) { web?.evaluateJavascript("window.__state && $code", null) }

    /** Exécute [code], qui rend l'état du lecteur et les actions demandées depuis la dernière fois. */
    private fun ask(code: String) {
        val view = web ?: return
        view.evaluateJavascript("window.__state && $code") { text ->
            val state = try { (JSONTokener(text ?: "null").nextValue() as? String)?.let(::JSONObject) } catch (_: JSONException) { null } ?: return@evaluateJavascript
            if (web !== view) return@evaluateJavascript
            val title = last.optJSONObject("video")?.optString("title")
            last = state
            hub.played(state.put("mini", !full))
            if (state.optJSONObject("video")?.optString("title") != title) changed()
            follow(!state.optBoolean("playing"))
            val out = state.optJSONArray("out")
            for (i in 0 until (out?.length() ?: 0)) act(out!!.optJSONObject(i) ?: continue)
            if (state.optBoolean("playing") && System.currentTimeMillis() - savedAt > 10_000) note()
        }
    }

    /** « Soirée film » : les lumières suivent aussi ce lecteur. Seuls les changements partent vers les lampes. */
    private fun follow(paused: Boolean) {
        if (paused == told || !hub.evening.on) return
        told = paused
        Thread { try { hub.evening.see(paused) } catch (_: fr.zappette.core.TvException) {} }.start()
    }

    private fun act(o: JSONObject) {
        when (o.optString("do")) {
            "next" -> hub.call("videoNext", o) { ok, v -> if (ok) say("__next(${JSONObject.quote(o.optString("id"))}, $v)") }
            "keep" -> hub.call("videoKeep", o) { _, v -> say("__say(${JSONObject.quote("$v")})") }
            "follow" -> hub.call("videoFollow", o) { _, v -> say("__say(${JSONObject.quote("$v")})") }
            "note" -> note()
            "youtube" -> youtube(o.optString("id"), o.optInt("at"))
            "mini" -> size(false)
            "close" -> close()
        }
    }

    /** Demande d'un appareil autorisé, déjà vérifiée par le cœur. */
    override fun order(o: JSONObject) = activity.runOnUiThread {
        if (web == null) return@runOnUiThread
        when (o.optString("do")) {
            "key" -> o.optString("key").let { if (it in fr.zappette.core.Pilot.KEYS) ask("__key('$it')") }
            "seek" -> run("__seek(${o.optInt("at")})")
            "speed" -> run("__speed(${o.optDouble("value", 1.0)})")
            "captions" -> run("__captions(${o.optBoolean("on")})")
            "add" -> run("__add(${o.optJSONObject("video")})")
            "load" -> load(o.getJSONObject("load").toString())
            "mini" -> size(false)
            "full" -> size(true)
            "close" -> close()
        }
    }

    private fun say(code: String) = activity.runOnUiThread { run(code) }

    /** Retient où en est la vidéo. Une bande-annonce ne se retient pas. */
    private fun note() {
        savedAt = System.currentTimeMillis()
        val video = last.optJSONObject("video") ?: return
        if (!last.optBoolean("trailer") && last.optDouble("duration", 0.0) > 0) hub.call("videoAt", JSONObject().put("video", video).put("at", last.optDouble("at", 0.0)).put("duration", last.optDouble("duration"))) { _, _ -> }
    }

    private fun youtube(id: String, at: Int) {
        if (!Regex("[\\w-]{11}").matches(id)) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id" + if (at > 5) "&t=$at" else "")).setPackage("com.google.android.youtube.tv"))
            close()
        } catch (_: ActivityNotFoundException) { run("__say(\"L'appli YouTube n'est pas installée sur cette TV.\")") }
    }

    /** Vrai si la touche est pour la vidéo : toutes quand elle est en grand, celles de lecture quand elle est dans son coin. */
    fun key(event: KeyEvent): Boolean {
        if (web == null) return false
        val media = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "toggle"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "next"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "previous"
            KeyEvent.KEYCODE_MEDIA_REWIND -> "back"
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
            KeyEvent.KEYCODE_MEDIA_STOP -> "stop"
            else -> null
        }
        val name = media ?: if (!full) return false else when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> "down"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> "ok"
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && (event.repeatCount == 0 || name in REPEATED)) if (name == "stop") close() else ask("__key('$name')")
        return true
    }

    /** Retour, en grand : ferme d'abord ce que montre le lecteur, puis la vidéo passe dans son coin. */
    fun back() { web?.evaluateJavascript("window.__back ? __back() : false") { if (it != "true") size(false) } }

    fun close() {
        val view = web ?: return
        note()
        main.removeCallbacks(pulse)
        web = null; ready = false; full = false; open = false
        room.removeView(view); view.destroy()
        hub.playing(null)
        changed()
    }

    companion object {
        /** Une vidéo est ouverte dans Zappette. */
        @Volatile var open = false
            private set
        private val REPEATED = setOf("left", "right", "up", "down", "back", "forward")
    }
}
