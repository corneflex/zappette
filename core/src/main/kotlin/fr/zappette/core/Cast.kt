package fr.zappette.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

/**
 * Lecture d'un flux audio par le Chromecast intégré à la TV (port 8009). La radio démarre ainsi
 * sans installer d'application sur la TV, et continue quand le téléphone se déconnecte.
 */
class Cast(private val identity: Identity, private val port: Int = 8009) {

    fun play(host: String, station: Station) = session(host) {
        val app = launchReceiver()
        send(app.transport, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
        val media = JSONObject()
            .put("contentId", station.url)
            .put("contentType", station.mimeType)
            .put("streamType", "LIVE")
            .put("metadata", JSONObject().put("metadataType", 0).put("title", station.name).put("subtitle", "Zappette"))
        val load = JSONObject().put("type", "LOAD").put("sessionId", app.session).put("autoplay", true).put("media", media)
        val reply = request(app.transport, NS_MEDIA, load)
        val player = reply.optJSONArray("status")?.optJSONObject(0)
        if (reply.optString("type") != "MEDIA_STATUS" || player?.optString("idleReason") == "ERROR") {
            throw TvException("La TV n'a pas réussi à lire ${station.name}. L'adresse du flux a peut-être changé.")
        }
    }

    /** Montre une image en grand sur la TV. Le téléphone n'envoie que son adresse. */
    fun show(host: String, url: String, title: String) = session(host) {
        val app = launchReceiver()
        send(app.transport, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
        val media = JSONObject().put("contentId", url).put("contentType", if (url.endsWith(".png", true)) "image/png" else "image/jpeg").put("streamType", "NONE")
            .put("metadata", JSONObject().put("metadataType", 4).put("title", title))
        val reply = request(app.transport, NS_MEDIA, JSONObject().put("type", "LOAD").put("sessionId", app.session).put("autoplay", true).put("media", media))
        if (reply.optString("type") != "MEDIA_STATUS") throw TvException("La TV n'a pas réussi à afficher cette image.")
    }

    /** Arrête la radio lancée par l'application. Renvoie false si rien n'était en cours. */
    fun stop(host: String): Boolean = session(host) {
        val app = receiverApp(request(RECEIVER, NS_RECEIVER, JSONObject().put("type", "GET_STATUS"))) ?: return@session false
        request(RECEIVER, NS_RECEIVER, JSONObject().put("type", "STOP").put("sessionId", app.session))
        true
    }

    private fun <T> session(host: String, block: Session.() -> T): T {
        val socket = try {
            identity.connect(host, port)
        } catch (e: IOException) {
            throw TvException("Le Chromecast de la TV ne répond pas. Active « Chromecast built-in » dans les réglages de la TV.", e)
        }
        return Session(socket).use {
            try {
                it.send(RECEIVER, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
                it.block()
            } catch (e: IOException) {
                throw TvException("Le Chromecast de la TV a coupé la connexion. Réessaie.", e)
            }
        }
    }

    private class App(val transport: String, val session: String)

    private class Session(private val socket: SSLSocket) : Closeable {
        private val input = DataInputStream(socket.inputStream.buffered())
        private var requestId = 0

        fun launchReceiver(): App {
            receiverApp(request(RECEIVER, NS_RECEIVER, JSONObject().put("type", "GET_STATUS")))?.let { return it }
            val launch = JSONObject().put("type", "LAUNCH").put("appId", DEFAULT_RECEIVER)
            val reply = request(RECEIVER, NS_RECEIVER, launch, acceptBroadcast = true) { it.optString("type") == "LAUNCH_ERROR" || receiverApp(it) != null }
            return receiverApp(reply) ?: throw TvException("La TV a refusé de lancer le lecteur audio.")
        }

        fun send(destination: String, namespace: String, payload: JSONObject) {
            val message = proto {
                int(1, 0)
                string(2, "zappette")
                string(3, destination)
                string(4, namespace)
                int(5, 0)
                string(6, payload.toString())
            }
            val frame = ByteArrayOutputStream(message.size + 4)
            for (shift in intArrayOf(24, 16, 8, 0)) frame.write(message.size ushr shift)
            frame.write(message)
            socket.outputStream.write(frame.toByteArray())
            socket.outputStream.flush()
        }

        /** Envoie une requête et attend la réponse qui porte son numéro et satisfait [done]. */
        fun request(
            destination: String,
            namespace: String,
            payload: JSONObject,
            acceptBroadcast: Boolean = false,
            done: (JSONObject) -> Boolean = { true },
        ): JSONObject {
            val id = ++requestId
            send(destination, namespace, payload.put("requestId", id))
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                val message = try { read() } catch (_: SocketTimeoutException) { break }
                val json = try { JSONObject(message.string(6)) } catch (_: Exception) { continue }
                when {
                    message.string(4) == NS_HEARTBEAT ->
                        if (json.optString("type") == "PING") send(message.string(2), NS_HEARTBEAT, JSONObject().put("type", "PONG"))
                    message.string(4) != namespace -> Unit
                    // Le lancement du lecteur est parfois annoncé par une diffusion sans numéro de requête.
                    (json.optInt("requestId") == id || acceptBroadcast && json.optInt("requestId") == 0) && done(json) -> return json
                }
            }
            throw TvException("Le Chromecast de la TV met trop de temps à répondre.")
        }

        private fun read(): ProtoMessage {
            val size = input.readInt()
            if (size < 0 || size > 1 shl 20) throw IOException("Trame Cast invalide")
            return ProtoMessage.parse(readExactly(input, size))
        }

        override fun close() = socket.closeNow()
    }

    private companion object {
        const val DEFAULT_RECEIVER = "CC1AD845"
        const val RECEIVER = "receiver-0"
        const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

        fun receiverApp(status: JSONObject): App? {
            val apps = status.optJSONObject("status")?.optJSONArray("applications") ?: return null
            for (i in 0 until apps.length()) {
                val app = apps.getJSONObject(i)
                if (app.optString("appId") == DEFAULT_RECEIVER) return App(app.getString("transportId"), app.getString("sessionId"))
            }
            return null
        }
    }
}
