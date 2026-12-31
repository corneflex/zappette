package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Une fausse TV avec un lecteur OQEE, des menus et une fiche Google TV, commandée par les mêmes lignes adb que la vraie. */
private class FakeTv {
    val sent = ArrayList<String>()
    var window = PLAYER
    var playing = true
    var controls = false
    var focus = 2
    var bar = false
    var panel = ""
    var cursor = 23 * 3600 + 59 * 60 + 50 // minuit approche
    var preview: Int? = null
    var step = 10
    var floor = -100_000
    var version = "3.21.0"
    var tab = "Pour vous"
    var field = "ancien"
    var offers = listOf("Netflix, Regarder", "Louer à partir de 3,99 €")
    var offerShown = false
    var offerFocus = 0
    var netflixOpens = true
    var swallow = false

    private val buttons = listOf("Reprendre du début", "Reculer de 10 secondes", "", "Avancer de 10 secondes", "Revenir au direct")
    private fun node(label: String, x: Int, y: Int, focused: Boolean = false, id: String = "") =
        "<node text=\"$label\" resource-id=\"$id\" content-desc=\"\" clickable=\"true\" enabled=\"true\" focused=\"$focused\" bounds=\"[$x,$y][${x + 100},${y + 40}]\" />"
    private fun time(s: Int) = Math.floorMod(s, 86400).let { "%02dh%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) }

    fun nodes(): List<String> = when {
        window == PLAYER && panel.isNotEmpty() -> listOf(node("Audio", 0, 0), node("Sous-titres", 0, 50), node("Français", 0, 100, true), node("Version originale", 0, 150))
        window == PLAYER && controls -> buttons.mapIndexed { i, b -> node(b.ifEmpty { if (playing) "Mettre en pause" else "Reprendre la lecture" }, i * 200, 500, !bar && focus == i) } +
            node("Langues et sous-titres", 1200, 500) + node("Barre de temps", 0, 600, bar) + node(time(preview ?: cursor), 500, 700) + node("21h00", 0, 700) + node("1h30", 900, 700)
        window == MENU -> listOf("Pour vous", "Cha&amp;#238;nes", "Replay", "Ma liste").mapIndexed { i, m -> node("Menu: $m", i * 200, 0) } + node("Recherche", 1500, 0) +
            (if (tab == "Recherche") listOf(node(field, 100, 300, true, "net.oqee:id/searchInputText")) else listOf(node("$tab contenu", 100, 300, true)))
        window == ENTITY -> listOf(node("Intouchables", 0, 0), node("Synopsis", 0, 400, !offerShown)) + if (offerShown) offers.mapIndexed { i, o -> node(o, i * 300, 200, offerFocus == i) } else emptyList()
        else -> emptyList()
    }

    private fun key(k: String) {
        when (k) {
            "KEYCODE_MEDIA_PLAY" -> playing = true
            "KEYCODE_MEDIA_PAUSE" -> playing = false
        }
        val code = k.toIntOrNull() ?: return
        if (window == ENTITY) return when (code) {
            19 -> offerShown = true
            21 -> offerFocus = maxOf(0, offerFocus - 1)
            22 -> offerFocus = minOf(offers.size - 1, offerFocus + 1)
            23 -> if (netflixOpens) window = "com.netflix.ninja/.MainActivity" else Unit
            else -> Unit
        }
        if (window != PLAYER) return
        when (code) {
            4 -> if (panel.isNotEmpty()) panel = "" else if (controls) { controls = false; bar = false; preview = null } else window = "launcher/.Home"
            19 -> bar = false
            20 -> if (controls) bar = true
            21, 22 -> if (bar) preview = maxOf(floor, (preview ?: cursor) + if (code == 22) step else -step) else if (controls) focus = (focus + if (code == 22) 1 else -1).coerceIn(0, 4)
            23 -> when {
                !controls -> { controls = true; bar = false; focus = 2 }
                bar -> { cursor = preview ?: cursor; preview = null; bar = false }
                focus == 4 -> sent += "DIRECT"
                else -> Unit
            }
        }
    }

    private fun tap(x: Int, y: Int) {
        if (window == PLAYER && controls && y in 500..540) when (x / 200) { 0 -> sent += "DEBUT"; 6 -> panel = "langues" }
        if (window == MENU && y in 0..40) tab = if (x >= 1500) "Recherche" else listOf("Pour vous", "Chaînes", "Replay", "Ma liste")[x / 200]
    }

    fun shell(command: String): String {
        sent += command
        val focusLine = "  mCurrentFocus=Window{1 u0 $window}\n"
        return when {
            "uiautomator" in command -> focusLine + "<hierarchy>" + nodes().joinToString("") + "</hierarchy>"
            "mCurrentFocus" in command -> focusLine
            command.startsWith("input keyevent ") -> { command.removePrefix("input keyevent ").split(' ').forEach(::key); "" }
            command.startsWith("input tap ") -> { if (!swallow) command.split(' ').let { tap(it[2].toInt(), it[3].toInt()) }; "" }
            command.startsWith("input text ") -> { field = command.removePrefix("input text ").trim('\'').replace("%s", " ").map { mapOf('q' to 'a', 'a' to 'q', 'z' to 'w', 'w' to 'z', ';' to 'm')[it] ?: it }.joinToString(""); "" }
            "SearchActivityTrampoline" in command -> { window = ENTITY; "Starting" }
            "oq.ee/home" in command -> { window = MENU; "Starting" }
            "versionName" in command -> "    versionName=$version"
            "dumpsys audio" in command -> "package:net.oqee.androidtv.store uid:10123\npackage:com.netflix.ninja uid:10124\n" +
                "  AudioPlaybackConfiguration piid:7 type:android.media.AudioTrack u/pid:10123/4202 state:${if (playing) "started" else "paused"} attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE"
            else -> ""
        }
    }

    companion object {
        const val PLAYER = "net.oqee.androidtv.store/net.oqee.androidtv.ui.player.PlayerActivity"
        const val MENU = "net.oqee.androidtv.store/net.oqee.androidtv.ui.main.RealMainActivity"
        const val ENTITY = "com.google.android.apps.tv.launcherx/com.google.EntityActivity"
    }
}

class SkillsTest {
    private val tv = FakeTv()
    private val links = ArrayList<String>()
    private val store = FileStore(null)
    private val tools = AdbTools(tv::shell, {}, Later(store), Lookup { YOUTUBE }, { links += it; "Lien ouvert." })
    private fun run(name: String, arguments: String = "{}") = tools.all.first { it.name == name }.run(JSONObject(arguments))
    private fun fails(block: () -> Unit) = try { block(); fail("aurait dû échouer"); "" } catch (e: TvException) { e.message!! }
    private val keys get() = tv.sent.filter { it.startsWith("input keyevent") }

