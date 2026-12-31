package fr.zappette.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import fr.zappette.core.TvException
import fr.zappette.core.TvKey
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/** Affiche l'interface (assets/index.html) et la relie au contrôleur et au téléphone. */
class MainActivity : Activity() {
    private val app get() = application as ZappetteApp
    private lateinit var web: WebView
    private lateinit var discovery: TvDiscovery
    private var speechCall: String? = null
    private var imageCall: String? = null
    private var cameraCall: String? = null
    private var packageCall: String? = null
    private val voice by lazy { Voice(this) { emit("voice", it) } }
    private var voiced = false

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) wanted = intent.getStringExtra(Shortcuts.PAGE).orEmpty()
        discovery = TvDiscovery(this) { emit("devices", it) }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.corps))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true // garde le choix du pavé tactile
            settings.textZoom = 100
            isVerticalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER
            // La page est locale et doit le rester : aucun lien ne peut amener un site distant devant le pont natif.
            setWebViewClient(object : WebViewClient() {
                @Deprecated("Remplacé dans les API récentes, mais appelé partout")
                override fun shouldOverrideUrlLoading(view: WebView, url: String) = true

                // Sans cette réponse, Android ferme toute l'appli quand le moteur d'affichage s'arrête.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    CrashReport.save(this@MainActivity, "Le moteur d'affichage s'est arrêté (${if (detail.didCrash()) "erreur" else "mémoire insuffisante"}).")
                    recreate()
                    return true
                }
            })
            addJavascriptInterface(Bridge(), "ZappetteNative")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(web)
    }

    /** Un paquet vient d'arriver : la page ouvre l'écran des mises à jour quand elle est prête. */
    private var opened = false
    private var wanted = ""

    /** Diaporama : la photo prend tout l'écran, tourne avec le téléphone et le garde allumé. */
    @Suppress("DEPRECATION")
    private fun immerse(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.decorView.systemUiVisibility = if (on) View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION else 0
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Shortcuts.PAGE)?.let { emit("openPage", JSONObject().put("page", it)) }
        if (intent.getBooleanExtra(PackageActivity.OPEN, false)) emit("package", JSONObject())
    }

    override fun onStart() {
        super.onStart()
        app.visible = true
        app.controller.listener = ::emit
        app.controller.resume()
        if (app.controller.mcpWanted) McpService.start(this)
    }

    override fun onStop() {
        app.visible = false
        app.controller.listener = null
        if (voiced) { voice.stop(); emit("voice", JSONObject().put("what", "left")) }
        discovery.stop()
        DayWidget.refresh(this, true)
        RemoteWidget.refresh(this) // les chaînes ou leurs logos ont pu changer
        super.onStop()
    }

    override fun onDestroy() {
        if (voiced) voice.close()
        web.destroy()
        super.onDestroy()
    }

    /** Les boutons de volume du téléphone règlent le son de la TV. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> TvKey.VOLUME_UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> TvKey.VOLUME_DOWN
            else -> null
        }
        if (key == null || !app.controller.connected) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) app.controller.press(key)
        return true
    }

    @Deprecated("Suffisant tant que targetSdk reste à 33")
    override fun onBackPressed() {
        web.evaluateJavascript("window.__back ? __back() : false") { handled -> if (handled != "true") finish() }
    }

    private fun emit(name: String, data: JSONObject) = script("__event(${JSONObject.quote(name)}, $data)")

    private fun reply(id: String, ok: Boolean, value: Any) {
        val json = if (value is String) JSONObject.quote(value) else value.toString()
        script("__reply(${JSONObject.quote(id)}, $ok, $json)")
    }

    private fun script(code: String) = runOnUiThread { if (!isDestroyed) web.evaluateJavascript(code, null) }

    private inner class Bridge {
        /** Appelé par app.js, sur un thread de la WebView. */
        @JavascriptInterface
        fun call(id: String, method: String, args: String) {
            val a = JSONObject(args)
            when (method) {
                "platform" -> runOnUiThread { platform(id, a) }
                "install" -> thread { install(id) }
                "packageSend" -> thread { sendPackage(id) }
                "mcp" -> thread { mcp(id, a.getBoolean("on")) }
                else -> app.controller.call(method, a) { ok, value -> reply(id, ok, value) }
            }
        }
    }

    /** Télécharge la mise à jour depuis le Mac, puis laisse Android demander confirmation. */
    private fun install(id: String) {
        try {
            val file = Updater.file(this)
            app.controller.fetchUpdate(file) { emit("updating", JSONObject().put("percent", it)) }
            reply(id, true, Updater.install(this, file, "Zappette va se fermer, puis une notification te permettra de la rouvrir."))
        } catch (e: TvException) {
            reply(id, false, e.message!!)
        } catch (e: Exception) {
            CrashReport.save(this, e)
            reply(id, false, "La mise à jour n'a pas pu s'installer.")
        }
    }

    /** Confie au Mac le paquet choisi ou reçu, s'il y en a un. Renvoie sa version, ou rien. */
    private fun sendPackage(id: String) {
        val file = PackageActivity.file(this)
        if (!file.isFile) return reply(id, true, "")
        try {
            val version = app.controller.sendPackage(file) { emit("sending", JSONObject().put("percent", it)) }
            file.delete()
            reply(id, true, version)
        } catch (e: TvException) {
            // Refusé ou déjà installé : le reproposer n'y changerait rien. Une coupure de Wi-Fi, si.
            if (e.cause == null) file.delete()
            reply(id, false, e.message!!)
        }
    }

    private fun mcp(id: String, on: Boolean) {
        try {
            if (on) {
                app.controller.startMcp()
                runOnUiThread {
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(NOTIFICATIONS), 2)
                    }
                    McpService.start(this)
                }
            } else {
                app.controller.stopMcp()
                McpService.stop(this)
            }
            reply(id, true, JSONObject.NULL)
        } catch (e: TvException) {
            reply(id, false, e.message!!)
        } catch (e: Exception) {
            CrashReport.save(this, e)
            reply(id, false, "Le serveur n'a pas pu changer d'état.")
        }
    }

    private fun platform(id: String, a: JSONObject) {
        when (a.getString("action")) {
            "haptic" -> Haptics.play(this, a.optString("kind"), a.optInt("force", 2))
            "discover" -> if (a.optBoolean("on")) discovery.start() else discovery.stop()
            "copy" -> (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Zappette", a.getString("text")))
            "video" -> startActivity(Intent(this, VideoActivity::class.java).putExtra(VideoActivity.ABOUT, a.getJSONObject("video").toString())
                .putExtra(VideoActivity.START, a.optInt("at")).putExtra(VideoActivity.NEXT, (a.optJSONArray("next") ?: org.json.JSONArray()).toString()))
            // Écran demandé par une notification ou un widget pendant que la page se chargeait.
            "opened" -> return reply(id, true, wanted.also { wanted = "" })
            "shareText" -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.getString("text")), "Partager le rapport"))
            "immerse" -> immerse(a.optBoolean("on"))
            "spotify" -> try {
                val uri = a.optString("uri").takeIf { Regex("spotify:[a-z]+(?::[A-Za-z0-9]+)*").matches(it) } ?: "spotify:"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.spotify.music").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                return reply(id, false, "Installe Spotify sur ce téléphone, ou allume un autre appareil Spotify.")
            }
            "trailer" -> startActivity(Intent(this, TrailerActivity::class.java).putExtra(TrailerActivity.VIDEO, a.getString("id")))
            "browse" -> try {
                // « url » vient d'un bouton touché dans une interface de l'IA : le web seulement, jamais une autre appli.
                val page = PAGES[a.optString("page")] ?: a.optString("url").takeIf { it.startsWith("https://") } ?: return reply(id, false, "Page inconnue.")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                return reply(id, false, "Aucun navigateur n'est installé sur ce téléphone.")
            }
            "speech" -> return listen(id)
            "share", "wallpaper" -> { thread { picture(id, a) }; return }
            "listen" -> {
                voiced = true
                if (checkSelfPermission(MICRO) == PackageManager.PERMISSION_GRANTED) voice.listen() else requestPermissions(arrayOf(MICRO), VOICE)
            }
            "say" -> { voiced = true; voice.say(a.getString("text")) }
            "hush" -> if (voiced) voice.hush()
            "voiceEnd" -> if (voiced) voice.stop()
            "notifications" -> {
                val granted = Build.VERSION.SDK_INT < 33 || checkSelfPermission(NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                if (!granted) requestPermissions(arrayOf(NOTIFICATIONS), 2)
                return reply(id, true, granted)
            }
            "image" -> return pickImage(id)
            "package" -> {
                if (!a.optBoolean("pick")) {
                    val asked = !opened && intent.getBooleanExtra(PackageActivity.OPEN, false)
                    opened = true
                    return reply(id, true, JSONObject().put("waiting", PackageActivity.file(this).isFile).put("open", asked))
                }
                packageCall?.let { reply(it, true, "") }
                return try {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")).addCategory(Intent.CATEGORY_OPENABLE), PACKAGE)
                    packageCall = id
                } catch (_: ActivityNotFoundException) { packageCall = null; reply(id, false, "Ce téléphone n'a pas d'appli pour choisir un fichier.") }
            }
            "camera" -> return takePhoto(id)
            "lastCrash" -> return reply(id, true, CrashReport.take(this, packageManager.getPackageInfo(packageName, 0).versionName ?: "") ?: "")
        }
        reply(id, true, JSONObject.NULL)
    }

    /** Télécharge une image de galerie, puis la partage ou en fait un fond d'écran. */
    private fun picture(id: String, a: JSONObject) {
        try {
            val bytes = app.controller.fetchImage(a.getString("url"))
            if (a.getString("action") == "share") {
                PhotoProvider.image(this).writeBytes(bytes)
                val uri = PhotoProvider.share(System.currentTimeMillis())
                val send = Intent(Intent.ACTION_SEND).setType(contentResolver.getType(uri) ?: "image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, a.optString("title"))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(a.optString("title"), uri)
                runOnUiThread { startActivity(Intent.createChooser(send, "Partager l'image")) }
                return reply(id, true, JSONObject.NULL)
            }
            val manager = WallpaperManager.getInstance(this)
            if (!manager.isWallpaperSupported || !manager.isSetWallpaperAllowed) return reply(id, false, "Ce téléphone n'accepte pas de changer le fond d'écran depuis une appli.")
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            val options = BitmapFactory.Options()
            options.inSampleSize = 1
            while (minOf(size.outWidth, size.outHeight) / (options.inSampleSize * 2) >= 1600) options.inSampleSize *= 2
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return reply(id, false, "Cette image n'a pas pu être lue.")
            // La partie centrale, au format de l'écran : sans cela, Android agrandit depuis le bord gauche.
            val screen = resources.displayMetrics
            val ratio = minOf(screen.widthPixels, screen.heightPixels).toFloat() / maxOf(screen.widthPixels, screen.heightPixels)
            val wide = minOf(bitmap.width, (bitmap.height * ratio).toInt()).coerceAtLeast(1)
            val high = minOf(bitmap.height, (wide / ratio).toInt()).coerceAtLeast(1)
            val part = Rect((bitmap.width - wide) / 2, (bitmap.height - high) / 2, (bitmap.width + wide) / 2, (bitmap.height + high) / 2)
            val where = when (a.optString("where")) { "home" -> WallpaperManager.FLAG_SYSTEM; "lock" -> WallpaperManager.FLAG_LOCK; else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK }
            manager.setBitmap(bitmap, part, true, where)
            reply(id, true, "C'est ton nouveau fond d'écran.")
        } catch (e: TvException) {
            reply(id, false, e.message!!)
        } catch (e: Exception) {
            CrashReport.save(this, e)
            reply(id, false, "Android n'a pas accepté cette image.")
        } catch (_: OutOfMemoryError) {
            reply(id, false, "Cette image est trop grande.")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != VOICE) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) voice.listen()
        else emit("voice", JSONObject().put("what", "error").put("text", "Autorise le micro pour parler à Zappette : Paramètres > Applications > Zappette > Autorisations."))
    }

    private fun listen(id: String) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Que veux-tu regarder ?")
        try {
            startActivityForResult(intent, SPEECH)
            speechCall = id
        } catch (_: ActivityNotFoundException) {
            reply(id, false, "Aucune dictée vocale n'est installée sur ce téléphone.")
        }
    }

    /** Ouvre le sélecteur d'images du téléphone. L'appli ne voit que l'image choisie, sans permission. */
    private fun pickImage(id: String) {
        imageCall?.let { reply(it, true, "") }
        try {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), IMAGE)
            imageCall = id
        } catch (_: ActivityNotFoundException) {
            imageCall = null
            reply(id, false, "Aucune galerie n'est installée sur ce téléphone.")
        }
    }

    /** Ouvre l'appareil photo du téléphone, qui rend une photo sans que l'appli ait accès à la caméra. */
    private fun takePhoto(id: String) {
        cameraCall?.let { reply(it, true, "") }
        PhotoProvider.file(this).delete()
        try {
            startActivityForResult(
                Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, PhotoProvider.URI)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION),
                CAMERA,
            )
            cameraCall = id
        } catch (_: ActivityNotFoundException) {
            cameraCall = null
            reply(id, false, "Aucun appareil photo n'est disponible sur ce téléphone.")
        }
    }

    /** Redresse et réduit la photo, puis l'efface du téléphone : elle ne sert qu'à la question. */
    private fun readPhoto(id: String) = thread {
        val file = PhotoProvider.file(this)
        try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, size)
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            while (maxOf(size.outWidth, size.outHeight) / (options.inSampleSize * 2) >= PHOTO_SIDE) options.inSampleSize *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return@thread reply(id, false, "La photo n'a pas pu être lue. Reprends-la.")
            val scale = minOf(1f, PHOTO_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
            val turn = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postScale(scale, scale); postRotate(turn) }, true)
            val jpeg = ByteArrayOutputStream().also { upright.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            reply(id, true, "data:image/jpeg;base64," + Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP))
        } catch (_: Exception) {
            reply(id, false, "La photo n'a pas pu être lue. Reprends-la.")
        } catch (_: OutOfMemoryError) {
            reply(id, false, "Cette photo est trop grande.")
        } finally {
            file.delete()
        }
    }

    /** Réduit l'image avant de la confier à la page : une photo entière peut épuiser la mémoire du moteur d'affichage. */
    private fun readImage(id: String, uri: Uri) = thread {
        try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, size) }
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            while (maxOf(size.outWidth, size.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2
            val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@thread reply(id, false, "Ce fichier n'est pas une image lisible.")
            val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            reply(id, true, "data:image/png;base64," + Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP))
        } catch (_: Exception) {
            reply(id, false, "Cette image n'a pas pu être lue.")
        } catch (_: OutOfMemoryError) {
            reply(id, false, "Cette image est trop grande.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == IMAGE) {
            val id = imageCall ?: return
            imageCall = null
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) readImage(id, uri) else reply(id, true, "")
        }
        if (requestCode == PACKAGE) {
            val id = packageCall ?: return
            packageCall = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) reply(id, true, "") else thread { if (PackageActivity.copy(this, uri)) reply(id, true, "ok") else reply(id, false, "Ce fichier n'a pas pu être lu.") }
        }
        if (requestCode == CAMERA) {
            val id = cameraCall ?: return
            cameraCall = null
            if (resultCode == RESULT_OK) readPhoto(id) else reply(id, true, "")
        }
        if (requestCode != SPEECH) return
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        speechCall?.let { reply(it, true, text) }
        speechCall = null
    }

    private companion object {
        /** Seules pages que l'interface peut ouvrir dans le navigateur. */
        val PAGES = mapOf("tuya" to "https://platform.tuya.com/cloud", "tmdb" to "https://www.themoviedb.org/settings/api", "tmdbHome" to "https://www.themoviedb.org/", "justwatch" to "https://www.justwatch.com/fr")
        const val SPEECH = 1
        const val VOICE = 5
        const val MICRO = "android.permission.RECORD_AUDIO"
        const val IMAGE = 3
        const val CAMERA = 4
        const val PACKAGE = 6

        /** Assez pour lire les titres d'une TV photographiée du canapé. */
        const val PHOTO_SIDE = 1568
        const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }
}
