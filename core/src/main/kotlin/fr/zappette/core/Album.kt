package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI

/**
 * Album Google Photos ouvert par son lien de partage. Google ne laisse plus une appli parcourir la photothèque ; la page
 * publique d'un album partagé contient, elle, ses photos. Elle n'en donne qu'environ 300 d'un coup.
 */
class Album(private val hosts: Set<String> = HOSTS) {

    fun fetch(link: String): JSONObject {
        var address = link.trim()
        for (hop in 1..6) {
            check(address)
            // Ce témoin refuse les cookies facultatifs, sans passer par la page de consentement.
            val r = try { http(address, headers = mapOf("Cookie" to "SOCS=CAI"), max = 12 * 1024 * 1024, follow = false) } catch (e: IOException) { throw TvException("Google Photos est inaccessible pour le moment.", e) }
            if (r.status in 300..399 && r.location.isNotEmpty()) { address = URI(address).resolve(r.location).toString(); continue }
            if (r.status == 404) throw TvException("Cet album n'est plus partagé. Crée un nouveau lien dans Google Photos.")
            if (r.status != 200) throw TvException("Google Photos ne répond pas (HTTP ${r.status}).")
            return parse(r.text)
        }
        throw TvException("Ce lien ne mène pas à un album.")
    }

    fun check(address: String) {
        val u = try { URI(address) } catch (_: Exception) { null }
        if (u?.host !in hosts || u?.scheme != "https" && u?.host != "127.0.0.1") throw TvException("Il faut le lien de partage d'un album Google Photos (photos.app.goo.gl/…).")
    }

    companion object {
        val HOSTS = setOf("photos.app.goo.gl", "photos.google.com", "goo.gl")

        /** Chaque photo de la page : identifiant, puis adresse, largeur et hauteur, puis date de prise de vue. */
        private val PHOTO = Regex("\\[\"AF1Qip[\\w-]+\"\\s*,\\s*\\[\"(https://lh\\d\\.googleusercontent\\.com/[\\w/-]+)\"\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)[^\\]]*?(?:\\]|\\[)")
        private val DATE = Regex("\\]\\s*,\\s*(-?\\d{9,14})\\s*,\\s*\"")
        private val TITLE = Regex("<meta property=\"og:title\" content=\"([^\"]*)\"")

        fun parse(page: String): JSONObject {
            val photos = JSONArray()
            val seen = HashSet<String>()
            for (m in PHOTO.findAll(page)) {
                val (url, w, h) = m.destructured
                if (!seen.add(url)) continue
                val date = DATE.find(page.substring(m.range.last, minOf(page.length, m.range.last + 600)))?.groupValues?.get(1)?.toLongOrNull() ?: 0
                photos.put(JSONObject().put("url", url).put("w", w.toInt()).put("h", h.toInt()).put("at", date))
            }
            if (photos.length() == 0) throw TvException("Aucune photo trouvée. Vérifie que l'album est partagé par lien et qu'il n'est pas vide.")
            val title = TITLE.find(page)?.groupValues?.get(1).orEmpty().replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&").substringBefore(" · ").trim()
            return JSONObject().put("title", title.ifEmpty { "Album" }).put("photos", photos)
        }
    }
}