    @Test fun seekIsMeasuredThenCommittedOnce() {
        assertEquals("Reculé de 2 min.", run("tv_seek", """{"seconds":-120}"""))
        assertEquals(23 * 3600 + 57 * 60 + 50, tv.cursor)
        assertTrue(tv.playing)
        // Deux OK seulement : l'un ouvre les commandes, l'autre valide.
        assertEquals(2, keys.count { it == "input keyevent 23" })
    }

    @Test fun seekCrossesMidnight() {
        assertEquals("Avancé de 5 min.", run("tv_seek", """{"seconds":300}"""))
        assertEquals(24 * 3600 + 4 * 60 + 50, tv.cursor)
    }

    @Test fun seekStopsAtTheEndOfTheBar() {
        tv.floor = tv.cursor - 60
        val said = run("tv_seek", """{"seconds":-600}""")
        assertTrue(said, said.startsWith("Reculé de 1 min :"))
        assertEquals(tv.floor, tv.cursor)
    }

    @Test fun seekKeepsAPausedProgrammePaused() {
        tv.playing = false
        run("tv_seek", """{"seconds":-60}""")
        assertFalse(tv.playing)
    }

    @Test fun seekThatCannotAimCancelsWithoutLeavingOqee() {
        tv.step = 700
        val before = tv.cursor
        assertTrue("rien n'a été validé" in fails { run("tv_seek", """{"seconds":-60}""") })
        assertEquals(before, tv.cursor)
        assertEquals(FakeTv.PLAYER, tv.window)
        assertTrue(tv.playing)
    }

    @Test fun liveIsReachedFromAnyButton() {
        run("tv_oqee_player", """{"action":"live"}""")
        assertEquals("DIRECT", tv.sent.last())
        for (from in 0..4) { tv.controls = true; tv.focus = from; tv.sent.clear(); run("tv_oqee_player", """{"action":"live"}"""); assertEquals("DIRECT", tv.sent.last()) }
        tv.bar = true
        tv.focus = 2
        run("tv_oqee_player", """{"action":"live"}""")
        assertEquals("DIRECT", tv.sent.last())
        tv.version = "4.0"
        assertTrue("4.0" in fails { run("tv_oqee_player", """{"action":"live"}""") })
    }

    @Test fun restartPlaysAgain() {
        assertEquals("Programme repris du début.", run("tv_oqee_player", """{"action":"restart"}"""))
        assertTrue("DEBUT" in tv.sent)
        assertTrue(tv.playing)
    }

