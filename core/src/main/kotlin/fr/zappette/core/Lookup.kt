package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Recherches publiques, sans compte ni clé : vidéos YouTube et radios du monde entier. */
class Lookup(private val fetch: (String) -> String = ::page) {
    class Video(val id: String, val title: String, val channel: String, val length: String)

    fun videos(query: String): List<Video> {
        val html = try {
            fetch("https://www.youtube.com/results?hl=fr&search_query=" + URLEncoder.encode(query, "UTF-8"))
        } catch (e: IOException) {
            throw TvException("YouTube ne répond pas pour le moment.", e)
        }
        val start = Regex("ytInitialData\\s*=\\s*(?=\\{)").find(html)?.range?.last ?: throw TvException("YouTube a changé sa page de recherche. Utilise tv_search avec youtube.")
        val found = ArrayList<Video>()
        try { collect(JSONTokener(html.substring(start + 1)).nextValue(), found) } catch (e: JSONException) { throw TvException("La réponse de YouTube est illisible.", e) }
        return found.distinctBy { it.id }.take(10)
    }

    private fun collect(value: Any?, found: MutableList<Video>) {
        when (value) {
            is JSONObject -> {
                val v = value.optJSONObject("videoRenderer")
                if (v != null && Regex("[\\w-]{11}").matches(v.optString("videoId"))) {
                    found += Video(v.getString("videoId"), words(v.optJSONObject("title")), words(v.optJSONObject("ownerText")), words(v.optJSONObject("lengthText")).ifEmpty { "en direct" })
                } else for (key in value.keys()) collect(value.opt(key), found)
            }
            is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), found)
        }
    }

    private fun words(o: JSONObject?): String = o?.optString("simpleText")?.ifEmpty { null }
        ?: o?.optJSONArray("runs")?.let { runs -> (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") } }.orEmpty()

    /** Radio absente de la liste de la personne, cherchée dans l'annuaire libre Radio Browser : la plus appréciée d'abord. */
    fun station(name: String): Station? {
        val answer = try {
            JSONArray(fetch("https://de1.api.radio-browser.info/json/stations/search?name=${URLEncoder.encode(name, "UTF-8")}&hidebroken=true&order=votes&reverse=true&limit=30"))
        } catch (_: IOException) { return null } catch (_: JSONException) { return null }
        val all = (0 until answer.length()).map { answer.getJSONObject(it) }.filter { it.optString("url_resolved").startsWith("http") && it.optString("codec").uppercase() in CODECS }
        val exact = all.filter { normalize(it.optString("name")) == normalize(name) }
        // Un nom approchant ne vaut que s'il est français : ailleurs, trop de radios se ressemblent.
        val best = exact.firstOrNull { it.optString("countrycode") == "FR" } ?: exact.firstOrNull() ?: all.firstOrNull { it.optString("countrycode") == "FR" }
        return best?.let { Station(it.optString("name").trim(), it.getString("url_resolved")) }
    }

    /** Radios de l'annuaire, par nom ou par genre. Celles de France d'abord, puis les plus appréciées. */
    fun stations(query: String, tag: String): List<JSONObject> {
        val wanted = if (tag.isNotEmpty()) "tag=${URLEncoder.encode(tag, "UTF-8")}&countrycode=FR" else "name=${URLEncoder.encode(query, "UTF-8")}"
        val answer = try {
            JSONArray(fetch("https://de1.api.radio-browser.info/json/stations/search?$wanted&hidebroken=true&order=votes&reverse=true&limit=80"))
        } catch (e: IOException) { throw TvException("L'annuaire des radios ne répond pas pour le moment.", e) } catch (e: JSONException) { throw TvException("La réponse de l'annuaire des radios est illisible.", e) }
        val seen = HashSet<String>()
        return (0 until answer.length()).map { answer.getJSONObject(it) }
            .filter { Regex("https?://\\S+").matches(it.optString("url_resolved")) && it.optString("codec").uppercase() in CODECS && it.optString("name").isNotBlank() }
            .sortedBy { if (it.optString("countrycode") == "FR") 0 else 1 }
            .filter { seen.add(normalize(it.getString("name"))) }.take(30)
            .map { JSONObject().put("name", it.getString("name").trim().take(60)).put("url", it.getString("url_resolved")).put("country", it.optString("country").take(40))
                .put("tags", it.optString("tags").split(',').map(String::trim).filter(String::isNotEmpty).take(3).joinToString()).put("logo", it.optString("favicon").takeIf { l -> l.startsWith("https://") }.orEmpty()) }
    }

    companion object {
        /** Titre annoncé dans le flux lui-même, vide si la radio n'en donne pas. Ne lit que le début du flux. */
        fun titleOf(address: String): String {
            val connection = try { URL(address).openConnection() as HttpURLConnection } catch (_: Exception) { return "" }
            return try {
                connection.connectTimeout = 6_000
                connection.readTimeout = 6_000
                connection.setRequestProperty("Icy-MetaData", "1")
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 Zappette")
                val gap = connection.getHeaderField("icy-metaint")?.toIntOrNull()?.takeIf { it in 1..200_000 } ?: return ""
                val input = java.io.DataInputStream(connection.inputStream)
                // Un premier bloc est parfois vide : on en lit deux au plus.
                for (turn in 1..2) {
                    input.readFully(ByteArray(gap))
                    val block = ByteArray(input.readUnsignedByte() * 16).also(input::readFully)
                    val text = try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(block)).toString() } catch (_: java.nio.charset.CharacterCodingException) { String(block, Charsets.ISO_8859_1) }
                    val title = Regex("StreamTitle='(.*?)';", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)?.trim().orEmpty()
                    if (title.length > 2) return title.take(120)
                }
                ""
            } catch (_: IOException) { "" } catch (_: SecurityException) { "" } finally { connection.disconnect() }
        }

        /** Image d'un hôte déjà vérifié par l'appelant. */
        fun bytes(address: String, max: Int): ByteArray {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "Zappette/2.5")
                if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
                val out = java.io.ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16_384)
                    while (true) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n); if (out.size() > max) throw IOException("Trop lourde") }
                }
                return out.toByteArray()
            } finally { connection.disconnect() }
        }

        private val CODECS = setOf("MP3", "AAC", "AAC+")

        internal fun page(address: String): String {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 Zappette")
                connection.setRequestProperty("Accept-Language", "fr")
                if ("youtube.com" in address) connection.setRequestProperty("Cookie", "SOCS=CAI") // refuse les cookies facultatifs, sans passer par la page de consentement
                if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
                return connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
        }
    }
}
