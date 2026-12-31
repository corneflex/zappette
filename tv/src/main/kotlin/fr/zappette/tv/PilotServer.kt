package fr.zappette.tv

import fr.zappette.core.items
import fr.zappette.core.Pilot
import fr.zappette.core.Pilot.block
import fr.zappette.core.Store
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Reçoit les demandes des appareils autorisés, seulement tant que Zappette est à l'écran. */
class PilotServer(private val port: Int, private val store: Store, private val obey: (JSONObject) -> JSONObject) {
    private var server: ServerSocket? = null
    private val refused = ConcurrentHashMap.newKeySet<String>()
    val localPort: Int get() = synchronized(this) { server?.localPort } ?: port

    private fun saved(): List<JSONObject> = try { store.getSecret(KEYS)?.let { JSONArray(it).items() } } catch (_: JSONException) { null }.orEmpty()
    private fun save(list: List<JSONObject>) = store.putSecret(KEYS, if (list.isEmpty()) null else JSONArray(list).toString())
    val names: List<String> get() = saved().map { it.getString("name") }

    fun knows(key: ByteArray) = Pilot.encode(key).let { k -> saved().any { it.getString("key") == k } }

    @Synchronized fun allow(key: ByteArray, name: String) {
        val text = Pilot.encode(key)
        refused.remove(text)
        save((saved().filter { it.getString("key") != text } + JSONObject().put("key", text).put("name", name)).takeLast(8))
    }
    fun refuse(key: ByteArray) { refused += Pilot.encode(key) }
    @Synchronized fun forget() { save(emptyList()); refused.clear() }

    @Synchronized fun listen(on: Boolean) {
        if (!on) { try { server?.close() } catch (_: IOException) {}; server = null; return }
        if (server != null) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        try { socket.bind(InetSocketAddress(port)) } catch (_: IOException) { socket.close(); return }
        server = socket
        val pool = ThreadPoolExecutor(0, 6, 10, TimeUnit.SECONDS, SynchronousQueue())
        Thread({
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                try { pool.execute { try { serve(client) } catch (_: IOException) {} } } catch (_: RejectedExecutionException) { client.close() }
            }
            pool.shutdown()
        }, "pilotage").apply { isDaemon = true; start() }
    }

    private fun serve(client: Socket) = client.use { c ->
        c.soTimeout = 5000
        c.tcpNoDelay = true
        val challenge = Pilot.bytes(Pilot.CHALLENGE)
        val out = DataOutputStream(c.getOutputStream().buffered())
        out.write(challenge); out.flush()
        val input = DataInputStream(c.getInputStream().buffered())
        val id = ByteArray(8).also(input::readFully)
        val sealed = input.block()
        fun same(text: String) = Pilot.decode(text)?.takeIf { Pilot.id(it).contentEquals(id) }
        val key = saved().firstNotNullOfOrNull { same(it.getString("key")) }
        // Une clé connue mais un message illisible : quelqu'un d'autre a recopié l'identifiant.
        val order = key?.let { Pilot.open(it, challenge, sealed) }
        if (key == null || order == null) { out.write(if (refused.any { same(it) != null }) Pilot.REFUSED else Pilot.UNKNOWN); out.flush(); return@use }
        val answer = obey(order)
        out.write(Pilot.OK); out.block(Pilot.seal(key, challenge + 'r'.code.toByte(), answer)); out.flush()
    }

    private companion object { const val KEYS = "tv.pilots" }
}
