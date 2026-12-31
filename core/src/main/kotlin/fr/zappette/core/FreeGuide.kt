package fr.zappette.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Programmes des chaînes de Free, pour celles que le guide de la TNT ne connaît pas.
 * Le service les donne par chaîne et par tranche de six heures ; elles restent en mémoire le temps que l'appli tourne.
 */
class FreeGuide(private val url: String = "https://api.oqee.net/api/v1/epg/by_channel/", private val now: () -> Long = System::currentTimeMillis) {
    private class Slice(val at: Long, val shows: List<Show>)

    private val slices = ConcurrentHashMap<String, Slice>()
    private val pool = Executors.newFixedThreadPool(6) { r -> Thread(r, "guide").apply { isDaemon = true } }

    /** Émissions de la tranche où tombe [time] et de la suivante. Liste vide sans réseau : le guide n'est jamais indispensable. */
    fun shows(channel: Int, time: Long): List<Show> =
        listOf(time, time + SLICE).flatMap { slice(channel, it / SLICE) }.distinctBy { it.start }.sortedBy { it.start }

    /** Charge d'avance plusieurs chaînes à la fois : une par une, l'écran attendrait trop. */
    fun prepare(channels: List<Int>, times: List<Long>) {
        val wanted = channels.flatMap { c -> times.flatMap { listOf(it / SLICE, it / SLICE + 1) }.distinct().map { c to it } }
        pool.invokeAll(wanted.map { (c, n) -> Callable { slice(c, n) } })
    }

    private fun slice(channel: Int, number: Long): List<Show> {
        val key = "$channel/$number"
        slices[key]?.let { if (now() - it.at < FRESH) return it.shows }
        val shows = try {
            parse(JSONObject(String(download("$url$channel/${number * SLICE / 1000}", 2 * 1024 * 1024), Charsets.UTF_8)))
        } catch (e: Exception) {
            if (e !is IOException && e !is JSONException) throw e
            // On garde ce qu'on avait, et on réessaiera dans cinq minutes.
            val old = slices[key]?.shows.orEmpty()
            slices[key] = Slice(now() - FRESH + RETRY, old)
            return old
        }
        if (slices.size > MAX) slices.clear()
        slices[key] = Slice(now(), shows)
        return shows
    }

    internal companion object {
        private const val SLICE = 6 * 3_600_000L
        private const val FRESH = 6 * 3_600_000L
        private const val RETRY = 300_000L
        private const val MAX = 600
        private val PICTURE = Regex("https://img\\d*\\.oqee\\.net/pictures/[\\w/]+/h%d")

        fun parse(root: JSONObject): List<Show> = root.getJSONObject("result").getJSONArray("entries").map { it }.mapNotNull { entry ->
            val live = entry.optJSONObject("live") ?: return@mapNotNull null
            val pictures = entry.optJSONObject("pictures")
            val picture = listOf("main", "preview").map { pictures?.optString(it).orEmpty() }.firstOrNull(PICTURE::matches).orEmpty()
            Show(
                live.getLong("start") * 1000, live.getLong("end") * 1000, live.optString("title").trim(), Guide.genre(live.optString("category")),
                Guide.shorten(live.optString("description").trim()), image = picture, adult = live.optInt("parental_rating") >= 18,
                credits = listOf(live.optString("sub_title").trim(), live.optInt("year").let { if (it > 1900) "$it" else "" }).filter(String::isNotEmpty).joinToString(". "),
            )
        }.filter { it.title.isNotEmpty() && it.end > it.start }
    }
}
