package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject

class Tool(
    val name: String,
    val title: String,
    val description: String,
    val schema: JSONObject,
    val readOnly: Boolean = false,
    val needsTv: Boolean = true,
    val run: (JSONObject) -> String,
)

/** What the person reads: the sentence, without the screen content meant for the AI. */
fun brief(output: String): String = if (output.startsWith("[") || output.startsWith("{") || output.startsWith(Tools.IMAGE)) "" else output.substringBefore(" Écran affiché ensuite : ").let { if (" | " in it || "{\"" in it) it.substringBefore(" : ").removeSuffix(".") + "." else it }

/** The tools offered to the AI. A single definition, used by the MCP server and the built-in assistant. */
class Tools(
    private val actions: TvActions,
    private val catalog: Catalog,
    private val guide: Guide,
    private val timers: Timers,
    private val local: LocalCommands,
    private val state: () -> TvState,
    private val ready: () -> Unit,
    /** Tools that go through adb, offered to the AI but usable only with the consent given on the TV. */
    extra: List<Tool> = emptyList(),
    /** Controls the TV's Zappette app. */
    private val pilot: PilotClient? = null,
) {

    val all: List<Tool> = listOf(
        Tool(
            "tv_status", "État de la TV",
            "Renvoie l'état de la TV (allumée, appli à l'écran, volume, radio en cours) et la liste des chaînes, applis et radios disponibles. " +
                "channel est la chaîne lue à l'écran si confirmed_on_screen, sinon seulement la dernière demandée par Zappette ; tv_guide dit ce qui y passe.",
            schema(), readOnly = true,
        ) { status().toString() },
        Tool(
            "tv_power", "Allumer ou éteindre",
            "Allume ou éteint la TV.",
            schema("action" to choice("on, off, ou toggle pour inverser", "on", "off", "toggle"), required = listOf("action")),
        ) { a -> actions.power(when (a.word("action")) { "on" -> true; "off" -> false; "toggle" -> null; else -> bad("action") }) },
        Tool(
            "tv_volume", "Régler le son",
            "Règle le son. set fixe le volume en pourcentage (value de 0 à 100) ; up et down le changent de value crans (3 par défaut).",
            schema(
                "action" to choice("Ce qu'il faut faire", "set", "up", "down", "mute", "unmute"),
                "value" to integer("Pourcentage pour set, nombre de crans pour up et down", 0, 100),
                required = listOf("action"),
            ),
        ) { a ->
            when (a.word("action")) {
                "set" -> actions.setVolume(if (a.has("value")) a.getInt("value") else bad("value"))
                "up" -> actions.changeVolume(a.optInt("value", 3).coerceIn(1, 50))
                "down" -> actions.changeVolume(-a.optInt("value", 3).coerceIn(1, 50))
                "mute" -> actions.mute(true)
                "unmute" -> actions.mute(false)
                else -> bad("action")
            }
        },
        Tool(
            "tv_channel", "Changer de chaîne",
            "Change de chaîne : celles de tv_status, et avec OQEE toute autre chaîne de Free. channel accepte un nom (« Arte »), un numéro (« 7 »), ou next, previous, last (chaîne précédente regardée).",
            schema("channel" to string("Nom, numéro, next, previous ou last"), required = listOf("channel")),
        ) { a ->
            when (val channel = a.text("channel")) {
                "next" -> { actions.press(TvKey.CHANNEL_UP); "Chaîne suivante." }
                "previous" -> { actions.press(TvKey.CHANNEL_DOWN); "Chaîne précédente." }
                "last" -> { actions.press(TvKey.LAST_CHANNEL); "Retour à la dernière chaîne regardée." }
                else -> actions.tune(channel)
            }
        },
        Tool(
            "tv_launch_app", "Ouvrir une appli",
            "Ouvre une appli de la TV, ou un raccourci de la personne, par son nom : Netflix, Films Netflix, Disney+, YouTube… tv_status donne la liste.",
            schema("app" to string("Nom de l'appli"), required = listOf("app")),
        ) { a -> actions.launch(a.text("app")) },
        Tool(
            "tv_open_link", "Ouvrir un lien",
            "Ouvre un lien directement dans son appli sur la TV : un film ou une série Netflix (https://www.netflix.com/title/<numéro>), " +
                "une vidéo YouTube (https://www.youtube.com/watch?v=<identifiant>), une recherche YouTube " +
                "(https://www.youtube.com/results?search_query=<mots>), spotify:playlist:…. Le numéro ou l'identifiant doit venir d'une page web " +
                "ou de la personne : n'en invente jamais. Films Netflix : ${Catalog.NETFLIX_MOVIES}, séries : ${Catalog.NETFLIX_SERIES}.",
            schema("url" to string("Lien à ouvrir"), required = listOf("url")),
        ) { a -> actions.openLink(a.text("url")) },
        Tool(
            "tv_zappette", "Piloter l'appli Zappette de la TV",
            "Commande l'appli Zappette installée sur la TV, et l'ouvre si besoin ; cela remplace ce qui est à l'écran. " +
                "page affiche une page en grand (programmes, météo, agenda, musique, photos, lumières…). search cherche text partout. ask pose text à Claude sur la TV. " +
                "video lance une vidéo YouTube dans son lecteur, queue l'ajoute à la suite : text est un titre ou un lien. film affiche la fiche du titre text ; follow et unfollow suivent ou non une série. " +
                "evening_on baisse les lumières pour un film, evening_off les rétablit. play, pause, next, previous, back, forward, seek, speed, captions_on, captions_off et stop agissent sur la vidéo en cours ; " +
                "music_toggle, music_next et music_previous sur la musique. status dit ce que l'appli montre. La première fois, la personne doit autoriser l'appareil sur la TV.",
            schema(
                "action" to choice("Ce qu'il faut faire", *ZAPPETTE),
                "page" to choice("Page, pour page", *Handover.PAGES.keys.toTypedArray()),
                "text" to string("Mots cherchés, question, titre ou lien, pour search, ask, video, queue, film, follow et unfollow"),
                "seconds" to integer("Position dans la vidéo en secondes, pour seek", 0, 86_400),
                "speed" to choice("Vitesse, pour speed", *Pilot.SPEEDS.map { it.toString().removeSuffix(".0") }.toTypedArray()),
                required = listOf("action"),
            ),
        ) { a -> zappette(a) },
        Tool(
            "tv_radio", "Écouter la radio",
            "Lance une station de radio sur la TV, ou arrête celle en cours. Une station absente de la liste est cherchée dans un annuaire public.",
            schema(
                "action" to choice("play ou stop", "play", "stop"),
                "station" to string("Nom de la station, requis pour play"),
                required = listOf("action"),
            ),
        ) { a -> when (a.word("action")) { "play" -> actions.playRadio(a.text("station")); "stop" -> actions.stopRadio(); else -> bad("action") } },
        Tool(
            "tv_record", "Enregistrer",
            "Démarre ou arrête l'enregistrement de la chaîne TNT à l'écran. Exige une clé USB sur la TV ; ne marche pas dans Netflix, Disney+, etc.",
            schema("action" to choice("start ou stop", "start", "stop"), required = listOf("action")),
        ) { a -> actions.record(when (a.word("action")) { "start" -> true; "stop" -> false; else -> bad("action") }) },
        Tool(
            "tv_playback", "Contrôler la lecture",
            "Contrôle la vidéo ou la musique en cours.",
            schema("action" to choice("Commande de lecture", *PLAYBACK.keys.toTypedArray()), required = listOf("action")),
        ) { a -> actions.press(PLAYBACK[a.word("action")] ?: bad("action")) },
        Tool(
            "tv_press_key", "Appuyer sur une touche",
            "Appuie sur une touche de la télécommande, pour naviguer dans les menus. Préfère les autres outils quand ils suffisent. " +
                "Dans une vidéo OQEE sans commandes affichées, BACK quitte OQEE.",
            schema(
                "key" to choice("Touche", *TvKey.values().map { it.name }.toTypedArray()),
                "times" to integer("Nombre d'appuis, 1 par défaut", 1, 50),
                "hold" to JSONObject().put("type", "boolean").put("description", "Appui long"),
                required = listOf("key"),
            ),
        ) { a -> (TvKey.parse(a.text("key")) ?: bad("key")).let { if (a.optBoolean("hold")) actions.hold(it) else actions.press(it, a.optInt("times", 1)) } },
        Tool(
            "tv_guide", "Programme TV",
            "Donne les programmes de la TNT française : titre, horaires, genre et résumé. Utilise-le avant de recommander quelque chose à regarder. " +
                "Avec search, cherche les prochaines diffusions d'un titre jusqu'à demain soir ; cela ne dit rien des replays.",
            schema(
                "when" to choice("now (en ce moment, et la suite), tonight (ce soir) ou tomorrow (demain soir)", "now", "tonight", "tomorrow"),
                "channel" to string("Nom ou numéro d'une chaîne ; toutes les chaînes si absent, sans les résumés"),
                "search" to string("Mots d'un titre à chercher, à la place de when"),
            ),
            readOnly = true, needsTv = false,
        ) { a -> (if (a.optString("search").isNotBlank()) coming(a.getString("search")) else programmes(a.optString("when").ifBlank { "now" }.lowercase(), a.optString("channel"))).toString() },
        Tool(
            "tv_scenario", "Lancer un scénario",
            "Lance un scénario enregistré par la personne. tv_status donne leur liste. undo remet tout comme avant le scénario actif, sans name.",
            schema("name" to string("Nom du scénario"), "undo" to JSONObject().put("type", "boolean").put("description", "Remettre comme avant")),
        ) { a ->
            if (a.optBoolean("undo")) return@Tool local.run("annule le scénario")?.joinToString(" ") ?: throw TvException("Aucun scénario n'est actif.")
            val scenario = catalog.findScenario(a.text("name")) ?: throw TvException("Scénario inconnu. Scénarios : ${catalog.scenarios.joinToString { it.name }}.")
            local.run(scenario.name)?.joinToString(" ") ?: throw TvException("Le scénario « ${scenario.name} » ne peut pas être lancé ici.")
        },
        Tool(
            "tv_timer", "Programmer un ordre",
            "Programme un ordre pour plus tard, par exemple éteindre dans 30 minutes ou enregistrer une chaîne à 21h10. " +
                "command est un ordre simple en français : « éteins », « mets TF1 », « enregistre France 2 », « arrête l'enregistrement », « volume à 15 ».",
            schema(
                "action" to choice("add, list ou cancel (annule id, ou tout si absent)", "add", "list", "cancel"),
                "command" to string("Ordre à exécuter, requis pour add"),
                "minutes" to integer("Délai en minutes", 1, 1440),
                "time" to string("Ou heure de Paris, au format 21h05 ou 21:05"),
                "id" to integer("Ordre à annuler", 1, 1_000_000),
                required = listOf("action"),
            ),
            needsTv = false,
        ) { a ->
            when (a.word("action")) {
                "add" -> local.schedule(moment(a), a.text("command"))
                "list" -> timers.json().toString()
                "cancel" -> "${timers.cancel(if (a.has("id")) a.getInt("id") else null)} ordre(s) annulé(s)."
                else -> bad("action")
            }
        },
        Tool(
            "tv_type_text", "Écrire du texte",
            "Écrit du texte dans le champ sélectionné sur la TV, par exemple une recherche YouTube.",
            schema("text" to string("Texte à écrire"), required = listOf("text")),
        ) { a -> actions.type(a.text("text")) },
    ) + extra

    /** A tool that only reads need not clutter the conversation. */
    fun quiet(name: String) = all.any { it.name == name && it.readOnly }

    /** One command at a time: two AIs (or two requests) must not mix their key presses. */
    @Synchronized
    fun call(name: String, arguments: JSONObject): String {
        val tool = all.firstOrNull { it.name == name } ?: throw IllegalArgumentException("Outil inconnu : $name")
        // Reading the state must also be able to answer "unreachable" rather than fail.
        if (tool.needsTv) try { ready() } catch (e: TvException) { if (!tool.readOnly) throw e }
        return try {
            tool.run(arguments)
        } catch (e: org.json.JSONException) {
            throw TvException("Paramètres invalides : ${e.message}", e)
        }
    }

    private fun status(): JSONObject {
        actions.look()
        val s = state()
        return JSONObject()
            .put("connected", s.link == Link.CONNECTED)
            .put("problem", when (s.link) {
                Link.CONNECTED -> JSONObject.NULL
                Link.NEEDS_PAIRING -> AndroidTvRemote.NOT_RECOGNISED
                else -> "La TV ne répond pas. Elle est peut-être éteinte, ou sur un autre réseau."
            })
            .put("on", s.on)
            .put("model", s.model)
            .put("current_app", catalog.apps.firstOrNull { it.pkg == s.app }?.name ?: s.app)
            .put("channel", actions.lastTuned?.let { last ->
                JSONObject().put("number", last.number).put("name", catalog.channels.firstOrNull { it.number == last.number }?.name ?: "").put("at", Guide.hour(last.at))
                    .put("confirmed_on_screen", last.seen)
            } ?: JSONObject.NULL)
            .put("volume_percent", if (s.volumeMax > 0) s.volume * 100 / s.volumeMax else JSONObject.NULL)
            .put("muted", s.muted)
            .put("radio_playing", actions.playing ?: JSONObject.NULL)
            .put("channels", catalog.channels.toJson { put("number", it.number).put("name", it.name) })
            .put("apps", JSONArray(catalog.apps.map { it.name }))
            .put("radios", JSONArray(catalog.stations.map { it.name }))
            .put("scenarios", local.scenarios?.let { s -> JSONArray(catalog.scenarios.map { JSONObject().put("name", it.name).put("does", s.summary(it)).put("active", it.name == s.active) }) } ?: JSONArray())
            .put("timers", timers.json())
    }

    /** A page alone goes through a link, without authorisation; everything else through the encrypted channel. */
    private fun zappette(a: JSONObject): String {
        val action = a.optString("action").trim().lowercase().ifEmpty { "page" }
        if (action == "page") return a.word("page").let { if (it in Handover.PAGES) actions.showPage(it) else bad("page") }
        val tv = pilot ?: throw TvException("Cette commande n'est pas disponible ici.")
        return when (action) {
            "status" -> tv.state().toString()
            "search" -> tv.send(Pilot.order("search").put("query", a.text("text")))
            "ask" -> tv.send(Pilot.order("ask").put("text", a.text("text")))
            "video", "queue" -> tv.send(Pilot.order("video").put("query", a.text("text")).put("add", action == "queue"))
            "film" -> tv.send(Pilot.order("film").put("title", a.text("text")))
            "follow", "unfollow" -> tv.send(Pilot.order("follow").put("title", a.text("text")).put("on", action == "follow"))
            "evening_on", "evening_off" -> tv.send(Pilot.order("evening").put("on", action == "evening_on"))
            "seek" -> tv.send(Pilot.order("seek").put("at", if (a.has("seconds")) a.getInt("seconds") else bad("seconds")))
            "speed" -> tv.send(Pilot.order("speed").put("value", a.optDouble("speed").takeIf { it in Pilot.SPEEDS } ?: bad("speed")))
            "captions_on", "captions_off" -> tv.send(Pilot.order("captions").put("on", action == "captions_on"))
            "music_toggle", "music_next", "music_previous" -> tv.send(Pilot.order("music").put("key", action.removePrefix("music_")))
            "stop" -> tv.send(Pilot.order("stop"))
            in Pilot.KEYS -> tv.send(Pilot.order("key").put("key", action))
            else -> bad("action")
        }
    }

    private fun coming(query: String): JSONArray = guide.search(catalog.channels, query).take(20)
        .ifEmpty { throw TvException("Rien de tel d'ici demain soir sur tes chaînes.") }
        .toJson { (c, s) -> put("channel", c.name).put("title", s.title).put("day", java.text.SimpleDateFormat("EEEE", java.util.Locale.FRENCH).apply { timeZone = java.util.TimeZone.getTimeZone("Europe/Paris") }.format(java.util.Date(s.start))).put("from", Guide.hour(s.start)).put("to", Guide.hour(s.end)).put("description", s.description.take(200)) }

    private fun programmes(moment: String, query: String): JSONArray {
        val only = if (query.isBlank()) null else catalog.findChannel(query) ?: throw TvException("Chaîne « $query » inconnue.")
        val result = JSONArray()
        for (channel in only?.let(::listOf) ?: catalog.channels) {
            val shows = when (moment) {
                "now" -> listOfNotNull(guide.at(channel.name, guide.now()), guide.after(channel.name, guide.now()))
                "tonight" -> listOfNotNull(guide.evening(channel.name))
                "tomorrow" -> listOfNotNull(guide.evening(channel.name, tomorrow = true))
                else -> bad("when")
            }
            if (shows.isEmpty()) continue
            val list = JSONArray()
            shows.forEach { show ->
                val json = JSONObject().put("title", show.title).put("from", Guide.hour(show.start)).put("to", Guide.hour(show.end)).put("category", show.category)
                if (show.rating > 0) json.put("telerama_stars", show.rating)
                list.put(if (only != null) json.put("description", show.description) else json)
            }
            result.put(JSONObject().put("number", channel.number).put("channel", channel.name).put("shows", list))
        }
        if (result.length() == 0) throw TvException("Le guide TV ne connaît pas ${only?.name ?: "ces chaînes"}.")
        return result
    }

    private fun moment(a: JSONObject): Long {
        if (a.has("minutes")) return guide.now() + a.getInt("minutes").coerceIn(1, 1440) * 60_000L
        val (hour, minute) = Regex("(\\d{1,2})\\s*[h:]\\s*(\\d{2})?").matchEntire(a.text("time"))?.destructured ?: bad("time")
        if (hour.toInt() > 23 || (minute.toIntOrNull() ?: 0) > 59) bad("time")
        val today = guide.clock(hour.toInt(), minute.toIntOrNull() ?: 0)
        return if (today > guide.now()) today else today + 24 * 3_600_000L
    }

    internal companion object {
        /** A tool that returns an image starts its answer this way; the rest is base64. */
        const val IMAGE = "image/jpeg;base64,"

        private val ZAPPETTE = arrayOf(
            "page", "search", "ask", "video", "queue", "film", "follow", "unfollow", "evening_on", "evening_off", "play", "pause", "next", "previous", "back", "forward",
            "seek", "speed", "captions_on", "captions_off", "stop", "music_toggle", "music_next", "music_previous", "status",
        )
        val PLAYBACK = linkedMapOf(
            "play" to TvKey.PLAY, "pause" to TvKey.PAUSE, "play_pause" to TvKey.PLAY_PAUSE, "stop" to TvKey.STOP,
            "next" to TvKey.NEXT, "previous" to TvKey.PREVIOUS, "rewind" to TvKey.REWIND, "forward" to TvKey.FORWARD,
        )

        fun JSONObject.text(key: String): String = (opt(key) ?: bad(key)).toString().trim().ifEmpty { bad(key) }
        fun JSONObject.word(key: String): String = text(key).lowercase()
        fun bad(key: String): Nothing = throw TvException("Paramètre « $key » absent ou invalide.")

        fun schema(vararg properties: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
            val o = JSONObject().put("type", "object").put("properties", JSONObject().also { p -> properties.forEach { (k, v) -> p.put(k, v) } })
            if (required.isNotEmpty()) o.put("required", JSONArray(required))
            return o.put("additionalProperties", false)
        }

        fun string(description: String): JSONObject = JSONObject().put("type", "string").put("description", description)
        fun choice(description: String, vararg values: String): JSONObject = string(description).put("enum", JSONArray(values.toList()))
        fun integer(description: String, min: Int, max: Int): JSONObject =
            JSONObject().put("type", "integer").put("description", description).put("minimum", min).put("maximum", max)
    }
}
