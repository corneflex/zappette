package fr.zappette.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Garde la cause d'un arrêt brutal sur le téléphone, pour la montrer au démarrage suivant. Rien n'est envoyé. */
object CrashReport {
    private const val SEEN = "crash.seen"
    private const val MAX = 6000

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            save(context, error, thread)
            previous?.uncaughtException(thread, error)
        }
    }

    fun save(context: Context, error: Throwable, thread: Thread = Thread.currentThread()) =
        save(context, "Thread ${thread.name}\n" + error.stackTraceToString())

    fun save(context: Context, text: String) {
        try { file(context).writeText(text.take(MAX)) } catch (_: Throwable) {}
    }

    /** Renvoie le rapport une seule fois, ou null si tout s'est bien passé. */
    fun take(context: Context, version: String): String? {
        val own = file(context).takeIf { it.isFile }?.let { f -> f.readText().also { f.delete() } }
        val system = if (Build.VERSION.SDK_INT >= 30) try { fromSystem(context) } catch (_: Exception) { null } else null
        val text = listOfNotNull(own, system).joinToString("\n\n")
        if (text.isEmpty()) return null
        return "Zappette $version, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n${text.take(MAX)}"
    }

    /** Android retient aussi les arrêts des versions précédentes de l'appli, sans la pile d'appels Java. */
    @android.annotation.TargetApi(30)
    private fun fromSystem(context: Context): String? {
        val prefs = context.getSharedPreferences("diagnostic", Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0)
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val all = manager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
        all.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong(SEEN, it).apply() }
        val bad = all.filter { it.timestamp > seen && it.reason in REASONS }.take(3)
        return bad.joinToString("\n\n") { exit ->
            val date = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE).format(Date(exit.timestamp))
            "$date : ${REASONS[exit.reason]}. ${exit.description.orEmpty()}\n${trace(exit)}".trim()
        }.ifEmpty { null }
    }

    /** Les traces natives sont binaires : on n'en garde que le texte lisible. */
    @android.annotation.TargetApi(30)
    private fun trace(exit: ApplicationExitInfo): String = try {
        val bytes = exit.traceInputStream?.use { it.readBytes() } ?: return ""
        Regex("[\\x20-\\x7e]{8,}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }.take(60).joinToString("\n").take(2500)
    } catch (_: Exception) { "" }

    private fun file(context: Context) = File(context.filesDir, "crash.txt")

    private val REASONS = mapOf(
        4 to "erreur de l'application", // REASON_CRASH
        5 to "erreur du moteur d'affichage", // REASON_CRASH_NATIVE
        6 to "application bloquée", // REASON_ANR
    )
}
