package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Lumières qui suivent la TV : elles baissent quand un film joue, remontent pendant une pause et s'éteignent avec la TV.
 * Rien n'est rallumé d'office, et un réglage fait à la main pendant un film est respecté jusqu'au film suivant.
 */
class Follow(private val store: Store, private val house: House, private val now: () -> Long) {
    private fun saved() = JSONObject(store.get(KEY) ?: "{}")

    val on: Boolean get() = saved().optBoolean("on")
    /** Pièce de la TV, vide pour toutes. Elle sert aussi au widget et aux diaporamas. */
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

    /** Entre les heures choisies. Deux heures égales valent toute la journée. */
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

    /** Une touche de lecture vient d'agir : l'état lu sur la TV peut encore dater d'avant. */
    fun onKey() { keyAt = now() }

    /** [film] identifie ce qui joue, vide si ce n'est pas un film. [paused] est nul si la TV ne le dit pas. */
    @Synchronized
    fun see(film: String, paused: Boolean?) {
        val s = json()
        if (!s.getBoolean("on") || !house.ready) return
        if (film.isEmpty()) {
            candidate = ""
            if (handled.isEmpty()) return
            // Entre deux épisodes ou pendant un chargement, la lecture disparaît un instant.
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
        // Un extrait qui défile dans un menu ne doit pas plonger la pièce dans le noir.
        if (paused == true || now() - since < STEADY || !awake()) return
        handled = film
        if (s.getBoolean("dim") && !house.filmOn) house.cinema(true, s.getString("room"), byTv = true)
    }

    /** La TV vient de s'éteindre. */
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

/** Ambiances à heure fixe, certains jours. */
class Plans(private val store: Store, private val now: () -> Long) {
    /** [at] en minutes depuis minuit ; [days] de 1 (lundi) à 7. */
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

    /** Prochain réveil utile. Un horaire manqué de peu est encore dû. */
    fun next(): Long? = maxOf(last(), now() - LATE).let { from -> all.mapNotNull { next(it, from) }.minOrNull() }

    /** Horaires arrivés à échéance depuis le dernier passage, dans l'ordre. */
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
