package fr.zappette.app

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import fr.zappette.core.TvException
import java.io.File

/** Replaces the app with the version downloaded from the Mac. Android checks that it carries the same signature, and asks for confirmation. */
object Updater {
    fun file(context: Context) = File(context.cacheDir, "mise-a-jour.apk")

    /** Returns the sentence to show. Call off the main thread. */
    fun install(context: Context, file: File, after: String): String {
        val packages = context.packageManager
        val found = packages.getPackageArchiveInfo(file.path, 0)
        if (found == null || found.packageName != context.packageName) throw TvException("Ce fichier n'est pas une version de Zappette.")
        if (!packages.canRequestPackageInstalls()) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                throw TvException("Autorise d'abord Zappette à installer des applis, dans les réglages de l'appareil : Applications, Sécurité, Sources inconnues.")
            }
            return "Autorise Zappette à installer des applis, puis reviens choisir « Installer »."
        }
        val installer = packages.packageInstaller
        installer.mySessions.forEach { try { installer.abandonSession(it.sessionId) } catch (_: SecurityException) {} } // interrupted attempts
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // An app that has already updated itself may do so again without asking. Android decides.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("zappette.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Android completes this Intent with the result: it must stay mutable, and therefore targets a precise class.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            session.commit(result.intentSender)
        }
        return "Confirme l'installation. $after"
    }
}

class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // replaced, or refused by the person
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> say(context, "Android refuse cette version : installe l'APK à la main.")
            else -> say(context, "La mise à jour a échoué. ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
        }
    }

    private fun say(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
