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
 * Liaison chiffrée entre le téléphone et le Mac, où Claude Code répond aux questions.
 * Chaque côté reconnaît l'autre à l'empreinte de son certificat TLS, échangée une fois pour toutes à l'association.
 */
object Relay {
    const val PORT = 8766
    const val MAX_QUESTION = 4000

    /** Une photo de la TV réduite par le téléphone pèse 100 à 400 Ko. */
    const val MAX_PHOTO = 2_000_000

    fun isPhoto(bytes: ByteArray) = bytes.size in 4..MAX_PHOTO && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    /** Sans I, L, O ni U : rien qui se confonde en recopiant. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CODE_SIZE = 10
    private const val ROUNDS = 200_000

    /** Dix caractères, soit 50 bits : trop pour être retrouvé par essais pendant les quelques minutes où le code sert. */
    fun newCode(): String {
        val random = SecureRandom()
        return String(CharArray(CODE_SIZE) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }

    fun cleanCode(typed: String): String? {
        val code = typed.uppercase().replace('O', '0').replace('I', '1').replace('L', '1').filter { it.isLetterOrDigit() }
        return code.takeIf { it.length == CODE_SIZE && it.all { c -> c in ALPHABET } }
    }

    /**
     * Preuve que [side] connaît le code, liée aux deux certificats vus par la connexion. Un intermédiaire
     * présenterait forcément un autre certificat : la preuve qu'il relaierait ne vaudrait rien.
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

    /** Un message JSON par ligne, dans les deux sens. */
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

        /** Envoie un fichier par morceaux, assez petits pour tenir chacun sur une ligne. */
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

/** Côté téléphone : s'associe au Mac, puis lui pose des questions. Avec [tv], côté Zappette TV, qui n'y prend que ses mises à jour et les réponses de Claude, sans accès aux fichiers. */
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

    /** [fresh] commence une nouvelle conversation. [onAction] reçoit au fil de l'eau ce que Claude Code fait. */
    fun ask(text: String, fresh: Boolean, photo: ByteArray? = null, onAction: (String) -> Unit): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        if (text.length > Relay.MAX_QUESTION) throw TvException("Ta demande est trop longue : ${Relay.MAX_QUESTION} caractères au plus.")
        open(host, pin).use { channel ->
            channel.timeout(SILENCE)
            try {
                // Un autre mot que « ask » : un Mac resté en 1.18 le refuse, au lieu de répondre en ignorant la photo.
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

    /** Demande au Mac un code pour la TV, qui s'associera elle-même. Ce code donne droit aux mises à jour et aux questions, jamais aux fichiers ni aux réglages du Mac. */
    fun inviteTv(): String {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send("inviteTv"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            if (reply.optString("type") != "invited") throw TvException(reply.optString("text").ifEmpty { "Le Mac n'a pas donné de code." })
            return reply.getString("code")
        }
    }

    /** Confie au Mac de quoi régler les lumières, ou les lui fait oublier. */
    fun home(shared: JSONObject) {
        val pin = store.get("mac.pin") ?: throw TvException("Associe d'abord ton Mac dans les réglages.")
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send("home", "home" to shared); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            if (reply.optString("type") != "done") throw TvException(reply.optString("text").ifEmpty { "Le Mac n'a pas pu enregistrer tes lumières." })
        }
    }

    /** Version de l'appli que le Mac tient prête, et de quoi vérifier son fichier. Null si le Mac n'en a pas. */
    class App(val version: String, val size: Long, val sha: String)

    fun app(): App? {
        val pin = store.get("mac.pin") ?: return null
        open(host, pin).use { channel ->
            channel.timeout(15_000)
            val reply = try { channel.send(if (tv) "tvApp" else "app"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            // Un Mac resté en 1.16 ou avant répond par une erreur : il n'a rien à proposer.
            if (reply.optString("type") != "app" || reply.optString("version").isEmpty()) return null
            return App(reply.getString("version"), reply.getLong("size"), reply.getString("sha"))
        }
    }

    /** Versions que le Mac connaît : la sienne, celles qu'il tient prêtes, celle de la TV. Null s'il est trop ancien pour répondre. */
    fun versions(): JSONObject? {
        val pin = store.get("mac.pin") ?: return null
        open(host, pin).use { channel ->
            channel.timeout(20_000)
            val reply = try { channel.send("versions"); channel.receive() } catch (e: IOException) { throw TvException("Le Mac a coupé la connexion. Réessaie.", e) }
            return reply.takeIf { it.optString("type") == "versions" }
        }
    }

    /** Envoie au Mac un paquet choisi sur le téléphone. Le Mac en vérifie la signature avant de le garder. Renvoie sa version. */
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

    /** Fait installer la version prête, sur le Mac (« macUpdate ») ou par lui sur la TV (« tvUpdate »). */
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

    /** Copie l'appli dans [target], qui n'existe à la fin que si le fichier est exactement celui annoncé. */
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
        /** Le Mac donne signe de vie toutes les dix secondes. */
        const val SILENCE = 35_000
    }
}

/** Compare deux versions « 1.9 » et « 1.10 » nombre par nombre. */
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
