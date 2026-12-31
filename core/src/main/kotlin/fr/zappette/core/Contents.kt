package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService

/**
 * Météo, agenda, photos, vidéos et musique. La TV et le téléphone en ont chacun un : le téléphone marche ainsi sans la TV,
 * et les deux donnent les mêmes réponses, sous la même forme.
 */
class Contents(
    private val store: Store,
    private val work: ExecutorService,
    /** Nom de cet appareil chez Spotify. */
    private val device: String,
    urls: Urls = Urls(),
    private val now: () -> Long = System::currentTimeMillis,
    /** Vrai sur le téléphone. */
    private val phone: Boolean = false,
    private val midnight: () -> Long,
) {
    class Urls(
        val weather: String = "https://api.open-meteo.com/v1/forecast", val cities: String = "https://geocoding-api.open-meteo.com/v1/search",
        val spotify: String = "https://api.spotify.com/v1", val accounts: String = "https://accounts.spotify.com", val photoHosts: Set<String> = Album.HOSTS, val videos: String = "https://www.youtube.com",
    )

    private val sky = Weather(urls.weather, urls.cities)
    private val agenda = Agenda()
    private val album = Album(urls.photoHosts)
    val spotify = Spotify(store, urls.spotify, urls.accounts, now)
    val videos = Videos(store, work, urls.videos, journal = phone, now = now)

    private fun option(key: String): String = store.get("tv.$key").orEmpty()
    private fun option(key: String, value: String) = store.put("tv.$key", value.ifEmpty { null })
    val city: String get() = option("city").ifEmpty { "Paris" }
    private val latitude: Double get() = option("latitude").toDoubleOrNull() ?: 48.8534
    private val longitude: Double get() = option("longitude").toDoubleOrNull() ?: 2.3488
    fun calendars(): List<String> = store.getSecret("tv.calendars").orEmpty().split('\n').filter(String::isNotEmpty)
    fun albumLink(): String = store.getSecret("tv.album").orEmpty()

    // ---- Réglages. Un réglage n'est gardé que s'il a marché.

    fun setCity(typed: String) {
        val found = sky.find(typed) ?: throw TvException("Je ne trouve pas « ${typed.trim()} ».")
        place(found.name, found.latitude, found.longitude)
        if (phone) option("city.mine", "1") // une ville choisie sur ce téléphone y reste
    }
    private fun place(name: String, latitude: Double, longitude: Double) {
        option("city", name); option("latitude", latitude.toString()); option("longitude", longitude.toString()); drop("weather")
    }

    fun setCalendars(text: String): String {
        val links = text.split(Regex("\\s+")).filter(String::isNotEmpty).map { if (it.startsWith("webcal://")) "https://" + it.removePrefix("webcal://") else it }.take(6)
        if (links.any { !it.startsWith("https://") && !it.startsWith("http://127.0.0.1") }) throw TvException("Une adresse d'agenda commence par https://.")
        val found = links.sumOf { agenda.fetch(it, now(), now() + 14 * DAY).size }
        store.putSecret("tv.calendars", links.joinToString("\n").ifEmpty { null }); drop("agenda")
        return if (links.isEmpty()) "Agenda retiré." else "Agenda relié : $found rendez-vous dans les deux semaines."
    }

    fun setAlbum(text: String): String {
        val link = Regex("https?://\\S+").find(text)?.value.orEmpty()
        val found = if (link.isEmpty()) null else album.fetch(link)
        store.putSecret("tv.album", link.ifEmpty { null }); drop("album")
        return if (found == null) "Album retiré." else "Album « ${found.getString("title")} » relié : ${found.getJSONArray("photos").length()} photos."
    }

    // ---- Dernière réponse gardée : l'écran s'affiche tout de suite, et reste rempli sans réseau

    private val fresh = ConcurrentHashMap<String, Long>()
    fun drop(key: String) { fresh.remove(key); store.putBlob("tv.cache.$key", null) }

    fun cached(key: String, age: Long, force: Boolean = false, load: () -> JSONObject): JSONObject {
        val old = try { store.getBlob("tv.cache.$key")?.let { JSONObject(String(it, Charsets.UTF_8)) } } catch (_: JSONException) { null }
        if (old != null && !force && now() - (fresh[key] ?: 0) < age) return old
        return try {
            load().also { store.putBlob("tv.cache.$key", it.toString().toByteArray()); fresh[key] = now() }
        } catch (e: TvException) {
            old?.put("stale", e.message) ?: throw e
        }
    }

    fun weather(force: Boolean = false): JSONObject = cached("weather", 20 * MINUTE, force) { sky.at(latitude, longitude) }.put("city", city)

    fun events(force: Boolean = false): JSONObject {
        val links = calendars()
        if (links.isEmpty()) return JSONObject().put("events", JSONArray())
        return cached("agenda", 10 * MINUTE, force) {
            val from = midnight()
            val lists = work.invokeAll(links.map { Callable { agenda.fetch(it, from, from + 21 * DAY) } }).map { f -> try { f.get() } catch (e: ExecutionException) { throw e.cause as? TvException ?: e } }
            val all = lists.withIndex().flatMap { (i, l) -> l.map { i to it } }.sortedBy { it.second.start }
            JSONObject().put("events", JSONArray(all.map { (i, e) -> JSONObject().put("title", e.title).put("start", e.start).put("end", e.end).put("allDay", e.allDay).put("place", e.place).put("notes", e.notes).put("calendar", i) }))
        }
    }

    fun photos(force: Boolean = false): JSONObject {
        val link = albumLink()
        if (link.isEmpty()) return JSONObject().put("photos", JSONArray())
        // Les adresses des images expirent : une heure est le délai que Google annonce pour les siennes.
        return cached("album", 50 * MINUTE, force) { album.fetch(link) }
    }

    private fun play(a: JSONObject): JSONObject {
        val target = spotify.device(option("speaker"), device, phone) ?: throw Spotify.NoDevice()
        spotify.play(target.getString("id"), a.optString("context"), strings(a, "uris"), a.optString("offset"), if (a.has("shuffle")) a.getBoolean("shuffle") else null)
        return target
    }

    private fun strings(a: JSONObject, key: String) = a.optJSONArray(key)?.let { l -> (0 until minOf(l.length(), 100)).map(l::getString) }.orEmpty()

    /** Exécute une demande de [NAMES]. */
    fun run(what: String, a: JSONObject): Any? = when (what) {
        "weather" -> weather(a.optBoolean("fresh"))
        "agenda" -> events(a.optBoolean("fresh"))
        "album" -> photos(a.optBoolean("fresh"))
        "videos" -> videos.mine()
        "videosIdeas" -> cached("videos", 45 * MINUTE, a.optBoolean("fresh")) { videos.ideas() }
        "videosSearch" -> JSONArray(videos.search(a.getString("query").trim().ifEmpty { throw TvException("Écris d'abord ce que tu cherches.") }))
        "videosList" -> videos.content(a.getString("id"))
        "videosChannel" -> JSONArray(videos.channel(a.getString("id")))
        "videoAround" -> videos.around(a.getString("id").also { require(Regex("[\\w-]{11}").matches(it)) }, a.optString("title"), a.optString("channel"), a.optString("channelId"))
        "videoAt" -> { videos.watched(a.getJSONObject("video"), a.getDouble("at"), a.getDouble("duration")); null }
        "videoKeep" -> videos.keep(a.getJSONObject("video"), a.optString("list"))
        "videoFollow" -> { val on = videos.follow(a.getString("id"), a.getString("name")); drop("videos"); if (on) "Chaîne suivie : ses nouveautés seront dans YouTube." else "Chaîne retirée." }
        "music" -> cached("music", 15 * MINUTE, a.optBoolean("fresh")) { spotify.library() }
        "musicSearch" -> spotify.search(a.getString("query"))
        "musicTracks" -> spotify.tracks(a.getString("uri"))
        "musicState" -> { soundState(); soundNow().also { if (!it.has("playing")) it.put("playing", false) } }
        "musicDevices" -> JSONArray(spotify.devices())
        "musicPlay" -> play(a)
        "musicMove" -> { if (!a.optBoolean("once")) option("speaker", a.getString("name")); // un passage d'un appareil à l'autre ne change pas le choix habituel
            spotify.move(a.getString("id")); null }
        "musicDo" -> { spotify.command(a.getString("action")); forgetHeard(); null }
        "musicQueue" -> spotify.queue()
        "musicAdd" -> { spotify.add(a.getString("uri")); "« ${a.optString("name").take(120).ifEmpty { "Ce titre" }} » passera juste après." }
        "musicOrder" -> { spotify.arrange(strings(a, "uris"), a.optInt("id"), a.optBoolean("jump")); null }
        else -> throw TvException("Commande inconnue : $what")
    }

    // ---- Le téléphone sans la TV

    /** Ce qui manque au téléphone pour répondre seul : un compte à relier. Vide si rien ne manque. */
    private fun missing(what: String) = when {
        what == "agenda" && calendars().isEmpty() -> "agenda"
        what == "album" && albumLink().isEmpty() -> "photos"
        what.startsWith("music") && !spotify.linked -> "musique"
        else -> ""
    }

    /** Répond sans la TV, sous la même forme qu'elle. « need » nomme le compte qui manque. */
    fun here(a: JSONObject): JSONObject {
        val what = a.getString("what"); if (what !in NAMES) return JSONObject().put("closed", true)
        val need = missing(what); if (need.isNotEmpty()) return JSONObject().put("here", true).put("need", need)
        val done = try { run(what, a) } catch (e: Spotify.NoDevice) {
            if (what != "musicPlay") throw e
            // Rien n'est allumé : l'interface ouvre Spotify sur ce téléphone, et on lance dès qu'il répond.
            work.execute { playSoon(a) }
            JSONObject().put("opening", true)
        }
        if (what.startsWith("music")) forgetHeard()
        return JSONObject().put("here", true).put("data", done ?: JSONObject.NULL)
    }

    @Volatile private var turn = 0
    private fun playSoon(a: JSONObject) {
        val mine = ++turn
        repeat(12) {
            Thread.sleep(1500)
            if (turn != mine) return
            try { play(a); forgetHeard(); return } catch (_: Spotify.NoDevice) {} catch (_: TvException) { return }
        }
    }

    /** Comptes reliés à cet appareil, sans leurs adresses. */
    fun linked(): JSONObject = JSONObject().put("agenda", calendars().size).put("photos", albumLink().isNotEmpty()).put("musique", spotify.linked).put("client", spotify.client.isNotEmpty()).put("city", city)

    private var door: java.net.ServerSocket? = null
    /** Page de Spotify à ouvrir. Son accord revient à l'adresse [Spotify.REDIRECT], donc à ce téléphone, qui l'attend cinq minutes. Rien d'autre que lui ne peut s'y adresser. */
    @Synchronized
    fun connect(port: Int = 8899, done: (String) -> Unit): String {
        val page = spotify.authorize()
        try { door?.close() } catch (_: java.io.IOException) {}
        val s = try { java.net.ServerSocket(port, 5, java.net.InetAddress.getByName("127.0.0.1")) } catch (_: java.io.IOException) { return page } // port pris : reste la copie de l'adresse à la main
        door = s; s.soTimeout = 300_000
        work.execute {
            try {
                s.use {
                    while (true) s.accept().use { c ->
                        c.soTimeout = 5000
                        val path = try { c.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "" } } catch (_: java.io.IOException) { "" }
                        val ours = path.startsWith("/zappette?")
                        val error = if (!ours) null else try { spotify.finish("http://127.0.0.1$path"); forgetHeard(); "" } catch (e: TvException) { e.message.orEmpty() }
                        val said = if (error == null) "" else if (error.isEmpty()) "Spotify est relié. Reviens dans Zappette." else error
                        val body = "<!doctype html><html lang=fr><meta charset=utf-8><meta name=viewport content='width=device-width'><title>Zappette</title><body style='background:#101437;color:#fff3df;font:600 24px sans-serif;display:grid;place-items:center;min-height:90vh;text-align:center;padding:24px'>${said.replace("&", "&amp;").replace("<", "&lt;")}".toByteArray()
                        try { c.getOutputStream().apply { write("HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() } } catch (_: java.io.IOException) {}
                        if (error != null) done(error)
                        if (error == "") return@execute
                    }
                }
            } catch (_: java.io.IOException) {} // cinq minutes sont passées, ou un nouvel essai a commencé
        }
        return page
    }

    /** Dernier état donné par Spotify, l'instant où il l'a donné, et jusqu'à quand le croire. */
    private class Heard(val at: Long, val state: JSONObject?, val until: Long)
    @Volatile private var heard: Heard? = null
    /** Fin du moment où Spotify peut encore répondre par l'état d'avant une commande. */
    @Volatile private var settling = 0L
    fun forgetHeard() { heard = null; settling = now() + 2500 }
    /** Une commande vient de partir : ce que dit Spotify dans la seconde ne compte pas encore. */
    val unsettled get() = settling - now() > 1600

    /** L'état de Spotify, gardé trois secondes ; moins longtemps juste après une commande, et jamais au-delà de la fin du titre. */
    fun soundState(): JSONObject? {
        val old = heard
        if (old != null && now() < old.until) return old.state
        val asked = now()
        val s = try { spotify.state().takeIf { it.optJSONObject("track") != null } } catch (_: TvException) { old?.let { heard = Heard(it.at, it.state, now() + 5000); return it.state }; null }
        val got = now(); val at = (asked + got) / 2 // Spotify a répondu entre les deux
        val left = if (s != null && s.optBoolean("playing")) s.getJSONObject("track").optLong("duration") - s.optLong("progress") + 400 else Long.MAX_VALUE
        heard = Heard(at, s, minOf(got + if (got < settling) 800 else 3000, if (left > 0 && left < 3000) got + left else Long.MAX_VALUE))
        return s
    }

    /** Le dernier état entendu, avancé jusqu'à maintenant. */
    fun soundNow(): JSONObject = heard?.let { h -> h.state?.let { JSONObject(it.toString()).put("progress", it.optLong("progress") + if (it.optBoolean("playing")) maxOf(0, now() - h.at) else 0) } } ?: JSONObject()

    /** Musique en cours chez Spotify. Null si rien n'est lancé. */
    fun playing(): JSONObject? {
        if (!spotify.linked) return null
        soundState()
        val (since, s) = heard?.let { it.at to it.state } ?: return null
        val t = s?.optJSONObject("track") ?: return null
        val gone = if (s.optBoolean("playing")) now() - since else 0
        return JSONObject().put("source", "spotify").put("uri", t.getString("uri")).put("title", t.optString("title")).put("detail", t.optString("detail")).put("image", t.optString("image")).put("playing", s.optBoolean("playing"))
            .put("shuffle", s.optBoolean("shuffle")).put("device", s.optString("device")).put("elsewhere", s.optString("device").isNotEmpty() && s.optString("type") !in setOf("TV", "CAST_VIDEO")).put("duration", t.optLong("duration")).put("progress", minOf(s.optLong("progress") + gone, t.optLong("duration")))
    }

    // ---- La journée, pour les rappels et le widget

    /** Minutes avant un rendez-vous, 0 pour ne rien annoncer. */
    var lead: Int
        get() = option("phone.lead").toIntOrNull() ?: 10
        set(value) { require(value in 0..120); option("phone.lead", value.toString()) }

    /** Rendez-vous déjà lus, sans réseau. */
    private fun known(): List<JSONObject> = if (calendars().isEmpty()) emptyList() else try { store.getBlob("tv.cache.agenda")?.let { JSONObject(String(it, Charsets.UTF_8)).getJSONArray("events").items() } } catch (_: JSONException) { null }.orEmpty()
    private fun mark(e: JSONObject) = "${e.getLong("start")}:${e.getString("title")}"
    private fun told(): Map<String, Long> = try { store.get("tv.phone.told")?.let(::JSONObject)?.let { o -> o.keys().asSequence().associateWith(o::getLong) } } catch (_: JSONException) { null }.orEmpty().filterValues { it > now() }
    private fun waiting(): List<JSONObject> { val told = told(); return known().filter { !it.optBoolean("allDay") && it.getLong("start") > now() && mark(it) !in told } }

    /** Prochain moment où regarder l'agenda : un rappel à donner, ou une relecture, car un rendez-vous s'ajoute souvent dans la journée. */
    fun nextReminder(): Long? = if (lead == 0 || calendars().isEmpty()) null else minOf(waiting().minOfOrNull { maxOf(it.getLong("start") - lead * MINUTE, now() + 2000) } ?: Long.MAX_VALUE, maxOf((option("phone.read").toLongOrNull() ?: 0) + 2 * 60 * MINUTE, now() + 2000))

    /** Rappels à donner maintenant. Relit l'agenda s'il date. Un rappel ne revient pas ; un rendez-vous déplacé en donne un nouveau. */
    @Synchronized
    fun dueReminders(): List<JSONObject> {
        if (lead == 0 || calendars().isEmpty()) return emptyList()
        if (now() - (option("phone.read").toLongOrNull() ?: 0) >= 2 * 60 * MINUTE - 5000) { option("phone.read", now().toString()); try { events(true) } catch (_: TvException) {} }
        val due = waiting().filter { it.getLong("start") - lead * MINUTE <= now() }
        if (due.isNotEmpty()) store.put("tv.phone.told", JSONObject().also { o -> told().forEach(o::put); due.forEach { o.put(mark(it), it.getLong("start") + 60 * MINUTE) } }.toString())
        return due
    }

    /** Météo, prochains rendez-vous et musique. Ce qui manque est simplement absent. */
    fun day(): JSONObject {
        val out = JSONObject().put("city", city).put("agenda", calendars().isNotEmpty())
        try { out.put("weather", weather()) } catch (_: TvException) {}
        val events = try { events().getJSONArray("events").items() } catch (_: TvException) { emptyList() }
        out.put("events", JSONArray(events.filter { it.getLong("end") > now() && it.getLong("start") < midnight() + 2 * DAY }.sortedBy { if (it.optBoolean("allDay")) maxOf(it.getLong("start"), midnight()) else it.getLong("start") }.take(3)))
        playing()?.let { out.put("music", it) }
        return out.put("midnight", midnight())
    }

    /** Touche de lecture pressée sur le téléphone, sans la TV. */
    /** Met Spotify en pause s'il joue sur la TV [tv], puis attend sa confirmation, deux secondes au plus. Ne lève jamais d'erreur : ce n'est qu'une préparation. */
    fun hush(tv: String): Boolean {
        if (!spotify.linked) return true
        try {
            if (!onTv(spotify.state(), tv)) return true
            spotify.command("pause"); forgetHeard()
            for (attempt in 1..5) { Thread.sleep(300); if (!onTv(spotify.state(), tv)) return true }
        } catch (_: TvException) {} catch (_: InterruptedException) {}
        return false
    }
    private fun onTv(s: JSONObject, tv: String) = s.optBoolean("playing") && (s.optString("type") in setOf("TV", "CAST_VIDEO") || s.optString("device").equals(tv, true))

    fun key(name: String): String {
        val s = spotify.state()
        spotify.command(when (name) {
            "toggle" -> if (s.optBoolean("playing")) "pause" else "resume"
            "next", "previous" -> name
            "shuffle" -> if (s.optBoolean("shuffle")) "shuffle-off" else "shuffle-on"
            else -> throw TvException("Commande inconnue.")
        })
        forgetHeard()
        return ""
    }

    // ---- Entre la TV et le téléphone

    /** Côté TV : refait ce que le téléphone a changé seul, puis donne l'état complet des vidéos et la ville. Aucun compte n'y figure. */
    fun meet(ops: JSONArray): JSONObject { videos.repeatAll(ops); if (ops.length() > 0) drop("videos"); return videos.export().put("city", city).put("latitude", latitude).put("longitude", longitude) }
    /** Côté téléphone : reprend ce que [meet] a rendu. */
    fun met(o: JSONObject, sent: JSONArray) {
        videos.adopt(o, sent)
        if (option("city.mine").isEmpty() && o.has("latitude") && o.getString("city") != city) place(o.getString("city"), o.getDouble("latitude"), o.getDouble("longitude"))
    }

    /** Côté TV : adresses de l'agenda et de l'album, pour un téléphone autorisé dont la personne l'a demandé. Spotify se relie à part : une même clé pour deux appareils finirait par en déconnecter un. */
    fun accounts(): JSONObject = JSONObject().put("calendars", calendars().joinToString("\n")).put("album", albumLink()).put("spotifyClient", spotify.client)
    /** Côté téléphone. Rend ce qui a été relié. */
    fun adopt(o: JSONObject): List<String> {
        val done = ArrayList<String>()
        o.optString("calendars").takeIf { it.isNotEmpty() }?.let { store.putSecret("tv.calendars", it); drop("agenda"); done += "l'agenda" }
        o.optString("album").takeIf { it.isNotEmpty() }?.let { album.check(it); store.putSecret("tv.album", it); drop("album"); done += "l'album" }
        if (spotify.client.isEmpty()) o.optString("spotifyClient").takeIf { it.isNotEmpty() }?.let { spotify.client = it }
        return done
    }

    /** Retire de cet appareil un compte et ce qu'il en gardait. */
    fun forget(what: String) = when (what) {
        "agenda" -> { store.putSecret("tv.calendars", null); drop("agenda") }
        "photos" -> { store.putSecret("tv.album", null); drop("album") }
        "musique" -> { spotify.unlink(); drop("music"); forgetHeard() }
        else -> throw TvException("Compte inconnu.")
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val DAY = 86_400_000L
        val NAMES = setOf("weather", "agenda", "album", "videos", "videosIdeas", "videosSearch", "videosList", "videosChannel", "videoAround", "videoAt", "videoKeep", "videoFollow", "music", "musicSearch", "musicTracks", "musicState", "musicDevices", "musicPlay", "musicMove", "musicDo", "musicQueue", "musicAdd", "musicOrder")
    }
}
