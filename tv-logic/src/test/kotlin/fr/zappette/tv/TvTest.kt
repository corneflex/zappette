package fr.zappette.tv

import fr.zappette.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class TvTest {
    private val paris = ZoneId.of("Europe/Paris")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(paris).toInstant().toEpochMilli()
    private fun calendar(vararg events: String) = "BEGIN:VCALENDAR\r\n" + events.joinToString("") { "BEGIN:VEVENT\r\n$it\r\nEND:VEVENT\r\n" } + "END:VCALENDAR\r\n"
    private fun starts(from: String, to: String, vararg events: String) = Agenda().parse(calendar(*events), at(from), at(to)).map { it.start }

    @Test fun agendaReadsZonesTextAndWholeDays() {
        val list = Agenda().parse(
            calendar(
                "UID:a\r\nDTSTART:20261230T190000Z\r\nDTEND:20261230T203000Z\r\nSUMMARY:Dîner\\, chez\r\n  Marie\r\nLOCATION:Lyon\r\nDESCRIPTION:Apporter <b>le dessert</b>\\, code 12\\nSonner&nbsp;deux fois<br>\\n\\nMerci &amp\\; à ce soir",
                "UID:b\r\nDTSTART;TZID=America/New_York:20261230T090000\r\nDURATION:PT45M\r\nSUMMARY:Appel",
                "UID:c\r\nDTSTART;VALUE=DATE:20270101\r\nDTEND;VALUE=DATE:20270102\r\nSUMMARY:Jour de l'an",
                "UID:d\r\nDTSTART:20261230T120000Z\r\nSTATUS:CANCELLED\r\nSUMMARY:Annulé",
            ), at("2026-12-30T00:00"), at("2027-01-03T00:00"),
        ).associateBy { it.title }
        assertEquals(setOf("Dîner, chez Marie", "Appel", "Jour de l'an"), list.keys)
        assertEquals(at("2026-12-30T20:00"), list.getValue("Dîner, chez Marie").start)
        assertEquals("Apporter le dessert, code 12\nSonner deux fois\nMerci & à ce soir", list.getValue("Dîner, chez Marie").notes); assertEquals("", list.getValue("Appel").notes)
        assertEquals(at("2026-12-30T15:00"), list.getValue("Appel").start)
        assertEquals(at("2026-12-30T15:45"), list.getValue("Appel").end)
        assertTrue(list.getValue("Jour de l'an").allDay)
        assertEquals(at("2027-01-01T00:00"), list.getValue("Jour de l'an").start)
    }

    @Test fun agendaRepeats() {
        assertEquals(
            listOf("2026-12-31T18:30", "2027-01-07T18:30").map(::at),
            starts("2026-12-30T00:00", "2027-01-09T00:00", "UID:s\r\nDTSTART;TZID=Europe/Paris:20250106T183000\r\nDURATION:PT1H\r\nRRULE:FREQ=WEEKLY;BYDAY=MO,TH\r\nEXDATE;TZID=Europe/Paris:20270104T183000\r\nSUMMARY:Piscine"),
        )
        // A moved appointment replaces its original occurrence.
        assertEquals(
            listOf("2027-01-04T10:00", "2027-01-05T15:00", "2027-01-06T10:00").map(::at),
            starts("2027-01-04T00:00", "2027-01-07T00:00", "UID:r\r\nDTSTART;TZID=Europe/Paris:20270101T100000\r\nRRULE:FREQ=DAILY;COUNT=20\r\nSUMMARY:Point", "UID:r\r\nRECURRENCE-ID;TZID=Europe/Paris:20270105T100000\r\nDTSTART;TZID=Europe/Paris:20270105T150000\r\nSUMMARY:Point"),
        )
        assertEquals(listOf(at("2027-01-29T09:00")), starts("2027-01-01T00:00", "2027-02-01T00:00", "UID:m\r\nDTSTART;TZID=Europe/Paris:20260130T090000\r\nRRULE:FREQ=MONTHLY;BYDAY=-1FR\r\nSUMMARY:Bilan"))
        assertEquals(listOf(at("2027-01-02T00:00")), starts("2027-01-01T00:00", "2027-01-31T00:00", "UID:y\r\nDTSTART;VALUE=DATE:19900102\r\nRRULE:FREQ=YEARLY\r\nSUMMARY:Anniversaire"))
        // Summer time does not shift a weekly appointment.
        assertEquals(listOf("2027-03-24T08:00", "2027-03-31T08:00").map(::at), starts("2027-03-22T00:00", "2027-04-03T00:00", "UID:h\r\nDTSTART;TZID=Europe/Paris:20270106T080000\r\nRRULE:FREQ=WEEKLY\r\nSUMMARY:Marché"))
        assertTrue(starts("2027-01-01T00:00", "2027-02-01T00:00", "UID:u\r\nDTSTART;TZID=Europe/Paris:20261201T080000\r\nRRULE:FREQ=DAILY;UNTIL=20261215T230000Z\r\nSUMMARY:Fini").isEmpty())
    }

    @Test fun albumKeepsPhotosOnly() {
        val page = "<meta property=\"og:title\" content=\"Vacances d&#39;été · 12 juil.\"><script>[[\"AF1QipAbc\",[\"https://lh3.googleusercontent.com/pw/AP1abc\",4032,3024,null,[1]],1720000000000,\"x\"],[\"AF1QipAbc\",[\"https://lh3.googleusercontent.com/pw/AP1abc\",4032,3024,null]],\"https://lh3.googleusercontent.com/a/portrait\"]</script>"
        val album = Album.parse(page)
        assertEquals("Vacances d'été", album.getString("title"))
        assertEquals(1, album.getJSONArray("photos").length())
        assertEquals(4032, album.getJSONArray("photos").getJSONObject(0).getInt("w"))
        assertThrows(TvException::class.java) { Album.parse("<html></html>") }
        for (bad in listOf("http://photos.app.goo.gl/x", "https://photos.app.goo.gl.evil.fr/x", "https://192.168.1.1/x", "file:///etc/passwd")) assertThrows(bad, TvException::class.java) { Album().check(bad) }
        Album().check("https://photos.app.goo.gl/AbCd")
    }

    @Test fun weatherKeepsTheHoursOfEveryDay() {
        val days = (0..7).map { "2027-01-0${it + 1}" }; val hours = days.flatMap { d -> (0..23).map { "%sT%02d:00".format(d, it) } }
        fun list(n: Int) = JSONArray(List(n) { it })
        val h = JSONObject().put("time", JSONArray(hours)); for (k in listOf("temperature_2m", "weather_code", "precipitation_probability", "is_day")) h.put(k, list(hours.size))
        val d = JSONObject().put("time", JSONArray(days)).put("sunrise", JSONArray(days)).put("sunset", JSONArray(days)); for (k in listOf("temperature_2m_max", "temperature_2m_min", "weather_code", "precipitation_probability_max")) d.put(k, list(8))
        val w = Weather.parse(JSONObject().put("current", JSONObject().put("time", "2027-01-01T21:15").put("temperature_2m", 3)).put("hourly", h).put("daily", d))
        val got = w.getJSONArray("hours").let { l -> (0 until l.length()).map { l.getJSONObject(it).getString("time") } }
        assertEquals("2027-01-01T21:00", got.first())
        for (i in 1 until w.getJSONArray("days").length()) assertEquals(24, got.count { it.startsWith(w.getJSONArray("days").getJSONObject(i).getString("date")) })
    }

    @Test fun weatherStartsAtTheCurrentHourAndToleratesGaps() {
        val w = Weather.parse(JSONObject("""{"current":{"time":"2026-12-30T10:45","temperature_2m":-0.4,"weather_code":3},"hourly":{"time":["2026-12-30T09:00","2026-12-30T10:00","2026-12-30T11:00"],"temperature_2m":[1,2,null],"weather_code":[1,2,3]},"daily":{"time":["2026-12-30"],"weather_code":[61],"temperature_2m_max":[5.6],"temperature_2m_min":[-1.2],"sunrise":["2026-12-30T08:44"],"sunset":["2026-12-30T17:01"]}}"""))
        assertEquals("2026-12-30T10:00", w.getJSONArray("hours").getJSONObject(0).getString("time"))
        assertEquals(2, w.getJSONArray("hours").length())
        assertEquals(0, w.getInt("temp"))
        assertEquals(6, w.getJSONArray("days").getJSONObject(0).getInt("max"))
        assertEquals("08:44", w.getJSONArray("days").getJSONObject(0).getString("sunrise"))
    }

    // ---- The phone hands over its channels and lights

    private fun TvHub.ask(method: String, args: JSONObject = JSONObject()): Any = CompletableFuture<Any>().also { f -> call(method, args) { ok, v -> if (ok) f.complete(v) else f.completeExceptionally(TvException("$v")) } }.get(20, TimeUnit.SECONDS)

    @Test fun phoneHandsOverChannelsAndLights() {
        val store = FileStore(null)
        val hub = TvHub(store, "1.0", setupPort = 0, setupPage = { "<p>{{STATE}}</p>" }, centers = emptyList())
        val seen = ArrayList<String>()
        hub.listener = { name, data -> synchronized(seen) { seen += name + " " + data.optString("text") } }
        val code = (hub.ask("setup", JSONObject().put("on", true)) as JSONObject).getString("code")
        val port = hub.port
        val phone = FileStore(null)
        val list = Catalog(phone).channelsJson().let { JSONArray().put(it.getJSONObject(3).put("favorite", true)).put(it.getJSONObject(0)) }
        val light = JSONObject().put("id", "lampe1").put("key", "0123456789abcdef").put("name", "Salon")
        val content = JSONObject().put("channels", list)
        val wrong = (if (code[0] == 'A') "B" else "A") + code.drop(1)
        assertThrows(TvException::class.java) { Handover.send("127.0.0.1", wrong, content, port) }
        assertThrows(TvException::class.java) { Handover.send("127.0.0.1", "123", content, port) }
        assertEquals("Reçu du téléphone : 2 chaînes.", Handover.send("127.0.0.1", code.take(5).lowercase() + " " + code.drop(5), content, port))
        val state = hub.ask("state") as JSONObject
        assertEquals(2, state.getJSONArray("channels").length())
        assertTrue(state.getJSONArray("channels").let { a -> (0..1).any { a.getJSONObject(it).getBoolean("favorite") } })
        assertTrue(synchronized(seen) { seen.any { it.startsWith("state Reçu du téléphone") } })
        // Without the code, neither page nor setting.
        fun get(path: String) = Socket("127.0.0.1", port).use { s -> s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); s.getInputStream().readBytes().toString(Charsets.UTF_8) }
        assertTrue(get("/$wrong").startsWith("HTTP/1.1 404"))
        assertTrue(get("/$code").startsWith("HTTP/1.1 200"))
        assertFalse(get("/$code").contains(light.getString("key")))
        hub.ask("setup", JSONObject().put("on", false))
        assertThrows(TvException::class.java) { Handover.send("127.0.0.1", code, content, port) }
    }

    @Test fun phoneHandsOverFilmsEvenWithoutTheMac() {
        val hub = TvHub(FileStore(null), "1.1", setupPort = 0, urls = TvHub.Urls(films = "http://127.0.0.1:1/3", relay = 1), centers = emptyList())
        assertFalse((hub.ask("state") as JSONObject).getBoolean("films"))
        assertEquals(0, (hub.ask("films", JSONObject()) as JSONObject).getJSONArray("rows").length())
        val code = (hub.ask("setup", JSONObject().put("on", true)) as JSONObject).getString("code")
        val key = "0".repeat(32)
        val content = JSONObject().put("cinema", JSONObject().put("key", key).put("services", JSONArray(listOf("NETFLIX"))).put("marks", JSONArray()))
            .put("mac", JSONObject().put("host", "127.0.0.1").put("code", "ABCDE23456"))
        assertEquals("Reçu du téléphone : tes films et séries. La TV n'a pas réussi à joindre ton Mac pour ses mises à jour.", Handover.send("127.0.0.1", code, content, hub.port))
        val state = hub.ask("state") as JSONObject
        assertTrue(state.getBoolean("films")); assertEquals("", state.getString("mac")); assertFalse(key in state.toString())
        assertThrows(Exception::class.java) { hub.ask("checkUpdate") }
        hub.close()
    }

    // ---- Control from the phone

    private fun until(what: String, test: () -> Boolean) { for (i in 1..100) { if (test()) return; Thread.sleep(30) }; fail(what) }

    @Test fun phoneDrivesTheTvOnlyOnceAllowed() {
        val hub = TvHub(FileStore(null), "1.3", setupPort = 0, pilotPort = 0, urls = TvHub.Urls(films = "http://127.0.0.1:1/3", relay = 1), centers = emptyList())
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<String, JSONObject>>()
        hub.listener = { name, data -> seen += name to data }
        hub.screen(true); until("écoute") { hub.pilotPort > 0 }
        val links = java.util.concurrent.CopyOnWriteArrayList<String>(); val told = ArrayList<String>()
        var say: Boolean? = true
        val phone = FileStore(null)
        // The TV receives the link; the person answers.
        fun client(store: FileStore, name: String) = PilotClient(store, { "127.0.0.1" }, { "fr.zappette.tv" }, { l ->
            links += l
            val q = java.net.URI(l).rawQuery?.split('&')?.associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }.orEmpty()
            hub.introduce(q["cle"].orEmpty(), q["nom"].orEmpty())?.let { asked -> assertEquals(name, asked.getString("name")); say?.let { hub.ask("pilotAnswer", JSONObject().put("check", asked.getString("check")).put("on", it)) } }
        }, name, hub.pilotPort, onAsk = { told += it }, sleep = { Thread.sleep(5) })
        val pilot = client(phone, "Téléphone & co")
        assertTrue(pilot.state().getBoolean("ask")); assertFalse(pilot.known)
        // The page is not loaded yet: the request waits for it.
        assertEquals("La TV cherche « l'été ».", pilot.send(Pilot.order("search").put("query", " l'été ")))
        assertTrue(pilot.known); assertEquals(listOf(pilot.check), told); assertEquals(1, links.size)
        assertTrue(seen.none { it.first == "pilot" })
        hub.pageReady(true)
        assertEquals("l'été", seen.single { it.first == "pilot" }.second.getString("query"))
        // Another device, refused, gets nothing and does not cause the question to be asked again.
        say = false
        val stranger = client(FileStore(null), "Autre")
        assertThrows(TvException::class.java) { stranger.send(Pilot.order("search").put("query", "x")) }
        assertThrows(TvException::class.java) { stranger.send(Pilot.order("search").put("query", "x")) }
        assertEquals(1, seen.count { it.first == "pilot" })
        // What the page tells comes back to the phone.
        hub.ask("here", JSONObject().put("page", "musique").put("music", JSONObject().put("title", "Clair de lune").put("playing", false).put("progress", 5000).put("duration", 60000)))
        pilot.state().let { assertEquals("musique", it.getString("page")); assertEquals(5000, it.getJSONObject("music").getInt("progress")); assertFalse(it.has("player")) }
        pilot.send(Pilot.order("key").put("key", "play")); assertEquals("toggle", seen.last { it.first == "pilot" }.second.getString("key"))
        // Pointless or unknown requests.
        for (bad in listOf(Pilot.order("seek").put("at", 5), Pilot.order("stop"), Pilot.order("evening").put("on", true), Pilot.order("film").put("title", "Dune"), Pilot.order("ask").put("text", "?"), Pilot.order("page").put("page", "../x"),
            Pilot.order("key").put("key", "');alert(1)//"), Pilot.order("video").put("video", JSONObject().put("id", "\"onload=x")), Pilot.order("zut"), Pilot.order("search"), JSONObject()))
            assertThrows(bad.toString(), TvException::class.java) { pilot.send(bad) }
        // The player is open.
        val orders = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        hub.playing(object : TvHub.Player { override fun order(o: JSONObject) { orders += o; if (o.getString("do") == "close") hub.playing(null) } })
        hub.played(JSONObject().put("video", JSONObject().put("id", "abcdefghijk").put("title", "Océan")).put("at", 12.4).put("duration", 600.7).put("playing", false).put("next", "Rivière"))
        pilot.state().getJSONObject("player").let { assertEquals(12, it.getInt("at")); assertEquals("Océan", it.getString("title")); assertEquals("Rivière", it.getString("next")) }
        pilot.playing()!!.let { assertEquals("video", it.getString("kind")); assertEquals(12000, it.getLong("at")); assertTrue(it.getBoolean("skips")); assertFalse(it.getBoolean("playing")) }
        pilot.touch("play"); assertEquals("play", orders.last().getString("key")); pilot.touch("seek:45000"); assertEquals(45, orders.last().getInt("at"))
        pilot.send(Pilot.order("seek").put("at", 90)); assertEquals(90, orders.last().getInt("at"))
        pilot.send(Pilot.order("speed").put("value", 1.5)); pilot.send(Pilot.order("captions").put("on", true)); pilot.send(Pilot.order("key").put("key", "pause"))
        val v = JSONObject().put("id", "lmnopqrstuv").put("title", "Rivière").put("image", "http://mal.fr/x.png")
        assertEquals("« Rivière » est ajoutée à la suite.", pilot.send(Pilot.order("video").put("video", v).put("add", true)))
        assertEquals("add", orders.last().getString("do")); assertFalse("mal.fr" in orders.last().toString())
        pilot.send(Pilot.order("video").put("query", "https://youtu.be/lmnopqrstuv")); assertEquals("load", orders.last().getString("do"))
        pilot.send(Pilot.order("page").put("page", "meteo")); assertEquals("mini", orders.last().getString("do")); assertEquals("meteo", seen.last { it.first == "pilot" }.second.getString("page"))
        hub.played(JSONObject().put("mini", true).put("playing", true)); assertTrue(pilot.state().getJSONObject("player").getBoolean("mini"))
        pilot.send(Pilot.order("wide")); assertEquals("full", orders.last().getString("do"))
        assertEquals("Plus rien ne joue.", pilot.send(Pilot.order("hush"))); assertEquals("close", orders.last().getString("do")); assertThrows(TvException::class.java) { pilot.send(Pilot.order("wide")) }
        assertEquals("« Rivière » démarre sur la TV.", pilot.send(Pilot.order("video").put("video", v))); assertEquals("video", seen.last { it.first == "pilot" }.second.getString("do"))
        // Short route: the page changes without a link, a specific day is shown, and the phone knows what the weather is like.
        links.clear(); assertEquals("C'est affiché sur la TV.", pilot.quick(Pilot.order("page").put("page", "photos"))); assertTrue(links.isEmpty())
        pilot.send(Pilot.order("day").put("page", "meteo").put("day", 99)); assertEquals(13, seen.last { it.first == "pilot" }.second.getInt("day"))
        assertEquals("La réponse est sur la TV.", pilot.send(Pilot.order("said").put("q", "Que voir ?").put("a", "Arte.\n« Dune » (2021)")))
        assertEquals("Arte.\n« Dune » (2021)", seen.last { it.first == "pilot" && it.second.getString("do") == "said" }.second.getString("a"))
        assertThrows(TvException::class.java) { pilot.send(Pilot.order("said").put("q", "Que voir ?").put("a", " ")) }
        // Question pending on the phone: the TV shows it, follows the steps, then receives the answer with the same number.
        fun last(what: String) = seen.last { it.first == "pilot" && it.second.getString("do") == what }.second
        assertEquals("La question est sur la TV.", pilot.quick(Pilot.order("asking").put("turn", 42L).put("q", "Que voir ?"))); assertEquals(42L, last("asking").getLong("turn"))
        pilot.quick(Pilot.order("askStep").put("turn", 42L).put("text", "Recherche : films")); assertEquals("Recherche : films", last("askStep").getString("text"))
        pilot.quick(Pilot.order("said").put("turn", 42L).put("stay", true).put("q", "Que voir ?").put("a", "Arte.")); assertEquals(42L, last("said").getLong("turn")); assertTrue(last("said").getBoolean("stay"))
        pilot.quick(Pilot.order("askFail").put("turn", 43L).put("text", "Coupé.")); assertEquals("Coupé.", last("askFail").getString("text"))
        pilot.send(Pilot.order("small")); assertEquals("small", seen.last { it.first == "pilot" }.second.getString("do"))
        pilot.send(Pilot.order("scene").put("value", "tunnel")); assertEquals("tunnel", seen.last { it.first == "pilot" }.second.getString("value"))
        assertEquals("tunnel", pilot.state().getString("scene"))
        assertThrows(TvException::class.java) { pilot.send(Pilot.order("scene").put("value", "../x")) }
        // Favourites are kept from the phone just as from the TV.
        for (id in listOf("aurore", "feu", "aurore")) pilot.send(Pilot.order("sceneKeep").put("value", id).put("on", true))
        assertEquals("[\"feu\",\"aurore\"]", pilot.state().getJSONArray("kept").toString())
        assertEquals("[\"aurore\"]", (hub.ask("sceneKeep", JSONObject().put("value", "feu").put("on", false)) as JSONObject).getJSONArray("kept").toString())
        for (no in listOf("auto", "disc", "feu,onde")) assertThrows(no, TvException::class.java) { pilot.send(Pilot.order("sceneKeep").put("value", no).put("on", true)) }
        pilot.send(Pilot.order("lyrics").put("on", false)); pilot.send(Pilot.order("lyrics").put("lag", 99999)); pilot.state().getJSONObject("lyrics").let { assertFalse(it.getBoolean("on")); assertEquals(5000, it.getInt("lag")) }
        assertThrows(TvException::class.java) { pilot.send(Pilot.order("glow").put("ids", JSONArray().put("inconnue"))) }; assertEquals("", pilot.state().getJSONObject("glow").getString("id"))
        assertThrows(TvException::class.java) { pilot.send(Pilot.order("day").put("page", "reglages").put("day", 1)) }
        assertNull(client(FileStore(null), "Inconnu").quick(Pilot.order("state")))
        // The phone reads what it needs for its screens, and nothing else.
        fun read(what: String) = JSONObject().put("what", what)
        assertEquals(0, pilot.read(read("agenda")).getJSONObject("data").getJSONArray("events").length())
        assertEquals("later", pilot.read(read("videos")).getJSONObject("data").getJSONArray("lists").getJSONObject(0).getString("id"))
        for (no in listOf("state", "setup", "set", "homeSet", "musicForget", "macForget", "pilotForget", "claude", "", "read", "glow", "glowStop", "cover", "lyrics")) assertThrows(no, TvException::class.java) { pilot.read(read(no)) }
        assertThrows(TvException::class.java) { pilot.read(read("musicPlay").put("uris", JSONArray().put("spotify:track:a"))) }
        assertTrue(client(FileStore(null), "Inconnu").read(read("agenda")).getBoolean("ask"))
        // A whole playlist goes into the queue, a specific photo is shown.
        assertThrows(TvException::class.java) { pilot.send(Pilot.order("video").put("list", "later")) }
        pilot.read(read("videoKeep").put("video", v)); pilot.read(read("videoKeep").put("video", JSONObject().put("id", "abcdefghijk").put("title", "Océan")))
        assertEquals("« À regarder plus tard » démarre sur la TV.", pilot.send(Pilot.order("video").put("list", "later")))
        assertEquals(2, seen.last { it.first == "pilot" }.second.getJSONArray("queue").length())
        pilot.send(Pilot.order("event").put("start", 1798635600000).put("title", "Dentiste")); seen.last { it.first == "pilot" }.second.let { assertEquals("event", it.getString("do")); assertEquals(1798635600000, it.getLong("start")) }
        pilot.send(Pilot.order("photo").put("url", "https://lh3.googleusercontent.com/pw/a")); assertEquals("photo", seen.last { it.first == "pilot" }.second.getString("do"))
        // Removed from the TV's settings, the device becomes a stranger again; with Zappette closed, nothing listens any more.
        assertEquals(1, (hub.ask("state") as JSONObject).getJSONArray("pilots").length()); assertFalse(phone.getSecret("pilot.key")!! in hub.ask("state").toString())
        hub.ask("pilotForget"); assertTrue(pilot.state().getBoolean("ask")); assertFalse(pilot.known)
        val port = hub.pilotPort
        hub.screen(false); until("fermeture") { try { Socket("127.0.0.1", port).close(); false } catch (_: java.io.IOException) { true } }
        assertTrue(pilot.state().getBoolean("silent"))
    }

    @Test fun lyricsAreTimedAndMatched() {
        val l = Lyrics.read("[ti:x]\n[00:12.50] Un\n[01:02.3][00:20]Deux\n[00:30.00]\nsans temps")
        assertEquals(listOf(12500L, 20000L, 30000L, 62300L), (0 until l.length()).map { l.getJSONObject(it).getLong("at") }); assertEquals("Deux", l.getJSONObject(3).getString("text"))
        assertEquals("Titre", Lyrics.clean("Titre - Remastered 2011")); assertEquals("Titre", Lyrics.clean("Titre (feat. Quelqu'un)")); assertEquals("Titre - Live", Lyrics.clean("Titre - Live")); assertEquals("(Avant)", Lyrics.clean("(Avant)"))
        val asked = ArrayList<String>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun song(artist: String, seconds: Double, words: String?) = JSONObject().put("artistName", artist).put("duration", seconds).put("instrumental", false).put("syncedLyrics", words ?: JSONObject.NULL)
        val two = "[00:01.00]a\n[00:02.00]b"
        server.createContext("/") { x ->
            val q = x.requestURI.toString(); asked += q
            val body = when {
                "/get" in q && "Exact" in q -> song("Moi", 200.0, two).toString()
                "/get" in q && "Muet" in q -> song("Moi", 200.0, null).put("instrumental", true).toString()
                "/search" in q -> JSONArray().put(song("Un autre", 200.0, two)).put(song("Moi", 230.0, two)).put(song("Moi", 201.0, if ("Cherche" in q) two else null)).toString()
                else -> ""
            }.toByteArray()
            x.sendResponseHeaders(if (body.isEmpty()) 404 else 200, if (body.isEmpty()) -1 else body.size.toLong()); if (body.isNotEmpty()) x.responseBody.write(body); x.close()
        }
        server.start()
        try {
            val lyrics = Lyrics("http://127.0.0.1:${server.address.port}")
            assertEquals("yes", lyrics.find("Exact", "Moi, Toi", "", 200).getString("state")); assertTrue("artist_name=Moi&" in asked.last())
            val n = asked.size; lyrics.find("Exact", "Moi, Toi", "", 200); assertEquals(n, asked.size) // kept in memory
            assertEquals("yes", lyrics.find("Cherche", "Moi", "", 200).getString("state"))
            assertEquals("no", lyrics.find("Rien", "Moi", "", 200).getString("state")) // another version, another artist: nothing rather than shifted lyrics
            assertEquals("instrumental", lyrics.find("Muet", "Moi", "", 200).getString("state"))
        } finally { server.stop(0) }
        assertThrows(TvException::class.java) { Lyrics("http://127.0.0.1:1").find("Exact", "Moi", "", 200) }
    }

    @Test fun largeAnswersReachThePhone() {
        val server = PilotServer(0, FileStore(null)) { JSONObject().put("ok", true).put("data", "é".repeat(400_000)) }
        val phone = FileStore(null); val key = Pilot.bytes(32); phone.putSecret("pilot.key", Pilot.encode(key)); server.allow(key, "Moi"); server.listen(true)
        val far = { app: String -> PilotClient(phone, { "127.0.0.1" }, { app }, {}, "Moi", server.localPort) }
        assertEquals(400_000, far("fr.zappette.tv").read(JSONObject().put("what", "album")).getString("data").length)
        assertTrue(far("net.oqee").read(JSONObject().put("what", "album")).getBoolean("closed"))
        server.listen(false)
        assertTrue(far("fr.zappette.tv").read(JSONObject().put("what", "album")).getBoolean("closed"))
    }

    @Test fun drivingMessagesCannotBeReplayedOrForged() {
        val done = java.util.concurrent.atomic.AtomicInteger()
        val server = PilotServer(0, FileStore(null)) { done.incrementAndGet(); JSONObject().put("ok", true) }
        val key = Pilot.bytes(32); server.allow(key, "Moi"); server.listen(true)
        // Same key, but tied to another connection's number: refused.
        fun raw(bound: (ByteArray) -> ByteArray, with: ByteArray): Int = Socket("127.0.0.1", server.localPort).use { s ->
            val input = java.io.DataInputStream(s.getInputStream()); val challenge = ByteArray(16).also(input::readFully)
            val body = Pilot.seal(with, bound(challenge), Pilot.order("state"))
            java.io.DataOutputStream(s.getOutputStream()).apply { write(Pilot.id(key)); writeInt(body.size); write(body); flush() }
            input.read()
        }
        assertEquals(Pilot.OK, raw({ it }, key)); assertEquals(1, done.get())
        assertEquals(Pilot.UNKNOWN, raw({ ByteArray(16) }, key)); assertEquals(Pilot.UNKNOWN, raw({ it }, Pilot.bytes(32))); assertEquals(1, done.get())
        // An oversized or silent message does not block the others.
        Socket("127.0.0.1", server.localPort).use { s -> java.io.DataOutputStream(s.getOutputStream()).apply { write(ByteArray(8)); writeInt(Int.MAX_VALUE) }; assertEquals(16, s.getInputStream().readNBytes(16).size); assertEquals(-1, s.getInputStream().read()) }
        val quiet = List(3) { Socket("127.0.0.1", server.localPort) }
        assertEquals(Pilot.OK, raw({ it }, key)); quiet.forEach(Socket::close)
        server.listen(false)
    }

    // ---- YouTube

    @Test fun videosAreReadResumedAndKept() {
        val vid = "abcdefghijk"; val other = "lmnopqrstuv"; val channel = "UC" + "a".repeat(22)
        var time = 1_000_000L
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val v = Videos(FileStore(null), pool, "http://127.0.0.1:1") { time }
        val html = """<script>var ytInitialData = {"a":[{"videoRenderer":{"videoId":"$vid","title":{"runs":[{"text":"Le "},{"text":"titre"}]},"ownerText":{"runs":[{"text":"Chaîne","navigationEndpoint":{"browseEndpoint":{"browseId":"$channel"}}}]},"lengthText":{"simpleText":"12:34"}}},
            {"lockupViewModel":{"contentId":"$other","contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentImage":{"t":{"overlays":[{"text":"1:02:03"}]}},"metadata":{"lockupMetadataViewModel":{"title":{"content":"Autre"},"metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Voisin"}}]},{"metadataParts":[{"text":{"content":"3 k vues"}}]}]}}}}}},
            {"lockupViewModel":{"contentId":"PLplaylist1","contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST"}},{"videoRenderer":{"videoId":"$vid","title":{"simpleText":"Doublon"}}}]};</script>"""
        val (a, b) = v.read(html).also { assertEquals(2, it.size) }
        assertEquals("Le titre|Chaîne|$channel|12:34", listOf("title", "channel", "channelId", "length").joinToString("|") { a.getString(it) })
        assertEquals("Autre|Voisin|1:02:03|3 k vues", listOf("title", "channel", "length", "info").joinToString("|") { b.getString(it) })
        assertThrows(TvException::class.java) { v.read("<html>consentement</html>") }
        fun resume() = v.mine().getJSONArray("resume").items().map { it.getString("id") + it.getInt("at") }
        v.watched(a, 300.0, 754.0); time++; v.watched(b, 5.0, 3723.0)
        assertEquals(listOf(vid + "300"), resume())
        v.watched(a, 740.0, 754.0); assertTrue(resume().isEmpty()) // finished
        v.watched(a, 100.0, 754.0); v.forget(vid); assertTrue(resume().isEmpty())
        assertEquals("Ajoutée à « À regarder plus tard ».", v.keep(a, "")); assertTrue(v.about(vid, channel).getBoolean("kept"))
        assertEquals("Retirée de « À regarder plus tard ».", v.keep(a, ""))
        val list = v.create("Soirée"); v.keep(a, list); v.keep(b, list)
        assertEquals(listOf(other, vid), v.content(list).getJSONArray("items").items().map { it.getString("id") })
        v.remove(list); assertThrows(TvException::class.java) { v.keep(a, list) }
        assertTrue(v.follow(channel, "Chaîne")); assertFalse(v.follow(channel, "Chaîne")); assertThrows(TvException::class.java) { v.follow("n'importe quoi", "") }
        assertThrows(TvException::class.java) { v.keep(JSONObject().put("id", "\"><script>"), "") }
        assertThrows(TvException::class.java) { v.add("https://exemple.fr") }
        pool.shutdown()
    }

    // ---- Reminders

    private val minute = 60_000L
    private fun event(title: String, start: Long, allDay: Boolean = false) = JSONObject().put("title", title).put("start", start).put("end", start + minute).put("allDay", allDay)

    @Test fun remindersComeOnceAndOnTime() {
        var time = at("2026-12-30T20:00")
        val r = Reminders(FileStore(null)) { time }
        val none = JSONArray()
        assertNull(r.next(none, 60, false))
        assertTrue(r.toggle("Arte", "Le Phare", at("2026-12-30T21:05")))
        assertThrows(TvException::class.java) { r.toggle("Arte", "Trop tard", at("2026-12-30T19:00")) }
        assertEquals(at("2026-12-30T21:00"), r.next(none, 60, false))
        assertTrue(r.due(none, 60).isEmpty())
        time = at("2026-12-30T21:00")
        val note = r.due(none, 60).single()
        assertEquals("Dans 5 minutes sur Arte, à 21:05", note.line(time).replace("21h05", "21:05"))
        // Screen off: not shown yet, so retried a minute later.
        assertEquals(time + minute, r.next(none, 60, false))
        r.shown(listOf(note))
        assertTrue(r.due(none, 60).isEmpty()); assertNull(r.next(none, 60, false))
        // Remove a reminder before its time.
        val later = at("2026-12-30T23:00")
        assertTrue(r.toggle("TF1", "Film", later)); assertEquals(2, r.shows().length()); assertFalse(r.toggle("TF1", "Film", later)); assertEquals(1, r.shows().length())
        // An outdated reminder is no longer given when the TV wakes up.
        r.toggle("TF1", "Film", later); time = later + 6 * minute
        assertTrue(r.due(none, 60).isEmpty())
    }

    @Test fun calendarRemindersFollowTheSetting() {
        var time = at("2026-12-31T13:00")
        val r = Reminders(FileStore(null)) { time }
        val events = JSONArray().put(event("Jour de l'an", at("2026-12-31T00:00"), true)).put(event("Dentiste", at("2026-12-31T15:00"))).put(event("Passé", at("2026-12-31T09:00")))
        assertTrue(r.due(events, 60).isEmpty())
        assertEquals(time + 30 * minute, r.next(events, 60, true)) // the calendar is read again meanwhile
        time = at("2026-12-31T14:00")
        assertEquals(listOf("Dentiste"), r.due(events, 60).map { it.title })
        assertTrue(r.due(events, 60).single().line(time).startsWith("Dans une heure, à 15"))
        assertTrue(r.due(events, 0).isEmpty()); assertNull(r.next(events, 0, true))
        time = at("2026-12-31T14:25")
        assertTrue(r.due(events, 60).single().line(time).startsWith("Dans 35 minutes"))
        r.shown(r.due(events, 60)); assertTrue(r.due(events, 60).isEmpty())
    }

    // ---- Followed series and film evening

    @Test fun seriesTellWhenAnEpisodeComesOut() {
        var time = at("2026-12-30T12:00")
        val s = Series(FileStore(null)) { time }
        val r = Reminders(FileStore(null), { s.notes() }) { time }
        val none = JSONArray()
        assertTrue(s.toggle(JSONObject().put("id", 7).put("title", "Le Phare").put("poster", "p")))
        assertEquals("Zappette cherche les prochains épisodes.", s.json().getJSONObject(0).getString("note"))
        var calls = 0
        fun episode(date: String, n: Int) = JSONObject().put("date", date).put("season", 2).put("number", n).put("name", "")
        val answer = { JSONObject().put("last", episode("2026-12-24", 3)).put("next", episode("2026-12-31", 4)).put("service", "Netflix").put("ended", false) }
        val tv = at("2026-12-30T21:10")
        fun refresh() = s.refresh(episodes = { calls++; answer() }, airings = { t -> assertEquals(setOf("lephare"), t); mapOf("lephare" to listOf(Series.Airing("Arte", tv))) })
        refresh(); refresh(); assertEquals(1, calls)
        val shown = s.json().getJSONObject(0)
        assertEquals("Prochain épisode demain : saison 2, épisode 4.", shown.getString("note")); assertEquals("Épisode demain", shown.getString("soon"))
        // The episode from before following is not announced; the TV broadcast is, five minutes before.
        assertTrue(r.due(none, 0).isEmpty()); assertEquals(tv - 5 * 60_000, r.next(none, 0, false))
        time = tv - 5 * 60_000
        r.due(none, 0).let { assertEquals("Dans 5 minutes sur Arte, à 21h10", it.single().line(time)); r.shown(it) }
        time = at("2026-12-31T18:01")
        r.due(none, 0).let { assertEquals("Le Phare", it.single().title); assertEquals("Nouvel épisode, sur Netflix : saison 2, épisode 4", it.single().line(time)); r.shown(it) }
        assertTrue(r.due(none, 0).isEmpty())
        // A failure keeps what was known, and will be retried.
        s.refresh(episodes = { throw TvException("coupé") }, airings = { throw TvException("coupé") })
        assertEquals("Prochain épisode aujourd'hui : saison 2, épisode 4.", s.json().getJSONObject(0).getString("note"))
        refresh(); assertEquals(2, calls)
        assertFalse(s.toggle(JSONObject().put("id", 7).put("title", "Le Phare"))); assertFalse(s.any)
    }

    @Test fun eveningFollowsPlayback() {
        var time = 1_000_000L
        val said = ArrayList<String>()
        var lit = false
        val e = Evening(object : Evening.Lights {
            override val ready = true
            override val on get() = lit
            override fun cinema(on: Boolean, room: String) { lit = on; said += if (on) "baisse $room" else "rallume" }
            override fun pause(paused: Boolean) { said += if (paused) "pause" else "lecture" }
        }) { time }
        assertFalse(e.see(false))
        e.start("Salon")
        e.see(true) // the app opens, still paused: nothing comes back on
        e.see(null); time += 10 * 60_000; assertTrue(e.see(null)) // still choosing
        e.see(false); e.see(true); e.see(false)
        assertEquals(listOf("baisse Salon", "lecture", "pause", "lecture"), said)
        e.see(null); time += 30_000; assertTrue(e.see(null)); e.see(false) // between two episodes
        e.see(null); time += 61_000; assertFalse(e.see(null)); assertEquals("rallume", said.last())
        said.clear(); e.start(""); e.back(); assertTrue(e.on); e.see(false); time += 61_000; e.back(); assertFalse(e.on)
    }

    @Test fun claudeNeedsTheMac() {
        val hub = TvHub(FileStore(null), "1.2", setupPort = 0, urls = TvHub.Urls(films = "http://127.0.0.1:1/3", relay = 1), centers = emptyList())
        assertThrows(Exception::class.java) { hub.ask("claude", JSONObject().put("text", "Bonjour")) }
        assertEquals(0, (hub.ask("look", JSONObject().put("query", "Dune")) as JSONArray).length())
        assertEquals(0, (hub.ask("series") as JSONArray).length())
        assertTrue(hub.ask("evening", JSONObject().put("on", false)) == false)
    }

    @Test fun sealedMessagesResistTampering() {
        val sealed = Handover.seal("ABCDE23456", JSONObject().put("a", 1))
        assertEquals(1, Handover.open("ABCDE23456", sealed)!!.getInt("a"))
        assertNull(Handover.open("ABCDE23457", sealed))
        assertNull(Handover.open("ABCDE23456", sealed.clone().also { it[40] = (it[40] + 1).toByte() }))
        assertNull(Handover.open("ABCDE23456", ByteArray(3)))
    }



    @Test fun leClipDuMorceauEtPasUnAutre() {
        val videos = Videos(FileStore(null), java.util.concurrent.Executors.newSingleThreadExecutor())
        fun v(id: String, title: String, channel: String, length: String) = JSONObject().put("id", id).put("title", title).put("channel", channel).put("length", length)
        val found = listOf(v("live", "Élodie Vent - La Marée (Live à Lyon)", "Élodie Vent", "4:02"), v("cover", "La Marée - Élodie Vent (cover piano)", "Léo", "3:31"), v("audio", "Élodie Vent - La Marée (Audio)", "Élodie Vent", "3:30"),
            v("clip", "Élodie Vent - La marée (Clip officiel)", "ElodieVentVEVO", "3:36"), v("autre", "Élodie Vent - Le Phare (Clip officiel)", "Élodie Vent", "3:30"), v("heure", "Élodie Vent La Marée 1 hour loop", "Zen", "1:00:00"), v("direct", "Élodie Vent La Marée clip", "Radio", ""))
        var asked = ""
        val best = videos.bestClips("La Marée - Remastered 2011", "Élodie Vent, Autre Voix", 210) { asked = it; found }.map { it.getString("id") }
        assertEquals("clip", best.first()); assertEquals(listOf("clip", "audio"), best); assertEquals("Élodie Vent La Marée clip officiel", asked)
        assertTrue(videos.bestClips("La Marée", "Quelqu'un", 210) { found }.isEmpty())
        assertTrue(videos.bestClips("", "", 0) { throw AssertionError() }.isEmpty())
    }

    /** An animation added in one place and forgotten in another would be refused, or have no picture. */
    @Test fun lesAnimationsSontLesMemesPartout() {
        fun ids(path: String, rule: String) = Regex(rule, RegexOption.MULTILINE).findAll(java.io.File(path).readText()).map { it.groupValues[1] }.toSet()
        val tv = ids("tv/src/main/assets/scenes.js", "^  (\\w+): \\{ name:") + ids("tv/src/main/assets/visu.js", "\\['(\\w+)', '[^']+', '(?:Rétro|Ciel|Nature|Formes|Calme)'\\]")
        assertEquals(DRAWN, tv)
        assertEquals(DRAWN, ids("app/src/main/assets/rooms.js", "\\['(\\w+)', '[^']+', '(?:Rétro|Ciel|Nature|Formes|Calme)'\\]"))
        for (id in DRAWN) for (app in listOf("app", "tv")) assertTrue("$app $id", java.io.File("$app/src/main/assets/fonds/$id.jpg").length() > 1000)
    }
}
