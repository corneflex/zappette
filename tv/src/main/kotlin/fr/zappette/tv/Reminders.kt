package fr.zappette.tv

import fr.zappette.core.Guide
import fr.zappette.core.Store
import org.json.JSONArray
import org.json.JSONObject

/** Rappels à montrer à l'écran : émissions choisies, cinq minutes avant, et rendez-vous de l'agenda. Aucun code Android ici : [ReminderReceiver] réveille et affiche. */
class Reminders(private val store: Store, private val more: () -> List<Note> = { emptyList() }, private val now: () -> Long) {
    class Note(val id: String, val title: String, private val place: String, val start: Long, val at: Long, val until: Long, private val said: String? = null) {
        /** « Dans 5 minutes sur Arte, à 21:05 » */
        fun line(now: Long): String {
            if (said != null) return said
            val minutes = ((start - now + MINUTE - 1) / MINUTE).toInt()
            val wait = when {
                minutes <= 0 -> "Ça commence"
                minutes == 1 -> "Dans une minute"
                minutes < 60 -> "Dans $minutes minutes"
                minutes < 120 -> if (minutes == 60) "Dans une heure" else "Dans 1 h %02d".format(minutes - 60)
                else -> "Dans ${minutes / 60} h" + if (minutes % 60 == 0) "" else " %02d".format(minutes % 60)
            }
            return wait + place + ", à " + Guide.hour(start)
        }

        fun json(now: Long): JSONObject = JSONObject().put("id", id).put("title", title).put("line", line(now)).put("start", start)
    }

    /** Émissions choisies et pas encore commencées. */
    @Synchronized
    fun shows(): JSONArray = JSONArray(saved().filter { it.getLong("start") > now() })

    private fun saved(): List<JSONObject> = store.get(SHOWS)?.let { JSONArray(it) }.let { a -> (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) } }

    /** Ajoute le rappel, ou le retire s'il existe. Vrai s'il est ajouté. */
    @Synchronized
    fun toggle(channel: String, title: String, start: Long): Boolean {
        val id = "$channel:$start"
        val list = saved().filter { it.getLong("start") > now() - KEEP }
        val rest = list.filter { it.getString("id") != id }
        val added = rest.size == list.size
        if (added && start <= now()) throw fr.zappette.core.TvException("Cette émission a déjà commencé.")
        store.put(SHOWS, JSONArray(if (added) (rest + JSONObject().put("id", id).put("channel", channel).put("title", title.take(200)).put("start", start)).sortedBy { it.getLong("start") }.takeLast(60) else rest).toString())
        return added
    }

    /** Tout ce qui reste à annoncer. [lead] : minutes avant un rendez-vous, 0 pour ne pas l'annoncer. */
    @Synchronized
    private fun waiting(events: JSONArray, lead: Int): List<Note> {
        val time = now()
        val told = told()
        val shows = saved().map { val s = it.getLong("start"); Note(it.getString("id"), it.getString("title"), " sur " + it.getString("channel"), s, s - 5 * MINUTE, s + 5 * MINUTE) }
        val dates = if (lead == 0) emptyList() else (0 until events.length()).map { events.getJSONObject(it) }.filter { !it.optBoolean("allDay") }
            .map { val s = it.getLong("start"); Note("agenda:$s:${it.getString("title")}", it.getString("title"), "", s, s - lead * MINUTE, s + MINUTE) }
        return (shows + dates + more()).filter { it.until > time && it.id !in told }.distinctBy { it.id }.sortedBy { it.start }
    }

    private fun told(): Set<String> = store.get(TOLD)?.let { t -> JSONObject(t).let { o -> o.keys().asSequence().filter { k -> o.getLong(k) > now() }.toSet() } }.orEmpty()

    fun due(events: JSONArray, lead: Int): List<Note> = waiting(events, lead).filter { it.at <= now() }

    /** Un rappel montré ne revient pas. */
    @Synchronized
    fun shown(notes: List<Note>) {
        val o = JSONObject()
        val old = store.get(TOLD)?.let(::JSONObject)
        told().forEach { o.put(it, old!!.getLong(it)) }
        notes.forEach { o.put(it.id, it.until) }
        store.put(TOLD, o.toString())
    }

    /** Moment du prochain réveil, ou null s'il n'y a rien à surveiller. Un rappel en attente d'un écran allumé est réessayé chaque minute. */
    fun next(events: JSONArray, lead: Int, watching: Boolean, series: Boolean = false): Long? {
        val at = waiting(events, lead).minOfOrNull { maxOf(it.at, now() + MINUTE) }
        // L'agenda change ailleurs : sans relecture, un rendez-vous ajouté dans la journée serait oublié.
        val read = if (series || watching && lead > 0) now() + 30 * MINUTE else null
        return listOfNotNull(at, read).minOrNull()
    }

    private companion object {
        const val MINUTE = 60_000L
        const val KEEP = 3_600_000L
        const val SHOWS = "tv.reminders"
        const val TOLD = "tv.reminded"
    }
}
