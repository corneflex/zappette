package fr.zappette.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Logos officiels des chaînes, téléchargés à la demande depuis la collection tv-logos. Aucun n'est embarqué
 * dans l'application : ils appartiennent aux chaînes, et la collection suit leurs changements.
 */
class Logos(private val base: String = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/france/") {
    private var index: Map<String, String>? = null

    /** Renvoie le fichier PNG du logo, ou null si la collection ne connaît pas cette chaîne. */
    fun find(channel: String): ByteArray? {
        val wanted = normalize(channel)
        val files = files()
        val file = files[wanted]
            ?: files.keys.filter { wanted.length >= 4 && it.startsWith(wanted) }.minByOrNull { it.length }?.let(files::get)
            ?: return null
        val bytes = download(file)
        // Certains fichiers ne sont que le nom d'un autre (liens symboliques de git).
        return if (bytes.size < 200) download(file.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + bytes.toString(Charsets.UTF_8).trim()) else bytes
    }

    /** « bfm-tv-fr.png » se range sous « bfmtv », comme le nom de la chaîne une fois normalisé. */
    @Synchronized
    private fun files(): Map<String, String> = index ?: Regex("^\\[[^\\]]+]:\\s*(\\S+-fr\\.png)", RegexOption.MULTILINE)
        .findAll(download("0_all_logos_mosaic.md").toString(Charsets.UTF_8))
        .map { it.groupValues[1] }
        .associateBy { normalize(it.substringAfterLast('/').removeSuffix("-fr.png")) }
        .also { index = it }

    private fun download(file: String): ByteArray {
        val connection = URL(base + file).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } catch (e: IOException) {
            throw TvException("Les logos sont inaccessibles pour le moment. Vérifie la connexion Internet du téléphone.", e)
        } finally {
            connection.disconnect()
        }
    }
}
