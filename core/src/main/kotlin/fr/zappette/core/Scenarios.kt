package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** [actions]: what it does, in order. Their fields are described in docs/scenarios.md. */
class Scenario(val name: String, val actions: List<JSONObject>, val icon: String = "", val color: String = "") {
    fun json(): JSONObject = JSONObject().put("name", name).put("icon", icon).put("color", color).put("actions", JSONArray(actions))
}

/** Reads, checks and names a scenario's actions, without running anything. */
object Actions {
    const val MOST = 30
    const val LATEST = 720
    val ICONS = listOf("film", "sun", "moon", "music", "bulb", "tv", "game", "book", "party", "food", "heart", "home")
    val COLORS = listOf("jaune", "rouge", "vert", "bleu", "mandarine", "rose", "mauve", "tilleul")
    val KEYS = linkedMapOf("PLAY" to "Lecture", "PAUSE" to "Pause", "HOME" to "Accueil de la TV", "BACK" to "Retour", "CHANNEL_UP" to "Chaîne suivante", "CHANNEL_DOWN" to "Chaîne précédente")
    val MOODS = linkedMapOf("normal" to "ambiance normale", "dim" to "ambiance tamisée", "read" to "ambiance lecture", "night" to "veilleuse", "disco" to "boîte de nuit", "cycle" to "couleurs alternées", "sunset" to "coucher de soleil", "ocean" to "océan")
    private val SHOWS = setOf("disco", "cycle", "sunset", "ocean")
    val MUSIC = Regex("spotify:(track|album|playlist|artist|collection):[A-Za-z0-9]+")
    private val VIDEO = Regex("https://www\\.youtube\\.com/watch\\?v=[\\w-]{11}")

    /** A clean copy with only the known fields, or a [TvException] saying what is wrong. */
    fun check(a: JSONObject): JSONObject {
        val what = a.optString("do")
        val out = JSONObject().put("do", what)
        fun wrong(why: String): Nothing = throw TvException(why)
        fun text(key: String, most: Int = 200) = a.optString(key).trim().take(most)
        fun number(key: String, range: IntRange) = (a.opt(key) as? Number)?.toInt()?.takeIf { it in range } ?: wrong("Une valeur est absente ou hors limites dans une étape.")
        fun yes(key: String) = a.opt(key) as? Boolean ?: wrong("Une étape ne dit pas s'il faut allumer ou éteindre.")
        when (what) {
            "lights" -> {
                val ids = a.optJSONArray("ids").strings().distinct()
                when { ids.isNotEmpty() -> out.put("ids", JSONArray(ids.take(100))); text("room").isNotEmpty() -> out.put("room", text("room")); a.optBoolean("all") -> out.put("all", true); else -> wrong("Choisis au moins un appareil.") }
                out.put("set", setting(a.optJSONObject("set") ?: wrong("Dis ce que les appareils doivent faire.")))
            }
            "cinema" -> out.put("room", text("room"))
            "power", "mute" -> out.put("on", yes("on"))
            "channel" -> out.put("number", number("number", 1..9999)).put("name", text("name"))
            "app" -> { if (text("name").isEmpty() && text("pkg").isEmpty()) wrong("Choisis une appli."); out.put("name", text("name")).put("pkg", text("pkg")) }
            "page" -> out.put("page", text("page").also { if (it !in Handover.PAGES) wrong("Cette page de Zappette n'existe pas.") })
            "video" -> {
                val url = text("url"); if (url.isEmpty() && text("query").isEmpty()) wrong("Choisis une vidéo.")
                if (url.isNotEmpty()) out.put("url", url.also { if (!VIDEO.matches(it)) wrong("Ce lien YouTube n'est pas reconnu.") }) else out.put("query", text("query"))
                out.put("title", text("title"))
            }
            "radio" -> if (a.optBoolean("stop")) out.put("stop", true) else {
                if (text("name").isEmpty()) wrong("Choisis une radio.")
                out.put("name", text("name")).put("url", text("url", 1000).also { if (it.isNotEmpty() && !Regex("https?://\\S+").matches(it)) wrong("L'adresse de cette radio est illisible.") })
            }
            "music" -> if (a.optBoolean("stop")) out.put("stop", true) else {
                if (!MUSIC.matches(text("uri"))) wrong("Choisis une musique.")
                out.put("uri", text("uri")).put("name", text("name")).put("on", if (a.opt("on") == "phone") "phone" else "tv")
            }
            "volume" -> out.put("level", number("level", 0..100))
            "key" -> out.put("key", text("key").also { if (it !in KEYS) wrong("Cette touche n'existe pas.") })
            "wait" -> out.put("seconds", number("seconds", 1..60))
            "order" -> out.put("text", text("text", 300).ifEmpty { wrong("Écris un ordre.") })
            else -> wrong("Cette étape n'est pas connue.")
        }
        if (what != "wait" && a.has("after") && a.optInt("after") != 0) out.put("after", number("after", 1..LATEST))
        return out
    }

