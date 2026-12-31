package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Films and series: posters, summaries and platforms where they can be watched in France. The data comes from TMDB, and the platforms
 * from JustWatch through TMDB. It takes a free key, which the person creates themselves.
 * Nothing here rents or buys: a rental is only mentioned.
 */
class Cinema(private val store: Store, private val base: String = "https://api.themoviedb.org/3", private val now: () -> Long = System::currentTimeMillis) {
    /** [tv] is the name Google TV gives the app. */
    enum class Service(val label: String, val tv: String, pattern: String) {
        NETFLIX("Netflix", "Netflix", "netflix.*"),
        PRIME("Prime Video", "Prime Video", "amazon prime video.*"),
        DISNEY("Disney+", "Disney+", "disney.*"),
        CANAL("Canal+", "CANAL+", "canal ?(\\+|plus).*"),
        MAX("HBO Max", "HBO Max", "(hbo )?max.*"),
        APPLE("Apple TV+", "Apple TV", "apple tv ?(\\+|plus)?"),
        PARAMOUNT("Paramount+", "Paramount+", "paramount.*");

        private val names = Regex(pattern, RegexOption.IGNORE_CASE)

        /** "Max Amazon Channel" is a paid Prime Video option, not the subscription itself. */
        fun covers(provider: String) = !provider.contains("channel", ignoreCase = true) && names.matches(provider.trim())

        companion object { fun of(key: String): Service? = values().firstOrNull { it.name == key } }
    }

    val hasKey: Boolean get() = store.getSecret(KEY) != null

    var services: List<Service>
        get() = store.get(SERVICES)?.let { saved -> saved.split(',').mapNotNull { Service.of(it) } } ?: listOf(Service.NETFLIX, Service.PRIME, Service.DISNEY)
        set(value) = store.put(SERVICES, value.joinToString(",") { it.name })

    /** Checks the key with TMDB before keeping it. Empty, it is erased. */
    fun saveKey(text: String) {
        val key = text.trim()
        if (key.isNotEmpty()) {
            if (!Regex("[0-9a-fA-F]{32}|eyJ[\\w.-]{40,600}").matches(key)) throw TvException("Ce n'est pas une clé TMDB. Copie la « clé d'API » (32 caractères) ou le « jeton d'accès en lecture ».")
            download("$base/configuration", key)
        }
        store.putSecret(KEY, key.ifEmpty { null })
        synchronized(cache) { cache.clear() }
    }

    // ---- What the person likes, has seen or keeps

    private class Mark(val kind: String, val id: Int, val title: String, val poster: String, val cover: String, val taste: String, val seen: Boolean, val kept: Boolean,
        /** When the person decided it, then when this device learned it. */
        val at: Long = 0, val into: Long = 0) {
        val empty get() = taste.isEmpty() && !seen && !kept
        fun same(o: Mark) = taste == o.taste && seen == o.seen && kept == o.kept
    }

    @Synchronized
    private fun marks(): List<Mark> = every().filter { !it.empty }

    /** Including withdrawn ratings, so that the other device withdraws them too. */
    private fun every(): List<Mark> = store.get(MARKS)?.let { saved ->
        JSONArray(saved).map { Mark(it.getString("kind"), it.getInt("id"), it.getString("title"), it.optString("poster"), it.optString("cover"), it.optString("taste"), it.optBoolean("seen"), it.optBoolean("kept"), it.optLong("at"), it.optLong("into")) }
    }.orEmpty()

    /** [what]: like, no, seen or keep. Liking and disliking exclude each other. */
    @Synchronized
    fun mark(a: JSONObject): String {
        val kind = kind(a.getString("kind"))
        val id = a.getInt("id")
        val title = a.getString("title").trim().take(200)
        val on = a.getBoolean("on")
        val all = every()
        val old = all.firstOrNull { it.kind == kind && it.id == id }
        var taste = old?.taste.orEmpty()
        var seen = old?.seen == true
        var kept = old?.kept == true
        val said = when (val what = a.getString("what")) {
            "like", "no" -> { taste = if (on) what else ""; if (!on) "C'est oublié." else if (what == "like") "Noté : tes idées en tiendront compte." else "Noté : tu ne le verras plus dans les idées." }
            "seen" -> { seen = on; if (on) "Noté comme déjà vu." else "Ce n'est plus noté comme vu." }
            "keep" -> { kept = on; if (on) "« $title » est gardé pour plus tard." else "« $title » est retiré de ta liste." }
            else -> Tools.bad("what")
        }
        val next = Mark(kind, id, title, a.optString("poster"), a.optString("cover"), taste, seen, kept, now(), after(all))
        save(listOf(next) + all.filter { it !== old })
        return said
    }

