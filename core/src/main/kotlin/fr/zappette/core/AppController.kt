package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Point d'entrée unique de l'interface : [call] exécute une commande, [listener] reçoit les changements d'état. */
class AppController(
    private val store: Store,
    private val version: String,
    ports: Ports = Ports(),
    apiUrl: String = "https://api.anthropic.com",
    /** Réveil fourni par la plateforme, qui doit rappeler [runDue] à l'heure dite. Sans lui, un simple minuteur suffit tant que le programme tourne. */
    alarm: ((Long?) -> Unit)? = null,
    /** Nom sous lequel le Mac listera cet appareil. */
    private val device: String = "Téléphone",
    /** Prévient la personne, même appli fermée. */
    private val notify: (Notice) -> Unit = {},
    /** Reçoit les erreurs imprévues des tâches de fond. Sur Android, une seule qui s'échappe ferme toute l'appli. */
    private val onError: (Throwable) -> Unit = {},
    now: () -> Long = System::currentTimeMillis,
    /** Réduit une image PNG de la TV en un petit JPEG. Chaque plateforme a sa façon de faire. */
    shrink: ((ByteArray) -> ByteArray)? = null,
    cinemaUrl: String = "https://api.themoviedb.org/3",
    /** Laisse le Wi-Fi écouter les annonces des appareils de la maison pendant une recherche. */
    listening: (() -> Unit) -> Unit = { it() },
    homeCenters: List<String> = TuyaCloud.CENTERS,
    contentUrls: Contents.Urls = Contents.Urls(),
) {
    /** Notification. [button] déclenche le raccourci [action] avec [value] ; vide, elle n'a pas de bouton. */
    class Notice(val id: Int, val title: String, val text: String, val button: String = "", val action: String = "", val value: String = "", /** Écran du téléphone ouvert par un appui. */ val page: String = "")

    class Ports(val adb: Int = 5555, val pairing: Int = 6467, val remote: Int = 6466, val cast: Int = 8009, val mcp: Int = 8765, val relay: Int = Relay.PORT, val pilot: Int = Pilot.PORT)

    /** Reçoit (nom de l'événement, données). Appelé depuis n'importe quel thread. */
    @Volatile var listener: ((String, JSONObject) -> Unit)? = null

    /** Prévenu des mêmes changements que [listener], même quand l'interface est fermée : widget et écran verrouillé. */
    @Volatile var onChange: (() -> Unit)? = null

    private val ports = ports
    private val identity by lazy { Identity.loadOrCreate(store) }
    /** Celle que la TV connaît. Les appairages d'avant la version 1.5 utilisaient l'identité générale de l'appareil. */
    private fun tvIdentity(): Identity = Identity.load(store, TV_IDENTITY) ?: identity
    private val catalog = Catalog(store)
    private val logos = Logos()
    private val remote: AndroidTvRemote by lazy {
        AndroidTvRemote(::tvIdentity, store, ports.remote) { before, after ->
            guarded {
                actions.onStateChanged(before, after)
                if (before.link == Link.CONNECTED && after.link == Link.CONNECTED && before.on && !after.on && follow.on) work.launch {
                    // Une TV qui redémarre ou change d'entrée s'annonce parfois éteinte un instant.
                    Thread.sleep(5000)
                    if (remote.state.let { it.link != Link.CONNECTED || !it.on }) follow.tvOff()
                }
                publish()
            }
        }
    }
    private val cast by lazy { Cast(identity, ports.cast) }
    private val actions: TvActions by lazy {
        TvActions(remote, catalog, store, object : TvActions.Radio {
            override fun play(station: Station) = cast.play(tvHost(), station)
            override fun stop() = cast.stop(tvHost())
        }, elsewhere = free::find, start = ::startApp, anyStation = lookup::station, hush = ::hush)
    }
    /** Avant une chaîne : Zappette TV arrête tout ce qu'elle joue et le confirme ; sans elle, le Spotify de ce téléphone met la TV en pause. */
    private fun hush() { if (pilot.quick(Pilot.order("hush")) == null) contents.hush(store.get("tv.name").orEmpty()) }
    private val lookup = Lookup()
    private val adb by lazy { Adb(store, ports.adb) }
    private val free = FreePlan(store)
    private val freeGuide = FreeGuide()
    private val guide = Guide(store, now = now, elsewhere = { name, time -> freeId(name)?.let { freeGuide.shows(it, time) }.orEmpty() })
    private val icons = Icons()
    private val timers = Timers(if (alarm != null) store else null, guide.now) { at -> nextTimer = at; arm() }
    private val later = Later(store)
    private val cinema = Cinema(store, cinemaUrl)
    private val encyclopedia = Encyclopedia()
    private val house = House(store, homeCenters, listening, now = now) { publish() }
    private val follow = Follow(store, house, now)
    private val plans = Plans(store, now)
    /** Météo, agenda, photos, vidéos et musique de ce téléphone, pour quand Zappette n'est pas à l'écran de la TV. */
    val contents by lazy { Contents(store, work, device, contentUrls, now, phone = true) { guide.clock(0, 0) } }
    private val adbTools = AdbTools(::onTv, later = later, lookup = lookup, openLink = { actions.openLink(it) }, capture = shrink?.let { { it(picture()) } })
    private val tools by lazy { Tools(actions, catalog, guide, timers, local, { remote.state }, { awaitReady() }, adbTools.all + house.tools, pilot) }
    private val assistant by lazy { Assistant(tools, apiUrl) }
    private val mac by lazy { RelayClient(identity, store, ports.relay) }
    private val pilot by lazy {
        PilotClient(store, ::tvHost, { remote.state.app }, { remote.open(it) }, device, ports.pilot, onAsk = { check -> listener?.invoke("pilotAsk", JSONObject().put("check", check)) })
    }
    @Volatile private var newTalk = true
    private val local by lazy { LocalCommands(actions, catalog, guide, timers, ::searchTv, ::watchTv, ::player, house::command, pilot::send) }
    private val http by lazy { HttpServer(ports.mcp, ::mcpToken, mcp) }

    /** Le même serveur MCP, sans transport : le Mac le relie à l'entrée et à la sortie standard. */
    val mcp by lazy { Mcp(tools, version) }
    private var pairing: Pairing? = null

    private var nextTimer: Long? = null
    private val wakeUp = alarm ?: ::wakeInProcess
    /** Le rendez-vous du soir demande un appareil qui se réveille tout seul : le téléphone, pas le Mac. */
    private val daily = alarm != null

    /** Un seul réveil sert aux ordres programmés et au rendez-vous de 20 h 30. */
    private fun arm() = wakeUp(listOfNotNull(nextTimer, nextEvening(), if (daily && house.ready) plans.next() else null, if (daily) contents.nextReminder() else null).minOrNull())

    // Les touches passent par une file unique pour garder leur ordre ; le reste peut prendre son temps à côté.
    private val keys: ExecutorService = Executors.newSingleThreadExecutor()
    private val work: ExecutorService = Executors.newCachedThreadPool()

    private fun guarded(block: () -> Unit) = try { block() } catch (e: Throwable) { onError(e) }

    /** Tâche de fond dont personne n'attend le résultat. */
    private fun ExecutorService.launch(block: () -> Unit) = execute { guarded(block) }

    fun start() {
        timers.arm()
        actions.look = ::look
        actions.onPlayback = { key ->
            if (key in PLAYBACK) follow.onKey()
            if (!house.filmByTv || follow.json().getBoolean("pause")) work.launch { house.onPlayback(key) }
        }
        // Interface fermée, une lecture par minute suffit et ménage la batterie.
        watcher.scheduleWithFixedDelay({
            val tick = ticks++
            if (listener != null || onChange != null && lockWanted && tick % 6 == 0) guarded { look() }
            // Les lumières doivent suivre une pause d'assez près, même téléphone en veille.
            if (follow.on && (listener != null || onChange != null && tick % 2 == 0 && follow.awake())) guarded { observe() }
        }, 3, 10, TimeUnit.SECONDS)
        startup = work.submit { store.get("tv.host")?.let { remote.connect(it) } }
    }

    private var ticks = 0
    @Volatile private var startup: Future<*>? = null

    private fun awaitReady() {
        startup?.get() // sans quoi un ordre donné dès le lancement croirait qu'aucune TV n'est configurée
        remote.awaitConnected()
    }

    /** À appeler quand l'appli revient à l'écran : inutile d'attendre la prochaine tentative. */
    fun resume() = work.launch {
        remote.retryNow()
        publish()
        if (System.currentTimeMillis() - checkedAt > 30 * 60_000L) try { checkUpdate() } catch (_: TvException) {}
    }

    // ---- Mises à jour, déposées sur le Mac par son installateur

    @Volatile private var update: RelayClient.App? = null
    @Volatile private var checkedAt = 0L

    /** Ce que le Mac dit des trois appareils, ou null tant qu'il est trop ancien. */
    @Volatile private var versions: JSONObject? = null

    /** Version à annoncer : celle qui manque au téléphone, à la TV ou au Mac. Vide si tout est à jour. */
    private fun pending(): String {
        update?.let { return it.version }
        val v = versions ?: return ""
        v.optJSONObject("next")?.let { return it.getString("mac") }
        return if (v.optString("tvHas").isNotEmpty() && isNewer(v.optString("tv"), v.optString("tvHas"))) "TV " + v.optString("tv") else ""
    }

    /** Les trois appareils : version installée et version prête. */
    private fun updates(): JSONObject {
        if (!mac.paired) throw TvException("Associe d'abord ton Mac : c'est lui qui garde les nouvelles versions.")
        val v = mac.versions(); versions = v
        val out = JSONObject().put("phone", JSONObject().put("has", version))
        if (v == null) return out.put("old", true).put("name", mac.name)
        val next = v.optJSONObject("next")
        fun target(ready: String, key: String) = next?.optString(key).orEmpty().let { if (it.isNotEmpty() && (ready.isEmpty() || isNewer(it, ready))) it else ready }
        out.put("name", mac.name).put("mac", JSONObject().put("has", v.getString("mac")).put("to", target(v.getString("mac"), "mac")))
        out.getJSONObject("phone").put("to", target(v.optString("phone"), "phone").let { if (it.isNotEmpty() && isNewer(it, version)) it else version })
        val tv = v.optString("tvHas")
        out.put("tv", JSONObject().put("has", tv).put("to", target(v.optString("tv"), "tv").let { if (tv.isNotEmpty() && !isNewer(it, tv)) tv else it }))
        publish()
        return out
    }

    /** Fait installer sur la TV la version que le Mac tient prête. Sans accès direct, c'est la TV qui la demande, et la personne y confirme. */
    private fun updateTv(): JSONObject = try {
        JSONObject().put("text", mac.install("tvUpdate").optString("text")).put("confirm", false)
    } catch (e: TvException) {
        if (!pilot.known) throw e
        awaitReady()
        JSONObject().put("text", try { pilot.send(Pilot.order("update")) } catch (_: TvException) { throw e }).put("confirm", true)
    }

    /** Envoie au Mac un paquet reçu par le téléphone. À appeler hors du fil principal. */
    fun sendPackage(file: java.io.File, onProgress: (Int) -> Unit): String = mac.sendPackage(file, onProgress)

    // ---- Côté Mac : l'appli de la TV, par adb

    /** Version de Zappette installée sur la TV. TV éteinte ou muette : la dernière connue. */
    fun tvAppVersion(): String {
        val seen = try { Regex("versionName=(\\S+)").find(onTv("dumpsys package ${Handover.PACKAGE} | grep versionName"))?.groupValues?.get(1)?.takeIf { Regex("[0-9.]+").matches(it) } } catch (_: TvException) { null }
        if (seen != null) store.put("tv.app.version", seen)
        return seen ?: store.get("tv.app.version").orEmpty()
    }

    fun installTvApp(file: java.io.File, wanted: String): String {
        val had = tvAppVersion()
        if (had.isEmpty()) throw TvException("Zappette n'est pas encore installée sur la TV, ou la TV n'autorise pas ton Mac.")
        if (!isNewer(wanted, had)) return "La TV a déjà Zappette $had."
        if (!canLook) throw TvException("La TV n'autorise pas ton Mac à y installer Zappette.")
        val said = try { adb.install(tvHost(), file) } catch (e: java.io.IOException) { throw TvException("La TV n'a pas répondu pendant l'installation. Allume-la, puis réessaie.", e) }
        if (!said.contains("Success")) throw TvException("La TV a refusé la mise à jour. " + said.take(160))
        store.put("tv.app.version", wanted)
        return "Zappette TV $wanted est installée."
    }

    /** Demande au Mac s'il tient une version plus récente. */
    private fun checkUpdate(): RelayClient.App? {
        if (store.get("mac.pin") == null) return null
        val was = pending()
        versions = try { mac.versions() } catch (_: TvException) { null }
        val found = mac.app()?.takeIf { isNewer(it.version, version) }
        checkedAt = System.currentTimeMillis()
        if (found?.version != update?.version) { update = found; publish() }
        update = found
        if (pending() != was) publish()
        return found
    }

    /** Le Mac prépare un code pour la TV : c'est elle qui s'associe, pour n'y chercher que ses mises à jour. */
    private fun tvSend(code: String): String {
        val content = JSONObject().put("channels", catalog.channels.map { it.copy(image = "") }.let(Catalog::json)).put("pilot", pilot.introduce())
        if (house.ready) content.put("home", house.share())
        cinema.share()?.let { content.put("cinema", it) }
        val problem = if (!mac.paired) "" else try { content.put("mac", JSONObject().put("host", mac.host).put("code", mac.inviteTv())); "" } catch (_: TvException) { " Ton Mac n'a pas répondu, ou n'est pas à jour : la TV n'y cherchera pas ses mises à jour." }
        return Handover.send(tvHost(), code, content) + problem
    }

    /** Télécharge la mise à jour dans [target]. À appeler hors du fil principal. */
    fun fetchUpdate(target: java.io.File, onProgress: (Int) -> Unit) {
        val app = checkUpdate() ?: throw TvException("Le Mac n'a pas de version plus récente.")
        mac.download(app, target, onProgress)
        store.put("update.asked", app.version)
    }

    /** À appeler quand Android vient de remplacer l'appli, ce qui l'a fermée : une notification permet de la rouvrir. */
    fun updated() {
        if (store.get("update.asked") != version) return
        store.put("update.asked", null)
        notify(Notice(UPDATE, "Zappette $version est installée", "Touche pour l'ouvrir."))
    }

    // ---- Rendez-vous de 20 h 30 : très bons films du soir, et nouvelle version

    /** Étoiles à partir desquelles un film est signalé, ou 0 pour ne rien signaler. */
    private val filmStars: Int get() = store.get("ui.films")?.toIntOrNull() ?: 4

    private fun nextEvening(): Long? {
        if (!daily || filmStars == 0 && store.get("mac.pin") == null) return null
        val today = guide.clock(20, 30)
        val now = guide.now()
        val missed = store.get("evening.last") == today.toString() || now > today + EVENING
        return if (missed) guide.clock(24 + 20, 30) else maxOf(today, now + 2000)
    }

    private fun evening() {
        val today = guide.clock(20, 30)
        if (!daily || guide.now() !in today - 1000..today + EVENING || store.get("evening.last") == today.toString()) return
        store.put("evening.last", today.toString())
        if (filmStars > 0) for (attempt in 1..3) {
            try {
                prepareGuide(guide.clock(21, 15))
                filmNotice(guide.topFilms(catalog.channels, filmStars))?.let(notify)
                break
            } catch (_: TvException) {
                if (attempt < 3) Thread.sleep(5000) // le téléphone sort de veille, le réseau revient
            }
        }
        try { checkUpdate() } catch (_: TvException) { return } // Mac éteint ou en veille : ce sera pour demain
        val ready = pending().ifEmpty { return }
        if (store.get("update.told") == ready) return
        store.put("update.told", ready)
        notify(Notice(UPDATE, "Zappette $ready est prête", "Ouvre l'appli près de ton Mac pour l'installer."))
    }

    private fun filmNotice(films: List<Pair<Channel, Show>>): Notice? {
        val (channel, best) = films.firstOrNull() ?: return null
        val text = films.joinToString("\n") { (c, s) -> "${s.title}, ${Guide.hour(s.start)} sur ${c.name} ${"★".repeat(s.rating)}" }
        val later = best.start > guide.now() + 180_000L
        return Notice(
            FILMS, if (films.size == 1) "Un très bon film ce soir" else "De très bons films ce soir", text,
            if (later) "Me prévenir pour « ${best.title.take(24)} »" else "Mettre sur la TV", if (later) "remind" else "tune", if (later) "${channel.number}:${best.start}" else channel.number.toString(),
        )
    }

    private fun remindFilm(value: String): String {
        val (number, start) = value.split(':')
        val channel = catalog.channels.firstOrNull { it.number == number.toInt() } ?: throw TvException("Cette chaîne n'est plus dans ta liste.")
        val show = guide.at(channel.name, start.toLong()) ?: throw TvException("Ce film n'est plus au programme.")
        return remind(channel, show.title, show.start)
    }

    // ---- Chaîne réellement à l'écran

    private val watcher = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ecran").apply { isDaemon = true } }

    private var canLook: Boolean
        get() = store.get("screen.on") == "1"
        set(value) = store.put("screen.on", if (value) "1" else null)

    /** Lit la chaîne dans le journal d'OQEE, sans toucher à la TV. En cas de doute, ne change rien. */
    @Synchronized
    private fun look() {
        val s = remote.state
        if (!canLook || s.link != Link.CONNECTED || !s.on || s.app !in Oqee.PACKAGES || System.currentTimeMillis() < actions.settledAt) return
        val asked = actions.settledAt
        val found = try {
            Oqee.onScreen(adb.shell(tvHost(), Oqee.LOOK), catalog.channels)
        } catch (_: Adb.NotAllowed) {
            canLook = false
            publish()
            return
        } catch (_: java.io.IOException) {
            return // débogage coupé ou TV occupée : on reste sur la dernière chaîne demandée
        } ?: return
        if (asked != actions.settledAt) return // on a zappé pendant la lecture
        val before = actions.lastTuned
        if (before?.number == found.number && before.seen && System.currentTimeMillis() - before.at < 60_000) return
        actions.remember(found.number, seen = true)
        if (before?.number != found.number || !before.seen) publish()
    }

    /** Commande d'un outil de l'IA. Seul l'accord déjà donné sur la TV l'autorise. */
    private fun onTv(command: String): String = onTv(command, 1024 * 1024)

    private fun onTv(command: String, max: Int): String {
        val refusal = "Il faut d'abord autoriser la lecture de l'écran : « Lire la chaîne affichée sur la TV » dans les réglages du téléphone, ou « ~/.zappette/zappette ecran » sur le Mac."
        if (!canLook) throw TvException(refusal)
        return try {
            adb.shell(tvHost(), command, timeoutMs = 25_000, max = max)
        } catch (e: Adb.NotAllowed) {
            throw TvException(refusal, e)
        } catch (e: java.io.IOException) {
            throw TvException("La TV n'a pas répondu à cette commande. Le débogage réseau est peut-être coupé.", e)
        }
    }

    /** Image de l'écran, telle que la TV la donne. Vide ou refusée pour une vidéo protégée. */
    private fun picture(): ByteArray {
        val text = onTv("screencap -p 2>/dev/null | base64", 16 * 1024 * 1024).filter { !it.isWhitespace() }
        if (!text.startsWith("iVBOR")) throw TvException("La TV refuse de montrer cette image : la vidéo est protégée.")
        return try { decode64(text) } catch (_: IllegalArgumentException) { throw TvException("L'image de la TV est arrivée incomplète.") }
    }

    /** Dit aux lumières si un film joue. Sans l'accord de la TV, seuls les films des chaînes se reconnaissent, par leur programme. */
    private fun observe() {
        val s = remote.state
        if (!house.ready || s.link != Link.CONNECTED || !s.on) return
        if (actions.playing != null) return follow.see("", null)
        val streaming = s.app in FILM_APPS
        val channel = if (streaming) null else watching()
        if (!streaming && channel == null) return follow.see("", null)
        // Le lecteur de la TV annonce « lecture », « chargement » ou « pause ».
        val playing = if (canLook && s.app.isNotEmpty()) try { adbTools.nowPlaying(s.app)?.optString("state") ?: "" } catch (_: TvException) { null } else null
        if (streaming) return if (playing == null) Unit else follow.see(if (playing.isEmpty()) "" else s.app, playing == "pause")
        val show = try { guide.at(channel!!.name, guide.now()) } catch (_: TvException) { return }
        val film = show != null && (show.category == "film" || show.category == "telefilm")
        follow.see(if (film) "${channel.number}:${show!!.start}" else "", if (playing.isNullOrEmpty()) null else playing == "pause")
    }

    /** Vrai tant que les lumières doivent suivre la TV : le téléphone reste alors à son écoute. */
    val follows: Boolean get() = follow.on && house.ready

    /** Lumières du widget : pièce de la TV et ambiances à proposer. Vide sans lumière reliée. */
    fun lightChoices(): List<Pair<String, String>> = if (!house.ready) emptyList() else LIGHT_CHOICES
    val lightRoom: String get() = follow.room
    val lightsOn: Int get() = house.lit(follow.room)
    val lightAct: String get() = if (house.filmOn) "cinema" else house.lastAct

    private fun homeJson() = house.json().put("shared", store.get(HOME_SHARED) == "1").put("follow", follow.json()).put("plans", plans.json())

    /** Une image des trois sources de galeries, et d'aucune autre adresse. */
    private fun imageOf(url: String): ByteArray {
        if (!CASTABLE.matches(url)) throw TvException("Cette image ne peut pas être ouverte.")
        return try { Lookup.bytes(url, 12 * 1024 * 1024) } catch (e: java.io.IOException) { throw TvException("Cette image ne s'est pas téléchargée.", e) }
    }

    /** Pour la partager ou en faire un fond d'écran. À appeler hors du fil principal. */
    fun fetchImage(url: String): ByteArray = imageOf(url)

    private fun keptImages(): JSONArray = JSONArray(store.get("images.kept") ?: "[]")

    @Synchronized
    private fun keepImage(item: JSONObject, on: Boolean): String {
        val key = item.optString("full").ifEmpty { item.getString("photo") }
        if (!CASTABLE.matches(key)) throw TvException("Cette image ne peut pas être gardée.")
        val rest = keptImages().map { it }.filter { it.optString("full").ifEmpty { it.getString("photo") } != key }
        store.put("images.kept", JSONArray((if (on) listOf(item) else emptyList()) + rest.take(199)).toString())
        return if (on) "Image gardée dans Films > Mes images." else "Image retirée."
    }

    /** Trois idées pour ce soir : une à la télé, deux dans les abonnements. Chaque [turn] en propose d'autres. */
    private fun tonight(turn: Int): JSONObject {
        val late = guide.now() > guide.clock(22, 0)
        val apps = if (cinema.hasKey) try { cinema.tonight(turn, 2, late) } catch (e: TvException) { emptyList() } else emptyList()
        var problem = ""
        val shows = try {
            prepareGuide(maxOf(guide.now(), guide.clock(20, 45)))
            guide.picks(catalog.channels, 12, ranked = true)
        } catch (e: TvException) { problem = e.message.orEmpty(); emptyList() }
        val wanted = 3 - apps.size
        val live = (0 until minOf(wanted, shows.size)).map { shows[(turn * wanted + it) % shows.size] }.distinct()
        val items = JSONArray()
        for ((channel, show) in live) items.put(show.toJson().put("source", "tv").put("number", channel.number).put("channel", channel.name).put("favorite", channel.favorite)
            .put("minutes", (show.end - show.start) / 60_000).put("now", show.start <= guide.now() + 60_000))
        apps.forEach { f ->
            val offer = f.getJSONArray("offers").map { it }.first { it.getBoolean("mine") }
            items.put(JSONObject().put("source", "app").put("film", f).put("title", f.getString("title")).put("service", offer.getString("name")).put("tv", offer.getString("tv")))
        }
        if (items.length() == 0) throw TvException(problem.ifEmpty { "Rien à proposer pour le moment. Réessaie un peu plus tard." })
        return JSONObject().put("items", items).put("more", shows.size > wanted || apps.size == 2)
    }

    private fun needLook() { if (!canLook) throw TvException("Active d'abord « Lire la chaîne affichée sur la TV » dans les réglages : c'est ce qui permet ce geste.") }

    /** Pour la personne : la phrase seule, sans le contenu de l'écran que l'IA, elle, doit lire. */
    private fun gesture(block: () -> String): String {
        needLook()
        return try { brief(block()) } catch (e: TvException) { throw TvException(brief(e.message.orEmpty()), e) }
    }

    private fun player(action: String, seconds: Int): String = gesture { adbTools.player(action, seconds) }

    private fun watchTv(title: String, provider: String): String = gesture { adbTools.watch(title, provider) }

    /** Appli à l'écran, avec le titre qu'elle annonce si la TV a donné son accord. */
    private fun nowPlaying(): JSONObject {
        val pkg = remote.state.app
        val playing = if (canLook && pkg.isNotEmpty()) try { adbTools.nowPlaying(pkg) } catch (_: TvException) { null } else null
        return JSONObject().put("pkg", pkg).put("name", if (pkg.isEmpty()) "" else Icons.nameOf(pkg))
            .put("title", playing?.optString("title") ?: "").put("state", playing?.optString("state") ?: "")
    }

    private fun startApp(pkg: String): Boolean = canLook && try { adbTools.open(pkg) } catch (_: TvException) { false }

    /** Applis de la TV si elle a donné son accord, sinon les plus courantes. */
    private fun tvApps(): JSONObject {
        val installed = if (canLook) try { adbTools.installed() } catch (_: TvException) { emptyList() } else emptyList()
        val list = installed.ifEmpty { Icons.KNOWN.map { it.pkg } }
        return JSONObject().put("installed", installed.isNotEmpty()).put("items", list.toJson { put("pkg", it).put("name", Icons.nameOf(it)) })
    }

    /** Identifiant chez Free d'une chaîne de la personne, pour lire son programme. */
    private fun freeId(name: String): Int? {
        val channel = catalog.channels.firstOrNull { it.name == name }
        return channel?.link?.takeIf { it > 0 } ?: Oqee.id(name) ?: free.find(name)?.link
    }

    private fun prepareGuide(vararg times: Long) = freeGuide.prepare(catalog.channels.filter { !guide.covers(it.name) }.mapNotNull { freeId(it.name) }, times.toList())

    private fun remind(channel: Channel, title: String, start: Long): String {
        // Deux minutes d'avance, le temps d'allumer la TV.
        timers.add(maxOf(start - 120_000L, guide.now() + 1000), Timers.reminder(channel.number, "$title commence à ${Guide.hour(start)} sur ${channel.name}"))
        publish()
        return "Je te préviendrai juste avant ${Guide.hour(start)}."
    }

    private fun searchTv(app: String, query: String): String = when {
        canLook -> gesture { adbTools.search(app, query) }
        app == "youtube" -> actions.openLink("https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(query, "UTF-8"))
        else -> throw TvException("Pour chercher dans Google TV, active d'abord « Lire la chaîne affichée sur la TV » dans les réglages.")
    }

    private fun allowLook(on: Boolean): String {
        if (!on) { canLook = false; adb.close(); publish(); return "Zappette ne lit plus la chaîne à l'écran." }
        awaitReady()
        try {
            adb.shell(tvHost(), "echo ok", ask = true)
        } catch (e: Adb.NotAllowed) {
            throw TvException("La TV n'a pas donné son accord. Réessaie, puis choisis « Toujours autoriser » et OK sur la TV.", e)
        } catch (e: java.io.IOException) {
            throw TvException("Le débogage réseau de la TV ne répond pas. Active-le dans les options pour développeurs de la TV.", e)
        }
        canLook = true
        publish()
        work.launch { look() }
        return "C'est autorisé : Zappette lit maintenant la chaîne à l'écran."
    }

    // ---- Ordres programmés et raccourcis (widget, tuile, partage)

    private val clock by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "timers").apply { isDaemon = true } } }
    private var wake: ScheduledFuture<*>? = null

    private fun wakeInProcess(at: Long?) {
        wake?.cancel(false)
        wake = at?.let { clock.schedule({ runDue {} }, (it - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS) }
    }

    val hasTimers: Boolean get() = timers.all.isNotEmpty() || running.get() > 0
    private val running = AtomicInteger()

    /** Exécute les ordres arrivés à échéance, puis appelle [done]. Insiste un peu si la TV tarde à répondre. */
    fun runDue(done: () -> Unit) {
        running.incrementAndGet()
        work.launch {
            try {
                evening()
                if (daily) for (e in contents.dueReminders()) {
                    val minutes = ((e.getLong("start") - System.currentTimeMillis() + 59_999) / 60_000).toInt()
                    val text = (if (minutes <= 1) "Dans une minute" else "Dans $minutes minutes") + ", à " + Guide.hour(e.getLong("start")) + e.optString("place").let { if (it.isEmpty()) "" else "\n$it" }
                    notify(Notice(2000 + (e.getString("title") + e.getLong("start")).hashCode().and(0xFFFF), e.getString("title"), text, page = "agenda"))
                }
                if (daily) for (plan in plans.due()) for (attempt in 1..2) {
                    try {
                        if (plan.act != "cinema" || !house.filmOn) house.ambience(plan.act, plan.room)
                        break
                    } catch (e: TvException) {
                        if (attempt == 1) Thread.sleep(4000) // le Wi-Fi sort de veille
                        else listener?.invoke("notice", JSONObject().put("text", "Un horaire de lumière n'a pas pu se faire. ${e.message}"))
                    }
                }
                for (timer in timers.due()) {
                    val reminder = Timers.reminder(timer.command)
                    if (reminder != null) {
                        notify(Notice(1000 + reminder.channel, "Ça va commencer", reminder.text, "Mettre sur la TV", "tune", reminder.channel.toString()))
                        listener?.invoke("notice", JSONObject().put("text", reminder.text))
                        continue
                    }
                    for (attempt in 1..3) {
                        try {
                            if (!local.homeOnly(timer.command)) awaitReady()
                            val result = local.run(timer.command)?.joinToString(" ") ?: "Ordre incompris : ${timer.command}"
                            listener?.invoke("notice", JSONObject().put("text", result))
                            break
                        } catch (e: TvException) {
                            if (attempt == 3) listener?.invoke("notice", JSONObject().put("text", "« ${timer.command} » n'a pas pu se faire. ${e.message}"))
                        }
                    }
                }
                arm()
                publish()
            } finally {
                running.decrementAndGet()
                done()
            }
        }
    }

    /** Raccourci lancé hors de l'interface. [done] reçoit la phrase à montrer, ou null s'il n'y a rien à dire. */
    fun shortcut(action: String, value: String, done: (String?) -> Unit) = work.launch {
        done(
            try {
                if (action != "remind" && action != "light" && action != "music") awaitReady() // un rappel ou une lumière se passe de la TV
                when (action) {
                    "remind" -> remindFilm(value)
                    "key" -> { TvKey.valueOf(value).let { actions.onKey(it); remote.press(it) }; null }
                    "tune" -> { actions.tune(value); publish(); null }
                    "step" -> { step(value.toInt()); publish(); null }
                    "zap" -> { pilot.touch(value); null }
                    "music" -> { contents.key(value); publish(); null }
                    "zappetteTv" -> { val said = actions.launchZappette(); publish(); said }
                    "live" -> { actions.liveTv(); publish(); null }
                    "volume" -> { actions.setVolume(value.toInt()); null }
                    "link" -> actions.openLink(value)
                    "light" -> { house.ambience(value, follow.room); publish(); null }
                    else -> null
                }
            } catch (e: Exception) {
                describe(e)
            },
        )
    }

    /** Chaîne voisine dans la liste de la personne, comme les flèches de l'interface. */
    private fun step(by: Int) {
        val list = catalog.channels
        val at = list.indexOfFirst { it.number == watching()?.number }
        if (at < 0) remote.press(if (by > 0) TvKey.CHANNEL_UP else TvKey.CHANNEL_DOWN) else actions.tune(list[Math.floorMod(at + by, list.size)])
    }

    /** Ce que montrent le widget et l'écran verrouillé. [start] et [end] valent 0 sans programme connu. */
    class OnAir(val title: String, val detail: String, val start: Long, val end: Long, val logo: ByteArray?, val photo: ByteArray?, val track: Track? = null)

    /** Musique ou vidéo lue par Zappette sur la TV, en millisecondes. [skips] : il y a un titre d'après. */
    class Track(val playing: Boolean, val at: Long, val length: Long, val skips: Boolean, val video: Boolean)

    /** Zappette est à l'écran de la TV : ce qu'elle joue peut changer à tout moment. */
    val zappetteShown: Boolean get() = remote.state.let { it.link == Link.CONNECTED && it.on && it.app == Handover.PACKAGE } && pilot.known

    /** Zappette est à l'écran de la TV : elle répond, pour que les deux montrent la même chose. Sinon ce téléphone répond seul, tout de suite, sans rien ouvrir. */
    private fun readContent(a: JSONObject): JSONObject {
        if (zappetteShown) {
            val r = try { pilot.read(a) } catch (e: TvException) { if (a.getString("what").startsWith("music") && "relié" in e.message.orEmpty() && contents.spotify.linked) JSONObject() else throw e }
            if (r.has("data")) { meetTv(); return r }
        }
        return contents.here(a).also { if (a.getString("what") == "agenda") arm() }
    }

    /** Fait passer la musique sur la TV ou sur ce téléphone, au même endroit du titre. Ouvre Spotify là où il n'est pas prêt, puis l'attend. */
    private fun handMusic(toTv: Boolean): String {
        if (toTv) { awaitReady(); if (!remote.state.on) actions.launchZappette("musique") }
        for (attempt in 0..12) {
            val all = readContent(JSONObject().put("what", "musicDevices")).let { it.optJSONArray("data") ?: throw TvException("Relie d'abord Spotify à ce téléphone.") }.items()
            val to = if (toTv) all.filter { it.getString("type") in setOf("TV", "CAST_VIDEO") }.let { l -> l.firstOrNull { it.getString("name").equals(store.get("tv.name"), true) } ?: l.firstOrNull() }
                else all.firstOrNull { it.getString("name").equals(device, true) } ?: all.firstOrNull { it.getString("type") == "Smartphone" }
            if (to != null) {
                readContent(JSONObject().put("what", "musicMove").put("id", to.getString("id")).put("name", to.getString("name")).put("once", true))
                contents.forgetHeard()
                if (toTv) actions.launchZappette("platine")
                return if (toTv) "La musique continue sur la TV." else "La musique continue sur ce téléphone."
            }
            if (attempt == 0) if (toTv) { if (!startApp("com.spotify.tv.android")) remote.open("spotify://") } else listener?.invoke("spotifyOpen", JSONObject())
            Thread.sleep(1500)
        }
        throw TvException(if (toTv) "Spotify ne répond pas sur la TV. Y est-il installé et connecté à ton compte ?" else "Spotify ne répond pas sur ce téléphone. Ouvre-le une fois, puis recommence.")
    }

    /** État technique pour un signalement. Ni nom, ni adresse, ni compte, ni titre : seulement ce qui aide à trouver la panne. */
    private fun report(): JSONObject {
        val s = remote.state
        val out = JSONObject().put("version", version).put("tv", s.link.name).put("on", s.on).put("model", s.model).put("zappette", zappetteShown).put("known", pilot.known).put("mac", mac.paired).put("screen", canLook)
            .put("accounts", contents.linked().let { l -> JSONObject().put("agenda", l.getInt("agenda") > 0).put("photos", l.getBoolean("photos")).put("musique", l.getBoolean("musique")) })
        if (zappetteShown) try { pilot.state().let { t -> out.put("tvVersion", t.optString("version")).put("page", t.optString("page")).put("scene", t.optString("scene")).put("sound", t.optString("sound")) } } catch (_: TvException) {}
        return out
    }

    private val filmsBusy = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var filmsAt = 0L
    /** Films aimés, vus ou gardés : les mêmes sur la TV et ici, dès que l'un des deux change. */
    private fun meetFilms(tv: JSONObject) {
        if (!tv.has("marks")) return // une TV plus ancienne garde les siens
        fun mark(key: String) = store.get(key)?.toLongOrNull() ?: -1
        val mine = mark("cinema.met.mine"); val theirs = mark("cinema.met.tv")
        if (cinema.latest <= mine && tv.getLong("marks") <= theirs || System.currentTimeMillis() - filmsAt < 4000 || !filmsBusy.compareAndSet(false, true)) return
        filmsAt = System.currentTimeMillis()
        work.launch {
            try {
                val sent = cinema.changes(mine, 60)
                val got = pilot.read(JSONObject().put("what", "filmsSync").put("since", theirs).put("marks", sent.getJSONArray("marks"))).optJSONObject("data") ?: return@launch
                val new = cinema.merge(got.getJSONArray("marks"))
                store.put("cinema.met.mine", sent.getLong("upTo").toString()); store.put("cinema.met.tv", got.getLong("upTo").toString())
                for (m in new) if (m.getBoolean("kept") != m.getBoolean("was")) keepLater(m.getString("title"), m.getBoolean("kept"))
                if (new.isNotEmpty()) listener?.invoke("marks", JSONObject())
            } catch (_: TvException) {} finally { filmsBusy.set(false) }
        }
    }
    /** La même liste que « garde ça pour après », pour que l'IA la connaisse aussi. */
    private fun keepLater(title: String, on: Boolean) {
        if (on) later.add(title, "", "") else later.items().firstOrNull { it.link.isEmpty() && normalize(it.title) == normalize(title) }?.let(later::remove)
    }

    @Volatile private var metAt = 0L
    /** La TV et le téléphone se racontent ce qu'ils ont fait chacun de leur côté : vidéos commencées, gardées, chaînes suivies. */
    private fun meetTv() {
        val ops = contents.videos.todo()
        if (!zappetteShown || System.currentTimeMillis() - metAt < if (ops.length() > 0) 5000 else 120_000) return
        metAt = System.currentTimeMillis()
        work.launch {
            // Une demande à la TV est limitée en taille : la suite partira au passage suivant.
            val sent = JSONArray(); for (i in 0 until minOf(ops.length(), 60)) sent.put(ops.get(i))
            // Une TV plus ancienne ne connaît pas cette demande : chacun garde alors ses vidéos.
            try { pilot.read(JSONObject().put("what", "videosSync").put("ops", sent)).optJSONObject("data")?.let { contents.met(it, sent) } } catch (_: TvException) {}
        }
    }

    /** Peut télécharger le guide et une photo : à appeler hors du fil principal. */
    fun onAir(): OnAir {
        val s = remote.state
        val live = s.link == Link.CONNECTED
        if (zappetteShown) pilot.playing()?.let { p ->
            return OnAir(p.getString("title"), p.optString("detail").ifEmpty { "Zappette" }, 0, 0, null, p.optString("image").takeIf { it.startsWith("https://") }?.let(::photo),
                Track(p.optBoolean("playing"), p.optLong("at"), p.optLong("length"), p.optBoolean("skips"), p.optString("kind") == "video"))
        }
        // TV injoignable : ce qui a été demandé il y a longtemps n'est sûrement plus à l'écran.
        val channel = watching()?.takeIf { live || System.currentTimeMillis() - (actions.lastTuned?.at ?: 0) < 3 * 3_600_000L }
        if (channel == null) {
            val app = if (live && s.on) catalog.apps.firstOrNull { it.pkg == s.app } else null
            return OnAir(
                app?.name ?: actions.playing ?: if (live && !s.on) "TV en veille" else "Zappette", if (app != null) "À l'écran" else "Touche pour choisir une chaîne", 0, 0,
                app?.let { store.getBlob("image.${it.image}") }, null,
            )
        }
        val show = try { guide.at(channel.name, guide.now()) } catch (_: TvException) { null }
        return OnAir(
            show?.title ?: channel.name, if (show == null) "Chaîne ${channel.number}" else "${channel.name}, jusqu'à ${Guide.hour(show.end)}",
            show?.start ?: 0, show?.end ?: 0, store.getBlob("image.${channel.image}"), show?.image?.let(::photo),
        )
    }

    private var lastPhoto: Pair<String, ByteArray>? = null

    @Synchronized
    private fun photo(template: String): ByteArray? {
        if (template.isEmpty()) return null
        val url = template.replace("%d", "300").replace("/952x634/", "/480x320/")
        lastPhoto?.let { if (it.first == url) return it.second }
        return try { download(url, 1024 * 1024).also { lastPhoto = url to it } } catch (_: java.io.IOException) { null }
    }

    /** Commandes sur l'écran verrouillé, actives sauf si la personne les a refusées. */
    val lockWanted: Boolean get() = store.get("ui.lock") != "0"
    val tvOn: Boolean get() = remote.state.on
    val volume: Pair<Int, Int> get() = remote.state.let { it.volume to it.volumeMax }

    /** Chaînes à proposer dans le widget : les favorites, puis les premières. Le logo est un PNG, ou null. */
    fun shortcutChannels(count: Int): List<Pair<Channel, ByteArray?>> =
        catalog.channels.sortedByDescending { it.favorite }.take(count).map { it to store.getBlob("image.${it.image}") }

    val connected: Boolean get() = remote.state.link == Link.CONNECTED

    /** Touche envoyée par la plateforme elle-même (boutons de volume du téléphone). */
    fun press(key: TvKey) = keys.launch { try { actions.onPlayback(key); remote.press(key) } catch (_: TvException) {} }

    fun call(method: String, args: JSONObject, reply: (Boolean, Any) -> Unit) {
        (if (method == "key") keys else work).execute {
            try {
                reply(true, run(method, args) ?: JSONObject.NULL)
            } catch (e: Exception) {
                if (e !is TvException) onError(e)
                reply(false, describe(e))
            } catch (e: Error) {
                onError(e)
                // Mieux vaut un message qu'une appli qui se ferme.
                reply(false, "Erreur interne : ${e.javaClass.simpleName} ${e.message.orEmpty()} (${e.stackTrace.take(4).joinToString(" < ") { it.fileName + ":" + it.lineNumber }})")
            }
        }
    }

    private fun run(method: String, a: JSONObject): Any? = when (method) {
        "state" -> snapshot()
        "key" -> {
            val key = TvKey.parse(a.getString("key")) ?: throw TvException("Touche inconnue.")
            val known = actions.lastTuned
            actions.onKey(key)
            remote.press(key, Press.valueOf(a.optString("press", "SHORT")))
            if (actions.lastTuned != known) publish()
            null
        }
        "power" -> { awaitReady(); actions.power(null) }
        "volume" -> actions.setVolume(a.getInt("percent"))
        "text" -> actions.type(a.getString("text"))
        "tune" -> actions.tune(a.getInt("number").toString()).also { publish() }
        "launch" -> actions.launch(a.getString("name"))
        "liveTv" -> { awaitReady(); actions.liveTv().also { publish() } }
        "closeApp" -> { adbTools.close(a.getString("pkg")); "Appli fermée." }
        "nowPlaying" -> nowPlaying()
        "player" -> { awaitReady(); player(a.getString("action"), a.optInt("seconds")) }
        "oqeeMenu" -> gesture { adbTools.menu(a.getString("page")) }
        "watch" -> watchTv(a.getString("title").trim().ifEmpty { throw TvException("Écris d'abord un titre.") }, a.optString("provider"))
        "videos" -> lookup.videos(a.getString("query").trim().ifEmpty { throw TvException("Écris d'abord ce que tu cherches.") })
            .toJson { put("id", it.id).put("title", it.title).put("channel", it.channel).put("length", it.length) }
        "later" -> later.items().toJson { put("id", it.id).put("title", it.title).put("app", it.app).put("link", it.link).put("film", if (it.link.isEmpty()) cinema.kept(it.title) ?: JSONObject.NULL else JSONObject.NULL) }
        "laterAdd" -> later.add(a.getString("title"), a.optString("app"), a.optString("link"))
        "laterRemove" -> { later.items().firstOrNull { it.id == a.getInt("id") }?.let(later::remove); null }
        "cinemaKey" -> { cinema.saveKey(a.getString("key")); publish(); null }
        "cinemaServices" -> { cinema.services = a.getJSONArray("keys").let { k -> (0 until k.length()).mapNotNull { Cinema.Service.of(k.getString(it)) } }; publish(); null }
        "cinemaHome" -> cinema.home(a.optString("kind"))
        "cinemaList" -> cinema.list(a.optString("service"), a.optString("kind"), a.optString("genre"), a.optBoolean("rent"), a.optInt("page", 1))
        "cinemaSearch" -> cinema.search(a.getString("query").trim().ifEmpty { throw TvException("Écris d'abord un titre.") })
        "cinemaFind" -> cinema.find(a.getJSONArray("titles").let { t -> (0 until t.length()).map { t.getString(it) } })
        "people" -> people(a.optString("film"), a.optJSONArray("names").strings())
        "person" -> cinema.person(a.getInt("id"))
        "gallery" -> gallery(a.optString("film").trim(), a.optString("person").trim(), a.optString("subject").trim())
        "filmImages" -> JSONArray(cinema.images(a.getString("kind"), a.getInt("id")))
        "portraits" -> JSONArray(cinema.portraits(a.getInt("id")))
        "castImage" -> {
            val url = a.getString("url")
            if (!CASTABLE.matches(url)) throw TvException("Cette image ne peut pas aller sur la TV.")
            cast.show(tvHost(), url, a.optString("title").take(120))
            null
        }
        "castStop" -> { cast.stop(tvHost()); null }
        "pictures" -> JSONArray(encyclopedia.pictures(a.getJSONArray("subjects").strings()))
        "film" -> cinema.film(a.getString("kind"), a.getInt("id"))
        "filmMark" -> cinema.mark(a).also {
            if (a.getString("what") == "keep") keepLater(a.getString("title"), a.getBoolean("on"))
        }
        "record" -> actions.record(a.getBoolean("start"))
        "radio" -> actions.playRadio(a.getString("name")).also { publish() }
        "radioSearch" -> JSONArray(lookup.stations(a.optString("query").trim(), a.optString("tag").trim()))
        "radioPlay" -> {
            val station = Station(a.getString("name").trim(), a.getString("url").trim())
            if (!Regex("https?://\\S+").matches(station.url)) throw TvException("L'adresse de cette radio est illisible.")
            actions.playRadio(station).also { publish() }
        }
        "radioTitle" -> actions.station?.takeIf { it.name == actions.playing }?.let { Lookup.titleOf(it.url) }.orEmpty()
        "radioLogo" -> {
            val url = a.getString("url")
            if (!url.startsWith("https://")) throw TvException("Ce logo n'est pas disponible.")
            try { Lookup.bytes(url, 600 * 1024) } catch (_: java.io.IOException) { null }?.let(::dataUrl) ?: ""
        }
        "radioStop" -> actions.stopRadio().also { publish() }

        "pairStart" -> pairStart(a.getString("host").trim(), a.optString("name").trim())
        "pairFinish" -> pairFinish(a.getString("code"))
        "pairCancel" -> { pairing?.close(); pairing = null; null }
        "forget" -> { remote.disconnect(); listOf("tv.host", "tv.name").forEach { store.put(it, null) }; publish(); null }
        "rename" -> { store.put("tv.name", a.getString("name").trim().ifEmpty { null }); publish(); null }
        "retry" -> { store.get("tv.host")?.let { remote.connect(it) }; null }

        "saveChannels" -> { catalog.saveChannels(a.getJSONArray("items")); publish(); null }
        "freeChannels" -> free.list().toJson { put("number", it.number).put("name", it.name).put("link", it.id).put("service", it.service).put("logo", it.logo.isNotEmpty()) }
        "freeLogo" -> free.logo(a.getInt("id"), a.getInt("height").coerceIn(40, 400))
        "saveImage" -> catalog.saveImage(a.getString("data"))
        "image" -> catalog.image(a.getString("id"))
        "findLogo" -> when (a.optString("kind")) {
            "apps" -> {
                val parent = if (a.optString("pkg").isEmpty()) catalog.parentOf(a.getString("name")) else null
                if (parent != null) icons.app(parent.pkg, parent.name) else icons.app(a.optString("pkg"), a.getString("name"))
            }
            "stations" -> icons.station(a.getString("name"))
            else -> logos.find(a.getString("name"))?.let(::dataUrl)
        }
        "tvApps" -> tvApps()
        "attachLogos" -> { catalog.attachLogos(a.optString("kind", "channels"), a.getJSONArray("items")); publish(); null }
        "saveApps" -> { catalog.saveApps(a.getJSONArray("items")); publish(); null }
        "saveStations" -> { catalog.saveStations(a.getJSONArray("items")); publish(); null }
        "saveScenarios" -> {
            val items = a.getJSONArray("items")
            for (i in 0 until items.length()) {
                val steps = items.getJSONObject(i).getString("steps")
                if (steps.isNotBlank() && !local.understands(steps)) throw TvException("Je ne comprends pas tous les ordres de « $steps ». Sépare-les par des virgules.")
            }
            catalog.saveScenarios(items)
            publish()
            null
        }
        "home" -> { house.refresh(); homeJson() }
        "homeFollow" -> { follow.save(a.getJSONObject("change")); publish(); null }
        "homePlans" -> { plans.save(a.getJSONArray("items")); arm(); publish(); null }
        "homeTint" -> { house.tint(a.getInt("hue").mod(360), a.getInt("saturation").coerceIn(0, 100), a.optInt("bright", 60).coerceIn(5, 100), follow.room); null }
        "homeUntint" -> { house.untint(); null }
        "tonight" -> tonight(a.optInt("turn"))
        "images" -> keptImages()
        "imageKeep" -> keepImage(a.getJSONObject("item"), a.getBoolean("on"))
        "imageData" -> dataUrl(imageOf(a.getString("url")))
        "homeLink" -> house.connect(a.getString("id"), a.getString("secret")).also { store.put("home.scenario", store.get("home.scenario") ?: addCinema()); shareHome() }
        "homeReload" -> house.reload().also { shareHome() }
        "homeForget" -> { house.forget(); if (store.get(HOME_SHARED) == "1") { store.put(HOME_SHARED, null); shareHome(true) }; publish(); null }
        "homeSet" -> { house.set(a.getString("id"), a.getJSONObject("change")); null }
        "homeRoom" -> house.setRoom(a.getString("room"), a.getJSONObject("change")).trim().ifEmpty { null }
        "homeName" -> { house.rename(a.getString("id"), a.getString("name"), a.getString("room"), a.getBoolean("light"), a.optJSONArray("feeds")?.let { f -> (0 until f.length()).map { f.getString(it) } }.orEmpty()); shareHome(); null }
        "homeCinema" -> house.cinema(a.getBoolean("on"), a.optString("room"))
        "homeShare" -> {
            val on = a.getBoolean("on")
            if (!mac.paired) throw TvException("Associe d'abord ton Mac dans Réglages > Mac.")
            mac.home(if (on) house.share() else emptyHome())
            store.put(HOME_SHARED, if (on) "1" else null)
            publish()
            if (on) "Claude Code peut maintenant régler tes lumières." else "Le Mac a oublié tes lumières."
        }
        "tvLaunch" -> { awaitReady(); actions.launchZappette() }
        "tvPage" -> { awaitReady(); actions.showPage(a.getString("page")) }
        // Le plus court chemin vers une page : la liaison directe, sinon un lien, sinon allumer la TV dessus.
        "tvGo" -> {
            awaitReady()
            val page = a.getString("page"); require(page in Handover.PAGES)
            pilot.quick(Pilot.order("page").put("page", page)) ?: if (remote.state.on) actions.showPage(page) else actions.launchZappette(page)
        }
        "pilot" -> if (a.optString("do") == "music" && !zappetteShown && contents.spotify.linked) contents.key(a.getString("key")) else if (a.optBoolean("calm")) pilot.quick(a) ?: throw TvException("La TV n'a pas pris cette demande.") else { awaitReady(); pilot.send(a) }
        "pilotState" -> try { pilot.state() } catch (_: TvException) { JSONObject().put("open", false) }.let { s ->
            if (s.getBoolean("open")) { meetTv(); meetFilms(s) } else contents.playing()?.let { s.put("music", it).put("here", true) }
            s.put("check", pilot.check)
        }
        "pilotRead" -> readContent(a)
        // Le lecteur du téléphone garde ses propres listes : la TV les apprend à la prochaine rencontre.
        "phoneVideo" -> contents.here(a.also { require(it.getString("what").startsWith("video")) })
        "videoHand" -> {
            awaitReady()
            if (!remote.state.on) actions.launchZappette("videos")
            pilot.send(Pilot.order("video").put("video", a.getJSONObject("video")).put("at", a.getInt("at")))
        }
        "musicHand" -> handMusic(a.getString("to") == "tv")
        "agendaLead" -> { contents.lead = a.getInt("minutes"); arm(); null }
        "report" -> report()
        "accounts" -> contents.linked().put("lead", contents.lead)
        "accountsCopy" -> {
            awaitReady()
            val got = pilot.demand(Pilot.order("read").put("what", "accounts")).optJSONObject("data") ?: throw TvException("La TV n'a rien donné.")
            val done = contents.adopt(got); arm()
            JSONObject().put("done", JSONArray(done)).put("linked", contents.linked())
        }
        "accountSet" -> when (a.getString("what")) {
            "agenda" -> contents.setCalendars(a.getString("value")).also { arm() }
            "photos" -> contents.setAlbum(a.getString("value"))
            "musique" -> { contents.spotify.client = a.getString("value").trim(); "Identifiant gardé." }
            "ville" -> { contents.setCity(a.getString("value")); "Météo de ${contents.city}." }
            else -> throw TvException("Compte inconnu.")
        }
        "accountForget" -> { contents.forget(a.getString("what")); arm(); null }
        "spotifyStart" -> contents.connect { error -> listener?.invoke("spotify", JSONObject().put("error", error)) }
        "spotifyFinish" -> { contents.spotify.finish(a.getString("value")); null }
        "pilotPair" -> { awaitReady(); pilot.pair() }
        "tvSend" -> tvSend(a.getString("code"))
        "homeAdopt" -> { house.adopt(a.getJSONObject("home")); publish(); null }
        "scenario" -> { val name = a.getString("name"); if (!local.homeOnly(name)) try { awaitReady() } catch (e: TvException) { if (!local.touchesHome(name)) throw e }; local.run(a.getString("name"))?.joinToString(" ").also { publish() } ?: throw TvException("Ce scénario contient un ordre incompris.") }
        "timer" -> local.schedule(
            if (a.has("at")) a.getLong("at") else guide.now() + a.getInt("minutes") * 60_000L, a.getString("command"),
        ).also { publish() }
        "timerCancel" -> { timers.cancel(if (a.has("id")) a.getInt("id") else null); publish(); null }
        "remind" -> remind(catalog.channels.firstOrNull { it.number == a.getInt("number") } ?: throw TvException("Cette chaîne n'est plus dans ta liste."), a.getString("title"), a.getLong("start"))
        "picks" -> {
            prepareGuide(maxOf(guide.now(), guide.clock(20, 45)))
            guide.picks(catalog.channels).shown()
        }
        "search" -> {
            prepareGuide(*LongArray(5) { guide.now() + it * 6 * 3_600_000L })
            guide.search(catalog.channels, a.getString("query")).take(30).shown()
        }
        "searchTv" -> searchTv(a.getString("app"), a.getString("query").trim().ifEmpty { throw TvException("Écris d'abord un titre.") })
        "guide" -> guideFor(a.optString("when", "now"))
        "lock" -> { store.put("ui.lock", if (a.getBoolean("on")) null else "0"); publish(); null }
        "grid" -> gridFor(a.getLong("from"), a.getLong("to"))
        "haptic" -> { store.put("ui.haptic", a.getInt("force").coerceIn(0, 3).toString()); publish(); null }
        "films" -> { store.put("ui.films", a.getInt("stars").toString()); arm(); publish(); null }
        "noticesAsked" -> { store.put("ui.notices", "1"); publish(); null }
        "checkUpdate" -> {
            if (!mac.paired) throw TvException("Associe d'abord ton Mac : c'est lui qui garde les nouvelles versions.")
            checkUpdate()
            pending().ifEmpty { null }?.let { "Zappette $it est prête." } ?: "Tu as la dernière version que ton Mac connaît."
        }
        "updates" -> updates()
        "updateMac" -> mac.install("macUpdate").optString("version")
        "updateTv" -> updateTv()
        "view" -> { store.put("ui.channels", a.getString("channels")); null }

        "learnTuner" -> {
            val app = remote.state.app.ifEmpty { throw TvException("La TV n'indique pas l'appli à l'écran.") }
            val other = if ("launcher" in app) "l'accueil" else catalog.apps.firstOrNull { it.pkg == app }?.name
            if (other != null) throw TvException("La TV affiche $other, pas une chaîne. Mets d'abord une chaîne TNT à l'écran.")
            actions.tunerPackage = app
            publish()
            "C'est retenu : Zappette reviendra ici avant de changer de chaîne."
        }
        "forgetTuner" -> { actions.tunerPackage = null; publish(); null }
        "screen" -> allowLook(a.getBoolean("on"))
        "oqeeLinks" -> { actions.oqeeLinks = a.getBoolean("on"); publish(); null }
        "confirmWithOk" -> { actions.confirmWithOk = a.getBoolean("on"); publish(); null }

        "openLink" -> { awaitReady(); actions.openLink(a.getString("url")) }
        "ask" -> ask(a.getString("text").trim(), voice = a.optBoolean("voice"), note = a.optString("note"), photo = a.optString("photo").ifEmpty { null }?.let(::tvPhoto))
        "askReset" -> { assistant.reset(); newTalk = true; null }
        "askVia" -> { store.put("ai.via", if (a.getBoolean("mac")) "mac" else null); publish(); null }
        "macPair" -> mac.pair(a.getString("host").trim(), a.getString("code"), device).also { newTalk = true; store.put("ai.via", "mac"); checkedAt = 0; arm(); publish() }
        "macMove" -> { mac.move(a.getString("host").trim()); publish(); null }
        "macForget" -> { mac.forget(); store.put(HOME_SHARED, null); update = null; versions = null; store.put("ai.via", null); publish(); null }
        "aiSettings" -> {
            if (a.has("key")) store.putSecret("ai.key", a.getString("key").trim().ifEmpty { null })
            if (a.has("model")) store.put("ai.model", a.getString("model"))
            publish()
            null
        }

        "mcpToken" -> { store.putSecret("mcp.token", null); publish(); "Nouveau jeton créé. Les anciens accès sont coupés." }
        else -> throw IllegalArgumentException("Commande inconnue : $method")
    }

    /** Tient le Mac au courant d'une nouvelle liste. S'il dort, elle partira au prochain changement. */
    private fun shareHome(clear: Boolean = false) {
        if (!mac.paired || !clear && store.get(HOME_SHARED) != "1") return
        work.launch { try { mac.home(if (clear) emptyHome() else house.share()) } catch (_: TvException) {} }
    }

    /** Un scénario d'exemple, ajouté une seule fois. */
    private fun addCinema(): String {
        if (catalog.findScenario("Cinéma") == null) catalog.saveScenarios(catalog.scenariosJson().put(JSONObject().put("name", "Cinéma").put("steps", "mode cinéma")))
        return "1"
    }

    private fun List<Pair<Channel, Show>>.shown() = toJson { (channel, show) ->
        show.toJson().put("number", channel.number).put("day", if (show.start > guide.clock(23, 59) + 5 * 3_600_000L) "Demain" else "")
    }

    /** Programme de chaque chaîne, pour l'écran Chaînes. */
    private fun guideFor(moment: String): JSONObject {
        val result = JSONObject()
        val time = guide.now()
        prepareGuide(if (moment == "now") time else guide.clock(21, 15))
        for (channel in catalog.channels) {
            val show = (if (moment == "now") guide.at(channel.name, time) else guide.evening(channel.name)) ?: continue
            val json = show.toJson()
            if (moment == "now") guide.after(channel.name, show.end)?.let { json.put("next", it.title) }
            result.put(channel.number.toString(), json)
        }
        return result
    }

    /** Programme de toutes les chaînes entre deux heures, pour la grille. */
    private fun gridFor(from: Long, to: Long): JSONObject {
        val end = minOf(to, from + 12 * 3_600_000L)
        prepareGuide(from - 3 * 3_600_000L, from + 3 * 3_600_000L)
        val result = JSONObject()
        var failure: TvException? = null
        for (channel in catalog.channels) {
            try {
                result.put(channel.number.toString(), guide.between(channel.name, from, end).toJson { json -> json.toJson() })
            } catch (e: TvException) {
                failure = e
            }
        }
        if (result.length() == 0) failure?.let { throw it }
        return result
    }

    // ---- Appairage

    private fun pairStart(host: String, name: String): Any? {
        if (host.isEmpty()) throw TvException("Indique l'adresse IP de la TV.")
        pairing?.close()
        // La TV ne garde qu'un appareil par nom : partagé, il ferait oublier le téléphone en appairant le Mac, et inversement.
        val own = Identity.load(store, TV_IDENTITY) ?: Identity.create("zappette-" + ByteArray(4).also { SecureRandom().nextBytes(it) }.toHex())
        val attempt = Pairing(own, host, ports.pairing)
        try {
            attempt.start("Zappette $device ${own.print.take(4)}")
        } catch (e: java.io.IOException) {
            attempt.close()
            throw TvException("Pas de réponse de la TV à l'adresse $host. Vérifie qu'elle est allumée et sur le même Wi-Fi.", e)
        }
        pairing = attempt
        store.put("pairing.host", host)
        store.put("pairing.name", name.ifEmpty { "TV" })
        return null
    }

    private fun pairFinish(code: String): Any? {
        val attempt = pairing ?: throw TvException("Relance l'appairage : le code a expiré.")
        try {
            attempt.finish(code)
        } catch (e: java.io.IOException) {
            pairing = null
            throw TvException("La TV a fermé l'appairage. Recommence pour obtenir un nouveau code.", e)
        }
        pairing = null
        attempt.identity.save(store, TV_IDENTITY)
        val host = store.get("pairing.host")!!
        store.put("pin.$host", null)
        store.put("tv.host", host)
        store.put("tv.name", store.get("pairing.name"))
        remote.connect(host)
        return "TV appairée."
    }

    // ---- IA

    /** L'interface envoie une photo JPEG déjà réduite, sous forme d'adresse data:. */
    private fun tvPhoto(data: String): ByteArray {
        val bytes = try { decode64(data.substringAfter("base64,", "")) } catch (_: IllegalArgumentException) { ByteArray(0) }
        if (!Relay.isPhoto(bytes)) throw TvException("Cette photo ne peut pas être envoyée. Reprends-la.")
        return bytes
    }

    /** [note] : bouton touché dans une interface de l'IA, ou interface qu'elle a mal écrite. */
    private fun ask(question: String, photo: ByteArray? = null, voice: Boolean = false, note: String = ""): JSONObject {
        val text = question.ifEmpty { if (photo == null) "" else PHOTO_ONLY }
        if (text.isEmpty()) throw TvException("Écris ou dicte une demande.")
        // Un ordre simple pour la maison n'a pas besoin de l'IA : il part tout de suite, même sans le Mac.
        if (photo == null && note.isEmpty() && house.ready && local.touchesHome(text)) {
            if (!local.homeOnly(text)) awaitReady()
            return JSONObject().put("answer", local.run(text)!!.joinToString(" ").also { publish() })
        }
        if (viaMac) {
            val answer = mac.ask((text + note + context(text) + taste(text + note)).framed(voice), newTalk, photo) {
                // Le Mac a pu zapper : la télécommande doit le savoir aussi.
                TUNED.find(it)?.let { m -> actions.remember(m.groupValues[1].toInt()); publish() }
                listener?.invoke("action", JSONObject().put("text", it))
            }
            newTalk = false
            return drawn(answer, voice)
        }
        val key = store.getSecret("ai.key")
        if (key != null) {
            val answer = assistant.ask((text + note + taste(text + note)).framed(voice), key, model(), photo) { listener?.invoke("action", JSONObject().put("text", it)) }
            publish()
            return drawn(answer, voice)
        }
        if (photo != null) throw TvException("Pour lire une photo, associe ton Mac ou ajoute une clé API dans les réglages.")
        if (!GUIDE_ONLY.containsMatchIn(text) && !local.homeOnly(text)) awaitReady()
        val done = local.run(text) ?: throw TvException(
            "Je n'ai pas compris. Sans clé API, je connais les ordres simples : « mets Arte », « volume à 20 », « qu'est-ce qu'il y a ce soir ? », « éteins dans 30 minutes ».",
        )
        publish()
        return JSONObject().put("answer", done.joinToString(" "))
    }

    /** À voix haute, une réponse courte ; à l'écran, une interface possible. */
    private fun String.framed(voice: Boolean) = (if (voice) SPOKEN else Ui.READY).let { if (length + it.length < Relay.MAX_QUESTION) this + it else this }

    /** Distribution d'un film, ou personnes citées. Wikipédia complète TMDB, et le remplace sans clé. */
    private fun people(film: String, names: List<String>): JSONObject {
        if (film.isNotBlank() && (cinema.hasKey || names.isEmpty())) cinema.cast(film)?.let { return it }
        val found = if (cinema.hasKey) cinema.people(names) else names.map { JSONObject().put("name", it).put("photo", "") }
        val missing = found.filter { it.optString("photo").isEmpty() }.map { it.getString("name") }
        val more = if (missing.isEmpty()) emptyMap() else try { encyclopedia.pictures(missing).map { it.getString("name") to it.getString("photo") }.toMap() } catch (_: TvException) { emptyMap() }
        found.forEach { p -> more[p.getString("name").trim()]?.let { if (it.isNotEmpty()) p.put("photo", it) } }
        return JSONObject().put("title", "").put("people", JSONArray(found))
    }

    /** Images d'un film, d'une personne ou d'un article, avec de quoi ouvrir la fiche. */
    private fun gallery(film: String, person: String, subject: String): JSONObject {
        if (film.isNotEmpty()) {
            val found = cinema.title(film) ?: throw TvException("Titre introuvable : $film.")
            val images = cinema.images(found.getString("kind"), found.getInt("id"))
            return JSONObject().put("film", found).put("items", JSONArray(images.onEach { it.put("name", found.getString("title")).put("text", found.optString("summary")) }))
        }
        if (person.isNotEmpty() && cinema.hasKey) {
            val found = cinema.people(listOf(person)).single()
            val images = if (found.has("id")) cinema.portraits(found.getInt("id")) else emptyList()
            if (images.isNotEmpty()) return JSONObject().put("person", found).put("items", JSONArray(images.onEach { it.put("name", found.getString("name")) }))
        }
        val name = subject.ifEmpty { person }
        val first = encyclopedia.pictures(listOf(name)).filter { it.getString("photo").isNotEmpty() }
        val files = encyclopedia.gallery(name)
        // L'image principale ouvre la galerie, une seule fois.
        return JSONObject().put("items", JSONArray(first + files.filter { f -> first.none { it.getString("full") == f.getString("full") } }))
    }

    private fun drawn(answer: String, voice: Boolean): JSONObject {
        val split = Ui.split(answer)
        val result = JSONObject().put("answer", split.text)
        if (!voice && split.messages.length() > 0) result.put("ui", split.messages)
        if (!voice && split.error.isNotEmpty()) result.put("uiError", split.error)
        return result
    }

    /** Abonnements et goûts, ajoutés seulement quand la question porte sur quelque chose à regarder. */
    private fun taste(text: String): String {
        if (!cinema.hasKey || !TO_WATCH.containsMatchIn(text)) return ""
        val note = "\n\n[Note de l'appli : ${cinema.context()}]"
        return if (text.length + note.length + 300 > Relay.MAX_QUESTION) "" else note
    }

    /** Le Mac ignore ce qui a été demandé depuis le téléphone. */
    private fun context(text: String): String {
        look()
        val name = watching()?.name ?: return ""
        val known = if (actions.lastTuned?.seen == true) "la chaîne à l'écran" else "la dernière chaîne demandée depuis ce téléphone"
        val note = "\n\n[Note de l'appli : $known est $name.]"
        return if (text.length + note.length > Relay.MAX_QUESTION) "" else note
    }

    /** Dernière chaîne demandée, si la télévision en direct semble toujours à l'écran. */
    private fun watching(): Channel? {
        val s = remote.state
        val tuner = actions.tunerPackage
        if (s.link == Link.CONNECTED && (!s.on || tuner != null && s.app.isNotEmpty() && s.app != tuner)) return null
        val last = actions.lastTuned ?: return null
        return catalog.channels.firstOrNull { it.number == last.number }
    }

    private val viaMac: Boolean get() = mac.paired && store.get("ai.via") == "mac"

    private fun model() = store.get("ai.model") ?: MODELS.first()

    // ---- MCP

    /** Démarre le serveur. Côté Android, un service de premier plan le garde en vie. */
    fun startMcp(loopbackOnly: Boolean = false) { http.start(loopbackOnly); store.put("mcp.on", "1"); publish() }
    fun stopMcp() { http.stop(); store.put("mcp.on", null); publish() }
    val mcpWanted: Boolean get() = store.get("mcp.on") == "1"

    @Synchronized
    private fun mcpToken(): String = store.getSecret("mcp.token")
        ?: ByteArray(24).also { SecureRandom().nextBytes(it) }.toHex().also { store.putSecret("mcp.token", it) }

    fun mcpUrl(): String = "http://${localAddress() ?: "adresse-du-telephone"}:${ports.mcp}/mcp"

    // ---- État

    private fun tvHost() = store.get("tv.host") ?: throw TvException("Aucune TV n'est configurée.")

    fun publish() {
        listener?.invoke("state", snapshot())
        onChange?.invoke()
    }

    /** Force de la vibration des touches, de 0 (coupée) à 3. */
    val haptic: Int get() = store.get("ui.haptic")?.toIntOrNull() ?: 2

    private fun snapshot(): JSONObject {
        val s = remote.state
        val tv = JSONObject()
            .put("host", store.get("tv.host") ?: "")
            .put("name", store.get("tv.name") ?: "")
            .put("link", s.link.name)
            .put("on", s.on)
            .put("app", s.app)
            .put("appName", catalog.apps.firstOrNull { it.pkg == s.app }?.name ?: "")
            .put("volume", s.volume)
            .put("volumeMax", s.volumeMax)
            .put("muted", s.muted)
            .put("model", s.model)
        return JSONObject()
            .put("tv", tv)
            .put("channels", catalog.channelsJson())
            .put("apps", catalog.appsJson())
            .put("stations", catalog.stationsJson())
            .put("scenarios", catalog.scenariosJson())
            .put("timers", timers.json())
            .put("channelView", store.get("ui.channels") ?: "now")
            .put("radio", actions.playing ?: "")
            .put("tuner", actions.tunerPackage ?: "")
            .put("watching", watching()?.number ?: 0)
            .put("watchingSeen", actions.lastTuned?.seen == true)
            .put("screen", canLook)
            .put("lastChannel", actions.lastTuned?.number ?: 0)
            .put("pilot", pilot.known)
            .put("lock", lockWanted)
            .put("haptic", haptic)
            .put("films", filmStars)
            .put("noticesAsked", store.get("ui.notices") == "1")
            .put("version", version)
            .put("update", pending())
            .put("oqeeLinks", actions.oqeeLinks)
            .put("confirmWithOk", actions.confirmWithOk)
            .put("ai", JSONObject().put("hasKey", store.getSecret("ai.key") != null).put("model", model()).put("models", JSONArray(MODELS)))
            .put("mac", JSONObject().put("paired", mac.paired).put("host", mac.host).put("name", mac.name).put("on", viaMac))
            .put("cinema", JSONObject().put("hasKey", cinema.hasKey).put("services", cinema.services.let { mine -> Cinema.Service.values().toList().toJson { put("key", it.name).put("name", it.label).put("on", it in mine) } }))
            .put("home", homeJson())
            .put("mcp", JSONObject().put("on", http.running).put("url", mcpUrl()).put("token", mcpToken()))
    }

    private fun describe(e: Exception): String = when (e) {
        is TvException -> e.message!!
        is org.json.JSONException -> "Commande incomplète : ${e.message}"
        else -> "Erreur inattendue : ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private val TUNED = Regex("^Chaîne (\\d+) \\(.*\\) demandée")
        private val CASTABLE = Regex("https://(upload\\.wikimedia\\.org|image\\.tmdb\\.org|i\\.ytimg\\.com)/[^\\s\\\\]+")
        private const val SPOKEN = "\n\n[Note de l'appli : conversation à voix haute. Réponds en deux ou trois phrases courtes qui s'écoutent bien, sans liste, tableau ni lien, sauf demande de détails.]"
        private const val HOME_SHARED = "home.shared"
        private fun emptyHome() = JSONObject().put("devices", JSONArray()).put("labels", JSONObject())
        private val PLAYBACK = setOf(TvKey.PLAY, TvKey.PAUSE, TvKey.PLAY_PAUSE)
        /** Applis où ce qui joue est presque toujours un film ou un épisode. YouTube et la musique n'en sont pas. */
        private val FILM_APPS = setOf("com.netflix.ninja", "com.disney.disneyplus", "com.amazon.amazonvideo.livingroom", "com.apple.atve.androidtv.appletv", "com.canal.android.canal", "com.wbd.stream", "com.cbs.ca",
            "com.crunchyroll.crunchyroid", "com.google.android.videos", "fr.francetv.pluzz", "fr.tf1.mytf1", "fr.m6.m6replay", "tv.arte.plus7", "com.plexapp.android", "org.videolan.vlc", "org.xbmc.kodi")
        private val LIGHT_CHOICES = listOf("normal" to "Normal", "dim" to "Tamisée", "cinema" to "Cinéma", "sunset" to "Soleil", "off" to "Éteindre")
        private const val FILMS = 900
        private const val UPDATE = 901
        /** Au-delà de ce retard, prévenir des films du soir n'a plus d'intérêt. */
        private const val EVENING = 45 * 60_000L
        private const val TV_IDENTITY = "identity.tv"

        /** Ces demandes aboutissent même si la TV est éteinte. */
        private val TO_WATCH = Regex("films?\\b|s[ée]ries?\\b|regarder|\\bvoir\\b|conseil|propose|recommand|id[ée]e|soir|netflix|prime|disney", RegexOption.IGNORE_CASE)
        private val GUIDE_ONLY = Regex("ce soir|demain|en ce moment|programme|annule|\\bdans \\d+|\\d ?h", RegexOption.IGNORE_CASE)

        const val PHOTO_ONLY = "Voici ce que ma TV affiche. Dis-moi ce que tu vois et ce que je peux faire."
        val MODELS = listOf("claude-haiku-5-5", "claude-sonnet-5-6", "claude-opus-5-6")

        /** Adresse de cet appareil sur le Wi-Fi, de préférence à celles d'un VPN ou du réseau mobile. */
        fun localAddress(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("en") }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        } catch (_: Exception) {
            null
        }
    }
}