    private fun setting(s: JSONObject): JSONObject {
        val out = JSONObject()
        fun number(key: String, range: IntRange) { if (s.has(key)) out.put(key, (s.opt(key) as? Number)?.toInt()?.takeIf { it in range } ?: throw TvException("Un réglage de lumière est hors limites.")) }
        when {
            s.opt("on") == false -> out.put("on", false)
            s.optString("mood").isNotEmpty() -> { val mood = s.getString("mood"); if (mood !in MOODS) throw TvException("Cette ambiance n'existe pas."); out.put("mood", mood); if (mood in SHOWS) number("speed", 1..100) }
            s.has("hue") -> { number("hue", 0..359); if (!s.has("saturation")) s.put("saturation", 100); number("saturation", 0..100); number("bright", 1..100) }
            else -> { number("bright", 1..100); number("warmth", 0..100); if (out.length() == 0) out.put("on", true) }
        }
        return out
    }

    /** Does it concern only the home, so that the TV can stay silent? An "order" is asked of [homeOnly]. */
    fun atHome(a: JSONObject, homeOnly: (String) -> Boolean) = when (a.getString("do")) { "lights", "cinema", "wait" -> true; "order" -> homeOnly(a.getString("text")); else -> false }

    /** One action in French. [devices] names a list of identifiers. */
    fun say(a: JSONObject, devices: (List<String>) -> String = { if (it.size > 1) "${it.size} appareils" else "un appareil" }): String {
        val said = when (a.getString("do")) {
            "lights" -> {
                val who = if (a.has("ids")) devices(a.getJSONArray("ids").strings()) else if (a.has("room")) a.getString("room") else "toutes les lumières"
                val s = a.getJSONObject("set")
                when {
                    s.opt("on") == false -> "Éteindre $who"
                    s.opt("on") == true -> "Allumer $who"
                    s.has("mood") -> "${who.up()} en ${MOODS[s.getString("mood")]}"
                    s.has("hue") -> "${who.up()} en ${hue(s.getInt("hue"), s.getInt("saturation"))}" + if (s.has("bright")) " à ${s.getInt("bright")} %" else ""
                    s.has("bright") -> "${who.up()} à ${s.getInt("bright")} %"
                    else -> "${who.up()} en blanc ${if (s.getInt("warmth") < 40) "chaud" else if (s.getInt("warmth") < 62) "neutre" else "froid"}"
                }
            }
            "cinema" -> "Ambiance cinéma" + a.optString("room").let { if (it.isEmpty()) "" else " ($it)" }
            "power" -> if (a.getBoolean("on")) "Allumer la TV" else "Éteindre la TV"
            "channel" -> "Mettre " + a.optString("name").ifEmpty { "la chaîne ${a.getInt("number")}" }
            "app" -> "Ouvrir " + a.optString("name").ifEmpty { a.optString("pkg") }
            "page" -> "Afficher " + (NAMES[a.getString("page")] ?: a.getString("page"))
            "video" -> "Vidéo « ${a.optString("title").ifEmpty { a.optString("query").ifEmpty { "YouTube" } }} »"
            "radio" -> if (a.optBoolean("stop")) "Arrêter la radio" else "Écouter ${a.getString("name")}"
            "music" -> if (a.optBoolean("stop")) "Mettre la musique en pause" else "Jouer « ${a.optString("name").ifEmpty { "Spotify" }} »" + if (a.optString("on") == "phone") " sur le téléphone" else ""
            "volume" -> "Volume à ${a.getInt("level")} %"
            "mute" -> if (a.getBoolean("on")) "Couper le son" else "Remettre le son"
            "key" -> KEYS.getValue(a.getString("key"))
            "wait" -> "Attendre ${a.getInt("seconds")} secondes"
            else -> a.getString("text").up()
        }
        return said + a.optInt("after").let { if (it == 0) "" else " après " + if (it < 60) "$it min" else "${it / 60} h" + if (it % 60 == 0) "" else " %02d".format(it % 60) }
    }
    private fun String.up() = replaceFirstChar { it.uppercase() }
    private fun hue(h: Int, s: Int) = if (s < 15) "blanc" else listOf(14 to "rouge", 42 to "orange", 68 to "jaune", 155 to "vert", 195 to "turquoise", 250 to "bleu", 295 to "violet", 345 to "rose", 360 to "rouge").first { h <= it.first }.second

