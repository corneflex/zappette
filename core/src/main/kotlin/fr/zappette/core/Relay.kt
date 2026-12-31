package fr.zappette.core

import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket

/**
 * Encrypted connection between the phone and the Mac, where Claude Code answers questions.
 * Each side recognises the other by the fingerprint of its TLS certificate, exchanged once and for all at pairing.
 */
object Relay {
    const val PORT = 8766
    const val MAX_QUESTION = 4000
    /** A request to write a scenario carries the list of devices, channels and apps. */
    const val MAX_COMPOSE = 40_000

    /** A photo of the TV reduced by the phone weighs 100 to 400 KB. */
    const val MAX_PHOTO = 2_000_000

    fun isPhoto(bytes: ByteArray) = bytes.size in 4..MAX_PHOTO && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    /** No I, L, O or U: nothing that gets confused when copying. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CODE_SIZE = 10
    private const val ROUNDS = 200_000

    /** Ten characters, or 50 bits: too many to be found by trial during the few minutes the code is valid. */
    fun newCode(): String {
        val random = SecureRandom()
        return String(CharArray(CODE_SIZE) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }

    fun cleanCode(typed: String): String? {
        val code = typed.uppercase().replace('O', '0').replace('I', '1').replace('L', '1').filter { it.isLetterOrDigit() }
        return code.takeIf { it.length == CODE_SIZE && it.all { c -> c in ALPHABET } }
    }

    /**
     * Proof that [side] knows the code, tied to the two certificates seen by the connection. A man in the middle
     * would necessarily present another certificate: the proof they relayed would be worthless.
     */
    fun proof(code: String, side: String, phone: String, mac: String): String {
        val salt = "zappette-relais|$phone|$mac".toByteArray()
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(side.toByteArray()).toHex()
        }
    }

    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /** One JSON message per line, both ways. */
    class Channel(private val socket: SSLSocket) : Closeable {
        private val input = BufferedInputStream(socket.inputStream)

        val peer: String = Identity.fingerprint(socket.session.peerCertificates[0] as X509Certificate)

        fun timeout(ms: Int) { socket.soTimeout = ms }

        @Synchronized
        fun send(type: String, vararg fields: Pair<String, Any>) {
            val message = JSONObject().put("type", type)
            fields.forEach { (k, v) -> message.put(k, v) }
            socket.outputStream.apply {
                write((message.toString() + "\n").toByteArray(Charsets.UTF_8))
                flush()
            }
        }

        fun receive(): JSONObject {
            val line = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) throw IOException("Connexion fermée")
                if (b == '\n'.code) break
                if (line.size() >= MAX_LINE) throw IOException("Message trop long")
                line.write(b)
            }
            return try { JSONObject(String(line.toByteArray(), Charsets.UTF_8)) } catch (e: JSONException) { throw IOException("Message illisible", e) }
        }

        /** Sends a file in chunks, each small enough to fit on a line. */
        fun sendParts(input: java.io.InputStream) {
            val buffer = ByteArray(96 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                send("part", "data" to encode64(buffer.copyOf(n)))
            }
            send("done")
        }

        override fun close() = socket.closeNow()
    }

    private const val MAX_LINE = 256 * 1024
}

/** Phone side: pairs with the Mac, then asks it questions. With [tv], Zappette TV side, which only takes its updates and Claude's answers from it, without access to files. */
class RelayClient(private val identity: Identity, private val store: Store, private val port: Int = Relay.PORT, private val tv: Boolean = false) {
    val host: String get() = store.get("mac.host") ?: ""
    val name: String get() = store.get("mac.name") ?: ""
    val paired: Boolean get() = store.get("mac.pin") != null

