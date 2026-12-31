package fr.zappette.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/** In-memory TV: notes the keys received and reacts to the volume, like a real one. */
internal class FakeRemote(app: String = "com.tcl.tv") : TvRemote {
    override var state = TvState(Link.CONNECTED, on = true, app = app, volume = 10, volumeMax = 50)
    val sent = ArrayList<String>()
    var installed = true
    var storeOpens = true
    var linksOpen = false
    private var page = ""

    override fun press(key: TvKey, press: Press) {
        sent += key.name
        when (key) {
            TvKey.VOLUME_UP -> state = state.copy(volume = state.volume + 1)
            TvKey.VOLUME_DOWN -> state = state.copy(volume = state.volume - 1)
            TvKey.MUTE -> state = state.copy(muted = !state.muted)
            TvKey.OK -> if (installed && state.app == "com.android.vending") state = state.copy(app = page)
            TvKey.TV -> state = state.copy(app = "com.tcl.tv")
            TvKey.POWER -> state = state.copy(on = !state.on)
            else -> Unit
        }
    }
    override fun type(text: String) { sent += "text:$text" }
    override fun open(link: String) {
        sent += link
        if (storeOpens && link.startsWith("https://play.google.com/")) { page = link.substringAfter("id="); state = state.copy(app = "com.android.vending") }
        if (linksOpen && link.startsWith("https://oq.ee/")) state = state.copy(app = "net.oqee.androidtv.store")
        if (installed && state.on && link.startsWith("zappette://tv/")) state = state.copy(app = "fr.zappette.tv")
        if (installed && link.startsWith("https://www.netflix")) state = state.copy(app = "com.netflix.ninja")
    }
}

private const val TF1 = "https://oq.ee/channel/536/play"
private const val PIXEL = "data:image/png;base64,iVBORw0KGgo="

class CoreTest {
    private val remote = FakeRemote()
    private val store = FileStore(null)
    private val catalog = Catalog(store)
    private val radios = ArrayList<String>()
    private val actions = TvActions(remote, catalog, store, object : TvActions.Radio {
        override fun play(station: Station) { radios += station.name }
        override fun stop() = radios.isNotEmpty()
    }, sleep = {})
    private var time = Guide.time("20261228193000") // 28 December 2026, 8:30 pm in Paris
    private val guide = Guide(store, base = "http://127.0.0.1:${xmltv.address.port}/", now = { time })
    private val alarms = ArrayList<Long?>()
    private val timers = Timers(store, { time }, { alarms += it })
    private val local = LocalCommands(actions, catalog, guide, timers)
    /** Registers itself in [local], which then knows the scenarios by name. */
    private fun scenariosOf(l: LocalCommands) = Scenarios(FileStore(null), catalog, timers, { time }, actions, l, null, object : Scenarios.Gear { override val tv get() = remote.state; override fun ready() {} }, sleep = {})
    private val runner = scenariosOf(local)
    private val tools = Tools(actions, catalog, guide, timers, local, { remote.state }, {})
    private val mcp = Mcp(tools, "test")

    @Test fun zappettePagesOpenOnTheTv() {
        remote.state = remote.state.copy(app = Handover.PACKAGE)
        for ((said, page) in mapOf(
            "Affiche la météo sur la TV" to "meteo", "montre-moi le programme de ce soir sur la télé" to "soir", "Ouvre Zappette TV" to "accueil", "mets l’agenda sur ma TV" to "agenda",
            "lance le diaporama sur la télé" to "diaporama", "ouvre zappette sur la tv" to "accueil", "affiche les programmes de demain sur la tv" to "demain", "montre les lumières sur la tv" to "maison",
        )) { remote.sent.clear(); assertTrue(said, local.run(said) != null); assertEquals(said, listOf("zappette://tv/$page"), remote.sent) }
        for (other in listOf("affiche la météo", "mets arte sur la tv", "ouvre youtube sur la tv", "quel temps fait-il")) assertNull(other, Handover.asked(LocalCommands.plain(other)))
        remote.state = remote.state.copy(app = "com.netflix.ninja") ; remote.installed = false
        try { actions.showPage("meteo"); fail() } catch (_: TvException) {}
        // TV on standby: a menu turns it on directly at its page.
        remote.installed = true; remote.state = remote.state.copy(on = false); remote.sent.clear()
        actions.launchZappette("agenda"); assertEquals(listOf("POWER", "zappette://tv/agenda"), remote.sent)
    }

    @Test fun protobufRoundTrip() {
        val m = ProtoMessage.parse(proto { int(1, 300); bool(2, true); string(3, "été"); message(4) { int(1, -1) } })
        assertEquals(300, m.int(1))
        assertTrue(m.bool(2))
        assertEquals("été", m.string(3))
        assertEquals(-1, m.message(4).int(1))
    }

    @Test(expected = java.io.IOException::class) fun truncatedProtobufIsRejected() { ProtoMessage.parse(byteArrayOf(0x1A, 0x7F, 1)) }

    @Test fun identityIsStable() {
        val first = Identity.loadOrCreate(store)
        first.certificate.verify(first.certificate.publicKey)
        assertEquals(Identity.fingerprint(first.certificate), Identity.fingerprint(Identity.loadOrCreate(store).certificate))
    }

    @Test fun processesShareOneFileWithoutLosingChanges() {
        val file = java.io.File.createTempFile("zappette", ".json").apply { delete() }
        val a = FileStore(file)
        val b = FileStore(file)
        a.put("tv.host", "1")
        b.put("guide", "g")
        a.put("identity", "neuve")
        assertEquals("neuve", b.get("identity"))
        assertEquals(listOf("1", "g", "neuve"), FileStore(file).run { listOf(get("tv.host"), get("guide"), get("identity")) })
        a.put("guide", null)
        assertNull(b.get("guide"))
    }

