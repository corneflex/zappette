package fr.zappette.core

import java.text.Normalizer

/** Understands common orders in French, without a network or API key. Returns null as soon as any part escapes it. */
class LocalCommands(
    private val actions: TvActions, private val catalog: Catalog, private val guide: Guide, private val timers: Timers,
    /** Opens a search on the TV: "youtube" or "google", then the words searched. */
    private val search: ((String, String) -> String)? = null,
    /** Starts a title in an app. */
    private val watch: ((String, String) -> String)? = null,
    /** Controls OQEE's player: restart, live or seek, then the seconds. */
    private val player: ((String, Int) -> String)? = null,
    /** Recognises an order for the home's lights. */
    private val home: ((String) -> (() -> String)?)? = null,
    /** Controls the TV's Zappette app. */
    private val pilot: ((org.json.JSONObject) -> String)? = null,
) {

    /** Runs saved scenarios. Set by [Scenarios] itself. */
    internal var scenarios: Scenarios? = null

    private fun scenario(text: String): Scenario? = if (scenarios == null) null else catalog.findScenario(plain(text).replace(LAUNCH, ""))

    /** An order inside a scenario: it cannot start another scenario. */
    internal fun order(text: String): List<String>? = steps(text, 1)?.map { it() }

    fun run(text: String): List<String>? {
        if (text.startsWith(Scenarios.LATER)) return scenarios?.let { listOf(it.later(text)) }
        scenario(text)?.let { return scenarios!!.start(it) }
        return steps(text, 0)?.map { it() }
    }

    /** Says whether the order would be understood, without running it. */
    fun understands(text: String) = steps(text, 0) != null

    /** Steps of a sentence or scenario, without their due time. */
    private fun parts(text: String): List<String> {
        val t = plain(text)
        val whole = t
        if (home?.invoke(later(whole)?.second ?: whole) != null) return listOf(later(whole)?.second ?: whole)
        return whole.split(SPLIT).filter { it.isNotBlank() }.map { later(it.trim())?.second ?: it.trim() }
    }

    /** The sentence is understood in full and mentions the lights at least once. */
    /** [inside] a scenario, another one's name means nothing: one that names itself would never end. */
    fun touchesHome(text: String, inside: Boolean = false): Boolean = scenario(text)?.takeIf { !inside }?.let { scenarios!!.touchesHome(it) } ?: if (text.startsWith(Scenarios.LATER)) scenarios!!.laterAtHome(text) else parts(text).any { home?.invoke(it) != null } && if (inside) steps(text, 1) != null else understands(text)

    /** Nothing in it concerns the TV: it can stay off. */
    fun homeOnly(text: String, inside: Boolean = false): Boolean = scenario(text)?.takeIf { !inside }?.let { scenarios!!.atHome(it) } ?: if (text.startsWith(Scenarios.LATER)) scenarios!!.laterAtHome(text) else parts(text).let { p -> p.isNotEmpty() && p.all { home?.invoke(it) != null } }

    private fun steps(text: String, depth: Int): List<() -> String>? {
        if (depth == 0) scenario(text)?.let { s -> return listOf({ scenarios!!.start(s).joinToString(" ") }) }
        if (depth == 0 && scenarios != null && UNDO.matches(plain(text))) return listOf({ scenarios!!.undo() })

        // "… dans 30 minutes" or "… à 21h05" at the end of a sentence: everything before it waits for that moment.
        val plain = plain(text)
        if (depth == 0) later(plain)?.let { (at, command) ->
            if (!known(command)) return null
            return listOf({ schedule(at, command) })
        }
        // Before splitting on "et" and "puis": what is searched or asked may contain them.
        if (pilot != null) Pilot.asked(plain)?.let { order -> return listOf({ pilot.invoke(order) }) }
        home?.invoke(plain)?.let { return listOf(it) } // "éteins le salon et la cuisine" is a single order
        val parts = plain.split(SPLIT).filter { it.isNotBlank() }
        val steps = parts.map { part ->
            later(part.trim())?.let { (at, command) -> parse(command)?.let { { schedule(at, command) } } } ?: parse(part.trim())
                ?: return title(plain)?.let(::listOf) // "Tom et Jerry" is not two orders
        }
        return steps.ifEmpty { null }
    }

    fun schedule(at: Long, command: String): String {
        if (!known(command)) throw TvException("Je n'ai pas compris l'ordre « $command ».")
        val timer = timers.add(at, command)
        return "C'est noté pour ${Guide.hour(timer.at)} : $command."
    }

    /** A scenario is scheduled by its name: its delayed steps thus keep their own delay. */
    private fun known(command: String) = catalog.findScenario(command) != null || steps(command, 1) != null

    /** Separates the order from its due time. */
    private fun later(t: String): Pair<Long, String>? {
        DELAY.find(t)?.let { m ->
            val (amount, unit, half) = m.destructured
            val count = amount.toIntOrNull() ?: if (amount.startsWith("une demi")) 0 else 1
            val minutes = if (amount.startsWith("une demi")) 30 else (if (unit.startsWith("h")) count * 60 else count) + if (half.isEmpty()) 0 else 30
            return if (minutes == 0) null else guide.now() + minutes * 60_000L to t.removeRange(m.range).trim()
        }
        CLOCK.find(t)?.let { m ->
            val (hour, minute) = m.destructured
            if (hour.toInt() > 23 || (minute.toIntOrNull() ?: 0) > 59) return null
            val today = guide.clock(hour.toInt(), minute.toIntOrNull() ?: 0)
            return (if (today > guide.now()) today else today + 24 * 3_600_000L) to t.removeRange(m.range).trim()
        }
        return null
    }

    /** "Qu'est-ce qu'il y a ce soir sur Arte ?" */
    private fun programme(t: String): () -> String {
        val tomorrow = Regex("\\bdemain\\b").containsMatchIn(t)
        val evening = tomorrow || Regex("\\bsoir(?:ee)?\\b").containsMatchIn(t)
        val target = t.replace(QUESTION, " ").cleaned()
        val channel = if (target.length < 2) null else catalog.findChannel(target)
        return {
            val lines = (if (channel != null) listOf(channel) else catalog.channels.sortedByDescending { it.favorite }).mapNotNull { c ->
                val show = if (evening) guide.evening(c.name, tomorrow) else guide.at(c.name, guide.now())
                show?.let { "${c.name} : ${it.title}, ${if (evening) "à ${Guide.hour(it.start)}" else "jusqu'à ${Guide.hour(it.end)}"}" }
            }
            when {
                lines.isEmpty() -> "Le guide TV ne connaît pas ${channel?.name ?: "ces chaînes"}."
                channel != null -> lines[0] + "."
                else -> lines.take(12).joinToString("\n")
            }
        }
    }

    /** "C'est quoi ce que je regarde ?" */
    private fun watching(): String {
        actions.look()
        val channel = actions.lastTuned?.let { last -> catalog.channels.firstOrNull { it.number == last.number } }
            ?: return "Je ne sais pas : la TV n'indique pas sa chaîne. Demande-la par son nom et je m'en souviendrai."
        val show = guide.at(channel.name, guide.now())
        val known = if (actions.lastTuned?.seen == true) "À l'écran" else "Dernière chaîne demandée"
        return "$known : ${channel.name}." + if (show == null) "" else " En ce moment : ${show.title}, jusqu'à ${Guide.hour(show.end)}."
    }

    private fun parse(t: String): (() -> String)? {
        val number = Regex("\\d+").find(t)?.value?.toInt()
        fun has(pattern: String) = Regex("\\b(?:$pattern)").containsMatchIn(t)

        // "Matin" is often run with the TV off.
        Handover.asked(t)?.let { page -> return { if (page == "matin") actions.launchZappette(page).let { "Bonjour ! La météo, l'agenda et RTL2 sont sur la TV." } else actions.showPage(page) } }
        title(t)?.let { return it }
        home?.invoke(t)?.let { return it }
        jump(t)?.let { return it }
        return when {
            WATCHING.containsMatchIn(t) -> ::watching
            QUESTION.containsMatchIn(t) -> programme(t)
            has("annule|supprime") && has("minuterie|programmation|rappel|tout\\b") ->
                ({ if (timers.cancel(null) > 0) "Les ordres programmés sont annulés." else "Rien n'était programmé." })
            has("attends?") && number != null -> ({ Thread.sleep(number.coerceIn(1, 60) * 1000L); "Pause de $number secondes." })
            has("arrete|stop|coupe|termine") && has("enregistre") -> ({ actions.record(false) })
            has("enregistre") -> {
                val target = t.replace(Regex(".*\\benregistre\\w*\\b"), "").cleaned()
                val channel = if (target.isEmpty()) null else catalog.findChannel(target) ?: return null
                ({ if (channel != null) { actions.tune(channel); Thread.sleep(4000) }; actions.record(true) })
            }
            has("arrete|stop|coupe|eteins?") && has("radio") -> ({ actions.stopRadio() })

            has("remets?|retabli\\w*|reactive\\w*") && has("son\\b") -> ({ actions.mute(false) })
            has("coupe|muet|mute|silence|chut") && !has("tele|tv") -> ({ actions.mute(true) })
            has("volume|son\\b") && number != null && !has("de \\d") -> ({ actions.setVolume(number) })
            has("monte|augmente|plus fort") -> ({ actions.changeVolume(number ?: 4) })
            has("baisse|diminue|moins fort") -> ({ actions.changeVolume(-(number ?: 4)) })

            has("eteins?|eteindre") && ALL_OFF.matches(t.replace(Regex("\\b(?:eteins?|eteindre)\\b"), " ").cleaned()) -> ({ actions.power(false) })
            has("allume") && t.cleaned().isEmpty() -> ({ actions.power(true) })

            has("chaine (?:suivante|d.apres)") -> ({ actions.press(TvKey.CHANNEL_UP); "Chaîne suivante." })
            has("chaine (?:precedente|d.avant)") -> ({ actions.press(TvKey.CHANNEL_DOWN); "Chaîne précédente." })
            has("pause") -> ({ actions.press(TvKey.PAUSE); "En pause." })
            has("reprends?|lecture|play\\b") -> ({ actions.press(TvKey.PLAY); "Lecture reprise." })
            has("accueil") -> ({ actions.press(TvKey.HOME); "Retour à l'accueil." })
            t == "retour" -> ({ actions.press(TvKey.BACK); "Retour." })

            else -> {
                val wantsRadio = has("radio|ecoute")
                val target = t.cleaned()
                val station = catalog.findStation(target) ?: catalog.findStation("$target radio")
                val app = catalog.findApp(target)
                val channel = catalog.findChannel(target)
                when {
                    target.isEmpty() -> null
                    wantsRadio && station != null -> ({ actions.playRadio(station) })
                    app != null -> ({ actions.launch(app) })
                    channel != null -> ({ actions.tune(channel) })
                    station != null -> ({ actions.playRadio(station) })
                    else -> null
                }
            }
        }
    }

    /** "Mets Tom et Jerry sur YouTube", "cherche Lupin sur Netflix". */
    private fun title(t: String): (() -> String)? {
        val look = search ?: return null
        val (verb, words, where) = TITLE.find(t)?.destructured ?: return null
        val open = watch
        return {
            when {
                where == "youtube" -> look("youtube", words)
                where == "oqee" || where == "free" -> look("oqee", words).substringBefore(" : ") + "."
                open != null && !SEARCHING.matches(verb) -> open(words, where)
                // Netflix does not accept a search by link: Google TV does it, and offers to open it in the app.
                else -> look("google", words) + " Choisis l'appli dans les résultats."
            }
        }
    }

    /** "Reprends du début", "reviens au direct", "recule de 2 minutes". */
    private fun jump(t: String): (() -> String)? {
        val go = player ?: return null
        if (RESTART.matches(t)) return { go("restart", 0) }
        if (LIVE.matches(t)) return { go("live", 0) }
        val (verb, amount, unit) = JUMP.matchEntire(t)?.destructured ?: return null
        val count = amount.toIntOrNull() ?: 1
        val seconds = count * (if (unit.startsWith("h")) 3600 else if (unit.startsWith("m")) 60 else 1)
        return { go("seek", if (verb.startsWith("av")) seconds else -seconds) }
    }

    private fun String.cleaned() = replace(FILLER, " ").replace(Regex("\\s+"), " ").trim().replace(Regex("^la (\\d+)$"), "$1")

    internal companion object {
        private val LAUNCH = Regex("^(?:lance|demarre|mets|active)?(?: le scenario)? ")
        private val UNDO = Regex("(?:annule|arrete|stoppe?|termine|quitte|desactive) (?:le |mon |ce )?scenario(?: .+)?|(?:remets?|reviens|retourne)(?: tout)?(?: a l'etat d'avant| comme (?:avant|c'etait))|fin du scenario")
        private val SPLIT = Regex("\\s*(?:,|;|\\bet puis\\b|\\bpuis\\b|\\bet\\b)\\s*")
        /** "Éteins le garage" must not turn the TV off. */
        private val ALL_OFF = Regex("(?:(?:ma|cette|toute?|tele\\w*|tv|poste|ecran|maintenant|completement) ?)*")
        val TITLE = Regex("^(cherche|recherche|trouve|mets?|lance|ouvre|joue)(?:[- ]moi)? (\\S.*) (?:sur|dans) (netflix|youtube|prime video|disney\\+?|disney plus|oqee|free)$")
        val SEARCHING = Regex("cherche|recherche|trouve")
        val RESTART = Regex("(?:reprends?|remets?|relance|reviens|recommence|retourne)(?: (?:l'emission|le programme|le film|la lecture))?(?: (?:du|au|depuis le)) debut|recommence|depuis le debut")
        val LIVE = Regex("(?:reviens|retourne|remets?|repasse|retour)(?: (?:au|en|le)) direct")
        val JUMP = Regex("(recule|reviens en arriere|avance)(?: de | d'| )(\\d{1,4}|une?) ?(secondes?|s|minutes?|min|mn|heures?|h)")
        val DELAY = Regex("\\s*\\bdans (\\d{1,3}|une? demi[ -]|une?) ?(minutes?|min|mn|heures?|h)\\b( et demie)?$")
        val CLOCK = Regex("\\s*\\ba (\\d{1,2}) ?h(?:eures?)? ?(\\d{2})?$")
        val WATCHING = Regex("\\b(?:je regarde|on regarde|quelle chaine|a l'ecran)\\b")
        val QUESTION = Regex("\\b(?:qu'?est[- ]ce qu\\S*(?: il)?(?: y a| passe)?|qu'?y a[- ]t[- ]il|il y a quoi|(?:c'est )?quoi|quel(?:s|le|les)? (?:est |sont )?(?:le |les )?(?:films?|programmes?|emissions?)|programmes?|guide|ce soir|demain(?: soir)?|en ce moment|maintenant)\\b(?: a la (?:tele|tv))?")
        val FILLER = Regex(
            "\\b(?:mets?|mettre|met[s ]?moi|moi|passe|zappe|va|vas|lance|ouvre|demarre|ecoute|regarde|affiche|allume|je veux|peux tu|tu peux|" +
                "s'il te plait|stp|sur|dans|la chaine|chaine|la radio|radio|l'appli(?:cation)?|appli(?:cation)?|la tele|la tv|le|numero)\\b",
        )

        fun plain(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace('’', '\'').replace(Regex("[.!?\"«»%]"), " ").trim()
    }
}
