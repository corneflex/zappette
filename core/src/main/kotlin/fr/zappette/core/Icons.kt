package fr.zappette.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Logos des applis et des radios, téléchargés à la demande : aucun n'est embarqué, ils appartiennent à leurs marques. */
class Icons(
    private val apps: String = "https://raw.githubusercontent.com/homarr-labs/dashboard-icons/main/png/",
    private val commons: String = "https://commons.wikimedia.org/wiki/Special:FilePath/",
    private val wikipedia: String = "https://fr.wikipedia.org/wiki/Special:FilePath/",
) {
    class Known(val pkg: String, val name: String, val icon: String)

    /** Image prête à afficher, ou null si on ne connaît pas de logo. */
    fun app(pkg: String, name: String): String? {
        val icon = (KNOWN.firstOrNull { it.pkg == pkg } ?: KNOWN.firstOrNull { normalize(it.name) == normalize(name) })?.icon.orEmpty()
        return when {
            icon.isEmpty() -> null
            icon.startsWith("wiki:") -> wiki(icon)
            else -> download("$apps$icon.png")?.let(::dataUrl)
        }
    }

    fun station(name: String): String? = STATIONS[normalize(name)]?.let(::wiki)

    /** « wiki:Fichier » est sur Wikimedia Commons, « wiki:fr:Fichier » sur Wikipédia en français. */
    private fun wiki(icon: String): String? {
        val file = icon.removePrefix("wiki:")
        val base = if (file.startsWith("fr:")) wikipedia else commons
        return download(base + URLEncoder.encode(file.removePrefix("fr:").replace(' ', '_'), "UTF-8") + "?width=330")?.let(::dataUrl)
    }

    private fun download(address: String): ByteArray? {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            // Wikimedia refuse les clients qui ne se nomment pas.
            connection.setRequestProperty("User-Agent", "Zappette/1.15")
            if (connection.responseCode == 404) return null // logo renommé : mieux vaut s'en passer que bloquer les autres
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } catch (e: IOException) {
            throw TvException("Les logos sont inaccessibles pour le moment. Vérifie la connexion Internet.", e)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** Applis courantes des Android TV. Le nom sert aussi à présenter celles que la TV ne donne que par leur identifiant. */
        val KNOWN = listOf(
            Known("com.netflix.ninja", "Netflix", "netflix"), Known("com.disney.disneyplus", "Disney+", "disney-plus"),
            Known("com.google.android.youtube.tv", "YouTube", "youtube"), Known("com.google.android.youtube.tvmusic", "YouTube Music", "youtube-music"),
            Known("com.amazon.amazonvideo.livingroom", "Prime Video", "prime-video"), Known("com.spotify.tv.android", "Spotify", "spotify"),
            Known("com.apple.atve.androidtv.appletv", "Apple TV", "apple-tv-plus"), Known("com.crunchyroll.crunchyroid", "Crunchyroll", "crunchyroll"),
            Known("fr.francetv.pluzz", "france.tv", "wiki:France.tv - logo 2022.svg"), Known("fr.tf1.mytf1", "TF1+", "wiki:Logo TF1+.svg"), Known("fr.m6.m6replay", "M6+", "wiki:M6+ (2024).svg"),
            Known("tv.arte.plus7", "Arte", "wiki:Arte Logo 2026.svg"), Known("net.oqee.androidtv.store", "OQEE by Free", "wiki:Logo Oqee.png"),
            Known("tunein.player", "TuneIn", "wiki:TuneIn Logo 2018.svg"), Known("com.ted.android.tv", "TED", "wiki:TED three letter logo.svg"), Known("com.android.vending", "Play Store", "google-play"),
            Known("com.google.android.play.games", "Play Jeux", "google-play-games"), Known("com.google.android.videos", "Google TV", "google-tv"),
            Known(Handover.PACKAGE, "Zappette", ""), Known("com.tcl.browser", "Navigateur", ""), Known("com.tcl.tv", "Télévision TNT", ""),
        )

        private val STATIONS = mapOf(
            "France Inter" to "France Inter logo 2021.svg", "franceinfo" to "Franceinfo.svg", "France Culture" to "France Culture logo 2021.svg",
            "France Musique" to "France Musique logo 2021.svg", "FIP" to "FIP logo 2021.svg", "RTL" to "RTL Frankreich.svg", "Europe 1" to "Europe1 FLAT.png",
            "Nostalgie" to "fr:Nostalgie logo 2015.png", "Skyrock" to "Skyrock 2011 logo.png", "Fun Radio" to "Logo Fun Radio (2021).svg",
            "NRJ" to "fr:Nrj2014.png", "RTL2" to "fr:RTL2.png",
        ).map { (name, file) -> normalize(name) to "wiki:$file" }.toMap()

        fun nameOf(pkg: String): String = KNOWN.firstOrNull { it.pkg == pkg }?.name
            ?: pkg.split('.').filter { it !in GENERIC }.ifEmpty { listOf(pkg) }.last().replaceFirstChar(Char::uppercaseChar)

        private val GENERIC = setOf("com", "net", "org", "fr", "tv", "android", "androidtv", "app", "apps", "player", "google", "leanback", "livingroom", "store")
    }
}

/** Image téléchargée, sous une forme que l'interface affiche directement. */
fun dataUrl(bytes: ByteArray): String {
    val jpeg = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
    return "data:image/${if (jpeg) "jpeg" else "png"};base64," + encode64(bytes)
}