    /** Pages of Zappette TV a scenario can show, by their name on screen. */
    val NAMES = linkedMapOf("matin" to "la page Matin", "accueil" to "l'accueil de Zappette", "maintenant" to "les programmes en cours", "soir" to "les programmes de ce soir", "grille" to "la grille", "meteo" to "la météo", "agenda" to "l'agenda",
        "musique" to "la musique", "platine" to "la platine", "photos" to "les photos", "diaporama" to "le diaporama", "pourtoi" to "les films pour toi", "videos" to "les vidéos", "maison" to "la maison")

    /** Old scenarios were a sentence. What is recognised without doubt becomes an action; the rest stays an order, word for word. */
    fun fromSentence(steps: String, channels: List<Channel>, apps: List<TvApp>, stations: List<Station>): List<JSONObject> =
        steps.split(Regex("\\s*[,;]\\s*")).filter { it.isNotBlank() }.map { raw ->
            var step = raw.trim(); var after = 0
            Regex("\\s+dans (\\d{1,3}) (minutes?|heures?)$", RegexOption.IGNORE_CASE).find(step)?.let { m ->
                val n = m.groupValues[1].toInt() * if (m.groupValues[2].startsWith("h", true)) 60 else 1
                if (n in 1..LATEST) { after = n; step = step.removeRange(m.range) }
            }
            val known = recognise(step, channels, apps, stations)
            // The sentence was one whole: a delay is only moved apart if the rest is understood by itself.
            (known ?: JSONObject().put("do", "order").put("text", step)).also { if (after > 0) it.put("after", after) }
        }

    private fun recognise(step: String, channels: List<Channel>, apps: List<TvApp>, stations: List<Station>): JSONObject? {
        val t = LocalCommands.plain(step)
        fun action(what: String) = JSONObject().put("do", what)
        fun lights(set: JSONObject, room: String = "") = action("lights").put("set", set).also { if (room.isEmpty()) it.put("all", true) else it.put("room", room) }
        fun named(name: String, all: List<String>) = all.indexOfFirst { normalize(it) == normalize(name) }
        fun after(pattern: String) = Regex(pattern).matchEntire(t)?.groupValues?.get(1)
        when (t) {
            "eteins", "eteins la tv", "eteins la tele" -> return action("power").put("on", false)
            "allume la tv", "allume la tele" -> return action("power").put("on", true)
            "coupe le son" -> return action("mute").put("on", true)
            "remets le son" -> return action("mute").put("on", false)
            "eteins toutes les lumieres" -> return lights(JSONObject().put("on", false))
            "mode cinema" -> return action("cinema").put("room", "")
            "ambiance normale" -> return lights(JSONObject().put("mood", "normal")); "ambiance tamisee" -> return lights(JSONObject().put("mood", "dim"))
            "ambiance boite de nuit" -> return lights(JSONObject().put("mood", "disco")); "alterne les couleurs" -> return lights(JSONObject().put("mood", "cycle"))
        }
        // The room keeps its accents and capitals: read in the original words.
        Regex("(allume|tamise|[ée]teins) la lumi[èe]re(?: de (.+))?", RegexOption.IGNORE_CASE).matchEntire(step)?.let { m ->
            return lights(when (LocalCommands.plain(m.groupValues[1])) { "allume" -> JSONObject().put("on", true); "tamise" -> JSONObject().put("bright", 20); else -> JSONObject().put("on", false) }, m.groupValues[2].trim())
        }
        after("volume a (\\d{1,3})")?.toInt()?.takeIf { it <= 100 }?.let { return action("volume").put("level", it) }
        after("attends (\\d{1,2}) secondes?")?.toInt()?.takeIf { it in 1..60 }?.let { return action("wait").put("seconds", it) }
        Handover.asked(t)?.let { return action("page").put("page", it) }
        fun channel(c: Channel) = action("channel").put("number", c.number).put("name", c.name)
        after("mets la chaine (\\d{1,4})")?.toInt()?.let { n -> return channel(channels.firstOrNull { it.number == n } ?: Channel(n, "")) }
        after("ecoute la radio (.+)")?.let { x -> named(x, stations.map { it.name }).takeIf { it >= 0 }?.let { return action("radio").put("name", stations[it].name).put("url", stations[it].url) } }
        after("(?:lance|mets|ouvre) (.+)")?.let { x ->
            named(x, apps.map { it.name }).takeIf { it >= 0 }?.let { return action("app").put("name", apps[it].name).put("pkg", apps[it].pkg) }
            named(x, channels.map { it.name }).takeIf { it >= 0 }?.let { return channel(channels[it]) }
        }
        return null
    }
}