    private fun after(all: List<Mark>) = maxOf(now(), (all.maxOfOrNull { it.into } ?: 0) + 1)
    private fun json(l: List<Mark>) = l.toJson { put("kind", it.kind).put("id", it.id).put("title", it.title).put("poster", it.poster).put("cover", it.cover).put("taste", it.taste).put("seen", it.seen).put("kept", it.kept).put("at", it.at).put("into", it.into) }
    private fun save(l: List<Mark>) { store.put(MARKS, json(l.take(400)).toString()); last = l.maxOfOrNull { it.into } ?: 0 }

    /** Marker of the last rating learned here: the other device thus knows whether it is missing any. */
    val latest: Long get() = last.takeIf { it >= 0 } ?: synchronized(this) { (every().maxOfOrNull { it.into } ?: 0).also { last = it } }
    @Volatile private var last = -1L

    /** The ratings learned since [since], oldest first, and the marker to resume from. */
    @Synchronized
    fun changes(since: Long, max: Int): JSONObject {
        var all = every()
        if (all.any { it.into == 0L }) { // rated before the devices talked to each other
            var n = after(all) + all.size
            all = all.map { if (it.into > 0) it else Mark(it.kind, it.id, it.title, it.poster, it.cover, it.taste, it.seen, it.kept, it.at, n--) }; save(all)
        }
        val out = all.filter { it.into > since }.sortedBy { it.into }.take(max)
        return JSONObject().put("marks", json(out)).put("upTo", out.lastOrNull()?.into ?: since)
    }

    /** Takes in the other device's ratings: the latest wins. Returns those that changed here. */
    @Synchronized
    fun merge(theirs: JSONArray): List<JSONObject> {
        val all = every().toMutableList(); val done = ArrayList<JSONObject>()
        for (o in theirs.map { it }) {
            val kind = kind(o.getString("kind")); val id = o.getInt("id")
            fun picture(k: String) = o.optString(k).takeIf { it.startsWith("https://image.tmdb.org/") }.orEmpty()
            var new = Mark(kind, id, o.getString("title").take(200), picture("poster"), picture("cover"), o.optString("taste").takeIf { it == "like" || it == "no" }.orEmpty(), o.optBoolean("seen"), o.optBoolean("kept"), minOf(o.optLong("at"), now() + 60_000), after(all))
            val old = all.firstOrNull { it.kind == kind && it.id == id }
            if (old != null) {
                // Two ratings from before this version, without a date: they are merged.
                if (old.at == 0L && new.at == 0L) new = Mark(kind, id, old.title, old.poster, old.cover, old.taste.ifEmpty { new.taste }, old.seen || new.seen, old.kept || new.kept, 0, new.into)
                if (new.same(old) || new.at < old.at) continue
                all.remove(old)
            } else if (new.empty) continue
            all.add(0, new); done += o.put("kept", new.kept).put("was", old?.kept == true)
        }
        if (done.isNotEmpty()) save(all)
        return done
    }

    /** What it takes to find the same films elsewhere, key included: only leaves encrypted, to the person's TV. */
    fun share(): JSONObject? = store.getSecret(KEY)?.let { JSONObject().put("key", it).put("services", JSONArray(services.map { s -> s.name })).put("marks", JSONArray(store.get(MARKS) ?: "[]")) }

    /** Takes in what [share] gave. A rating given only here is kept. */
    @Synchronized
    fun adopt(a: JSONObject) {
        store.putSecret(KEY, a.getString("key"))
        services = a.getJSONArray("services").let { s -> (0 until s.length()).mapNotNull { Service.of(s.getString(it)) } }
        val theirs = a.getJSONArray("marks").map { it.apply { remove("into") } }
        val known = theirs.map { it.getString("kind") + it.getInt("id") }.toSet()
        val mine = store.get(MARKS)?.let { JSONArray(it).map { m -> m } }.orEmpty().filter { it.getString("kind") + it.getInt("id") !in known }
        store.put(MARKS, JSONArray((theirs + mine).take(400)).toString()); last = -1
        synchronized(cache) { cache.clear() }
    }

    /** A kept title, to show its poster where only its name is known. */
    fun kept(title: String): JSONObject? = marks().firstOrNull { it.kept && normalize(it.title) == normalize(title) }?.let(::card)

