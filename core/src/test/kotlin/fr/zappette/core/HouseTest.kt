package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Requires tools/fake_tuya.py and the tinytuya library; without it, these tests are skipped. */
class HouseTest {
    private val log = File.createTempFile("tuya", ".log")
    private val process: Process? = start()
    private val store = FileStore(null)
    private var time = System.currentTimeMillis()
    private val house = house()

    private fun house(quiet: Boolean = false) = House(store, listOf("http://127.0.0.1:$PORT"), neighbours = { if (quiet) (11..15).map { "127.0.0.$it" } else emptyList() }, now = { time })
    private fun start(vararg more: String): Process? {
        if (ProcessBuilder("python3", "-c", "import tinytuya").start().waitFor() != 0) return null
        log.writeText("")
        val p = ProcessBuilder("python3", "tools/fake_tuya.py", "$PORT", log.path, *more).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
        for (i in 1..100) { if ("prêt" in log.readText()) break; Thread.sleep(50) }
        return p
    }
    @Before fun ready() = assumeTrue(process != null)
    @After fun stop() { process?.destroyForcibly()?.waitFor(); log.delete() }

    private fun lines(via: String) = log.readLines().map { JSONArray(it) }.filter { it.getString(0) == via }
    private fun last(name: String, via: String = "wifi"): JSONObject = lines(via).last { it.getString(1) == name }.getJSONObject(2)
    private fun device(name: String, h: House = house) = h.json().getJSONArray("devices").map { it }.first { it.getString("name") == name }
    private fun say(text: String, h: House = house) = h.command(LocalCommands.plain(text))?.invoke()
    private fun rooms() { for ((n, r) in listOf("Plafonnier" to "Salon", "Ruban télé" to "Salon", "Prise sapin" to "Salon", "Lampe de lecture" to "Chambre")) device(n).let { house.rename(it.getString("id"), n, r, it.getBoolean("light")) } }

    @Test fun `mauvais codes et liste`() {
        try { house.connect("accessidfake12345678", "f".repeat(32)); fail() } catch (e: TvException) { assertTrue(e.message!!, "Access Secret" in e.message!!) }
        try { house.connect("inconnu1234567890", SECRET); fail() } catch (e: TvException) { assertTrue(e.message!!, "Access ID" in e.message!!) }
        assertFalse(house.ready)
        assertEquals("6 appareils trouvés.", house.connect(" $ID ", SECRET))
        assertEquals(1, house.json().getInt("others")) // the heating stays out of reach
        assertFalse("clef01" in house.json().toString())
        assertFalse(device("Prise sapin").getBoolean("light"))
        assertTrue(House(store).ready) // found again at the next launch
        assertFalse(SECRET in house.share().toString())
    }

