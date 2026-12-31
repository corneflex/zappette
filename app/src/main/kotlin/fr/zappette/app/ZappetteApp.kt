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

/** Holds the controller: the connection to the TV thus outlives the screen, and the MCP service shares it. */
class ZappetteApp : Application() {
    lateinit var controller: AppController
        private set

    /** True while the interface is on screen: Android only allows starting a service then. */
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
            // Changes arrive in bursts: a single refresh is enough.
            main.removeCallbacks(sync)
            main.postDelayed(sync, 400)
        }
        controller.start()
    }

    /** Without this lock, many phones ignore announcements sent to the whole Wi-Fi. */
    private fun listening(search: () -> Unit) {
        val lock = (getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).createMulticastLock("zappette-maison")
        lock.acquire()
        try { search() } finally { lock.release() }
    }

    /** TV image as a JPEG at most 1280 pixels wide, enough to read its text. */
    private fun shrink(png: ByteArray): ByteArray {
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw TvException("L'image de la TV est illisible.")
        val width = minOf(1280, bitmap.width)
        val small = Bitmap.createScaledBitmap(bitmap, width, maxOf(1, bitmap.height * width / bitmap.width), true)
        return java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    /** Brings the lock screen and widget in line with the TV's state. */
    private fun sync() {
        val service = RemoteService.running
        val on = controller.connected && controller.tvOn
        when {
            !controller.lockWanted -> leave.run()
            // The lights wait a few seconds for the TV to be really off: the service must outlive them.
            controller.connected && !controller.tvOn -> if (!controller.follows || service == null) leave.run() else if (!leaving) { leaving = true; main.postDelayed(leave, 25_000) }
            on && service == null -> if (visible) startForegroundService(Intent(this, RemoteService::class.java))
            on -> { stay(); service?.refresh() }
            // A sleeping phone often loses the Wi-Fi: we wait ten minutes before believing the TV is gone.
            // Reconnection attempts also come through here: they must not push back the deadline.
            service != null -> if (!leaving) { leaving = true; main.postDelayed(leave, 600_000) }
        }
        if (!visible) { RemoteWidget.refresh(this); DayWidget.refresh(this) }
    }

    private fun stay() {
        leaving = false
        main.removeCallbacks(leave)
    }
}
