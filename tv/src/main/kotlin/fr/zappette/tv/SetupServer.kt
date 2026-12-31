package fr.zappette.tv

import fr.zappette.core.Handover
import fr.zappette.core.Relay
import fr.zappette.core.TvException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Page de réglages ouverte depuis le téléphone, tant que les réglages sont affichés sur la TV. L'adresse contient un code
 * qui change à chaque ouverture : sans lui, on n'obtient rien.
 */
class SetupServer(private val port: Int, private val page: (String) -> String, private val submit: (JSONObject) -> JSONObject, private val receive: (JSONObject) -> String) {
    private var server: ServerSocket? = null
    @Volatile var code = ""
        private set
    @Volatile private var wrong = 0
    val localPort: Int get() = server?.localPort ?: port

    @Synchronized
    fun start(): String {
        if (server != null) return code
        val socket = ServerSocket()
        socket.reuseAddress = true
        try { socket.bind(InetSocketAddress(port)) } catch (e: IOException) { socket.close(); throw TvException("Le port $port est déjà utilisé sur cette TV.", e) }
        code = Relay.newCode()
        wrong = 0
        server = socket
        val pool = ThreadPoolExecutor(3, 3, 20, TimeUnit.SECONDS, LinkedBlockingQueue(16)).apply { allowCoreThreadTimeOut(true) }
        Thread({
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                try { pool.execute { serve(client) } } catch (_: java.util.concurrent.RejectedExecutionException) { client.close() }
            }
            pool.shutdown()
        }, "reglages").apply { isDaemon = true; start() }
        return code
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        server = null
        code = ""
    }

    private class Failure(val status: Int, val text: String) : Exception()

    private fun serve(client: Socket) = client.use { c ->
        try {
            c.soTimeout = 15_000
            val input = BufferedInputStream(c.getInputStream())
            var type = "text/plain; charset=utf-8"
            var status = 200
            val body = try {
                val (method, path, sent) = request(input)
                when {
                    path == Handover.PATH && method == "POST" -> {
                        guard()
                        receive(Handover.open(code, sent) ?: refuse("Ce n'est pas le code affiché sur la TV."))
                    }
                    !allowed(path) -> refuse("Page introuvable. Scanne de nouveau le code affiché sur la TV.")
                    method == "GET" -> { type = "text/html; charset=utf-8"; page(code) }
                    method == "POST" -> {
                        type = "application/json"
                        try { submit(JSONObject(String(sent, Charsets.UTF_8))).put("ok", true) } catch (e: TvException) { JSONObject().put("ok", false).put("text", e.message) }
                            .toString()
                    }
                    else -> throw Failure(405, "")
                }
            } catch (e: Failure) { status = e.status; e.text } catch (e: TvException) { status = 409; e.message.orEmpty() } catch (e: org.json.JSONException) { status = 400; "Demande illisible." }
            val bytes = body.toByteArray(Charsets.UTF_8)
            c.getOutputStream().apply {
                write(("HTTP/1.1 $status ${if (status == 200) "OK" else "Refus"}\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
                    "X-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'\r\nConnection: close\r\n\r\n").toByteArray())
                write(bytes)
                flush()
            }
        } catch (_: IOException) {
            // Le téléphone est parti avant la réponse.
        }
    }

    private fun guard() { if (code.isEmpty() || wrong >= 30) throw Failure(403, "Trop d'essais. Ferme puis rouvre les réglages sur la TV.") }
    private fun refuse(text: String): Nothing { wrong++; throw Failure(404, text) }
    private fun allowed(path: String): Boolean { guard(); return Relay.same(path.substringBefore('?').trim('/').uppercase(), code) }

    private fun request(input: InputStream): Triple<String, String, ByteArray> {
        val first = line(input).split(' ')
        if (first.size != 3) throw Failure(400, "")
        var size = 0
        for (n in 0..100) {
            val h = line(input)
            if (h.isEmpty()) break
            if (n == 100) throw Failure(431, "")
            if (h.substringBefore(':').trim().equals("content-length", true)) size = h.substringAfter(':').trim().toIntOrNull() ?: throw Failure(400, "")
        }
        if (size !in 0..MAX) throw Failure(413, "")
        val body = ByteArray(size)
        var read = 0
        while (read < size) { val n = input.read(body, read, size - read); if (n < 0) throw IOException("Coupé"); read += n }
        return Triple(first[0], first[1], body)
    }

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Coupé")
            if (b == '\n'.code) return String(out.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
            if (out.size() > 8192) throw Failure(431, "")
            out.write(b)
        }
    }

    private companion object { const val MAX = 512 * 1024 }
}
