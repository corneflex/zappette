package fr.zappette.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Calendar

class EveningTest {
    private var time = 0L
    private fun at(day: Int, hour: Int, minute: Int, month: Int = Calendar.DECEMBER) = Calendar.getInstance(Guide.PARIS).apply { clear(); set(2026, month, day, hour, minute) }.timeInMillis
    private fun plan(at: Int, act: String, vararg days: Int, on: Boolean = true) = JSONObject().put("at", at).put("act", act).put("days", JSONArray(days.toList())).put("room", "Salon").put("on", on)

    @Test fun horaires() {
        val plans = Plans(FileStore(null)) { time }
        time = at(29, 20, 0) // a Tuesday
        assertNull(plans.next()); assertTrue(plans.due().isEmpty())
        plans.save(JSONArray(listOf(plan(21 * 60, "dim", 1, 2, 3, 4, 5, 6, 7), plan(30, "off", 3), plan(20 * 60 + 30, "on", 2, on = false))))
        assertEquals(at(29, 21, 0), plans.next())
        time = at(29, 21, 0); assertEquals(listOf("dim"), plans.due().map { it.act }); assertTrue(plans.due().isEmpty())
        assertEquals(at(30, 0, 30), plans.next()) // Wednesday, half past midnight
        time = at(30, 0, 40); assertEquals(listOf("off"), plans.due().map { it.act }) // ten minutes late passes
        time = at(30, 22, 0); assertTrue(plans.due().isEmpty()) // an hour does not
        // A schedule added just now does not go off for a time already past.
        time = at(30, 21, 5); plans.save(JSONArray(listOf(plan(21 * 60, "dim", 3)))); assertTrue(plans.due().isEmpty()); assertEquals(Calendar.JANUARY, Calendar.getInstance(Guide.PARIS).apply { timeInMillis = plans.next()!! }.get(Calendar.MONTH))
        for (bad in listOf(plan(21 * 60, "dim"), plan(1500, "dim", 1), plan(60, "exploser", 1), plan(60, "dim", 8))) try { plans.save(JSONArray(listOf(bad))); fail("$bad") } catch (_: TvException) {}
    }

    @Test fun `changement d'heure`() {
        val plans = Plans(FileStore(null)) { time }
        time = at(24, 12, 0, Calendar.OCTOBER); plans.save(JSONArray(listOf(plan(7 * 60, "on", 7)))) // change to winter time on this Sunday the 25th
        assertEquals(at(25, 7, 0, Calendar.OCTOBER), plans.next())
    }

    @Test fun `titre annoncé par une radio`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun stream(path: String, title: ByteArray, gap: Int?) = server.createContext(path) { x ->
            if (gap != null) x.responseHeaders.add("icy-metaint", "$gap")
            x.sendResponseHeaders(200, 0)
            try { x.responseBody.use { o -> repeat(3) { o.write(ByteArray(gap ?: 100)); val size = (title.size + 15) / 16; o.write(size); o.write(title.copyOf(size * 16)) } } } catch (_: java.io.IOException) {}
        }
        stream("/a", "StreamTitle='Nina Simone - Feeling Good';StreamUrl='';".toByteArray(), 8000)
        stream("/b", "StreamTitle='Été indien, l'original';".toByteArray(Charsets.ISO_8859_1), 100)
        stream("/c", ByteArray(0), 100); stream("/d", ByteArray(0), null)
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        assertEquals("Nina Simone - Feeling Good", Lookup.titleOf("$base/a"))
        assertEquals("Été indien, l'original", Lookup.titleOf("$base/b"))
        for (path in listOf("c", "d", "rien")) assertEquals("", Lookup.titleOf("$base/$path"))
        assertEquals("", Lookup.titleOf("pas une adresse"))
        server.stop(0)
    }

    @Test fun `annuaire des radios`() {
        var asked = ""
        fun one(name: String, country: String, codec: String = "MP3", url: String = "https://x.fr/flux") = JSONObject().put("name", name).put("countrycode", country).put("country", country).put("codec", codec).put("url_resolved", url).put("tags", "jazz,soul,blues,rare").put("favicon", "http://x.fr/i.png")
        val lookup = Lookup { asked = it; JSONArray(listOf(one("Jazz US", "US"), one(" TSF Jazz ", "FR"), one("tsf jazz", "FR"), one("Opus", "FR", "OGG"), one("Louche", "FR", url = "javascript:1"))).toString() }
        val found = lookup.stations("jazz à", "")
        assertEquals(listOf("TSF Jazz", "Jazz US"), found.map { it.getString("name") })
        assertEquals("jazz, soul, blues", found[0].getString("tags")); assertEquals("", found[0].getString("logo"))
        assertTrue(asked, "name=jazz+%C3%A0" in asked)
        lookup.stations("", "80s"); assertTrue(asked, "tag=80s&countrycode=FR" in asked)
        try { Lookup { throw java.io.IOException() }.stations("x", ""); fail() } catch (_: TvException) {}
        val catalog = Catalog(FileStore(null))
        catalog.saveStations(JSONArray(listOf(JSONObject().put("name", "FIP").put("url", "https://fip").put("favorite", true)))); assertTrue(catalog.stations[0].favorite)
    }

    @Test fun `images d'ailleurs refusées`() {
        val app = AppController(FileStore(null), "test")
        for (url in listOf("http://192.168.1.1/", "file:///etc/passwd", "https://image.tmdb.org.pirate.fr/a.jpg")) {
            try { app.fetchImage(url); fail(url) } catch (_: TvException) {}
            val done = java.util.concurrent.CompletableFuture<Boolean>()
            app.call("imageKeep", JSONObject().put("on", true).put("item", JSONObject().put("photo", url))) { ok, _ -> done.complete(ok) }
            assertFalse(url, done.get())
        }
    }
}