    private fun card(m: Mark) = JSONObject().put("kind", m.kind).put("id", m.id).put("title", m.title).put("poster", m.poster).put("cover", m.cover)

    /** What the AI must know to give advice, in one line. */
    fun context(): String {
        val marks = marks()
        fun titles(label: String, keep: (Mark) -> Boolean) = marks.filter(keep).take(8).joinToString { "« ${it.title} »" }.let { if (it.isEmpty()) "" else " $label : $it." }
        return "Abonnements : ${services.joinToString { it.label }.ifEmpty { "aucun" }}." + titles("A aimé") { it.taste == "like" } + titles("N'aime pas") { it.taste == "no" } + titles("Déjà vu") { it.seen }
    }

    // ---- Lists

    /** Home rows: ideas, then each subscription, the best rated and rentals. */
    fun home(kind: String): JSONObject {
        val kinds = if (kind.isEmpty()) KINDS else listOf(kind(kind))
        val mine = services
        val hidden = marks().filter { it.taste == "no" }.map { it.kind to it.id }.toSet()
        val rows = ArrayList<Pair<String, Callable<List<JSONObject>>>>()
        rows += FOR_YOU to Callable { forYou(kinds, mine) }
        for (service in mine) rows += service.name to Callable { mix(kinds.map { k -> discover(k, listOf(service), false, "", 1) }) }
        if (mine.isNotEmpty()) rows += "best" to Callable { mix(kinds.map { k -> discover(k, mine, false, "", 1, best = true) }) }
        if ("movie" in kinds) rows += "rent" to Callable { discover("movie", emptyList(), true, "", 1) }
        val done = parallel(rows.map { it.second })
        done.firstOrNull { it.isSuccess } ?: throw done.first().exceptionOrNull()!!
        val result = JSONArray()
        rows.forEachIndexed { i, (key, _) ->
            val items = done[i].getOrNull().orEmpty().filter { (it.getString("kind") to it.getInt("id")) !in hidden }
            if (items.isNotEmpty()) result.put(JSONObject().put("key", key).put("items", JSONArray(items)))
        }
        return JSONObject().put("rows", result).put("tuned", marks().any { it.taste == "like" || it.kept })
            .put("kept", marks().filter { it.kept }.take(30).let { list -> JSONArray(list.map(::card)) })
    }

    /**
     * Ideas to start tonight, included in a subscription and never seen, with their length. [turn] moves on through the list.
     * [late]: after 10 pm, an episode or a short film comes before a long film.
     */
    fun tonight(turn: Int, count: Int, late: Boolean): List<JSONObject> {
        val skip = marks().filter { it.taste == "no" || it.seen }.map { it.kind + it.id }.toSet()
        val kept = marks().filter { it.kept && !it.seen }.map { card(it).put("because", "") .put("saved", true) }
        val ideas = (kept.take(4) + forYou(KINDS, services)).filter { it.getString("kind") + it.getInt("id") !in skip }.distinctBy { it.getString("kind") + it.getInt("id") }.take(16)
        val full = parallel(ideas.map { i -> Callable { film(i.getString("kind"), i.getInt("id")).put("because", i.optString("because")).put("saved", i.optBoolean("saved")) } }).mapNotNull { it.getOrNull() }
            .filter { f -> f.getJSONArray("offers").map { it }.any { it.getBoolean("mine") } }
        if (full.isEmpty()) return emptyList()
        fun long(f: JSONObject) = f.getString("kind") == "movie" && f.optInt("minutes") > 115
        val ordered = if (late) full.sortedBy { if (long(it)) 1 else 0 } else full
        return (0 until minOf(count, ordered.size)).map { ordered[(turn * count + it) % ordered.size] }.distinctBy { it.getString("kind") + it.getInt("id") }
    }

    /** A page of a platform, a genre or rentals. */
    fun list(service: String, kind: String, genre: String, rent: Boolean, page: Int): JSONArray {
        val kinds = (if (kind.isEmpty()) KINDS else listOf(kind(kind))).filter { !rent || it == "movie" }
        val from = Service.of(service)?.let { listOf(it) } ?: if (rent) emptyList() else services
        val hidden = marks().filter { it.taste == "no" }.map { it.kind to it.id }.toSet()
        val pages = parallel(kinds.map { k -> Callable { discover(k, from, rent, genre, page.coerceIn(1, 50)) } })
        return JSONArray(mix(pages.map { it.getOrThrow() }).filter { (it.getString("kind") to it.getInt("id")) !in hidden })
    }