    fun pair(host: String, typed: String, phoneName: String): String {
        if (host.isBlank()) throw TvException("Indique l'adresse du Mac.")
        val code = Relay.cleanCode(typed) ?: throw TvException("Le code compte dix caractères. Recopie-le depuis le Mac.")
        open(host, null).use { channel ->
            val phone = Identity.fingerprint(identity.certificate)
            channel.timeout(20_000)
            val reply = try {
                channel.send("pair", "name" to phoneName, "proof" to Relay.proof(code, "telephone", phone, channel.peer))
                channel.receive()
            } catch (e: IOException) {
                throw TvException("Le Mac a coupé la connexion. Réessaie.", e)
            }
            if (reply.optString("type") != "paired") throw TvException(reply.optString("text").ifEmpty { "Le Mac a refusé l'association." })
            if (!Relay.same(reply.optString("proof"), Relay.proof(code, "mac", phone, channel.peer))) {
                throw TvException("Cet appareil n'a pas pu prouver qu'il est ton Mac. Vérifie l'adresse.")
            }
            store.put("mac.pin", channel.peer)
            store.put("mac.host", host)
            store.put("mac.name", reply.optString("name").ifEmpty { "Mac" })
        }
        return "Associé à $name."
    }

    fun move(host: String) { store.put("mac.host", host.ifEmpty { throw TvException("Indique l'adresse du Mac.") }) }

    fun forget() = listOf("mac.pin", "mac.host", "mac.name").forEach { store.put(it, null) }

