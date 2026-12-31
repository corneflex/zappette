package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer

/** [image]: identifier of a saved image, "" until the logo has been looked for, "none" if there must not be one. */
data class Channel(
    val number: Int, val name: String, val favorite: Boolean = false, val image: String = "",
    /** Free's identifiers when the channel comes from its list, otherwise 0: see [FreePlan.Item]. */
    val link: Int = 0, val service: Int = 0,
)

/** [link] opens the app by its link; [pkg] is used to check that it opened, and as a second attempt. */
data class TvApp(val name: String, val link: String, val pkg: String, val image: String = "")

data class Station(val name: String, val url: String, val image: String = "", val favorite: Boolean = false) {
    val mimeType: String
        get() {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".m3u8") -> "application/x-mpegurl"
                path.endsWith(".aac") || "_aac_" in path -> "audio/aac"
                else -> "audio/mpeg"
            }
        }
}

/** Lower case, without accents or punctuation: "L'Équipe" becomes "lequipe", "Disney+" becomes "disneyplus". */
fun normalize(text: String): String =
    Normalizer.normalize(text.lowercase().replace("+", "plus"), Normalizer.Form.NFD).filter { it in 'a'..'z' || it in '0'..'9' }

/** The person's channels, apps and radios. Prefilled, then fully editable. */
class Catalog(private val store: Store) {
    @Volatile var channels: List<Channel> = load("channels", DEFAULT_CHANNELS, ::channelFromJson)
        .map { it.copy(image = existing(it.image)) }
        private set
    @Volatile var apps: List<TvApp> = load("apps", DEFAULT_APPS, ::appFromJson).map { it.copy(image = existing(it.image)) }
        private set
    @Volatile var stations: List<Station> = load("stations", DEFAULT_STATIONS, ::stationFromJson).map { it.copy(image = existing(it.image)) }
        private set
    @Volatile var scenarios: List<Scenario> = load("scenarios", DEFAULT_SCENARIOS.map(::scenarioFromJson), ::scenarioFromJson)
        private set

    init { addRtl9(); addNetflixMovies(); addScenes() }

    /** Shortcut that arrived in 1.19, added only once after Netflix to lists already saved. */
    private fun addNetflixMovies() {
        if (store.get("apps.netflixMovies") != null) return
        store.put("apps.netflixMovies", "1")
        if (store.get("apps") == null || apps.any { normalize(it.name) == normalize(MOVIES.name) }) return
        val at = apps.indexOfFirst { it.pkg == NETFLIX }
        if (at >= 0) storeApps(apps.take(at + 1) + MOVIES.copy(image = apps[at].image) + apps.drop(at + 1))
    }

    /** The app whose logo a shortcut reuses: "Films Netflix" contains "Netflix". */
    fun parentOf(name: String): TvApp? = normalize(name).let { n -> apps.firstOrNull { it.pkg.isNotEmpty() && normalize(it.name).length >= 4 && normalize(it.name) in n } }

    /** An image whose file has disappeared becomes a logo to look for again. */
    private fun existing(image: String) = if (image.isEmpty() || image == NO_IMAGE || store.getBlob("image.$image") != null) image else ""

    /** RTL9 joined the original channels in 1.11: it is added only once to lists already saved. */
    private fun addRtl9() {
        if (store.get("channels.rtl9") != null) return
        store.put("channels.rtl9", "1")
        if (store.get("channels") == null) return
        val known = channels.any { normalize(it.name) == "rtl9" }
        when {
            known -> storeChannels(channels.map { if (normalize(it.name) == "rtl9" && it.image == NO_IMAGE) it.copy(image = "") else it })
            channels.none { it.number == RTL9.number } -> storeChannels((channels + RTL9).sortedBy { it.number })
        }
    }

