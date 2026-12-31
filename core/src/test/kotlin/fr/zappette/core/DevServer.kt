package fr.zappette.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Fait tourner l'interface et le vrai cœur sur l'ordinateur, sans Android : http://localhost:8080.
 * Arguments : dossier des assets, fichier de données, port, URL de l'API Claude (facultatif, pour les tests).
 */
fun main(args: Array<String>) {
    val assets = File(args[0])
    val store = FileStore(File(args[1]))
    val controller = AppController(store, "dev", apiUrl = args.getOrElse(3) { "https://api.anthropic.com" }, cinemaUrl = args.getOrElse(4) { "https://api.themoviedb.org/3" }, homeCenters = args.getOrNull(5)?.let { listOf(it) } ?: TuyaCloud.CENTERS)
    val events = JSONArray()
    controller.listener = { name, data -> synchronized(events) { events.put(JSONObject().put("name", name).put("data", data)) } }
    controller.start()

    val server = HttpServer.create(InetSocketAddress("127.0.0.1", args[2].toInt()), 0)
    server.executor = Executors.newCachedThreadPool()
    server.createContext("/call/") { x ->
        val method = x.requestURI.path.removePrefix("/call/")
        val body = JSONObject(x.requestBody.readBytes().toString(Charsets.UTF_8).ifEmpty { "{}" })
        val done = CountDownLatch(1)
        var answer = JSONObject()
        fun reply(ok: Boolean, value: Any) { answer = JSONObject().put("ok", ok).put("value", value); done.countDown() }
        when (method) {
            "mcp" -> try { if (body.getBoolean("on")) controller.startMcp() else controller.stopMcp(); reply(true, JSONObject.NULL) } catch (e: TvException) { reply(false, e.message!!) }
            "platform" -> reply(true, JSONObject.NULL)
            else -> controller.call(method, body, ::reply)
        }
        done.await()
        x.send("application/json", answer.toString().toByteArray())
    }
    server.createContext("/events") { x ->
        val from = x.requestURI.query?.toIntOrNull() ?: 0
        val slice = JSONArray()
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            synchronized(events) { for (i in from until events.length()) slice.put(events.get(i)) }
            if (slice.length() > 0) break
            Thread.sleep(30)
        }
        x.send("application/json", slice.toString().toByteArray())
    }
    server.createContext("/") { x ->
        val file = File(assets, x.requestURI.path.trimStart('/').ifEmpty { "index.html" })
        if (file.isFile && file.canonicalPath.startsWith(assets.canonicalPath)) x.send(TYPES[file.extension] ?: "application/octet-stream", file.readBytes())
        else x.sendResponseHeaders(404, -1)
    }
    server.start()
    println("Zappette : http://localhost:${args[2]}")
}

private val TYPES = mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript; charset=utf-8", "css" to "text/css; charset=utf-8", "woff2" to "font/woff2")

private fun HttpExchange.send(type: String, body: ByteArray) {
    responseHeaders.add("Content-Type", type)
    sendResponseHeaders(200, body.size.toLong())
    responseBody.use { it.write(body) }
}