    fun search(query: String): JSONArray = JSONArray(items(get("/search/multi", "query" to query, "include_adult" to "false"), null).filter { it.getString("poster").isNotEmpty() })

    /**
     * Free search, as rows { title, items }: a title, or a person. "un film de Miyazaki" first gives Miyazaki's films,
     * "avec Omar Sy" those with Omar Sy in the cast.
     */
    fun look(query: String): JSONArray {
        val plain = query.trim().replace(VERB, "").trim()
        // "De battre mon cœur…" is a title: without the word film or série, only "avec" designates a person.
        val asked = ASKED.matchEntire(plain)?.takeIf { it.groupValues[1].isNotEmpty() || it.groupValues[2].equals("avec", true) }
        val words = (asked?.groupValues?.get(4) ?: plain).trim().trimEnd('?', '.', '!').trim().ifEmpty { throw TvException("Écris d'abord ce que tu cherches.") }
        val kind = when { asked == null -> ""; asked.groupValues[1].startsWith("s", true) -> "tv"; asked.groupValues[1].isNotEmpty() -> "movie"; else -> "" }
        val link = asked?.let { it.groupValues[2] + it.groupValues[3] }.orEmpty().lowercase()
        val found = get("/search/multi", "query" to words, "include_adult" to "false")
        val wanted = normalize(words)
        val all = found.getJSONArray("results").map { it }
        val person = all.firstOrNull { it.optString("media_type") == "person" && wanted in normalize(it.optString("name")) }?.takeIf { link.isNotEmpty() || it === all.first() }
        val rows = JSONArray()
        if (person != null) works(person.getInt("id"), if (link == "avec") "cast" else "crew", kind).takeIf { it.isNotEmpty() }?.let { rows.put(JSONObject().put("title", (if (link == "avec") "Avec " else "") + person.optString("name")).put("items", JSONArray(it))) }
        val titles = items(found, null).filter { it.getString("poster").isNotEmpty() && (kind.isEmpty() || it.getString("kind") == kind) }
        // A sentence aimed at a person must not bring back random titles, unless the person is unknown.
        if (titles.isNotEmpty() && (link.isEmpty() || rows.length() == 0)) rows.put(JSONObject().put("title", "Films et séries").put("items", JSONArray(titles)))
        return rows
    }

    /** A person's titles, best known first. [part]: what they directed (crew) or played in (cast), falling back to the other. */
    private fun works(id: Int, part: String, kind: String): List<JSONObject> {
        val credits = get("/person/$id", "append_to_response" to "combined_credits").optJSONObject("combined_credits") ?: return emptyList()
        fun of(key: String) = credits.optJSONArray(key)?.map { it }.orEmpty()
            .filter { it.optString("media_type") in KINDS && (kind.isEmpty() || it.optString("media_type") == kind) && it.optInt("vote_count") >= 20 }
            .filter { if (key == "crew") it.optString("job") in MAKERS else !SELF.containsMatchIn(text(it, "character")) }
            .sortedByDescending { it.optInt("vote_count") }.map { item(it, it.getString("media_type")) }.filter { it.getString("poster").isNotEmpty() }.distinctBy { it.getString("kind") + it.getInt("id") }.take(20)
        return of(part).ifEmpty { of(if (part == "crew") "cast" else "crew") }
    }

    /** A series' last and next episode, and the subscription that offers it. Dates are those of the first broadcast. */
    fun episodes(id: Int): JSONObject {
        val o = get("/tv/$id", "append_to_response" to "watch/providers")
        fun one(key: String) = o.optJSONObject(key)?.takeIf { text(it, "air_date").isNotEmpty() }?.let { JSONObject().put("date", text(it, "air_date")).put("season", it.optInt("season_number")).put("number", it.optInt("episode_number")).put("name", text(it, "name")) }
        val where = o.optJSONObject("watch/providers")?.let(::included).orEmpty()
        return JSONObject().put("last", one("last_episode_to_air") ?: JSONObject.NULL).put("next", one("next_episode_to_air") ?: JSONObject.NULL)
            .put("service", services.firstOrNull { s -> where.any { s.covers(it) } }?.label.orEmpty()).put("ended", o.optString("status") in setOf("Ended", "Canceled"))
    }

    /** One line per possible reading of the same title, longest first. Films and series mentioned in an answer: only an exact title is kept, "(2021)" helps choose the right version. */
    fun find(titles: List<String>): JSONArray {
        val found = parallel(titles.distinct().take(24).map { cited -> Callable { cited.split('\n').take(5).firstNotNullOfOrNull { one(it) } } }).mapNotNull { it.getOrNull() }
        return JSONArray(found.distinctBy { it.getString("kind") + it.getInt("id") }.take(10))
    }