    /** "Bonne nuit" turning everything off and "Matin" arrive in 2.12, only once. A "Bonne nuit" or "Matin" written by the person keeps its orders, under another name. */
    private fun addScenes() {
        if (store.get("scenarios.scenes") != null) return
        store.put("scenarios.scenes", "1")
        if (store.get("scenarios") == null) return
        val scenes = listOf(MORNING, NIGHT).map(::scenarioFromJson)
        val own = scenarios.filterNot { s -> normalize(s.name) == "bonnenuit" && s.same(scenarioFromJson(old("Bonne nuit", OLD_NIGHT))) }
            .map { s -> if (scenes.any { normalize(it.name) == normalize(s.name) && !it.same(s) }) Scenario(s.name + " (avant)", s.actions, s.icon, s.color) else s }
        scenarios = scenes + own.filterNot { s -> scenes.any { normalize(it.name) == normalize(s.name) } }
        store.put("scenarios", scenariosJson().toString())
    }

    fun saveScenarios(json: JSONArray) {
        val list = json.map(::scenarioFromJson)
        if (list.any { it.name.isBlank() || it.actions.isEmpty() }) throw TvException("Il faut un nom et au moins une étape.")
        if (list.any { it.actions.size > Actions.MOST }) throw TvException("Un scénario compte ${Actions.MOST} étapes au plus.")
        if (list.distinctBy { normalize(it.name) }.size != list.size) throw TvException("Un autre scénario porte déjà ce nom.")
        scenarios = list
        store.put("scenarios", scenariosJson().toString())
    }

    fun findScenario(query: String): Scenario? = normalize(query).let { wanted -> scenarios.firstOrNull { normalize(it.name) == wanted } }
    fun scenariosJson() = JSONArray(scenarios.map { it.json() })
    private fun Scenario.same(other: Scenario) = actions.map { Actions.say(it) } == other.actions.map { Actions.say(it) }

    /** Scenarios saved before 2.24 hold [steps], a sentence: it is turned into actions here, once and for all. */
    private fun scenarioFromJson(o: JSONObject): Scenario {
        val list = o.optJSONArray("actions")?.map { it } ?: Actions.fromSentence(o.getString("steps"), channels, apps, stations)
        return Scenario(o.getString("name").trim().take(60), list.map(Actions::check), o.optString("icon").takeIf { it in Actions.ICONS }.orEmpty(), o.optString("color").takeIf { it in Actions.COLORS }.orEmpty())
    }

    @Synchronized
    fun saveChannels(json: JSONArray) {
        val list = json.map(::channelFromJson).sortedBy { it.number }
        if (list.any { it.number !in 1..9999 || it.name.isBlank() }) throw TvException("Il faut un numéro entre 1 et 9999 et un nom.")
        if (list.distinctBy { it.number }.size != list.size) throw TvException("Ce numéro est déjà pris par une autre chaîne.")
        storeChannels(list)
    }

    /** Attaches the logos found, without touching what was edited meanwhile or what already has an image. [kind]: channels, apps or stations. */
    @Synchronized
    fun attachLogos(kind: String, json: JSONArray) {
        val found = json.map { normalize(it.getString("name")) to it.optString("data") }.toMap()
        fun image(name: String, current: String): String {
            val data = (if (current.isEmpty()) found[normalize(name)] else null) ?: return current
            return if (data.isEmpty()) NO_IMAGE else saveImage(data)
        }
        when (kind) {
            "apps" -> storeApps(apps.map { it.copy(image = image(it.name, it.image)) })
            "stations" -> storeStations(stations.map { it.copy(image = image(it.name, it.image)) })
            else -> storeChannels(channels.map { it.copy(image = image(it.name, it.image)) })
        }
    }

    private fun storeChannels(list: List<Channel>) {
        channels = list
        store.put("channels", channelsJson().toString())
        sweepImages()
    }

    private fun storeApps(list: List<TvApp>) {
        apps = list
        store.put("apps", appsJson().toString())
        sweepImages()
    }

    private fun storeStations(list: List<Station>) {
        stations = list
        store.put("stations", stationsJson().toString())
        sweepImages()
    }

    /** Deletes images no longer used for anything. */
    private fun sweepImages() {
        val used = (channels.map { it.image } + apps.map { it.image } + stations.map { it.image }).toSet()
        val (kept, orphans) = imageIds().partition { it in used }
        orphans.forEach { store.putBlob("image.$it", null) }
        store.put("images", kept.joinToString(","))
    }

