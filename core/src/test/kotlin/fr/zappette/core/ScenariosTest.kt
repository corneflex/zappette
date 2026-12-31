package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Scenarios on the TV alone. The lamps are in [HouseTest], which has fake ones. */
class ScenariosTest {
    private val remote = FakeRemote()
    private val store = FileStore(null)
    private val catalog = Catalog(store)
    private val radios = ArrayList<String>()
    private val actions = TvActions(remote, catalog, store, object : TvActions.Radio {
        override fun play(station: Station) { radios += station.name }
        override fun stop(): Boolean { radios += "stop"; return true }
    }, sleep = {})
    private var time = Guide.time("20261228193000")
    private val timers = Timers(store, { time }) {}
    private val local = LocalCommands(actions, catalog, Guide(store, now = { time }), timers)
    private var music: JSONObject? = null
    private val spotify = ArrayList<String>()
    private val gear = object : Scenarios.Gear {
        override val tv get() = remote.state
        override fun ready() {}
        override fun page() = "meteo"
        override fun music(a: JSONObject) = "ok".also { spotify += a.optString("uri") }
        override fun playing() = music
        override fun resume(before: JSONObject?) { spotify += if (before?.optBoolean("playing") == true) "resume" else "pause" }
    }
    private fun runner() = Scenarios(store, catalog, timers, { time }, actions, local, null, gear, sleep = {})
    private val scenarios = runner()
    private fun scenario(actions: String, name: String = "Essai") = Scenario(name, JSONArray(actions).map { Actions.check(it) })
    private fun refused(part: String, block: () -> Unit) { try { block(); fail(part) } catch (e: TvException) { assertTrue(e.message!!, part in e.message!!) } }

    @Test fun oldSentencesBecomeActions() {
        fun old(steps: String) = Actions.fromSentence(steps, catalog.channels, catalog.apps, catalog.stations).map { Actions.check(it) }
        assertEquals(listOf("Ouvrir Netflix", "Volume à 25 %", "Éteindre la TV après 2 h"), old("lance Netflix, volume à 25, éteins dans 2 heures").map { Actions.say(it) })
        assertEquals(listOf("Mettre TF1", "Afficher la page Matin", "Attendre 10 secondes"), old("mets TF1 ; affiche Matin sur la TV, attends 10 secondes").map { Actions.say(it) })
        val salon = old("tamise la lumière de Salon d'été").single()
        assertEquals("Salon d'été", salon.getString("room")); assertEquals(20, salon.getJSONObject("set").getInt("bright"))
        // Not recognised for sure: kept word for word.
        assertEquals("""{"do":"order","text":"mets le film de ce soir"}""", old("mets le film de ce soir").single().let { JSONObject().put("do", it.getString("do")).put("text", it.getString("text")).toString() })
        for (s in Catalog(FileStore(null)).scenarios) assertTrue(s.name, s.actions.none { it.getString("do") == "order" })
        // Saved, then read again: nothing moves.
        catalog.saveScenarios(JSONArray("""[{"name":"Foot","icon":"tv","color":"vert","steps":"mets TF1, volume à 22"}]"""))
        val again = Catalog(store).findScenario("foot")!!
        assertEquals(listOf("tv", "vert", "Mettre TF1", "Volume à 22 %"), listOf(again.icon, again.color) + again.actions.map { Actions.say(it) })
    }

    @Test fun badActionsAreRefused() {
        for (a in listOf("""{"do":"volume","level":101}""", """{"do":"volume"}""", """{"do":"lights","all":true}""", """{"do":"lights","set":{"on":true}}""", """{"do":"lights","all":true,"set":{"mood":"zen"}}""", """{"do":"key","key":"POWER"}""",
            """{"do":"music","uri":"https://ailleurs"}""", """{"do":"video","url":"https://ailleurs"}""", """{"do":"page","page":"../x"}""", """{"do":"power","on":false,"after":721}""", """{"do":"boum"}""", """{"do":"radio","name":"X","url":"file:///x"}"""))
            try { Actions.check(JSONObject(a)); fail(a) } catch (_: TvException) {}
        assertFalse(Actions.check(JSONObject("""{"do":"wait","seconds":5,"after":3,"intrus":1}""")).let { it.has("after") || it.has("intrus") })
    }

    @Test fun aSecondTapGivesTheTvBack() {
        actions.tune("2"); assertEquals(2, actions.lastTuned!!.number)
        scenarios.start(scenario("""[{"do":"app","name":"Netflix"},{"do":"volume","level":40},{"do":"mute","on":true},{"do":"power","on":false,"after":60}]"""))
        assertEquals("com.netflix.ninja", remote.state.app); assertEquals(20, remote.state.volume); assertTrue(remote.state.muted); assertEquals(1, timers.all.size)
        assertEquals("Essai", scenarios.active)
        // The app was closed in between: the state before is still known.
        remote.sent.clear()
        assertEquals("C'est comme avant « Essai ».", runner().undo())
        assertEquals("com.tcl.tv", remote.state.app); assertTrue(remote.sent.toString(), "N2" in remote.sent)
        assertEquals(10, remote.state.volume); assertFalse(remote.state.muted); assertTrue(timers.all.isEmpty())
        assertNull(scenarios.active); refused("Aucun scénario") { scenarios.undo() }
    }

    @Test fun onlyWhatWasTouchedIsGivenBack() {
        scenarios.start(scenario("""[{"do":"volume","level":40}]"""))
        remote.state = remote.state.copy(app = "com.netflix.ninja"); remote.sent.clear()
        scenarios.undo()
        assertEquals(List(10) { "VOLUME_DOWN" }, remote.sent); assertEquals("com.netflix.ninja", remote.state.app)
    }