    @Test fun languagesAreListedAndAnOpenPanelStopsTheRest() {
        assertTrue("Version originale" in run("tv_oqee_player", """{"action":"languages"}"""))
        assertTrue(tv.playing)
        assertTrue("panneau" in fails { run("tv_seek", """{"seconds":-60}""") })
        assertEquals("langues", tv.panel)
    }

    @Test fun playerNeedsAVideo() {
        tv.window = FakeTv.MENU
        assertTrue("Aucune vidéo" in fails { run("tv_oqee_player", """{"action":"restart"}""") })
        assertTrue(keys.isEmpty())
    }

    @Test fun menusOpenFromThePlayer() {
        assertTrue("Replay contenu" in run("tv_oqee_menu", """{"page":"replay"}"""))
        assertTrue("Chaînes contenu" in run("tv_oqee_menu", """{"page":"channels"}""")) // libellé échappé deux fois
    }

    @Test fun oqeeSearchTypesOnAFrenchKeyboard() {
        val said = run("tv_search", """{"app":"oqee","query":"C'est à Wimbledon, là-bas"}""")
        assertTrue(said, "c est a wimbledon la bas" in said)
        assertTrue(tv.sent.any { it == "input text 'c%sest%sq%szi;bledon%slq%sbqs'" })
        assertTrue(keys.any { it == "input keyevent " + List(6) { "67" }.joinToString(" ") })
    }

    @Test fun titleStartsOnlyThroughWatch() {
        val said = run("tv_watch", """{"title":"Intouchables","provider":"netflix"}""")
        assertTrue(said, said.startsWith("Netflix s'est ouvert"))
        assertEquals("input keyevent 23", keys.last())
    }

    @Test fun rentalsAreNeverPressed() {
        tv.offers = listOf("Louer à partir de 3,99 €", "Prime Video, Louer 3,99 €")
        assertTrue("louer" in fails { run("tv_watch", """{"title":"Intouchables"}""") })
        assertFalse("input keyevent 23" in keys)
        tv.offers = listOf("Louer 3,99 €", "Disney+, Regarder")
        assertTrue("Disney+" in fails { run("tv_watch", """{"title":"X","provider":"Netflix"}""") })
        assertFalse("input keyevent 23" in keys)
        // Le bon bouton n'est pas le premier : on y va avec les flèches.
        run("tv_watch", """{"title":"X","provider":"Disney"}""")
        assertEquals(1, tv.offerFocus)
    }

    @Test fun okIsNotRepeatedWhenNothingOpens() {
        tv.netflixOpens = false
        assertTrue("avant de recommencer" in fails { run("tv_watch", """{"title":"Intouchables"}""") })
        assertEquals(1, keys.count { it == "input keyevent 23" })
    }

    @Test fun ignoredTapIsReportedNotRepeated() {
        tv.controls = true
        tv.swallow = true
        val said = run("tv_select", """{"label":"Reprendre du début"}""")
        assertTrue(said, "n'a pas changé" in said)
        assertEquals(1, tv.sent.count { it.startsWith("input tap") })
        assertFalse("input keyevent 23" in keys)
    }

    @Test fun passwordsAreNeverRead() {
        val s = Screen.parse("<hierarchy><node text=\"1234\" password=\"true\" bounds=\"[0,0][9,9]\"><node text=\"a\" checkable=\"true\" checked=\"true\" bounds=\"[0,0][9,9]\"/></node></hierarchy>")
        assertEquals(listOf("a [coché]"), s.labels.map(s::describe))
        assertTrue(Screen.same("a [coché]", "A"))
        assertTrue(Screen.same("12\u00A0options", "12 options"))
        assertFalse(Screen.same("+", "−"))
    }

    @Test fun laterKeepsTitlesAndNeverInventsLinks() {
        assertTrue("n'annonce pas" in fails { run("tv_later", """{"action":"save"}""") })
        run("tv_later", """{"action":"save","title":"Dune"}""")
        run("tv_later", """{"action":"save","title":"Dune 2","url":"https://www.netflix.com/title/1"}""")
        assertTrue("déjà" in run("tv_later", """{"action":"save","title":"dune"}"""))
        assertEquals(2, JSONArray(run("tv_later", """{"action":"list"}""")).length())
        run("tv_later", """{"action":"open","item":"Dune 2"}""")
        assertEquals(listOf("https://www.netflix.com/title/1"), links)
        assertTrue("dans OQEE" in run("tv_later", """{"action":"open","item":"dune"}"""))
        run("tv_later", """{"action":"remove","item":"Dune 2"}""")
        assertTrue("Rien de gardé" in fails { run("tv_later", """{"action":"open","item":"Dune 2"}""") })
        fails { run("tv_later", """{"action":"save","title":"x","url":"javascript:alert(1)"}""") }
    }