    /** Stores an image (already reduced by the interface) apart from the channels: the state sent to the screen stays light. */
    @Synchronized
    fun saveImage(data: String): String {
        if (!data.startsWith(PNG) || data.length > 300_000) throw TvException("Cette image ne peut pas être utilisée.")
        val bytes = try { decode64(data.removePrefix(PNG)) } catch (_: IllegalArgumentException) { throw TvException("Cette image ne peut pas être utilisée.") }
        val id = MessageDigest.getInstance("SHA-256").digest(bytes).toHex().take(16)
        store.putBlob("image.$id", bytes)
        store.put("images", (imageIds() + id).distinct().joinToString(","))
        return id
    }

    fun image(id: String): String? = store.getBlob("image.$id")?.let { PNG + encode64(it) }

    private fun imageIds() = store.get("images").orEmpty().split(',').filter(String::isNotEmpty)

    @Synchronized
    fun saveApps(json: JSONArray) = storeApps(json.map(::appFromJson))

    @Synchronized
    fun saveStations(json: JSONArray) {
        val list = json.map(::stationFromJson)
        if (list.any { it.name.isBlank() || !Regex("https?://\\S+").matches(it.url) }) {
            throw TvException("Il faut un nom et une adresse de flux qui commence par http.")
        }
        storeStations(list)
    }

    fun findChannel(query: String): Channel? {
        query.trim().toIntOrNull()?.let { n -> return channels.firstOrNull { it.number == n } ?: Channel(n, "chaîne $n") }
        val wanted = normalize(query)
        CHANNEL_ALIASES[wanted]?.let { alias -> channels.firstOrNull { normalize(it.name) == alias }?.let { return it } }
        return best(channels, wanted) { it.name }
    }

    fun findApp(query: String): TvApp? = best(apps, normalize(query)) { it.name }
    fun findStation(query: String): Station? = best(stations, normalize(query)) { it.name }

    /** Equality first, then start of the name, provided there is only one candidate. */
    private fun <T> best(items: List<T>, wanted: String, name: (T) -> String): T? {
        if (wanted.isEmpty()) return null
        items.firstOrNull { normalize(name(it)) == wanted }?.let { return it }
        if (wanted.length < 3) return null
        return items.filter { normalize(name(it)).startsWith(wanted) }.singleOrNull()
            ?: items.filter { normalize(name(it)).let { n -> n.length >= 3 && wanted.startsWith(n) } }.maxByOrNull { name(it).length }
    }

    fun channelsJson() = json(channels)
    fun appsJson() = apps.toJson { put("name", it.name).put("link", it.link).put("pkg", it.pkg).put("image", it.image) }
    fun stationsJson() = stations.toJson { put("name", it.name).put("url", it.url).put("image", it.image).put("favorite", it.favorite) }

    private fun <T> load(key: String, default: List<T>, parse: (JSONObject) -> T): List<T> = try {
        store.get(key)?.let { JSONArray(it).map(parse) } ?: default
    } catch (_: Exception) {
        default
    }

