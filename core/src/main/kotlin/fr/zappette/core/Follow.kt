package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Lights that follow the TV: they dim when a film plays, come back up during a pause and go off with the TV.
 * Nothing is turned back on by itself, and a setting made by hand during a film is respected until the next film.
 */
class Follow(private val store: Store, private val house: House, private val now: () -> Long) {
    private fun saved() = JSONObject(store.get(KEY) ?: "{}")

    val on: Boolean get() = saved().optBoolean("on")
    /** The TV's room, empty for all. It is also used by the widget and slideshows. */
    val room: String get() = saved().optString("room")

    fun json(): JSONObject = saved().let { s ->
        JSONObject().put("on", s.optBoolean("on")).put("room", s.optString("room"))
            .put("dim", s.optBoolean("dim", true)).put("pause", s.optBoolean("pause", true)).put("off", s.optBoolean("off", true))
            .put("from", s.optInt("from", 19 * 60)).put("to", s.optInt("to", 3 * 60)).put("level", s.optInt("level", House.DIMMED))
    }

    fun save(change: JSONObject) {
        val all = json()
        for (key in listOf("on", "dim", "pause", "off")) if (change.has(key)) all.put(key, change.getBoolean(key))
        for (key in listOf("from", "to")) if (change.has(key)) all.put(key, change.getInt(key).mod(24 * 60))
        if (change.has("room")) all.put("room", change.getString("room").trim())
        if (change.has("level")) all.put("level", change.getInt("level").coerceIn(1, 100))
        store.put(KEY, all.toString())
        house.dimmed = all.getInt("level")
    }

    init { house.dimmed = json().getInt("level") }

    /** Between the chosen times. Two equal times mean the whole day. */
    fun awake(): Boolean {
        val s = json()
        val from = s.getInt("from")
        val to = s.getInt("to")
        val t = Calendar.getInstance(Guide.PARIS).apply { timeInMillis = now() }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        return from == to || if (from < to) t in from until to else t >= from || t < to
    }

    private var candidate = ""
    private var since = 0L
    private var handled = ""
    private var goneAt = 0L
    @Volatile private var keyAt = 0L

    /** A playback key has just acted: the state read on the TV may still date from before. */
    fun onKey() { keyAt = now() }

    /** [film] identifies what is playing, empty if it is not a film. [paused] is null if the TV does not say. */
    @Synchronized
    fun see(film: String, paused: Boolean?) {
        val s = json()
        if (!s.getBoolean("on") || !house.ready) return
        if (film.isEmpty()) {
            candidate = ""
            if (handled.isEmpty()) return
            // Between two episodes or while loading, playback disappears for a moment.
            if (goneAt == 0L) goneAt = now()
            if (now() - goneAt < GONE) return
            handled = ""
            if (house.filmByTv) house.cinema(false)
            return
        }
        goneAt = 0
        if (film == handled) {
            if (paused != null && s.getBoolean("pause") && now() - keyAt > SETTLE && house.filmByTv) house.pause(paused)
            return
        }
        if (film != candidate) { candidate = film; since = now() }
        // A preview running in a menu must not plunge the room into darkness.
        if (paused == true || now() - since < STEADY || !awake()) return
        handled = film
        if (s.getBoolean("dim") && !house.filmOn) house.cinema(true, s.getString("room"), byTv = true)
    }

    /** The TV has just turned off. */
    @Synchronized
    fun tvOff() {
        candidate = ""; handled = ""; goneAt = 0
        val s = json()
        if (!s.getBoolean("on") || !house.ready) return
        if (s.getBoolean("off") && awake()) house.darken(s.getString("room")) else if (house.filmByTv) house.cinema(false)
    }

    private companion object {
        const val KEY = "home.follow"
        const val STEADY = 40_000L
        const val GONE = 60_000L
        const val SETTLE = 6_000L
    }
}

/** Moods at a set time, on some days. */
class Plans(private val store: Store, private val now: () -> Long) {
    /** [at] in minutes since midnight; [days] from 1 (Monday) to 7. */
    class Plan(val at: Int, val days: Set<Int>, val room: String, val act: String, val on: Boolean)

    val all: List<Plan> get() = JSONArray(store.get(KEY) ?: "[]").map { p -> Plan(p.getInt("at"), p.getJSONArray("days").let { d -> (0 until d.length()).map { d.getInt(it) }.toSet() }, p.optString("room"), p.getString("act"), p.optBoolean("on", true)) }

    fun json(): JSONArray = all.toJson { put("at", it.at).put("days", JSONArray(it.days.sorted())).put("room", it.room).put("act", it.act).put("on", it.on) }

    @Synchronized
    fun save(items: JSONArray) {
        val list = items.map { p ->
            val days = p.getJSONArray("days").let { d -> (0 until d.length()).map { d.getInt(it) } }
            if (p.getInt("at") !in 0 until 24 * 60 || days.isEmpty() || days.any { it !in 1..7 }) throw TvException("Choisis une heure et au moins un jour.")
            if (!House.knows(p.getString("act"))) throw TvException("Cette ambiance n'existe pas.")
            p
        }
        if (list.size > 20) throw TvException("Vingt horaires au plus.")
        store.put(KEY, JSONArray(list).toString())
        store.put(LAST, now().toString())
    }

    private fun last() = store.get(LAST)?.toLongOrNull() ?: now()

    private fun next(p: Plan, after: Long): Long? {
        if (!p.on) return null
        for (ahead in 0..7) {
            val c = Calendar.getInstance(Guide.PARIS).apply { timeInMillis = after; add(Calendar.DAY_OF_MONTH, ahead); set(Calendar.HOUR_OF_DAY, p.at / 60); set(Calendar.MINUTE, p.at % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            if (c.timeInMillis > after && (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1 in p.days) return c.timeInMillis
        }
        return null
    }

    /** Next useful wake-up. A schedule only just missed is still due. */
    fun next(): Long? = maxOf(last(), now() - LATE).let { from -> all.mapNotNull { next(it, from) }.minOrNull() }

    /** Schedules that came due since the last pass, in order. */
    @Synchronized
    fun due(): List<Plan> {
        val from = maxOf(last(), now() - LATE)
        val ready = all.mapNotNull { p -> next(p, from)?.takeIf { it <= now() + 1000 }?.let { it to p } }.sortedBy { it.first }.map { it.second }
        store.put(LAST, (now() + 1000).toString())
        return ready
    }

    private companion object {
        const val KEY = "home.plans"
        const val LAST = "home.plans.last"
        const val LATE = 15 * 60_000L
    }
}
