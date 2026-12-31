package fr.zappette.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Official channel logos, downloaded on demand from the tv-logos collection. None is bundled
 * in the app: they belong to the channels, and the collection follows their changes.
 */
class Logos(private val base: String = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/france/") {
    private var index: Map<String, String>? = null

    /** Returns the logo's PNG file, or null if the collection does not know this channel. */
    fun find(channel: String): ByteArray? {
        val wanted = normalize(channel)
        val files = files()
        val file = files[wanted]
            ?: files.keys.filter { wanted.length >= 4 && it.startsWith(wanted) }.minByOrNull { it.length }?.let(files::get)
            ?: return null
        val bytes = download(file)
        // Some files are only the name of another (git symbolic links).
        return if (bytes.size < 200) download(file.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + bytes.toString(Charsets.UTF_8).trim()) else bytes
    }

    /** "bfm-tv-fr.png" is filed under "bfmtv", like the channel's name once normalised. */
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
