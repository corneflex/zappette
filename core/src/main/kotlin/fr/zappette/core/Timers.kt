package fr.zappette.core

import org.json.JSONArray

/**
 * Ordres à exécuter plus tard (« éteins dans 30 minutes », « mets TF1 à 21h05 »).
 * [alarm] demande à la plateforme de rappeler [due] à cette heure ; null annule le rappel.
 * [store] n'est fourni que si la plateforme sait se réveiller seule après un redémarrage.
 */
class Timers(private val store: Store?, private val now: () -> Long, private val alarm: (Long?) -> Unit) {
    data class Timer(val id: Int, val at: Long, val command: String)

    @Volatile var all: List<Timer> = try {
        JSONArray(store?.get("timers") ?: "[]").map { Timer(it.getInt("id"), it.getLong("at"), it.getString("command")) }
    } catch (_: Exception) {
        emptyList()
    }
        private set

    /** Replace le prochain rappel, après un redémarrage du téléphone par exemple. */
    fun arm() = alarm(all.minOfOrNull { it.at })

    @Synchronized
    fun add(at: Long, command: String): Timer {
        if (at <= now()) throw TvException("Cette heure est déjà passée.")
        if (all.size >= 20) throw TvException("Vingt ordres sont déjà programmés. Annules-en un d'abord.")
        val timer = Timer((all.maxOfOrNull { it.id } ?: 0) + 1, at, command)
        save(all + timer)
        return timer
    }

    /** Annule un ordre, ou tous si [id] est null. Renvoie le nombre d'ordres annulés. */
    @Synchronized
    fun cancel(id: Int?): Int {
        val kept = if (id == null) emptyList() else all.filter { it.id != id }
        return (all.size - kept.size).also { save(kept) }
    }

    /** Retire et renvoie les ordres arrivés à échéance. Ceux qui ont plus d'un quart d'heure de retard sont oubliés. */
    @Synchronized
    fun due(): List<Timer> {
        val time = now()
        val (ready, later) = all.partition { it.at <= time + 1000 }
        save(later)
        return ready.filter { time - it.at < 15 * 60_000L }
    }

    private fun save(list: List<Timer>) {
        all = list.sortedBy { it.at }
        store?.put("timers", json().toString())
        arm()
    }

    fun json() = all.toJson { put("id", it.id).put("at", it.at).put("time", Guide.hour(it.at)).put("command", it.command).put("reminder", reminder(it.command)?.text ?: "") }

    /** Un rappel n'agit pas sur la TV : il prévient la personne, et propose la chaîne. */
    class Reminder(val channel: Int, val text: String)

    companion object {
        fun reminder(channel: Int, text: String) = "rappel:$channel:$text"
        fun reminder(command: String): Reminder? =
            Regex("rappel:(\\d+):(.+)").matchEntire(command)?.destructured?.let { (channel, text) -> Reminder(channel.toInt(), text) }
    }
}