    @Test fun `interrupteurs muraux`() {
        process!!.destroyForcibly().waitFor()
        val walls = start("--murs")!!
        try {
            assertEquals("8 appareils trouvés.", house.connect(ID, SECRET).also { house.refresh() })
            assertEquals(1, house.json().getInt("buttons")); assertEquals(2, house.json().getInt("others"))
            // One item per button, with its Smart Life name if it has one.
            val hall = device("Couloir"); val second = device("Interrupteur entrée 2"); val wall = device("Interrupteur salon")
            assertFalse(hall.getBoolean("on")); assertTrue(second.getBoolean("on")); assertTrue(hall.getBoolean("light") && hall.getBoolean("wall")); assertEquals("wifi", hall.getString("via"))
            say("allume le couloir")
            assertEquals("{\"switch_1\":true}", last("Interrupteur entrée").toString()); assertTrue(device("Interrupteur entrée 2").getBoolean("on"))
            house.rename(second.getString("id"), "Escalier", "Entrée", true)
            say("éteins l'entrée"); assertEquals("{\"switch_2\":false}", last("Interrupteur entrée").toString()); assertTrue(device("Couloir").getBoolean("on"))
            assertEquals(listOf("Couloir", "Escalier", "Interrupteur salon"), House(store).json().getJSONArray("devices").map { it }.filter { it.getBoolean("wall") }.map { it.getString("name") })

            // It powers the ceiling light: the room turns off without cutting its power.
            val lamp = device("Plafonnier").getString("id")
            house.rename(lamp, "Plafonnier", "Salon", true)
            house.rename(wall.getString("id"), "Interrupteur salon", "Salon", true, listOf(lamp))
            assertFalse(device("Interrupteur salon").getBoolean("light"))
            say("éteins le salon"); assertFalse(device("Plafonnier").getBoolean("on")); assertTrue(device("Interrupteur salon").getBoolean("on")); assertFalse(device("Plafonnier").getBoolean("cut"))
            // Off, it turns the lamp off; turning the lamp on first gives it power back, then waits for it to start.
            say("allume le plafonnier"); say("éteins l'interrupteur du salon")
            assertTrue(device("Plafonnier").getBoolean("cut")); assertFalse(device("Plafonnier").getBoolean("on"))
            house.refresh(); assertTrue(device("Plafonnier").getBoolean("cut"))
            say("éteins le plafonnier"); assertTrue(device("Plafonnier").getBoolean("cut"))
            say("mets le salon à 40 %")
            assertTrue(last("Interrupteur salon").getBoolean("switch_1")); assertEquals(40, device("Plafonnier").getInt("bright")); assertFalse(device("Plafonnier").getBoolean("cut")); assertEquals("wifi", device("Plafonnier").getString("via"))
            // A press on the wall switch, which Zappette did not see.
            TuyaLink("127.0.0.19", wall.getString("id"), "clef09#\$xxxxxxxxx".take(16), "3.4", 6668).use { it.set(JSONObject().put("1", false)) }
            say("allume le plafonnier"); assertTrue(device("Interrupteur salon").getBoolean("on")); assertTrue(device("Plafonnier").getBoolean("on"))
            assertTrue(house.status().toString(), "\"controls\":[\"Plafonnier\"]" in house.status().toString())
        } finally { walls.destroyForcibly().waitFor() }
    }

    @Test fun `chaque version du protocole`() {
        house.connect(ID, SECRET)
        house.refresh()
        for (n in listOf("Plafonnier", "Lampe de lecture", "Ruban télé", "Vieille ampoule", "Prise sapin")) assertEquals(n, "wifi", device(n).getString("via"))
        assertEquals("cloud", device("Veilleuse Zigbee").getString("via"))
        assertEquals(80, device("Plafonnier").getInt("bright"))
        assertEquals(30, device("Plafonnier").getInt("warmth"))
        assertTrue(device("Ruban télé").getBoolean("coloured")); assertEquals(225, device("Ruban télé").getInt("hue")); assertEquals(100, device("Ruban télé").getInt("bright"))
        assertFalse(device("Vieille ampoule").getBoolean("on")); assertEquals(51, device("Vieille ampoule").getInt("bright"))

        house.set(device("Plafonnier").getString("id"), JSONObject().put("bright", 1))
        assertEquals(10, last("Plafonnier").getInt("bright_value_v2")); assertTrue(last("Plafonnier").getBoolean("switch_led"))
        house.set(device("Lampe de lecture").getString("id"), JSONObject().put("hue", 120).put("saturation", 100))
        assertEquals("007803e80320", last("Lampe de lecture").getString("colour_data_v2")); assertEquals("colour", last("Lampe de lecture").getString("work_mode"))
        house.set(device("Ruban télé").getString("id"), JSONObject().put("warmth", 0))
        assertEquals("white", last("Ruban télé").getString("work_mode")); assertEquals(0, last("Ruban télé").getInt("temp_value_v2"))
        house.set(device("Vieille ampoule").getString("id"), JSONObject().put("hue", 0).put("bright", 100))
        assertEquals("ff00000000ffff", last("Vieille ampoule").getString("colour_data"))
        house.set(device("Prise sapin").getString("id"), JSONObject().put("on", false))
        assertFalse(last("Prise sapin").getBoolean("switch_1"))
        house.set(device("Veilleuse Zigbee").getString("id"), JSONObject().put("bright", 100))
        assertEquals(1000, last("Veilleuse Zigbee", "internet").getInt("bright_value_v2"))
        assertTrue(device("Lampe de lecture").getBoolean("coloured")); assertFalse(device("Ruban télé").getBoolean("coloured"))
    }

