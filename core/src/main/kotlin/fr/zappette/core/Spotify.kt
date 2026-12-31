package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify par son API officielle. La personne crée une appli gratuite sur developer.spotify.com (compte Premium exigé)
 * et n'en donne que l'identifiant : la liaison se fait par PKCE, sans mot de passe ni secret dans Zappette.
 * La musique sort de l'appli Spotify de la TV, ou de tout autre appareil Spotify Connect.
 */
class Spotify(private val store: Store, private val api: String, private val accounts: String, private val now: () -> Long = System::currentTimeMillis) {
    val linked: Boolean get() = store.getSecret(REFRESH) != null
    var client: String
        get() = store.get("spotify.client").orEmpty()
        set(value) {
            if (!Regex("[0-9a-f]{32}").matches(value)) throw TvException("L'identifiant client de Spotify compte 32 caractères, chiffres et lettres de a à f.")
            if (value != client) unlink()
            store.put("spotify.client", value)
        }

    private var token = ""
    private var expires = 0L

    fun unlink() {
        store.putSecret(REFRESH, null)
        synchronized(this) { token = ""; expires = 0 }
    }

    /** Page où la personne donne son accord. Spotify renvoie ensuite vers [REDIRECT], qui n'existe pas : seule son adresse compte. */
    fun authorize(): String {
        if (client.isEmpty()) throw TvException("Enregistre d'abord l'identifiant client.")
        val verifier = random()
        val state = random().take(16)
        store.putSecret(PENDING, "$state|$verifier")
        val challenge = base64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        return "$accounts/authorize?" + form("response_type" to "code", "client_id" to client, "scope" to SCOPES, "redirect_uri" to REDIRECT, "state" to state, "code_challenge_method" to "S256", "code_challenge" to challenge)
    }