    /** [fresh] starts a new conversation. [onAction] receives what Claude Code does, as it happens. */
    fun ask(text: String, fresh: Boolean, photo: ByteArray? = null, onAction: (String) -> Unit): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        if (text.length > Relay.MAX_QUESTION) throw TvException("Ta demande est trop longue : ${Relay.MAX_QUESTION} caractères au plus.")
        open(host, pin).use { channel ->
            channel.timeout(SILENCE)
            try {
                // A word other than "ask": a Mac still on 1.18 refuses it, instead of answering while ignoring the photo.
                channel.send(if (tv) "tvAsk" else if (photo == null) "ask" else "askPhoto", "text" to text, "fresh" to fresh)
                while (true) {
                    val message = channel.receive()
                    when (message.optString("type")) {
                        "photo" -> photo?.let { channel.sendParts(it.inputStream()) }
                        "action" -> onAction(message.optString("text"))
                        "answer" -> return message.optString("text")
                        "error" -> throw TvException(message.optString("text").ifEmpty { "Le Mac n'a pas pu répondre." })
                    }
                }
            } catch (e: IOException) {
                throw TvException("La connexion avec le Mac s'est coupée avant la réponse. Il s'est peut-être mis en veille.", e)
            }
        }
    }

    /** Has Claude write something, outside the conversation and without any tool. */
    fun compose(text: String): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        if (text.length > Relay.MAX_COMPOSE) throw TvException("Ta demande est trop longue.")
        open(host, pin).use { channel ->
            channel.timeout(SILENCE)
            try {
                channel.send("compose", "text" to text)
                while (true) {
                    val message = channel.receive()
                    when (message.optString("type")) {
                        "answer" -> return message.optString("text")
                        "error" -> throw TvException(message.optString("text").ifEmpty { "Le Mac n'a pas pu répondre." })
                    }
                }
            } catch (e: IOException) {
                throw TvException("La connexion avec le Mac s'est coupée avant la réponse. Il s'est peut-être mis en veille.", e)
            }
        }
    }

    /** Asks the Mac for a code for the TV, which will pair by itself. This code gives access to updates and questions, never to the Mac's files or settings. */
    fun inviteTv(): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send("inviteTv"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            if (reply.optString("type") != "invited") throw TvException(reply.optString("text").ifEmpty { "Le Mac n'a pas donné de code." })
            return reply.getString("code")
        }
    }

    /** Hands the Mac what it takes to control the lights, or makes it forget them. */
    fun home(shared: JSONObject) {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send("home", "home" to shared); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            if (reply.optString("type") != "done") throw TvException(reply.optString("text").ifEmpty { "Le Mac n'a pas pu enregistrer tes lumières." })
        }
    }

    /** App version the Mac holds ready, and what it takes to check its file. Null if the Mac has none. */
    class App(val version: String, val size: Long, val sha: String)

    fun app(): App? {
        val pin = store.get("mac.pin") ?: return null
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send(if (tv) "tvApp" else "app"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            // A Mac still on 1.16 or earlier answers with an error: it has nothing to offer.
            if (reply.optString("type") != "app" || reply.optString("version").isEmpty()) return null
            return App(reply.getString("version"), reply.getLong("size"), reply.getString("sha"))
        }
    }

    /** Versions the Mac knows: its own, those it holds ready, the TV's. Null if it is too old to answer. */
    fun versions(): JSONObject? {
        val pin = store.get("mac.pin") ?: return null
        open(host, pin).use { channel ->
            channel.timeout(20_000)
            val reply = try { channel.send("versions"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            return reply.takeIf { it.optString("type") == "versions" }
        }
    }

    /** Sends the Mac a package chosen on the phone. The Mac checks its signature before keeping it. Returns its version. */
    fun sendPackage(file: java.io.File, onProgress: (Int) -> Unit): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(30_000)
            try {
                channel.send("package", "size" to file.length())
                channel.receive().let { if (it.optString("type") != "go") throw TvException(tooOld(it)) }
                var sent = 0L
                file.inputStream().use { input ->
                    val buffer = ByteArray(96 * 1024)
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        channel.send("part", "data" to encode64(buffer.copyOf(n)))
                        sent += n; onProgress((sent * 100 / file.length()).toInt())
                    }
                }
                channel.send("done")
                return finish(channel).optString("version")
            } catch (e: IOException) { throw TvException("La connexion avec le Mac s'est coupée pendant l'envoi. Réessaie.", e) }
        }
    }

    /** Has the ready version installed, on the Mac ("macUpdate") or by it on the TV ("tvUpdate"). */
    fun install(what: String): JSONObject {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(SILENCE)
            return try { channel.send(what); finish(channel) } catch (e: IOException) { throw TvException("La connexion avec le Mac s'est coupée.", e) }
        }
    }

    private fun finish(channel: Relay.Channel): JSONObject {
        while (true) {
            val reply = channel.receive()
            when (reply.optString("type")) { "pulse" -> Unit; "done" -> return reply; else -> throw TvException(tooOld(reply)) }
        }
    }

    private fun tooOld(reply: JSONObject) = reply.optString("text").ifEmpty { "Le Mac n'a pas pu le faire." }

    /** Copies the app into [target], which only exists at the end if the file is exactly the one announced. */
    fun download(app: App, target: java.io.File, onProgress: (Int) -> Unit) {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        val part = java.io.File(target.path + ".part")
        try {
            open(host, pin).use { channel ->
                channel.timeout(20_000)
                channel.send(if (tv) "tvAppFile" else "appFile", "version" to app.version)
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                part.outputStream().use { out ->
                    while (true) {
                        val message = channel.receive()
                        when (message.optString("type")) {
                            "part" -> {
                                val bytes = decode64(message.getString("data"))
                                size += bytes.size
                                if (size > app.size) throw IOException("Fichier trop long")
                                digest.update(bytes)
                                out.write(bytes)
                                onProgress((size * 100 / app.size).toInt())
                            }
                            "done" -> break
                            else -> throw TvException(message.optString("text").ifEmpty { "Le Mac n'a pas pu envoyer la mise à jour." })
                        }
                    }
                }
                if (size != app.size || !Relay.same(digest.digest().toHex(), app.sha)) throw TvException("La mise à jour est arrivée abîmée. Réessaie.")
            }
            target.delete()
            if (!part.renameTo(target)) throw TvException("La mise à jour n'a pas pu être enregistrée. Il manque peut-être de la place.")
        } catch (e: IOException) {
            throw TvException("La connexion avec le Mac s'est coupée pendant le téléchargement. Réessaie.", e)
        } finally {
            part.delete()
        }
    }

    private fun open(host: String, pin: String?): Relay.Channel = try {
        Relay.Channel(identity.connect(host, port, pin))
    } catch (e: Exception) {
        if (e.isCertificateChanged()) throw TvException("Un autre appareil répond à l'adresse du Mac. Corrige l'adresse, ou associe de nouveau le Mac.", e)
        throw TvException("Le Mac ne répond pas à l'adresse $host. Vérifie qu'il est allumé, éveillé et sur le même Wi-Fi.", e)
    }

    private companion object {
        /** The Mac gives a sign of life every ten seconds. */
        const val SILENCE = 35_000
    }
}

/** Compares two versions "1.9" and "1.10" number by number. */
fun isNewer(version: String, than: String): Boolean {
    fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
    val a = parts(version)
    val b = parts(than)
    for (i in 0 until maxOf(a.size, b.size)) {
        val difference = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (difference != 0) return difference > 0
    }
    return false
}
