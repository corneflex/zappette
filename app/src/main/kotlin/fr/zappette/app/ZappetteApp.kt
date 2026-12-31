package fr.zappette.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import fr.zappette.core.TvException
import android.os.Handler
import android.os.Looper
import fr.zappette.core.AppController

/** Porte le contrôleur : la connexion à la TV survit ainsi à l'écran, et le service MCP partage la même. */
class ZappetteApp : Application() {
    lateinit var controller: AppController
        private set

    /** Vrai tant que l'interface est à l'écran : Android n'autorise le lancement d'un service qu'à ce moment-là. */
    var visible = false

    private val main = Handler(Looper.getMainLooper())
    private val sync = Runnable { sync() }
    private var leaving = false
    private val leave = Runnable { stay(); RemoteService.running?.stopSelf() }

    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "1"
        controller = AppController(AndroidStore(this), version, alarm = { Shortcuts.setAlarm(this, it) }, device = Build.MODEL, notify = { Shortcuts.notify(this, it) }, onError = { CrashReport.save(this, it) }, shrink = ::shrink, listening = ::listening)
        controller.onChange = {
            // Les changements arrivent par rafales : un seul rafraîchissement suffit.
            main.removeCallbacks(sync)
            main.postDelayed(sync, 400)
        }
        controller.start()
    }

    /** Sans ce verrou, beaucoup de téléphones ignorent les annonces envoyées à tout le Wi-Fi. */
    private fun listening(search: () -> Unit) {
        val lock = (getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).createMulticastLock("zappette-maison")
        lock.acquire()
        try { search() } finally { lock.release() }
    }

    /** Image de la TV en JPEG de 1280 points de large au plus, assez pour lire ses textes. */
    private fun shrink(png: ByteArray): ByteArray {
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw TvException("L'image de la TV est illisible.")
        val width = minOf(1280, bitmap.width)
        val small = Bitmap.createScaledBitmap(bitmap, width, maxOf(1, bitmap.height * width / bitmap.width), true)
        return java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    /** Accorde l'écran verrouillé et le widget avec l'état de la TV. */
    private fun sync() {
        val service = RemoteService.running
        val on = controller.connected && controller.tvOn
        when {
            !controller.lockWanted -> leave.run()
            // Les lumières attendent quelques secondes que la TV soit vraiment éteinte : le service doit leur survivre.
            controller.connected && !controller.tvOn -> if (!controller.follows || service == null) leave.run() else if (!leaving) { leaving = true; main.postDelayed(leave, 25_000) }
            on && service == null -> if (visible) startForegroundService(Intent(this, RemoteService::class.java))
            on -> { stay(); service?.refresh() }
            // Le téléphone en veille perd souvent le Wi-Fi : on attend dix minutes avant de croire la TV partie.
            // Les essais de reconnexion passent aussi par ici : ils ne doivent pas repousser l'échéance.
            service != null -> if (!leaving) { leaving = true; main.postDelayed(leave, 600_000) }
        }
        if (!visible) { RemoteWidget.refresh(this); DayWidget.refresh(this) }
    }

    private fun stay() {
        leaving = false
        main.removeCallbacks(leave)
    }
}