    @Test fun `sans annonces, puis avec une clé changée`() {
        process!!.destroyForcibly().waitFor()
        val other = start("--muet")!!
        try {
            val h = house(quiet = true)
            h.connect(ID, SECRET)
            h.refresh()
            for (n in listOf("Plafonnier", "Lampe de lecture", "Ruban télé", "Vieille ampoule")) assertEquals(n, "wifi", device(n, h).getString("via"))
            // Mac side: same devices, without a Tuya account to take over.
            val shared = h.share()
            shared.getJSONArray("devices").map { it }.filter { it.getString("name") in listOf("Lampe de lecture", "Ruban télé") }.forEach { it.put("key", "0123456789abcdef") }
            val mac = House(FileStore(null), emptyList(), neighbours = { emptyList() })
            mac.adopt(shared)
            mac.set(device("Plafonnier", mac).getString("id"), JSONObject().put("on", false))
            assertFalse(last("Plafonnier").getBoolean("switch_led"))
            for (n in listOf("Lampe de lecture", "Ruban télé")) try { mac.set(device(n, mac).getString("id"), JSONObject().put("on", false)); fail(n) } catch (e: TvException) { assertTrue(e.message!!, "clé" in e.message!!) }
            mac.adopt(JSONObject().put("devices", JSONArray()).put("labels", JSONObject()))
            assertFalse(mac.ready)
        } finally { other.destroyForcibly().waitFor() }
    }

    @Test fun `ordres en français`() {
        assertNull(house.command("eteins")); assertNull(house.command("eteins la tele"))
        try { say("allume la lumière"); fail() } catch (e: TvException) { assertTrue("reliée" in e.message!!) }
        house.connect(ID, SECRET); rooms(); house.refresh()
        assertEquals("2 lumières : éteint.", say("Éteins le salon"))
        assertFalse(last("Ruban télé").getBoolean("switch_led")); assertTrue(lines("wifi").none { it.getString(1) == "Prise sapin" })
        assertEquals("Lampe de lecture : 30 %.", say("mets la lampe de lecture à 30 %"))
        assertEquals("Lampe de lecture : bleu.", say("lampe de lecture en bleu"))
        assertEquals("Prise sapin : éteint.", say("éteins la prise sapin"))
        assertEquals("3 lumières : allumé.", say("allume le salon et la chambre"))
        assertEquals("2 lumières : tamisé.", say("tamise la lumière du salon"))
        assertEquals(20, device("Plafonnier").getInt("bright"))
        say("monte la lumière du salon"); assertEquals(45, device("Plafonnier").getInt("bright"))
        assertEquals("5 lumières : éteint.", say("éteins toutes les lumières"))
        for (t in listOf("volume à 20", "mets arte", "éteins le garage", "baisse le son", "mets la 7", "allume la lumière et mets Arte", "pourquoi la lumière bleue", "coupe le son", "monte le volume", "quelle lumière à 30")) assertNull(t, house.command(LocalCommands.plain(t)))
        try { say("éteins la lampe du grenier"); fail() } catch (e: TvException) { assertTrue("nom" in e.message!!) }
    }