    @Test fun aSleepingTvGoesBackToSleep() {
        remote.state = remote.state.copy(on = false)
        refused("en veille") { scenarios.start(scenario("""[{"do":"volume","level":40}]""")) }
        assertFalse(remote.state.on); assertNull(scenarios.active)
        scenarios.start(scenario("""[{"do":"page","page":"matin"},{"do":"volume","level":40}]"""))
        assertTrue(remote.state.on); assertEquals(20, remote.state.volume)
        scenarios.undo()
        assertFalse(remote.state.on); assertEquals(10, remote.state.volume)
        // The other way round: turned off by the scenario, back on with what was there.
        remote.state = remote.state.copy(on = true, app = Handover.PACKAGE); remote.sent.clear()
        scenarios.start(scenario("""[{"do":"power","on":false}]""")); assertFalse(remote.state.on)
        scenarios.powerChanged(); assertEquals("Essai", scenarios.active) // its own doing
        scenarios.undo(); assertTrue(remote.state.on); assertTrue(remote.sent.toString(), "zappette://tv/meteo" in remote.sent)
    }

    @Test fun theEveningMovesOn() {
        val night = scenario("""[{"do":"power","on":false}]""")
        scenarios.start(night); remote.state = remote.state.copy(on = true); scenarios.powerChanged()
        assertNull(scenarios.active) // turned on by someone: "Bonne nuit" can be used again
        scenarios.start(night); time += 6 * 3_600_000L + 1; assertNull(scenarios.active)
    }

    @Test fun delayedActionsBelongToTheirScenario() {
        val s = scenario("""[{"do":"volume","level":40},{"do":"app","name":"Netflix","after":10}]""")
        scenarios.start(s); scenarios.start(s); assertEquals(1, timers.all.size) // started twice, scheduled once
        assertTrue(timers.all.single().command.startsWith(Scenarios.LATER))
        time += 10 * 60_000L; val due = timers.due().single().command
        local.run(due)
        assertEquals("com.netflix.ninja", remote.state.app)
        assertTrue(scenarios.undo().startsWith("C'est comme avant")); assertEquals("com.tcl.tv", remote.state.app); assertEquals(10, remote.state.volume)
        // Its scenario is over: it still runs, and makes nothing active.
        local.run(due); assertNull(scenarios.active)
    }

    @Test fun musicAndRadioComeBack() {
        music = JSONObject().put("playing", true)
        actions.playRadio(catalog.stations[0]); radios.clear()
        scenarios.start(scenario("""[{"do":"music","uri":"spotify:playlist:abc","name":"Fête"},{"do":"radio","name":"${catalog.stations[1].name}"}]"""))
        scenarios.undo()
        assertEquals(catalog.stations[0].name, radios.last()); assertEquals(listOf("spotify:playlist:abc", "resume"), spotify)
        spotify.clear(); music = JSONObject().put("playing", false)
        scenarios.start(scenario("""[{"do":"music","uri":"spotify:playlist:abc"}]""")); scenarios.undo()
        assertEquals("pause", spotify.last())
    }

    @Test fun voiceStartsAndUndoes() {
        catalog.saveScenarios(JSONArray("""[{"name":"Foot","actions":[{"do":"volume","level":40},{"do":"order","text":"lance le scénario Foot"}]}]"""))
        // A scenario cannot start another one, nor itself.
        assertEquals(2, local.run("lance le scénario foot")!!.size); assertEquals("Foot", scenarios.active)
        local.run("foot"); assertEquals("Foot", scenarios.active) // by voice, never a toggle
        assertTrue(local.understands("remets comme avant")); local.run("annule le scénario")
        assertEquals(10, remote.state.volume); assertNull(scenarios.active)
    }

    @Test fun claudesAnswerIsCheckedAgainstWhatExists() {
        val asked = ArrayList<String>()
        val composer = Composer(catalog, House(FileStore(null), emptyList())) { q -> asked += q; JSONObject().put("playlists", JSONArray("""[{"uri":"spotify:playlist:xyz","title":"Jazz du soir"}]""")) }
        val r = composer.read("""Voici : {"scenario":{"name":"Soirée jazz","icon":"licorne","color":"mauve","actions":[
            {"do":"music","query":"jazz calme","on":"tv"},{"do":"app","name":"netflix"},{"do":"app","name":"Inconnue"},{"do":"channel","name":"arte"},{"do":"volume","level":400},
            {"do":"lights","all":true,"set":{"on":false}},{"do":"video","url":"https://ailleurs","query":"feu de cheminée"}]},"note":"Du jazz."}""")
        val s = r.getJSONObject("scenario"); val list = s.getJSONArray("actions").map { it }
        assertEquals(listOf("music", "app", "channel", "video"), list.map { it.getString("do") })
        assertEquals("Jazz du soir", list[0].getString("name")); assertEquals("com.netflix.ninja", list[1].getString("pkg")); assertEquals(7, list[2].getInt("number")); assertFalse(list[3].has("url"))
        assertEquals("", s.getString("icon")); assertEquals("mauve", s.getString("color")); assertEquals(3, r.getJSONArray("problems").length()); assertEquals(listOf("jazz calme"), asked)
        refused("lisible") { composer.read("Je ne peux pas.") }; refused("Pas de lumière") { composer.read("""{"note":"Pas de lumière ici."}""") }
        refused("Aucune étape") { composer.read("""{"scenario":{"name":"x","actions":[{"do":"app","name":"Inconnue"}]}}""") }
        val question = composer.question("plus calme", s)
        assertTrue("Netflix" in question && "Jazz du soir" in question && "plus calme" in question)
    }
}