    @Test fun volumeUsesTheScaleOfTheTv() {
        assertEquals("Volume réglé à 15 sur 50.", actions.setVolume(30))
        assertEquals(List(5) { "VOLUME_UP" }, remote.sent)
    }

    @Test fun tuningGoesThroughLiveTvFirst() {
        remote.state = remote.state.copy(app = "com.netflix.ninja")
        actions.tune("21")
        assertEquals(listOf("TV", "N2", "N1"), remote.sent)
    }

    @Test fun missingAppIsReported() {
        remote.installed = false
        val error = try { actions.launch("Netflix"); null } catch (e: TvException) { e.message }
        assertTrue(error!!.contains("installée"))
        assertEquals(listOf("https://play.google.com/store/apps/details?id=com.netflix.ninja", "OK"), remote.sent.takeLast(2))
    }

    private fun fromHome() {
        remote.state = remote.state.copy(app = "com.google.android.apps.tv.launcherx")
        actions.tunerPackage = "net.oqee.androidtv.store"
    }

    @Test fun oqeeLinksReplaceNumbers() {
        fromHome()
        remote.linksOpen = true
        actions.tune("TF1")
        assertEquals(listOf(TF1, TF1, TF1), remote.sent)
        actions.tune("LCI")
        assertEquals("https://oq.ee/channel/107/play", remote.sent.last())
    }

    @Test fun numbersReplaceOqeeLinksTheTvIgnores() {
        fromHome()
        actions.tune("TF1")
        assertEquals(listOf(TF1, "https://play.google.com/store/apps/details?id=net.oqee.androidtv.store", "OK", "N1"), remote.sent)
    }

    @Test fun oqeeIsRecognisedWithoutAnySetting() {
        remote.state = remote.state.copy(app = "net.oqee.androidtv.store")
        actions.tune("15")
        assertEquals(List(2) { "https://oq.ee/channel/107/play" }, remote.sent)
        actions.oqeeLinks = false
        actions.tune("15")
        assertEquals(listOf("N1", "N5"), remote.sent.drop(2))
        assertEquals("net.oqee.androidtv.store", actions.tunerPackage)
    }

    @Test fun channelOnScreenComesFromThePlayerOnly() {
        fun log(activity: String, vararg services: Int) = "  mCurrentFocus=Window{1 u0 net.oqee.androidtv.store/net.oqee.androidtv.ui.$activity}\n" +
            services.joinToString("\n") { "D/FbxRtspDataSource( 4202): >>> OPTIONS rtsp://mafreebox.freebox.fr/fbxtv_pub/stream?namespace=1&service=$it&flavour=auto RTSP/1.0" }
        fun read(text: String) = Oqee.onScreen(text, catalog.channels)?.name
        assertEquals("Arte", read(log("PlayerActivity", 1398, 1395)))
        assertNull(read(log("RealMainActivity", 1398)))
        assertNull(read(log("PlayerActivity")))
        assertNull(read(log("PlayerActivity", 9999)))
    }

    @Test fun backgroundErrorsAreReportedNotThrown() {
        val seen = java.util.concurrent.LinkedBlockingQueue<Throwable>()
        val controller = AppController(FileStore(null), "test", onError = { seen.add(it) })
        controller.listener = { _, _ -> throw IllegalStateException("écran fermé") }
        controller.resume()
        assertEquals("écran fermé", seen.poll(5, java.util.concurrent.TimeUnit.SECONDS)?.message)
    }

    private val sent = ArrayList<String>()
    private fun adbTool(name: String, arguments: String, answer: (String) -> String) =
        AdbTools({ sent += it; answer(it) }, sleep = {}).all.first { it.name == name }.run(JSONObject(arguments))
    private val screen = "  mCurrentFocus=Window{1 u0 com.app/com.app.Main}\n<hierarchy><node text=\"\" content-desc=\"\" bounds=\"[0,0][1920,1080]\" /><node index=\"0\" text=\"Films &amp; s&#233;ries\" content-desc=\"\" focused=\"true\" bounds=\"[100,200][300,240]\" />" +
        "<node text=\"Louer 3,99 €\" content-desc=\"\" focused=\"false\" bounds=\"[0,0][10,10]\" /></hierarchy>"

    @Test fun screenIsReadAndChosenWithoutSpending() {
        val seen = JSONObject(adbTool("tv_screen", "{}") { screen })
        assertEquals("com.app/com.app.Main", seen.getString("window"))
        assertEquals("Films & séries", seen.getString("selected"))
        sent.clear()
        adbTool("tv_select", """{"label":"films & SÉRIES"}""") { screen }
        assertTrue("input tap 200 220" in sent)
        sent.clear()
        assertTrue(try { adbTool("tv_select", """{"label":"Louer 3,99 €"}""") { screen }; false } catch (_: TvException) { true })
        assertTrue(sent.isEmpty())
    }

    @Test fun adbArgumentsCannotEscapeTheirQuotes() {
        adbTool("tv_search", """{"app":"google","query":"l'été; reboot $(id)"}""") { "Starting: Intent" }
        assertTrue(sent.single(), sent.single().endsWith("--es query 'l'\\''été; reboot $(id)' 2>&1"))
        sent.clear()
        assertTrue(try { adbTool("tv_start_app", """{"package":"a.b; reboot"}""") { "  Activity #0:\n    com.netflix.ninja/com.netflix.ninja.MainActivity\n" }; false } catch (_: TvException) { true })
        assertFalse(sent.any { "monkey" in it })
    }

    @Test fun hdmiPortsComeFromTheTv() {
        val dump = "com.tcl.tvinput/.passthroughinput.TvPassThroughService/HW14: info\nTvInputHardwareInfo {id=14, type=9, audio_type=-2, audio_addr=1, hdmi_port=2, cable_connection_status=1}"
        assertEquals("HDMI 2 : branchée.", adbTool("tv_hdmi", "{}") { dump })
        adbTool("tv_hdmi", """{"port":2}""") { if ("dumpsys" in it) dump else "Starting" }
        assertTrue("content://android.media.tv/passthrough/com.tcl.tvinput%2F.passthroughinput.TvPassThroughService%2FHW14'" in sent.last())
    }