    @Test fun youtubeResultsAndQueues() {
        val found = JSONArray(run("tv_youtube", """{"query":"titanium"}"""))
        assertEquals(1, found.length())
        assertEquals("JRfuAukYTKg", found.getJSONObject(0).getString("id"))
        assertEquals("Titanium { live }", found.getJSONObject(0).getString("title"))
        run("tv_youtube", """{"ids":"JRfuAukYTKg, abcdefghijk"}""")
        assertEquals("https://www.youtube.com/watch_videos?video_ids=JRfuAukYTKg,abcdefghijk", links.last())
        fails { run("tv_youtube", """{"ids":"trop court"}""") }
    }

    @Test fun unknownRadiosComeFromTheDirectory() {
        val lookup = Lookup { """[{"name":"TSF Jazz US","url_resolved":"http://us/a","codec":"MP3","countrycode":"US"},{"name":"TSF Jazz","url_resolved":"https://fr/tsf.mp3","codec":"MP3","countrycode":"FR"},{"name":"TSF Jazz","url_resolved":"https://fr/x","codec":"UNKNOWN","countrycode":"FR"}]""" }
        assertEquals("https://fr/tsf.mp3", lookup.station("tsf jazz")!!.url)
        assertNull(Lookup { throw java.io.IOException() }.station("x"))
    }

    @Test fun ordersReachThePlayerWithoutAnyAi() {
        val asked = ArrayList<String>()
        val remote = object : TvRemote { override val state = TvState(); override fun press(key: TvKey, press: Press) {}; override fun type(text: String) {}; override fun open(link: String) {} }
        val catalog = Catalog(store)
        val radio = object : TvActions.Radio { override fun play(station: Station) {}; override fun stop() = false }
        val guide = Guide(store)
        val local = LocalCommands(
            TvActions(remote, catalog, store, radio, {}), catalog, guide, Timers(store, guide.now) {},
            { a, q -> asked += "cherche $a $q"; "ok" }, { t, p -> asked += "lance $t/$p"; "ok" }, { a, s -> asked += "$a $s"; "ok" },
        )
        for (order in listOf("Reprends l'émission du début", "reviens au direct", "recule de 2 minutes", "avance de 30 secondes", "avance d'une heure", "mets Lupin sur Netflix", "cherche Lupin sur Netflix",
            "mets The Mandalorian sur Disney+", "cherche Koh-Lanta sur OQEE")) assertNotNull(order, local.run(order))
        assertEquals(listOf("restart 0", "live 0", "seek -120", "seek 30", "seek 3600", "lance lupin/netflix", "cherche google lupin", "lance the mandalorian/disney+", "cherche oqee koh-lanta"), asked)
    }

    @Test fun peopleReadSentencesNotScreens() {
        assertEquals("« A » activé.", brief("« A » activé. Écran affiché ensuite : {\"labels\":[]}"))
        assertEquals("OQEE, Replay.", brief("OQEE, Replay : a | b"))
        assertEquals("", brief("[{\"id\":1}]"))
        assertEquals("Reculé de 2 min.", brief("Reculé de 2 min."))
    }

    @Test fun picturesTravelAsImages() {
        val catalog = Catalog(store)
        val image = Tool("tv_screenshot", "", "", JSONObject(), readOnly = true, needsTv = false) { Tools.IMAGE + "AAAA" }
        val remote = object : TvRemote { override val state = TvState(); override fun press(key: TvKey, press: Press) {}; override fun type(text: String) {}; override fun open(link: String) {} }
        val actions = TvActions(remote, catalog, store, object : TvActions.Radio { override fun play(station: Station) {}; override fun stop() = false }, {})
        val guide = Guide(store)
        val timers = Timers(store, guide.now) {}
        val mcp = Mcp(Tools(actions, catalog, guide, timers, LocalCommands(actions, catalog, guide, timers), { remote.state }, {}, listOf(image)), "test")
        val content = mcp.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"tv_screenshot"}}""").body!!.getJSONObject("result").getJSONArray("content").getJSONObject(0)
        assertEquals("image", content.getString("type"))
        assertEquals("AAAA", content.getString("data"))
    }

    private companion object {
        const val YOUTUBE = """<script>var ytInitialData = {"a":[{"videoRenderer":{"videoId":"JRfuAukYTKg","title":{"runs":[{"text":"Titanium "},{"text":"{ live }"}]},"ownerText":{"runs":[{"text":"David Guetta"}]},"lengthText":{"simpleText":"4:06"}}},{"adRenderer":{"videoId":"x"}}]};</script>"""
    }
}
