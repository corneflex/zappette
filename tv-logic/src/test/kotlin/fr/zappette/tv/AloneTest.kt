package fr.zappette.tv

import com.sun.net.httpserver.HttpServer
import fr.zappette.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Le téléphone sans la TV : il lit seul, garde ses comptes, et retrouve la TV plus tard. */
class AloneTest {
    private val pool = Executors.newCachedThreadPool()
    private var time = 1_000_000L
    private fun contents(phone: Boolean, base: String = "http://127.0.0.1:1", store: Store = FileStore(null)) =
        Contents(store, pool, "realme", Contents.Urls("$base/meteo", "$base/villes", "$base/v1", base, setOf("127.0.0.1"), base), { time }, phone) { 0 }
    private fun ask(what: String) = JSONObject().put("what", what)
    private fun video(id: String) = JSONObject().put("id", id).put("title", "Titre $id").put("channel", "Chaîne").put("length", "10:00").put("image", "https://i.ytimg.com/vi/$id/m.jpg")
    private val a = "aaaaaaaaaaa"; private val b = "bbbbbbbbbbb"

    @Test fun missingAccountsAreNamedNotFailed() {
        val c = contents(true)
        assertEquals("agenda", c.here(ask("agenda")).getString("need"))
        assertEquals("photos", c.here(ask("album")).getString("need"))
        assertEquals("musique", c.here(ask("music")).getString("need"))
        assertEquals("musique", c.here(ask("musicPlay")).getString("need"))
        assertTrue(c.here(ask("videos")).getJSONObject("data").getJSONArray("lists").length() > 0)
        assertTrue("demande réservée à la TV", c.here(ask("glowLamps")).getBoolean("closed"))
        assertTrue(c.here(ask("accounts")).getBoolean("closed"))
        assertNull(c.playing())
    }

    @Test fun videosMeetInBothDirections() {
        val tv = contents(false); val phone = contents(true)
        tv.videos.watched(video(a), 100.0, 600.0); time += 1000
        phone.videos.watched(video(a), 200.0, 600.0); phone.videos.watched(video(a), 260.0, 600.0); time += 1000
        phone.videos.watched(video(b), 50.0, 600.0); phone.videos.keep(video(b), "later")
        assertEquals("seule la dernière position compte", 3, phone.videos.todo().length())
        val sent = phone.videos.todo()
        val back = tv.meet(sent)
        phone.videos.keep(video(a), "later") // pendant l'échange
        phone.met(back, sent)
        fun resume(c: Contents) = c.videos.mine().getJSONArray("resume").items().map { it.getString("id") + it.getInt("at") }
        assertEquals(listOf(b + 50, a + 260), resume(tv)); assertEquals(resume(tv), resume(phone))
        assertEquals(1, phone.videos.todo().length())
        fun later(c: Contents) = c.videos.content("later").getJSONArray("items").length()
        assertEquals(1, later(tv)); assertEquals(2, later(phone))
        // Renvoyé deux fois, un changement ne s'annule pas.
        tv.meet(sent); assertEquals(1, later(tv))
        // La TV a avancé depuis : une vieille position ne revient pas.
        time += 1000; tv.videos.watched(video(a), 400.0, 600.0); tv.meet(sent); assertEquals(a + 400, resume(tv)[0])
        val last = phone.videos.todo(); phone.met(tv.meet(last), last); assertEquals(0, phone.videos.todo().length()); assertEquals(2, later(tv)); assertEquals(a + 400, resume(phone)[0])
        assertFalse("aucun compte dans l'échange", tv.meet(JSONArray()).keySet().any { it in setOf("calendars", "album", "spotifyClient") })
    }