    @Test fun `ambiances et suites de couleurs`() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        // This lamp announces "bright_value" for a setting that goes up to 1000.
        house.set(device("Lampe de lecture").getString("id"), JSONObject().put("bright", 100))
        assertEquals(1000, last("Lampe de lecture").getInt("bright_value_v2")); assertEquals("white", last("Lampe de lecture").getString("work_mode"))
        // A recent lamp plays by itself.
        assertEquals("Lampe de lecture : ambiance boite de nuit.", say("mets l'ambiance boîte de nuit dans la chambre"))
        last("Lampe de lecture").let { assertEquals("scene", it.getString("work_mode")); assertTrue(it.getString("scene_data_v2"), it.getString("scene_data_v2").startsWith("07373701012c03e803e800000000")) }
        house.refresh(); assertEquals("disco", device("Lampe de lecture").getString("effect"))
        assertEquals("Lampe de lecture : ambiance normale.", say("ambiance normale dans la chambre"))
        assertEquals("", device("Lampe de lecture").getString("effect")); assertEquals(100, device("Lampe de lecture").getInt("bright")); assertFalse(device("Lampe de lecture").getBoolean("coloured"))
        // An old one is led step by step, and stops at the next setting.
        val old = device("Vieille ampoule").getString("id")
        house.set(old, JSONObject().put("mood", "disco").put("speed", 100))
        Thread.sleep(2300)
        val seen = lines("wifi").filter { it.getString(1) == "Vieille ampoule" && it.getJSONObject(2).has("colour_data") }.map { it.getJSONObject(2).getString("colour_data") }.distinct()
        assertTrue("$seen", seen.size >= 4)
        house.set(old, JSONObject().put("mood", "dim"))
        Thread.sleep(300); val count = lines("wifi").size; Thread.sleep(1200); assertEquals(count, lines("wifi").size)
        assertEquals("white", last("Vieille ampoule").getString("work_mode")); assertEquals(20, device("Vieille ampoule").getInt("bright")); assertEquals("", device("Vieille ampoule").getString("effect"))
        assertTrue(say("alterne les couleurs du salon")!!.startsWith("2 lumières : couleurs"))
        assertEquals("cycle", device("Plafonnier").getString("effect"))
        assertTrue(say("ambiance tamisée")!!.startsWith("5 lumières"))
        // A slider sends many orders: a single connection must be enough, and the last one wins.
        val id = device("Ruban télé").getString("id")
        val start = System.nanoTime(); for (n in 1..20) house.set(id, JSONObject().put("bright", n * 5))
        assertTrue("trop lent", System.nanoTime() - start < 3_000_000_000L); assertEquals(100, device("Ruban télé").getInt("bright")); assertEquals(1000, last("Ruban télé").getInt("bright_value_v2"))
        for (t in listOf("mode normal", "ambiance fête", "lumière douce au salon")) assertNotNull(t, house.command(LocalCommands.plain(t)))
        for (t in listOf("mets l'océan", "mets un film d'ambiance", "lecture", "change de chaîne")) assertNull(t, house.command(LocalCommands.plain(t)))
    }

    @Test fun cinema() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        assertTrue(house.cinema(true, "Salon").startsWith("Ambiance cinéma : 2 lumières baissées"))
        assertEquals(8, device("Plafonnier").getInt("bright")); assertEquals(8, device("Ruban télé").getInt("bright")); assertTrue(device("Ruban télé").getBoolean("coloured"))
        house.onPlayback(TvKey.PLAY_PAUSE); assertEquals(45, device("Plafonnier").getInt("bright"))
        house.onPlayback(TvKey.PLAY_PAUSE); assertEquals(8, device("Plafonnier").getInt("bright"))
        house.onPlayback(TvKey.LEFT); assertEquals(8, device("Plafonnier").getInt("bright"))
        assertEquals(80, device("Lampe de lecture").getInt("bright"))
        house.cinema(false)
        assertEquals(80, device("Plafonnier").getInt("bright")); assertEquals(100, device("Ruban télé").getInt("bright")); assertEquals(225, device("Ruban télé").getInt("hue"))
        house.cinema(true); time += 6 * 3_600_000L
        val before = lines("wifi").size
        house.onPlayback(TvKey.PAUSE); assertEquals(before, lines("wifi").size) // forgotten, the mood stops by itself
    }

    /** As the TV monitoring does, every ten seconds. */
    private fun Follow.watch(film: String, paused: Boolean?, seconds: Int) { for (n in 0 until seconds step 10) { see(film, paused); time += 10_000 } }
    private fun at(hour: Int) { time = java.util.Calendar.getInstance(Guide.PARIS).apply { set(java.util.Calendar.HOUR_OF_DAY, hour); set(java.util.Calendar.MINUTE, 0) }.timeInMillis }

    @Test fun `les lumières suivent la TV`() {
        at(21); house.connect(ID, SECRET); rooms(); house.refresh()
        val follow = Follow(store, house) { time }
        fun top() = device("Plafonnier").getInt("bright")
        follow.watch("netflix", false, 90); assertEquals(80, top()) // nothing without the person's consent
        follow.save(JSONObject().put("on", true).put("room", "Salon").put("level", 12))
        follow.watch("netflix", false, 30); follow.watch("", null, 10); follow.watch("netflix", false, 30); assertEquals(80, top()) // previews
        follow.watch("netflix", false, 30); assertEquals(12, top()); assertEquals(80, device("Lampe de lecture").getInt("bright")); assertTrue(house.filmByTv)
        follow.watch("netflix", true, 10); assertEquals(45, top())
        follow.watch("netflix", false, 10); assertEquals(12, top())
        // A Zappette key acts before the TV announces the pause.
        follow.onKey(); house.onPlayback(TvKey.PAUSE); follow.see("netflix", false); assertEquals(45, top())
        time += 10_000; follow.see("netflix", true); assertEquals(45, top()); follow.watch("netflix", false, 10); assertEquals(12, top())
        follow.watch("", null, 40); assertEquals(12, top()) // between two episodes
        follow.watch("netflix", false, 10); assertEquals(12, top())
        follow.watch("", null, 80); assertEquals(80, top()); assertFalse(house.filmOn)
        // A setting by hand during the film is respected.
        follow.watch("arte:1", null, 60); assertEquals(12, top())
        house.set(device("Plafonnier").getString("id"), JSONObject().put("bright", 60))
        follow.watch("arte:1", false, 60); follow.watch("arte:1", true, 20); assertEquals(60, top())
        follow.watch("arte:2", null, 60); assertEquals(12, top())
        follow.tvOff(); assertFalse(device("Plafonnier").getBoolean("on")); assertTrue(device("Lampe de lecture").getBoolean("on")); assertFalse(house.filmOn)
        // In broad daylight, nothing moves.
        at(15); house.set(device("Plafonnier").getString("id"), JSONObject().put("bright", 70))
        follow.watch("netflix", false, 90); assertEquals(70, top()); follow.tvOff(); assertTrue(device("Plafonnier").getBoolean("on"))
        // The mood started by the person is not stopped by the TV.
        at(22); house.cinema(true, "Salon"); follow.watch("netflix", false, 60); follow.watch("", null, 90); assertTrue(house.filmOn)
        follow.save(JSONObject().put("off", false)); follow.tvOff(); assertTrue(house.filmOn)
    }

    @Test fun `ambiances en un geste et couleurs d'un diaporama`() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        house.ambience("dim", "Salon"); assertEquals(20, device("Plafonnier").getInt("bright")); assertEquals("dim", house.lastAct); assertEquals(2, house.lit("Salon"))
        house.ambience("cinema", "Salon"); assertTrue(house.filmOn); house.ambience("cinema", "Salon"); assertFalse(house.filmOn); assertEquals(20, device("Plafonnier").getInt("bright"))
        house.tint(120, 90, 60, "Salon"); house.tint(10, 80, 60, "Salon")
        assertEquals(10, device("Ruban télé").getInt("hue")); assertTrue(device("Plafonnier").getBoolean("coloured"))
        house.untint(); assertFalse(device("Plafonnier").getBoolean("coloured")); assertEquals(20, device("Plafonnier").getInt("bright"))
        house.ambience("off", "Salon"); assertEquals(0, house.lit("Salon"))
        house.tint(200, 90, 60, "Salon"); assertTrue(device("Ruban télé").getBoolean("on")); house.untint(); assertFalse(device("Ruban télé").getBoolean("on"))
        // A setting by hand during the slideshow is not undone at the end.
        house.ambience("normal", "Salon"); house.tint(200, 90, 60, "Salon"); house.set(device("Plafonnier").getString("id"), JSONObject().put("bright", 33)); house.untint()
        assertEquals(33, device("Plafonnier").getInt("bright"))
        try { house.ambience("bidon", ""); fail() } catch (_: TvException) {}
    }

    @Test fun `une lampe suit la musique`() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        house.ambience("normal", "Salon"); val lamp = device("Plafonnier").getString("id"); house.set(lamp, JSONObject().put("bright", 40))
        assertTrue(house.followers().map { it.getString("name") }.toString(), "Plafonnier" in house.followers().map { it.getString("name") })
        assertFalse(house.glows); house.unglow() // with nothing to give back
        assertTrue(house.one(lamp, 120, 80, 60, fresh = true) >= 0); assertTrue(house.glows)
        assertTrue(house.one(lamp, 200, 80, 60) >= 0); assertEquals(200, device("Plafonnier").getInt("hue"))
        house.unglow(); assertFalse(house.glows); assertFalse(device("Plafonnier").getBoolean("coloured")); assertEquals(40, device("Plafonnier").getInt("bright"))
        // Taken over by hand: it no longer follows, and the chosen state stays.
        house.one(lamp, 120, 80, 60, fresh = true); house.set(lamp, JSONObject().put("bright", 33)); assertFalse(house.glows)
        assertEquals(-1, house.one(lamp, 10, 80, 60)); house.unglow(); assertEquals(33, device("Plafonnier").getInt("bright"))
        // Changed by another app, without going through here.
        assertTrue(house.one(lamp, 120, 80, 60, fresh = true) >= 0); val far = house(); far.adopt(house.share()); far.refresh(); far.set(lamp, JSONObject().put("on", false))
        // The other device may hold the lamp for a moment: it is retried a little later.
        var said = House.MUTE; for (n in 1..5) { said = house.one(lamp, 10, 80, 60); if (said != House.MUTE) break; Thread.sleep(2100) }
        assertEquals(House.LEFT, said); house.refresh(); assertFalse(device("Plafonnier").getBoolean("on"))
        // Off, it only turns on if it has just been chosen, and turns off at the end.
        assertEquals(-1, house.one(lamp, 10, 80, 60, fresh = true)); assertTrue(house.one(lamp, 10, 80, 60, light = true) >= 0); assertTrue(device("Plafonnier").getBoolean("on"))
        house.unglow(); assertFalse(device("Plafonnier").getBoolean("on"))
        // The film evening comes first, and gives back the real previous colour.
        house.set(lamp, JSONObject().put("white", true).put("bright", 50)); house.one(lamp, 120, 80, 60, fresh = true); house.cinema(true, "Salon"); assertFalse(house.glows); assertEquals(-1, house.one(lamp, 10, 80, 60, fresh = true))
        house.cinema(false); assertFalse(device("Plafonnier").getBoolean("coloured")); assertEquals(50, device("Plafonnier").getInt("bright"))
    }

    private fun House.one(id: String, hue: Int, saturation: Int, bright: Int, fresh: Boolean = false, light: Boolean = false) = glow(listOf(House.Glow(id, hue, saturation, bright)), fresh, if (light) setOf(id) else emptySet()).getValue(id)

    @Test fun `plusieurs lampes suivent ensemble`() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        val all = house.followers().map { it }; val ids = all.map { it.getString("id") }; assertTrue(all.toString(), ids.size >= 3)
        val lights = house.json().getJSONArray("devices").map { it }.associateBy { it.getString("id") }
        assertTrue(all.none { lights.getValue(it.getString("id")).optBoolean("wall") })
        ids.forEach { house.set(it, JSONObject().put("on", true).put("bright", 40)) }
        fun look() = house.json().getJSONArray("devices").map { it }.filter { it.getString("id") in ids }.associate { it.getString("id") to listOf(it.getBoolean("on"), it.getBoolean("coloured"), it.getInt("bright"), if (it.getBoolean("coloured")) it.getInt("hue") else 0) }
        val start = look()
        fun steps(shift: Int) = ids.mapIndexed { i, id -> House.Glow(id, (shift + i * 90) % 360, 80, 70) }
        house.glow(steps(0), fresh = true).let { r -> assertTrue(r.toString(), r.values.all { it >= 0 }) }
        ids.forEachIndexed { i, id -> look().getValue(id).let { assertTrue(it.toString(), Math.abs(it[2] as Int - 70) <= 1); if (all[i].getBoolean("colour")) assertEquals((i * 90) % 360, it[3]) } }
        // Taken over by hand: it alone stops.
        house.set(ids[0], JSONObject().put("bright", 33)); house.glow(steps(30)).let { r -> assertEquals(House.LEFT, r[ids[0]]); assertTrue(ids.drop(1).all { r.getValue(it) >= 0 }) }
        // On the beat, only one receives an order: the others keep their colour and their turn.
        val held = look(); house.glow(steps(45).filter { it.id == ids[1] }, among = ids.toSet()).let { r -> assertEquals(setOf(ids[1]), r.keys) }; assertEquals(held - ids[1], look() - ids[1])
        // Removed from the choice: it alone returns to how it was.
        val gone = ids[1]; house.glow(steps(60).filter { it.id != gone }); assertEquals(start[gone], look()[gone])
        house.unglow(); assertFalse(house.glows)
        assertEquals(start.filterKeys { it != ids[0] }, look().filterKeys { it != ids[0] }); assertEquals(33, look().getValue(ids[0])[2])
        // A lamp that does not answer is left aside, without holding the others back.
        val shared = house.share(); val twin = JSONObject(shared.getJSONArray("devices").map { it }.first { it.getString("id") == ids[2] }.toString()).put("id", "muette0000000000000001").put("base", "muette0000000000000001")
        shared.getJSONArray("devices").put(twin); shared.getJSONObject("hosts").put("muette0000000000000001", JSONArray(listOf("127.0.0.9", "3.3")))
        val odd = house(); odd.adopt(shared); odd.refresh()
        val mixed = steps(0).drop(1) + House.Glow("muette0000000000000001", 10, 80, 60)
        odd.glow(mixed, fresh = true); val began = System.nanoTime()
        odd.glow(mixed).let { r -> assertEquals(House.MUTE, r["muette0000000000000001"]); assertTrue(r.toString(), ids.drop(1).all { r.getValue(it) >= 0 }) }
        assertTrue((System.nanoTime() - began) / 1_000_000 < 1500); odd.unglow(); Thread.sleep(300); house.refresh()
        // App cut off midway: the next program gives everything back.
        house.glow(steps(0), fresh = true); val next = house(); next.refresh(); next.unglow(); house.refresh(); assertEquals(start.filterKeys { it != ids[0] }, look().filterKeys { it != ids[0] })
    }

    @Test fun `un scénario rend à chaque lampe son état d'avant`() {
        house.connect(ID, SECRET); rooms(); house.refresh()
        val ids = listOf("Plafonnier", "Lampe de lecture", "Ruban télé", "Prise sapin", "Vieille ampoule").associateWith { device(it).getString("id") }
        house.set(ids.getValue("Plafonnier"), JSONObject().put("bright", 70)); house.set(ids.getValue("Lampe de lecture"), JSONObject().put("on", false)); house.refresh()
        fun look() = ids.keys.associateWith { n -> device(n).let { d -> if (!d.getBoolean("on")) "off" else if (d.getBoolean("coloured")) "${d.getInt("hue")} ${d.getInt("bright")}" else "white ${d.getInt("bright")} ${d.getInt("warmth")}" } }
        val start = look()
        val remote = FakeRemote(); val files = FileStore(null); val catalog = Catalog(files); val timers = Timers(files, { time }) {}
        val actions = TvActions(remote, catalog, files, object : TvActions.Radio { override fun play(station: Station) {}; override fun stop() = false }, sleep = {})
        val local = LocalCommands(actions, catalog, Guide(files), timers, home = house::command)
        val scenarios = Scenarios(files, catalog, timers, { time }, actions, local, house, object : Scenarios.Gear { override val tv get() = remote.state; override fun ready() = throw TvException("La TV ne répond pas.") }, sleep = {})
        fun scenario(actions: String) = Scenario("Fête", JSONArray(actions).map { Actions.check(it) })
        // The TV is unreachable all along: a scenario of the home alone never asks for it.
        val party = scenario("""[{"do":"lights","ids":["${ids["Plafonnier"]}","${ids["Lampe de lecture"]}"],"set":{"hue":300,"bright":50}},{"do":"lights","room":"Salon","set":{"mood":"disco"}},{"do":"lights","ids":["${ids["Prise sapin"]}"],"set":{"on":false}},{"do":"order","text":"éteins la vieille ampoule"}]""")
        assertTrue(scenarios.atHome(party))
        assertEquals("Plafonnier, Lampe de lecture en rose à 50 %", scenarios.say(party.actions[0]).replace("violet", "rose"))
        scenarios.start(party); house.refresh()
        assertTrue(device("Lampe de lecture").getBoolean("coloured")); assertEquals("disco", device("Ruban télé").getString("effect")); assertFalse(device("Prise sapin").getBoolean("on"))
        // Starting it again by voice keeps the first "before".
        scenarios.start(party)
        assertEquals("C'est comme avant « Fête ».", scenarios.undo()); house.refresh()
        assertEquals(start, look()); assertNull(scenarios.active)
        // What was not touched stays as the person set it since.
        scenarios.start(scenario("""[{"do":"lights","ids":["${ids["Prise sapin"]}"],"set":{"on":false}}]"""))
        house.set(ids.getValue("Plafonnier"), JSONObject().put("bright", 33)); scenarios.undo(); house.refresh()
        assertEquals(33, device("Plafonnier").getInt("bright")); assertEquals(start["Prise sapin"], look()["Prise sapin"])
    }

    @Test fun `outils de l'IA et tout le chemin`() {
        val app = AppController(store, "test", homeCenters = listOf("http://127.0.0.1:$PORT"))
        fun call(method: String, vararg args: Pair<String, Any>): Any {
            val done = java.util.concurrent.CompletableFuture<Pair<Boolean, Any>>()
            app.call(method, JSONObject().also { o -> args.forEach { (k, v) -> o.put(k, v) } }) { ok, v -> done.complete(ok to v) }
            return done.get().let { (ok, v) -> if (ok) v else throw TvException(v.toString()) }
        }
        call("homeLink", "id" to ID, "secret" to SECRET)
        assertTrue((call("state") as JSONObject).getJSONArray("scenarios").map { it.getString("name") }.contains("Cinéma"))
        fun tool(name: String, args: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call").put("params", JSONObject().put("name", name).put("arguments", args)).toString().let { app.mcp.handle(it).body.toString() }
        assertTrue("Plafonnier" in tool("home_status", JSONObject()))
        assertTrue("C'est fait" in tool("home_light", JSONObject().put("target", "Plafonnier").put("color", "rose").put("brightness", 40)))
        assertEquals("014802bc0190", last("Plafonnier").getString("colour_data_v2"))
        val beach = tool("home_show", JSONObject().put("target", "Plafonnier").put("colors", JSONArray("[{\"hue\":20,\"saturation\":90},{\"hue\":200,\"saturation\":60}]")).put("speed", 20))
        assertTrue(beach, "C'est lancé" in beach); last("Plafonnier").getString("scene_data_v2").let { assertTrue(it, it.startsWith("07222202001403840") && it.length == 54) }
        assertTrue("C'est fait" in tool("home_light", JSONObject().put("target", "Plafonnier").put("hue", 180).put("saturation", 50)))
        assertTrue(last("Plafonnier").getString("colour_data_v2").startsWith("00b401f4")); assertEquals("colour", last("Plafonnier").getString("work_mode"))
        assertTrue("Rien ne s'appelle" in tool("home_light", JSONObject().put("target", "Garage").put("on", true)))
        // No TV is configured here: the lights answer all the same.
        assertTrue((call("ask", "text" to "éteins le plafonnier") as JSONObject).getString("answer").startsWith("Plafonnier"))
        assertFalse(last("Plafonnier").getBoolean("switch_led"))
        assertTrue(call("scenario", "name" to "Cinéma").toString().startsWith("« Cinéma » est lancé"))
        assertEquals("Cinéma", (call("state") as JSONObject).getJSONObject("scenario").getString("name"))
        assertTrue(call("scenarioUndo").toString().startsWith("C'est comme avant « Cinéma »."))
        assertTrue((call("state") as JSONObject).isNull("scenario"))
        // The editor's draft: tried without being saved, then given back.
        val lamp = (call("state") as JSONObject).getJSONObject("home").getJSONArray("devices").map { it }.first { it.getString("name") == "Plafonnier" }.getString("id"); val steps = JSONArray("""[{"do":"lights","ids":["$lamp"],"set":{"bright":60,"warmth":0}},{"do":"order","text":"fais le café"}]""")
        try { call("scenarioTry", "scenario" to JSONObject().put("name", "").put("actions", steps)); fail() } catch (e: TvException) { assertTrue(e.message!!, "fais le café" in e.message!!) }
        steps.remove(1); call("scenarioTry", "scenario" to JSONObject().put("name", "").put("actions", steps))
        assertEquals(600, last("Plafonnier").getInt("bright_value_v2")); assertTrue((call("state") as JSONObject).getJSONObject("scenario").getBoolean("draft"))
        call("scenarioUndo"); assertFalse(last("Plafonnier").getBoolean("switch_led"))
        call("homeForget")
        assertEquals(0, (call("state") as JSONObject).getJSONObject("home").getJSONArray("devices").length())
    }

    private companion object { const val PORT = 8097; const val ID = "accessidfake12345678"; const val SECRET = "0123456789abcdef0123456789abcdef" }
}
