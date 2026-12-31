package fr.zappette.tv

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import fr.zappette.app.CrashReport
import fr.zappette.app.Updater
import fr.zappette.core.Handover
import fr.zappette.core.Icons
import fr.zappette.core.Oqee
import fr.zappette.core.Pilot
import fr.zappette.core.TvException
import org.json.JSONArray
import org.json.JSONObject

/** Shows the interface (assets/index.html), passes it the remote's keys and opens the other apps. */
class TvActivity : Activity() {
    private val app get() = application as TvApp
    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private val radio by lazy { RadioPlayer(this) { emit("radio", it) } }
    private var radioUsed = false
    private val sound = Sound()
    private val room by lazy { FrameLayout(this) }
    private val clip by lazy { Clip(this, room, { on -> web.setBackgroundColor(if (on) android.graphics.Color.TRANSPARENT else getColor(R.color.corps)) }) { emit("clip", it) } }
    private var clipUsed = false
    /** The open video: when large it hides the interface, which then has nothing left to draw. */
    private val video: Player by lazy { Player(this, room, app.hub, ::videoMoved) }
    private fun videoMoved() { web.visibility = if (video.full) android.view.View.INVISIBLE else android.view.View.VISIBLE; keepOn(); emit("video", video.state) }
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as android.media.AudioManager }
    private val silence = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener {}.build()
    private var hearing: String? = null
    private var ready = false
    private var wanted: JSONObject? = null
    private var listening: String? = null
    private var awake = false
    private val rest = Runnable { awake = false; keepOn() }
    private fun keepOn() = if (awake || video.on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.corps))
            settings.javaScriptEnabled = true
            settings.textZoom = 100
            // The interface sounds and the opening do not follow a touch.
            settings.mediaPlaybackRequiresUserGesture = false
            // The page is drawn for a width of 960 pixels, whatever the TV's resolution.
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER
            // The page is local and must stay so: no link can bring a remote site in front of the native bridge.
            setWebViewClient(object : WebViewClient() {
                @Deprecated("Remplacé dans les API récentes, mais appelé partout")
                override fun shouldOverrideUrlLoading(view: WebView, url: String) = true

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    CrashReport.save(this@TvActivity, "Le moteur d'affichage s'est arrêté (${if (detail.didCrash()) "erreur" else "mémoire insuffisante"}).")
                    recreate()
                    return true
                }
            })
            addJavascriptInterface(Bridge(), "ZappetteNative")
            loadUrl("file:///android_asset/index.html")
        }
        room.setBackgroundColor(getColor(R.color.corps))
        room.addView(web)
        setContentView(room)
        if (savedInstanceState == null) wanted = page(intent)
        CrashReport.take(this, app.version)?.let { report ->
            AlertDialog.Builder(this).setTitle("Zappette s'est arrêtée la dernière fois").setMessage(report).setPositiveButton("Fermer", null).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val page = page(intent) ?: return
        if (ready) emit("open", page) else wanted = page
    }

    /** "zappette://tv/meteo": only a known page is accepted. */
    private fun page(intent: Intent?): JSONObject? {
        val path = intent?.data?.takeIf { it.scheme == "zappette" && it.host == "tv" }?.pathSegments ?: return null
        if (path.lastOrNull() == Pilot.ASK) return app.hub.introduce(intent.data?.getQueryParameter("cle").orEmpty(), intent.data?.getQueryParameter("nom").orEmpty())?.let { JSONObject().put("pair", it) }
        // From "À reprendre" on the home screen: only a video already started here is accepted.
        if (path.size == 2 && path[0] == "video") return app.hub.resumable(path[1])?.let { JSONObject().put("page", "videos").put("video", it) }
        return path.lastOrNull()?.takeIf { it in Handover.PAGES }?.let { JSONObject().put("page", it) }
    }

    override fun onStart() {
        super.onStart()
        main.removeCallbacksAndMessages(CHANNEL)
        app.hub.screen(true)
        web.onResume()
        if (ready) { emit("hidden", JSONObject().put("on", false)); ReminderReceiver.check(this) }
        app.hub.listener = ::emit // what was waiting for the page goes out now
        if (app.hub.evening.on) Thread { try { app.hub.evening.back() } catch (_: TvException) {}; emit("evening", JSONObject().put("on", app.hub.evening.on)) }.start()
    }

    override fun onStop() {
        if (radioUsed) { radio.stop(); emit("radio", JSONObject().put("playing", false)) }
        sound.off()
        if (video.on) video.close()
        rid() // another app is coming: it needs the video decoder
        emit("hidden", JSONObject().put("on", true))
        app.hub.close()
        app.hub.listener = null
        app.hub.screen(false)
        web.onPause() // no more frames to prepare while Zappette is hidden
        super.onStop()
    }

    /** The TV is short of memory, or Zappette is no longer on screen: kept images and the clip's window are released. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < TRIM_MEMORY_RUNNING_LOW || isDestroyed) return
        web.clearCache(false) // RAM only
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (radioUsed) radio.stop()
        sound.off()
        if (clipUsed) clip.close()
        if (video.on) video.close()
        if (ready) app.hub.pageReady(false)
        web.destroy()
        super.onDestroy()
    }

    /** Keys go straight to the interface: the page does not always have focus when returning from another app. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (video.key(event)) return true
        val down = event.action == KeyEvent.ACTION_DOWN
        val media = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> "toggle"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "next"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "previous"
            else -> null
        }
        if (media != null) {
            if (down && event.repeatCount == 0) emit("media", JSONObject().put("key", media))
            return true
        }
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
            KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
            KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> "Enter"
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> "ContextMenu"
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> "${event.keyCode - KeyEvent.KEYCODE_0}"
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "${event.keyCode - KeyEvent.KEYCODE_NUMPAD_0}"
            else -> return super.dispatchKeyEvent(event)
        }
        val digit = name.length == 1
        if (down && !(digit && event.repeatCount > 0)) script("window.__key && __key('$name', ${event.repeatCount > 0})")
        if (event.action == KeyEvent.ACTION_UP) script("window.__keyup && __keyup('$name')")
        return true
    }

    @Deprecated("Suffisant tant que targetSdk reste à 33")
    override fun onBackPressed() {
        if (video.full) return video.back()
        web.evaluateJavascript("window.__back ? __back() : false") { handled -> if (handled != "true") moveTaskToBack(true) }
    }

    private fun emit(name: String, data: JSONObject) = script("window.__event && __event(${JSONObject.quote(name)}, $data)")

    private fun reply(id: String, ok: Boolean, value: Any) {
        val json = if (value is String) JSONObject.quote(value) else value.toString()
        script("__reply(${JSONObject.quote(id)}, $ok, $json)")
    }

    private fun script(code: String) = runOnUiThread { if (!isDestroyed) web.evaluateJavascript(code, null) }

    private inner class Bridge {
        /** Called by tv.js, on a WebView thread. */
        @JavascriptInterface
        fun call(id: String, method: String, args: String) {
            val a = JSONObject(args)
            if (method == "platform") runOnUiThread { if (!isDestroyed) platform(id, a) }
            else app.hub.call(method, a) { ok, value -> reply(id, ok, value) }
        }

        /** The sound of the moment, read again at every animation frame. */
        @JavascriptInterface
        fun sound(): String = sound.read()
    }

    private fun platform(id: String, a: JSONObject) {
        val action = a.getString("action")
        val answer: Any = when (action) {
            "ready" -> { ready = true; main.post { app.hub.pageReady(true) }; ReminderReceiver.check(this); (wanted ?: JSONObject.NULL).also { wanted = null } }
            "apps" -> apps()
            // One medium at a time: what was playing stops for good before the next starts.
            "channel", "watch", "play" -> if (a.optBoolean("quiet")) launch(action, a) ?: return reply(id, false, "OQEE by Free n'a pas voulu s'ouvrir. Est-il installé sur cette TV ?") else return hush { platform(id, a.put("quiet", true)) }
            "video" -> { when (a.optString("do")) { "full" -> video.size(true); "high" -> video.corner(true); "low" -> video.corner(false); "close" -> video.close() }; JSONObject.NULL }
            "open" -> {
                val pkg = a.getString("pkg")
                if (pkg in Oqee.PACKAGES && !a.optBoolean("quiet")) return hush { platform(id, a.put("quiet", true)) }
                val url = a.optString("url")
                val start = if (url.startsWith("https://")) Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg) else null
                val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg)
                if (!(start != null && open(start)) && !(launch != null && open(launch))) return reply(id, false, "Cette appli ne s'est pas ouverte. Est-elle installée sur la TV ?")
                JSONObject.NULL
            }
            "update" -> return update(id)
            "overlay" -> {
                if (a.optBoolean("ask") && !Settings.canDrawOverlays(this) && !open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))))
                    return reply(id, false, "Cette TV ne propose pas ce réglage. Il s'autorise depuis ton Mac.")
                Settings.canDrawOverlays(this)
            }
            "example" -> { ReminderReceiver.example(this); JSONObject.NULL }
            "radio" -> {
                val url = a.optString("url")
                if (url.isEmpty()) { if (radioUsed) radio.stop() } else { radioUsed = true; radio.play(url) }
                JSONObject.NULL
            }
            "ask" -> return ask(id, a.getString("title"))
            "voice" -> return listen(id, a.getString("title"))
            "evening" -> { PlaybackListenerService.begin(this); PlaybackListenerService.allowed(this) }
            "listener" -> {
                if (a.optBoolean("ask") && !PlaybackListenerService.allowed(this) && !open(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")))
                    return reply(id, false, "Cette TV ne propose pas ce réglage. Il s'autorise depuis ton Mac.")
                PlaybackListenerService.allowed(this)
            }
            "screensaver" -> {
                val mine = Settings.Secure.getString(contentResolver, "screensaver_components").orEmpty().contains("fr.zappette.tv.ScreensaverService")
                if (a.optBoolean("ask") && !mine && !open(Intent(Settings.ACTION_DREAM_SETTINGS))) return reply(id, false, "Cette TV ne propose pas ce réglage. Il se choisit depuis ton Mac.")
                mine
            }
            "homeRow" -> { HomeRows.ask(this)?.let { try { startActivityForResult(it, ROW) } catch (_: ActivityNotFoundException) { return reply(id, false, "L'accueil de cette TV n'accepte pas de rangée.") } } ?: return reply(id, false, "La rangée n'est pas encore prête, ou l'accueil de cette TV n'en accepte pas."); JSONObject.NULL }
            "sound" -> return hear(id, a)
            "clip" -> { if (a.optBoolean("off") && !clipUsed) return reply(id, true, JSONObject.NULL); clipUsed = true; a.remove("action"); clip.order(a); JSONObject.NULL }
            "awake" -> { stayAwake(a.optBoolean("on")); JSONObject.NULL }
            else -> return reply(id, false, "Action inconnue.")
        }
        reply(id, true, answer)
    }

    private fun launch(action: String, a: JSONObject): Any? {
        if (action == "play") { video.load(a.getJSONObject("load").toString()); return JSONObject.NULL }
        if (action == "watch") return watch(a)
        val oqee = Oqee.PACKAGES.firstOrNull { packageManager.getLaunchIntentForPackage(it) != null || packageManager.getLeanbackLaunchIntentForPackage(it) != null } ?: return null
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(a.getString("url"))).setPackage(oqee)
        if (link.data?.scheme != "https" || !open(link)) return null
        // While its player is not open, OQEE answers with the last channel and only obeys the next link.
        // Coming back here, or requesting another channel, cancels these repeats.
        main.removeCallbacksAndMessages(CHANNEL)
        for (wait in longArrayOf(3500, 7000)) main.postAtTime({ open(link) }, CHANNEL, android.os.SystemClock.uptimeMillis() + wait)
        return JSONObject.NULL
    }

    /** Gives up everything the animation holds: listening to the sound, the clip and its decoder, the canvas. */
    private fun rid() {
        sound.off()
        if (clipUsed) clip.close()
        emit("rid", JSONObject())
    }

    private var hushing = 0
    /**
     * Stops the video, radio and music, then calls [then]. Android first cuts the sound of this TV's other apps; Spotify then confirms.
     * Two and a half seconds at most: a Spotify failure does not prevent watching a channel. A more recent request replaces the one waiting.
     */
    private fun hush(then: () -> Unit) {
        val turn = ++hushing
        if (video.on) video.close()
        if (radioUsed) { radio.stop(); emit("radio", JSONObject().put("playing", false)) }
        rid()
        audio.requestAudioFocus(silence)
        var gone = false
        val go = Runnable { if (!gone && turn == hushing && !isDestroyed) { gone = true; audio.abandonAudioFocusRequest(silence); then() } }
        main.postDelayed(go, 2500)
        Thread { app.hub.hush(); main.postDelayed(go, 150) }.start()
    }

    /** Opens a title in a platform. Those without a search link go through Google TV's page. Returns what is left to do. */
    private fun watch(a: JSONObject): String {
        val title = a.getString("title")
        val service = a.getString("service")
        val words = Uri.encode(title)
        val direct = when (service) {
            "Disney+" -> "https://www.disneyplus.com/search?q=$words" to "com.disney.disneyplus"
            "Prime Video" -> "https://app.primevideo.com/search?phrase=$words" to "com.amazon.amazonvideo.livingroom"
            else -> null
        }
        if (direct != null && open(Intent(Intent.ACTION_VIEW, Uri.parse(direct.first)).setPackage(direct.second))) return "Choisis « $title » dans $service."
        val google = Intent(Intent.ACTION_SEARCH).setComponent(ComponentName.unflattenFromString(GOOGLE_SEARCH)).putExtra("query", title)
        if (open(google)) return "Choisis $service sur la fiche de Google TV."
        val pkg = Icons.KNOWN.firstOrNull { it.name == service }?.pkg
        val launch = pkg?.let { packageManager.getLeanbackLaunchIntentForPackage(it) ?: packageManager.getLaunchIntentForPackage(it) }
        if (launch != null && open(launch)) return "Cherche « $title » dans $service."
        return "$service ne s'est pas ouvert. Est-il installé sur la TV ?"
    }

    /** Copies the new version from the Mac, then lets Android ask for confirmation. */
    private fun update(id: String) {
        Thread {
            try {
                val file = Updater.file(this)
                var last = -1
                app.hub.fetchUpdate(file) { if (it / 5 != last) { last = it / 5; emit("progress", JSONObject().put("percent", it)) } }
                reply(id, true, Updater.install(this, file, "Zappette va se fermer pour se mettre à jour."))
            } catch (e: TvException) {
                reply(id, false, e.message ?: "Erreur")
            } catch (e: Exception) {
                CrashReport.save(this, e)
                reply(id, false, "La mise à jour a échoué. Réessaie.")
            }
        }.start()
    }

    private fun open(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    private fun apps(): JSONArray {
        val out = JSONArray()
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }.distinctBy { it.first }.filter { it.first != packageName }
            .sortedBy { (pkg, name) -> val known = Icons.KNOWN.indexOfFirst { it.pkg == pkg }; (if (known < 0) "999" else "%03d".format(known)) + name.lowercase() }
            .forEach { (pkg, name) -> out.put(JSONObject().put("pkg", pkg).put("name", Icons.KNOWN.firstOrNull { it.pkg == pkg }?.name ?: name)) }
        return out
    }

    /** Listens to the TV's output for the animations. Answers "yes", "no" (refused or impossible) or "ask" (the person has not been asked yet). */
    private fun hear(id: String, a: JSONObject) {
        if (a.has("on") && !a.getBoolean("on")) { sound.off(); return reply(id, true, JSONObject.NULL) }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return reply(id, true, if (sound.on()) "yes" else "no")
        if (!a.optBoolean("ask")) return reply(id, true, "ask")
        hearing?.let { reply(it, true, "no") }
        hearing = id
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), SOUND)
    }

    override fun onRequestPermissionsResult(request: Int, names: Array<out String>, given: IntArray) {
        if (request != SOUND) return
        val id = hearing ?: return
        hearing = null
        reply(id, true, if (given.firstOrNull() == PackageManager.PERMISSION_GRANTED && sound.on()) "yes" else "no")
    }

    /** The remote's microphone, through the TV's speech recognition. Empty if nothing is understood. */
    private fun listen(id: String, title: String) {
        listening?.let { reply(it, true, "") }
        listening = id
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR").putExtra(RecognizerIntent.EXTRA_PROMPT, title)
        try { startActivityForResult(intent, VOICE) }
        catch (_: ActivityNotFoundException) { listening = null; reply(id, false, "Cette TV ne sait pas écouter ici. Écris plutôt ta recherche.") }
        catch (_: SecurityException) { listening = null; reply(id, false, "La TV refuse l'écoute. Écris plutôt ta recherche.") }
    }

    @Deprecated("Suffisant tant que targetSdk reste à 33")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != VOICE) return
        val id = listening ?: return
        listening = null
        reply(id, true, data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().take(300))
    }

    /** Typing on the TV's keyboard, or from the phone's. Empty if the person gives up. */
    private fun ask(id: String, title: String) {
        val field = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; imeOptions = EditorInfo.IME_ACTION_DONE; setSingleLine() }
        var text = ""
        val space = (24 * resources.displayMetrics.density).toInt()
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(FrameLayout(this).apply { setPadding(space, space / 2, space, 0); addView(field) })
            .setPositiveButton("Valider") { _, _ -> text = field.text.toString().trim() }.setNegativeButton("Annuler", null)
            .setOnDismissListener { reply(id, true, text) }.create()
        field.setOnEditorActionListener { _, _, _ -> text = field.text.toString().trim(); dialog.dismiss(); true }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        field.requestFocus()
    }

    /** Keeps the screen on during the music standby screen or slideshow, three hours at most: a forgotten TV must be able to turn off. */
    private fun stayAwake(on: Boolean) {
        if (on == awake) return
        awake = on
        main.removeCallbacks(rest)
        if (!on) return keepOn()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.postDelayed(rest, 3 * 3_600_000L)
    }

    private companion object {
        val CHANNEL = Any()
        const val VOICE = 7
        const val ROW = 8
        const val SOUND = 9
        const val GOOGLE_SEARCH = "com.google.android.katniss/com.google.android.apps.tvsearch.app.launch.trampoline.SearchActivityTrampoline"
    }
}
