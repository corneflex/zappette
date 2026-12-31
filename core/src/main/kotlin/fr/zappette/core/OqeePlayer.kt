package fr.zappette.core

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Le lecteur et les menus d'OQEE, avec les gestes mesurés sur cette TV dans le projet AndroidTv (OQEE 3.21.0).
 * OQEE ne laisse lire son écran que lorsque l'image est arrêtée : on met en pause, on agit, puis on rend la lecture comme on l'a trouvée.
 */
class OqeePlayer(private val shell: (String) -> String, private val hands: Hands, private val sleep: (Long) -> Unit) {

    fun act(action: String, seconds: Int = 0): String {
        player()
        return when (action) {
            "play", "pause" -> transport(action == "play")
            "live" -> live()
            "restart" -> paused(HIDDEN, always = true, block = ::restart)
            "seek" -> {
                if (seconds == 0 || abs(seconds) > 6 * 3600) throw TvException("Le saut doit faire entre 1 seconde et 6 heures.")
                paused(1500) { seek(seconds) }
            }
            "info" -> panel("Plus d'informations", "Fiche du programme")
            "languages" -> panel("Langues et sous-titres", "Langues et sous-titres")
            "record" -> panel("Enregistrer le direct", "Fenêtre d'enregistrement ouverte, rien n'est encore enregistré. « Enregistrer » est surligné : tv_press_key OK le confirme")
            "controls" -> { val s = controls(); "Commandes affichées : ${list(s)}" }
            "channels" -> { hands.press(TvKey.UP); sleep(1000); "Liste des chaînes : ${list(hands.look())}" }
            "upcoming" -> { hands.press(TvKey.UP); sleep(1000); hands.press(TvKey.RIGHT); sleep(1000); "Programmes suivants : ${list(hands.look())}" }
            else -> Tools.bad("action")
        }
    }

    val inPlayer: Boolean get() = isPlayer(hands.window())

    private fun player() {
        if (!inPlayer) throw TvException("Aucune vidéo OQEE n'est à l'écran. Mets d'abord une chaîne ou un replay.")
    }

    private fun isPlayer(window: String) = window.startsWith("net.oqee.") && "PlayerActivity" in window
    private fun list(s: Screen) = s.labels.map(s::describe).distinct().take(60).joinToString(" | ").ifEmpty { "aucun texte lisible" }

    private fun media(play: Boolean) { shell("input keyevent ${if (play) "KEYCODE_MEDIA_PLAY" else "KEYCODE_MEDIA_PAUSE"}") }

    private fun transport(play: Boolean): String {
        media(play)
        sleep(800)
        return when (hands.sounding(PKG)) {
            play -> if (play) "Lecture en cours." else "OQEE est en pause."
            null -> "Touche ${if (play) "Lecture" else "Pause"} envoyée. La TV ne dit pas si OQEE a obéi."
            else -> "Touche envoyée, mais OQEE est encore ${if (play) "en pause" else "en lecture"}."
        }
    }

    /** Met en pause le temps de [block]. Reprend ensuite la lecture si elle était en cours, ou toujours si [always]. */
    private fun paused(wait: Long, always: Boolean = false, block: () -> String): String {
        val playing = hands.sounding(PKG)
        if (playing != false) { media(false); sleep(wait) }
        try {
            return block()
        } finally {
            if (always || playing != false) media(true)
        }
    }

    /** Fait apparaître les commandes du lecteur, sans rien activer. */
    private fun controls(): Screen {
        var screen = hands.look()
        if (screen.has("Toutes les chaînes")) { hands.press(TvKey.BACK); sleep(700); screen = hands.look() }
        if (!isPlayer(screen.window)) throw TvException("Une fiche ou un menu est ouvert : ferme-le avec Retour.")
        if (shown(screen)) return screen
        if (open(screen)) throw TvException("Un panneau est ouvert dans OQEE : ferme-le avec Retour.")
        hands.press(TvKey.OK)
        return hands.await(3, 500, ::shown).also { if (!shown(it)) throw TvException("Les commandes d'OQEE ne se sont pas affichées.") }
    }