    private fun one(cited: String): JSONObject? {
        val year = Regex("\\((\\d{4})\\)\\s*$").find(cited)?.groupValues?.get(1).orEmpty()
        val title = cited.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
        val wanted = normalize(title)
        if (wanted.length < 2) return null
        val all = items(get("/search/multi", "query" to title, "include_adult" to "false"), null)
        val same = all.filter { normalize(it.getString("title")) == wanted || normalize(it.getString("original")) == wanted }
        // A festival year and a release year often differ by one year.
        // A slightly different title ("Mission Impossible : …") passes if the year confirms it and they share a beginning or an end.
        val near = if (year.isEmpty() || wanted.length < 6) null else all.firstOrNull { it.getString("year") == year && listOf("title", "original").any { k -> normalize(it.getString(k)).let { n -> n.length >= 6 && (wanted in n || n in wanted) } } }
        return if (year.isEmpty()) same.firstOrNull() else same.firstOrNull { it.getString("year") == year } ?: same.firstOrNull { kotlin.math.abs((it.getString("year").toIntOrNull() ?: 0) - year.toInt()) <= 1 } ?: near
    }

    /** Ideas drawn from titles liked or kept. With none, the best loved of the subscriptions. */
    private fun forYou(kinds: List<String>, mine: List<Service>): List<JSONObject> {
        val marks = marks()
        val seeds = marks.filter { (it.taste == "like" || it.kept && it.taste != "no") && it.kind in kinds }.take(6)
        val known = marks.filter { it.seen || it.taste.isNotEmpty() || it.kept }.map { it.kind + it.id }.toSet()
        fun popular() = mix(kinds.map { k -> discover(k, mine, false, "", 1, liked = true) }).filter { it.getString("kind") + it.getInt("id") !in known }.take(12)
        if (seeds.isEmpty()) return popular()
        val scores = LinkedHashMap<String, Double>()
        val ideas = HashMap<String, JSONObject>()
        parallel(seeds.map { s -> Callable { items(get("/${s.kind}/${s.id}/recommendations"), s.kind) } }).forEachIndexed { i, answer ->
            answer.getOrNull().orEmpty().forEachIndexed { rank, item ->
                val key = item.getString("kind") + item.getInt("id")
                if (key !in known && item.getString("poster").isNotEmpty()) {
                    scores[key] = (scores[key] ?: 0.0) + 1.0 / (rank + 4)
                    if (key !in ideas) ideas[key] = item.put("because", seeds[i].title)
                }
            }
        }
        val best = scores.entries.sortedByDescending { it.value }.take(18).map { ideas.getValue(it.key) }
        val where = parallel(best.map { item -> Callable { included(get("/${item.getString("kind")}/${item.getInt("id")}/watch/providers")) } })
        val watchable = best.filterIndexed { i, item ->
            val service = mine.firstOrNull { s -> where[i].getOrNull().orEmpty().any { s.covers(it) } }
            if (service != null) item.put("service", service.label)
            service != null
        }
        return if (watchable.size >= 4) watchable.take(12) else (watchable + popular()).distinctBy { it.getString("kind") + it.getInt("id") }.take(12)
    }

    private fun included(answer: JSONObject): List<String> {
        val here = answer.optJSONObject("results")?.optJSONObject(REGION) ?: return emptyList()
        return listOf("flatrate", "free", "ads").flatMap { how -> here.optJSONArray(how)?.map { it.optString("provider_name") }.orEmpty() }
    }

    private fun discover(kind: String, from: List<Service>, rent: Boolean, genre: String, page: Int, best: Boolean = false, liked: Boolean = false): List<JSONObject> {
        val wanted = ArrayList<Pair<String, String>>()
        wanted += "watch_region" to REGION
        wanted += "with_watch_monetization_types" to if (rent) "rent" else "flatrate|free|ads"
        if (from.isNotEmpty()) {
            val ids = providers(kind).filter { p -> from.any { it.covers(p.second) } }.map { it.first }
            if (ids.isEmpty()) return emptyList()
            wanted += "with_watch_providers" to ids.joinToString("|")
        }
        if (genre.isNotEmpty()) {
            val (movie, tv) = GENRES[genre] ?: Tools.bad("genre")
            val id = if (kind == "movie") movie else tv
            if (id == 0) return emptyList()
            wanted += "with_genres" to id.toString()
        }
        wanted += "sort_by" to if (best) "vote_average.desc" else "popularity.desc"
        if (best) wanted += "vote_count.gte" to if (kind == "movie") "2000" else "600"
        if (liked) { wanted += "vote_count.gte" to "300"; wanted += "vote_average.gte" to "7.2" }
        wanted += "include_adult" to "false"
        wanted += "page" to page.toString()
        val label = from.singleOrNull()?.label.orEmpty()
        return items(get("/discover/$kind", *wanted.toTypedArray()), kind).filter { it.getString("poster").isNotEmpty() }.onEach { if (label.isNotEmpty()) it.put("service", label) }
    }

