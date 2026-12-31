package fr.zappette.tv

import android.app.Application
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import fr.zappette.app.AndroidStore
import fr.zappette.app.CrashReport

/** Porte le cœur : il survit à l'écran, qu'Android peut recréer. */
class TvApp : Application() {
    val version: String by lazy { packageManager.getPackageInfo(packageName, 0).versionName ?: "1" }
    lateinit var hub: TvHub
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        HomeRows.attach(this)
        val name = Settings.Global.getString(contentResolver, "device_name")?.takeIf(String::isNotBlank) ?: Build.MODEL ?: "TV"
        hub = TvHub(AndroidStore(this), version, name, setupPage = { assets.open("setup.html").use { it.readBytes().toString(Charsets.UTF_8) } }, listening = ::listening, onError = { CrashReport.save(this, it) }, onPlan = { ReminderReceiver.arm(this) })
    }

    /** Sans ce verrou, Android ignore souvent les annonces envoyées à tout le Wi-Fi. */
    private fun listening(search: () -> Unit) {
        val lock = (getSystemService(WIFI_SERVICE) as WifiManager).createMulticastLock("zappette-maison")
        lock.acquire()
        try { search() } finally { lock.release() }
    }
}