    private fun shown(s: Screen) = BUTTONS.keys.any(s::has) || s.has(BAR)
    private fun open(s: Screen) = s.has("Toutes les chaînes") || s.has("Audio") && s.has("Sous-titres") || s.has("Player v2")

    private fun restart(): String {
        val screen = controls()
        val button = screen.find("Reprendre du début") ?: throw TvException("OQEE ne propose pas de reprendre ce programme du début.")
        hands.tap(button)
        sleep(1500)
        return "Programme repris du début."
    }

    /** Le panneau reste ouvert : la personne ou l'IA y choisit. */
    private fun panel(button: String, title: String): String = paused(HIDDEN) {
        val screen = controls()
        hands.tap(screen.find(button) ?: throw TvException("OQEE ne propose pas « $button » ici. Commandes affichées : ${list(screen)}"))
        sleep(1200)
        "$title : ${list(hands.look())}"
    }

    private fun live(): String {
        val version = Regex("versionName=(\\S+)").find(shell("dumpsys package $PKG | grep -m1 versionName"))?.groupValues?.get(1).orEmpty()
        if (version != MEASURED) throw TvException("OQEE a changé de version ($version) : ce geste n'a été mesuré que sur la $MEASURED. Affiche ses commandes et choisis « Revenir au direct ».")
        var screen = hands.look()
        if (open(screen)) throw TvException("Un panneau est ouvert dans OQEE : ferme-le avec Retour.")
        if (Screen.same(screen.focusName, BAR)) { hands.press(TvKey.UP); sleep(400); screen = hands.look() }
        // OK part à la fin et seul : relire l'écran après coup recréerait du différé.
        val steps = BUTTONS.entries.firstOrNull { Screen.same(screen.focusName, it.key) }?.value
        if (steps == null) {
            if (shown(screen)) throw TvException("Je ne sais pas d'où partir pour revenir au direct : « ${screen.focusName} » est surligné.")
            hands.press(TvKey.OK)
            sleep(700)
        }
        hands.press(TvKey.RIGHT, steps ?: 2)
        sleep(300)
        hands.press(TvKey.OK)
        return "Retour au direct demandé."
    }

    // ---- Barre de temps

    private fun position(s: Screen): Int? = s.labels.mapNotNull { CURSOR.matchEntire(Screen.plain(it.label)) }.map { it.groupValues[1].toInt() * 3600 + it.groupValues[2].toInt() * 60 + it.groupValues[3].toInt() }.distinct().singleOrNull()
    private fun limits(s: Screen) = s.labels.map { Screen.plain(it.label) }.filter { LIMIT.matches(it) }.toSet()

    /** L'heure du curseur saute à minuit : on garde le jour le plus proche de l'heure attendue. */
    private fun near(time: Int, expected: Int) = listOf(time - DAY, time, time + DAY).sortedBy { abs(it - expected) }.first()