    private fun providers(kind: String): List<Pair<Int, String>> =
        get("/watch/providers/$kind", "watch_region" to REGION).getJSONArray("results").map { it.getInt("provider_id") to it.getString("provider_name") }

    private fun items(answer: JSONObject, kind: String?): List<JSONObject> = answer.getJSONArray("results").map { it }
        .filter { kind != null || it.optString("media_type") in KINDS }.map { item(it, kind ?: it.getString("media_type")) }

    private fun item(o: JSONObject, kind: String) = JSONObject()
        .put("kind", kind).put("id", o.getInt("id"))
        .put("title", text(o, if (kind == "movie") "title" else "name"))
        .put("original", text(o, if (kind == "movie") "original_title" else "original_name"))
        .put("year", text(o, if (kind == "movie") "release_date" else "first_air_date").take(4))
        .put("summary", text(o, "overview"))
        .put("vote", if (o.optInt("vote_count") >= 20) Math.round(o.optDouble("vote_average", 0.0) * 10) / 10.0 else 0.0)
        .put("poster", picture(text(o, "poster_path"), "w342"))
        .put("cover", picture(text(o, "backdrop_path"), "w780"))

    // ---- Details sheet

    fun film(kindName: String, id: Int): JSONObject {
        val kind = kind(kindName)
        val o = get("/$kind/$id", "append_to_response" to "videos,credits,recommendations,watch/providers", "include_video_language" to "fr,en")
        val result = item(o, kind)
        val minutes = if (kind == "movie") o.optInt("runtime") else 0
        val seasons = o.optInt("number_of_seasons")
        result.put("minutes", minutes)
        result.put("length", if (minutes > 0) (if (minutes >= 60) "${minutes / 60} h " else "") + (if (minutes >= 60) "%02d".format(minutes % 60) else "$minutes min") else if (seasons > 0) "$seasons saison${if (seasons > 1) "s" else ""}" else "")
        result.put("genres", o.optJSONArray("genres")?.map { it.optString("name") }.orEmpty().take(3).joinToString())
        val credits = o.optJSONObject("credits")
        val makers = if (kind == "movie") credits?.optJSONArray("crew")?.map { it }.orEmpty().filter { it.optString("job") == "Director" }.map { it.optString("name") } else o.optJSONArray("created_by")?.map { it.optString("name") }.orEmpty()
        result.put("by", makers.distinct().take(2).joinToString(" et "))
        result.put("cast", (credits?.optJSONArray("cast")?.map { it }.orEmpty()).take(10).toJson { actor(it) })
        val trailers = o.optJSONObject("videos")?.optJSONArray("results")?.map { it }.orEmpty()
            .filter { it.optString("site") == "YouTube" && it.optString("type") in TRAILERS && Regex("[\\w-]{11}").matches(it.optString("key")) }
            .sortedBy { (if (it.optString("iso_639_1") == "fr") 0 else 4) + (if (it.optString("type") == "Trailer") 0 else 2) + (if (it.optBoolean("official")) 0 else 1) }
        result.put("trailer", trailers.firstOrNull()?.optString("key").orEmpty())
        result.put("offers", offers(o.optJSONObject("watch/providers")))
        result.put("more", JSONArray(o.optJSONObject("recommendations")?.let { items(it, kind) }.orEmpty().filter { it.getString("poster").isNotEmpty() }.take(10)))
        val mark = marks().firstOrNull { it.kind == kind && it.id == id }
        return result.put("taste", mark?.taste.orEmpty()).put("seen", mark?.seen == true).put("kept", mark?.kept == true)
    }

    private fun JSONObject.actor(o: JSONObject) = put("id", o.optInt("id")).put("name", o.optString("name")).put("role", text(o, "character")).put("photo", picture(text(o, "profile_path"), "w185"))

    // ---- People

