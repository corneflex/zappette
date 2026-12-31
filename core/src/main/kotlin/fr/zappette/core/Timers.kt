package fr.zappette.core

import org.json.JSONArray

/**
 * Orders to run later ("éteins dans 30 minutes", "mets TF1 à 21h05").
 * [alarm] asks the platform to call [due] back at that time; null cancels the callback.
 * [store] is only provided if the platform can wake by itself after a restart.
 */
class Timers(private val store: Store?, private val now: () -> Long, private val alarm: (Long?) -> Unit) {
    data class Timer(val id: Int, val at: Long, val command: String)

    /** Names a scenario's delayed action. */
    internal var say: (String) -> String = { "Étape d'un scénario" }

    @Volatile var all: List<Timer> = try {
        JSONArray(store?.get("timers") ?: "[]").map { Timer(it.getInt("id"), it.getLong("at"), it.getString("command")) }
    } catch (_: Exception) {
        emptyList()
    }
        private set

    /** Sets the next callback again, after a phone restart for example. */
    fun arm() = alarm(all.minOfOrNull { it.at })

    @Synchronized
    fun add(at: Long, command: String): Timer {
        if (at <= now()) throw TvException("Cette heure est déjà passée.")
        if (all.size >= 20) throw TvException("Vingt ordres sont déjà programmés. Annules-en un d'abord.")
        val timer = Timer((all.maxOfOrNull { it.id } ?: 0) + 1, at, command)
        save(all + timer)
        return timer
    }

    /** Cancels an order, or all of them if [id] is null. Returns the number of orders cancelled. */
    @Synchronized
    fun cancel(id: Int?): Int {
        val kept = if (id == null) emptyList() else all.filter { it.id != id }
        return (all.size - kept.size).also { save(kept) }
    }

    /** Removes and returns the orders that are due. Those more than a quarter of an hour late are forgotten. */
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

    fun json() = all.toJson { put("id", it.id).put("at", it.at).put("time", Guide.hour(it.at)).put("command", it.command).put("label", if (it.command.startsWith(Scenarios.LATER)) say(it.command) else "").put("reminder", reminder(it.command)?.text ?: "") }

    /** A reminder does not act on the TV: it notifies the person, and offers the channel. */
    class Reminder(val channel: Int, val text: String)

    companion object {
        fun reminder(channel: Int, text: String) = "rappel:$channel:$text"
        fun reminder(command: String): Reminder? =
            Regex("rappel:(\\d+):(.+)").matchEntire(command)?.destructured?.let { (channel, text) -> Reminder(channel.toInt(), text) }
    }
}