    private fun seek(seconds: Int): String {
        var chosen = false // une position est prévisualisée sans être validée
        try {
            var screen = bar()
            val limits = limits(screen)
            val start = position(screen) ?: throw TvException("OQEE n'affiche pas l'heure du curseur : ce programme ne se rembobine peut-être pas.")
            val target = start + seconds
            val key = if (seconds > 0) TvKey.RIGHT else TvKey.LEFT
            fun move(by: TvKey, times: Int, expected: Int): Int {
                hands.press(by, times)
                chosen = true
                sleep(500)
                screen = hands.look()
                if (!Screen.same(screen.focusName, BAR)) {
                    chosen = false // Retour, sur l'image seule, quitterait OQEE
                    throw TvException("La barre de temps a disparu : rien n'a été validé.")
                }
                if (limits.isNotEmpty() && limits(screen).let { it.isNotEmpty() && it != limits }) throw TvException("Le programme a changé pendant le saut : rien n'a été validé.")
                return near(position(screen) ?: throw TvException("L'heure du curseur n'est plus lisible : rien n'a été validé."), expected)
            }
            var at = move(key, 2, start)
            val step = abs(at - start) / 2.0
            var limited = step < 1
            if (step > 600) throw TvException("Les pas de la barre sont trop grands pour viser juste : rien n'a été validé.")
            if (limited && at == start) throw TvException("Impossible d'aller plus loin dans ce sens.")
            if (!limited) for (turn in 1..3) {
                val times = (abs(target - at) / step).roundToInt()
                if (times == 0) break
                val before = at
                at = move(if (target > at) TvKey.RIGHT else TvKey.LEFT, minOf(times, 400), target)
                if (at == before) { limited = true; break }
            }
            // Loin du but sans avoir atteint un bout de la barre : la mesure est fausse, on ne valide pas.
            val exact = abs(at - target) <= step / 2 + 1
            if (!exact && !limited) throw TvException("Je n'ai pas réussi à viser juste : rien n'a été validé.")
            hands.press(TvKey.OK)
            chosen = false
            val done = at - start
            return "${if (done < 0) "Reculé" else "Avancé"} de ${duration(abs(done))}" + if (exact) "." else " : OQEE ne permet pas d'aller plus loin."
        } finally {
            if (chosen) hands.press(TvKey.BACK)
        }
    }

    /** Place la sélection sur la barre de temps. */
    private fun bar(): Screen {
        var screen = controls()
        repeat(2) {
            if (Screen.same(screen.focusName, BAR)) return screen
            hands.press(TvKey.DOWN)
            sleep(500)
            screen = hands.look()
        }
        if (Screen.same(screen.focusName, BAR)) return screen
        throw TvException("La barre de temps d'OQEE n'est pas accessible ici.")
    }

    // ---- Menus

    fun menu(page: String): String {
        val tab = MENUS[page] ?: Tools.bad("page")
        var screen = home()
        screen = if (page == "search") hands.activate(screen, screen.find(SEARCH) ?: missing(SEARCH, screen)) else tab(tab, screen)
        SUBMENUS[page]?.forEach { sub ->
            screen = hands.await(3, 700) { it.has(sub) }
            hands.activate(screen, screen.find(sub) ?: missing(sub, screen))
        }
        screen = hands.await(2, 700) { it.labels.size > MENUS.size }
        return "OQEE, ${NAMES[page]} : ${list(screen)}"
    }

    private fun missing(label: String, s: Screen): Nothing = throw TvException("« $label » n'est pas à l'écran d'OQEE. Affiché : ${list(s)}")

    private fun home(): Screen {
        if ("RealMainActivity" !in hands.window()) {
            shell("am start -a android.intent.action.VIEW -d https://oq.ee/home/ $PKG 2>&1")
            repeat(8) { if ("RealMainActivity" !in hands.window()) sleep(500) }
        }
        var screen = hands.look()
        repeat(6) {
            if (screen.has(SEARCH) || screen.labels.any { it.label.startsWith("Menu: ") }) return screen
            if (!screen.window.startsWith("net.oqee.")) throw TvException("OQEE n'est plus à l'écran.")
            hands.press(TvKey.BACK)
            sleep(2000)
            screen = hands.look()
        }
        throw TvException("Le menu d'OQEE ne s'affiche pas.")
    }

    /** Le premier toucher d'un onglet ne fait souvent que le sélectionner. Le second est sans risque : c'est le même onglet. */
    private fun tab(name: String, screen: Screen): Screen {
        val node = screen.labels.firstOrNull { Screen.same(it.label, "Menu: $name") || name == PROFILE && it.label.startsWith("Menu: $PROFILE") } ?: missing(name, screen)
        hands.tap(node)
        sleep(500)
        hands.tap(node)
        sleep(1500)
        return hands.look()
    }