    /** Cast of a title written "Dune (2021)". */
    fun cast(cited: String): JSONObject? {
        val found = title(cited) ?: return null
        val film = film(found.getString("kind"), found.getInt("id"))
        return JSONObject().put("title", film.getString("title")).put("film", found).put("people", film.getJSONArray("cast"))
    }

    /** A title's images: first the scenes without text, then the posters. */
    fun images(kindName: String, id: Int): List<JSONObject> {
        val o = get("/${kind(kindName)}/$id/images", "include_image_language" to "fr,null,en")
        fun some(key: String, count: Int, size: String, label: String) = o.optJSONArray(key)?.map { it }.orEmpty()
            .sortedBy { when (text(it, "iso_639_1")) { "" -> if (key == "posters") 1 else 0; "fr" -> if (key == "posters") 0 else 1; else -> 2 } }.take(count)
            .map { image(it, size, if (key == "posters") "w780" else "w1280", label) }
        return some("backdrops", 14, "w780", "Image") + some("posters", 4, "w500", "Affiche")
    }

    fun portraits(id: Int): List<JSONObject> = get("/person/$id/images").optJSONArray("profiles")?.map { it }.orEmpty().take(16).map { image(it, "h632", "original", "Portrait") }

    private fun image(o: JSONObject, small: String, large: String, label: String) = text(o, "file_path").let { JSONObject().put("photo", picture(it, small)).put("full", picture(it, large)).put("label", label) }

    /** Exact title written "Dune (2021)". */
    fun title(cited: String): JSONObject? = one(cited.trim().removePrefix("«").removeSuffix("»").trim())

    /** One person per name, in order. Only an exact name is kept: better no photo than someone else's. */
    fun people(names: List<String>): List<JSONObject> {
        val wanted = names.distinct().take(20)
        val found = parallel(wanted.map { name -> Callable { get("/search/person", "query" to name, "include_adult" to "false").getJSONArray("results").map { it }
            .firstOrNull { normalize(it.optString("name")) == normalize(name) || normalize(it.optString("original_name")) == normalize(name) } } })
        return wanted.mapIndexed { i, name -> found[i].getOrNull()?.let { JSONObject().actor(it) } ?: JSONObject().put("name", name).put("photo", "") }
    }

    fun person(id: Int): JSONObject {
        val o = get("/person/$id", "append_to_response" to "combined_credits")
        val films = o.optJSONObject("combined_credits")?.optJSONArray("cast")?.map { it }.orEmpty()
            // TV shows where people appear as "themselves" would come before real roles.
            .filter { it.optString("media_type") in KINDS && it.optInt("vote_count") >= 20 && !Regex("self|lui-même|elle-même", RegexOption.IGNORE_CASE).containsMatchIn(text(it, "character")) }
            .sortedByDescending { it.optInt("vote_count") }.map { item(it, it.getString("media_type")) }.filter { it.getString("poster").isNotEmpty() }
            .distinctBy { it.getString("kind") + it.getInt("id") }.take(12)
        return JSONObject().put("id", id).put("name", o.optString("name")).put("born", text(o, "birthday").take(4)).put("died", text(o, "deathday").take(4)).put("place", text(o, "place_of_birth"))
            .put("story", text(o, "biography").take(1500)).put("photo", picture(text(o, "profile_path"), "h632")).put("films", JSONArray(films))
    }

    /** The person's subscriptions first. "how" is in, rent or buy. */
    private fun offers(answer: JSONObject?): JSONArray {
        val here = answer?.optJSONObject("results")?.optJSONObject(REGION) ?: return JSONArray()
        val mine = services
        val all = LinkedHashMap<String, JSONObject>()
        for ((field, how) in listOf("flatrate" to "in", "free" to "in", "ads" to "in", "rent" to "rent", "buy" to "buy")) {
            for (p in here.optJSONArray(field)?.map { it }.orEmpty()) {
                val name = p.optString("provider_name")
                val service = if (how == "in") Service.values().firstOrNull { it.covers(name) } else null
                val label = service?.label ?: name
                if (how + label in all || how == "buy" && "rent$label" in all) continue
                all[how + label] = JSONObject().put("name", label).put("tv", service?.tv ?: name).put("how", how).put("mine", service != null && service in mine).put("logo", picture(text(p, "logo_path"), "w92"))
            }
        }
        return JSONArray(all.values.sortedBy { if (it.getBoolean("mine")) 0 else if (it.getString("how") == "in") 1 else if (it.getString("how") == "rent") 2 else 3 })
    }

    // ---- Access to TMDB