    /** [address] : celle de la page d'erreur où le navigateur a fini, recopiée par la personne. */
    fun finish(address: String) {
        val query = try { URI(address.trim()).rawQuery } catch (_: Exception) { null } ?: throw TvException("Copie l'adresse entière, qui commence par http://127.0.0.1.")
        val fields = query.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val (state, verifier) = store.getSecret(PENDING)?.split('|') ?: throw TvException("Recommence depuis « Se connecter à Spotify ».")
        if (fields["error"] != null) throw TvException("Spotify n'a pas reçu ton accord. Recommence.")
        if (fields["state"] != state) throw TvException("Cette adresse vient d'un essai précédent. Recommence.")
        val code = fields["code"] ?: throw TvException("Cette adresse ne contient pas de code.")
        ask("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT, "client_id" to client, "code_verifier" to verifier)
        store.putSecret(PENDING, null)
    }

    private fun ask(vararg fields: Pair<String, String>) {
        val r = try {
            http("$accounts/api/token", "POST", form(*fields).toByteArray(), mapOf("Content-Type" to "application/x-www-form-urlencoded"))
        } catch (e: IOException) { throw TvException("Spotify est inaccessible pour le moment.", e) }
        if (r.status == 400 || r.status == 401) {
            if (fields[0].second == "refresh_token") unlink()
            throw TvException("La liaison avec Spotify a expiré. Refais-la dans les réglages.")
        }
        if (r.status != 200) throw TvException("Spotify ne répond pas (HTTP ${r.status}).")
        val o = JSONObject(r.text)
        synchronized(this) { token = o.getString("access_token"); expires = now() + (o.optLong("expires_in", 3600) - 60) * 1000 }
        o.optString("refresh_token").takeIf(String::isNotEmpty)?.let { store.putSecret(REFRESH, it) }
    }

    @Synchronized
    private fun bearer(): String {
        val refresh = store.getSecret(REFRESH) ?: throw TvException("Spotify n'est pas encore relié.")
        if (token.isEmpty() || now() >= expires) ask("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to client)
        return token
    }

    private fun call(path: String, method: String = "GET", body: JSONObject? = null, again: Boolean = true): JSONObject? {
        val r = try {
            http(api + path, method, body?.toString()?.toByteArray(), mapOf("Authorization" to "Bearer ${bearer()}", "Content-Type" to "application/json"))
        } catch (e: IOException) { throw TvException("Spotify est inaccessible pour le moment.", e) }
        val reason = if (r.status < 400) "" else try { JSONObject(r.text).optJSONObject("error").let { "${it?.optString("reason")} ${it?.optString("message")}" } } catch (_: JSONException) { r.text.take(200) }
        return when {
            r.status == 401 && again -> { synchronized(this) { expires = 0 }; call(path, method, body, false) }
            r.status == 429 -> throw TvException("Spotify demande de patienter ${maxOf(1, r.retryAfter)} s.")
            r.status == 403 && "PREMIUM" in reason.uppercase() -> throw TvException("Spotify réserve cette commande aux comptes Premium.")
            r.status == 404 && "device" in reason.lowercase() -> throw NoDevice()
            r.status == 403 -> throw TvException("Spotify refuse cette demande.")
            r.status >= 400 -> throw TvException("Spotify ne répond pas (HTTP ${r.status}).")
            r.body.isEmpty() -> null
            else -> try { JSONObject(r.text) } catch (_: JSONException) { null } // certaines commandes répondent un simple mot
        }
    }

    class NoDevice : TvException("Aucun appareil Spotify n'est prêt.")

    /** Une rangée absente n'empêche pas les autres de s'afficher. */
    private fun row(path: String, read: (JSONObject) -> JSONObject?): JSONArray = JSONArray(items(call(path)).mapNotNull(read).distinctBy { it.getString("uri") })

    private fun items(o: JSONObject?): List<JSONObject> = o?.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()

    fun library(): JSONObject {
        val out = JSONObject()
        var failure: TvException? = null
        for ((name, load) in listOf<Pair<String, () -> JSONArray>>(
            "playlists" to { row("/me/playlists?limit=50", ::card) },
            "recent" to { row("/me/player/recently-played?limit=40") { it.optJSONObject("track")?.optJSONObject("album")?.let(::card) } },
            "top" to { row("/me/top/tracks?limit=20&time_range=short_term", ::track) },
            "albums" to { row("/me/albums?limit=30") { it.optJSONObject("album")?.let(::card) } },
        )) try { out.put(name, load()) } catch (e: TvException) { if (!linked) throw e; failure = e; out.put(name, JSONArray()) }
        if (failure != null && out.keys().asSequence().all { out.getJSONArray(it).length() == 0 }) throw failure
        return out
    }

    fun search(query: String): JSONObject {
        val o = call("/search?type=track,album,playlist,artist&limit=10&q=" + enc(query)) ?: JSONObject()
        fun list(kind: String, read: (JSONObject) -> JSONObject?) = JSONArray(items(o.optJSONObject(kind)).mapNotNull(read))
        return JSONObject().put("tracks", list("tracks", ::track)).put("artists", list("artists", ::card)).put("albums", list("albums", ::card)).put("playlists", list("playlists", ::card))
    }

    /** Titres d'une liste ou d'un album. */
    fun tracks(uri: String): JSONArray {
        val (kind, id) = URI_.matchEntire(uri)?.destructured ?: throw TvException("Lien Spotify inconnu.")
        if (uri == LIKED) return JSONArray(items(call("/me/tracks?limit=50")).mapNotNull { it.optJSONObject("track")?.let(::track) })
        return when (kind) {
            "playlist" -> JSONArray(items(call("/playlists/$id/items?limit=50")).mapNotNull { e -> (e.optJSONObject("item") ?: e.optJSONObject("track"))?.let(::track) })
            "album" -> JSONArray(items(call("/albums/$id/tracks?limit=50")).mapNotNull(::track))
            else -> throw TvException("Cette page n'a pas de liste de titres.")
        }
    }

    fun state(): JSONObject {
        val o = call("/me/player") ?: return JSONObject().put("playing", false)
        val item = o.optJSONObject("item")
        return JSONObject().put("playing", o.optBoolean("is_playing")).put("progress", o.optLong("progress_ms")).put("shuffle", o.optBoolean("shuffle_state"))
            .put("repeat", o.optString("repeat_state")).put("context", o.optJSONObject("context")?.optString("uri").orEmpty())
            .put("device", o.optJSONObject("device")?.optString("name").orEmpty()).put("type", o.optJSONObject("device")?.optString("type").orEmpty()).put("volume", o.optJSONObject("device")?.optInt("volume_percent", -1) ?: -1)
            .put("track", item?.let(::track) ?: JSONObject.NULL)
    }

    fun devices(): List<JSONObject> = call("/me/player/devices")?.optJSONArray("devices")?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
        .filter { !it.optBoolean("is_restricted") && it.optString("id").length > 4 }
        .map { JSONObject().put("id", it.getString("id")).put("name", it.optString("name")).put("type", it.optString("type")).put("active", it.optBoolean("is_active")) }

    /** Appareil choisi par la personne, sinon cette TV, sinon celui qui joue déjà. */
    fun device(chosen: String, tv: String, phone: Boolean = false): JSONObject? {
        val all = devices()
        // Sur le téléphone : ce qui joue déjà, sinon l'appareil choisi, sinon ce téléphone.
        if (phone) return all.firstOrNull { it.getBoolean("active") } ?: all.firstOrNull { chosen.isNotEmpty() && it.getString("name") == chosen } ?: all.firstOrNull { it.getString("name").equals(tv, true) } ?: all.firstOrNull { it.getString("type") == "Smartphone" }
        return all.firstOrNull { chosen.isNotEmpty() && it.getString("name") == chosen }
            ?: all.firstOrNull { it.getString("name").equals(tv, true) && it.getString("type") in setOf("TV", "CAST_VIDEO") }
            ?: all.firstOrNull { it.getBoolean("active") } ?: all.firstOrNull { it.getString("type") == "TV" }
    }

    fun play(device: String, context: String, uris: List<String>, offset: String, shuffle: Boolean?) {
        if (shuffle != null) try { call("/me/player/shuffle?state=$shuffle&device_id=" + enc(device), "PUT") } catch (_: NoDevice) {} // refusé tant que rien ne joue
        val body = JSONObject()
        if (context.isNotEmpty() && context != LIKED) body.put("context_uri", context) else if (uris.isNotEmpty()) body.put("uris", JSONArray(uris.take(100))).also { plan = uris.take(100) }
        if (offset.isNotEmpty()) body.put("offset", JSONObject().put("uri", offset))
        call("/me/player/play" + if (device.isEmpty()) "" else "?device_id=" + enc(device), "PUT", body)
    }

    // ---- La file d'attente

    /** Une suite telle qu'on l'a montrée : le titre en cours, les titres affichés, et tous ceux qui viennent derrière. */
    private class Ahead(val id: Int, val current: String, val shown: List<String>, val tail: List<String>)
    private val aheads = ArrayDeque<Ahead>()
    private var turn = 0
    /** Dernière liste envoyée titre par titre : Spotify n'en annonce que le début, et ne la garde dans aucune playlist. */
    @Volatile private var plan = emptyList<String>()
    /** Titres déjà vus, pour nommer ceux que Spotify n'annonce pas encore. */
    private val faces = object : LinkedHashMap<String, JSONObject>(64, .75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 800 }
    private class Whole(val context: String, val uris: List<String>, val complete: Boolean, val at: Long)
    @Volatile private var whole: Whole? = null

    private val liked = { context: String -> context == LIKED || context.endsWith(":collection") }

    /** Les titres de la playlist, de l'album ou des titres likés, dans l'ordre, au moins jusqu'à une centaine après [current]. */
    private fun everything(context: String, current: String): List<String> {
        val (kind, id) = URI_.matchEntire(context)?.destructured ?: if (liked(context)) URI_.matchEntire(LIKED)!!.destructured else return emptyList()
        val path = when { liked(context) -> "/me/tracks"; kind == "playlist" -> "/playlists/$id/items"; kind == "album" -> "/albums/$id/tracks"; else -> return emptyList() }
        val enough = { l: List<String> -> l.indexOf(current).let { it >= 0 && l.size - it > AHEAD } }
        whole?.let { if (it.context == context && now() - it.at < 300_000 && (it.complete || enough(it.uris))) return it.uris }
        val out = ArrayList<String>(); var complete = false
        for (page in 0 until 20) {
            val o = call("$path?limit=50&offset=${page * 50}")
            val raw = items(o)
            for (e in raw) (if (kind == "album") e else e.optJSONObject("item") ?: e.optJSONObject("track"))?.let(::track)?.let { out += it.getString("uri"); face(it) }
            if (raw.size < 50 || page == 19) { complete = true; break }
            if (enough(out)) break
        }
        whole = Whole(context, out, complete, now())
        return out
    }
    private fun face(t: JSONObject) = synchronized(faces) { val old = faces[t.getString("uri")]; if (old == null || old.getString("image").isEmpty()) faces[t.getString("uri")] = t }

    /**
     * Ce qui joue et ce qui suit. Spotify n'annonce qu'une vingtaine de titres : la fin de la playlist, ou de la liste envoyée d'ici, les complète.
     * « id » désigne cette suite pour [arrange] ; « more » compte les titres qui viennent encore derrière ceux de « items ».
     */
    fun queue(): JSONObject {
        val o = call("/me/player/queue") ?: return JSONObject().put("items", JSONArray())
        val s = state()
        val now = (o.optJSONObject("currently_playing")?.let(::track) ?: s.optJSONObject("track"))?.also(::face)
        val next = o.optJSONArray("queue")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::track) } }.orEmpty()
        val current = now?.optString("uri").orEmpty()
        // Quand rien ne suit, Spotify répète le titre en cours.
        val real = (if (next.all { it.getString("uri") == current }) emptyList() else next).onEach(::face)
        val context = s.optString("context"); val shuffled = s.optBoolean("shuffle"); val told = real.map { it.getString("uri") }
        val source = if (context.isEmpty()) plan else try { everything(context, current) } catch (_: TvException) { emptyList() }
        val tail = if (shuffled && context.isNotEmpty()) (source - told.toSet() - current).shuffled() else after(source, current, told)
        // En lecture aléatoire, seul Spotify connaît l'ordre des suivants : on ne montre que ce qu'il annonce.
        val more = if (shuffled) emptyList() else tail.take(maxOf(0, SHOWN - real.size)).map { u -> synchronized(faces) { faces[u] } }.takeWhile { it != null }.filterNotNull()
        val items = real + more
        val ahead = synchronized(aheads) { Ahead(++turn, current, items.map { it.getString("uri") }, tail.drop(more.size)).also { aheads.addLast(it); while (aheads.size > 6) aheads.removeFirst() } }
        return JSONObject().put("id", ahead.id).put("track", now ?: JSONObject.NULL).put("items", JSONArray(items)).put("more", ahead.tail.size).put("shuffle", shuffled)
    }

    /** Ce qui, dans [source], vient après le titre en cours et ceux déjà annoncés. Un titre ajouté à la main n'est pas à sa place dans [source] : il ne compte pas. */
    private fun after(source: List<String>, current: String, told: List<String>): List<String> {
        var at = source.indexOf(current)
        for (u in told) {
            if (at < 0) { at = source.indexOf(u); continue }
            for (k in at + 1..minOf(at + 6, source.lastIndex)) if (source[k] == u) { at = k; break } // Spotify saute les titres indisponibles
        }
        return if (at < 0) emptyList() else source.drop(at + 1)
    }

    fun add(uri: String) {
        if (!URI_.matches(uri)) throw TvException("Lien Spotify inconnu.")
        call("/me/player/queue?uri=" + enc(uri), "POST")
    }

    /**
     * Spotify sait ajouter à la suite, mais pas la réordonner : on relance la lecture au même endroit avec la nouvelle suite, puis tout ce qui venait derrière.
     * [id] : la suite que la personne a modifiée. [jump] : le premier titre démarre tout de suite.
     */
    fun arrange(uris: List<String>, id: Int, jump: Boolean) {
        var wanted = uris.filter(URI_::matches)
        if (jump && wanted.isEmpty()) throw TvException("Lien Spotify inconnu.")
        if (synchronized(aheads) { aheads.isEmpty() }) queue()
        val from = synchronized(aheads) { aheads.firstOrNull { it.id == id } ?: aheads.last() }
        var s = state()
        val current = s.optJSONObject("track")?.getString("uri") ?: throw TvException("Aucune musique n'est en cours.")
        if (current != from.current) {
            // La musique a avancé pendant les réglages. Si elle joue tout autre chose, cette suite n'a plus de sens.
            if (current !in from.shown && current !in wanted) throw TvException("La musique a changé entre-temps. Rouvre la suite.")
            if (!jump) wanted = wanted.drop(wanted.indexOf(current) + 1)
        }
        val context = s.optString("context")
        // Aller à un titre plus loin dans la playlist, sans rien changer : Spotify sait le faire, et garde la playlist.
        if (jump && !s.optBoolean("shuffle") && uris == from.shown.takeLast(uris.size) && everythingHas(context, uris[0])) return play("", context, emptyList(), uris[0], null)
        val list = (if (jump) emptyList() else listOf(current)) + wanted + from.tail
        if (s.optBoolean("shuffle")) call("/me/player/shuffle?state=false", "PUT") // sinon Spotify mélangerait l'ordre choisi
        s = state(); val asked = now()
        fun send(l: List<String>) = call("/me/player/play", "PUT", JSONObject().put("uris", JSONArray(l)).put("position_ms", if (jump) 0 else s.optLong("progress") + if (s.optBoolean("playing")) now() - asked else 0))
        val sent = list.take(LONGEST)
        plan = try { send(sent); sent } catch (e: TvException) { if (sent.size <= 100) throw e; send(sent.take(100)); sent.take(100) }
        if (!jump && !s.optBoolean("playing")) call("/me/player/pause", "PUT")
    }
    private fun everythingHas(context: String, uri: String) = Regex("spotify:(playlist|album):.+").matches(context) && try { uri in everything(context, uri) } catch (_: TvException) { false }

    fun command(action: String) {
        when (action) {
            "pause" -> call("/me/player/pause", "PUT")
            "resume" -> call("/me/player/play", "PUT")
            "next", "previous" -> call("/me/player/$action", "POST")
            "shuffle-on", "shuffle-off" -> call("/me/player/shuffle?state=${action == "shuffle-on"}", "PUT")
            "repeat-context", "repeat-track", "repeat-off" -> call("/me/player/repeat?state=${action.removePrefix("repeat-")}", "PUT")
            else -> action.removePrefix("seek:").toLongOrNull()?.takeIf { action.startsWith("seek:") && it >= 0 }?.let { call("/me/player/seek?position_ms=$it", "PUT") } ?: if (!action.startsWith("seek:")) throw TvException("Commande inconnue.") else Unit
        }
    }

    fun move(device: String) { call("/me/player", "PUT", JSONObject().put("device_ids", JSONArray().put(device)).put("play", true)) }

    private fun images(o: JSONObject?): Pair<String, String> {
        val a = o?.optJSONArray("images")
        val all = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject).filter { it.optString("url").startsWith("https://") }
        if (all.isEmpty()) return "" to ""
        val big = all.firstOrNull { it.optInt("width") in 250..700 } ?: all.first()
        return big.getString("url") to (all.lastOrNull { it.optInt("width") in 1..100 } ?: all.last()).getString("url")
    }

    private fun names(a: JSONArray?) = if (a == null) "" else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") }.joinToString()

    /** Album, liste ou artiste. */
    private fun card(o: JSONObject): JSONObject? {
        val uri = o.optString("uri")
        if (!URI_.matches(uri)) return null
        val (image, tiny) = images(o)
        val detail = when (o.optString("type")) {
            "playlist" -> o.optJSONObject("owner")?.optString("display_name")?.let { "Playlist de $it" } ?: "Playlist"
            "artist" -> "Artiste"
            else -> names(o.optJSONArray("artists"))
        }
        return JSONObject().put("uri", uri).put("kind", o.optString("type")).put("title", o.optString("name")).put("detail", detail).put("image", image).put("tiny", tiny)
    }

    private fun track(o: JSONObject): JSONObject? {
        val uri = o.optString("uri")
        if (!URI_.matches(uri)) return null
        val album = o.optJSONObject("album") ?: o.optJSONObject("show")
        val (image, tiny) = images(album)
        return JSONObject().put("uri", uri).put("kind", "track").put("title", o.optString("name")).put("detail", names(o.optJSONArray("artists")).ifEmpty { album?.optString("name").orEmpty() })
            .put("album", album?.optString("name").orEmpty()).put("duration", o.optLong("duration_ms")).put("image", image).put("tiny", tiny)
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun form(vararg f: Pair<String, String>) = f.joinToString("&") { "${it.first}=${enc(it.second)}" }
    private fun random() = base64url(ByteArray(48).also(SecureRandom()::nextBytes))
    private fun base64url(b: ByteArray) = encode64(b).replace('+', '-').replace('/', '_').trimEnd('=')

    companion object {
        const val REDIRECT = "http://127.0.0.1:8899/zappette"
        /** Titres montrés dans « À suivre », et titres qu'on veut connaître après celui qui joue. */
        private const val SHOWN = 60
        private const val AHEAD = 300
        /** Plus longue liste envoyée d'un coup à Spotify. */
        private const val LONGEST = 300
        const val LIKED = "spotify:collection:tracks"
        private const val REFRESH = "spotify.refresh"
        private const val PENDING = "spotify.pending"
        private const val SCOPES = "playlist-read-private playlist-read-collaborative user-library-read user-read-recently-played user-top-read user-read-playback-state user-modify-playback-state user-read-currently-playing"
        private val URI_ = Regex("spotify:(track|album|playlist|artist|episode|show|collection):([A-Za-z0-9]+)")
    }
}
