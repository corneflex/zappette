package fr.zappette.tv

import fr.zappette.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Séries suivies : ce qui sort sur les plateformes, et ce qui passe à la télévision. */
class Series(private val store: Store, private val now: () -> Long) {
    /** Passage à la télévision : la chaîne et l'heure. */
    class Airing(val channel: String, val start: Long)

    private fun saved(): List<JSONObject> = store.get(KEY)?.let { JSONArray(it).map { s -> s } }.orEmpty()
    private fun save(list: List<JSONObject>) = store.put(KEY, if (list.isEmpty()) null else JSONArray(list).toString())

    val any: Boolean get() = store.get(KEY) != null
    fun has(id: Int) = saved().any { it.getInt("id") == id }

    /** Vrai si la série est maintenant suivie. */
    @Synchronized
    fun toggle(a: JSONObject): Boolean {
        val id = a.getInt("id")
        val list = saved()
        val rest = list.filter { it.getInt("id") != id }
        val added = rest.size == list.size
        if (added && rest.size >= 60) throw TvException("Soixante séries au plus. Retires-en une d'abord.")
        save(if (added) listOf(JSONObject().put("kind", "tv").put("id", id).put("title", a.getString("title").take(200)).put("poster", a.optString("poster")).put("cover", a.optString("cover")).put("since", now())) + rest else rest)
        return added
    }

    /** Affiches des séries suivies, celle dont l'épisode est le plus proche d'abord. */
    fun json(): JSONArray = JSONArray(saved().map { s -> JSONObject(s.toString()).apply { remove("airs"); put("note", note(s)); put("soon", soon(s)) } }.sortedBy { s ->
        s.optJSONObject("next")?.let { day(it.getString("date")) }?.takeIf { it >= today() } ?: Long.MAX_VALUE
    })

    /** Quelques mots sur l'affiche, seulement s'il se passe quelque chose cette semaine. */
    private fun soon(s: JSONObject): String {
        val next = s.optJSONObject("next")?.let { day(it.getString("date")) }?.takeIf { it >= today() && it < today() + 7 * 24 * HOUR }
        val last = s.optJSONObject("last")?.let { day(it.getString("date")) }?.takeIf { it > today() - 7 * 24 * HOUR }
        return when { next != null -> "Épisode " + whenDay(next); last != null -> "Nouvel épisode"; else -> "" }
    }

    private fun note(s: JSONObject): String {
        val next = s.optJSONObject("next")?.takeIf { (day(it.getString("date")) ?: 0) >= today() }
        val last = s.optJSONObject("last")
        return when {
            next != null -> "Prochain épisode ${whenDay(day(next.getString("date"))!!)} : ${tag(next)}."
            last != null -> "Dernier épisode paru : ${tag(last)}" + (if (s.optBoolean("ended")) ". La série est terminée." else ".")
            !s.has("at") -> "Zappette cherche les prochains épisodes."
            else -> "Aucun épisode annoncé."
        }
    }

    private fun tag(e: JSONObject) = "saison ${e.getInt("season")}, épisode ${e.getInt("number")}"

    /** Relit tout au plus toutes les six heures. [episodes] et [airings] peuvent échouer : la dernière réponse reste. */
    fun refresh(force: Boolean = false, episodes: (Int) -> JSONObject, airings: (Set<String>) -> Map<String, List<Airing>>) {
        val list = saved()
        val stale = list.filter { force || now() - it.optLong("at") >= 6 * HOUR }
        if (stale.isEmpty()) return
        val fresh = stale.map { s -> s.getInt("id") to try { episodes(s.getInt("id")) } catch (_: TvException) { null } }.toMap()
        val shown = try { airings(list.map { normalize(it.getString("title")) }.toSet()) } catch (_: TvException) { null }
        synchronized(this) {
            // La liste a pu changer pendant la lecture : seules les séries toujours suivies sont complétées.
            save(saved().map { s ->
                val o = JSONObject(s.toString())
                fresh[s.getInt("id")]?.let { e -> for (k in listOf("last", "next", "service", "ended")) o.put(k, e.opt(k) ?: JSONObject.NULL) }
                if (shown != null) o.put("airs", JSONArray(shown[normalize(s.getString("title"))].orEmpty().map { JSONObject().put("channel", it.channel).put("start", it.start) }))
                if (fresh[s.getInt("id")] != null) o.put("at", now())
                o
            })
        }
    }

    /** À annoncer : la veille au soir n'intéresse personne, donc le jour même dès 18 h, et cinq minutes avant un passage à la télé. */
    fun notes(): List<Reminders.Note> = saved().flatMap { s ->
        val title = s.getString("title")
        val out = listOfNotNull(s.optJSONObject("last"), s.optJSONObject("next")).mapNotNull { e ->
            val date = day(e.getString("date")) ?: return@mapNotNull null
            val at = date + 18 * HOUR
            val service = s.optString("service").let { if (it.isEmpty()) "" else ", sur $it" }
            Reminders.Note("serie:${s.getInt("id")}:${e.getInt("season")}:${e.getInt("number")}", title, "", at, at, date + 48 * HOUR, "Nouvel épisode$service : ${tag(e)}")
        }.filter { it.at > s.optLong("since", 0) }
        val airs = s.optJSONArray("airs")?.map { it }.orEmpty().map { a -> val start = a.getLong("start"); Reminders.Note("${a.getString("channel")}:$start", title, " sur " + a.getString("channel"), start, start - 5 * 60_000L, start + 5 * 60_000L) }
        out + airs
    }

    private fun day(text: String): Long? = try { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = Guide.PARIS; isLenient = false }.parse(text)?.time } catch (_: java.text.ParseException) { null }
    private fun today(): Long = Calendar.getInstance(Guide.PARIS).apply { timeInMillis = now(); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private fun whenDay(time: Long): String {
        val days = Math.round((time - today()) / (24.0 * HOUR)).toInt()
        val f = { p: String -> SimpleDateFormat(p, Locale.FRANCE).apply { timeZone = Guide.PARIS }.format(time) }
        return when { days == 0 -> "aujourd'hui"; days == 1 -> "demain"; days < 7 -> f("EEEE"); else -> "le " + f("d MMMM") }
    }

    private companion object {
        const val KEY = "tv.series"
        const val HOUR = 3_600_000L
    }
}
