package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** La clé enregistrée n'est plus celle de l'appareil : il a été réinitialisé ou ajouté de nouveau dans Smart Life. */
class WrongKey : IOException("Clé refusée")

/**
 * Protocole local des appareils Tuya (Smart Life), versions 3.1 à 3.5. Il n'est pas publié par Tuya : cette version suit
 * la bibliothèque libre TinyTuya. L'appareil n'accepte qu'une connexion à la fois, donc on la ferme après chaque ordre.
 */
class TuyaLink(ip: String, private val id: String, key: String, private val version: String, port: Int = PORT, connectMs: Int = 1500) : Closeable {
    private class Frame(val command: Int, val code: Int, val payload: ByteArray)

    private val realKey = key.toByteArray(Charsets.ISO_8859_1)
    private var sessionKey = realKey
    private var sequence = 1
    private val number = (version.toDoubleOrNull() ?: 3.3).let { Math.round(it * 10).toInt() }
    private val socket = Socket()
    private val input: DataInputStream
    /** Certains appareils à identifiant de 22 caractères veulent la liste des points à lire. */
    private var listed = false

    init {
        if (realKey.size != 16) throw WrongKey()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(ip, port), connectMs)
            socket.soTimeout = 2500
            input = DataInputStream(socket.getInputStream().buffered())
            if (number >= 34) negotiate()
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** Lit tous les points de l'appareil. */
    fun query(): JSONObject {
        for (attempt in 1..2) {
            if (number >= 34) send(QUERY_NEW, "{}")
            else {
                val body = JSONObject().put("gwId", id).put("devId", id).put("uid", id).put("t", stamp().toString())
                if (listed) send(CONTROL_NEW, body.put("dps", JSONObject().also { o -> LISTED.forEach { o.put(it, JSONObject.NULL) } }).toString())
                else send(QUERY, body.toString())
            }
            collect(null)?.let { return it }
            if (!listed) throw IOException("Réponse vide")
        }
        throw IOException("Réponse vide")
    }

    /** Écarte les messages arrivés depuis le dernier échange. */
    fun drain() { while (input.available() > 0) read() }

    /** Change des points. Rend ceux que l'appareil a confirmés, parfois aucun. */
    fun set(points: JSONObject): JSONObject {
        val command: Int
        if (number >= 34) {
            command = CONTROL_NEW
            send(command, JSONObject().put("protocol", 5).put("t", stamp()).put("data", JSONObject().put("dps", points)).toString())
        } else {
            command = CONTROL
            send(command, JSONObject().put("devId", id).put("uid", id).put("t", stamp().toString()).put("dps", points).toString())
        }
        return collect(command) ?: JSONObject()
    }