    @Test fun freeChannelsAreFilteredAndTunable() {
        val plan = """{"result":{"channels":{
            "817":{"id":817,"name":"beIN SPORTS 1","icon_dark":"https://img1.oqee.net/pictures/2377128/w%d","streams":{"rash":1418}},
            "150":{"id":150,"name":"Eurosport 1","icon_dark":"https://ailleurs.example/x/w%d","streams":{}},
            "1299":{"id":1299,"name":"Netflix","icon_dark":""}},
            "channel_list":[{"number":36,"type":"channel","channel_id":817},{"number":245,"type":"channel","channel_id":817},{"number":35,"type":"channel","channel_id":150},{"number":63,"type":"vod","channel_id":1299}]}}"""
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val out = java.io.ByteArrayOutputStream().also { java.util.zip.GZIPOutputStream(it).use { z -> z.write(plan.toByteArray()) } }.toByteArray()
            x.responseHeaders.add("Content-Encoding", "gzip"); x.sendResponseHeaders(200, out.size.toLong()); x.responseBody.use { it.write(out) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/"
        val store = FileStore(null)
        val free = FreePlan(store, url)
        assertEquals(listOf(35, 36), free.list().map { it.number })
        assertEquals("", free.list()[0].logo)
        val bein = free.find("bein sports 1")!!
        assertEquals("https://oq.ee/channel/817/play", Oqee.link(bein))
        assertEquals(150, free.find("35")!!.link)
        assertNull(free.find("Netflix"))
        server.stop(0)
        assertEquals(2, FreePlan(store, url).list().size) // copy kept, without a network
    }

    private fun live(title: String, from: String, to: String, category: String, rating: Int = 0) =
        """{"type":"live","pictures":{"main":"https://img2.oqee.net/pictures/164857/wide_generic/h%d"},"live":{"id":1,"title":"$title","category":"$category","start":${Guide.time(from) / 1000},"end":${Guide.time(to) / 1000},"parental_rating":$rating}}"""

    @Test fun freeGuideCompletesTheOtherOne() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            asked += x.requestURI.path
            val slot = x.requestURI.path.substringAfterLast('/').toLong()
            val evening = slot == Guide.time("20261228180000") / 1000 && x.requestURI.path.startsWith("/279/")
            val entries = if (evening) listOf(
                live("Match", "20261228190000", "20261228195500", "Magazine sportif"), live("Destination finale", "20261228200000", "20261228220000", "Film"), live("Nuit", "20261228220000", "20261228233000", "Film", 18),
            ) else emptyList()
            val bytes = """{"success":true,"result":{"entries":$entries}}""".toByteArray()
            x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
        }
        server.start()
        val free = FreeGuide("http://127.0.0.1:${server.address.port}/", { time })
        val wide = Guide(FileStore(null), "http://127.0.0.1:${xmltv.address.port}/", { time }, { name, at -> if (name == "RTL9") free.shows(279, at) else emptyList() })
        assertFalse(wide.covers("RTL9"))
        assertTrue(wide.covers("TF1"))
        assertEquals("sport", wide.at("RTL9", time)!!.category)
        assertEquals("Destination finale", wide.evening("RTL9")!!.title)
        val rtl9 = Channel(29, "RTL9")
        val (_, pick) = wide.picks(listOf(rtl9, Channel(1, "TF1"))).single() // the TF1 film has no genre here
        assertEquals("https://img2.oqee.net/pictures/164857/wide_generic/h540", pick.toJson().getString("cover"))
        assertEquals(listOf("Destination finale"), wide.search(listOf(rtl9), "DESTINATION").map { it.second.title })
        assertTrue(wide.search(listOf(rtl9), "nuit").isEmpty()) // adults only
        assertEquals("Demain", wide.search(listOf(Channel(1, "TF1")), "demain").single().second.title)
        assertEquals(asked.size, asked.toSet().size) // nothing is requested twice
        server.stop(0)
        assertTrue(FreeGuide("http://127.0.0.1:${server.address.port}/", { time }).shows(279, time).isEmpty())
    }

    @Test fun showRunningAtMidnightIsInYesterdaysFile() {
        fun file(vararg shows: String) = "<tv><channel id=\"C\"><display-name>TF1</display-name></channel>" +
            shows.joinToString("") { it.split(',').let { (s, e, t) -> "<programme start=\"$s\" stop=\"$e\" channel=\"C\"><title>$t</title></programme>" } } + "</tv>"
        val files = mapOf(
            "20261228" to file("20261228201000,20261228234500,Film", "20261228234500,20261229045000,Nuit"),
            "20261229" to file("20261228234500,20261229045000,Nuit", "20261229045000,20261229055500,Matin"),
        )
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val body = files[x.requestURI.path.trim('/').removeSuffix(".xml")]?.toByteArray()
            x.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            x.responseBody.use { if (body != null) it.write(body) }
        }
        server.start()
        try {
            val midnight = Guide.time("20261228230100") // 12:01 am in Paris
            val night = Guide(FileStore(null), "http://127.0.0.1:${server.address.port}/", { midnight })
            assertEquals("Film", night.at("TF1", midnight)!!.title)
            assertEquals("Nuit", night.after("TF1", midnight)!!.title)
        } finally { server.stop(0) }
    }

    @Test fun guideKeepsStarsAndPictures() {
        val xml = """<tv><channel id="C"><display-name>Arte</display-name></channel><programme start="20261228200000" stop="20261228220000" channel="C"><title>E.T.</title><category>film</category><icon src="https://focus.telerama.fr/952x634/a.jpg"/><rating system="CSA"><value>Tout public</value></rating><star-rating system="Telerama"><value>5/5</value></star-rating></programme>
            <programme start="20261228220000" stop="20261228230000" channel="C"><title>Suite</title><category>hockey-sur-glace</category><icon src="https://ailleurs.example/a.jpg"/></programme></tv>"""
        val (film, next) = Guide.parse(xml.byteInputStream())["arte"]!!
        assertEquals(5, film.rating)
        assertEquals("https://focus.telerama.fr/400x266/a.jpg", film.toJson().getString("image"))
        assertEquals(Triple(0, "", "sport"), Triple(next.rating, next.image, next.category))
    }

    @Test fun reminderIsNotAnOrder() {
        timers.add(time + 60_000, Timers.reminder(10, "E.T., le film commence à 21h10 sur TMC"))
        val reminder = Timers.reminder(timers.all.single().command)!!
        assertEquals(10, reminder.channel)
        assertEquals("E.T., le film commence à 21h10 sur TMC", timers.json().getJSONObject(0).getString("reminder"))
        assertNull(Timers.reminder("éteins"))
    }

    @Test fun logosOfAppsAndStationsSurviveOtherChanges() {
        catalog.attachLogos("apps", JSONArray("""[{"name":"Netflix","data":"$PIXEL"}]"""))
        val image = catalog.findApp("Netflix")!!.image
        catalog.saveChannels(catalog.channelsJson())
        catalog.saveStations(catalog.stationsJson())
        assertTrue(catalog.image(image) != null)
        assertEquals("Pluto", Icons.nameOf("tv.pluto.android"))
        assertEquals("france.tv", Icons.nameOf("fr.francetv.pluzz"))
    }

    @Test fun rtl9JoinsSavedListsOnce() {
        val store = FileStore(null)
        store.put("channels", """[{"number":1,"name":"TF1","image":"none"}]""")
        assertEquals(listOf(1, 29), Catalog(store).channels.map { it.number })
        Catalog(store).saveChannels(JSONArray("""[{"number":1,"name":"TF1"}]"""))
        assertEquals(1, Catalog(store).channels.size)
        val taken = FileStore(null).apply { put("channels", """[{"number":29,"name":"Autre"},{"number":30,"name":"RTL 9","image":"none"}]""") }
        assertEquals(listOf("", ""), Catalog(taken).channels.map { it.image })
    }

    @Test fun everyDefaultChannelHasAnOqeeLink() = assertEquals(emptyList<Channel>(), catalog.channels.filter { Oqee.link(it) == null })

    @Test fun nothingIsPressedBlindlyWhenTheStoreStaysClosed() {
        remote.state = remote.state.copy(app = "com.google.android.apps.tv.launcherx")
        remote.storeOpens = false
        actions.tunerPackage = "net.oqee.androidtv.store"
        assertTrue(try { actions.tune("TF1"); false } catch (_: TvException) { true })
        assertEquals(listOf(TF1, "https://play.google.com/store/apps/details?id=net.oqee.androidtv.store"), remote.sent)
    }

    @Test fun namesAreMatchedLoosely() {
        assertEquals(21, catalog.findChannel("l’equipe")!!.number)
        assertEquals("BFM TV", catalog.findChannel("bfm")!!.name)
        assertEquals("Disney+", catalog.findApp("disney plus")!!.name)
        assertEquals("NRJ", catalog.findStation("nrj")!!.name)
        assertNull(catalog.findChannel("rmc")) // ambiguous: Story, Découverte or Life
    }

    @Test fun duplicateChannelNumberIsRefused() {
        val twice = JSONArray("""[{"number":1,"name":"A"},{"number":1,"name":"B"}]""")
        assertTrue(try { catalog.saveChannels(twice); false } catch (_: TvException) { true })
        assertEquals(26, catalog.channels.size)
    }

    @Test fun logosAreAttachedOnlyWhereMissing() {
        catalog.saveChannels(JSONArray("""[{"number":7,"name":"Arte"},{"number":8,"name":"LCP"},{"number":9,"name":"W9","image":"none"},{"number":40,"name":"Locale"}]"""))
        catalog.attachLogos("channels", JSONArray("""[{"name":"Arte","data":"$PIXEL"},{"name":"W9","data":"$PIXEL"},{"name":"Locale","data":""}]"""))
        val (arte, lcp, w9, local) = catalog.channels
        assertEquals(PIXEL, catalog.image(arte.image))
        assertEquals("", lcp.image) // not looked for yet: will be at the next start
        assertEquals("none", w9.image) // the person's choice, respected
        assertEquals("none", local.image) // not found, no point insisting
    }

    @Test fun unusedImagesAreDeleted() {
        val id = catalog.saveImage(PIXEL)
        catalog.saveChannels(JSONArray("""[{"number":1,"name":"A","image":"$id"}]"""))
        assertEquals(id, Catalog(store).channels.single().image)
        catalog.saveChannels(JSONArray("""[{"number":1,"name":"A"}]"""))
        assertNull(catalog.image(id))
        assertTrue(try { catalog.saveImage("https://exemple.fr/a.png"); false } catch (_: TvException) { true })
    }

    @Test fun radioStopsBeingAnnouncedWhenAnotherAppShows() {
        actions.playRadio("FIP")
        val cast = remote.state.copy(app = "com.google.android.apps.mediashell")
        actions.onStateChanged(remote.state, cast)
        assertEquals("FIP", actions.playing)
        actions.onStateChanged(cast, remote.state)
        assertNull(actions.playing)
    }

    @Test fun frenchCommands() {
        assertEquals(listOf("N7"), sent("Mets Arte"))
        assertEquals(listOf("N1", "N3"), sent("passe sur la 13"))
        assertEquals(listOf("N2", "MUTE"), sent("mets la deux puis coupe le son"))
        assertEquals(listOf("MUTE"), sent("Remets le son !"))
        assertEquals(listOf("STOP"), sent("arrête l'enregistrement"))
        assertEquals(listOf("POWER"), sent("Éteins la télé"))
        assertNull(sent("mets Arte et fais un café"))
        assertTrue(remote.sent.isEmpty()) // nothing is run if a part is not understood
        local.run("écoute france culture")
        assertEquals("France Culture", radios.last())
    }

    private fun sent(text: String): List<String>? { remote.sent.clear(); return local.run(text)?.let { remote.sent.toList() } }

    @Test fun guideKnowsNowAndTonight() {
        assertEquals("Le journal", guide.at("TF1", time)!!.title)
        assertEquals("Le grand film", guide.evening("TF1")!!.title) // not the 9 pm weather forecast
        assertEquals("21h10", Guide.hour(guide.evening("TF1")!!.start))
        assertEquals("Questions au gouvernement", guide.at("LCP", time)!!.title) // named differently in the guide
        assertNull(guide.at("Chaîne locale", time))
        assertEquals("Tard", guide.after("TF1", Guide.time("20261228230000"))!!.title) // next day's file
        assertEquals(Guide.time("20261228193000"), Guide.time("20261228203000 +0100"))
    }

    @Test fun guideQuestionsInFrench() {
        assertEquals(listOf("TF1 : Le grand film, à 21h10."), local.run("Qu'est-ce qu'il y a ce soir sur TF1 ?"))
        assertEquals(listOf("LCP : Questions au gouvernement, jusqu'à 21h00."), local.run("il y a quoi sur LCP en ce moment"))
        assertTrue(local.run("Qu’est-ce qu’il y a à la télé ce soir ?")!!.single().startsWith("TF1 : Le grand film"))
        assertTrue(local.run("programme de TF1 demain soir")!!.single().contains("Demain"))
        assertTrue(remote.sent.isEmpty())
    }

    @Test fun ordersCanWait() {
        val half = 30 * 60_000L
        assertEquals(emptyList<String>(), sent("Éteins la télé dans 30 minutes"))
        assertEquals(time + half, alarms.last())
        assertEquals("eteins la tele", timers.all.single().command)
        local.run("mets TF1 à 21h05")
        local.run("coupe le son dans une heure et demie")
        assertEquals(listOf("21h00", "21h05", "22h00"), timers.all.map { Guide.hour(it.at) })
        assertEquals(3, Timers(store, { time }, {}).all.size) // found again after a restart
        time += half
        assertEquals(listOf("eteins la tele"), timers.due().map { it.command })
        time += 6 * half
        assertTrue(timers.due().isEmpty()) // too late: better do nothing
        assertNull(alarms.last())
        assertNull(local.run("fais un café dans 10 minutes"))
        local.run("mets M6 à 8h")
        assertTrue(timers.all.single().at > time) // a time already past means the next day
        assertEquals(listOf("Les ordres programmés sont annulés."), local.run("annule la minuterie"))
    }

    @Test fun scenarios() {
        catalog.saveScenarios(JSONArray("""[{"name":"Soirée foot","steps":"mets TF1, volume à 22, éteins dans 2 heures"}]"""))
        assertEquals(listOf("N1", "VOLUME_UP"), sent("Lance le scénario soirée foot"))
        assertEquals(1, timers.all.size)
        assertEquals(listOf("N1"), sent("soirée foot"))
        assertFalse(local.understands("mets TF1, prépare le pop-corn"))
        assertTrue(tools.call("tv_scenario", JSONObject().put("name", "Soiree Foot")).contains("TF1"))
    }

    @Test fun titlesOnNetflixAndYouTube() {
        actions.openLink("Regarde Lupin https://www.netflix.com/fr-en/title/80994082?s=a&trkid=13747225&vlang=fr")
        actions.openLink("https://www.netflix.com/watch/80994082?trackId=1")
        actions.openLink(Catalog.NETFLIX_MOVIES)
        assertEquals(listOf("https://www.netflix.com/title/80994082", "https://www.netflix.com/watch/80994082", Catalog.NETFLIX_MOVIES), remote.sent.takeLast(3))

        val asked = ArrayList<String>()
        val smart = LocalCommands(actions, catalog, guide, timers, search = { app, query -> asked += "$app:$query"; "ok" })
        smart.run("Mets Tom et Jerry sur YouTube")
        smart.run("cherche Lupin sur Netflix")
        assertEquals(listOf("youtube:tom et jerry", "google:lupin"), asked)
        remote.state = remote.state.copy(app = "com.netflix.ninja")
        smart.run("lance Netflix, volume à 25") // the usual orders do not change
        smart.run("mets les films netflix") ?: smart.run("films netflix")
        assertEquals(Catalog.NETFLIX_MOVIES, remote.sent.last()) // even if Netflix is already on screen
        assertEquals(2, asked.size)
        assertNull(local.run("mets Lupin sur Netflix"))
    }

    @Test fun netflixMoviesJoinsSavedListsOnce() {
        val saved = FileStore(null)
        saved.put("apps", """[{"name":"YouTube","pkg":"y"},{"name":"Netflix","pkg":"com.netflix.ninja","image":"none"},{"name":"Spotify"}]""")
        val first = Catalog(saved)
        assertEquals(listOf("YouTube", "Netflix", "Films Netflix", "Spotify"), first.apps.map { it.name })
        assertEquals("none", first.apps[2].image)
        first.saveApps(JSONArray("""[{"name":"Netflix","pkg":"com.netflix.ninja"}]"""))
        assertEquals(1, Catalog(saved).apps.size) // removed, it does not come back
        assertEquals("Netflix", catalog.parentOf("Séries Netflix")!!.name)
        assertNull(catalog.parentOf("Arte"))
    }

    @Test fun assistantSeesAPhotoAndForgetsWholeQuestions() {
        val bodies = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
        val api = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        api.createContext("/v1/messages") { x ->
            bodies += JSONObject(String(x.requestBody.readBytes()))
            val reply = """{"stop_reason":"end_turn","content":[{"type":"text","text":"Je vois."}]}""".toByteArray()
            x.sendResponseHeaders(200, reply.size.toLong())
            x.responseBody.use { it.write(reply) }
        }
        api.start()
        try {
            val assistant = Assistant(tools, "http://127.0.0.1:${api.address.port}")
            val photo = byteArrayOf(-1, -40, -1, 7)
            repeat(25) { assertEquals("Je vois.", assistant.ask("Et là ?", "k", "m", photo) {}) }
            val content = bodies[0].getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            assertEquals("image", content.getJSONObject(0).getString("type"))
            assertEquals(encode64(photo), content.getJSONObject(0).getJSONObject("source").getString("data"))
            assertEquals("Et là ?", content.getJSONObject(1).getString("text"))
            val last = bodies.last().getJSONArray("messages")
            assertTrue(last.length() <= 41)
            assertEquals("user", last.getJSONObject(0).getString("role"))
        } finally { api.stop(0) }
    }

    @Test fun launchesZappetteTvEvenFromStandby() {
        assertEquals("Zappette s'ouvre sur la TV.", actions.launchZappette()); assertEquals(listOf("zappette://tv/ici"), remote.sent)
        assertEquals("Zappette est déjà à l'écran de la TV.", actions.launchZappette()); assertEquals(1, remote.sent.size)
        // On standby: the TV turns on first, then receives the link.
        remote.sent.clear(); remote.state = remote.state.copy(on = false, app = "com.tcl.tv")
        assertEquals("Zappette s'ouvre sur la TV.", actions.launchZappette()); assertEquals(listOf("POWER", "zappette://tv/ici"), remote.sent)
        remote.installed = false; remote.state = remote.state.copy(app = "com.tcl.tv")
        try { actions.launchZappette(); fail("absente") } catch (e: TvException) { assertTrue(e.message!!.contains("installée")) }
    }

    @Test fun drivesTheTvAppByVoiceAndByAi() {
        val sent = ArrayList<String>()
        val smart = LocalCommands(actions, catalog, guide, timers, pilot = { sent += listOf("do", "query", "text", "title", "on", "add").mapNotNull { k -> it.opt(k)?.toString() }.joinToString("|"); "ok" })
        val cases = mapOf(
            "Cherche Miyazaki dans Zappette" to "search|miyazaki", "cherche dune et arrakis dans zappette sur la télé" to "search|dune et arrakis",
            "Demande à Claude un film court et drôle sur la TV" to "ask|un film court et drole", "demande à Claude de me trouver un polar sur la TV" to "ask|me trouver un polar",
            "mets la vidéo du chat dans Zappette" to "video|du chat", "ajoute jazz de nuit à la suite dans Zappette" to "video|jazz de nuit|true",
            "montre-moi la fiche de Dune sur la TV" to "film|dune", "arrête la soirée film" to "evening|false", "lance une soirée film sur la TV" to "evening|true",
        )
        for ((said, order) in cases) { sent.clear(); assertEquals(said, listOf("ok"), smart.run(said)); assertEquals(said, listOf(order), sent) }
        // What is not about Zappette keeps its meaning.
        for (other in listOf("affiche la météo sur la TV", "mets Arte", "monte le son", "cherche des chats sur YouTube")) { sent.clear(); assertNull(other, Pilot.asked(LocalCommands.plain(other))) }
        val tool = tools.all.first { it.name == "tv_zappette" }
        try { tool.run(JSONObject().put("action", "search").put("text", "x")); fail("refus attendu") } catch (_: TvException) {}
        try { tool.run(JSONObject().put("action", "zut")); fail("refus attendu") } catch (_: TvException) {}
    }

    @Test fun guideAndTimerTools() {
        val tonight = JSONArray(tools.call("tv_guide", JSONObject().put("when", "tonight").put("channel", "1")))
        assertEquals("Un film.", tonight.getJSONObject(0).getJSONArray("shows").getJSONObject(0).getString("description"))
        tools.call("tv_timer", JSONObject().put("action", "add").put("command", "enregistre TF1").put("time", "21:10"))
        assertEquals("21h10", Guide.hour(timers.all.single().at))
        assertTrue(try { tools.call("tv_timer", JSONObject().put("action", "add").put("command", "danse").put("minutes", 5)); false } catch (_: TvException) { true })
        tools.call("tv_timer", JSONObject().put("action", "cancel"))
        assertTrue(timers.all.isEmpty())
    }

    @Test fun sharedLinksAreCleaned() {
        actions.openLink("Regarde ça : https://youtu.be/dQw4w9WgXcQ?si=abc")
        actions.openLink("https://www.youtube.com/shorts/dQw4w9WgXcQ")
        assertEquals(List(2) { "https://www.youtube.com/watch?v=dQw4w9WgXcQ" }, remote.sent)
        assertTrue(try { actions.openLink("juste du texte"); false } catch (_: TvException) { true })
    }

    @Test fun mcpServesOldAndNewClients() {
        val old = mcp.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""") { null }
        assertEquals("2025-06-18", old.body!!.getJSONObject("result").getString("protocolVersion"))

        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}"""
        val body = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"tv_channel","arguments":{"channel":"M6"},$meta}}"""
        val headers = mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "tools/call", "Mcp-Name" to "tv_channel")
        assertFalse(mcp.handle(body) { headers[it] }.body!!.getJSONObject("result").getBoolean("isError"))
        assertEquals(listOf("N6"), remote.sent)
        assertFalse(mcp.handle(body).body!!.has("error")) // over stdio, no headers to cross-check
        assertEquals(400, mcp.handle(body) { (headers + ("Mcp-Name" to "tv_power"))[it] }.status)
    }

    @Test fun everyToolHasAValidSchema() {
        for (tool in tools.all) {
            val properties = tool.schema.getJSONObject("properties")
            val required = tool.schema.optJSONArray("required") ?: JSONArray()
            for (i in 0 until required.length()) assertTrue(tool.name, properties.has(required.getString(i)))
        }
        assertTrue(JSONObject(tools.call("tv_status", JSONObject())).getBoolean("connected"))
    }

    @Test fun gridShowsWhatOverlapsWithoutDoubles() {
        fun titles(from: String, to: String) = guide.between("TF1", Guide.time(from), Guide.time(to)).map { it.title }
        assertEquals(listOf("Le journal", "Météo", "Le grand film", "Tard"), titles("20261228193000", "20261229010000")) // across two files
        assertEquals(listOf("Le grand film"), titles("20261228210000", "20261228220000")) // started before
        assertEquals(emptyList<String>(), titles("20261229020000", "20261229060000"))
        val credits = Guide.parse("""<tv><channel id="C"><display-name>Arte</display-name></channel><programme start="20261228200000" stop="20261228220000" channel="C"><title>E.T.</title><credits><director>Steven Spielberg</director><actor>Henry Thomas</actor></credits><date>1982</date></programme></tv>""".byteInputStream())["arte"]!!.single().credits
        for (part in listOf("1982", "Steven Spielberg", "Henry Thomas")) assertTrue(credits, part in credits)
    }

    @Test fun onlyVeryGoodFilmsOfTheEveningAreAnnounced() {
        fun show(start: String, title: String, stars: Int, category: String = "film") =
            """<programme start="20261228$start" stop="20261228225900" channel="C"><title>$title</title><category>$category</category><star-rating system="Telerama"><value>$stars/5</value></star-rating></programme>"""
        val xml = """<tv><channel id="C"><display-name>Arte</display-name></channel>${show("130000", "Trop tôt", 5)}${show("200000", "Bon", 4)}${show("201500", "Magistral", 5)}${show("203000", "Moyen", 3)}${show("204000", "Reportage", 5, "documentaire")}</tv>"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x -> xml.toByteArray().let { b -> x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } } }
        server.start()
        val guide = Guide(FileStore(null), "http://127.0.0.1:${server.address.port}/", { time })
        fun films(stars: Int) = guide.topFilms(listOf(Channel(7, "Arte")), stars).map { it.second.title }
        assertEquals(listOf("Magistral", "Bon"), films(4))
        assertEquals(listOf("Magistral"), films(5))
        server.stop(0)
    }

    @Test fun morningAndGoodNight() {
        remote.state = remote.state.copy(on = false)
        assertTrue(local.run("Matin")!!.single().startsWith("Bonjour"))
        assertEquals(listOf("POWER", "zappette://tv/matin"), remote.sent); assertTrue(remote.state.on)
        // Lights that do not answer do not prevent the TV from turning off.
        val home = LocalCommands(actions, catalog, guide, timers, home = { t -> if ("lumieres" in t && "," !in t) ({ throw TvException("Salon ne répond pas.") }) else null }).also(::scenariosOf)
        catalog.saveScenarios(JSONArray("""[{"name":"Bonne nuit","actions":[{"do":"order","text":"éteins toutes les lumières"},{"do":"power","on":false}]}]"""))
        assertEquals(listOf("Salon ne répond pas.", "TV éteinte."), home.run("bonne nuit"))
        assertFalse(remote.state.on)
    }

    @Test fun scenesReachExistingListsOnce() {
        fun names(steps: String): List<String> {
            val s = FileStore(null); s.put("scenarios", """[{"name":"Foot","steps":"mets TF1"},{"name":"Bonne nuit","steps":"$steps"}]""")
            val c = Catalog(s); c.saveScenarios(JSONArray(c.scenariosJson().toString()))
            assertEquals(listOf("Éteindre toutes les lumières", "Éteindre la TV"), c.findScenario("bonne nuit")!!.actions.map { Actions.say(it) })
            c.saveScenarios(JSONArray("""[{"name":"Foot","steps":"mets TF1"}]"""))
            assertEquals(1, Catalog(s).scenarios.size) // deleted, they do not come back
            s.put("scenarios.scenes", null); s.put("scenarios", """[{"name":"Foot","steps":"mets TF1"},{"name":"Bonne nuit","steps":"$steps"}]""")
            return Catalog(s).scenarios.map { it.name }
        }
        assertEquals(listOf("Matin", "Bonne nuit", "Foot"), names("volume à 10, éteins dans 30 minutes"))
        assertEquals(listOf("Matin", "Bonne nuit", "Foot", "Bonne nuit (avant)"), names("coupe le son"))
    }

    @Test fun adbInstallsAnApp() {
        val tv = java.net.ServerSocket(0); val app = java.io.File.createTempFile("appli", ".apk").apply { writeBytes(ByteArray(150_000) { (it * 7).toByte() }) }
        val got = java.io.ByteArrayOutputStream(); var asked = ""
        val t = kotlin.concurrent.thread {
            tv.accept().use { s ->
                val i = java.io.DataInputStream(s.getInputStream().buffered()); val o = s.getOutputStream()
                fun word(b: ByteArray, at: Int) = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(at)
                fun send(c: String, a: Int, b: Int, d: ByteArray = ByteArray(0)) { val k = java.nio.ByteBuffer.wrap(c.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(); o.write(java.nio.ByteBuffer.allocate(24 + d.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(k).putInt(a).putInt(b).putInt(d.size).putInt(0).putInt(k.inv()).put(d).array()); o.flush() }
                try { while (true) {
                    val h = ByteArray(24).also(i::readFully); val d = ByteArray(word(h, 12)).also(i::readFully); val local = word(h, 4)
                    when (String(h, 0, 4)) {
                        "CNXN" -> send("CNXN", 1, 262144, "device::".toByteArray())
                        "OPEN" -> { asked = String(d).trimEnd('\u0000'); send("OKAY", 9, local) }
                        "WRTE" -> { got.write(d); send("OKAY", 9, local); if (got.size() >= 150_000) { send("WRTE", 9, local, "Success\n".toByteArray()) } }
                        "OKAY" -> if (got.size() >= 150_000) send("CLSE", 9, local)
                        "CLSE" -> return@thread
                    }
                } } catch (_: java.io.EOFException) {}
            }
        }
        assertEquals("Success", Adb(FileStore(null), tv.localPort).install("127.0.0.1", app))
        t.join(5000)
        assertEquals("exec:cmd package install -r -S 150000", asked); org.junit.Assert.assertArrayEquals(app.readBytes(), got.toByteArray())
    }

    @Test fun scheduledScenarioKeepsItsOwnDelays() {
        catalog.saveScenarios(JSONArray("""[{"name":"Bonne nuit","steps":"volume à 10, éteins dans 30 minutes"}]"""))
        assertEquals("C'est noté pour 23h00 : Bonne nuit.", local.schedule(time + 150 * 60_000L, "Bonne nuit"))
        val planned = timers.all.single()
        time = planned.at
        assertEquals("Bonne nuit", timers.due().single().command)
        local.run("Bonne nuit")
        assertEquals(10 * 50 / 100, remote.state.volume) // at once
        assertEquals(listOf(time + 30 * 60_000L), timers.all.map { it.at }) // the switch-off, half an hour later
    }

    @Test fun appsAreClosedOnlyWhenTheyCanBeReopened() {
        val asked = ArrayList<String>()
        val adb = AdbTools({ asked += it; when {
            "query-activities" in it -> "  com.netflix.ninja/.MainActivity\n"
            "media_session" in it -> "  x\n      package=com.netflix.ninja\n      state=PlaybackState {state=2, position=0}\n      metadata: size=5, description=Un film, null, null\n"
            else -> ""
        } }, sleep = {})
        adb.close("com.netflix.ninja")
        assertEquals("am force-stop 'com.netflix.ninja'", asked.last())
        try { adb.close("com.android.systemui"); fail() } catch (_: TvException) {}
        assertFalse(asked.any { "systemui" in it })
        assertEquals("Un film", adb.nowPlaying("com.netflix.ninja")!!.getString("title"))
        assertNull(adb.nowPlaying("com.spotify.tv.android"))
    }

    @Test fun versionsAreComparedByNumber() {
        assertTrue(isNewer("1.10", "1.9"))
        assertTrue(isNewer("2.0", "1.20.1"))
        assertTrue(isNewer("1.17.1", "1.17"))
        assertFalse(isNewer("1.17", "1.17"))
        assertFalse(isNewer("1.9", "1.10"))
    }

    /** The evening wake-up comes back every day at 8:30 pm, only once, and gives way to an earlier order. */
    @Test fun eveningAlarmComesOnceADay() {
        val store = FileStore(null)
        val at = ArrayList<Long?>()
        var now = Guide.time("20261228120000")
        val app = AppController(store, "test", alarm = { at += it }, now = { now })
        app.start()
        assertEquals("premier soir", Guide.time("20261228193000"), at.last())
        now = Guide.time("20261228204500") // 9:45 pm: too late for tonight
        app.start()
        assertEquals(Guide.time("20261229193000"), at.last())
        store.put("ui.films", "0")
        app.start()
        assertNull(at.last())
    }

    @Test fun keptVideosFromThePhoneScreen() {
        val app = AppController(FileStore(null), "test")
        fun ask(method: String, args: JSONObject = JSONObject()): Pair<Boolean, Any> {
            val done = java.util.concurrent.CountDownLatch(1)
            var answer: Pair<Boolean, Any>? = null
            app.call(method, args) { ok, value -> answer = ok to value; done.countDown() }
            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            return answer!!
        }
        val link = "https://www.youtube.com/watch?v=abcdefghijk"
        assertTrue(ask("laterAdd", JSONObject().put("title", "Une vidéo").put("app", "YouTube").put("link", link)).first)
        val kept = JSONArray(ask("later").second.toString())
        assertEquals(link, kept.getJSONObject(0).getString("link"))
        ask("laterRemove", JSONObject().put("id", 99))
        assertEquals(1, JSONArray(ask("later").second.toString()).length())
        ask("laterRemove", JSONObject().put("id", kept.getJSONObject(0).getInt("id")))
        assertEquals(0, JSONArray(ask("later").second.toString()).length())
        // An empty search does not query YouTube.
        assertFalse(ask("videos", JSONObject().put("query", "  ")).first)
    }

    @Test fun lockScreenSurvivesAnUnreachableTv() {
        val app = AppController(FileStore(null), "test")
        assertTrue(app.lockWanted)
        assertFalse(app.tvOn)
        val air = app.onAir()
        assertTrue(air.title.isNotEmpty())
        assertEquals(0L, air.end)
    }

    companion object {
        /** Minimal TV guide, served locally. */
        private val xmltv: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            fun show(channel: String, start: String, stop: String, title: String, text: String = "") =
                """<programme start="$start" stop="$stop" channel="$channel"><title>$title</title><desc lang="fr">$text</desc></programme>"""
            val names = """<channel id="C1"><display-name>TF1</display-name></channel><channel id="C2"><display-name>La Chaîne Parlementaire</display-name></channel>"""
            val today = names + show("C1", "20261228190000", "20261228195500", "Le journal") + show("C1", "20261228195500", "20261228201000", "Météo") +
                show("C1", "20261228201000", "20261228225500", "Le grand film", "Un film.") + show("C2", "20261228190000", "20261228200000", "Questions au gouvernement")
            val tomorrow = names + show("C1", "20261228231000", "20261229010000", "Tard") + show("C1", "20261229201000", "20261229220000", "Demain")
            createContext("/") { x ->
                val body = when { "20261228" in x.requestURI.path -> today; "20261229" in x.requestURI.path -> tomorrow; else -> null }
                val bytes = "<?xml version='1.0' encoding='UTF-8'?><tv>$body</tv>".toByteArray()
                x.sendResponseHeaders(if (body == null) 404 else 200, bytes.size.toLong())
                x.responseBody.use { it.write(bytes) }
            }
            start()
        }
    }
}
