package fr.zappette.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Petit serveur HTTP du réseau local, qui n'expose que POST /mcp et exige le jeton. */
class HttpServer(private val port: Int, private val token: () -> String, private val mcp: Mcp) {
    private var server: ServerSocket? = null
    private val pool = ThreadPoolExecutor(6, 6, 30, TimeUnit.SECONDS, LinkedBlockingQueue(32)).apply { allowCoreThreadTimeOut(true) }
    val running: Boolean get() = server != null

    /** Port réellement ouvert (utile quand on demande le port 0 dans les tests). */
    val localPort: Int get() = server?.localPort ?: port

    @Synchronized
    /** [loopbackOnly] : joignable seulement depuis cette machine, derrière un tunnel chiffré par exemple. */
    fun start(loopbackOnly: Boolean = false) {
        if (server != null) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        try {
            socket.bind(if (loopbackOnly) InetSocketAddress(InetAddress.getByName("127.0.0.1"), port) else InetSocketAddress(port))
        } catch (e: IOException) {
            socket.close()
            throw TvException("Le port $port est déjà utilisé sur cet appareil.", e)
        }
        server = socket
        Thread({ accept(socket) }, "mcp-http").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        server = null
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: IOException) { return }
            try {
                pool.execute { serve(client) }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                client.close()
            }
        }
    }

    private class Failure(val status: Int) : Exception()

    private fun serve(client: Socket) {
        client.use { c ->
            try {
                c.soTimeout = 15_000
                val input = BufferedInputStream(c.getInputStream())
                val reply = try {
                    route(input)
                } catch (e: Failure) {
                    Mcp.Reply(e.status, null)
                }
                val body = reply.body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                val head = StringBuilder("HTTP/1.1 ${reply.status} ${REASONS[reply.status] ?: "Status"}\r\n")
                if (body.isNotEmpty()) head.append("Content-Type: application/json; charset=utf-8\r\n")
                if (reply.status == 401) head.append("WWW-Authenticate: Bearer\r\n")
                if (reply.status == 405) head.append("Allow: POST\r\n")
                head.append("Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                c.getOutputStream().apply {
                    write(head.toString().toByteArray(Charsets.US_ASCII))
                    write(body)
                    flush()
                }
            } catch (_: IOException) {
                // Client parti avant la réponse : rien à faire.
            }
        }
    }

    private fun route(input: InputStream): Mcp.Reply {
        val request = readLine(input).split(' ')
        if (request.size != 3) throw Failure(400)
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            if (headers.size > 100) throw Failure(431)
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        // On lit le corps avant de répondre, même pour refuser : sinon le client peut ne voir qu'une coupure.
        val body = readBody(input, headers)
        // Une page web ne doit pas pouvoir atteindre ce serveur à travers le navigateur (attaque par DNS rebinding).
        headers["origin"]?.let { origin ->
            val host = try { URI(origin).host } catch (_: Exception) { null }
            if (host !in setOf("localhost", "127.0.0.1")) throw Failure(403)
        }
        if (request[1].substringBefore('?') != "/mcp") throw Failure(404)
        val expected = "Bearer ${token()}".toByteArray()
        if (!MessageDigest.isEqual(expected, headers["authorization"].orEmpty().toByteArray())) throw Failure(401)
        if (request[0] != "POST") throw Failure(405)
        return mcp.handle(String(body, Charsets.UTF_8)) { headers[it.lowercase()] }
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        if (headers["transfer-encoding"]?.lowercase() == "chunked") {
            val out = ByteArrayOutputStream()
            while (true) {
                val size = readLine(input).substringBefore(';').trim().toIntOrNull(16) ?: throw Failure(400)
                if (size < 0 || out.size() + size > MAX_BODY) throw Failure(413)
                if (size == 0) break
                out.write(readExactly(input, size))
                readLine(input)
            }
            while (readLine(input).isNotEmpty()) Unit
            return out.toByteArray()
        }
        val size = headers["content-length"]?.let { it.toIntOrNull() ?: throw Failure(400) } ?: 0
        if (size < 0) throw Failure(400)
        if (size > MAX_BODY) throw Failure(413)
        return readExactly(input, size)
    }

    private fun readLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Connexion fermée")
            if (b == '\n'.code) break
            if (out.size() > 8192) throw Failure(431)
            if (b != '\r'.code) out.write(b)
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    private companion object {
        const val MAX_BODY = 256 * 1024
        val REASONS = mapOf(
            200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            405 to "Method Not Allowed", 413 to "Content Too Large", 431 to "Request Header Fields Too Large",
        )
    }
}
