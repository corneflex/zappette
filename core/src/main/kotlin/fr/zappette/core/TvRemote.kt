package fr.zappette.core

import java.io.IOException
import java.io.OutputStream
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

enum class TvKey(val code: Int) {
    UP(19), DOWN(20), LEFT(21), RIGHT(22), OK(23),
    HOME(3), BACK(4), MENU(82), SETTINGS(176), INFO(165), GUIDE(172), SEARCH(84),
    POWER(26), SLEEP(223), WAKEUP(224),
    VOLUME_UP(24), VOLUME_DOWN(25), MUTE(164),
    CHANNEL_UP(166), CHANNEL_DOWN(167), LAST_CHANNEL(229), TV(170), INPUT(178),
    PLAY_PAUSE(85), PLAY(126), PAUSE(127), STOP(86), NEXT(87), PREVIOUS(88), REWIND(89), FORWARD(90),
    RECORD(130), RECORDINGS(173),
    RED(183), GREEN(184), YELLOW(185), BLUE(186),
    SUBTITLES(175), AUDIO_TRACK(222), TELETEXT(233), DELETE(67), ENTER(66),
    N0(7), N1(8), N2(9), N3(10), N4(11), N5(12), N6(13), N7(14), N8(15), N9(16);

    companion object {
        fun digit(d: Int) = values()[N0.ordinal + d]
        fun parse(name: String) = values().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    }
}

enum class Press(val code: Int) { SHORT(3), LONG_START(1), LONG_END(2) }

enum class Link { NONE, CONNECTING, CONNECTED, UNREACHABLE, NEEDS_PAIRING }

data class TvState(
    val link: Link = Link.NONE,
    val on: Boolean = false,
    val app: String = "",
    val volume: Int = 0,
    val volumeMax: Int = 0,
    val muted: Boolean = false,
    val model: String = "",
)

/** Ce que l'application attend d'une TV. L'implémentation réelle est [AndroidTvRemote]. */
interface TvRemote {
    val state: TvState
    fun press(key: TvKey, press: Press = Press.SHORT)
    fun type(text: String)
    fun open(link: String)
}

/**
 * Télécommande Android TV / Google TV (protocole v2, port 6466). Garde la connexion ouverte et la rétablit seule.
 * Un seul thread lit la TV ; les écritures peuvent venir de n'importe quel thread.
 */
