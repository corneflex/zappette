package fr.zappette.tv

import com.sun.net.httpserver.HttpServer
import fr.zappette.core.FileStore
import fr.zappette.core.House
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** L'interface de la TV sur l'ordinateur, avec le vrai cœur : http://localhost:8090. Arguments : assets, données, port, adresse des services simulés. */
fun main(args: Array<String>) {
    val assets = File(args[0])
    val mock = args[3]
    val store = FileStore(File(args[1]))
    // Avec un faux service Tuya (tools/fake_tuya.py), les lampes d'exemple sont déjà reliées.
    args.getOrNull(4)?.let { House(store, listOf(it)) {}.connect("accessidfake12345678", "0123456789abcdef0123456789abcdef") }
    val hub = TvHub(
        store, "dev", "Séjour", TvHub.Urls("$mock/forecast", "$mock/cities", "$mock/spotify", "$mock/accounts", setOf("127.0.0.1"), args.getOrNull(5) ?: "http://127.0.0.1:1/3", videos = "$mock/youtube", lyrics = "$mock/lyrics"),
        setupPage = { File(assets, "setup.html").readText() }, centers = args.getOrNull(4)?.let { listOf(it) }, onError = { it.printStackTrace() },
    )
    val events = JSONArray()
    hub.listener = { name, data -> synchronized(events) { events.put(JSONObject().put("name", name).put("data", data)) } }
    // Un faux lecteur : la page de la TV, sur ordinateur, n'ouvre pas le vrai lecteur.
    hub.pageReady(true); hub.screen(true)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", args[2].toInt()), 0)
    server.executor = Executors.newCachedThreadPool()
    fun com.sun.net.httpserver.HttpExchange.send(type: String, body: ByteArray) { responseHeaders.add("Content-Type", type); sendResponseHeaders(200, body.size.toLong()); responseBody.use { it.write(body) } }
    server.createContext("/call/") { x ->
        val body = JSONObject(x.requestBody.readBytes().toString(Charsets.UTF_8))
        val done = CountDownLatch(1)
        var answer = JSONObject()
        hub.call(x.requestURI.path.removePrefix("/call/"), body) { ok, value -> answer = JSONObject().put("ok", ok).put("value", value); done.countDown() }
        done.await()
        x.send("application/json", answer.toString().toByteArray())
    }
    server.createContext("/events") { x ->
        val from = x.requestURI.query?.toIntOrNull() ?: 0
        x.send("application/json", synchronized(events) { JSONArray((from until events.length()).map { events.get(it) }).toString().toByteArray() })
    }
    server.createContext("/") { x ->
        val f = File(assets, x.requestURI.path.trimStart('/').ifEmpty { "index.html" })
        if (f.isFile) x.send(mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript; charset=utf-8", "css" to "text/css")[f.extension] ?: "application/octet-stream", f.readBytes()) else x.sendResponseHeaders(404, -1)
    }
    server.start()
    println("prêt")
}