    private class Kept(val at: Long, val text: String)
    private val cache = object : LinkedHashMap<String, Kept>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > 200
    }

    private fun get(path: String, vararg parameters: Pair<String, String>): JSONObject {
        val key = store.getSecret(KEY) ?: throw TvException("Ajoute d'abord ta clé TMDB dans le menu Films.")
        val address = base + path + "?language=fr-FR" + parameters.joinToString("") { "&${it.first}=" + URLEncoder.encode(it.second, "UTF-8") }
        val known = synchronized(cache) { cache[address] }
        val text = if (known != null && now() - known.at < FRESH) known.text else download(address, key).also { synchronized(cache) { cache[address] = Kept(now(), it) } }
        return try { JSONObject(text) } catch (e: JSONException) { throw TvException("La réponse de TMDB est illisible.", e) }
    }

    private fun download(address: String, key: String): String {
        val token = key.startsWith("eyJ")
        try {
            val connection = URL(if (token) address else address + (if ('?' in address) "&" else "?") + "api_key=$key").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/json")
                if (token) connection.setRequestProperty("Authorization", "Bearer $key")
                when (val code = connection.responseCode) {
                    200 -> return connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                    401 -> throw TvException("TMDB refuse cette clé. Vérifie-la dans Réglages > Films.")
                    404 -> throw TvException("TMDB ne connaît plus ce titre.")
                    429 -> throw TvException("TMDB demande d'attendre quelques secondes.")
                    else -> throw TvException("TMDB ne répond pas pour le moment (erreur $code).")
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            // Without the cause: its text would contain the address, hence the key.
            throw TvException("TMDB est inaccessible. Vérifie la connexion Internet du téléphone.")
        }
    }

    private val pool: ExecutorService by lazy { Executors.newFixedThreadPool(8) { r -> Thread(r, "cinema").apply { isDaemon = true } } }
    private val outer: ExecutorService by lazy { Executors.newFixedThreadPool(8) { r -> Thread(r, "cinema-rangees").apply { isDaemon = true } } }

    /** One row starts others: two queues, otherwise they would wait for each other. */
    private fun <T> parallel(jobs: List<Callable<T>>): List<Result<T>> {
        val target = if (Thread.currentThread().name == "cinema-rangees") pool else outer
        return jobs.map { target.submit(it) }.map {
            try { Result.success(it.get()) } catch (e: ExecutionException) { Result.failure(e.cause ?: e) }
        }
    }

    companion object {
        const val FOR_YOU = "you"
        private const val KEY = "tmdb.key"
        private const val SERVICES = "cinema.services"
        private const val MARKS = "cinema.marks"
        private const val REGION = "FR"
        private const val FRESH = 3 * 3_600_000L
        private val KINDS = listOf("movie", "tv")
        private val MAKERS = setOf("Director", "Creator", "Series Director")
        // TV shows where people appear as "themselves" would come before real roles.
        private val SELF = Regex("self|lui-même|elle-même", RegexOption.IGNORE_CASE)
        /** "un film de…", "des séries avec…", or just "avec…". */
        private val ASKED = Regex("(?:(?:un|une|des|les|le|la) )?(films?|s[ée]ries?|dessins? anim[ée]s?|documentaires?)? ?(?:(avec|par|réalisée?s? par|du|de)\\s+|(d)['’]\\s?)(.+)", RegexOption.IGNORE_CASE)
        private val VERB = Regex("^(?:cherche|trouve|montre|mets|lance|je (?:veux|voudrais) (?:voir|regarder))(?:[- ]moi)? ", RegexOption.IGNORE_CASE)
        private val TRAILERS = setOf("Trailer", "Teaser")

        /** Genre: its TMDB number for films, then for series. */
        val GENRES = linkedMapOf(
            "action" to (28 to 10759), "comedie" to (35 to 35), "thriller" to (53 to 9648), "sf" to (878 to 10765), "drame" to (18 to 18),
            "famille" to (10751 to 10751), "animation" to (16 to 16), "documentaire" to (99 to 99), "romance" to (10749 to 0), "horreur" to (27 to 0),
        )

        private fun kind(text: String) = if (text in KINDS) text else Tools.bad("kind")
        private fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)
        private fun picture(path: String, size: String) = if (Regex("/[\\w.-]+").matches(path)) "https://image.tmdb.org/t/p/$size$path" else ""

        /** Cards alternately from each list, in each one's order. */
        private fun mix(lists: List<List<JSONObject>>): List<JSONObject> = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }
}
