package fr.zappette.core

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * High-level gestures ("mets Arte", "volume à 20 %"), shared by the interface, the assistant and the MCP server.
 * Each action returns a sentence saying what was done, or throws a [TvException] saying what to correct.
 */
class TvActions(
    private val remote: TvRemote,
    private val catalog: Catalog,
    private val store: Store,
    private val radio: Radio,
    private val sleep: (Long) -> Unit = Thread::sleep,
    /** Looks for a Free channel missing from the person's list. */
    private val elsewhere: (String) -> Channel? = { null },
    /** Opens an app by its identifier, if the TV allowed it. False if this means is not available. */
    private val start: (String) -> Boolean = { false },
    /** Looks for a radio missing from the person's list. */
    private val anyStation: (String) -> Station? = { null },
    /** Stops what is already playing on the TV, before a channel. */
    private val hush: () -> Unit = {},
) {
    interface Radio {
        fun play(station: Station)
        fun stop(): Boolean
    }

    @Volatile var playing: String? = null
        private set
    /** Last radio started from here, to read the title it announces. */
    @Volatile var station: Station? = null
        private set

    /** Another app on screen, or standby, ends the radio started through Cast. */
    fun onStateChanged(before: TvState, after: TvState) {
        learnOqee(after.app)
        if (before.app != after.app && after.app != CAST_PLAYER || before.on && !after.on) playing = null
    }

    /** Package of the TV's DTT app, learned in the settings. It varies between TCL models. */
    var tunerPackage: String?
        get() = store.get("tuner.pkg")
        set(value) = store.put("tuner.pkg", value)

    var confirmWithOk: Boolean
        get() = store.get("tuner.ok") == "1"
        set(value) = store.put("tuner.ok", if (value) "1" else null)

    /** Last known channel: read on the TV if [seen], otherwise only requested from here. */
    data class Tuned(val number: Int, val at: Long, val seen: Boolean)

    /** Reads the channel on the TV again, if the person authorised it. */
    @Volatile var look: () -> Unit = {}

    /** Before this moment, the TV's log may still speak of the previous channel. */
    @Volatile var settledAt = 0L
        private set
    private val presses = AtomicInteger()

    val lastTuned: Tuned?
        get() = store.get(LAST_TUNED)?.split('|')?.let { Tuned(it[0].toInt(), it[1].toLong(), it.getOrNull(2) == "1") }
            ?.takeIf { System.currentTimeMillis() - it.at < TUNED_TRUSTED }

    fun remember(number: Int, seen: Boolean = false) {
        if (!seen) settledAt = System.currentTimeMillis() + LOG_DELAY
        store.put(LAST_TUNED, "$number|${System.currentTimeMillis()}|${if (seen) 1 else 0}")
    }

    /** After these keys, the TV has changed channel without us knowing to which. */
    /** Told of the keys sent, for the cinema mood. */
    @Volatile var onPlayback: (TvKey) -> Unit = {}

    fun onKey(key: TvKey) {
        onPlayback(key)
        if (key !in SOUND_KEYS) presses.incrementAndGet()
        if (key !in ZAPPING_KEYS) return
        settledAt = System.currentTimeMillis() + LOG_DELAY
        if (store.get(LAST_TUNED) != null) store.put(LAST_TUNED, null)
    }

    /** Change channel in OQEE by link rather than by number. */
    var oqeeLinks: Boolean
        get() = store.get("tuner.links") != "0"
        set(value) = store.put("tuner.links", if (value) null else "0")

    fun press(key: TvKey, times: Int = 1): String {
        val count = times.coerceIn(1, 50)
        onKey(key)
        repeat(count) { i ->
            if (i > 0) sleep(KEY_GAP)
            remote.press(key)
        }
        return if (count == 1) "Touche ${key.name} envoyée." else "Touche ${key.name} envoyée $count fois."
    }

    fun hold(key: TvKey): String {
        onKey(key)
        remote.press(key, Press.LONG_START)
        sleep(900)
        remote.press(key, Press.LONG_END)
        return "Appui long sur ${key.name} envoyé."
    }

    fun power(on: Boolean?): String {
        if (on != null && remote.state.on == on) return if (on) "La TV est déjà allumée." else "La TV est déjà éteinte."
        remote.press(TvKey.POWER)
        return when (on) {
            true -> "TV allumée."
            false -> "TV éteinte."
            null -> "Touche marche/arrêt envoyée."
        }
    }

    fun mute(on: Boolean?): String {
        if (on == null || remote.state.muted != on) remote.press(TvKey.MUTE)
        return when (on) {
            true -> "Son coupé."
            false -> "Son rétabli."
            null -> "Touche muet envoyée."
        }
    }

    /** The TV does not accept a direct value: we press + or − and check the level it announces. */
    fun setVolume(percent: Int): String {
        if (percent !in 0..100) throw TvException("Le volume va de 0 à 100.")
        val max = remote.state.volumeMax
        if (max <= 0) throw TvException("Cette TV n'indique pas son volume. Utilise plutôt volume + et volume −.")
        val target = (percent * max / 100.0).roundToInt()
        repeat(3) {
            val gap = target - remote.state.volume
            if (gap != 0) {
                press(if (gap > 0) TvKey.VOLUME_UP else TvKey.VOLUME_DOWN, abs(gap))
                waitUntil(1000) { remote.state.volume == target }
            }
        }
        val reached = remote.state.volume
        if (reached != target) return "Volume à $reached sur $max : la TV n'a pas suivi jusqu'à $target."
        return "Volume réglé à $target sur $max."
    }

    fun changeVolume(steps: Int): String {
        press(if (steps > 0) TvKey.VOLUME_UP else TvKey.VOLUME_DOWN, abs(steps))
        sleep(300)
        val s = remote.state
        val verb = if (steps > 0) "monté" else "baissé"
        return if (s.volumeMax > 0) "Volume $verb à ${s.volume} sur ${s.volumeMax}." else "Volume $verb."
    }

    private val requests = AtomicInteger()
    @Volatile private var lastDigitAt = 0L

    /**
     * One request at a time: a second one waits for the app to be open, and the latest wins over those waiting.
     * Two numbers too close together would be read as one (2 then 7 would give 27).
     */
    fun tune(channel: Channel): String {
        val request = requests.incrementAndGet()
        return synchronized(this) { if (request == requests.get()) tuneNow(channel, request) else REPLACED }
    }

    private fun tuneNow(channel: Channel, request: Int): String {
        // OQEE does not silence Spotify by itself: both together can freeze the picture.
        // Already in OQEE, changing channel does not wait.
        if (remote.state.app in Oqee.PACKAGES) Thread(hush, "silence").apply { isDaemon = true }.start() else hush()
        if (request != requests.get()) return REPLACED
        learnOqee(remote.state.app)
        val link = if (tunerPackage in Oqee.PACKAGES && oqeeLinks) Oqee.link(channel) else null
        if (link != null && openInOqee(channel, link, request)) {
            return requested(channel)
        }
        showLiveTv()
        val settle = lastDigitAt + NUMBER_GAP - System.currentTimeMillis()
        if (settle > 0) sleep(settle)
        if (request != requests.get()) return REPLACED
        for (digit in channel.number.toString()) {
            remote.press(TvKey.digit(digit - '0'))
            sleep(DIGIT_GAP)
        }
        lastDigitAt = System.currentTimeMillis()
        if (confirmWithOk) remote.press(TvKey.OK)
        remember(channel.number)
        return requested(channel)
    }

    private fun requested(channel: Channel) = "Chaîne ${channel.number} (${channel.name}) demandée."

    /**
     * Returns false if the number must be dialled instead. While its player is not open, OQEE answers a link with
     * the last channel watched, and only obeys the next one. The TV does not say which case we are in: so we always send
     * the link again, which has no effect if the channel is already there. A key or a more recent request cancels the resend.
     */
    private fun openInOqee(channel: Channel, link: String, request: Int): Boolean {
        val app = remote.state.app
        val away = app.isNotEmpty() && !isTuner(app)
        remote.open(link)
        if (away && !waitUntil(8000) { isTuner(remote.state.app) }) return false
        remember(channel.number)
        val pressed = presses.get()
        fun replaced() = request != requests.get() || pressed != presses.get()
        repeat(if (away) 2 else 1) {
            if (waitUntil(LINK_REPEAT) { replaced() } || app.isNotEmpty() && !isTuner(remote.state.app)) return true
            remote.open(link)
        }
        return true
    }

    fun tune(query: String): String =
        tune(findChannel(query) ?: throw TvException("Chaîne « $query » inconnue. Chaînes : ${catalog.channels.joinToString { it.name }}."))

    private fun findChannel(query: String): Channel? {
        val own = catalog.findChannel(query)
        if (own in catalog.channels || tunerPackage !in Oqee.PACKAGES) return own
        return elsewhere(query) ?: own
    }

    /** Digits only change channel if DTT is on screen: we switch to it first if needed. */
    private fun showLiveTv() {
        val app = remote.state.app
        learnOqee(app)
        if (app.isEmpty() || isTuner(app)) return
        val tuner = tunerPackage
        if (tuner == null) {
            remote.press(TvKey.TV)
            waitUntil(5000) { isTuner(remote.state.app) }
            sleep(1200)
            return
        }
        if (!openFromStore(tuner)) {
            throw TvException("L'appli de télévision ne s'est pas ouverte, la chaîne n'a pas été demandée. Ouvre-la avec la télécommande de la TV, puis réessaie.")
        }
        // A television app that is starting ignores digits until the picture is there.
        sleep(TUNER_START)
    }

    /**
     * In 2026 Google removed the direct opening of an app by its package name (market://launch).
     * What remains is its Play Store page, where the "Ouvrir" button is already selected. OK is only sent if the TV
     * confirms that the Play Store is on screen: elsewhere, it would confirm anything at all.
     */
    private fun openFromStore(pkg: String): Boolean {
        remote.open(storeLink(pkg))
        if (!waitUntil(6000) { remote.state.app == PLAY_STORE || remote.state.app == pkg }) return false
        if (remote.state.app == pkg) return true
        sleep(STORE_LOAD)
        if (remote.state.app == PLAY_STORE) remote.press(TvKey.OK)
        return waitUntil(10_000) { remote.state.app == pkg }
    }

    /**
     * Without a setting, OQEE on screen passed for just any app: the TV key sent before the number made it
     * exit. So we recognise it by itself, and remember it to be able to reopen it. A choice already made is respected.
     */
    private fun learnOqee(app: String) {
        if (app in Oqee.PACKAGES && tunerPackage == null) tunerPackage = app
    }

    /** Is live television on screen, as far as we can tell? */
    fun onLiveTv(pkg: String) = pkg.isNotEmpty() && (isTuner(pkg) || pkg in Oqee.PACKAGES)

    /** Turns the TV on and waits until it listens. */
    fun wake(): String {
        if (remote.state.on) return "La TV est déjà allumée."
        power(true)
        if (!waitUntil(10_000) { remote.state.on }) throw TvException("La TV ne s'est pas allumée. Réessaie dans un instant.")
        sleep(WAKING)
        return "TV allumée."
    }

    private fun isTuner(pkg: String): Boolean = tunerPackage?.let { it == pkg } ?: (pkg in KNOWN_TUNERS)

    /** Leaves the current app for live TV, on the last known channel if there is one. */
    fun liveTv(): String {
        val last = lastTuned?.let { t -> catalog.channels.firstOrNull { it.number == t.number } }
        if (last != null) return tune(last)
        synchronized(this) { hush(); showLiveTv() }
        return "Retour à la télévision demandé."
    }

    fun launch(query: String): String =
        launch(catalog.findApp(query) ?: throw TvException("Appli « $query » inconnue. Applis : ${catalog.apps.joinToString { it.name }}."))

    @Synchronized fun launch(app: TvApp): String {
        val knowsApp = remote.state.app.isNotEmpty()
        if (app.pkg.isNotEmpty() && remote.state.app == app.pkg) return "${app.name} est déjà à l'écran."
        if (app.link.isNotEmpty()) {
            remote.open(app.link)
            if (!knowsApp || app.pkg.isEmpty()) return "${app.name} demandé."
            if (waitUntil(4000) { remote.state.app == app.pkg }) return "${app.name} est à l'écran."
        }
        if (app.pkg.isNotEmpty() && start(app.pkg)) {
            if (!knowsApp || waitUntil(6000) { remote.state.app == app.pkg }) return "${app.name} est à l'écran."
        }
        if (app.pkg.isNotEmpty() && openFromStore(app.pkg)) return "${app.name} est à l'écran."
        throw TvException("${app.name} ne s'est pas ouvert. L'appli est-elle installée sur la TV ?")
    }

    /** Opens a link, or the first link found in a text shared from another app. */
    fun openLink(text: String): String {
        val found = Regex("https?://\\S+").find(text)?.value ?: text.trim()
        val link = Regex("https?://(?:youtu\\.be/|(?:www\\.|m\\.)?youtube\\.com/(?:shorts/|live/|watch\\?(?:\\S*&)?v=))([\\w-]{11})").find(found)
            ?.let { "https://www.youtube.com/watch?v=${it.groupValues[1]}" }
            // A link shared by Netflix carries the language and tracking parameters, useless to the TV.
            ?: Regex("https?://(?:www\\.)?netflix\\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?(title|watch)/(\\d+)", RegexOption.IGNORE_CASE).find(found)
                ?.let { "https://www.netflix.com/${it.groupValues[1].lowercase()}/${it.groupValues[2]}" }
            ?: Regex("spotify:(track|album|playlist|artist|episode|show):([A-Za-z0-9]+)").matchEntire(found)?.let { "https://open.spotify.com/${it.groupValues[1]}/${it.groupValues[2]}" }
            ?: found
        if (link.substringBefore(':', "").lowercase() !in LINK_SCHEMES) {
            throw TvException("Lien refusé. Schémas acceptés : ${LINK_SCHEMES.joinToString()}.")
        }
        remote.open(link)
        return if ("netflix.com/" in link) "Lien envoyé à Netflix, qui peut d'abord demander le profil." else "Lien ouvert sur la TV."
    }

    /** Opens a page of Zappette TV, the app installed on the TV itself. */
    fun showPage(page: String): String {
        require(page in Handover.PAGES)
        remote.open(Handover.link(page))
        if (remote.state.app.isNotEmpty() && !waitUntil(5000) { remote.state.app == Handover.PACKAGE }) {
            throw TvException("Zappette ne s'est pas ouverte sur la TV. L'appli « Zappette » y est-elle installée ?")
        }
        return "C'est affiché sur la TV."
    }

    /** Starts Zappette TV where it was, turning the TV on if needed. */
    fun launchZappette(page: String = "ici"): String {
        require(page == "ici" || page in Handover.PAGES)
        if (page == "ici" && remote.state.app == Handover.PACKAGE && remote.state.on) return "Zappette est déjà à l'écran de la TV."
        if (!remote.state.on) wake()
        remote.open(Handover.link(page))
        if (remote.state.app.isNotEmpty() && !waitUntil(8000) { remote.state.app == Handover.PACKAGE }) {
            throw TvException("Zappette ne s'est pas ouverte sur la TV. L'appli « Zappette » y est-elle installée ?")
        }
        return "Zappette s'ouvre sur la TV."
    }

    fun playRadio(query: String): String =
        playRadio(catalog.findStation(query) ?: anyStation(query) ?: throw TvException("Radio « $query » inconnue. Radios : ${catalog.stations.joinToString { it.name }}."))

    fun playRadio(station: Station): String {
        radio.play(station)
        playing = station.name
        this.station = station
        return "${station.name} est en lecture sur la TV."
    }

    fun stopRadio(): String {
        val wasPlaying = radio.stop()
        playing = null
        return if (wasPlaying) "Radio arrêtée." else "Aucune radio n'était en cours."
    }

    fun record(start: Boolean): String {
        remote.press(if (start) TvKey.RECORD else TvKey.STOP)
        return if (start) {
            "Touche Enregistrer envoyée. Il faut être sur une chaîne TNT, avec une clé USB branchée à la TV. " +
                "Si rien ne s'affiche, ouvre Menu puis choisis PVR."
        } else {
            "Touche Stop envoyée pour arrêter l'enregistrement."
        }
    }

    fun type(text: String): String {
        if (text.isEmpty() || text.length > 500) throw TvException("Le texte doit compter entre 1 et 500 caractères.")
        remote.type(text)
        return "Texte envoyé au champ sélectionné sur la TV."
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        var waited = 0L
        while (!condition()) {
            if (waited >= timeoutMs) return false
            sleep(50)
            waited += 50
        }
        return true
    }

    companion object {
        private const val CAST_PLAYER = "com.google.android.apps.mediashell"
        private const val PLAY_STORE = "com.android.vending"
        /** A TV coming out of standby ignores links for a moment. */
        private const val WAKING = 2500L
        private const val STORE_LOAD = 3500L
        private const val TUNER_START = 8000L
        /** OQEE's log names the channel every 10 s. */
        private const val LOG_DELAY = 12_000L
        private val SOUND_KEYS = setOf(TvKey.VOLUME_UP, TvKey.VOLUME_DOWN, TvKey.MUTE)
        private const val LAST_TUNED = "tuner.last"
        private const val TUNED_TRUSTED = 6 * 3_600_000L
        private const val NUMBER_GAP = 2500L
        private const val REPLACED = "Demande remplacée par une plus récente."
        private val ZAPPING_KEYS = setOf(TvKey.CHANNEL_UP, TvKey.CHANNEL_DOWN, TvKey.LAST_CHANNEL) + (0..9).map(TvKey::digit)
        private const val KEY_GAP = 70L
        private const val DIGIT_GAP = 250L
        private const val LINK_REPEAT = 3500L
        private val KNOWN_TUNERS = setOf("com.tcl.tv", "com.android.tv", "com.google.android.tv")
        private val LINK_SCHEMES = setOf("https", "http", "spotify", "netflix", "vnd.youtube", "plex", "twitch", "market", "zappette")

        fun storeLink(pkg: String) = "https://play.google.com/store/apps/details?id=$pkg"
    }
}