    fun search(query: String): String {
        val words = Normalizer.normalize(query.lowercase().replace("œ", "oe").replace("æ", "ae"), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
        if (words.isEmpty() || words.length > 200) Tools.bad("query")
        val before = home()
        hands.activate(before, before.find(SEARCH) ?: missing(SEARCH, before))
        var screen = hands.await(4, 600) { it.find(FIELD) != null }
        val field = screen.find(FIELD) ?: missing("le champ de recherche", screen)
        shell("input tap ${field.right - 2} ${field.y}") // au bout du texte, pour effacer l'ancienne recherche
        sleep(600)
        val old = field.text.length
        if (old > 0) hands.press(TvKey.DELETE, minOf(old, 200))
        // La TV prend ces touches pour celles d'un clavier français.
        shell("input text ${AdbTools.quote(words.map { AZERTY[it] ?: it }.joinToString("").replace(" ", "%s"))}")
        sleep(2000)
        hands.press(TvKey.BACK) // ferme le clavier
        sleep(800)
        screen = hands.look()
        val typed = screen.find(FIELD)?.text.orEmpty()
        if (normalize(typed) != normalize(words)) throw TvException("OQEE a reçu « $typed » au lieu de « $words » : recherche arrêtée.")
        return "Recherche de « $query » dans OQEE : ${list(screen)}"
    }

    companion object {
        const val PKG = "net.oqee.androidtv.store"
        private const val MEASURED = "3.21.0"
        private const val BAR = "Barre de temps"
        private const val SEARCH = "Recherche"
        private const val FIELD = "searchInputText"
        private const val PROFILE = "Vos profils et réglages"
        /** Les commandes déjà affichées disparaissent dans ce délai : on les rouvre ensuite, avec tout le temps de les lire. */
        private const val HIDDEN = 6000L
        private const val DAY = 24 * 3600
        private val CURSOR = Regex("(\\d{1,2})h(\\d{2}):(\\d{2})")
        private val LIMIT = Regex("\\d{1,2}h\\d{2}")
        private val AZERTY = mapOf('a' to 'q', 'q' to 'a', 'w' to 'z', 'z' to 'w', 'm' to ';')

        /** Boutons du lecteur, et nombre d'appuis à droite jusqu'à « Revenir au direct ». */
        private val BUTTONS = linkedMapOf(
            "Reprendre du début" to 4, "Reculer de 10 secondes" to 3, "Mettre en pause" to 2, "Reprendre la lecture" to 2,
            "Avancer de 10 secondes" to 1, "Revenir au direct" to 0,
        )
        val MENUS = linkedMapOf(
            "home" to "Pour vous", "channels" to "Chaînes", "favorites" to "Chaînes", "replay" to "Replay", "guide" to "Guide TV", "guide_evening" to "Guide TV",
            "vod" to "VOD", "list" to "Ma liste", "recordings" to "Ma liste", "search" to SEARCH, "settings" to PROFILE,
        )
        private val SUBMENUS = mapOf("favorites" to listOf("Menu: Favoris"), "recordings" to listOf("Menu: Enregistrements"), "guide_evening" to listOf("Soirée"))
        private val NAMES = mapOf(
            "home" to "Pour vous", "channels" to "Chaînes", "favorites" to "chaînes favorites", "replay" to "Replay", "guide" to "Guide TV", "guide_evening" to "guide de la soirée",
            "vod" to "VOD", "list" to "Ma liste", "recordings" to "enregistrements", "search" to "Recherche", "settings" to "réglages",
        )

        fun duration(seconds: Int): String = listOfNotNull(
            (seconds / 3600).takeIf { it > 0 }?.let { "$it h" }, (seconds / 60 % 60).takeIf { it > 0 }?.let { "$it min" }, (seconds % 60).takeIf { it > 0 }?.let { "$it s" },
        ).joinToString(" ").ifEmpty { "0 s" }
    }
}
