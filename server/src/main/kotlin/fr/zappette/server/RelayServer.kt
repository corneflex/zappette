package fr.zappette.server

import fr.zappette.core.FileStore
import fr.zappette.core.Identity
import fr.zappette.core.Relay
import fr.zappette.core.TvException
import fr.zappette.core.decode64
import fr.zappette.core.isNewer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phones admitted and current pairing code. The file is read again each time: the `associer`
 * or `dissocier` command, run in another process, therefore takes effect at once.
 */
class Guests(private val file: File) {
    /** A TV ([tv]) is entitled to its updates and to asking questions, without ever reaching a folder on the Mac: anyone can sit down in front of a TV. */
    class Phone(val print: String, val name: String, val tv: Boolean = false)

    val phones: List<Phone> get() = parse(FileStore(file).get("phones"))

    fun admits(print: String, tv: Boolean = false) = phones.any { it.print == print && it.tv == tv }

    @Synchronized
    fun remove(phone: Phone) = save(phones.filter { it.print != phone.print })

    /** Opens pairing for ten minutes. A new code replaces the previous one. */
    fun invite(tv: Boolean = false): String {
        val code = Relay.newCode()
        FileStore(file).apply {
            put("code.tries", "0")
            put("code.until", (System.currentTimeMillis() + LIFETIME).toString())
            put("newest", null)
            put("code.tv", if (tv) "1" else null)
            put("code", code)
        }
        return code
    }

    /** Phone paired thanks to the last code, if it was used. */
    val newest: String? get() = FileStore(file).get("newest")
    val inviting: Boolean get() = currentCode(FileStore(file)) != null

    /** Checks the phone's proof and returns the Mac's. The code works only once, and five failures cancel it. */
    @Synchronized
    fun admit(print: String, name: String, proof: String, mac: String): String {
        val store = FileStore(file)
        val code = currentCode(store) ?: throw TvException("Aucune association n'est en cours sur le Mac. Lance-la pour obtenir un code.")
        val tries = (store.get("code.tries")?.toIntOrNull() ?: 0) + 1
        store.put("code.tries", tries.toString())
        if (!Relay.same(proof, Relay.proof(code, "telephone", print, mac))) {
            if (tries >= MAX_TRIES) {
                store.put("code", null)
                throw TvException("Trop d'essais. Demande un nouveau code sur le Mac.")
            }
            throw TvException("Ce code n'est pas le bon. Vérifie-le sur le Mac.")
        }
        val label = name.filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Téléphone" }
        save(phones.filter { it.print != print } + Phone(print, label, store.get("code.tv") != null))
        FileStore(file).apply { put("newest", label); put("code", null) }
        return Relay.proof(code, "mac", print, mac)
    }

    private fun currentCode(store: FileStore) = store.get("code")?.takeIf { (store.get("code.until")?.toLongOrNull() ?: 0) > System.currentTimeMillis() }

    private fun save(list: List<Phone>) =
        FileStore(file).put("phones", JSONArray(list.map { JSONObject().put("print", it.print).put("name", it.name).also { o -> if (it.tv) o.put("tv", true) } }).toString())

    private fun parse(text: String?): List<Phone> {
        val items = JSONArray(text ?: return emptyList())
        return (0 until items.length()).map { items.getJSONObject(it) }.map { Phone(it.getString("print"), it.getString("name"), it.optBoolean("tv")) }
    }

    private companion object {
        const val LIFETIME = 10 * 60_000L
        const val MAX_TRIES = 5
    }
}

/** App the installer put next to the server: Zappette-<version>.apk for the phone, Zappette-TV-<version>.apk for the TV. */
class PhoneApp(val file: File, val version: String) {
    fun sha(): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    companion object {
        private val NAME = Regex("Zappette-(TV-)?(\\d+(?:\\.\\d+)*)\\.apk")

        /** Read again at each request: a new version is offered without restarting the relay. */
        fun latest(folder: File?, tv: Boolean = false): PhoneApp? = folder?.listFiles().orEmpty()
            .mapNotNull { f -> NAME.matchEntire(f.name)?.takeIf { it.groupValues[1].isNotEmpty() == tv }?.let { PhoneApp(f, it.groupValues[2]) } }
            .fold(null as PhoneApp?) { best, app -> if (best == null || isNewer(app.version, best.version)) app else best }
    }
}