    @Test fun cityFollowsTheTvUntilChosenHere() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/villes") { x -> val n = if ("Brest" in x.requestURI.query) "Brest" else "Lyon"; val r = """{"results":[{"name":"$n","latitude":48.4,"longitude":-4.5}]}""".toByteArray(); x.sendResponseHeaders(200, r.size.toLong()); x.responseBody.use { it.write(r) } }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val tv = contents(false, base); val phone = contents(true, base)
            tv.setCity("Lyon"); phone.met(tv.meet(JSONArray()), JSONArray()); assertEquals("Lyon", phone.city)
            phone.setCity("Brest"); phone.met(tv.meet(JSONArray()), JSONArray()); assertEquals("Brest", phone.city); assertEquals("Lyon", tv.city)
        } finally { server.stop(0) }
    }

    @Test fun spotifySignsInHereThenPlaysOnThisPhone() {
        val on = java.util.concurrent.atomic.AtomicBoolean(false); val played = ArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); server.executor = pool
        server.createContext("/") { x ->
            val path = x.requestURI.path; val body = x.requestBody.readBytes().toString(Charsets.UTF_8)
            val r = when {
                path == "/api/token" -> """{"access_token":"t","refresh_token":"r","expires_in":3600}"""
                path == "/v1/me/player/devices" -> if (on.get()) """{"devices":[{"id":"device1","name":"Mon mobile","type":"Smartphone","is_active":false}]}""" else """{"devices":[]}"""
                path == "/v1/me/player/play" -> { synchronized(played) { played += x.requestURI.query + body }; "" }
                else -> "{}"
            }.toByteArray()
            x.sendResponseHeaders(200, if (r.isEmpty()) -1 else r.size.toLong()); x.responseBody.use { if (r.isNotEmpty()) it.write(r) }
        }
        server.start()
        try {
            val c = contents(true, "http://127.0.0.1:${server.address.port}")
            c.spotify.client = "0123456789abcdef0123456789abcdef"
            val port = java.net.ServerSocket(0).use { it.localPort }
            val said = CompletableFuture<String>()
            val state = Regex("state=([^&]+)").find(c.connect(port) { said.complete(it) })!!.groupValues[1].let { URLDecoder.decode(it, "UTF-8") }
            fun get(path: String) = Socket("127.0.0.1", port).use { s -> s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); s.getInputStream().readBytes().toString(Charsets.UTF_8) }
            assertTrue(get("/favicon.ico").startsWith("HTTP/1.1 404")); assertFalse(c.spotify.linked)
            assertTrue(get("/zappette?code=x&state=faux").contains("essai précédent")); assertFalse(c.spotify.linked)
            assertTrue(get("/zappette?code=x&state=$state").contains("Spotify est relié")); assertTrue(c.spotify.linked)
            assertTrue(said.get(2, TimeUnit.SECONDS).contains("essai précédent"))
            Thread.sleep(100); assertThrows("la porte se referme", java.io.IOException::class.java) { Socket("127.0.0.1", port).close() }
            // Aucun appareil : on demande d'ouvrir Spotify, puis la musique part sur ce téléphone.
            val r = c.here(ask("musicPlay").put("context", "spotify:playlist:abc"))
            assertTrue(r.getJSONObject("data").getBoolean("opening")); on.set(true)
            for (i in 1..60) { if (synchronized(played) { played.isNotEmpty() }) break; Thread.sleep(50) }
            assertEquals(1, played.size); assertTrue(played[0], "device1" in played[0] && "spotify:playlist:abc" in played[0])
            c.forget("musique"); assertFalse(c.spotify.linked)
        } finally { server.stop(0) }
    }

    @Test fun accountsAreCopiedOnlyForAnAllowedPhone() {
        val tvStore = FileStore(null)
        tvStore.putSecret("tv.calendars", "https://exemple.fr/secret.ics"); tvStore.putSecret("tv.album", "https://photos.app.goo.gl/AbCd"); tvStore.put("spotify.client", "0123456789abcdef0123456789abcdef"); tvStore.putSecret("spotify.refresh", "cle-de-la-tv")
        val hub = TvHub(tvStore, "1.12", setupPort = 0, pilotPort = 0, centers = emptyList())
        val notes = ArrayList<String>(); hub.listener = { n, d -> synchronized(notes) { notes += n + " " + d.optString("text") } }
        val answer = CompletableFuture<Any>(); hub.call("accounts", JSONObject()) { ok, v -> if (ok) answer.complete(v) else answer.completeExceptionally(TvException("$v")) }
        val got = answer.get(5, TimeUnit.SECONDS) as JSONObject
        assertFalse("la clé de Spotify reste sur la TV", got.toString().contains("cle-de-la-tv"))
        assertTrue(synchronized(notes) { notes.any { "copié" in it } })
        val c = contents(true, store = FileStore(null)).let { Contents(FileStore(null), pool, "realme", phone = true) { 0 } }
        assertEquals(listOf("l'agenda", "l'album"), c.adopt(got))
        val linked = c.linked(); assertEquals(1, linked.getInt("agenda")); assertTrue(linked.getBoolean("photos")); assertTrue(linked.getBoolean("client")); assertFalse(linked.getBoolean("musique"))
        assertFalse("les adresses ne vont pas à l'interface", linked.toString().contains("exemple.fr"))
        c.forget("agenda"); assertEquals(0, c.linked().getInt("agenda"))
        assertThrows(TvException::class.java) { c.adopt(JSONObject().put("album", "https://ailleurs.fr/x")) }
    }

    @Test fun phoneAnswersAtOnceWithoutAnyTv() {
        val app = AppController(FileStore(null), "test", contentUrls = Contents.Urls(videos = "http://127.0.0.1:1"))
        fun call(m: String, o: JSONObject = JSONObject()): Any = CompletableFuture<Any>().also { f -> app.call(m, o) { ok, v -> if (ok) f.complete(v) else f.completeExceptionally(TvException("$v")) } }.get(3, TimeUnit.SECONDS)
        assertTrue((call("pilotRead", ask("videos")) as JSONObject).getBoolean("here"))
        assertEquals("agenda", (call("pilotRead", ask("agenda")) as JSONObject).getString("need"))
        assertFalse((call("pilotState") as JSONObject).getBoolean("open"))
        assertFalse((call("accounts") as JSONObject).getBoolean("musique"))
    }

    private val hour = 3_600_000L
    /** Un agenda et une météo servis ici ; [lines] change entre deux lectures. */
    private fun withAgenda(test: (Contents, (String) -> Unit) -> Unit) {
        var lines = ""
        val stamp = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); server.executor = pool
        server.createContext("/") { x ->
            val r = ("BEGIN:VCALENDAR\r\n" + lines.split(";").filter { it.isNotEmpty() }.joinToString("") { val (title, at) = it.split("@"); "BEGIN:VEVENT\r\nUID:$title\r\nSUMMARY:$title\r\nLOCATION:Quai 3\r\nDTSTART:${stamp.format(at.toLong())}\r\nDTEND:${stamp.format(at.toLong() + hour)}\r\nEND:VEVENT\r\n" } + "END:VCALENDAR\r\n").toByteArray()
            x.sendResponseHeaders(200, r.size.toLong()); x.responseBody.use { it.write(r) }
        }
        server.start()
        try {
            val c = contents(true, "http://127.0.0.1:${server.address.port}")
            c.setCalendars("http://127.0.0.1:${server.address.port}/a.ics")
            test(c) { lines = it }
        } finally { server.stop(0) }
    }

    @Test fun appointmentsAreAnnouncedOnce() {
        time = 10 * hour
        val none = contents(true); assertNull(none.nextReminder()); assertTrue(none.dueReminders().isEmpty())
        withAgenda { c, set ->
            set("Dentiste@${12 * hour};Train@${13 * hour}")
            assertTrue("d'abord lire l'agenda", c.nextReminder()!! <= time + 2000)
            assertTrue(c.dueReminders().isEmpty()); assertEquals(12 * hour - 10 * 60_000, c.nextReminder())
            time = 12 * hour - 10 * 60_000
            assertEquals(listOf("Dentiste"), c.dueReminders().map { it.getString("title") })
            assertTrue("une seule fois", c.dueReminders().isEmpty())
            // Le train est avancé pendant ce temps : la relecture suivante le voit.
            set("Dentiste@${12 * hour};Train@${12 * hour + 25 * 60_000}"); time = 12 * hour + 60_000
            assertTrue(c.dueReminders().isEmpty()); assertEquals(12 * hour + 15 * 60_000, c.nextReminder())
            time = 12 * hour + 15 * 60_000; assertEquals(listOf("Train"), c.dueReminders().map { it.getString("title") })
            c.lead = 0; assertNull(c.nextReminder()); assertEquals("0", c.lead.toString())
        }
    }

    @Test fun theDayKeepsWhatIsStillToCome() = withAgenda { c, set ->
        time = 10 * hour; set("Fini@${7 * hour};En cours@${9 * hour + hour / 2};Ce soir@${20 * hour};Demain@${30 * hour};Plus tard@${80 * hour}")
        val day = c.day()
        assertEquals(listOf("En cours", "Ce soir", "Demain"), day.getJSONArray("events").items().map { it.getString("title") })
        assertTrue(day.getBoolean("agenda")); assertFalse("météo absente, pas en erreur", day.has("weather")); assertFalse(day.has("music"))
    }

    @Test fun chaptersComeFromTheVideoPage() {
        val v = contents(true).videos
        val mark = { t: String, at: String -> """{"macroMarkersListItemRenderer":{"title":{"simpleText":"$t"},"timeDescription":{"accessibility":{"accessibilityData":{"label":"x"}},"simpleText":"$at"}}}""" }
        val page = "<script>var ytInitialData = {\"a\":[" + listOf(mark("Départ", "0:00"), mark("Au fond", "1:02:05"), mark("Milieu", "12:40"), mark("Départ", "0:00")).joinToString(",") + "]};</script>"
        assertEquals(listOf("Départ0", "Milieu760", "Au fond3725"), v.chapters(page).map { it.getString("title") + it.getInt("at") })
        assertTrue(v.chapters("<html>").isEmpty()); assertTrue("un seul repère n'est pas un découpage", v.chapters("<script>var ytInitialData = {\"a\":[${mark("Seul", "0:00")}]};</script>").isEmpty())
        java.io.File("/tmp/zappette-checks/yt.html").takeIf { it.isFile }?.let { val l = v.chapters(it.readText()); assertTrue("vraie page : ${l.size}", l.size > 3); assertEquals(67, l[1].getInt("at")) }
    }

    @Test fun aChannelSilencesOnlyTheMusicOfThisTv() {
        var playing = true; var type = "TV"; var paused = 0; var deaf = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); server.executor = pool
        server.createContext("/") { x ->
            val path = x.requestURI.path
            if (path.endsWith("/pause")) { paused++; deaf = 2 }
            if (path == "/v1/me/player" && deaf > 0 && --deaf == 0) playing = false // Spotify met un peu de temps à le dire
            val r = (when (path) { "/api/token" -> """{"access_token":"t","refresh_token":"r","expires_in":3600}"""; "/v1/me/player" -> """{"is_playing":$playing,"device":{"name":"Smart TV Pro","type":"$type"},"item":null}"""; else -> "" }).toByteArray()
            x.sendResponseHeaders(if (r.isEmpty()) 204 else 200, if (r.isEmpty()) -1 else r.size.toLong()); x.responseBody.use { if (r.isNotEmpty()) it.write(r) }
        }
        server.start()
        try {
            val c = contents(false, "http://127.0.0.1:${server.address.port}")
            assertTrue("sans Spotify, rien à attendre", c.hush("Séjour")); assertEquals(0, paused)
            c.spotify.client = "0123456789abcdef0123456789abcdef"
            val port = java.net.ServerSocket(0).use { it.localPort }
            val state = Regex("state=([^&]+)").find(c.connect(port) {})!!.groupValues[1].let { URLDecoder.decode(it, "UTF-8") }
            Socket("127.0.0.1", port).use { s -> s.getOutputStream().write("GET /zappette?code=x&state=$state HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); s.getInputStream().readBytes() }; assertTrue(c.spotify.linked)
            assertTrue("attend la confirmation", c.hush("Séjour")); assertEquals(1, paused); assertFalse(playing)
            playing = true; type = "Speaker"; assertTrue(c.hush("Séjour")); assertEquals("l'enceinte de la cuisine continue", 1, paused); assertTrue(playing)
        } finally { server.stop(0) }
        assertTrue("Spotify en panne ne bloque pas la chaîne", contents(false).hush("Séjour"))
    }

    /** Un Spotify qui se conduit comme le vrai : vingt titres annoncés, aucun contexte quand on lui envoie une liste. */
    private class Player(pool: java.util.concurrent.ExecutorService) {
        val book = (0 until 200).map { "spotify:track:p$it" }
        var context = "spotify:playlist:abc"; var list = book; var at = 3; var shuffle = false; var progress = 40_000L; val asked = ArrayList<String>()
        fun track(u: String) = """{"uri":"$u","name":"T${u.substringAfterLast(':')}","duration_ms":200000,"artists":[{"name":"A"}],"album":{"name":"B","images":[]}}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            createContext("/") { x ->
                val path = x.requestURI.path; val q = x.requestURI.query.orEmpty(); val b = x.requestBody.readBytes().toString(Charsets.UTF_8)
                synchronized(asked) { if (x.requestMethod != "GET" && path != "/api/token") asked += "$path?$q $b" }
                val out = synchronized(this@Player) { when {
                    path == "/api/token" -> """{"access_token":"t","refresh_token":"r","expires_in":3600}"""
                    path == "/v1/me/player" -> """{"is_playing":true,"progress_ms":$progress,"shuffle_state":$shuffle,"device":{"name":"x"},"context":${if (context.isEmpty()) "null" else """{"uri":"$context"}"""},"item":${track(list[at])}}"""
                    path == "/v1/me/player/queue" -> """{"currently_playing":${track(list[at])},"queue":[${list.drop(at + 1).take(20).joinToString { track(it) }}]}"""
                    path.startsWith("/v1/playlists/abc/items") -> { val o = Regex("offset=(\\d+)").find(q)!!.groupValues[1].toInt(); """{"items":[${book.drop(o).take(50).joinToString { """{"item":${track(it)}}""" }}]}""" }
                    path == "/v1/me/player/shuffle" -> { shuffle = "true" in q; "" }
                    path == "/v1/me/player/play" -> { val o = JSONObject(b); if (o.has("uris")) { context = ""; list = o.getJSONArray("uris").let { a -> List(a.length()) { a.getString(it) } }; at = 0; progress = o.optLong("position_ms") } else { context = o.getString("context_uri"); list = book; at = book.indexOf(o.getJSONObject("offset").getString("uri")) }; "" }
                    else -> ""
                } }.toByteArray()
                x.sendResponseHeaders(if (out.isEmpty()) 204 else 200, if (out.isEmpty()) -1 else out.size.toLong()); x.responseBody.use { if (out.isNotEmpty()) it.write(out) }
            }
            start()
        }
    }

    @Test fun theQueueNeverLosesATrack() {
        val sp = Player(pool)
        try {
            val c = contents(false, "http://127.0.0.1:${sp.server.address.port}"); c.spotify.client = "0123456789abcdef0123456789abcdef"
            val port = java.net.ServerSocket(0).use { it.localPort }
            val key = Regex("state=([^&]+)").find(c.connect(port) {})!!.groupValues[1].let { URLDecoder.decode(it, "UTF-8") }
            Socket("127.0.0.1", port).use { s -> s.getOutputStream().write("GET /zappette?code=x&state=$key HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); s.getInputStream().readBytes() }
            fun uris(q: JSONObject) = q.getJSONArray("items").let { a -> List(a.length()) { a.getJSONObject(it).getString("uri") } }
            fun p(vararg n: Int) = n.map { "spotify:track:p$it" }
            var q = c.spotify.queue(); assertEquals(sp.book.subList(4, 64), uris(q)); assertEquals(136, q.getInt("more"))
            // Déplacer un titre, en retirer un autre : tous les autres restent, dans l'ordre, au même endroit de la chanson.
            c.spotify.arrange(p(6, 4) + sp.book.subList(7, 64), q.getInt("id"), false)
            assertEquals(p(3, 6, 4) + sp.book.subList(7, 200), sp.list); assertTrue(sp.progress in 40_000..42_000)
            // Une deuxième fois, sans playlist derrière : toujours rien de perdu.
            q = c.spotify.queue(); assertEquals(p(6, 4) + sp.book.subList(7, 65), uris(q)); assertEquals(135, q.getInt("more"))
            c.spotify.arrange(p(4, 6) + uris(q).drop(2), q.getInt("id"), false); assertEquals(p(3, 4, 6) + sp.book.subList(7, 200), sp.list)
            // Le titre a changé pendant les réglages, même avec une autre lecture de la suite entre-temps.
            q = c.spotify.queue(); sp.at = 1; c.spotify.queue()
            c.spotify.arrange(p(4, 7, 6) + uris(q).drop(3), q.getInt("id"), false); assertEquals(p(4, 7, 6) + sp.book.subList(8, 200), sp.list)
            // Un doublon retiré n'emporte pas l'autre.
            sp.context = ""; q = c.spotify.queue(); c.spotify.arrange(p(9, 9) + uris(q), q.getInt("id"), false); q = c.spotify.queue(); c.spotify.arrange(uris(q).drop(1), q.getInt("id"), false)
            assertEquals(p(4, 9, 7, 6, 8, 9, 10), sp.list.take(7))
            // Aller plus loin dans une playlist la garde.
            sp.context = "spotify:playlist:abc"; sp.list = sp.book; sp.at = 10; q = c.spotify.queue(); c.spotify.arrange(uris(q).drop(5), q.getInt("id"), true)
            assertEquals("spotify:playlist:abc", sp.context); assertEquals(16, sp.at)
            // Lecture aléatoire : les vingt annoncés dans l'ordre choisi, puis tous les autres, une fois chacun.
            sp.shuffle = true; sp.list = sp.book.reversed(); sp.at = 0; q = c.spotify.queue(); assertEquals(20, uris(q).size); assertEquals(179, q.getInt("more"))
            c.spotify.arrange(listOf(uris(q)[1], uris(q)[0]) + uris(q).drop(2), q.getInt("id"), false)
            assertFalse(sp.shuffle); assertEquals(p(199, 197, 198, 196), sp.list.take(4)); assertEquals(200, sp.list.size); assertEquals(sp.book.toSet(), sp.list.toSet())
            // Tout autre chose joue : on ne l'écrase pas.
            q = c.spotify.queue(); sp.list = listOf("spotify:track:ailleurs"); sp.at = 0; val n = sp.asked.size
            assertTrue(assertThrows(TvException::class.java) { c.spotify.arrange(uris(q), q.getInt("id"), false) }.message!!.contains("a changé")); assertEquals(n, sp.asked.size)
        } finally { sp.server.stop(0) }
    }

    /** Le téléphone lit ce que Spotify joue vraiment, même quand la page de la TV ne l'a pas encore vu, et la page est prévenue. */
    @Test fun phoneAndTvShowTheSameTrack() {
        val sp = Player(pool); val url = "http://127.0.0.1:${sp.server.address.port}"
        try {
            val store = FileStore(null); store.putSecret("spotify.refresh", "r"); store.put("spotify.client", "0123456789abcdef0123456789abcdef")
            val hub = TvHub(store, "1.14", "Séjour", TvHub.Urls("$url/f", "$url/c", url + "/v1", url, setOf("127.0.0.1")), setupPort = 0, pilotPort = 0, centers = emptyList())
            val heard = java.util.Collections.synchronizedList(ArrayList<JSONObject>()); hub.listener = { n, d -> if (n == "heard") heard += d }
            fun page(title: String, progress: Long) = CompletableFuture<Any>().also { f -> hub.call("here", JSONObject().put("page", "accueil").put("music", JSONObject().put("source", "spotify").put("title", title).put("detail", "A").put("playing", true).put("progress", progress).put("duration", 200_000))) { _, v -> f.complete(v) } }.get(3, TimeUnit.SECONDS)
            val now = TvHub::class.java.getDeclaredMethod("now", JSONObject::class.java).apply { isAccessible = true }
            fun seen() = (now.invoke(hub, JSONObject()) as JSONObject).getJSONObject("music")
            page("Tp3", 40_000); assertEquals("Tp3", seen().getString("title")); assertEquals("rien à dire quand tout concorde", 0, heard.size)
            // Fin de titre : 700 ms avant la fin, la réponse gardée ne survit pas au titre.
            sp.progress = 199_600; hub.contents.forgetHeard(); Thread.sleep(1000); assertEquals("Tp3", seen().getString("title"))
            sp.at = 4; sp.progress = 100; Thread.sleep(900); assertEquals("Tp4", seen().getString("title"))
            assertEquals("Tp4", heard.last().getJSONObject("track").getString("title")); assertTrue(heard.last().getBoolean("playing"))
            // Passé depuis une autre appli : trois secondes au plus.
            page("Tp4", 100); sp.at = 9; Thread.sleep(3100); assertEquals("Tp9", seen().getString("title"))
            // Juste après une commande, Spotify peut répondre par le passé : la page fait foi un instant.
            page("Tp10", 0); hub.contents.forgetHeard(); assertEquals("Tp10", seen().getString("title")); sp.at = 10; Thread.sleep(1000); assertEquals("Tp10", seen().getString("title"))
            // Une radio reste ce que la page en dit.
            hub.call("here", JSONObject().put("music", JSONObject().put("source", "radio").put("title", "FIP").put("playing", true))) { _, _ -> }; Thread.sleep(200); assertEquals("FIP", seen().getString("title"))
        } finally { sp.server.stop(0) }
    }

    /** Un film gardé, vu ou retiré d'un côté l'est de l'autre, sans tourner en rond. */
    @Test fun filmMarksMeetInBothDirections() {
        var t = 1_000_000L
        val tv = Cinema(FileStore(null), now = { t }); val phone = Cinema(FileStore(null).also { it.put("cinema.marks", """[{"kind":"movie","id":1,"title":"Ancien","kept":true},{"kind":"movie","id":2,"title":"Vieux","seen":true}]""") }, now = { t })
        var mine = -1L; var theirs = -1L
        fun mark(c: Cinema, id: Int, what: String, on: Boolean) { t += 1000; c.mark(JSONObject().put("kind", "movie").put("id", id).put("title", "Film $id").put("what", what).put("on", on)) }
        fun meet(): Pair<Int, Int> {
            t += 1000; val sent = phone.changes(mine, 60); val got = tv.changes(theirs, 200)
            val there = tv.merge(sent.getJSONArray("marks")).size; val here = phone.merge(got.getJSONArray("marks")).size
            mine = sent.getLong("upTo"); theirs = got.getLong("upTo"); return there to here
        }
        fun all(c: Cinema) = JSONArray(c.changes(-1, 400).getJSONArray("marks").toString()).items().filter { it.optString("taste").isNotEmpty() || it.optBoolean("seen") || it.optBoolean("kept") }.map { "${it.getInt("id")}${it.optString("taste")}${if (it.optBoolean("seen")) "v" else ""}${if (it.optBoolean("kept")) "g" else ""}" }.toSet()
        mark(tv, 3, "like", true); assertEquals(2 to 1, meet()); assertEquals(setOf("1g", "2v", "3like"), all(tv)); assertEquals(all(tv), all(phone))
        repeat(2) { assertEquals(0 to 0, meet()) }
        assertTrue("plus rien à dire", phone.latest <= mine && tv.latest <= theirs)
        mark(phone, 1, "keep", false); meet(); assertEquals("un retrait passe aussi", setOf("2v", "3like"), all(tv))
        mark(phone, 3, "no", true); mark(tv, 3, "seen", true); meet(); meet(); assertEquals("le dernier geste gagne", all(tv), all(phone)); assertTrue("3likev" in all(phone))
    }
}