/** Runs scenarios, remembers what was there before, and gives it back. */
class Scenarios(
    private val store: Store, private val catalog: Catalog, private val timers: Timers, private val now: () -> Long,
    private val actions: TvActions, private val local: LocalCommands, private val house: House?, private val gear: Gear,
    private val sleep: (Long) -> Unit = Thread::sleep, private val changed: () -> Unit = {},
) {
    /** What the runner asks of the rest of the app. */
    interface Gear {
        val tv: TvState
        /** Waits for the TV's connection, or throws. */
        fun ready()
        /** Page shown by Zappette TV, empty if it is not on screen. */
        fun page(): String = ""
        fun video(a: JSONObject): String = throw TvException("Les vidéos ne sont pas disponibles ici.")
        fun music(a: JSONObject): String = throw TvException("Spotify n'est pas disponible ici.")
        /** What Spotify is playing, null if it cannot be known. */
        fun playing(): JSONObject? = null
        /** Puts back what [playing] returned, or pauses if nothing was playing. */
        fun resume(before: JSONObject?) {}
    }

    private val lock = ReentrantLock()
    /** A second tap during a run stops it before its next action. */
    @Volatile private var stop = false
    @Volatile private var running = false

    init { local.scenarios = this }

    // ---- The active scenario

    @Synchronized private fun load(): JSONObject? = try { store.get(ACTIVE)?.let(::JSONObject) } catch (_: JSONException) { null }?.takeIf { running || now() - it.getLong("at") in 0..LIFE }
    @Synchronized private fun save(a: JSONObject?) = store.put(ACTIVE, a?.toString())

    val active: String? get() = load()?.getString("name")
    /** For the interface: null when none is active. */
    fun json(): Any = load()?.let { JSONObject().put("name", it.getString("name")).put("draft", it.optBoolean("draft")).put("at", it.getLong("at")).put("running", running) } ?: JSONObject.NULL
    fun summary(s: Scenario) = s.actions.joinToString(", ") { say(it) }.let { t -> t.take(1) + t.drop(1) }
    fun say(a: JSONObject) = Actions.say(a) { ids -> house?.names(ids) ?: if (ids.size > 1) "${ids.size} appareils" else "un appareil" }
    fun listJson(): JSONArray = JSONArray(catalog.scenarios.map { s -> s.json().put("summary", summary(s)).put("says", JSONArray(s.actions.map(::say))) })

    // ---- Starting

    /** Always starts, even if already active: only a tap toggles, and the interface decides that. */
    fun start(s: Scenario, draft: Boolean = false): List<String> = launch(s, draft).said

    /** The same for a tap: what was done is seen, so only what went wrong is said. */
    fun tap(s: Scenario, draft: Boolean = false): String = launch(s, draft).missed.let { if (it.isEmpty()) if (stop || active == null) "" else "« ${s.name} » est lancé." else "« ${s.name} » est lancé, sauf : ${it.joinToString(" ")}" }

    private class Run(val said: List<String>, val missed: List<String>)
    private fun launch(s: Scenario, draft: Boolean): Run {
        stop = true
        return lock.withLock { stop = false; running = true; try { run(s, draft) } finally { running = false; changed() } }
    }

    private fun run(s: Scenario, draft: Boolean): Run {
        val old = load()?.takeIf { it.getString("name") == s.name && it.optBoolean("draft") == draft }
        old?.getJSONArray("timers")?.let { t -> for (i in 0 until t.length()) timers.cancel(t.getInt(i)) }
        val before = old?.getJSONObject("before") ?: JSONObject()
        val a = JSONObject().put("name", s.name).put("draft", draft).put("at", now()).put("before", before).put("touched", old?.getJSONArray("touched") ?: JSONArray()).put("timers", JSONArray())
        remember(s, before)
        a.put("tvOn", gear.tv.on)
        save(a); changed()
        val problems = ArrayList<TvException>()
        val said = ArrayList<String>()
        for (action in s.actions) {
            if (stop) break
            said += try {
                if (action.has("after")) {
                    val t = timers.add(now() + action.getInt("after") * 60_000L, LATER + JSONObject(action.toString()).also { it.remove("after") })
                    a.getJSONArray("timers").put(t.id); save(a)
                    "C'est noté pour ${Guide.hour(t.at)} : ${Actions.say(JSONObject(action.toString()).also { it.remove("after") }) { house?.names(it) ?: "" }}."
                } else one(action, a)
            } catch (e: TvException) { problems += e; e.message.orEmpty() }
        }
        a.put("at", now()); save(a)
        if (problems.isNotEmpty() && problems.size == said.size) { if (a.getJSONArray("touched").length() == 0) save(null); throw problems[0] }
        return Run(said, problems.map { it.message.orEmpty() })
    }

    /** An action whose time has come. It still belongs to the scenario that scheduled it, if that one is still active. */
    fun later(command: String): String = lock.withLock {
        val action = JSONObject(command.removePrefix(LATER))
        running = true
        try { one(action, load() ?: JSONObject().put("touched", JSONArray()).put("timers", JSONArray()).put("orphan", true)) } finally { running = false; changed() }
    }

    fun atHome(s: Scenario) = s.actions.all { Actions.atHome(it, ::alone) }
    fun touchesHome(s: Scenario) = s.actions.any { it.getString("do") != "wait" && if (it.getString("do") == "order") local.touchesHome(it.getString("text"), inside = true) else Actions.atHome(it, ::alone) }
    fun laterAtHome(command: String) = Actions.atHome(JSONObject(command.removePrefix(LATER)), ::alone)
    private fun alone(order: String) = local.homeOnly(order, inside = true)

    private fun lights(a: JSONObject): List<String> = when (a.getString("do")) {
        "lights" -> house?.reach(a).orEmpty()
        "cinema" -> house?.reach(JSONObject().put("room", a.optString("room"))).orEmpty()
        "order" -> if (local.touchesHome(a.getString("text"), inside = true)) house?.reach(JSONObject().put("room", "")).orEmpty() else emptyList()
        else -> emptyList()
    }

    /** Notes what the scenario may change. What an earlier start already noted is kept. */
    private fun remember(s: Scenario, before: JSONObject) {
        val had = before.optJSONArray("lights")?.map { it }.orEmpty()
        val missing = s.actions.flatMap(::lights).distinct() - had.map { it.getString("id") }.toSet()
        if (missing.isNotEmpty() && house != null) before.put("lights", JSONArray(had + house.capture(missing)))
        if (atHome(s) || before.has("tv")) return
        try { gear.ready() } catch (_: TvException) { return } // its actions will say it themselves
        val tv = gear.tv
        val last = actions.lastTuned
        before.put("tv", JSONObject().put("on", tv.on).put("app", tv.app).put("volume", tv.volume).put("max", tv.volumeMax).put("muted", tv.muted)
            .put("channel", if (actions.onLiveTv(tv.app)) last?.number ?: 0 else 0).put("page", if (tv.app == Handover.PACKAGE) gear.page() else "")
            .also { o -> if (actions.playing != null) actions.station?.let { o.put("radio", JSONObject().put("name", it.name).put("url", it.url)) } })
        if (s.actions.any { it.getString("do") in SCREEN + "music" }) gear.playing()?.let { before.put("music", it) }
    }

    private fun one(action: JSONObject, a: JSONObject): String {
        val what = action.getString("do")
        val known = timers.all.map { it.id }.toSet()
        fun touch(vararg keys: String) {
            val t = a.getJSONArray("touched"); val had = t.strings()
            (keys.toList() - had.toSet()).forEach(t::put); keep(a)
        }
        fun tv(on: Boolean) { a.put("tvOn", on); keep(a) }
        fun awake() { gear.ready(); if (!gear.tv.on) { touch("power"); tv(true); actions.wake() } }
        fun lit() { if (!gear.tv.on) throw TvException("La TV est en veille : « ${say(action)} » n'a pas été fait.") }
        val said = when (what) {
            "lights", "cinema" -> {
                if (house == null || !house.ready) throw TvException(House.NOT_READY)
                touch(*lights(action).map { "light:$it" }.toTypedArray())
                if (what == "cinema") house.cinema(true, action.optString("room")) else house.act(action)
            }
            "power" -> { gear.ready(); touch("power"); val on = action.getBoolean("on"); tv(on); if (on && !gear.tv.on) actions.wake() else actions.power(on) }
            "channel" -> { awake(); touch("screen"); val n = action.getInt("number"); actions.tune(catalog.channels.firstOrNull { it.number == n } ?: Channel(n, action.optString("name").ifEmpty { "chaîne $n" })) }
            "app" -> {
                awake(); touch("screen"); val name = normalize(action.optString("name")); val pkg = action.optString("pkg")
                actions.launch(catalog.apps.firstOrNull { normalize(it.name) == name } ?: catalog.apps.firstOrNull { pkg.isNotEmpty() && it.pkg == pkg } ?: TvApp(action.optString("name"), "", pkg))
            }
            "page" -> { awake(); touch("screen"); val page = action.getString("page"); actions.launchZappette(page).let { if (page == "matin") "Bonjour ! La météo, l'agenda et RTL2 sont sur la TV." else it } }
            "video" -> { awake(); touch("screen"); gear.video(action) }
            "radio" -> { awake(); touch("screen"); if (action.optBoolean("stop")) actions.stopRadio() else actions.playRadio(catalog.stations.firstOrNull { normalize(it.name) == normalize(action.getString("name")) } ?: Station(action.getString("name"), action.optString("url").ifEmpty { throw TvException("La radio « ${action.getString("name")} » n'est plus dans ta liste.") })) }
            "music" -> { if (!action.optBoolean("stop") && action.optString("on") != "phone") { awake(); touch("screen") }; touch("music"); gear.music(action) }
            "volume" -> { gear.ready(); lit(); touch("volume"); actions.setVolume(action.getInt("level")) }
            "mute" -> { gear.ready(); lit(); touch("mute"); actions.mute(action.getBoolean("on")) }
            "key" -> { gear.ready(); lit(); touch("screen"); val key = TvKey.valueOf(action.getString("key")); actions.press(key); Actions.KEYS.getValue(key.name) + "." }
            "wait" -> { val end = action.getInt("seconds") * 10; for (i in 1..end) { if (stop) break; sleep(100) }; "Pause de ${action.getInt("seconds")} secondes." }
            else -> {
                val text = action.getString("text")
                lights(action).takeIf { it.isNotEmpty() }?.let { l -> touch(*l.map { "light:$it" }.toTypedArray()) }
                if (!alone(text)) { gear.ready(); touch("power", "screen", "volume", "mute") }
                val before = gear.tv.on
                (local.order(text) ?: throw TvException("Je ne comprends pas l'ordre « $text ».")).joinToString(" ").also { if (gear.tv.on != before) tv(gear.tv.on) }
            }
        }
        for (t in timers.all) if (t.id !in known) a.getJSONArray("timers").put(t.id)
        keep(a)
        return said
    }

    private fun keep(a: JSONObject) { if (!a.optBoolean("orphan")) save(a) }

    // ---- Back to how it was

    fun undo(): String {
        stop = true
        return lock.withLock {
            stop = false
            val a = load() ?: throw TvException("Aucun scénario n'est actif.")
            running = true
            try { back(a) } finally { running = false; changed() }
        }
    }

    private fun back(a: JSONObject): String {
        val before = a.getJSONObject("before"); val touched = a.getJSONArray("touched").strings().toSet()
        val lamps = before.optJSONArray("lights")?.map { it }.orEmpty().filter { "light:" + it.getString("id") in touched || it.optBoolean("power") }
        val onTv = touched.any { !it.startsWith("light:") }
        val lost = java.util.Collections.synchronizedList(ArrayList<String>())
        var silent = false
        if (touched.any { it in TV }) try { gear.ready() } catch (e: TvException) { if (lamps.isEmpty()) throw e; silent = true; lost += "la TV, qui ne répond pas" }
        // From here on it is given back: a later tap must start the scenario again, not undo it twice.
        save(null)
        a.getJSONArray("timers").let { t -> for (i in 0 until t.length()) timers.cancel(t.getInt(i)) }
        val work = if (lamps.isEmpty() || house == null) null else thread(name = "retour") { lost += try { house.giveBack(lamps) } catch (e: TvException) { listOf("les lumières") } }
        try { if (onTv && !silent) screen(before.optJSONObject("tv"), before.optJSONObject("music"), touched, lost) } catch (e: TvException) { lost += "la TV (${e.message.orEmpty().removeSuffix(".")})" }
        work?.join()
        return "C'est comme avant « ${a.getString("name")} »." + if (lost.isEmpty()) "" else " Sauf : " + lost.joinToString(" ; ") + "."
    }

    private fun screen(b: JSONObject?, music: JSONObject?, touched: Set<String>, lost: MutableList<String>) {
        // Spotify may be playing on the phone: it does not depend on the TV.
        fun sound() { if ("music" in touched || "screen" in touched && music?.optBoolean("playing") == true) try { gear.resume(music) } catch (e: TvException) { lost += "la musique" } }
        if (b == null) { sound(); if (touched.any { it in TV }) lost += "la TV, dont l'état d'avant n'est pas connu"; return }
        fun level() {
            if (!gear.tv.on) return
            if ("volume" in touched && b.optInt("max") > 0) try { actions.setVolume(Math.round(b.getInt("volume") * 100f / b.getInt("max"))) } catch (e: TvException) { lost += "le volume" }
            if ("mute" in touched || gear.tv.muted != b.getBoolean("muted") && "volume" in touched) actions.mute(b.getBoolean("muted"))
        }
        val radio = b.optJSONObject("radio")
        if ("screen" in touched && actions.playing != null && actions.playing != radio?.getString("name")) try { actions.stopRadio() } catch (_: TvException) { lost += "la radio, à arrêter à la main" }
        if (!b.getBoolean("on")) {
            level(); sound()
            if (("power" in touched || "screen" in touched) && gear.tv.on) actions.power(false)
            return
        }
        val woken = "power" in touched && !gear.tv.on
        if (woken) actions.wake()
        if ("screen" in touched || woken) reopen(b, radio, lost)
        sound(); level()
    }

    private fun reopen(b: JSONObject, radio: JSONObject?, lost: MutableList<String>) {
        val app = b.getString("app")
        val known = catalog.apps.firstOrNull { it.pkg == app }
        try {
            when {
                radio != null -> if (actions.playing != radio.getString("name")) actions.playRadio(Station(radio.getString("name"), radio.getString("url")))
                b.optInt("channel") > 0 -> b.getInt("channel").let { n -> actions.tune(catalog.channels.firstOrNull { it.number == n } ?: Channel(n, "chaîne $n")) }
                app == Handover.PACKAGE -> actions.launchZappette(b.optString("page").takeIf { it in Handover.PAGES } ?: "ici")
                app.isEmpty() || "launcher" in app || app == CAST -> { actions.press(TvKey.HOME); if (app.isEmpty()) lost += "l'appli d'avant, que la TV n'indique pas" }
                else -> {
                    val name = known?.name ?: Icons.nameOf(app)
                    if (gear.tv.app != app) actions.launch(known ?: TvApp(name, "", app))
                    if (!actions.onLiveTv(app)) lost += "ce qui passait dans $name, à reprendre dans l'appli" else lost += "la chaîne d'avant, que la TV n'indique pas"
                }
            }
        } catch (e: TvException) { lost += (known?.name ?: "l'écran d'avant") }
    }

    /**
     * The TV has just been turned on or off. By the scenario itself, nothing changes; by someone else, the evening has moved on:
     * tapping "Bonne nuit" the next day must start it, not turn everything back on. Call from a background task.
     */
    fun powerChanged() {
        if (load() == null) return
        sleep(5000) // a TV that restarts or changes input sometimes reports itself off for a moment
        val a = load() ?: return
        if (running || a.getJSONArray("touched").strings().none { it in TV }) return
        if (gear.tv.link == Link.CONNECTED && gear.tv.on != a.optBoolean("tvOn")) { save(null); changed() }
    }

    companion object {
        /** Prefix of a delayed action in the timers. */
        const val LATER = "action:"
        private const val ACTIVE = "scenarios.active"
        private const val LIFE = 6 * 3_600_000L
        private const val CAST = "com.google.android.apps.mediashell"
        private val SCREEN = setOf("channel", "app", "page", "video", "radio", "key", "order")
        private val TV = setOf("power", "screen", "volume", "mute")
    }
}
