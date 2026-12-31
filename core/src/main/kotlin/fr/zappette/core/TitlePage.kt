package fr.zappette.core

/**
 * Lance un film ou une série par sa fiche Google TV, qui sait dans quelle appli il se trouve.
 * Ce chemin a déjà ouvert un titre dans Netflix sur cette TV, alors que Netflix cache son propre écran.
 */
class TitlePage(private val shell: (String) -> String, private val hands: Hands, private val sleep: (Long) -> Unit, private val start: (String) -> Unit) {

    fun watch(title: String, provider: String): String {
        var screen = open(title)
        val offers = offers(screen)
        val chosen = if (provider.isEmpty()) offer(screen.focusName) ?: offers.firstOrNull() else offers.firstOrNull { sameApp(it, provider) }
        if (chosen == null) throw TvException(
            if (offers.isEmpty()) "Google TV ne propose pas de regarder ce titre directement : il est peut-être à louer, ou absent de tes applis. À l'écran : ${list(screen)}"
            else "Google TV ne propose pas ce titre dans $provider, mais dans : ${offers.joinToString()}.",
        )
        if (offer(screen.focusName) != chosen) screen = hands.focus(screen.labels.first { offer(it.label) == chosen }.label)
        // OK n'est envoyé que sur « Regarder », jamais sur un bouton de location ou d'achat.
        if (offer(screen.focusName) != chosen) throw TvException("Le bouton « Regarder » de $chosen n'a pas pu être surligné.")
        val shown = title.ifEmpty { "la fiche affichée" }
        hands.press(TvKey.OK)
        repeat(8) {
            sleep(1000)
            val window = hands.window()
            if (window.isNotEmpty() && !google(window)) {
                val sound = hands.sounding(window.substringBefore('/')) == true
                return "$chosen s'est ouvert pour « $shown »." + if (sound) " La lecture a commencé." else " La lecture n'est pas confirmée : $chosen demande peut-être le profil."
            }
        }
        throw TvException("OK a été envoyé sur « Regarder », mais $chosen ne s'est pas ouvert. Regarde la TV avant de recommencer.")
    }

    fun info(title: String): String = "Fiche Google TV, à comparer au titre demandé : ${list(open(title))}"

    /** Ouvre la fiche et fait apparaître ses boutons. */
    private fun open(title: String): Screen {
        if (title.isNotEmpty()) {
            if (title.length > 200) Tools.bad("title")
            start("-n ${AdbTools.GOOGLE_SEARCH} -a android.intent.action.SEARCH --es query ${AdbTools.quote(title)}")
            for (turn in 1..7) { sleep(1000); if ("EntityActivity" in hands.window()) break }
        }
        if ("EntityActivity" !in hands.window()) {
            throw TvException("Google TV n'a pas ouvert de fiche unique. Choisis le bon titre à l'écran, puis relance sans titre : ${list(hands.look())}")
        }
        var screen = hands.await(3, 700) { it.labels.isNotEmpty() }
        repeat(2) {
            if (offer(screen.focusName) != null) return screen
            hands.press(TvKey.UP)
            sleep(800)
            screen = hands.look()
        }
        return screen
    }

    private fun offers(s: Screen) = s.labels.mapNotNull { offer(it.label) }.distinct()
    private fun list(s: Screen) = s.labels.map(s::describe).distinct().take(80).joinToString(" | ").ifEmpty { "aucun texte lisible" }
    private fun google(window: String) = window.startsWith("com.google.android.apps.tv.") || window.startsWith("com.google.android.katniss/")

    companion object {
        private val WATCH = Regex("(.{2,40}?), (?:Regarder|Reprendre|Watch)(?: .{0,30})?", RegexOption.IGNORE_CASE)

        /** Appli d'un bouton « Netflix, Regarder ». Rien pour une location, un achat ou un abonnement. */
        fun offer(label: String): String? = Screen.plain(label).takeIf { !AdbTools.SPENDING.containsMatchIn(it) }?.let { WATCH.matchEntire(it) }?.groupValues?.get(1)

        fun sameApp(offer: String, wanted: String): Boolean {
            val a = normalize(offer)
            val b = normalize(wanted)
            return a.isNotEmpty() && b.isNotEmpty() && (a == b || a.startsWith(b) || b.startsWith(a))
        }
    }
}
