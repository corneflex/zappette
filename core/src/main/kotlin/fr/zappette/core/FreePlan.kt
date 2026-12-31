package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Les chaînes proposées par Free, avec leur numéro, leur logo et de quoi les ouvrir dans OQEE.
 * La liste est publique et change au fil des mois : on la télécharge quand on en a besoin et on en garde une copie réduite.
 */
class FreePlan(private val store: Store, private val url: String = "https://api.oqee.net/api/v6/service_plan") {
    /** [id] ouvre la chaîne dans OQEE, [service] la reconnaît à l'écran (0 si Free ne la diffuse pas ainsi), [logo] est une adresse où %d vaut la taille. */
    data class Item(val number: Int, val name: String, val id: Int, val service: Int, val logo: String)

    @Volatile private var cached: List<Item> = emptyList()
    @Volatile private var readAt = 0L

    /** Sans réseau, la dernière liste connue sert encore. */
    @Synchronized
    fun list(): List<Item> {
        if (cached.isNotEmpty() && System.currentTimeMillis() - readAt < FRESH) return cached
        try {
            cached = parse(JSONObject(String(download(url, MAX_PLAN), Charsets.UTF_8)))
            readAt = System.currentTimeMillis()
            store.putBlob(COPY, cached.toJson { put("n", it.number).put("name", it.name).put("id", it.id).put("s", it.service).put("logo", it.logo) }.toString().toByteArray())
        } catch (e: Exception) {
            if (e !is IOException && e !is JSONException) throw e
            if (cached.isEmpty()) cached = saved()
            if (cached.isEmpty()) throw TvException("La liste des chaînes de Free est inaccessible pour le moment. Vérifie la connexion Internet.", e)
            readAt = System.currentTimeMillis() - FRESH + RETRY
        }
        return cached
    }

    private fun saved(): List<Item> = try {
        store.getBlob(COPY)?.let { JSONArray(String(it, Charsets.UTF_8)).map { o -> Item(o.getInt("n"), o.getString("name"), o.getInt("id"), o.getInt("s"), o.getString("logo")) } }.orEmpty()
    } catch (_: JSONException) {
        emptyList()
    }

    /** Une chaîne absente de la liste de la personne, par son numéro ou son nom. Null si rien ne correspond, ou sans réseau. */
    fun find(query: String): Channel? {
        val items = try { list() } catch (_: TvException) { return null }
        val wanted = normalize(query)
        val item = query.trim().toIntOrNull()?.let { n -> items.firstOrNull { it.number == n } }
            ?: items.firstOrNull { normalize(it.name) == wanted }
            ?: items.filter { wanted.length >= 3 && normalize(it.name).startsWith(wanted) }.distinctBy { it.id }.singleOrNull()
        return item?.let { Channel(it.number, it.name, link = it.id, service = it.service) }
    }

    /** Logo d'une chaîne de la liste, prêt à afficher. [height] en pixels. */
    fun logo(id: Int, height: Int): String {
        val template = list().firstOrNull { it.id == id }?.logo?.ifEmpty { null } ?: throw TvException("Cette chaîne n'a pas de logo.")
        val bytes = try {
            download(template.replace("w%d", "h$height"), MAX_LOGO)
        } catch (e: IOException) {
            throw TvException("Le logo est inaccessible pour le moment.", e)
        }
        return dataUrl(bytes)
    }

    private fun parse(root: JSONObject): List<Item> {
        val result = root.getJSONObject("result")
        val channels = result.getJSONObject("channels")
        return result.getJSONArray("channel_list").map { it }
            .filter { it.optString("type") in KINDS }
            .mapNotNull { entry ->
                val c = channels.optJSONObject(entry.getInt("channel_id").toString()) ?: return@mapNotNull null
                val name = c.optString("name").trim().ifEmpty { return@mapNotNull null }
                // icon_dark est le dessin prévu pour un fond sombre, comme celui de l'appli.
                val logo = c.optString("icon_dark").takeIf(LOGO::matches).orEmpty()
                Item(entry.getInt("number"), name, c.getInt("id"), c.optJSONObject("streams")?.optInt("rash") ?: 0, logo)
            }
            .sortedBy { it.number }
            .distinctBy { it.id } // beIN SPORTS 1 est sur la 36 et la 245 : le premier numéro suffit
    }

    private companion object {
        const val COPY = "free.plan"
        const val FRESH = 12 * 3_600_000L
        const val RETRY = 60_000L
        const val MAX_PLAN = 8 * 1024 * 1024
        const val MAX_LOGO = 1024 * 1024

        /** Le reste n'est pas une chaîne : applis de vidéo à la demande, mosaïques, essais. */
        val KINDS = setOf("channel", "regional_channel", "fast")
        val LOGO = Regex("https://img\\d*\\.oqee\\.net/pictures/\\d+/w%d")
    }
}

/** Télécharge au plus [max] octets, compressés pendant le transfert si le serveur sait le faire. */
internal fun download(address: String, max: Int): ByteArray {
    val connection = URL(address).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Accept-Encoding", "gzip")
        if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
        val raw = connection.inputStream
        (if (connection.contentEncoding == "gzip") GZIPInputStream(raw) else raw).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return out.toByteArray()
                out.write(buffer, 0, n)
                if (out.size() > max) throw IOException("Réponse trop longue")
            }
        }
    } finally {
        connection.disconnect()
    }
}
