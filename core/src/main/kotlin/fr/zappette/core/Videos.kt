package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService

/**
 * YouTube sans compte ni clé : pages publiques pour chercher et proposer, flux RSS pour les chaînes suivies.
 * Google ne donne à aucune appli l'historique ni les recommandations d'un compte : ce qui est commencé, suivi ou gardé l'est ici.
 */
class Videos(private val store: Store, private val work: ExecutorService, private val base: String = "https://www.youtube.com", /** Vrai sur le téléphone : ce qu'il change est noté, pour que la TV le fasse aussi à la prochaine rencontre. */
    private val journal: Boolean = false, private val now: () -> Long = System::currentTimeMillis) {

    private fun note(what: String, fill: JSONObject.() -> Unit) { if (journal) save(TODO, (list(TODO) + JSONObject().put("op", what).put("when", now()).apply(fill)).takeLast(300)) }
    /** Changements que la TV ne connaît pas encore. */
    fun todo(): JSONArray = JSONArray(list(TODO))
    fun export(): JSONObject = JSONObject().put("history", JSONArray(list(HISTORY))).put("channels", JSONArray(list(CHANNELS))).put("lists", JSONArray(list(LISTS)))

    private fun mark(o: JSONObject) = o.optString("op") + o.optLong("when") + (o.optJSONObject("video")?.optString("id") ?: o.optString("id")) + o.optString("list")

    /** Reprend l'état de la TV, qui vient de faire les changements [sent]. Ceux faits entre-temps sont refaits par-dessus. */
    @Synchronized
    fun adopt(o: JSONObject, sent: JSONArray) {
        val done = sent.items().map(::mark).toSet()
        val rest = list(TODO).filter { mark(it) !in done }
        for ((name, key) in listOf("history" to HISTORY, "channels" to CHANNELS, "lists" to LISTS)) o.optJSONArray(name)?.let { save(key, it.items()) }
        repeatAll(JSONArray(rest)); save(TODO, rest)
    }

    /** Refait ici ce qu'un autre appareil a fait de son côté. Chaque changement dit son résultat, pas « l'inverse de maintenant ». */
    @Synchronized
    fun repeatAll(ops: JSONArray) = ops.items().take(300).forEach { o ->
        try {
            when (o.optString("op")) {
                "seen" -> { val v = clean(o.getJSONObject("video")); if ((list(HISTORY).firstOrNull { it.getString("id") == v.getString("id") }?.optLong("when") ?: 0) < o.getLong("when")) put(v, o.getDouble("at"), o.getDouble("duration"), o.getLong("when")) }
                "keep" -> { val v = clean(o.getJSONObject("video")); val l = lists().firstOrNull { it.getString("id") == o.getString("list") }; if (l != null && l.has("videos") && (l.getJSONArray("videos").items().any { it.getString("id") == v.getString("id") }) != o.getBoolean("on")) turn(v, o.getString("list")) }
                "follow" -> if (list(CHANNELS).any { it.getString("id") == o.getString("id") } != o.getBoolean("on")) toggle(o.getString("id"), o.getString("name"))
            }
        } catch (_: JSONException) {} catch (_: TvException) {}
    }

    // ---- Ce que la TV retient

    private fun list(key: String): List<JSONObject> = try { store.get(key)?.let { JSONArray(it).items() } } catch (_: JSONException) { null }.orEmpty()
    private fun save(key: String, items: List<JSONObject>) = store.put(key, if (items.isEmpty()) null else JSONArray(items).toString())

    /** Seuls ces champs sont gardés, quoi que la page envoie. */
    private fun clean(v: JSONObject): JSONObject {
        if (!ID.matches(v.optString("id"))) throw TvException("Cette vidéo n'est pas reconnue.")
        return video(v.getString("id"), v.optString("title").take(200), v.optString("channel").take(80), v.optString("channelId").takeIf(CHANNEL::matches).orEmpty(), v.optString("length").take(12), v.optString("info").take(80))
    }

    /** Position dans une vidéo. En dessous de 5 %, elle n'est pas commencée ; au-delà de 94 %, elle est finie. */
    @Synchronized
    fun watched(v: JSONObject, at: Double, duration: Double) {
        if (duration <= 0) return
        val when_ = now()
        put(v, at, duration, when_)
        if (journal) save(TODO, list(TODO).filter { it.optString("op") != "seen" || it.optJSONObject("video")?.optString("id") != v.optString("id") }) // seule la dernière position compte
        note("seen") { put("video", clean(v)).put("at", at).put("duration", duration) }
    }

    private fun put(v: JSONObject, at: Double, duration: Double, time: Long) {
        val part = (at / duration).coerceIn(0.0, 1.0)
        val seen = clean(v).put("part", Math.round(part * 1000) / 1000.0).put("at", if (part > .94) 0 else at.toInt()).put("when", time)
        save(HISTORY, (listOf(seen) + list(HISTORY).filter { it.getString("id") != seen.getString("id") }).sortedByDescending { it.optLong("when") }.take(120))
    }

    @Synchronized
    fun forget(id: String) = save(HISTORY, list(HISTORY).filter { it.getString("id") != id })

    private fun started() = list(HISTORY).filter { it.optDouble("part") in .02..(.94) && it.optInt("at") > 10 }

    /** Vrai si la chaîne est maintenant suivie. */
    @Synchronized
    fun follow(id: String, name: String): Boolean = toggle(id, name).also { on -> note("follow") { put("id", id).put("name", name).put("on", on) } }

    private fun toggle(id: String, name: String): Boolean {
        if (!CHANNEL.matches(id)) throw TvException("YouTube n'a pas donné l'identifiant de cette chaîne.")
        val all = list(CHANNELS)
        val rest = all.filter { it.getString("id") != id }
        val on = rest.size == all.size
        save(CHANNELS, if (on) (listOf(JSONObject().put("id", id).put("name", name.take(80))) + rest).take(40) else rest)
        return on
    }

    private fun lists(): List<JSONObject> = list(LISTS).let { l -> if (l.any { it.getString("id") == LATER }) l else listOf(JSONObject().put("id", LATER).put("name", "À regarder plus tard").put("videos", JSONArray())) + l }

    /** Ajoute la vidéo à une playlist de la TV, ou l'en retire. */
    @Synchronized
    fun keep(v: JSONObject, listId: String): String = turn(v, listId).also { said -> note("keep") { put("video", clean(v)).put("list", listId.ifEmpty { LATER }).put("on", said.startsWith("Ajoutée")) } }

    private fun turn(v: JSONObject, listId: String): String {
        val wanted = listId.ifEmpty { LATER }
        val item = clean(v)
        var said = ""
        val all = lists().map { l ->
            if (l.getString("id") != wanted || !l.has("videos")) return@map l
            val videos = l.getJSONArray("videos").items()
            val rest = videos.filter { it.getString("id") != item.getString("id") }
            said = if (rest.size == videos.size) "Ajoutée à « ${l.getString("name")} »." else "Retirée de « ${l.getString("name")} »."
            l.put("videos", JSONArray(if (rest.size == videos.size) (rest + item).takeLast(200) else rest))
        }
        if (said.isEmpty()) throw TvException("Cette playlist n'existe plus.")
        save(LISTS, all)
        return said
    }

    @Synchronized
    fun create(name: String): String {
        val title = name.trim().take(60).ifEmpty { throw TvException("Donne un nom à la playlist.") }
        val id = "l" + now()
        save(LISTS, lists() + JSONObject().put("id", id).put("name", title).put("videos", JSONArray()))
        return id
    }

    @Synchronized
    fun remove(id: String) = save(LISTS, lists().filter { it.getString("id") != id })

    /** Adresse copiée depuis YouTube : une playlist, une chaîne ou une vidéo. */
    fun add(text: String): String {
        val link = text.trim()
        Regex("[?&]list=((?:PL|UU|OL|FL)[\\w-]{10,60})").find(link)?.groupValues?.get(1)?.let { id ->
            val (name, items) = playlist(id)
            if (items.isEmpty()) throw TvException("Cette playlist est vide ou privée. Règle-la sur « Non répertoriée » dans YouTube.")
            synchronized(this) { save(LISTS, lists().filter { it.getString("id") != id } + JSONObject().put("id", id).put("name", name).put("image", thumb(items[0].getString("id"))).put("count", items.size)) }
            return "Playlist « $name » ajoutée : ${items.size} vidéos."
        }
        Regex("(?:youtu\\.be/|[?&]v=|/shorts/|/live/)([\\w-]{11})").find(link)?.groupValues?.get(1)?.let { id ->
            val about = try { JSONObject(page("$base/oembed?format=json&url=" + enc("https://www.youtube.com/watch?v=$id"))) } catch (_: JSONException) { throw TvException("YouTube ne connaît pas cette vidéo.") }
            val v = video(id, about.optString("title").ifEmpty { "Vidéo ajoutée" }, about.optString("author_name"), "", "", "")
            if (lists().first { it.getString("id") == LATER }.getJSONArray("videos").items().none { it.getString("id") == id }) keep(v, LATER)
            return "« ${v.getString("title")} » ajoutée à « À regarder plus tard »."
        }
        Regex("youtube\\.com/(@[\\w.-]{3,40}|channel/UC[\\w-]{22})").find(link)?.groupValues?.get(1)?.let { path ->
            val page = page("$base/$path?hl=fr")
            val id = Regex("\"externalId\":\"(UC[\\w-]{22})\"").find(page)?.groupValues?.get(1) ?: throw TvException("Je ne trouve pas cette chaîne.")
            val name = Regex("<meta property=\"og:title\" content=\"([^\"]*)\"").find(page)?.groupValues?.get(1)?.let(::plain) ?: path.removePrefix("@")
            if (list(CHANNELS).none { it.getString("id") == id }) follow(id, name)
            return "Chaîne « $name » suivie."
        }
        throw TvException("Colle l'adresse d'une playlist, d'une chaîne ou d'une vidéo YouTube.")
    }

    // ---- Page d'accueil

    /** Ce que la TV sait sans Internet : affiché tout de suite. */
    fun mine(): JSONObject = JSONObject().put("resume", JSONArray(started().take(20))).put("channels", JSONArray(list(CHANNELS)))
        .put("lists", JSONArray(lists().map { l ->
            val v = l.optJSONArray("videos")
            JSONObject().put("id", l.getString("id")).put("name", l.getString("name")).put("count", v?.length() ?: l.optInt("count"))
                .put("image", v?.let { if (it.length() > 0) thumb(it.getJSONObject(it.length() - 1).getString("id")) else "" } ?: l.optString("image"))
                .put("own", v != null).put("ids", JSONArray(v?.items().orEmpty().map { it.getString("id") }))
        }))

    /** Propositions : nouveautés des chaînes suivies, suites de ce qui a été regardé, puis quelques thèmes. */
    fun ideas(): JSONObject {
        val history = list(HISTORY)
        val seen = history.filter { it.optDouble("part") > .5 }.map { it.getString("id") }.toSet()
        val jobs = ArrayList<Pair<String, Callable<List<JSONObject>>>>()
        val followed = list(CHANNELS)
        if (followed.isNotEmpty()) jobs += "Nouveautés de tes chaînes" to Callable {
            all(followed.take(20).map { c -> Callable { feed(c.getString("id")) } }).mapNotNull { it.getOrNull() }.flatten().sortedByDescending { it.optLong("published") }.take(24)
        }
        for (h in history.filter { it.optDouble("part") > .1 }.distinctBy { it.optString("channel") }.take(3)) jobs += "Parce que tu as regardé « ${h.getString("title").let { if (it.length > 46) it.take(44).trim() + "…" else it }} »" to Callable { related(h.getString("id"), h.getString("title"), h.optString("channel")) }
        val themes = if (history.size < 3) THEMES else THEMES.take(2)
        for ((name, words) in themes) jobs += name to Callable { search(words) }
        val done = all(jobs.map { it.second })
        if (done.none { it.isSuccess }) throw done.first().exceptionOrNull() as? TvException ?: TvException("YouTube ne répond pas pour le moment.")
        val shown = HashSet<String>()
        val rows = JSONArray()
        jobs.forEachIndexed { i, (title, _) ->
            val items = done[i].getOrNull().orEmpty().filter { it.getString("id") !in seen && shown.add(it.getString("id")) }.take(20)
            if (items.size >= 2) rows.put(JSONObject().put("title", title).put("items", JSONArray(items)))
        }
        if (rows.length() == 0) throw TvException("YouTube n'a rien proposé de lisible. Sa page a peut-être changé.")
        return JSONObject().put("rows", rows)
    }

    /** Contenu d'une playlist, de la TV ou de YouTube. */
    fun content(id: String): JSONObject {
        val l = lists().firstOrNull { it.getString("id") == id }
        val (name, items) = if (l != null && l.has("videos")) l.getString("name") to l.getJSONArray("videos").items().reversed() else playlist(id).let { (l?.getString("name") ?: it.first) to it.second }
        return JSONObject().put("id", id).put("name", name).put("own", l?.has("videos") == true).put("items", JSONArray(withPart(items)))
    }

    fun channel(id: String): List<JSONObject> = withPart(feed(id))

    /** Barre de progression sur ce qui a déjà été commencé. */
    private fun withPart(items: List<JSONObject>): List<JSONObject> { val h = list(HISTORY).associateBy { it.getString("id") }; return items.onEach { v -> h[v.getString("id")]?.let { v.put("part", it.optDouble("part")).put("at", it.optInt("at")) } } }

    /** Position où reprendre, et si la vidéo est déjà gardée ou sa chaîne suivie. */
    fun about(id: String, channelId: String): JSONObject = JSONObject().put("at", list(HISTORY).firstOrNull { it.getString("id") == id }?.optInt("at") ?: 0)
        .put("kept", lists().any { l -> l.getString("id") == LATER && l.getJSONArray("videos").items().any { it.getString("id") == id } }).put("followed", list(CHANNELS).any { it.getString("id") == channelId })

    // ---- Lecture des pages de YouTube

    /** Une vidéo reçue d'un autre appareil : seuls les champs connus passent, avec l'endroit où elle s'était arrêtée ici. */
    fun received(v: JSONObject): JSONObject {
        val id = v.getString("id")
        if (!Regex("[\\w-]{11}").matches(id)) throw TvException("Cette vidéo n'est pas sur YouTube.")
        fun text(key: String) = v.optString(key).take(200)
        return withPart(listOf(video(id, text("title"), text("channel"), text("channelId"), text("length"), text("info")))).first()
    }

    fun search(query: String): List<JSONObject> = withPart(read(page("$base/results?hl=fr&search_query=" + enc(query))))

    /**
     * Clips probables d'un morceau, le meilleur d'abord. Le titre et l'artiste doivent s'y retrouver ; reprises, karaokés et concerts sont écartés,
     * sauf si le morceau lui-même en est un. Vide si rien ne convient : mieux vaut une animation que le mauvais clip.
     */
    fun clips(title: String, artist: String, seconds: Int): List<JSONObject> = bestClips(title, artist, seconds, ::search)

    fun bestClips(title: String, artist: String, seconds: Int, search: (String) -> List<JSONObject>): List<JSONObject> {
        fun plain(text: String) = " " + java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim() + " "
        val song = title.replace(Regex("\\s*[(\\[](?:feat|ft|avec|with|from|bof|remaster|radio edit)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+-\\s+.*(?:remaster|version|edit|mix|live|mono|stereo).*$", RegexOption.IGNORE_CASE), "").trim().take(100)
        val singer = artist.split(", ", " & ", " feat").first().trim().take(60)
        if (plain(song).isBlank() || plain(singer).isBlank()) return emptyList()
        val whole = plain(title)
        fun score(v: JSONObject): Int {
            val name = plain(v.optString("title")); val channel = plain(v.optString("channel"))
            if (plain(song) !in name) return -9
            if (plain(singer) !in name && plain(singer).replace(" ", "") !in channel.replace(" ", "")) return -9
            var s = 3
            if (plain(singer).replace(" ", "") in channel.replace(" ", "")) s += 2 // la chaîne de l'artiste d'abord
            if (Regex(" (clip|music video|official video|video officielle) ").containsMatchIn(name)) s += 3
            if (Regex(" (audio|lyrics?|paroles|visuali[sz]er|pochette) ").containsMatchIn(name)) s -= 2
            for (m in Regex(" (live|concert|cover|reprise|karaoke|instrumental|reaction|tutorial|tuto|remix|8d|slowed|sped up|nightcore|piano|guitar|loop|1 hour|hours|teaser|making of|interview)(?= )").findAll(name)) if (" " + m.groupValues[1] + " " !in whole) s -= 5
            val length = v.optString("length").split(":").mapNotNull(String::toIntOrNull).fold(0) { sum, n -> sum * 60 + n }
            if (length == 0) s -= 4 else if (seconds > 0) s += when (kotlin.math.abs(length - seconds)) { in 0..12 -> 2; in 13..45 -> 1; in 46..100 -> 0; else -> -4 }
            return s
        }
        return search("$singer $song clip officiel").map { it to score(it) }.filter { it.second >= 3 }.sortedByDescending { it.second }.take(3).map { it.first }
    }

    /** Suites d'une vidéo. Si YouTube refuse sa page (il réclame parfois une vérification), une recherche sur le même sujet la remplace. */
    fun related(id: String, title: String, channel: String): List<JSONObject> {
        val found = try { read(page("$base/watch?hl=fr&v=$id")) } catch (_: TvException) { emptyList() }
        return withPart(found.ifEmpty { search(listOf(title.take(80), channel).filter(String::isNotEmpty).joinToString(" ")) }.filter { it.getString("id") != id })
    }

    /** Tout ce qu'il faut sous une vidéo en lecture : ses chapitres, la suite, et si elle est gardée ou sa chaîne suivie. Une page illisible laisse seulement la suite trouvée par recherche. */
    fun around(id: String, title: String, channel: String, channelId: String): JSONObject {
        val html = try { page("$base/watch?hl=fr&v=$id") } catch (_: TvException) { "" }
        val found = try { read(html) } catch (_: TvException) { emptyList() }
        val items = found.ifEmpty { try { search(listOf(title.take(80), channel).filter(String::isNotEmpty).joinToString(" ")) } catch (_: TvException) { emptyList() } }.filter { it.getString("id") != id }
        val owner = channelId.ifEmpty { Regex("\"(?:externalChannelId|channelId)\":\"(UC[\\w-]{22})\"").find(html)?.groupValues?.get(1).orEmpty() }
        return about(id, owner).put("channelId", owner).put("chapters", JSONArray(chapters(html))).put("items", JSONArray(withPart(items.take(20))))
    }

    /** Chapitres écrits par l'auteur : un titre et son départ en secondes. */
    fun chapters(html: String): List<JSONObject> {
        val start = Regex("ytInitialData(?:\"\\])?\\s*=\\s*(?=\\{)").find(html)?.range?.last ?: return emptyList()
        val out = ArrayList<JSONObject>()
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> for (key in value.keys()) {
                    val o = value.opt(key)
                    if (key != "macroMarkersListItemRenderer" || o !is JSONObject) { walk(o); continue }
                    val time = words(o.optJSONObject("timeDescription"))
                    if (LENGTH.matches(time)) out += JSONObject().put("title", words(o.optJSONObject("title")).take(120)).put("at", time.split(':').fold(0) { sum, n -> sum * 60 + n.toInt() })
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
            }
        }
        try { walk(JSONTokener(html.substring(start + 1)).nextValue()) } catch (_: JSONException) { return emptyList() }
        return out.filter { it.getString("title").isNotEmpty() }.distinctBy { it.getInt("at") }.sortedBy { it.getInt("at") }.take(80).takeIf { it.size > 1 }.orEmpty()
    }

    private fun playlist(id: String): Pair<String, List<JSONObject>> {
        val html = page("$base/playlist?hl=fr&list=$id")
        return (Regex("<meta property=\"og:title\" content=\"([^\"]*)\"").find(html)?.groupValues?.get(1)?.let(::plain) ?: "Playlist") to read(html)
    }

    private fun feed(id: String): List<JSONObject> = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL).findAll(page("$base/feeds/videos.xml?channel_id=" + id)).mapNotNull { e ->
        fun tag(name: String) = Regex("<$name>([^<]*)</$name>").find(e.groupValues[1])?.groupValues?.get(1)?.let(::plain).orEmpty()
        val v = tag("yt:videoId").takeIf(ID::matches) ?: return@mapNotNull null
        if ("/shorts/" in e.groupValues[1]) return@mapNotNull null // vidéos verticales de quelques secondes, faites pour le téléphone
        val at = try { OffsetDateTime.parse(tag("published")).toInstant().toEpochMilli() } catch (_: java.time.DateTimeException) { 0L }
        video(v, tag("title"), tag("name"), id, "", ago(at)).put("published", at)
    }.toList()

    private fun ago(at: Long): String {
        val days = (now() - at) / 86_400_000
        return when { at == 0L -> ""; days < 1 -> "Aujourd'hui"; days < 2 -> "Hier"; days < 31 -> "Il y a $days jours"; days < 365 -> "Il y a ${days / 30} mois"; else -> "Il y a ${days / 365} an" + if (days >= 730) "s" else "" }
    }

    fun read(html: String): List<JSONObject> {
        val start = Regex("ytInitialData(?:\"\\])?\\s*=\\s*(?=\\{)").find(html)?.range?.last ?: throw TvException("YouTube a changé sa page. Ouvre l'appli YouTube en attendant.")
        val found = ArrayList<JSONObject>()
        try { collect(JSONTokener(html.substring(start + 1)).nextValue(), found) } catch (e: JSONException) { throw TvException("La réponse de YouTube est illisible.", e) }
        return found.distinctBy { it.getString("id") }.take(100)
    }

    private fun collect(value: Any?, found: MutableList<JSONObject>) {
        when (value) {
            is JSONObject -> for (key in value.keys()) {
                val o = value.opt(key)
                if (o is JSONObject && key in RENDERERS && ID.matches(o.optString("videoId"))) classic(o)?.let { found += it }
                else if (o is JSONObject && key == "lockupViewModel") { if (ID.matches(o.optString("contentId")) && "VIDEO" in o.optString("contentType", "VIDEO")) lockup(o)?.let { found += it } }
                else collect(o, found)
            }
            is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), found)
        }
    }

    private fun classic(o: JSONObject): JSONObject? {
        val title = words(o.optJSONObject("title")).ifEmpty { return null }
        val by = o.optJSONObject("ownerText") ?: o.optJSONObject("shortBylineText") ?: o.optJSONObject("longBylineText")
        val info = listOf(words(o.optJSONObject("shortViewCountText") ?: o.optJSONObject("viewCountText")), words(o.optJSONObject("publishedTimeText"))).filter(String::isNotEmpty).joinToString(", ")
        return video(o.getString("videoId"), title, words(by), first(by, CHANNEL).orEmpty(), words(o.optJSONObject("lengthText")).ifEmpty { "En direct" }, info)
    }

    private fun lockup(o: JSONObject): JSONObject? {
        val meta = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = meta.optJSONObject("title")?.optString("content").orEmpty().ifEmpty { return null }
        val rows = meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.items().orEmpty()
            .map { r -> r.optJSONArray("metadataParts")?.items().orEmpty().map { it.optJSONObject("text")?.optString("content").orEmpty() }.filter(String::isNotEmpty) }.filter { it.isNotEmpty() }
        val image = o.optJSONObject("contentImage")
        return video(o.getString("contentId"), title, rows.firstOrNull()?.firstOrNull().orEmpty(), first(meta, CHANNEL).orEmpty(), first(image, LENGTH).orEmpty().ifEmpty { "En direct" }, rows.drop(1).flatten().take(2).joinToString(", "))
    }

    /** Premier texte de cette forme, où qu'il soit dans la réponse. */
    private fun first(value: Any?, shape: Regex): String? = when (value) {
        is String -> value.takeIf(shape::matches)
        is JSONObject -> value.keys().asSequence().firstNotNullOfOrNull { first(value.opt(it), shape) }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { first(value.opt(it), shape) }
        else -> null
    }

    private fun words(o: JSONObject?): String = o?.optString("simpleText")?.ifEmpty { null } ?: o?.optJSONArray("runs")?.items()?.joinToString("") { it.optString("text") }.orEmpty()

    private fun page(address: String): String = try {
        val r = http(address, headers = mapOf("Cookie" to "SOCS=CAI"), max = 8 * 1024 * 1024) // refuse les cookies facultatifs, sans passer par la page de consentement
        if (r.status != 200) throw TvException(if (r.status == 404) "YouTube ne trouve pas cette page." else "YouTube ne répond pas pour le moment (erreur ${r.status}).")
        r.text
    } catch (e: IOException) { throw TvException("YouTube est inaccessible. Vérifie la connexion Internet.", e) }

    private fun <T> all(jobs: List<Callable<T>>): List<Result<T>> = jobs.map { work.submit(it) }.map { try { Result.success(it.get()) } catch (e: ExecutionException) { Result.failure(e.cause ?: e) } }

    companion object {
        const val LATER = "later"
        private const val HISTORY = "tv.videos.history"
        private const val CHANNELS = "tv.videos.channels"
        private const val LISTS = "tv.videos.lists"
        private const val TODO = "tv.videos.todo"
        private val ID = Regex("[\\w-]{11}")
        private val CHANNEL = Regex("UC[\\w-]{22}")
        private val LENGTH = Regex("\\d{1,2}(:\\d{2}){1,2}")
        private val RENDERERS = setOf("videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "playlistVideoRenderer")
        private val THEMES = listOf("Documentaires" to "documentaire complet français", "Musique en concert" to "concert live complet", "Bandes-annonces" to "bande annonce VF nouveau film", "Voyage en 4K" to "voyage 4K paysages")

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun thumb(id: String) = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        private fun plain(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        private fun video(id: String, title: String, channel: String, channelId: String, length: String, info: String) =
            JSONObject().put("id", id).put("title", title).put("channel", channel.trim().replace(Regex("\\s+"), " ")).put("channelId", channelId).put("length", length).put("info", info).put("image", thumb(id))
    }
}

fun JSONArray.items(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
