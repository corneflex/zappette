package fr.zappette.tv

import fr.zappette.core.TvException
import fr.zappette.core.http
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Collections

/**
 * Paroles minutées, demandées à LRCLIB : une base libre, sans compte ni clé. Elle reçoit le titre, l'artiste, l'album et la durée, rien d'autre.
 * Elles ne servent qu'à l'affichage du moment : rien n'est écrit sur la TV.
 */
class Lyrics(private val api: String) {
    private val kept: MutableMap<String, JSONObject> = Collections.synchronizedMap(object : LinkedHashMap<String, JSONObject>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 30
    })

    /** {state: yes | no | instrumental, lines: [{at, text}]}. */
    fun find(title: String, artists: String, album: String, seconds: Int): JSONObject {
        val name = clean(title); val artist = artists.substringBefore(", ").trim()
        if (name.isEmpty() || artist.isEmpty() || seconds < 20) return none("no")
        val key = "$name|$artist|$seconds"
        kept[key]?.let { return it }
        val exact = ask("/get?track_name=${enc(name)}&artist_name=${enc(artist)}&duration=$seconds")?.let(::one)?.takeIf { fits(it, seconds) }
        // La fiche exacte n'a parfois que le texte : une autre, de la même durée, est peut-être minutée.
        val found = exact?.takeIf { synced(it) || it.optBoolean("instrumental") } ?: ask("/search?track_name=${enc(name)}&artist_name=${enc(artist)}")?.let(::many).orEmpty()
            .filter { synced(it) && fits(it, seconds) && same(it.optString("artistName"), artist) }.minByOrNull { Math.abs(it.optDouble("duration", 0.0) - seconds) }
        val out = when {
            found == null -> none("no")
            synced(found) -> read(found.optString("syncedLyrics")).let { if (it.length() < 2) none("no") else JSONObject().put("state", "yes").put("lines", it) }
            else -> none("instrumental")
        }
        kept[key] = out
        return out
    }

    private fun none(state: String) = JSONObject().put("state", state).put("lines", JSONArray())
    private fun synced(o: JSONObject) = !o.isNull("syncedLyrics") && o.optString("syncedLyrics").isNotBlank()
    /** Une autre version du morceau serait décalée d'un bout à l'autre : mieux vaut ne rien montrer. */
    private fun fits(o: JSONObject, seconds: Int) = Math.abs(o.optDouble("duration", 0.0) - seconds) <= 2.5
    private fun same(a: String, b: String) = plain(a).let { x -> plain(b).let { y -> x.isNotEmpty() && (x.contains(y) || y.contains(x)) } }

    private fun ask(path: String): String? {
        val r = try { http(api + path, max = 2 * 1024 * 1024) } catch (e: IOException) { throw TvException("Les paroles sont inaccessibles pour le moment.", e) }
        if (r.status == 404) return null
        if (r.status != 200) throw TvException("Les paroles ne répondent pas (HTTP ${r.status}).")
        return r.text
    }
    private fun one(text: String) = try { JSONObject(text) } catch (_: JSONException) { null }
    private fun many(text: String) = try { JSONArray(text).let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) } } catch (_: JSONException) { emptyList() }
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    internal companion object {
        private val STAMP = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        private val EXTRA = Regex("\\s*[(\\[](?:feat|ft|with|avec)\\b[^)\\]]*[)\\]]|\\s+-\\s+(?:[^-]*\\b)?(?:remaster(?:ed|isé)?|version originale|single version|mono|stereo|radio edit)\\b.*$", RegexOption.IGNORE_CASE)

        /** Ce que Spotify ajoute au titre : « - Remastered 2011 », « (feat. …) ». */
        fun clean(title: String) = title.replace(EXTRA, "").trim().ifEmpty { title.trim() }
        fun plain(t: String) = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("[^a-z0-9\\u0400-\\uffff]"), "")

        /** Lit le format LRC. Une ligne répétée porte plusieurs temps. */
        fun read(text: String): JSONArray = text.lineSequence().flatMap { line ->
            val stamps = STAMP.findAll(line).toList()
            val words = line.replace(STAMP, "").replace(Regex("<\\d+:\\d+[.:]?\\d*>"), "").trim().take(200)
            stamps.map { m -> val (min, s, part) = m.destructured; (min.toLong() * 60 + s.toLong()) * 1000 + (if (part.isEmpty()) 0 else part.padEnd(3, '0').toLong()) to words }.asSequence()
        }.sortedBy { it.first }.take(400).toList().let { l -> JSONArray(l.map { (at, words) -> JSONObject().put("at", at).put("text", words) }) }
    }
}
