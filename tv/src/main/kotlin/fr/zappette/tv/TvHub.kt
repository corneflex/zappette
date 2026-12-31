package fr.zappette.tv

import fr.zappette.core.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Animations de la musique, telles que scenes.js et visu.js les nomment. */
internal val DRAWN = setOf("spectre", "onde", "miroir", "sillons", "aiguilles", "route", "pixels", "arcade", "soleil", "etoiles", "galaxie", "trounoir", "aurore", "planete", "lanternes", "feuartifice", "ocean", "feu", "pluie", "lucioles", "montagnes", "fleur", "tunnel", "kaleido", "mosaique", "spirale", "rubans", "ville", "nebuleuse", "bulles", "encre", "soie")

/** Point d'entrée de l'interface de la TV : [call] exécute une commande, [listener] reçoit ce qui change. */
class TvHub(
    private val store: Store,
    private val version: String,
    private val name: String = "TV",
    private val urls: Urls = Urls(),
    private val setupPort: Int = Handover.PORT,
    pilotPort: Int = Pilot.PORT,
    /** Page de réglages, où {{…}} attend l'état en JSON. */
    private val setupPage: () -> String = { "" },
    listening: (() -> Unit) -> Unit = { it() },
    private val now: () -> Long = System::currentTimeMillis,
    private val onError: (Throwable) -> Unit = {},
    centers: List<String>? = null,
    /** Appelé quand les rappels ont changé : à Android de prévoir son prochain réveil. */
    private val onPlan: () -> Unit = {},
) {
    class Urls(
        val weather: String = "https://api.open-meteo.com/v1/forecast", val cities: String = "https://geocoding-api.open-meteo.com/v1/search",
        val spotify: String = "https://api.spotify.com/v1", val accounts: String = "https://accounts.spotify.com", val photoHosts: Set<String> = Album.HOSTS,
        val films: String = "https://api.themoviedb.org/3", val relay: Int = Relay.PORT, val videos: String = "https://www.youtube.com",
        val lyrics: String = "https://lrclib.net/api",
    )

    @Volatile var listener: ((String, JSONObject) -> Unit)? = null
        set(value) { field = value; flush() }

    private val catalog = Catalog(store)
    private val logos = Logos()
    private val icons = Icons()
    private val free = FreePlan(store)
    private val freeGuide = FreeGuide(now = now)
    private val guide = Guide(store, now = now, elsewhere = { channel, time -> freeId(channel)?.let { freeGuide.shows(it, time) }.orEmpty() })
    private val house = if (centers == null) House(store, listening = listening, now = now) { homeChanged() } else House(store, centers, listening, now = now) { homeChanged() }
    private val cinema = Cinema(store, urls.films, now)
    private val series = Series(store, now)
    val evening = Evening(house, now)
    private val reminders = Reminders(store, { series.notes() }, now)
    /** Sert seulement à chercher les nouvelles versions de cette appli sur le Mac. */
    private val mac by lazy { RelayClient(Identity.loadOrCreate(store), store, urls.relay, tv = true) }
    @Volatile private var update: RelayClient.App? = null
    private val setup = SetupServer(setupPort, { setupPage().replace("{{STATE}}", state().toString().replace("<", "\\u003c")) }, ::submit, ::receive)
    private val work = Executors.newCachedThreadPool { r -> Thread(r, "zappette").apply { isDaemon = true } }
    private val lyrics = Lyrics(urls.lyrics)
    internal val contents = Contents(store, work, name, Contents.Urls(urls.weather, urls.cities, urls.spotify, urls.accounts, urls.photoHosts, urls.videos), now) { guide.clock(0, 0) }
    private val spotify = contents.spotify
    private val videos = contents.videos

    private fun homeChanged() { listener?.invoke("home", house.json()) }
    private fun changed(text: String = "") { listener?.invoke("state", state().put("text", text)) }

    /** [reply] reçoit (réussite, valeur ou phrase d'erreur), depuis n'importe quel fil. */
    fun call(method: String, a: JSONObject, reply: (Boolean, Any) -> Unit) = work.execute {
        try {
            reply(true, run(method, a) ?: JSONObject.NULL)
        } catch (e: TvException) {
            reply(false, e.message ?: "Erreur")
        } catch (e: JSONException) {
            onError(e); reply(false, "La réponse reçue est illisible.")
        } catch (e: Throwable) {
            onError(e); reply(false, "Quelque chose n'a pas marché. Réessaie.")
        }
    }

    private fun run(method: String, a: JSONObject): Any? = when (method) {
        in Contents.NAMES -> contents.run(method, a)
        "state" -> state()
        "accounts" -> contents.accounts().also { listener?.invoke("pilot", Pilot.order("note").put("text", "Ton téléphone a copié l'accès à ton agenda et à ton album.")) }
        "videosSync" -> contents.meet(a.optJSONArray("ops") ?: JSONArray())
        "filmsSync" -> cinema.changes(a.getLong("since"), 200).also {
            if (cinema.merge(a.getJSONArray("marks")).isNotEmpty()) { FILMS.forEach { k -> drop("films.$k") }; listener?.invoke("pilot", Pilot.order("marks")) }
        }
        "shows" -> shows(a.getString("when"))
        "grid" -> grid(a.getLong("from"), a.getLong("to"))
        "logo" -> logo(a.getString("kind"), a.getString("name"))
        "favorite" -> {
            catalog.saveChannels(catalog.channels.map { if (it.number == a.getInt("number")) it.copy(favorite = !it.favorite) else it }.toJson { channel(it) })
            state()
        }
        "city" -> { contents.setCity(a.getString("name")); changed(); state() }
        "stations" -> stations()
        "stationTitle" -> Lookup.titleOf(a.getString("url"))
        "set" -> { store.put("tv.${a.getString("key").also { require(it in OPTIONS) }}", a.getString("value").take(80)); if (a.getString("key") == "lead") onPlan(); state() }
        "setup" -> if (a.getBoolean("on")) JSONObject().put("code", setup.start()).put("url", address()?.let { "http://$it:${setup.localPort}/${setup.code}" }.orEmpty()) else { setup.stop(); null }
        "films" -> films(a.optString("kind"), a.optBoolean("fresh"))
        "filmsSearch" -> cinema.search(a.getString("query").trim().ifEmpty { throw TvException("Écris d'abord un titre.") })
        "film" -> cinema.film(a.getString("kind"), a.getInt("id")).put("followed", a.getString("kind") == "tv" && series.has(a.getInt("id")))
        "look" -> if (cinema.hasKey) cinema.look(a.getString("query")) else JSONArray()
        "guideFind" -> guideFind(a.getString("query"))
        "series" -> series.json()
        "seriesFollow" -> {
            val on = series.toggle(a)
            work.execute { if (on) try { refreshSeries() } catch (_: TvException) {}; onPlan() }
            if (on) "Série suivie : la TV te dira quand un épisode sort ou passe à la télé." else "Tu ne suis plus cette série."
        }
        "here" -> { here = a; hereAt = now(); null }
        "pilotAnswer" -> answer(a.getString("check"), a.getBoolean("on"))
        "pilotForget" -> { pilots.forget(); changed(); null }
        "claude" -> claude(a.getString("text"), a.optBoolean("fresh"))
        "evening" -> { if (a.getBoolean("on")) evening.start(option("room")) else evening.stop(); evening.on }
        "filmMark" -> cinema.mark(a).also { FILMS.forEach { k -> drop("films.$k") } }
        "remind" -> {
            val on = reminders.toggle(a.getString("channel"), a.getString("title"), a.getLong("start"))
            changed(); onPlan()
            if (on) "Rappel prévu cinq minutes avant." else "Rappel retiré."
        }
        "checkUpdate" -> checkUpdate()
        "macForget" -> { mac.forget(); update = null; changed(); null }
        "clips" -> JSONArray(videos.clips(a.getString("title"), a.getString("artist"), a.optInt("seconds")))
        "videoNext" -> videos.about(a.getString("id"), a.optString("channelId")).put("items", if (a.optBoolean("ideas")) JSONArray(try { videos.related(a.getString("id"), a.optString("title"), a.optString("channel")).take(16) } catch (_: TvException) { emptyList() }) else JSONArray())
        "videoForget" -> { videos.forget(a.getString("id")); "Retirée de « Reprendre »." }
        "listNew" -> { val id = videos.create(a.getString("name")); a.optJSONObject("video")?.let { videos.keep(it, id) }; id }
        "listDelete" -> { videos.remove(a.getString("id")); "Playlist retirée de la TV." }
        "home" -> { if (house.ready) house.refresh(); house.json() }
        "homeSet" -> { house.set(a.getString("id"), a.getJSONObject("change")); house.json() }
        "homeRoom" -> house.setRoom(a.optString("room"), a.getJSONObject("change")).trim()
        "homeMood" -> house.ambience(a.getString("act"), a.optString("room"))
        "homeForget" -> { house.forget(); changed(); null }
        "lyrics" -> lyrics.find(a.getString("title"), a.getString("artist"), a.optString("album"), a.optInt("seconds"))
        "cover" -> cover(a.getString("url"))
        "glowLamps" -> { if (!house.ready) throw TvException("Relie d'abord tes lumières à la TV : dans les réglages du téléphone, « Envoyer »."); house.refresh(); house.followers() }
        "glow" -> glow(a)
        "sceneKeep" -> { keepScene(a); state() }
        "glowPick" -> { glowPick(strings(a, "ids")); state() }
        "glowStop" -> { house.unglow(); null }
        "musicForget" -> { spotify.unlink(); store.putBlob("tv.cache.music", null); store.put("tv.cache.music", null); changed(); null }
        else -> throw TvException("Commande inconnue : $method")
    }

    fun close() = setup.stop()

    private fun strings(a: JSONObject, key: String) = a.optJSONArray(key)?.let { l -> (0 until minOf(l.length(), 100)).map(l::getString) }.orEmpty()

    /** Pochette en miniature, donnée à la page comme un texte : le navigateur refuse sinon d'en lire les couleurs. */
    private fun cover(url: String): String {
        if (!COVER.matches(url)) throw TvException("Image inconnue.")
        val r = try { http(url, max = 400 * 1024) } catch (e: java.io.IOException) { throw TvException("Pochette inaccessible.", e) }
        if (r.status != 200) throw TvException("Pochette inaccessible.")
        return "data:image/jpeg;base64," + encode64(r.body)
    }

    // ---- Les lampes qui suivent la musique

    @Volatile private var glowAt = 0L
    @Volatile private var glowMs = -1
    @Volatile private var glowMute = 0
    private val glowWatch = java.util.concurrent.atomic.AtomicBoolean()

    /** Lampes choisies à l'instant : elles seules peuvent être allumées par la musique. */
    private val glowNew = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Lampes choisies, dans l'ordre. */
    private fun glowIds(): List<String> = option("glow").split(',').filter { it.isNotEmpty() }

    /** Un pas : [a] donne quelques couleurs, réparties entre les lampes dans l'ordre du choix. */
    private fun glow(a: JSONObject): JSONObject {
        val ids = glowIds()
        if (ids.isEmpty() || !house.ready) return JSONObject().put("on", false)
        glowAt = System.currentTimeMillis()
        val colours = a.getJSONArray("colours").items().toList().ifEmpty { throw TvException("Il manque les couleurs.") }
        val light = glowNew.keys.toSet().filter { System.currentTimeMillis() - (glowNew.remove(it) ?: 0) < 600_000 }.toSet()
        // Au rythme, les lampes se relaient : seules celles de ce temps reçoivent un ordre.
        val turn = a.optJSONArray("only")?.let { l -> (0 until l.length()).map(l::getInt).toSet() }
        val steps = ids.mapIndexed { i, id -> colours[i % colours.size].let { House.Glow(id, it.getInt("hue"), it.getInt("saturation"), it.getInt("bright")) } }.filterIndexed { i, _ -> turn == null || i in turn }
        val said = house.glow(steps, a.optBoolean("fresh"), light, ids.toSet())
        glowAt = System.currentTimeMillis()
        val live = said.values.filter { it >= 0 }; val mute = said.values.count { it == House.MUTE }; glowMs = live.maxOrNull() ?: -1; glowMute = mute
        // La page peut s'arrêter sans prévenir (pause, appli fermée) : les lampes reprennent alors leur couleur toutes seules.
        if (house.glows && glowWatch.compareAndSet(false, true)) work.execute {
            try { while (house.glows && System.currentTimeMillis() - glowAt < GLOW_GONE) Thread.sleep(500); house.unglow() } finally { glowWatch.set(false) }
        }
        if (live.isEmpty() && mute > 0) throw TvException(if (ids.size > 1) "aucune ne répond par le Wi-Fi." else "« ${glowName()} » ne répond pas par le Wi-Fi.")
        // Une lampe seule a pu être reprise à la main sans que les autres s'arrêtent.
        return JSONObject().put("on", live.isNotEmpty() || turn != null && house.glows).put("ms", glowMs.takeIf { it >= 0 } ?: 200)
    }

    private fun glowName(): String { val names = lampNames(glowIds()); return if (names.size == 1) names[0] else if (names.isEmpty()) "" else "${names.size} lampes" }
    private fun lampNames(ids: List<String>): List<String> = if (ids.isEmpty() || !house.ready) emptyList() else house.followers().items().associate { it.getString("id") to it.getString("name") }.let { all -> ids.mapNotNull { all[it] } }
    private fun glowPick(ids: List<String>): String {
        if (ids.size > 12) throw TvException("Douze lampes au plus.")
        if (lampNames(ids).size != ids.size) throw TvException("Cette lampe n'est pas reliée à la TV.")
        val had = glowIds(); ids.filter { it !in had }.forEach { glowNew[it] = System.currentTimeMillis() }
        option("glow", ids.joinToString(",")); glowMs = -1; glowMute = 0
        return if (ids.isEmpty()) "Les lampes ne suivent plus la musique." else if (ids.size == 1) "« ${glowName()} » suivra les couleurs de l'animation." else "${ids.size} lampes suivront les couleurs de l'animation."
    }

    // ---- Pilotage depuis le téléphone, le Mac ou une IA

    /** Le lecteur de vidéos, quand il est à l'écran. */
    interface Player { fun order(o: JSONObject) }

    private val pilots = PilotServer(pilotPort, store, ::obey)
    internal val pilotPort: Int get() = pilots.localPort
    @Volatile private var player: Player? = null
    @Volatile private var playerState: JSONObject? = null
    @Volatile private var playerAt = 0L
    @Volatile private var here = JSONObject()
    @Volatile private var hereAt = 0L
    private var screens = 0
    private var ready = false
    private val pending = ArrayList<Pair<Long, () -> Unit>>()
    @Volatile private var asking: Pair<ByteArray, String>? = null

    /** Un écran de Zappette arrive ou s'en va. On n'écoute que tant qu'il en reste un. */
    fun screen(on: Boolean) {
        synchronized(pending) { screens = maxOf(0, screens + if (on) 1 else -1) }
        work.execute { synchronized(pilots) { pilots.listen(synchronized(pending) { screens > 0 }) } }
        // En arrivant : l'appli a pu être coupée pendant que la lampe suivait. En partant : la musique n'a plus d'image à suivre.
        if (synchronized(pending) { screens } == (if (on) 1 else 0)) work.execute { house.unglow() }
    }

    fun playing(p: Player?) { player = p; playerState = null }
    fun played(state: JSONObject) { playerState = state; playerAt = now() }

    /** La page est chargée, ou ne l'est plus : ce qui l'attendait part alors. */
    fun pageReady(on: Boolean) { synchronized(pending) { ready = on }; flush() }

    private fun flush() {
        val jobs = synchronized(pending) {
            if (!ready || listener == null) return
            pending.filter { now() - it.first < 30_000 }.map { it.second }.also { pending.clear() }
        }
        jobs.forEach { it() }
    }

    /** Arrête la musique qui sort de cette TV, et attend que Spotify le confirme. Celle d'une enceinte ou du téléphone continue. */
    fun hush() = contents.hush(name)

    /** Montre quelque chose dans la page. La vidéo qui la couvre continue dans son coin. */
    private fun show(order: JSONObject) {
        player?.order(Pilot.order("mini"))
        synchronized(pending) {
            pending.clear() // une demande plus récente remplace celle qui attendait
            pending += now() to { listener?.invoke("pilot", order); Unit }
        }
        flush()
    }

    /** Un appareil demande à piloter. Renvoie de quoi poser la question, ou null s'il n'y a rien à demander. */
    fun introduce(code: String, name: String): JSONObject? {
        val key = Pilot.decode(code) ?: return null
        if (pilots.knows(key)) return null
        val clean = name.filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Un appareil" }
        asking = key to clean
        return JSONObject().put("name", clean).put("check", Pilot.check(key))
    }

    private fun answer(check: String, on: Boolean): String {
        val (key, name) = asking?.takeIf { Pilot.check(it.first) == check } ?: throw TvException("Cette demande n'est plus d'actualité.")
        asking = null
        if (on) pilots.allow(key, name) else pilots.refuse(key)
        changed()
        return if (on) "$name peut piloter Zappette." else "$name ne pilotera pas Zappette."
    }

    internal fun obey(o: JSONObject): JSONObject = try {
        if (o.optString("do") == "read") JSONObject().put("ok", true).put("data", read(o) ?: JSONObject.NULL)
        else pilot(o).let { JSONObject().put("ok", true).put(if (it is JSONObject) "state" else "text", it) }
    } catch (e: TvException) { JSONObject().put("ok", false).put("text", e.message)
    } catch (e: JSONException) { JSONObject().put("ok", false).put("text", "La TV n'a pas compris cette demande.")
    } catch (e: Exception) { onError(e); JSONObject().put("ok", false).put("text", "Quelque chose n'a pas marché sur la TV.") }

    /** Contenu de la TV pour l'écran d'un appareil autorisé. Les réglages, les comptes et leurs clés n'y sont pas : seulement cette liste. */
    private fun read(o: JSONObject): Any? {
        val what = o.getString("what")
        if (what !in READS) throw TvException("Mets Zappette à jour sur la TV : elle ne connaît pas encore cette demande.")
        val sound = what == "musicPlay" || what == "musicDo" || what == "musicMove" || what == "musicAdd" || what == "musicOrder"
        if (sound && !spotify.linked) throw TvException("Spotify n'est pas encore relié sur la TV.")
        val done = try { run(what, o) } catch (e: Spotify.NoDevice) {
            if (what != "musicPlay") throw e
            // La page de la TV sait ouvrir Spotify directement sur ce titre.
            show(Pilot.order("play").put("what", o).put("name", o.optString("name").take(200)))
            return JSONObject().put("opening", true)
        }
        if (what == "musicPlay") player?.order(Pilot.order("close"))
        if (sound) listener?.invoke("pilot", Pilot.order("music").put("key", if (what == "musicPlay") "started" else "refresh"))
        if (what == "musicAdd") listener?.invoke("pilot", Pilot.order("note").put("text", done as String))
        return done
    }

    private fun words(o: JSONObject, key: String, empty: String) = o.optString(key).trim().take(300).ifEmpty { throw TvException(empty) }

    private fun pilot(o: JSONObject): Any = when (o.getString("do")) {
        "state" -> now(JSONObject())
        "page" -> { val page = o.getString("page"); if (page !in Handover.PAGES) throw TvException("Page inconnue."); show(Pilot.order("page").put("page", page)); "C'est affiché sur la TV." }
        "day" -> {
            val page = o.getString("page"); if (page != "meteo" && page != "agenda") throw TvException("Page inconnue.")
            show(Pilot.order("day").put("page", page).put("day", o.getInt("day").coerceIn(0, 13))); "C'est affiché sur la TV."
        }
        "event" -> { show(Pilot.order("event").put("start", o.getLong("start")).put("title", o.optString("title").take(300))); "Le détail est sur la TV." }
        "photo" -> { show(Pilot.order("photo").put("url", words(o, "url", "Choisis d'abord une photo."))); "La photo est sur la TV." }
        "search" -> words(o, "query", "Écris d'abord ce que tu cherches.").let { show(Pilot.order("search").put("query", it)); "La TV cherche « $it »." }
        "ask" -> {
            val text = words(o, "text", "Écris d'abord ta question.")
            if (store.get("mac.pin") == null) throw TvException("Sur la TV, Claude répond par ton Mac : envoie d'abord tes réglages à la TV, avec le Mac allumé.")
            show(Pilot.order("ask").put("text", text)); "Question posée. Claude répond sur la TV."
        }
        // Question posée sur le téléphone, qui attend sa réponse : la TV la montre et patiente avec lui.
        "asking" -> { show(Pilot.order("asking").put("turn", o.getLong("turn")).put("q", words(o, "q", "Il manque la question."))); "La question est sur la TV." }
        "askStep", "askFail" -> { listener?.invoke("pilot", Pilot.order(o.getString("do")).put("turn", o.getLong("turn")).put("text", o.optString("text").trim().take(300))); "C'est noté." }
        // Question déjà posée sur le téléphone : sa réponse s'affiche telle quelle, les affiches des films suivent.
        "said" -> {
            val q = words(o, "q", "Il manque la question."); val a = o.optString("a").trim().take(12_000).ifEmpty { throw TvException("Il manque la réponse.") }
            val id = now()
            val said = Pilot.order("said").put("q", q).put("a", a).put("id", id).put("turn", o.optLong("turn")).put("stay", o.optBoolean("stay"))
            if (o.optBoolean("stay")) listener?.invoke("pilot", said) else show(said) // « stay » : Claude a agi, sa réponse ne passe pas devant
            work.execute { val films = cited(a); if (films.length() > 0) listener?.invoke("pilot", Pilot.order("saidFilms").put("id", id).put("films", films)) }
            "La réponse est sur la TV."
        }
        "scene" -> {
            val scene = o.getString("value"); if (scene !in SCENES) throw TvException("Fond inconnu.")
            option("scene", scene); show(Pilot.order("scene").put("value", scene))
            if (music() != null) "Le fond de la musique a changé." else "C'est noté : ce fond viendra avec la musique."
        }
        "sceneKeep" -> { keepScene(o); show(Pilot.order("kept").put("value", kept())); "Tes animations favorites sont à jour." }
        "glow" -> {
            // Un téléphone plus ancien n'en choisit qu'une.
            val ids = o.optJSONArray("ids")?.let { strings(o, "ids").map { x -> x.take(80) }.filter { x -> ',' !in x }.distinct() } ?: listOf(o.optString("id").take(80)).filter { it.isNotEmpty() }
            if (!o.has("pace") || o.has("ids")) glowPick(ids).also { listener?.invoke("pilot", Pilot.order("glow").put("ids", JSONArray(ids)).put("name", glowName())) }
            else { option("pulse", if (o.getString("pace") == "doux") "doux" else ""); listener?.invoke("pilot", Pilot.order("pulse").put("value", option("pulse"))); if (option("pulse").isEmpty()) "Les lampes suivent le rythme." else "Les lampes suivent en douceur." }
        }
        "lyrics" -> {
            if (o.has("on")) option("lyrics", if (o.getBoolean("on")) "" else "non")
            if (o.has("lag")) option("lag", o.getInt("lag").coerceIn(-5000, 5000).let { if (it == 0) "" else it.toString() })
            listener?.invoke("pilot", Pilot.order("lyrics").put("value", option("lyrics")).put("lag", option("lag")))
            if (o.has("lag")) "Décalage réglé." else if (option("lyrics") == "non") "Les paroles sont masquées." else "Les paroles s'afficheront sur l'animation."
        }
        "hush" -> { player?.order(Pilot.order("close")); listener?.invoke("pilot", Pilot.order("quiet")); hush(); "Plus rien ne joue." }
        "wide" -> { playerNow().order(Pilot.order("full")); "La vidéo est en grand." }
        "small" -> if (player != null && playerState?.optBoolean("mini") != true) { playerNow().order(Pilot.order("mini")); "La vidéo continue dans son coin." } else { listener?.invoke("pilot", Pilot.order("small")) ?: throw TvException("Ferme d'abord la vidéo."); "C'est fait." }
        "video" -> video(o)
        "film" -> title(o).let { show(Pilot.order("film").put("film", it)); "La fiche de « ${it.getString("title")} » est sur la TV." }
        "follow" -> {
            val film = title(o, "tv"); val on = o.optBoolean("on", true); val name = film.getString("title")
            if (series.has(film.getInt("id")) == on) (if (on) "« $name » est déjà suivie." else "« $name » n'était pas suivie.")
            else { series.toggle(film); work.execute { if (on) try { refreshSeries() } catch (_: TvException) {}; onPlan() }; listener?.invoke("pilot", Pilot.order("series")); if (on) "« $name » est suivie : la TV te dira quand un épisode arrive." else "Tu ne suis plus « $name »." }
        }
        "evening" -> {
            if (!house.ready) throw TvException("Relie d'abord tes lumières à la TV, avec « Envoyer ».")
            if (o.getBoolean("on")) { evening.start(option("room")); "Soirée film : les lumières baissent." } else { evening.stop(); "Les lumières reviennent." }
                .also { listener?.invoke("pilot", Pilot.order("evening").put("on", evening.on)) }
        }
        "update" -> {
            if (checkUpdate().let { update == null }) "La TV a déjà la dernière version."
            else { show(Pilot.order("update")); "Confirme l'installation avec la télécommande de la TV." }
        }
        "stop" -> { playerNow().order(Pilot.order("close")); "Vidéo fermée." }
        "key" -> {
            val key = o.getString("key"); if (key !in Pilot.KEYS) throw TvException("Touche inconnue.")
            if (player == null && music() != null && key !in setOf("back", "forward")) music(when (key) { "play" -> if (music()!!.optBoolean("playing")) "" else "toggle"; "pause" -> if (music()!!.optBoolean("playing")) "toggle" else ""; else -> key })
            else { playerNow().order(Pilot.order("key").put("key", key)); "C'est fait." }
        }
        "seek" -> { val at = o.getInt("at").coerceIn(0, 86_400); playerNow().order(Pilot.order("seek").put("at", at)); "La vidéo reprend à ${at / 60} min ${"%02d".format(at % 60)}." }
        "speed" -> { val v = o.getDouble("value"); if (v !in Pilot.SPEEDS) throw TvException("Vitesse inconnue."); playerNow().order(Pilot.order("speed").put("value", v)); "Vitesse réglée." }
        "captions" -> { val on = o.getBoolean("on"); playerNow().order(Pilot.order("captions").put("on", on)); if (on) "Sous-titres demandés." else "Sous-titres retirés." }
        "music" -> { val key = o.getString("key"); if (key !in Pilot.MUSIC) throw TvException("Touche inconnue."); music(key) }
        else -> throw TvException("Mets Zappette à jour sur la TV : elle ne connaît pas encore cette demande.")
    }

    private val ears = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "spotify").apply { isDaemon = true } }
    /**
     * La musique telle que Spotify la donne maintenant, et non telle que la page l'a vue la dernière fois : le téléphone et la TV montrent le même titre.
     * Si la page a du retard, elle est prévenue. Null pour une radio, ou si Spotify tarde : la page fait alors foi.
     */
    private fun sound(): JSONObject? {
        val page = here.optJSONObject("music")
        if (!spotify.linked || page?.optString("source") == "radio" && page.optBoolean("playing") || contents.unsettled) return null
        val real = try { ears.submit(java.util.concurrent.Callable { contents.playing() }).get(1200, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.TimeoutException) { return null } catch (e: java.util.concurrent.ExecutionException) { if (e.cause is TvException) return null else throw e }
        if (real == null) { if (page?.optString("source") == "spotify" && page.optBoolean("playing")) listener?.invoke("heard", JSONObject()); return null }
        val seen = (page?.optLong("progress") ?: 0) + if (page?.optBoolean("playing") == true) now() - hereAt else 0
        if (page == null || page.optString("title") != real.optString("title") || page.optString("detail") != real.optString("detail") || page.optBoolean("playing") != real.optBoolean("playing") || Math.abs(seen - real.optLong("progress")) > 2500) listener?.invoke("heard", contents.soundNow())
        return real
    }

    private fun playerNow() = player ?: throw TvException("Aucune vidéo n'est ouverte dans Zappette, sur la TV.")
    private fun music(): JSONObject? = here.optJSONObject("music")?.takeIf { it.optString("title").isNotEmpty() }
    private fun music(key: String): String {
        if (music() == null) throw TvException("Aucune musique n'est en cours dans Zappette, sur la TV.")
        if (key.isNotEmpty()) listener?.invoke("pilot", Pilot.order("music").put("key", key)) ?: throw TvException("Ferme d'abord la vidéo.")
        return "C'est fait."
    }

    private fun video(o: JSONObject): String {
        if (o.has("list")) {
            val list = videos.content(o.getString("list"))
            val queue = list.getJSONArray("items")
            val first = queue.optJSONObject(0) ?: throw TvException("Cette playlist est vide.")
            player?.order(Pilot.order("load").put("load", JSONObject().put("queue", queue).put("index", 0).put("at", 0).put("sounds", sounds))) ?: show(Pilot.order("video").put("video", first).put("queue", queue))
            return "« ${list.getString("name")} » démarre sur la TV."
        }
        val query = o.optString("query").trim().take(300)
        val v = o.optJSONObject("video")?.let(videos::received)
            ?: Regex("(?:youtu\\.be/|youtube\\.com/(?:shorts/|live/|watch\\?(?:\\S*&)?v=))([\\w-]{11})").find(query)?.let { videos.received(JSONObject().put("id", it.groupValues[1]).put("title", "Vidéo YouTube")) }
            ?: videos.search(query.ifEmpty { throw TvException("Écris d'abord ce que tu cherches.") }).firstOrNull() ?: throw TvException("Aucune vidéo pour « $query ».")
        val name = v.optString("title")
        // Commencée sur le téléphone : elle continue à la même seconde, quoi que la TV en sache.
        if (o.has("at")) v.put("at", o.getInt("at").coerceIn(0, 86_400)).put("part", .5)
        val open = player
        if (o.optBoolean("add") && open != null) { open.order(Pilot.order("add").put("video", v)); return "« $name » est ajoutée à la suite." }
        if (open != null) open.order(Pilot.order("load").put("load", JSONObject().put("queue", JSONArray().put(v)).put("index", 0).put("at", if (v.optDouble("part", 0.0) > .94) 0 else v.optInt("at")).put("sounds", sounds)))
        else show(Pilot.order("video").put("video", v))
        return "« $name » démarre sur la TV."
    }

    /** Un titre précis envoyé par le téléphone, ou des mots à trouver. */
    private fun title(o: JSONObject, kind: String = ""): JSONObject {
        if (!cinema.hasKey) throw TvException("La TV n'a pas encore tes films : utilise d'abord « Envoyer ».")
        if (o.has("id")) return JSONObject().put("kind", o.getString("kind").also { require(it == "tv" || it == "movie") }).put("id", o.getInt("id")).put("title", o.getString("title").take(200)).also { f -> for (k in listOf("poster", "cover")) f.put(k, o.optString(k).takeIf { it.startsWith("https://image.tmdb.org/") }.orEmpty()) }
            .also { if (kind.isNotEmpty() && it.getString("kind") != kind) throw TvException("Seules les séries se suivent.") }
        val asked = words(o, "title", "Écris d'abord un titre.")
        fun JSONArray.pick() = items().firstOrNull { kind.isEmpty() || it.getString("kind") == kind }
        return cinema.find(listOf(asked)).pick() ?: cinema.search(asked).pick() ?: throw TvException("Je ne trouve pas « $asked ».")
    }

    /** Ce que montre et joue la TV en cet instant, relu toutes les deux secondes. Rendez-vous et photos n'y sont pas : [read] les donne quand on ouvre leur écran. */
    private fun now(out: JSONObject): JSONObject {
        out.put("version", version).put("name", name).put("page", here.optString("page")).put("title", here.optString("title"))
            .put("evening", evening.on).put("house", house.ready).put("films", cinema.hasKey).put("marks", cinema.latest).put("claude", store.get("mac.pin") != null)
            .put("scene", option("scene").ifEmpty { "disc" }).put("kept", kept()).put("sound", here.optString("sound"))
            .put("glow", JSONObject().put("id", glowIds().firstOrNull().orEmpty()).put("ids", JSONArray(glowIds())).put("pace", option("pulse")).put("name", glowName()).put("ms", if (house.glows) glowMs else -1).put("mute", if (house.glows) glowMute else 0))
            .put("lyrics", JSONObject().put("on", option("lyrics") != "non").put("lag", option("lag").toIntOrNull() ?: 0).put("found", here.optString("lyrics")))
        try { store.getBlob("tv.cache.weather")?.let { JSONObject(String(it, Charsets.UTF_8)) } } catch (_: JSONException) { null }?.let { w ->
            val days = w.optJSONArray("days") ?: JSONArray()
            out.put("weather", JSONObject().put("city", city).put("temp", w.optInt("temp")).put("code", w.optInt("code")).put("day", w.optBoolean("day", true))
                .put("days", JSONArray(days.items().map { JSONObject().put("date", it.optString("date")).put("code", it.optInt("code")).put("max", it.optInt("max")).put("min", it.optInt("min")) })))
        }
        sound()?.let { out.put("music", it) } ?: music()?.let { m ->
            val gone = if (m.optBoolean("playing")) now() - hereAt else 0
            out.put("music", JSONObject(m.toString()).put("progress", minOf(m.optLong("progress") + gone, m.optLong("duration"))))
        }
        if (player != null) out.put("player", (playerState ?: JSONObject()).let { s ->
            val v = s.optJSONObject("video") ?: JSONObject()
            val gone = if (s.optBoolean("playing")) minOf(now() - playerAt, 3000L) / 1000.0 * s.optDouble("speed", 1.0) else 0.0
            val length = s.optDouble("duration", 0.0)
            JSONObject().put("id", v.optString("id")).put("title", v.optString("title")).put("channel", v.optString("channel")).put("image", v.optString("image")).put("trailer", s.optBoolean("trailer"))
                .put("at", (s.optDouble("at", 0.0) + gone).coerceAtMost(maxOf(length, 0.0)).toInt()).put("duration", length.toInt()).put("playing", s.optBoolean("playing"))
                .put("speed", s.optDouble("speed", 1.0)).put("captions", s.optBoolean("captions")).put("mini", s.optBoolean("mini")).put("next", s.optString("next"))
        })
        return out
    }
    internal val port: Int get() = setup.localPort

    // ---- État et réglages

    private fun option(key: String): String = store.get("tv.$key").orEmpty()
    private fun option(key: String, value: String) = store.put("tv.$key", value.ifEmpty { null })
    private val city: String get() = contents.city
    private fun calendars() = contents.calendars()
    private fun albumLink() = contents.albumLink()

    /** Aucun secret n'y figure : seulement ce qui est réglé ou non. */
    /** Animations favorites, dans l'ordre où elles ont été gardées. */
    private fun kept(): JSONArray = JSONArray(option("kept").split(',').filter { it in DRAWN })
    @Synchronized private fun keepScene(o: JSONObject) {
        val id = o.getString("value"); if (id !in DRAWN) throw TvException("Animation inconnue.")
        val left = option("kept").split(',').filter { it in DRAWN && it != id }
        option("kept", (if (o.getBoolean("on")) left + id else left).joinToString(","))
    }

    private fun state(): JSONObject = JSONObject().put("version", version).put("name", name).put("city", city).put("cityChosen", option("city").isNotEmpty())
        .put("calendars", calendars().size).put("album", albumLink().isNotEmpty()).put("spotify", spotify.linked).put("spotifyClient", spotify.client).put("redirect", Spotify.REDIRECT)
        .put("films", cinema.hasKey).put("reminders", reminders.shows()).put("lead", lead.toString()).put("sounds", sounds).put("mac", if (store.get("mac.pin") != null) store.get("mac.name").orEmpty() else "").put("update", update?.version.orEmpty())
        .put("pilots", JSONArray(pilots.names)).put("house", house.ready).put("room", option("room")).put("menu", option("menu")).put("scene", option("scene").ifEmpty { "disc" }).put("kept", kept()).put("deaf", option("deaf")).put("pulse", option("pulse")).put("glow", JSONArray(glowIds())).put("glowName", glowName()).put("lyrics", option("lyrics")).put("lag", option("lag")).put("evening", evening.on).put("speaker", option("speaker")).put("idle", option("idle").ifEmpty { "5" }).put("pace", option("pace").ifEmpty { "10" }).put("order", option("order").ifEmpty { "shuffle" })
        .put("channels", catalog.channels.toJson { channel(it) })

    private fun JSONObject.channel(c: Channel) = put("number", c.number).put("name", c.name).put("favorite", c.favorite).put("image", c.image).put("link", c.link).put("service", c.service).put("open", Oqee.link(c).orEmpty())

    /** Formulaire du téléphone. Un réglage n'est gardé que s'il a marché. */
    private fun submit(a: JSONObject): JSONObject {
        val text = when (a.getString("what")) {
            "city" -> { contents.setCity(a.getString("value")); "Météo réglée sur $city." }
            "calendars" -> contents.setCalendars(a.getString("value")).also { work.execute { refreshReminders(); onPlan() } }
            "album" -> contents.setAlbum(a.getString("value"))
            "spotifyStart" -> { spotify.client = a.getString("value").trim(); return JSONObject().put("url", spotify.authorize()) }
            "spotifyFinish" -> { spotify.finish(a.getString("value")); drop("music"); "Spotify est relié." }
            "films" -> { cinema.saveKey(a.getString("value")); FILMS.forEach { drop("films.$it") }; if (cinema.hasKey) "Films et séries reliés." else "Clé retirée." }
            "video" -> videos.add(a.getString("value")).also { drop("videos") }
            "house" -> house.connect(a.getString("id"), a.getString("secret"))
            "channel" -> {
                val c = free.find(a.getString("value")) ?: throw TvException("Je ne trouve pas cette chaîne chez Free.")
                if (catalog.channels.any { it.number == c.number }) throw TvException("${c.name} est déjà dans la liste.")
                catalog.saveChannels((catalog.channels + c).toJson { channel(it) }); "${c.name} est ajoutée."
            }
            else -> throw TvException("Réglage inconnu.")
        }
        changed(text)
        return JSONObject().put("text", text).put("state", state())
    }

    /** Chaînes et lumières confiées par le téléphone. */
    private fun receive(a: JSONObject): String {
        val done = ArrayList<String>()
        a.optJSONArray("channels")?.takeIf { it.length() > 0 }?.let { list ->
            // Les logos restent sur le téléphone : la TV cherche les siens.
            for (i in 0 until list.length()) list.getJSONObject(i).put("image", "")
            catalog.saveChannels(list); done += "${list.length()} chaînes"
        }
        a.optJSONObject("home")?.takeIf { it.getJSONArray("devices").length() > 0 }?.let { house.adopt(it); done += "${it.getJSONArray("devices").length()} appareils de la maison" }
        a.optJSONObject("cinema")?.let { cinema.adopt(it); FILMS.forEach { k -> drop("films.$k") }; done += "tes films et séries" }
        a.optJSONObject("pilot")?.let { p -> Pilot.decode(p.optString("key"))?.let { pilots.allow(it, p.optString("name").filter { c -> !c.isISOControl() }.trim().take(40).ifEmpty { "Téléphone" }); done += "le pilotage depuis cet appareil" } }
        var problem = ""
        a.optJSONObject("mac")?.let {
            try {
                mac.pair(it.getString("host"), it.getString("code"), "$name (TV)"); done += "l'accès aux mises à jour"
                work.execute { try { checkUpdate() } catch (_: TvException) {} }
            } catch (_: TvException) { problem = " La TV n'a pas réussi à joindre ton Mac pour ses mises à jour." }
        }
        if (done.isEmpty()) throw TvException("Le téléphone n'avait rien à envoyer.")
        val text = "Reçu du téléphone : ${if (done.size > 1) done.dropLast(1).joinToString() + " et " + done.last() else done[0]}.$problem"
        changed(text)
        return text
    }

    private fun address(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { it.hostAddress }.firstOrNull()
    } catch (_: java.io.IOException) { null }

    private fun drop(key: String) = contents.drop(key)
    private fun cached(key: String, age: Long, force: Boolean = false, load: () -> JSONObject) = contents.cached(key, age, force, load)
    private fun events(force: Boolean) = contents.events(force)
    private fun photos(force: Boolean) = contents.photos(force)

    // ---- Programmes

    private fun freeId(channel: String): Int? {
        val c = catalog.channels.firstOrNull { it.name == channel }
        return c?.link?.takeIf { it > 0 } ?: Oqee.id(channel) ?: free.find(channel)?.link
    }

    private fun prepare(vararg times: Long) = freeGuide.prepare(catalog.channels.filter { !guide.covers(it.name) }.mapNotNull { freeId(it.name) }, times.toList())

    private fun JSONObject.on(c: Channel) = put("number", c.number).put("channel", c.name).put("favorite", c.favorite).put("open", Oqee.link(c).orEmpty())

    private fun shows(period: String): JSONArray {
        val time = when (period) { "now" -> now(); "evening" -> guide.clock(21, 15); "tomorrow" -> guide.clock(21, 15) + DAY; "films", "picks" -> maxOf(now(), guide.clock(20, 45)); else -> throw TvException("Moment inconnu.") }
        prepare(time)
        val out = JSONArray()
        when (period) {
            "films" -> catalog.channels.flatMap { c -> guide.between(c.name, now(), guide.clock(23, 59) + DAY).filter { it.category == "film" && !it.adult && it.end > now() + 20 * MINUTE }.map { c to it } }
                .distinctBy { (_, s) -> normalize(s.title) }.sortedBy { (_, s) -> s.start }.take(60).forEach { (c, s) -> out.put(s.toJson().on(c)) }
            "picks" -> guide.picks(catalog.channels, 8, ranked = true).forEach { (c, s) -> out.put(s.toJson().on(c)) }
            else -> for (c in catalog.channels.sortedBy { if (it.favorite) 0 else 1 }) {
                val s = if (period == "now") guide.at(c.name, now()) else guide.evening(c.name, period == "tomorrow")
                val next = if (period == "now" && s != null) guide.after(c.name, s.end) else null
                out.put((s?.toJson() ?: JSONObject().put("title", "")).on(c).put("next", next?.let { "${Guide.hour(it.start)} ${it.title}" } ?: ""))
            }
        }
        return out
    }

    private fun grid(from: Long, to: Long): JSONArray {
        prepare(from, to)
        return catalog.channels.sortedBy { if (it.favorite) 0 else 1 }.toJson { c ->
            on(c).put("shows", JSONArray(try { guide.between(c.name, from, to) } catch (_: TvException) { emptyList() }.map { it.toJson().on(c) }))
        }
    }

    /** Logo prêt à dessiner, gardé sur la TV. Vide si personne ne le connaît. */
    private fun logo(kind: String, name: String): String {
        val key = "tv.logo.$kind.${normalize(name)}"
        store.getBlob(key)?.let { return String(it, Charsets.UTF_8) }
        val data = when (kind) {
            "channel" -> logos.find(name)?.let(::dataUrl) ?: freeId(name)?.let { try { free.logo(it, 160) } catch (_: TvException) { null } }
            "station" -> icons.station(name)
            else -> icons.app(name, name)
        }.orEmpty()
        store.putBlob(key, data.toByteArray())
        return data
    }

    // ---- Films et séries

    private fun films(kind: String, force: Boolean): JSONObject {
        if (!cinema.hasKey) return JSONObject().put("rows", JSONArray()).put("kept", JSONArray())
        return cached("films.$kind", 3 * 60 * MINUTE, force) { cinema.home(kind) }
    }

    private fun refreshSeries() {
        if (!cinema.hasKey || !series.any) return
        series.refresh(false, cinema::episodes) { titles ->
            prepare(now(), now() + 12 * 60 * MINUTE)
            catalog.channels.flatMap { c -> try { guide.between(c.name, now(), now() + DAY) } catch (_: TvException) { emptyList() }.filter { it.start > now() && normalize(it.title) in titles }.map { normalize(it.title) to Series.Airing(c.name, it.start) } }
                .groupBy({ it.first }, { it.second }).mapValues { (_, l) -> l.sortedBy { it.start }.take(6) }
        }
    }

    // ---- Recherche dans les chaînes et les programmes, de maintenant à demain soir

    /** Sans accents ni ponctuation, mais avec les espaces : « nuit » ne doit pas trouver « ennuitant ». */
    private fun words(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9+]+"), " ").trim()

    private fun guideFind(query: String): JSONObject {
        val words = words(query).replace(CHANNEL_WORDS, "").trim()
        val out = JSONObject().put("channels", JSONArray()).put("shows", JSONArray())
        if (words.length < 2) return out
        val named = catalog.channels.filter { val n = words(it.name); n == words || words.length >= 3 && (n.startsWith(words) || " $words" in n) }.sortedBy { if (words(it.name) == words) 0 else 1 }.take(6)
        named.forEach { c -> out.getJSONArray("channels").put(((try { guide.at(c.name, now()) } catch (_: TvException) { null })?.toJson() ?: JSONObject().put("title", "")).on(c)) }
        if (words.length < 3) return out
        prepare(now(), now() + 12 * 60 * MINUTE)
        val end = guide.clock(23, 59) + DAY
        work.invokeAll(catalog.channels.map { c -> Callable { try { guide.between(c.name, now(), end) } catch (_: TvException) { emptyList() }.filter { !it.adult && it.end > now() && (" " + words(it.title)).contains(" $words") }.map { c to it } } })
            .flatMap { it.get() }.sortedBy { it.second.start }.distinctBy { (c, s) -> c.name + s.start }.take(20).forEach { (c, s) -> out.getJSONArray("shows").put(s.toJson().on(c)) }
        return out
    }

    // ---- Questions à Claude, par le Mac

    private fun claude(text: String, fresh: Boolean): JSONObject {
        val question = text.trim().ifEmpty { throw TvException("Pose d'abord ta question.") }
        if (store.get("mac.pin") == null) throw TvException("Envoie tes réglages depuis Zappette sur ton téléphone : la TV passera par ton Mac pour parler à Claude.")
        val about = if (cinema.hasKey) cinema.context() else ""
        val answer = mac.ask(TV_QUESTION + about + "]\n" + question, fresh) { step -> listener?.invoke("claude", JSONObject().put("step", step)) }
        return JSONObject().put("text", answer).put("films", cited(answer))
    }

    /** Fiches des films et séries qu'une réponse cite. */
    private fun cited(answer: String): JSONArray {
        val titles = CITED.findAll(answer).map { m -> m.groupValues[1].trim() + (if (m.groupValues[2].isEmpty()) "" else " (${m.groupValues[2]})") }.distinct().take(10).toList()
        return if (titles.isEmpty() || !cinema.hasKey) JSONArray() else try { cinema.find(titles) } catch (_: TvException) { JSONArray() }
    }

    // ---- Accueil de la TV et écran de veille

    /** Vidéos commencées et soirée télé, pour l'accueil d'Android. Vide si rien n'est connu. */
    fun homeRows(): Pair<List<JSONObject>, List<JSONObject>> =
        (videos.mine().getJSONArray("resume").let { a -> (0 until minOf(10, a.length())).map(a::getJSONObject) }) to (try { shows("evening").let { a -> (0 until a.length()).map(a::getJSONObject).filter { it.optLong("end") > now() }.take(12) } } catch (_: TvException) { emptyList() })

    /** Vidéo commencée portant ce numéro, pour la reprendre depuis l'accueil d'Android. */
    fun resumable(id: String): JSONObject? = videos.mine().getJSONArray("resume").let { a -> (0 until a.length()).map(a::getJSONObject) }.firstOrNull { it.getString("id") == id }

    /** Ce que montre l'écran de veille. Chaque partie peut manquer. À appeler hors du fil principal. */
    fun ambient(): JSONObject {
        val out = JSONObject().put("pace", option("pace").toIntOrNull() ?: 10).put("shuffle", option("order") != "album")
        try { out.put("photos", photos(false).optJSONArray("photos") ?: JSONArray()) } catch (_: TvException) { out.put("photos", JSONArray()) }
        try { out.put("weather", contents.weather().let { JSONObject().put("temp", it.getInt("temp")).put("code", it.getInt("code")).put("city", city) }) } catch (_: TvException) {}
        try { val l = events(false).getJSONArray("events"); (0 until l.length()).map(l::getJSONObject).firstOrNull { !it.optBoolean("allDay") && it.getLong("start") > now() }?.let { out.put("event", it) } } catch (_: TvException) {}
        return out
    }

    // ---- Mises à jour, gardées par le Mac

    private fun checkUpdate(): String {
        if (store.get("mac.pin") == null) throw TvException("Envoie tes réglages depuis Zappette sur ton téléphone : la TV saura où trouver ses mises à jour.")
        val found = mac.app()?.takeIf { isNewer(it.version, version) }
        if (found?.version != update?.version) { update = found; changed() }
        return found?.let { "Zappette TV ${it.version} est prête." } ?: "Tu as la dernière version que ton Mac connaît."
    }

    /** Copie la nouvelle version dans [target]. À appeler hors du fil principal. */
    fun fetchUpdate(target: java.io.File, onProgress: (Int) -> Unit) {
        checkUpdate()
        mac.download(update ?: throw TvException("Le Mac n'a pas de version plus récente."), target, onProgress)
    }

    // ---- Rappels

    val sounds: String get() = option("sounds").ifEmpty { "soft" }
    private val lead: Int get() = option("lead").toIntOrNull() ?: 60

    private fun known(): JSONArray = try { if (calendars().isEmpty()) null else store.getBlob("tv.cache.agenda")?.let { JSONObject(String(it, Charsets.UTF_8)).getJSONArray("events") } } catch (_: JSONException) { null } ?: JSONArray()

    /** Relit l'agenda s'il a vieilli. Sans réseau, le dernier connu suffit. */
    fun refreshReminders() { if (lead > 0) try { events(false) } catch (_: TvException) {}; refreshSeries() }

    /** Ce qu'il faut annoncer maintenant. Chaque rappel n'est donné qu'une fois. */
    fun dueReminders(): List<JSONObject> = reminders.due(known(), lead).also { if (it.isNotEmpty()) reminders.shown(it) }.map { it.json(now()) }

    fun nextReminder(): Long? = reminders.next(known(), lead, calendars().isNotEmpty(), series.any)

    /** Passe par la page quand elle est à l'écran. Faux si personne ne l'affiche. */
    fun announce(note: JSONObject): Boolean = listener?.let { it("reminder", note); true } ?: false

    // ---- Radios

    /** Android refuse les flux sans chiffrement : ces radios-là ne sont pas proposées. */
    private fun stations(): JSONArray = catalog.stations.filter { it.url.startsWith("https://") || it.url.startsWith("http://icecast.rtl2.fr/") || it.url.startsWith("http://icecast.rtl.fr/") }.toJson { put("name", it.name).put("url", it.url) }

    private companion object {
        const val MINUTE = 60_000L
        const val DAY = 24 * 60 * MINUTE
        val OPTIONS = setOf("pulse", "speaker", "idle", "pace", "order", "lead", "sounds", "room", "menu", "scene", "deaf", "lyrics", "lag")
        /** Fonds de la platine, tels que visu.js les nomme. */
        val SCENES = DRAWN + setOf("auto", "disc", "clip")
        /** Sans nouvelle de la page pendant ce temps, la lampe reprend sa couleur. */
        const val GLOW_GONE = 9_000L
        val COVER = Regex("https://[a-z0-9.-]+\\.(?:scdn\\.co|spotifycdn\\.com)/\\S+")
        /** Ce qu'un appareil autorisé peut lire ou lancer depuis ses écrans dédiés. */
        val READS = setOf("weather", "agenda", "album", "videos", "videosIdeas", "videosSearch", "videosList", "videosChannel", "videoKeep", "videoFollow", "music", "musicSearch", "musicTracks", "musicState", "musicDevices", "musicPlay", "musicMove", "musicDo", "musicQueue", "musicAdd", "musicOrder", "glowLamps", "accounts", "videosSync", "filmsSync", "videoAround")
        val CHANNEL_WORDS = Regex("^(?:(?:la|une) )?(?:chaine|programmes?(?: de)?|mets|regarder) ")
        /** « Titre (année) », tel que la consigne le demande à Claude. */
        val CITED = Regex("«\\s*([^»\\n]{1,120}?)\\s*»(?:\\s*\\((\\d{4})\\))?")
        const val TV_QUESTION = "[Question posée depuis la télévision, à la télécommande ou à la voix. Réponds en français, en quelques phrases simples lisibles de loin, sans tableau, sans code ni lien. Cite chaque film ou série sous la forme « Titre (année) » avec le titre français : son affiche sera montrée. " +
            "Mets chaque proposition sur sa propre ligne. Quand une ligne propose autre chose à ouvrir, termine-la par une seule étiquette : [chaîne:nom], [vidéo:mots à chercher sur YouTube], [musique:titre ou artiste] ou [page:meteo], agenda, photos, musique, maison, soir ou demain. Un film ou une série n'en a pas besoin. "
        val FILMS = listOf("", "movie", "tv")
    }
}