class AndroidTvRemote(
    /** Relue à chaque connexion : un nouvel appairage, même fait par un autre processus, la remplace. */
    private val identity: () -> Identity,
    private val store: Store,
    private val port: Int = 6466,
    private val onChange: (before: TvState, after: TvState) -> Unit,
) : TvRemote {
    private val lock = Object()
    @Volatile override var state = TvState()
        private set
    private var host: String? = null
    private var worker: Thread? = null
    private var socket: SSLSocket? = null
    private var output: OutputStream? = null
    @Volatile private var lastSeen = 0L
    @Volatile private var connectedAt = 0L
    private var immediate = false
    @Volatile private var refused: String? = null
    private var imeCounter = 0
    private var fieldCounter = 0
    private var activeFeatures = WANTED_FEATURES

    fun connect(newHost: String) {
        disconnect()
        synchronized(lock) {
            host = newHost
            worker = Worker(newHost)
        }
        update { TvState(link = Link.CONNECTING) }
        worker?.start()
    }

    private inner class Worker(private val target: String) : Thread("tv-remote") {
        init { isDaemon = true }
        override fun run() = loop(target)
    }

    fun disconnect() {
        val old: SSLSocket?
        synchronized(lock) {
            host = null
            worker = null
            old = socket
            socket = null
            output = null
            lock.notifyAll()
        }
        old?.closeNow()
        update { TvState() }
    }

    /**
     * Réessaie sans attendre. Au réveil du téléphone, la connexion peut être morte sans que rien ne l'ait signalé :
     * si la TV n'a plus donné signe de vie, on coupe pour en ouvrir une neuve.
     */
    fun retryNow() {
        val stale = synchronized(lock) {
            immediate = true
            lock.notifyAll()
            socket.takeIf { System.currentTimeMillis() - lastSeen > 8000 }
        }
        stale?.closeNow()
    }

    /** Attend brièvement que la TV soit prête, utile quand l'appli ou le serveur MCP vient d'être réveillé. */
    fun awaitConnected(timeoutMs: Long = 5000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        retryNow()
        while (state.link != Link.CONNECTED) {
            when {
                state.link == Link.NONE -> throw TvException("Aucune TV n'est configurée. Appaire-la d'abord.")
                state.link == Link.NEEDS_PAIRING && refused != identity().print -> connect(store.get("tv.host") ?: throw TvException("Aucune TV n'est configurée."))
                state.link == Link.NEEDS_PAIRING -> throw TvException(NOT_RECOGNISED)
                System.currentTimeMillis() > deadline -> throw TvException("La TV ne répond pas. Vérifie qu'elle est allumée et sur le même Wi-Fi.")
            }
            Thread.sleep(50)
        }
        // La TV annonce son appli et son volume juste après la connexion : sans eux, on zapperait à l'aveugle.
        while (state.link == Link.CONNECTED && (state.app.isEmpty() || state.volumeMax == 0) && System.currentTimeMillis() - connectedAt < 1000) {
            Thread.sleep(20)
        }
    }

    override fun press(key: TvKey, press: Press) = send { message(10) { int(1, key.code); int(2, press.code) } }

    override fun open(link: String) = send { message(90) { string(1, link) } }

    override fun type(text: String) {
        if (text.isEmpty()) return
        val end = text.length
        send {
            message(21) {
                int(1, imeCounter)
                int(2, fieldCounter)
                message(3) { int(1, 1); message(2) { int(1, end); int(2, end); string(3, text) } }
            }
        }
    }

    private fun send(build: ProtoWriter.() -> Unit) {
        val message = proto(build)
        try {
            synchronized(lock) { (output ?: throw TvException("La TV n'est pas connectée.")).writeDelimited(message) }
        } catch (e: IOException) {
            synchronized(lock) { socket }?.closeNow()
            throw TvException("La connexion à la TV vient d'être coupée. Réessaie.", e)
        }
    }

    private fun isCurrent() = synchronized(lock) { worker === Thread.currentThread() }

    private fun loop(host: String) {
        var delay = 1000L
        var refusals = 0
        var used = ""
        while (isCurrent()) {
            synchronized(lock) { immediate = false }
            update { it.copy(link = Link.CONNECTING) }
            var ready = false
            try {
                used = identity().print
                session(host) { ready = true; delay = 1000L; refusals = 0 }
            } catch (e: Exception) {
                if (!isCurrent()) return
                // Un refus TLS répété avant la moindre réponse : la TV ne connaît pas (ou plus) ce téléphone.
                // Une seule fois ne prouve rien, Android signale aussi de cette façon une simple coupure réseau.
                refusals = if (!ready && e is SSLException) refusals + 1 else 0
                if (refusals >= 3 || e.isCertificateChanged()) {
                    refused = used
                    update { TvState(link = Link.NEEDS_PAIRING) }
                    return
                }
            }
            if (!isCurrent()) return
            update { it.copy(link = Link.UNREACHABLE) }
            synchronized(lock) {
                if (worker === Thread.currentThread() && !immediate) lock.wait(delay)
                immediate = false
            }
            delay = (delay * 2).coerceAtMost(15_000L)
        }
    }

    private fun session(host: String, onReady: () -> Unit) {
        val pinKey = "pin.$host"
        val s = identity().connect(host, port, store.get(pinKey))
        try {
            // La TV envoie un ping toutes les 5 s : 16 s de silence veulent dire qu'elle est partie.
            s.soTimeout = 16_000
            synchronized(lock) {
                if (worker !== Thread.currentThread()) return
                socket = s
                lastSeen = System.currentTimeMillis()
            }
            activeFeatures = WANTED_FEATURES
            val input = s.inputStream.buffered()
            var first = true
            while (isCurrent()) {
                val message = input.readDelimited()
                lastSeen = System.currentTimeMillis()
                if (first) {
                    first = false
                    store.put(pinKey, Identity.fingerprint(s.session.peerCertificates[0] as X509Certificate))
                    synchronized(lock) { output = s.outputStream }
                    onReady()
                }
                handle(message)
            }
        } finally {
            synchronized(lock) { if (socket === s) { socket = null; output = null } }
            s.closeNow()
        }
    }

    private fun handle(m: ProtoMessage) {
        when {
            m.has(8) -> send { message(9) { int(1, m.message(8).int(1)) } }
            m.has(1) -> {
                val configure = m.message(1)
                activeFeatures = activeFeatures and configure.int(1)
                val device = configure.message(2)
                update { it.copy(model = listOf(device.string(2), device.string(1)).filter(String::isNotBlank).joinToString(" ")) }
                send {
                    message(1) {
                        int(1, activeFeatures)
                        message(2) { int(3, 1); string(4, "1"); string(5, "atvremote"); string(6, "1.0.0") }
                    }
                }
            }
            m.has(2) -> send { message(2) { int(1, activeFeatures) } }
            m.has(40) -> {
                if (state.link != Link.CONNECTED) connectedAt = System.currentTimeMillis()
                update { it.copy(link = Link.CONNECTED, on = m.message(40).bool(1)) }
            }
            m.has(50) -> {
                val v = m.message(50)
                update { it.copy(volume = v.int(7), volumeMax = v.int(6), muted = v.bool(8)) }
            }
            m.has(20) -> {
                val inject = m.message(20)
                imeCounter = inject.message(1).int(1)
                fieldCounter = inject.message(2).int(1)
                update { it.copy(app = inject.message(1).string(12)) }
            }
            m.has(22) -> if (m.message(22).has(2)) fieldCounter = m.message(22).message(2).int(1)
            m.has(21) -> {
                if (imeCounter == 0) imeCounter = m.message(21).int(1)
                if (fieldCounter == 0) fieldCounter = m.message(21).int(2)
            }
        }
    }

    private fun update(change: (TvState) -> TvState) {
        val before: TvState
        val next: TvState
        synchronized(lock) {
            // Une connexion abandonnée ne doit plus rien changer à l'état affiché.
            val thread = Thread.currentThread()
            if (thread is Worker && thread !== worker) return
            before = state
            next = change(before)
            if (next == before) return
            state = next
        }
        onChange(before, next)
    }

    companion object {
        const val NOT_RECOGNISED = "La TV ne reconnaît plus cet appareil : il faut refaire l'appairage."

        // ping 1, touches 2, saisie 4, marche/arrêt 32, volume 64, ouverture de liens 512
        private const val WANTED_FEATURES = 1 or 2 or 4 or 32 or 64 or 512
    }
}