    internal companion object {
        fun json(channels: List<Channel>) = channels.toJson {
            put("number", it.number).put("name", it.name).put("favorite", it.favorite).put("image", it.image).put("link", it.link).put("service", it.service)
        }

        const val NETFLIX = "com.netflix.ninja"
        const val NETFLIX_MOVIES = "https://www.netflix.com/browse/genre/34399"
        const val NETFLIX_SERIES = "https://www.netflix.com/browse/genre/83"

        /** Without an app identifier: the link goes even if Netflix is already on screen. */
        val MOVIES = TvApp("Films Netflix", NETFLIX_MOVIES, "")

        const val NO_IMAGE = "none"
        const val PNG = "data:image/png;base64,"

        fun channelFromJson(o: JSONObject) =
            Channel(o.getInt("number"), o.getString("name").trim(), o.optBoolean("favorite"), o.optString("image"), o.optInt("link"), o.optInt("service"))
        fun appFromJson(o: JSONObject) = TvApp(o.getString("name").trim(), o.optString("link"), o.optString("pkg"), o.optString("image"))
        fun stationFromJson(o: JSONObject) = Station(o.getString("name").trim(), o.getString("url").trim(), o.optString("image"), o.optBoolean("favorite"))

        /** Its number at Free: RTL9 is not on DTT. */
        val RTL9 = Channel(29, "RTL9")

        /** National DTT numbering, in force since June 2025, then RTL9. */
        val DEFAULT_CHANNELS = listOf(
            "TF1", "France 2", "France 3", "France 4", "France 5", "M6", "Arte", "LCP", "W9", "TMC",
            "TFX", "Gulli", "BFM TV", "CNews", "LCI", "franceinfo", "CStar", "T18", "NOVO19", "TF1 Séries Films",
            "L'Équipe", "6ter", "RMC Story", "RMC Découverte", "RMC Life",
        ).mapIndexed { i, name -> Channel(i + 1, name) } + RTL9

        val CHANNEL_ALIASES = mapOf(
            "la1" to "tf1", "laune" to "tf1", "la2" to "france2", "ladeux" to "france2", "la3" to "france3", "latrois" to "france3",
            "la5" to "france5", "lacinq" to "france5", "la6" to "m6", "bfm" to "bfmtv", "publicsenat" to "lcp", "lcppublicsenat" to "lcp",
            "equipe" to "lequipe", "lachainelequipe" to "lequipe", "novo" to "novo19",
        )

        val DEFAULT_APPS = listOf(
            TvApp("Netflix", "https://www.netflix.com/title", NETFLIX),
            MOVIES,
            TvApp("Disney+", "https://www.disneyplus.com", "com.disney.disneyplus"),
            TvApp("YouTube", "https://www.youtube.com", "com.google.android.youtube.tv"),
            TvApp("Spotify", "spotify://", "com.spotify.tv.android"),
            TvApp("Prime Video", "https://app.primevideo.com", "com.amazon.amazonvideo.livingroom"),
        )

        const val OLD_NIGHT = "volume à 10, éteins dans 30 minutes"
        private fun old(name: String, steps: String, icon: String = "", color: String = "") = JSONObject().put("name", name).put("steps", steps).put("icon", icon).put("color", color)
        val MORNING = old("Matin", "affiche Matin sur la TV", "sun", "jaune")
        val NIGHT = old("Bonne nuit", "éteins toutes les lumières, éteins la TV", "moon", "bleu")
        val DEFAULT_SCENARIOS = listOf(
            MORNING, NIGHT,
            old("Soirée film", "lance Netflix, volume à 25", "film", "mauve"),
            old("Les infos", "mets franceinfo, volume à 20", "tv", "rouge"),
        )

        val DEFAULT_STATIONS = listOf(
            Station("France Inter", "https://icecast.radiofrance.fr/franceinter-midfi.mp3"),
            Station("franceinfo", "https://icecast.radiofrance.fr/franceinfo-midfi.mp3"),
            Station("France Culture", "https://icecast.radiofrance.fr/franceculture-midfi.mp3"),
            Station("France Musique", "https://icecast.radiofrance.fr/francemusique-midfi.mp3"),
            Station("FIP", "https://icecast.radiofrance.fr/fip-midfi.mp3"),
            Station("RTL", "http://icecast.rtl.fr/rtl-1-44-128"),
            Station("Europe 1", "https://europe1.lmn.fm/europe1.mp3"),
            Station("NRJ", "https://cdn.nrjaudio.fm/audio1/fr/30001/mp3_128.mp3"),
            Station("Nostalgie", "https://cdn.nrjaudio.fm/audio1/fr/30601/mp3_128.mp3"),
            Station("Skyrock", "https://icecast.skyrock.net/s/natio_mp3_128k"),
            Station("Fun Radio", "https://icecast.funradio.fr/fun-1-44-128"),
            Station("RTL2", "http://icecast.rtl2.fr/rtl2-1-44-128"),
        )
    }
}

fun <T> JSONArray.map(transform: (JSONObject) -> T): List<T> = (0 until length()).map { transform(getJSONObject(it)) }

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it).trim() }.filter { it.isNotEmpty() }

fun <T> List<T>.toJson(fill: JSONObject.(T) -> JSONObject): JSONArray =
    JSONArray().also { array -> forEach { array.put(JSONObject().fill(it)) } }