    /** Lit les réponses jusqu'à des points, ou jusqu'à l'accusé de réception de [acked]. Null si l'appareil demande une liste. */
    private fun collect(acked: Int?): JSONObject? {
        val end = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < end) {
            val frame = read()
            if (frame.command == HEARTBEAT) continue
            val text = decode(frame.payload)
            if ("data unvalid" in text) {
                if (acked != null || listed) throw IOException("Ordre refusé")
                listed = true
                return null
            }
            val json = try { JSONObject(text) } catch (_: JSONException) { null }
            // En 3.1 la lecture se fait en clair : seul l'identifiant dit si c'est le bon appareil.
            if (acked == null && json != null && json.optString("devId", id) != id) throw IOException("Autre appareil")
            val points = json?.optJSONObject("dps") ?: json?.optJSONObject("data")?.optJSONObject("dps")
            if (points != null && points.length() > 0) return points
            if (frame.command == acked) { if (frame.code == 0) return JSONObject() else throw IOException("Ordre refusé (${frame.code})") }
        }
        throw SocketTimeoutException("Pas de réponse")
    }

    /** À partir de 3.4, une clé de session se tire de deux nombres au hasard, ce qui prouve aussi que la clé est la bonne. */
    private fun negotiate() {
        val mine = ByteArray(16).also { SecureRandom().nextBytes(it) }
        write(SESSION_START, mine)
        // Avec une mauvaise clé, l'appareil raccroche dès ce premier message.
        val reply = try { generateSequence { read() }.first { it.command == SESSION_REPLY } } catch (_: EOFException) { throw WrongKey() }
        val payload = if (number == 34) unlock(reply.payload) else reply.payload.let { it.copyOfRange(maxOf(0, it.size - 48), it.size) }
        if (payload.size < 48 || !MessageDigest.isEqual(hmac(realKey, mine), payload.copyOfRange(16, 48))) throw WrongKey()
        val theirs = payload.copyOf(16)
        write(SESSION_END, hmac(realKey, theirs))
        val mixed = ByteArray(16) { (mine[it].toInt() xor theirs[it].toInt()).toByte() }
        sessionKey = if (number == 34) ecb(true, realKey, mixed, padded = false) else gcm(true, realKey, mine.copyOf(12), mixed).copyOf(16)
    }

    private fun send(command: Int, text: String) {
        val body = text.toByteArray()
        val header = if (command in BARE) ByteArray(0) else version.toByteArray() + ByteArray(12)
        write(command, when {
            number >= 34 -> header + body
            number >= 32 -> header + ecb(true, realKey, body)
            command == CONTROL -> {
                val data = encode64(ecb(true, realKey, body)).toByteArray()
                val sum = md5("data=".toByteArray() + data + "||lpv=3.1||".toByteArray() + realKey).toHex()
                "3.1".toByteArray() + sum.substring(8, 24).toByteArray() + data
            }
            else -> body
        })
    }

    private fun write(command: Int, payload: ByteArray) {
        val frame = when {
            number >= 35 -> sealed(sessionKey, sequence++, command, payload)
            number == 34 -> plain(sequence++, command, ecb(true, sessionKey, payload)) { hmac(sessionKey, it) }
            else -> plain(sequence++, command, payload, ::crc)
        }
        socket.getOutputStream().apply { write(frame); flush() }
    }

    private fun read(): Frame {
        var prefix = input.readInt()
        // Un reste de message précédent peut traîner : on avance jusqu'au prochain début.
        var skipped = 0
        while (prefix != PLAIN && prefix != SEALED) { if (skipped++ > MAX_FRAME) throw IOException("Réponse illisible"); prefix = (prefix shl 8) or input.readUnsignedByte() }
        val sealed = prefix == SEALED
        val header = ByteArray(if (sealed) 18 else 16)
        ByteBuffer.wrap(header).putInt(prefix)
        input.readFully(header, 4, header.size - 4)
        val fields = ByteBuffer.wrap(header, if (sealed) 10 else 8, 8)
        val command = fields.int
        val length = fields.int
        if (length !in 8..MAX_FRAME) throw IOException("Réponse illisible")
        val body = ByteArray(if (sealed) length + 4 else length).also { input.readFully(it) }
        val payload = try { open(header, body, sessionKey, if (number >= 34) 32 else 4) } catch (e: GeneralSecurityException) { throw WrongKey() }
        // Le code de retour est absent de certains messages ; il ne dépasse jamais un octet.
        val code = if (payload.size >= 4) ByteBuffer.wrap(payload).int else -1
        return if (code in 0..255) Frame(command, code, payload.copyOfRange(4, payload.size)) else Frame(command, 0, payload)
    }

    private fun decode(payload: ByteArray): String {
        if (payload.isEmpty()) return ""
        var data = if (number == 34) unlock(payload) else payload
        if (number == 31) {
            if (!data.startsWith("3.1")) return String(data)
            return String(unlock(decode64(String(data, 19, data.size - 19))))
        }
        if (data.startsWith(version)) data = data.copyOfRange(minOf(15, data.size), data.size)
        return String(if (number < 34) unlock(data) else data, Charsets.UTF_8)
    }

    private fun unlock(data: ByteArray) = try { ecb(false, sessionKey, data) } catch (e: GeneralSecurityException) { throw WrongKey() }

    override fun close() = try { socket.close() } catch (_: IOException) {}

    class Host(val ip: String, val version: String)

    companion object {
        const val PORT = 6668
        private const val PLAIN = 0x55AA
        private const val SEALED = 0x6699
        private const val MAX_FRAME = 8192
        private const val SESSION_START = 3
        private const val SESSION_REPLY = 4
        private const val SESSION_END = 5
        private const val CONTROL = 7
        private const val HEARTBEAT = 9
        private const val QUERY = 10
        private const val CONTROL_NEW = 13
        private const val QUERY_NEW = 16
        private const val ASK_ALL = 0x25
        /** Commandes envoyées sans l'en-tête de version. */
        private val BARE = setOf(QUERY, QUERY_NEW, HEARTBEAT, SESSION_START, SESSION_REPLY, SESSION_END)
        private val LISTED = listOf("1", "2", "3", "4", "5", "20", "21", "22", "23", "24")
        /** Clé publique des annonces, la même pour tous les appareils. */
        private val HELLO = md5("yGAdlopoPVldABfn".toByteArray())

        private fun stamp() = System.currentTimeMillis() / 1000
        private fun ByteArray.startsWith(text: String) = size >= text.length && String(this, 0, text.length, Charsets.ISO_8859_1) == text
        private fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
        private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        private fun crc(data: ByteArray): ByteArray = ByteBuffer.allocate(4).putInt(CRC32().apply { update(data) }.value.toInt()).array()
        private fun ecb(lock: Boolean, key: ByteArray, data: ByteArray, padded: Boolean = true): ByteArray =
            Cipher.getInstance(if (padded) "AES/ECB/PKCS5Padding" else "AES/ECB/NoPadding").run { init(if (lock) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES")); doFinal(data) }
        private fun gcm(lock: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray, header: ByteArray = ByteArray(0)): ByteArray =
            Cipher.getInstance("AES/GCM/NoPadding").run { init(if (lock) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(header); doFinal(data) }

        private fun plain(sequence: Int, command: Int, payload: ByteArray, check: (ByteArray) -> ByteArray): ByteArray {
            val size = if (check(ByteArray(0)).size == 32) 36 else 8
            val head = ByteBuffer.allocate(16 + payload.size).putInt(PLAIN).putInt(sequence).putInt(command).putInt(payload.size + size).put(payload).array()
            return head + check(head) + byteArrayOf(0, 0, 0xAA.toByte(), 0x55)
        }

        private fun sealed(key: ByteArray, sequence: Int, command: Int, payload: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val head = ByteBuffer.allocate(18).putInt(SEALED).putShort(0).putInt(sequence).putInt(command).putInt(payload.size + 28).array()
            return head + iv + gcm(true, key, iv, payload, head.copyOfRange(4, 18)) + byteArrayOf(0, 0, 0x99.toByte(), 0x66)
        }

        /** Contrôle un message et rend son contenu, code de retour compris. */
        private fun open(header: ByteArray, body: ByteArray, key: ByteArray, check: Int): ByteArray {
            if (header.size == 18) {
                if (body.size < 32) throw IOException("Réponse illisible")
                return gcm(false, key, body.copyOf(12), body.copyOfRange(12, body.size - 4), header.copyOfRange(4, 18))
            }
            val end = body.size - check - 4
            if (end < 0) throw IOException("Réponse illisible")
            val signed = header + body.copyOf(end)
            val good = MessageDigest.isEqual(if (check == 32) hmac(key, signed) else crc(signed), body.copyOfRange(end, end + check))
            if (!good) throw if (check == 32) WrongKey() else IOException("Réponse abîmée")
            return body.copyOf(end)
        }

        /** Annonce d'un appareil sur le Wi-Fi : son identifiant, son adresse et sa version. */
        internal fun announcement(data: ByteArray): Pair<String, Host>? = try {
            val prefix = if (data.size > 28) ByteBuffer.wrap(data).int else 0
            var body = when (prefix) {
                SEALED -> open(data.copyOf(18), data.copyOfRange(18, data.size), HELLO, 0)
                PLAIN -> data.copyOfRange(20, data.size - 8)
                else -> data
            }
            if (prefix == SEALED && body.isNotEmpty() && body[0] != '{'.code.toByte()) body = body.copyOfRange(4, body.size)
            if (body.isEmpty() || body[0] != '{'.code.toByte()) body = ecb(false, HELLO, body)
            val json = JSONObject(String(body).trimEnd('\u0000'))
            json.optString("gwId").ifEmpty { null }?.let { it to Host(json.getString("ip"), json.optString("version", "3.3")) }
        } catch (_: GeneralSecurityException) { null } catch (_: JSONException) { null } catch (_: IOException) { null } catch (_: IndexOutOfBoundsException) { null }

        /** Écoute les annonces pendant [ms], ou jusqu'à avoir entendu tous les appareils [wanted]. */
        fun discover(wanted: Set<String>, ms: Long): Map<String, Host> {
            val found = ConcurrentHashMap<String, Host>()
            val end = System.currentTimeMillis() + ms
            fun waiting() = System.currentTimeMillis() < end && !found.keys.containsAll(wanted)
            val threads = listOf(6666, 6667, 7000).map { port ->
                Thread {
                    try {
                        DatagramSocket(null).use { socket ->
                            socket.reuseAddress = true
                            socket.broadcast = true
                            socket.bind(InetSocketAddress(port))
                            socket.soTimeout = 250
                            val packet = DatagramPacket(ByteArray(4096), 4096)
                            var asked = 0L
                            while (waiting()) {
                                // Les appareils en 3.5 ne s'annoncent que si on le leur demande.
                                if (port == 7000 && System.currentTimeMillis() - asked > 1500) { asked = System.currentTimeMillis(); askAll(socket) }
                                packet.length = 4096
                                try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                                announcement(packet.data.copyOf(packet.length))?.let { found[it.first] = it.second }
                            }
                        }
                    } catch (_: IOException) {
                        // Port pris, ou Wi-Fi coupé : les autres écoutes et le balayage prennent le relais.
                    }
                }.apply { isDaemon = true; start() }
            }
            threads.forEach { it.join(ms + 1000) }
            return found
        }

        private fun askAll(socket: DatagramSocket) {
            for (network in NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }) for (address in network.interfaceAddresses) {
                val target = address.broadcast ?: continue
                val body = JSONObject().put("from", "app").put("ip", address.address.hostAddress).toString().toByteArray()
                val message = sealed(HELLO, 0, ASK_ALL, body)
                try { socket.send(DatagramPacket(message, message.size, target, 7000)) } catch (_: IOException) {}
            }
        }

        /** Adresses du même réseau qui acceptent une connexion Tuya, pour les réseaux qui étouffent les annonces. */
        fun neighbours(): List<String> {
            val own = AppController.localAddress() ?: return emptyList()
            val base = own.substringBeforeLast('.')
            val open = java.util.Collections.synchronizedList(ArrayList<String>())
            val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
            for (i in 1..254) "$base.$i".takeIf { it != own }?.let { ip ->
                pool.execute { try { Socket().use { it.connect(InetSocketAddress(ip, PORT), 500) }; open += ip } catch (_: IOException) {} }
            }
            pool.shutdown()
            pool.awaitTermination(6, java.util.concurrent.TimeUnit.SECONDS)
            return open.toList()
        }

        /** Version que parle l'appareil [id] à cette adresse, ou null si ce n'est pas lui. */
        fun recognise(ip: String, id: String, key: String, port: Int): Host? {
            for (version in listOf("3.3", "3.4", "3.5", "3.1")) try {
                return TuyaLink(ip, id, key, version, port, 700).use { it.socket.soTimeout = 900; it.query(); Host(ip, version) }
            } catch (_: IOException) {}
            return null
        }
    }
}

/** Le service de Tuya sur internet : il donne la liste des appareils et leurs clés, et peut leur porter un ordre. */
class TuyaCloud(private val id: String, private val secret: String, private val base: String, private val now: () -> Long = System::currentTimeMillis) {
    class Refused(val code: Int, message: String) : TvException(message)

    private var token = ""
    private var until = 0L

    fun devices(): List<JSONObject> {
        val all = ArrayList<JSONObject>()
        var from = ""
        for (page in 1..20) {
            val query = if (from.isEmpty()) listOf("size" to "50") else listOf("last_row_key" to from, "size" to "50")
            val result = call("GET", "/v1.0/iot-01/associated-users/devices", query) as? JSONObject ?: break
            result.optJSONArray("devices")?.map { all += it }
            from = result.optString("last_row_key")
            if (!result.optBoolean("has_more") || from.isEmpty()) break
        }
        return all
    }

    /** Numéro local de chaque fonction : « bright_value_v2 » est par exemple le point 22. */
    fun points(device: String): Map<String, Int> {
        val list = (call("GET", "/v2.0/cloud/thing/$device/shadow/properties") as? JSONObject)?.optJSONArray("properties") ?: return emptyMap()
        return list.map { it }.filter { it.optInt("dp_id") > 0 }.associate { it.getString("code") to it.getInt("dp_id") }
    }

    /** Bornes de chaque réglage chiffré. */
    fun ranges(device: String): Map<String, IntRange> {
        val list = (call("GET", "/v1.0/iot-03/devices/$device/specification") as? JSONObject)?.optJSONArray("functions") ?: return emptyMap()
        return list.map { it }.mapNotNull { f ->
            val values = try { JSONObject(f.optString("values")) } catch (_: JSONException) { return@mapNotNull null }
            if (values.has("min") && values.has("max")) f.getString("code") to values.getInt("min")..values.getInt("max") else null
        }.toMap()
    }

    /** Noms donnés dans Smart Life aux boutons d'un interrupteur. */
    fun gangs(device: String): Map<String, String> =
        (call("GET", "/v1.0/devices/$device/multiple-names") as? JSONArray)?.map { it }?.filter { it.optString("identifier").isNotEmpty() && it.optString("name").isNotBlank() }?.associate { it.getString("identifier") to it.getString("name").trim() }.orEmpty()

    fun status(devices: List<String>): Map<String, JSONArray> {
        val list = call("GET", "/v1.0/iot-03/devices/status", listOf("device_ids" to devices.take(20).joinToString(","))) as? JSONArray ?: return emptyMap()
        return list.map { it }.associate { it.getString("id") to (it.optJSONArray("status") ?: JSONArray()) }
    }

    fun command(device: String, commands: JSONArray) { call("POST", "/v1.0/iot-03/devices/$device/commands", body = JSONObject().put("commands", commands)) }

    @Synchronized
    private fun call(method: String, path: String, query: List<Pair<String, String>> = emptyList(), body: JSONObject? = null): Any? {
        if (now() > until) login()
        return try {
            send(method, path, query, body, token)
        } catch (e: Refused) {
            if (e.code != 1010 && e.code != 1011) throw e
            login()
            send(method, path, query, body, token)
        }
    }

    private fun login() {
        val result = send("GET", "/v1.0/token", listOf("grant_type" to "1"), null, "") as? JSONObject ?: throw TvException("Tuya n'a pas répondu comme prévu. Réessaie.")
        token = result.getString("access_token")
        until = now() + (result.optLong("expire_time", 3600) - 60) * 1000
    }

    private fun send(method: String, path: String, query: List<Pair<String, String>>, body: JSONObject?, token: String): Any? {
        val sent = body?.toString().orEmpty().toByteArray()
        val sorted = query.sortedBy { it.first }
        fun line(value: (String) -> String) = path + if (sorted.isEmpty()) "" else sorted.joinToString("&", "?") { "${it.first}=${value(it.second)}" }
        val time = now().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(sent).toHex()
        val sign = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
            doFinal("$id$token$time$method\n$digest\n\n${line { it }}".toByteArray()).toHex().uppercase()
        }
        val text = try {
            val http = URL(base + line { URLEncoder.encode(it, "UTF-8") }).openConnection() as HttpURLConnection
            http.connectTimeout = 8000
            http.readTimeout = 12_000
            http.requestMethod = method
            mapOf("client_id" to id, "sign" to sign, "t" to time, "sign_method" to "HMAC-SHA256").forEach { (k, v) -> http.setRequestProperty(k, v) }
            if (token.isNotEmpty()) http.setRequestProperty("access_token", token)
            if (body != null) {
                http.setRequestProperty("Content-Type", "application/json")
                http.doOutput = true
                http.outputStream.use { it.write(sent) }
            }
            (if (http.responseCode < 400) http.inputStream else http.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        } catch (e: IOException) {
            throw TvException("Tuya est injoignable. Vérifie la connexion internet.", e)
        }
        val reply = try { JSONObject(text) } catch (e: JSONException) { throw TvException("Tuya a répondu autre chose que prévu. Réessaie dans un instant.", e) }
        if (!reply.optBoolean("success")) throw Refused(reply.optInt("code"), explain(reply.optInt("code"), reply.optString("msg")))
        return reply.opt("result")
    }

    private fun explain(code: Int, message: String) = when {
        code == 1004 || code == 2 || "secret" in message -> "Tuya refuse ces codes. Recopie l'Access ID et l'Access Secret du projet, sans espace."
        code == 1005 || code == 2009 || "clientId" in message -> "Tuya ne connaît pas cet Access ID. Recopie-le depuis la page du projet."
        code == 1013 -> "L'heure de cet appareil n'est pas juste : Tuya refuse la demande."
        code == 28841002 || "expired" in message -> "L'accès gratuit de Tuya a expiré. Prolonge « IoT Core » sur platform.tuya.com, puis réessaie."
        code == 28841107 || "data center" in message -> "Ton projet Tuya n'est pas ouvert dans ce centre de données. Choisis « Central Europe Data Center » dans le projet."
        code == 28841101 || code == 28841105 || code == 1106 -> "Tuya refuse l'accès. Dans le projet, vérifie que « IoT Core » est autorisé et que ton compte Smart Life est relié."
        else -> "Tuya refuse la demande : $message (code $code)."
    }

    companion object {
        /** Un compte français est d'ordinaire en Europe centrale ; les autres centres sont essayés ensuite. */
        val CENTERS = listOf("https://openapi.tuyaeu.com", "https://openapi-weaz.tuyaeu.com", "https://openapi.tuyaus.com", "https://openapi-ueaz.tuyaus.com")
    }
}