/** Receives questions from paired phones, over TLS, and passes them to Claude Code one by one. */
class RelayServer(private val identity: Identity, private val guests: Guests, private val name: String, private val claude: ClaudeCode, private val access: Access? = null, private val apps: File? = null, private val updates: Updates? = null, private val tvApp: TvSide? = null, private val restart: () -> Unit = {}, private val home: (JSONObject) -> Unit = {}) {
    /** The TV app, seen from the Mac: installed version (empty if unknown) and installation. */
    interface TvSide { fun version(): String; fun install(file: File, version: String): String }

    private class Talk(val session: String, val at: Long, val folder: File?)

    private val self = Identity.fingerprint(identity.certificate)
    private val talks = HashMap<String, Talk>()
    private val busy = AtomicBoolean()
    private val pool = ThreadPoolExecutor(0, 12, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val pulse = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "relais-pouls").apply { isDaemon = true } }

    fun serve(port: Int): Nothing {
        val server = ServerSocket()
        server.reuseAddress = true
        try { server.bind(InetSocketAddress(port)) } catch (e: IOException) { throw TvException("Le port $port est déjà utilisé sur ce Mac.", e) }
        while (true) {
            val client = try { server.accept() } catch (_: IOException) { Thread.sleep(200); continue }
            try { pool.execute { welcome(client) } } catch (_: RejectedExecutionException) { client.close() }
        }
    }

    private fun welcome(client: Socket) = client.use {
        try {
            client.soTimeout = 15_000
            Relay.Channel(identity.accept(client)).use { channel ->
                try {
                    handle(channel, channel.receive())
                } catch (e: TvException) {
                    channel.send("error", "text" to e.message!!)
                }
            }
        } catch (_: IOException) {
            // Visitor gone, or not speaking our language.
        } catch (e: Exception) {
            System.err.println("Relais : $e")
        }
    }

    private fun handle(channel: Relay.Channel, message: JSONObject) {
        when (message.optString("type")) {
            "pair" -> {
                val proof = guests.admit(channel.peer, message.optString("name"), message.optString("proof"), self)
                channel.send("paired", "name" to name, "proof" to proof)
            }
            "ask", "askPhoto" -> {
                known(channel)
                val text = message.optString("text").trim()
                if (text.isEmpty() || text.length > Relay.MAX_QUESTION) throw TvException("Demande vide ou trop longue.")
                ask(channel, text, message.optBoolean("fresh"), if (message.optString("type") == "askPhoto") photo(channel) else null)
            }
            "tvAsk" -> {
                known(channel, tv = true)
                val text = message.optString("text").trim()
                if (text.isEmpty() || text.length > Relay.MAX_QUESTION) throw TvException("Demande vide ou trop longue.")
                ask(channel, text, message.optBoolean("fresh"), null, tv = true)
            }
            "compose" -> {
                known(channel)
                val text = message.optString("text").trim()
                if (text.isEmpty() || text.length > Relay.MAX_COMPOSE) throw TvException("Demande vide ou trop longue.")
                compose(channel, text)
            }
            "home" -> {
                known(channel)
                home(message.optJSONObject("home") ?: throw TvException("Demande incomplète."))
                channel.send("done")
            }
            "versions" -> {
                known(channel)
                val u = updates ?: throw TvException("Ce relais ne sait pas se mettre à jour.")
                val next = u.waiting()
                channel.send("versions", "mac" to version, "phone" to PhoneApp.latest(apps)?.version.orEmpty(), "tv" to PhoneApp.latest(apps, true)?.version.orEmpty(), "tvHas" to (tvApp?.version().orEmpty()),
                    "next" to (next?.let { JSONObject().put("mac", it.version).put("phone", it.phone).put("tv", it.tv) } ?: JSONObject.NULL))
            }
            "package" -> {
                known(channel)
                val pack = (updates ?: throw TvException("Ce relais ne sait pas se mettre à jour.")).receive(channel, message.optLong("size"))
                channel.send("done", "version" to pack.version)
            }
            "macUpdate" -> {
                known(channel)
                val pack = working(channel) { (updates ?: throw TvException("Ce relais ne sait pas se mettre à jour.")).install() }
                channel.send("done", "version" to pack.version)
                restart()
            }
            "tvUpdate" -> {
                known(channel)
                val app = PhoneApp.latest(apps, true) ?: throw TvException("Le Mac n'a pas l'appli de la TV.")
                val said = working(channel) { (tvApp ?: throw TvException("Ce relais ne sait pas atteindre la TV.")).install(app.file, app.version) }
                channel.send("done", "text" to said)
            }
            "inviteTv" -> {
                known(channel)
                channel.send("invited", "code" to guests.invite(tv = true))
            }
            "app", "tvApp" -> {
                val tv = message.optString("type") == "tvApp"
                known(channel, tv)
                val app = PhoneApp.latest(apps, tv)
                if (app == null) channel.send("app", "version" to "")
                else channel.send("app", "version" to app.version, "size" to app.file.length(), "sha" to app.sha())
            }
            "appFile", "tvAppFile" -> {
                val tv = message.optString("type") == "tvAppFile"
                known(channel, tv)
                val app = PhoneApp.latest(apps, tv)?.takeIf { it.version == message.optString("version") } ?: throw TvException("Cette version n'est plus sur le Mac. Réessaie.")
                app.file.inputStream().use(channel::sendParts)
            }
            else -> throw TvException("Le Mac ne connaît pas cette demande. Mets Zappette à jour.")
        }
    }

    /** The Mac itself is admitted: the `essai` command holds its private key. */
    private fun known(channel: Relay.Channel, tv: Boolean = false) {
        if (channel.peer != self && !guests.admits(channel.peer, tv)) throw TvException(if (tv) "Cette TV n'est plus associée au Mac. Envoie de nouveau tes réglages depuis le téléphone." else "Ce téléphone n'est plus associé au Mac. Associe-le de nouveau dans les réglages.")
    }

    /** Gives a sign of life during long work. */
    private fun <T> working(channel: Relay.Channel, work: () -> T): T {
        val beat = pulse.scheduleWithFixedDelay({ try { channel.send("pulse") } catch (_: IOException) {} }, 5, 5, TimeUnit.SECONDS)
        try { return work() } finally { beat.cancel(false) }
    }

    /** Requested only once the phone is recognised: a stranger cannot fill the Mac's memory. */
    private fun photo(channel: Relay.Channel): ByteArray {
        channel.send("photo")
        val bytes = ByteArrayOutputStream()
        while (true) {
            val message = channel.receive()
            if (message.optString("type") == "done") break
            bytes.write(try { decode64(message.optString("data")) } catch (_: IllegalArgumentException) { ByteArray(0) })
            if (bytes.size() > Relay.MAX_PHOTO) break
        }
        return bytes.toByteArray().takeIf(Relay::isPhoto) ?: throw TvException("Cette photo ne peut pas être lue. Reprends-la.")
    }

    private fun ask(channel: Relay.Channel, text: String, fresh: Boolean, photo: ByteArray?, tv: Boolean = false) {
        if (!busy.compareAndSet(false, true)) throw TvException("Claude Code répond déjà à une autre question. Réessaie dans un instant.")
        val beat = pulse.scheduleWithFixedDelay({ try { channel.send("pulse") } catch (_: IOException) {} }, 10, 10, TimeUnit.SECONDS)
        try {
            val now = System.currentTimeMillis()
            val open = if (tv) null else access?.folder
            val known = talks[channel.peer]?.takeIf { !fresh && now - it.at < TALK_LIFETIME && it.folder == open }
            val answer = claude.ask(text, known?.session, open, photo) { action -> try { channel.send("action", "text" to action) } catch (_: IOException) {} }
            answer.session?.let { talks[channel.peer] = Talk(it, System.currentTimeMillis(), open) }
            channel.send("answer", "text" to answer.text)
        } catch (e: TvException) {
            // A damaged conversation must not block the next questions.
            talks.remove(channel.peer)
            throw e
        } finally {
            beat.cancel(false)
            busy.set(false)
        }
    }

    /** Outside any conversation: the one under way in "Demander" is not disturbed. */
    private fun compose(channel: Relay.Channel, text: String) {
        if (!busy.compareAndSet(false, true)) throw TvException("Claude Code répond déjà à une autre question. Réessaie dans un instant.")
        val beat = pulse.scheduleWithFixedDelay({ try { channel.send("pulse") } catch (_: IOException) {} }, 10, 10, TimeUnit.SECONDS)
        try { channel.send("answer", "text" to claude.compose(text)) } finally { beat.cancel(false); busy.set(false) }
    }

    private val version get() = VERSION

    private companion object {
        const val TALK_LIFETIME = 60 * 60_000L
    }
}
