package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The home's Smart Life (Tuya) lights, switches and plugs. Orders go over the Wi-Fi; if a device does not answer there,
 * they go over the Internet as long as the Tuya access is valid.
 */
class House(
    private val store: Store,
    private val centers: List<String> = TuyaCloud.CENTERS,
    /** Keeps the Wi-Fi listening to announcements for the length of a search. */
    private val listening: (() -> Unit) -> Unit = { it() },
    private val neighbours: () -> List<String> = TuyaLink.Companion::neighbours,
    private val port: Int = TuyaLink.PORT,
    private val now: () -> Long = System::currentTimeMillis,
    private val changed: () -> Unit = {},
) {
    /** [points] maps each Tuya function to its local number; [ranges] gives the settings' bounds. */
    private class Device(
        val id: String, val name: String, val category: String, val key: String, val sub: Boolean, seen: Map<String, Int>, val ranges: Map<String, IntRange>,
        /** Names given in Smart Life to a switch's buttons. */
        val gangs: Map<String, String> = emptyMap(),
        /** The real device: buttons of the same switch share its key and connection. */
        val base: String = id,
    ) {
        // Depending on the page queried, Tuya calls "bright_value" both the old setting (point 3, out of 255) and the new one
        // (point 22, out of 1000). The point number settles it: without that, the lamp tops out at a quarter of its power.
        val points: Map<String, Int> = seen.mapKeys { (code, point) -> if (point in 20..29 && code in NEWER) code + "_v2" else code }
        val switches = points.keys.filter { SWITCH.matches(it) }.sorted()
        val bright = listOf("bright_value_v2", "bright_value").firstOrNull { it in points } ?: points.keys.filter { GANG_BRIGHT.matches(it) }.minOrNull()
        val warmth = listOf("temp_value_v2", "temp_value").firstOrNull { it in points }
        val colour = listOf("colour_data_v2", "colour_data").firstOrNull { it in points }
        val mode = "work_mode".takeIf { it in points }
        /** The lamp can play a colour sequence by itself. */
        val scene = "scene_data_v2".takeIf { it in points && mode != null && colour != null }

        /** Name under which Tuya's service knows this setting. */
        private val older = NEWER.any { it != "colour_data" && it in ranges && it + "_v2" !in ranges }
        fun cloudCode(code: String) = if (older) code.removeSuffix("_v2") else code

        fun range(code: String): IntRange = ranges[code] ?: ranges[cloudCode(code)] ?: when (code) {
            "bright_value_v2", "bright_value_1", "bright_value_2", "bright_value_3", "bright_value_4" -> 10..1000
            "bright_value" -> 25..255
            "temp_value" -> 0..255
            else -> 0..1000
        }

        val wall get() = category in WALLS

        /** One item per button: "allume la cuisine" must not also light the corridor next door. */
        fun split(): List<Device> {
            val numbered = switches.filter { it.last().isDigit() }
            if (numbered.size < 2 || category !in WALLS && category !in PLUGS) return listOf(this)
            return numbered.mapIndexed { i, code ->
                val own = points.filterKeys { it == code || GANG_BRIGHT.matches(it) && it.last() == code.last() && "usb" !in code }
                Device("$id:$code", gangs[code]?.takeIf { it.isNotBlank() } ?: "$name ${i + 1}", category, key, sub, own, ranges, base = id)
            }
        }

        fun json(): JSONObject = JSONObject().put("gangs", JSONObject(gangs)).put("id", id).put("name", name).put("category", category).put("key", key).put("sub", sub).put("points", JSONObject(points))
            .put("ranges", JSONObject().also { o -> ranges.forEach { (k, v) -> o.put(k, JSONArray(listOf(v.first, v.last))) } })
    }

    /** What is known of a device. Percentages go from 1 to 100, hue from 0 to 359. */
    private class State(val on: Boolean, val bright: Int, val warmth: Int, val hue: Int, val saturation: Int, val coloured: Boolean, val via: String)

    /** [feeds]: the smart bulbs whose power this switch cuts. */
    private class Label(val name: String, val room: String, val light: Boolean?, val feeds: List<String>)

    /** The devices as Tuya gives them, and what we control: one item per button. */
    @Volatile private var owned: List<Device> = load()
    @Volatile private var devices: List<Device> = owned.flatMap { it.split() }
    /** Switches Zappette has just turned on: their bulbs take a few seconds to return to the Wi-Fi. */
    private val powered = ConcurrentHashMap<String, Long>()
    private val states = ConcurrentHashMap<String, State>()
    private val hosts = ConcurrentHashMap<String, TuyaLink.Host>()
    /** Connections kept open for a moment, to follow a slider without reconnecting at every step. */
    private val links = HashMap<String, Open>()
    private class Open(val link: TuyaLink)
    /** Current colour sequences, played by the lamp itself or, failing that, by Zappette ([running]). */
    private val effects = ConcurrentHashMap<String, String>()
    private val running = ConcurrentHashMap<String, Thread>()
    /** Colour encoding seen on the device: 12 or 14 digits. */
    private val colourSize = ConcurrentHashMap<String, Int>()
    /** Devices silent on the Wi-Fi: we do not retry them at every gesture. */
    private val silent = ConcurrentHashMap<String, Long>()
    private val locks = ConcurrentHashMap<String, Any>()
    @Volatile private var searchedAt = 0L
    @Volatile private var askedCloudAt = 0L
    @Volatile private var cloud: TuyaCloud? = null

    val ready: Boolean get() = devices.isNotEmpty()

    init {
        store.get(HOSTS)?.let { saved -> JSONObject(saved).let { o -> o.keys().forEach { id -> o.getJSONArray(id).let { hosts[id] = TuyaLink.Host(it.getString(0), it.getString(1)) } } } }
    }

    // ---- Connection with Tuya

    /** Checks the Tuya project's codes and fetches the devices. */
    fun connect(id: String, secret: String): String {
        val key = id.trim()
        val hidden = secret.trim()
        if (!Regex("[A-Za-z0-9]{10,40}").matches(key) || !Regex("[A-Za-z0-9]{20,64}").matches(hidden)) throw TvException("Recopie l'Access ID et l'Access Secret affichés sur la page de ton projet Tuya.")
        var problem: TvException? = null
        for (center in centers) {
            val service = TuyaCloud(key, hidden, center, now)
            val found = try { service.devices() } catch (e: TuyaCloud.Refused) { if (problem == null) problem = e; continue }
            if (found.isEmpty()) continue
            store.putSecret(ACCOUNT, JSONObject().put("id", key).put("secret", hidden).put("center", center).toString())
            cloud = service
            return keep(service, found)
        }
        throw problem ?: TvException("Ton projet Tuya ne voit aucun appareil. Relie ton appli Smart Life dans Devices > Link App Account, puis réessaie.")
    }

    /** Reads the list again, after a device was added or reset. */
    fun reload(): String {
        val service = service() ?: throw TvException("Relie d'abord Smart Life.")
        val found = service.devices().ifEmpty { throw TvException("Tuya ne renvoie plus aucun appareil. La liste actuelle est gardée.") }
        return keep(service, found)
    }

    private fun service(): TuyaCloud? = cloud ?: store.getSecret(ACCOUNT)?.let { JSONObject(it) }?.let { TuyaCloud(it.getString("id"), it.getString("secret"), it.getString("center"), now) }?.also { cloud = it }

    private fun keep(service: TuyaCloud, found: List<JSONObject>): String {
        val known = found.filter { it.optString("category").let { c -> c in LIGHTS || c in PLUGS || c in WALLS } }
        val shapes = HashMap<String, Pair<Map<String, Int>, Map<String, IntRange>>>()
        val list = known.mapNotNull { d ->
            val id = d.getString("id")
            // Two devices of the same model have the same points: a single question per model spares the free access.
            val (points, ranges) = shapes.getOrPut(d.optString("product_id").ifEmpty { id }) {
                val points = try { service.points(id) } catch (_: TuyaCloud.Refused) { emptyMap() }
                points.ifEmpty { usual(d.optJSONArray("status")?.map { it.getString("code") }.orEmpty()) } to try { service.ranges(id) } catch (_: TuyaCloud.Refused) { emptyMap() }
            }
            val gangs = if (d.getString("category") in WALLS && points.keys.count { SWITCH.matches(it) } > 1) try { service.gangs(id) } catch (_: TvException) { emptyMap() } else emptyMap()
            Device(id, d.optString("name").trim().ifEmpty { "Appareil" }, d.getString("category"), d.optString("local_key"), d.optBoolean("sub"), points, ranges, gangs).takeIf { it.switches.isNotEmpty() }?.also { device ->
                d.optJSONArray("status")?.let { read(device.split(), values(it), if (d.optBoolean("online")) "cloud" else "") }
            }
        }
        if (list.isEmpty()) throw TvException("Tuya a trouvé ${found.size} appareil(s), mais aucune lumière, aucun interrupteur ni aucune prise que Zappette sache piloter.")
        store.put(OTHERS, (found.size - list.size).toString())
        store.put(BUTTONS, found.count { it.optString("category") in REMOTES }.toString())
        save(list)
        silent.clear()
        searchedAt = 0
        askedCloudAt = now()
        changed()
        return "${list.size} appareil${if (list.size > 1) "s" else ""} trouvé${if (list.size > 1) "s" else ""}."
    }

    fun forget() {
        listOf(ACCOUNT, DEVICES).forEach { store.putSecret(it, null) }
        listOf(HOSTS, OTHERS, BUTTONS, CINEMA, TINT).forEach { store.put(it, null) }
        devices.forEach(::stopEffect)
        cloud = null
        owned = emptyList()
        devices = emptyList()
        states.clear(); hosts.clear(); silent.clear()
        changed()
    }

    private fun save(list: List<Device>) { store.putSecret(DEVICES, JSONArray(list.map { it.json() }).toString()); owned = list; devices = list.flatMap { it.split() } }

    private fun load(): List<Device> = try { store.getSecret(DEVICES)?.let(::parse) } catch (_: JSONException) { null }.orEmpty()

    private fun parse(text: String): List<Device> = JSONArray(text).map { d ->
        val points = d.getJSONObject("points")
        val ranges = d.getJSONObject("ranges")
        Device(d.getString("id"), d.getString("name"), d.getString("category"), d.getString("key"), d.getBoolean("sub"),
            points.keys().asSequence().toList().associateWith { points.getInt(it) },
            ranges.keys().asSequence().toList().associateWith { k -> ranges.getJSONArray(k).let { it.getInt(0)..it.getInt(1) } },
            d.optJSONObject("gangs")?.let { g -> g.keys().asSequence().toList().associateWith { g.getString(it) } }.orEmpty())
    }

    /** What it takes to control the same devices from the Mac, without the Tuya account's codes. */
    fun share(): JSONObject = JSONObject().put("devices", JSONArray(owned.map { it.json() })).put("labels", JSONObject(store.get(LABELS) ?: "{}")).put("hosts", JSONObject(store.get(HOSTS) ?: "{}"))

    /** Mac side: takes in what the phone handed over. An empty list removes everything. */
    fun adopt(shared: JSONObject) {
        val list = parse(shared.getJSONArray("devices").toString())
        if (list.isEmpty()) { forget(); store.put(LABELS, null); return }
        store.put(LABELS, shared.getJSONObject("labels").toString())
        shared.optJSONObject("hosts")?.let { o -> o.keys().forEach { id -> o.getJSONArray(id).let { hosts[id] = TuyaLink.Host(it.getString(0), it.getString(1)) } } }
        save(list)
        saveHosts()
        silent.clear()
    }

    // ---- Names and rooms

    private fun labels(): JSONObject = JSONObject(store.get(LABELS) ?: "{}")
    private fun label(d: Device): Label = labels().let { all ->
        val l = all.optJSONObject(d.id)
        // Assigned before being split into buttons, the switch passes on its room.
        val room = l?.optString("room") ?: all.optJSONObject(d.base)?.optString("room").orEmpty()
        Label(l?.optString("name").orEmpty().ifEmpty { d.name }, room, if (l?.has("light") == true) l.getBoolean("light") else null, l?.optJSONArray("feeds")?.let { f -> (0 until f.length()).map { f.getString(it) } }.orEmpty())
    }
    /** A wall switch controls lamps, unless its name says otherwise. */
    private fun usualLight(d: Device) = d.category in LIGHTS || d.category in listOf("kg", "tgkg") && !NOT_LAMP.containsMatchIn(normalize(d.name))
    /** What "les lumières" designates. A switch that powers smart bulbs stays on: without power, they would no longer obey. */
    private fun isLight(d: Device) = label(d).let { it.feeds.isEmpty() && (it.light ?: usualLight(d)) }
    private fun feeder(d: Device): Device? = if (d.category !in LIGHTS) null else devices.firstOrNull { it.id != d.id && d.id in label(it).feeds }
    private fun fed(d: Device): List<Device> = label(d).feeds.let { ids -> devices.filter { it.id in ids } }
    private fun off(d: Device) = states[d.id]?.let { !it.on && it.via.isNotEmpty() } == true

    @Synchronized
    fun rename(id: String, name: String, room: String, light: Boolean, feeds: List<String> = emptyList()) {
        val device = devices.firstOrNull { it.id == id } ?: throw TvException("Cet appareil n'est plus dans la liste.")
        val lamps = if (device.category in LIGHTS) emptyList() else feeds.filter { f -> devices.any { it.id == f && it.category in LIGHTS } }
        val all = labels()
        // A bulb has only one switch.
        if (lamps.isNotEmpty()) for (key in all.keys().asSequence().toList()) all.getJSONObject(key).let { o -> o.optJSONArray("feeds")?.let { f -> o.put("feeds", JSONArray((0 until f.length()).map { f.getString(it) } - lamps.toSet())) } }
        all.put(id, JSONObject().put("name", name.trim().take(40).takeIf { it != device.name }.orEmpty()).put("room", room.trim().take(40)).also {
            if (light != usualLight(device)) it.put("light", light)
            if (lamps.isNotEmpty()) it.put("feeds", JSONArray(lamps))
        })
        store.put(LABELS, all.toString())
        changed()
    }

    fun json(): JSONObject = JSONObject()
        .put("ready", ready)
        .put("linked", store.getSecret(ACCOUNT) != null)
        .put("others", store.get(OTHERS)?.toIntOrNull() ?: 0)
        .put("buttons", store.get(BUTTONS)?.toIntOrNull() ?: 0)
        .put("cinema", film()?.let { JSONObject().put("room", it.optString("room")).put("paused", it.optBoolean("paused")) } ?: JSONObject.NULL)
        .put("devices", devices.toJson { d ->
            val l = label(d)
            val s = states[d.id]
            put("id", d.id).put("name", l.name).put("room", l.room).put("light", isLight(d)).put("lamp", d.category in LIGHTS).put("wall", d.wall)
                .put("feeds", JSONArray(l.feeds)).put("cut", feeder(d)?.let { off(it) } == true)
                .put("dims", d.bright != null).put("whites", d.warmth != null).put("colours", d.colour != null)
                .put("known", s != null).put("via", s?.via ?: "").put("on", s?.on == true).put("bright", s?.bright ?: 0).put("warmth", s?.warmth ?: 0)
                .put("hue", s?.hue ?: 0).put("saturation", s?.saturation ?: 0).put("coloured", s?.coloured == true)
                .put("effect", effects[d.id] ?: "").put("autonomous", d.scene != null)
                .put("codes", d.points.entries.sortedBy { it.value }.joinToString(", ") { "${it.key} (${it.value})" })
        })

    /** Summary for the AI. */
    fun status(): JSONArray {
        needed()
        refresh()
        return devices.toJson { d ->
            val l = label(d)
            val s = states[d.id]
            put("name", l.name).put("room", l.room).put("kind", if (d.category in LIGHTS) "light" else if (d.wall) "wall switch" else "plug").put("reachable", !s?.via.isNullOrEmpty())
            if (d.wall) put("controls", if (l.feeds.isNotEmpty()) JSONArray(fed(d).map { label(it).name }) else if (isLight(d)) "lamps" else "something else")
            if (feeder(d)?.let { off(it) } == true) put("power_cut_by_wall_switch", true)
            if (s != null) { put("on", s.on); if (d.bright != null) put("brightness_percent", s.bright) }
            put("can", JSONArray(listOfNotNull("on/off", "brightness".takeIf { d.bright != null }, "warmth".takeIf { d.warmth != null }, "color".takeIf { d.colour != null })))
        }
    }

    // ---- Reading

    /** Reads the state of all devices again. */
    fun refresh() {
        val list = devices
        if (list.isEmpty()) return
        // Switches first: no point looking for a bulb whose power is cut.
        val (first, second) = list.filter { !it.sub && it.key.isNotEmpty() }.partition { label(it).feeds.isNotEmpty() }
        for (local in listOf(first, second.filter { d -> first.none { it.base == d.base } && feeder(d)?.let { off(it) } != true })) {
            if (local.any { !hosts.containsKey(it.base) }) search()
            each(local.distinctBy { it.base }) { d ->
                val gangs = list.filter { it.base == d.base }
                silent.remove(d.base)
                try { wifi(d) { it.query() }.let { dps -> gangs.forEach { read(it, points(it, dps), "wifi") } } } catch (_: IOException) { gangs.forEach { g -> states[g.id]?.let { states[g.id] = it.via("") } } }
            }
        }
        list.filter { d -> feeder(d)?.let { off(it) } == true }.forEach(::cut)
        val rest = list.filter { states[it.id]?.via != "wifi" && feeder(it)?.let { s -> off(s) } != true }
        // One question per minute at most: Tuya's free access counts them.
        if (rest.isNotEmpty() && now() - askedCloudAt > 60_000) service()?.let { service ->
            askedCloudAt = now()
            try { service.status(rest.map { it.base }.distinct()).forEach { (id, status) -> read(rest.filter { it.base == id }, values(status), "cloud") } } catch (_: TvException) {}
        }
        changed()
    }

    private fun read(gangs: List<Device>, values: Map<String, Any>, via: String) = gangs.forEach { read(it, values, via) }

    /** Its switch is off: the lamp is off, and silent. */
    private fun cut(d: Device) { stopEffect(d); states[d.id].let { s -> states[d.id] = State(false, s?.bright ?: 0, s?.warmth ?: 0, s?.hue ?: 0, s?.saturation ?: 0, s?.coloured == true, "") } }

    private fun State.via(via: String) = State(on, bright, warmth, hue, saturation, coloured, via)

    private fun points(d: Device, dps: JSONObject): Map<String, Any> = d.points.entries.mapNotNull { (code, point) -> dps.opt(point.toString())?.let { code to it } }.toMap()
    private fun values(status: JSONArray): Map<String, Any> = status.map { it.getString("code") to it.get("value") }.toMap()

    /** Completes the known state with the values received, sometimes only a few. */
    private fun read(d: Device, values: Map<String, Any>, via: String) {
        val old = states[d.id]
        val on = d.switches.mapNotNull { values[it] as? Boolean }.let { if (it.isEmpty()) old?.on == true else it.any { on -> on } }
        d.colour?.let { values[it] }?.toString()?.length?.takeIf { it == 12 || it == 14 }?.let { colourSize[d.id] = it }
        val colour = d.colour?.let { values[it] }?.let { parseColour(it.toString()) }
        val coloured = d.mode?.let { values[it] }?.let { it == "colour" } ?: old?.coloured ?: false
        val white = d.bright?.let { code -> (values[code] as? Number)?.let { percent(it.toInt(), d.range(code)) } }
        val bright = (if (coloured) colour?.get(2) else white) ?: old?.bright ?: white ?: 0
        val warmth = d.warmth?.let { code -> (values[code] as? Number)?.let { d.range(code).let { r -> (it.toInt() - r.first) * 100 / maxOf(1, r.last - r.first) } } } ?: old?.warmth ?: 0
        // Changed elsewhere, in Smart Life for example, the lamp has left its colour sequence.
        if (!running.containsKey(d.id) && (!on || d.mode?.let { values[it] }?.let { it != "scene" } == true)) effects.remove(d.id)
        states[d.id] = State(on, bright.coerceIn(0, 100), warmth.coerceIn(0, 100), colour?.get(0) ?: old?.hue ?: 0, colour?.get(1) ?: old?.saturation ?: 0, coloured, via)
    }

    private fun percent(value: Int, range: IntRange) = 1 + Math.round((value - range.first) * 99f / maxOf(1, range.last - range.first))
    private fun raw(percent: Int, range: IntRange) = range.first + Math.round((percent.coerceIn(1, 100) - 1) * (range.last - range.first) / 99f)

    /** Hue, saturation and brightness, whatever the format: 12 or 14 digits over the Wi-Fi, JSON over the Internet. */
    private fun parseColour(text: String): List<Int>? = try {
        when {
            text.startsWith("{") -> JSONObject(text).let { o -> listOf(o.getInt("h"), o.getInt("s"), o.getInt("v")) }.let { (h, s, v) -> if (maxOf(s, v) > 255) listOf(h, s / 10, v / 10) else listOf(h, s * 100 / 255, v * 100 / 255) }
            text.length == 12 -> listOf(text.substring(0, 4).toInt(16), text.substring(4, 8).toInt(16) / 10, text.substring(8, 12).toInt(16) / 10)
            text.length == 14 -> listOf(text.substring(6, 10).toInt(16), text.substring(10, 12).toInt(16) * 100 / 255, text.substring(12, 14).toInt(16) * 100 / 255)
            else -> null
        }
    } catch (_: NumberFormatException) { null } catch (_: JSONException) { null }

    // ---- Orders

    /** Changes a device: on, bright, warmth, or hue and saturation. */
    fun set(id: String, a: JSONObject) {
        stopFilm()
        val device = devices.firstOrNull { it.id == id } ?: throw TvException("Cet appareil n'est plus dans la liste.")
        release(listOf(device))
        apply(device, a)
        changed()
    }

    /** Changes a whole room, or all the lights if [room] is empty. */
    fun setRoom(room: String, a: JSONObject): String {
        needed()
        stopFilm()
        return all(devices.filter { isLight(it) && (room.isEmpty() || label(it).room == room) }.ifEmpty { throw TvException("Il n'y a pas de lumière ici.") }, a)
    }

    private fun needed() { if (!ready) throw TvException(NOT_READY) }

    private fun apply(d: Device, wanted: JSONObject) {
        val a = if (wanted.has("mood")) mood(wanted.getString("mood")).also { m -> if (wanted.has("speed")) m.put("speed", wanted.get("speed")) } else wanted
        if (a.optString("effect").isNotEmpty()) return play(d, a.getString("effect"), a, a.optInt("speed", 50).coerceIn(1, 100))
        stopEffect(d)
        if (a.optBoolean("white")) { fit(d, a); if (a.has("bright") && d.bright == null && d.colour == null) a.remove("bright") }
        val state = states[d.id]
        val values = LinkedHashMap<String, Any>()
        val on = if (a.has("on")) a.getBoolean("on") else true
        d.switches.forEach { values[it] = on }
        if (on) {
            val bright = if (a.has("bright")) a.getInt("bright").coerceIn(1, 100) else null
            if (a.has("hue")) {
                val code = d.colour ?: throw TvException("« ${label(d).name} » n'a pas de couleurs.")
                d.mode?.let { values[it] = "colour" }
                values[code] = listOf(a.getInt("hue").mod(360), a.optInt("saturation", 100).coerceIn(0, 100), bright ?: state?.bright?.takeIf { it > 0 } ?: 100)
            } else if (a.has("warmth")) {
                val code = d.warmth ?: throw TvException("« ${label(d).name} » n'a pas de blanc réglable.")
                d.mode?.let { values[it] = "white" }
                val range = d.range(code)
                values[code] = range.first + a.getInt("warmth").coerceIn(0, 100) * (range.last - range.first) / 100
                if (d.bright != null && (bright != null || state?.coloured == true)) values[d.bright] = raw(bright ?: state!!.bright, d.range(d.bright))
            } else if (bright != null) {
                if (state?.coloured == true && d.colour != null && !(a.optBoolean("white") && d.bright != null)) values[d.colour] = listOf(state.hue, state.saturation, bright)
                else {
                    val code = d.bright ?: throw TvException("« ${label(d).name} » ne se tamise pas.")
                    // A scene or the music mode would ignore the brightness.
                    if (d.mode != null) values[d.mode] = "white"
                    values[code] = raw(bright, d.range(code))
                }
            }
        }
        send(d, values)
    }

    private fun mood(key: String) = JSONObject((MOODS.firstOrNull { it.first == key } ?: throw TvException("Cette ambiance n'existe pas.")).third)

    /** Adapts a white to what the lamp can do. */
    private fun fit(d: Device, a: JSONObject) {
        if (d.warmth == null) {
            a.remove("warmth")
            if (d.bright == null && d.colour != null) a.put("hue", 32).put("saturation", 45)
        }
    }

    private fun stopEffect(d: Device) {
        effects.remove(d.id)
        running.remove(d.id)?.interrupt()
    }

    /** A colour sequence. Most recent lamps play it by themselves, phone off; the others follow Zappette. */
    private fun play(d: Device, name: String, a: JSONObject, speed: Int) {
        val effect = a.optJSONArray("colours")?.let { l -> Effect(a.optBoolean("jump"), 9000, 500, (0 until l.length()).map { l.getJSONArray(it).let { c -> c.getInt(0).mod(360) to c.getInt(1).coerceIn(0, 100) } }) } ?: EFFECTS[name] ?: throw TvException("Cet effet n'existe pas.")
        if (d.colour == null) throw TvException("« ${label(d).name} » n'a pas de couleurs.")
        val bright = states[d.id]?.takeIf { it.on && it.bright >= 30 }?.bright ?: 100
        stopEffect(d)
        if (d.scene != null) {
            send(d, LinkedHashMap<String, Any>().also { v -> d.switches.forEach { v[it] = true }; v[d.mode!!] = "scene"; v[d.scene] = Show(effect, speed, bright) })
            effects[d.id] = name
            return
        }
        fun step(n: Int) {
            val (hue, saturation) = effect.colours[n % effect.colours.size]
            send(d, LinkedHashMap<String, Any>().also { v -> d.switches.forEach { v[it] = true }; d.mode?.let { v[it] = "colour" }; v[d.colour] = listOf(hue, saturation, bright) })
        }
        step(0)
        // Over the Internet, each step would count against Tuya's free access.
        if (states[d.id]?.via != "wifi") throw TvException("« ${label(d).name} » n'est joignable que par internet : elle ne peut pas alterner les couleurs.")
        val pause = effect.slow - (effect.slow - effect.fast) * speed / 100
        val lock = locks.getOrPut(d.id) { Any() }
        effects[d.id] = name
        val player = Thread {
            var n = 0
            var failed = 0
            try {
                while (n < 40_000 && failed < 4) {
                    Thread.sleep(pause)
                    synchronized(lock) {
                        if (running[d.id] !== Thread.currentThread()) return@Thread
                        try { step(++n); failed = 0; if (states[d.id]?.via != "wifi") failed = 4 } catch (_: TvException) { failed++ }
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                if (running.remove(d.id, Thread.currentThread())) { effects.remove(d.id); changed() }
            }
        }.apply { isDaemon = true }
        running[d.id] = player
        player.start()
    }

    /** A colour sequence as the lamp stores it: number, then for each colour wait, duration, transition, hue, saturation and brightness. */
    private class Show(private val effect: Effect, speed: Int, private val bright: Int) {
        private val pace = 20 + speed * 7 / 10
        fun hex() = "07" + effect.colours.joinToString("") { (h, s) -> "%02x%02x%02x%04x%04x%04x%04x%04x".format(pace, pace, if (effect.jump) 1 else 2, h, s * 10, bright * 10, 0, 0) }
        fun json(): JSONObject = JSONObject().put("scene_num", 8).put("scene_units", JSONArray(effect.colours.map { (h, s) ->
            JSONObject().put("unit_change_mode", if (effect.jump) "jump" else "gradient").put("unit_switch_duration", pace).put("unit_gradient_duration", pace)
                .put("h", h).put("s", s * 10).put("v", bright * 10).put("bright", 0).put("temperature", 0)
        }))
    }

    private fun send(d: Device, values: Map<String, Any>) {
        val lights = values[d.switches.first()] == true
        val feeder = feeder(d)
        if (feeder != null) {
            if (!lights && off(feeder)) return cut(d) // already off, for lack of power
            if (lights && off(feeder)) power(feeder)
        }
        try {
            order(d, values)
        } catch (e: TvException) {
            // Someone may have pressed the wall switch since the last reading.
            if (feeder == null || (feeder.sub || feeder.key.isEmpty())) throw e
            try { wifi(feeder) { it.query() }.let { read(feeder, points(feeder, it), "wifi") } } catch (_: IOException) { throw e }
            if (!off(feeder)) throw e
            if (!lights) return cut(d)
            power(feeder)
            order(d, values)
        }
        val fed = fed(d)
        if (!lights) fed.forEach(::cut) else if (fed.isNotEmpty()) fed.forEach { silent.remove(it.base) }
    }

    /** Gives power back to bulbs, only once even if several ask for it together. */
    private fun power(feeder: Device) = synchronized(powered) {
        if (!off(feeder)) return
        order(feeder, feeder.switches.associateWith { true })
        powered[feeder.id] = System.currentTimeMillis()
        fed(feeder).forEach { silent.remove(it.base) }
    }

    /** A bulb that has just got its power back starts up, then joins the Wi-Fi. */
    private fun waking(d: Device) = feeder(d)?.let { System.currentTimeMillis() - (powered[it.id] ?: 0) < WAKING } == true

    private fun order(d: Device, values: Map<String, Any>) {
        val name = label(d).name
        var problem: IOException? = null
        if (!d.sub && d.key.isNotEmpty() && now() - (silent[d.base] ?: 0) > 20_000) try {
            val points = JSONObject()
            values.forEach { (code, value) -> points.put(d.points.getValue(code).toString(), when (value) { is List<*> -> hex(d, value); is Show -> value.hex(); else -> value }) }
            var confirmed: JSONObject? = null
            while (confirmed == null) confirmed = try { wifi(d, keep = true) { it.set(points) } } catch (e: IOException) { if (e is WrongKey || !waking(d)) throw e; Thread.sleep(700); null }
            // A confirmation may date from the previous step: it completes what has just been sent, without replacing it.
            for (key in confirmed.keys()) if (!points.has(key)) points.put(key, confirmed.get(key))
            return read(d, points(d, points), "wifi")
        } catch (e: IOException) {
            problem = e
            silent[d.base] = now()
        }
        val service = service()
        if (service != null) try {
            val commands = JSONArray()
            values.forEach { (code, value) -> commands.put(JSONObject().put("code", d.cloudCode(code)).put("value", when (value) { is List<*> -> wide(d, value); is Show -> value.json(); else -> value })) }
            while (true) try { service.command(d.base, commands); break } catch (e: TvException) { if (!waking(d)) throw e; Thread.sleep(3000) }
            return read(d, values.mapValues { (_, v) -> if (v is List<*>) wide(d, v).toString() else v }, "cloud")
        } catch (_: TvException) {
            // The useful explanation is the Wi-Fi one, below.
        }
        states[d.id]?.let { states[d.id] = it.via("") }
        throw TvException(
            when {
                problem is WrongKey -> "« $name » refuse la clé enregistrée : elle a changé. Va dans Zappette > Maison > Réglages, puis touche « Relire mes appareils »."
                d.sub -> "« $name » passe par un boîtier et ne se pilote que par internet, avec un accès Tuya encore valable."
                else -> "« $name » ne répond pas. Vérifie que le courant arrive, interrupteur compris, et que cet appareil est sur le même Wi-Fi."
            }, problem,
        )
    }

    private fun hex(d: Device, c: List<*>): String {
        val (h, s, v) = c.map { it as Int }
        if (colourSize[d.id]?.let { it == 12 } ?: (d.colour == "colour_data_v2")) return "%04x%04x%04x".format(h, s * 10, v * 10)
        val rgb = rgb(h, s, v)
        return "%02x%02x%02x%04x%02x%02x".format(rgb[0], rgb[1], rgb[2], h, s * 255 / 100, v * 255 / 100)
    }

    private fun wide(d: Device, c: List<*>): JSONObject {
        val (h, s, v) = c.map { it as Int }
        val top = if (d.colour == "colour_data_v2") 1000 else 255
        return JSONObject().put("h", h).put("s", s * top / 100).put("v", v * top / 100)
    }

    private fun rgb(h: Int, s: Int, v: Int): List<Int> {
        val top = v / 100f
        val c = top * s / 100f
        val x = c * (1 - Math.abs(h / 60f % 2 - 1))
        val (r, g, b) = when (h / 60) { 0 -> listOf(c, x, 0f); 1 -> listOf(x, c, 0f); 2 -> listOf(0f, c, x); 3 -> listOf(0f, x, c); 4 -> listOf(x, 0f, c); else -> listOf(c, 0f, x) }
        return listOf(r, g, b).map { Math.round((it + top - c) * 255) }
    }

    /** One conversation at a time with each device. If its address changed, we look for it once. [quick]: a single attempt, for what will come back soon. */
    private fun <T> wifi(d: Device, keep: Boolean = false, quick: Boolean = false, talk: (TuyaLink) -> T): T = synchronized(locks.getOrPut(d.base) { Any() }) {
        fun once(host: TuyaLink.Host): T {
            val link = TuyaLink(host.ip, d.base, d.key, host.version, port)
            return try { talk(link).also { if (keep) hold(d.base, link) else link.close() } } catch (e: Throwable) { link.close(); throw e }
        }
        synchronized(links) { links.remove(d.base) }?.link?.let { link ->
            try { link.drain(); return talk(link).also { if (keep) hold(d.base, link) else link.close() } } catch (_: IOException) { link.close() }
        }
        val host = hosts[d.base]
        val first = host?.let {
            try { return once(it) } catch (_: WrongKey) {} catch (_: IOException) {}
            if (quick) throw IOException("Pas de réponse")
            // A device sometimes takes a moment to release the previous connection.
            Thread.sleep(250)
            try { return once(it) } catch (_: IOException) {}
            // The phone and the Mac may cross paths: the other's connection closes within a second.
            Thread.sleep(1100)
            try { return once(it) } catch (e: IOException) { e }
        }
        if (!search()) throw first ?: IOException("Introuvable")
        val again = hosts[d.base] ?: throw first ?: IOException("Introuvable")
        if (first != null && again.ip == host.ip && again.version == host.version && first is WrongKey) throw first
        once(again)
    }

    private fun hold(id: String, link: TuyaLink) {
        val mine = Open(link)
        synchronized(links) { links.put(id, mine)?.link?.takeIf { it !== link }?.close() }
        closer.schedule({
            val old = synchronized(links) { if (links[id] === mine) links.remove(id) else null }
            old?.link?.close()
        }, HOLD, java.util.concurrent.TimeUnit.NANOSECONDS)
    }

    /** Looks for devices on the Wi-Fi, at most once every thirty seconds. Says whether a recent search exists. */
    private fun search(): Boolean = synchronized(hosts) {
        if (now() - searchedAt < 30_000) return true
        val wanted = owned.filter { !it.sub && it.key.isNotEmpty() }
        val heard = HashSet<String>()
        listening {
            TuyaLink.discover(wanted.map { it.id }.toSet(), 4500).forEach { (id, host) -> if (wanted.any { it.id == id }) { hosts[id] = host; heard += id } }
        }
        val missing = wanted.filter { it.id !in heard }
        if (missing.isNotEmpty()) {
            val taken = heard.mapNotNull { hosts[it]?.ip }
            // Each address is only tried by one device at a time: they accept only one connection.
            val around = neighbours().filter { it !in taken }
            // A device just out of another connection may stay deaf for a moment: second round for the missing ones.
            for (round in 1..2) if (missing.any { it.id !in heard }) each(around) { ip ->
                if (hosts.any { (id, h) -> h.ip == ip && synchronized(heard) { id in heard } }) return@each
                if (round == 2) Thread.sleep(400)
                for (d in missing.sortedByDescending { hosts[it.id]?.ip == ip }) if (synchronized(heard) { d.id !in heard }) {
                    val host = TuyaLink.recognise(ip, d.id, d.key, port) ?: continue
                    hosts[d.id] = host
                    synchronized(heard) { heard += d.id }
                    break
                }
            }
        }
        saveHosts()
        searchedAt = now()
        true
    }

    private fun saveHosts() = store.put(HOSTS, JSONObject().also { o -> hosts.forEach { (id, h) -> o.put(id, JSONArray(listOf(h.ip, h.version))) } }.toString())

    private fun <T> each(items: List<T>, work: (T) -> Unit) {
        if (items.isEmpty()) return
        val pool = Executors.newFixedThreadPool(minOf(12, items.size))
        try { pool.invokeAll(items.map { Callable { work(it) } }).forEach { it.get() } } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } finally { pool.shutdown() }
    }

    /** Applies to several lights at the same time. Only complains about those that did not follow. */
    private fun all(list: List<Device>, a: JSONObject, group: Boolean = list.size > 1): String {
        release(list)
        val failed = java.util.Collections.synchronizedList(ArrayList<String>())
        // A plain bulb in a dimmed or coloured room simply turns on.
        each(list) { d ->
            val fit = JSONObject(a.toString())
            if (group) {
                if (d.colour == null) { fit.remove("hue"); fit.remove("saturation") }
                if (d.warmth == null) fit.remove("warmth")
                if (d.bright == null) fit.remove("bright")
                // A white lamp gently accompanies the party.
                if (d.colour == null && (fit.has("effect") || fit.has("mood") && mood(fit.getString("mood")).has("effect"))) { fit.remove("effect"); fit.remove("mood"); if (d.bright != null) fit.put("bright", 20) }
            }
            try { apply(d, fit) } catch (e: TvException) { failed += e.message!! }
        }
        changed()
        if (failed.size == list.size) throw TvException(failed.first())
        return failed.joinToString("") { " $it" }
    }

    // ---- Cinema mood: lights that are on dim, come back up during a pause, and regain their state at the end

    /** Brightness during a film, as a percentage. */
    @Volatile var dimmed = DIMMED

    val filmOn: Boolean get() = film() != null
    /** The current mood was started by the TV itself, not by the person. */
    val filmByTv: Boolean get() = film()?.optBoolean("byTv") == true

    private fun film(): JSONObject? = store.get(CINEMA)?.let { JSONObject(it) }?.takeIf { it.getLong("until") > now() }

    @Synchronized
    fun cinema(on: Boolean, room: String = "", byTv: Boolean = false): String {
        needed()
        val current = film()
        if (!on) {
            if (current == null) return "L'ambiance cinéma n'était pas active."
            store.put(CINEMA, null)
            val saved = current.getJSONArray("lights").map { it }
            each(saved) { l -> devices.firstOrNull { it.id == l.getString("id") }?.let { d -> try { restore(d, l) } catch (_: TvException) {} } }
            changed()
            return "Fin de l'ambiance cinéma : les lumières sont comme avant."
        }
        if (current != null) { dim(current, false); return "L'ambiance cinéma est déjà active." }
        unglow()
        refresh()
        val lights = devices.filter { isLight(it) && (room.isEmpty() || label(it).room == room) && states[it.id]?.let { s -> s.on && s.via.isNotEmpty() } == true }
        if (lights.isEmpty()) return "Aucune lumière n'est allumée${if (room.isEmpty()) "" else " dans « $room »"} : rien à baisser."
        val film = JSONObject().put("until", now() + 5 * 3_600_000L).put("room", room).put("byTv", byTv).put("lights", snapshot(lights))
        store.put(CINEMA, film.toString())
        dim(film, false)
        return "Ambiance cinéma : ${lights.size} lumière${if (lights.size > 1) "s" else ""} baissée${if (lights.size > 1) "s" else ""}. Une pause depuis Zappette les remonte."
    }

    private fun snapshot(lights: List<Device>) = lights.toJson { d ->
        val s = states.getValue(d.id)
        put("id", d.id).put("on", s.on).put("bright", s.bright).put("coloured", s.coloured).put("hue", s.hue).put("saturation", s.saturation).put("warmth", s.warmth)
    }

    private fun restore(d: Device, l: JSONObject) {
        if (!l.optBoolean("on", true)) return apply(d, JSONObject().put("on", false))
        val a = JSONObject().put("on", true)
        if (l.getBoolean("coloured")) a.put("hue", l.getInt("hue")).put("saturation", l.getInt("saturation"))
        // A slideshow may have coloured a white lamp: brightness alone would leave it in colour.
        else if (states[d.id]?.coloured == true) { a.put("white", true); if (d.warmth != null) a.put("warmth", l.getInt("warmth")) }
        if (d.bright != null) a.put("bright", maxOf(1, l.getInt("bright")))
        apply(d, a)
    }

    private fun dim(film: JSONObject, paused: Boolean) {
        store.put(CINEMA, film.put("paused", paused).toString())
        each(film.getJSONArray("lights").map { it }) { l ->
            devices.firstOrNull { it.id == l.getString("id") }?.let { d ->
                try {
                    if (d.bright == null) apply(d, JSONObject().put("on", paused))
                    else apply(d, JSONObject().put("bright", if (paused) minOf(PAUSED, maxOf(1, l.getInt("bright"))) else minOf(dimmed, maxOf(1, l.getInt("bright")))))
                } catch (_: TvException) {}
            }
        }
        changed()
    }

    /** A playback key sent by Zappette. Those of the real remote cannot be seen from here. */
    @Synchronized
    fun onPlayback(key: TvKey) {
        val film = film() ?: return
        val paused = when (key) { TvKey.PAUSE -> true; TvKey.PLAY -> false; TvKey.PLAY_PAUSE -> !film.optBoolean("paused"); else -> return }
        dim(film, paused)
    }

    /** Pause or resume seen on the TV itself. */
    @Synchronized
    fun pause(paused: Boolean) { film()?.let { if (it.optBoolean("paused") != paused) dim(it, paused) } }

    /** The TV turns off: so do the lights. */
    @Synchronized
    fun darken(room: String) {
        stopFilm()
        val lights = devices.filter { isLight(it) && (room.isEmpty() || label(it).room == room) }
        if (lights.isNotEmpty()) all(lights, JSONObject().put("on", false))
    }

    /** Lights on in a room, as far as we know. */
    fun lit(room: String): Int = devices.count { isLight(it) && (room.isEmpty() || label(it).room == room) && states[it.id]?.on == true }

    /** Last one-gesture mood requested, forgotten as soon as a finer setting replaces it. */
    @Volatile var lastAct = ""
        private set

    /** One-gesture mood, for the widget and schedules. Tapping "cinéma" a second time ends it. */
    fun ambience(act: String, room: String): String = choose(act, room).also { lastAct = if (act == "cinema") "" else act; changed() }

    private fun choose(act: String, room: String): String = when (act) {
        "cinema" -> cinema(!filmOn, room)
        "on", "off" -> setRoom(room, JSONObject().put("on", act == "on")).let { (if (act == "on") "Lumières allumées." else "Lumières éteintes.") + it }
        else -> setRoom(room, JSONObject().put("mood", act)).let { "Ambiance réglée.$it" }
    }

    // ---- Scenarios: act on chosen devices, and give each its previous state back

    /** Devices a scenario's action designates: "ids", "room" or, empty, all the lights. */
    fun reach(a: JSONObject): List<String> = aimed(a).map { it.id }
    private fun aimed(a: JSONObject): List<Device> = a.optJSONArray("ids")?.strings()?.let { ids -> devices.filter { it.id in ids } }
        ?: normalize(a.optString("room")).let { room -> devices.filter { isLight(it) && (room.isEmpty() || normalize(label(it).room) == room) } }

    fun names(ids: List<String>): String = ids.mapNotNull { id -> devices.firstOrNull { it.id == id }?.let { label(it).name } }
        .let { n -> if (n.isEmpty()) "un appareil absent" else if (n.size <= 3) n.joinToString() else n.take(2).joinToString() + " et ${n.size - 2} autres" }

    /** What Claude needs to know to choose devices. */
    fun offer(): JSONArray = devices.toJson { d ->
        val l = label(d)
        put("id", d.id).put("name", l.name).put("room", l.room).put("kind", if (d.category in LIGHTS) "light" else if (d.wall) "wall switch" else "plug").put("counts_as_light", isLight(d))
        if (l.feeds.isNotEmpty()) put("powers", JSONArray(fed(d).map { label(it).name }))
        put("can", JSONArray(listOfNotNull("on/off", "bright".takeIf { d.bright != null }, "warmth".takeIf { d.warmth != null }, "color".takeIf { d.colour != null })))
    }

    /** A device by its identifier or its exact name. */
    fun identify(text: String): String? = (devices.firstOrNull { it.id == text } ?: devices.filter { normalize(label(it).name) == normalize(text) }.singleOrNull())?.id
    /** A room as the person wrote it, if it holds lights. */
    fun room(name: String): String? = devices.filter(::isLight).map { label(it).room }.firstOrNull { it.isNotEmpty() && normalize(it) == normalize(name) }

    /** Applies "set" to the devices of [a]. Each takes what it can. */
    fun act(a: JSONObject): String {
        needed()
        val list = aimed(a).ifEmpty { throw TvException(if (a.has("room")) "Il n'y a plus de lumière dans « ${a.getString("room")} »." else "Ces appareils ne sont plus dans la maison.") }
        val set = JSONObject(a.getJSONObject("set").toString())
        if (set.has("warmth")) set.put("white", true)
        stopFilm()
        return (if (a.has("ids")) names(list.map { it.id }) else a.optString("room").ifEmpty { "Lumières" }) + " : c'est fait." + all(list, set, group = true)
    }

    /** The state of these devices and of the switches that power them, read again just before. A silent device is left out: nothing is known of it. */
    @Synchronized
    fun capture(ids: List<String>): List<JSONObject> {
        unglow(ids.toSet())
        refresh()
        val asked = devices.filter { it.id in ids }
        val list = (asked + asked.mapNotNull(::feeder) + asked.flatMap(::fed)).distinct().filter { d -> states[d.id]?.let { it.via.isNotEmpty() || feeder(d)?.let(::off) == true } == true }
        return snapshot(list).map { it }.onEach { l -> l.put("effect", effects[l.getString("id")].orEmpty()).put("power", l.getString("id") !in ids) }
    }

    /** Gives [saved] back, and returns what could not be. A device already as it was receives nothing. */
    @Synchronized
    fun giveBack(saved: List<JSONObject>): List<String> {
        stopFilm()
        val pairs = saved.mapNotNull { l -> devices.firstOrNull { it.id == l.getString("id") }?.let { it to l } }
        release(pairs.map { it.first })
        refresh()
        val lost = java.util.Collections.synchronizedList(ArrayList<String>())
        fun back(list: List<Pair<Device, JSONObject>>) = each(list) { (d, l) ->
            try {
                val s = states[d.id]; val effect = l.optString("effect"); val on = l.getBoolean("on")
                if (s != null && !on && !s.on || s != null && s.via.isNotEmpty() && on && alike(d, s, l) && effects[d.id].orEmpty() == effect) return@each
                if (!on) { stopEffect(d); if (d.category in LIGHTS && s?.via?.isNotEmpty() == true) hush(d, l) else apply(d, JSONObject().put("on", false)) }
                else if (effect in EFFECTS) apply(d, JSONObject().put("effect", effect))
                else { restore(d, l); if (effect.isNotEmpty()) lost += "les couleurs composées de ${label(d).name}" }
            } catch (_: TvException) { lost += label(d).name }
        }
        // Power first for what was on, last for what was off: without power, a bulb would not hear its own setting.
        val (feeders, lamps) = pairs.partition { fed(it.first).isNotEmpty() }
        val dark = feeders.filter { !it.second.getBoolean("on") }.flatMap { f -> fed(f.first).map { it.id } }.toSet()
        back(feeders.filter { it.second.getBoolean("on") })
        back(lamps.filter { it.first.id !in dark })
        back(feeders.filter { !it.second.getBoolean("on") })
        changed()
        return lost
    }

    private fun alike(d: Device, s: State, l: JSONObject): Boolean {
        if (s.on != l.getBoolean("on") || s.coloured != l.getBoolean("coloured")) return false
        if ((d.bright != null || s.coloured) && Math.abs(s.bright - l.getInt("bright")) > 1) return false
        if (s.coloured) return Math.abs(s.hue - l.getInt("hue")) <= 1 && Math.abs(s.saturation - l.getInt("saturation")) <= 1
        return d.warmth == null || Math.abs(s.warmth - l.getInt("warmth")) <= 1
    }

    // ---- Lights matched to a slideshow's images, then put back as before

    @Synchronized
    fun tint(hue: Int, saturation: Int, bright: Int, room: String) {
        needed()
        val lights: List<Device>
        val saved = store.get(TINT)?.let { JSONArray(it) }
        if (saved == null) {
            unglow()
            refresh()
            val here = devices.filter { isLight(it) && (room.isEmpty() || label(it).room == room) && states[it.id]?.via == "wifi" } // over the Internet, each image would count
            // Those that are on; in the dark, only those with colours.
            lights = here.filter { states[it.id]?.on == true }.ifEmpty { here.filter { it.colour != null } }
            if (lights.none { it.colour != null }) throw TvException("Aucune lumière en couleur n'est joignable ici.")
            store.put(TINT, snapshot(lights).toString())
        } else lights = saved.map { l -> devices.firstOrNull { it.id == l.getString("id") } }.filterNotNull()
        each(lights) { d ->
            try {
                if (d.colour != null) apply(d, JSONObject().put("hue", hue).put("saturation", saturation).put("bright", bright))
                else if (d.bright != null) apply(d, JSONObject().put("bright", dimmed))
            } catch (_: TvException) {}
        }
        changed()
    }

    @Synchronized
    fun untint() {
        val saved = store.get(TINT)?.let { JSONArray(it) } ?: return
        store.put(TINT, null)
        each(saved.map { it }) { l -> devices.firstOrNull { it.id == l.getString("id") }?.let { d -> try { restore(d, l) } catch (_: TvException) {} } }
        changed()
    }

    // ---- Lamps gently follow the music, then return to how they were

    /** What a lamp must show. A white lamp only follows the brightness. */
    class Glow(val id: String, val hue: Int, val saturation: Int, val bright: Int)

    /** Last colour given to each following lamp. */
    private val glowing = ConcurrentHashMap<String, Glow>()
    /** Lamps turned off or taken over by the person: they will not follow again until the next listening session, or a new choice. */
    private val taken: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Silent lamps: number of failures, and when to retry. They do not slow the others down. */
    private val mute = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val book = Any()
    val glows: Boolean get() = store.get(GLOW) != null

    /** Previous state of each following lamp. Old versions kept only one, outside a list. */
    private fun before(): Map<String, JSONObject> = store.get(GLOW)?.let { if (it.startsWith("{")) JSONArray().put(JSONObject(it)) else JSONArray(it) }?.map { it }?.associateBy { it.getString("id") }.orEmpty()
    private fun keep(change: (Map<String, JSONObject>) -> Map<String, JSONObject>) = synchronized(book) { change(before()).values.let { store.put(GLOW, if (it.isEmpty()) null else JSONArray(it.toList()).toString()) } }
    private fun drop(id: String) { keep { it - id }; glowing.remove(id) }

    /** A plug or switch is not included: turning on and off endlessly would wear out its relay. Over the Internet, each step would count against Tuya's free access. */
    private fun follows(d: Device) = isLight(d) && !d.wall && (d.colour != null || d.bright != null) && !d.sub && d.key.isNotEmpty()

    /** Lamps that can follow the music: dimmable, and reachable over the Wi-Fi. */
    fun followers(): JSONArray = devices.filter(::follows).toJson { d ->
        val l = label(d); put("id", d.id).put("name", l.name).put("room", l.room).put("on", states[d.id]?.on == true).put("colour", d.colour != null)
    }

    /**
     * Gives all these lamps their colour, at the same moment. Returns for each the length of the exchange in milliseconds, [LEFT] if it must not follow (off, taken over by hand, cinema mood) or [MUTE] if it does not answer.
     * [fresh]: start of a listening session. [light]: lamps the person has just chosen, they may be turned on. [among]: all those that follow, even without an order this time.
     */
    @Synchronized
    fun glow(steps: List<Glow>, fresh: Boolean = false, light: Set<String> = emptySet(), among: Set<String> = steps.map { it.id }.toSet()): Map<String, Int> {
        needed()
        if (fresh) { taken.clear(); mute.clear() }
        taken.removeAll(light); light.forEach { mute.remove(it) }
        if (film() != null || store.get(TINT) != null) return steps.associate { it.id to LEFT }
        val said = ConcurrentHashMap<String, Int>(); val lamps = devices.associateBy { it.id }
        unglow(before().keys - among)
        val saved = before(); val took = ConcurrentHashMap<String, Long>()
        fun missed(id: String) { said[id] = MUTE; val n = (mute[id]?.first ?: 0) + 1; mute[id] = n to System.nanoTime() + listOf(2, 10, 30, 60)[minOf(n, 4) - 1] * 1_000_000_000L }
        val ready = steps.filter { step ->
            val d = lamps[step.id]
            when { d == null || !follows(d) || step.id in taken -> said[step.id] = LEFT; mute[step.id]?.let { System.nanoTime() < it.second } == true -> said[step.id] = MUTE }
            !said.containsKey(step.id)
        }
        each(ready) { step ->
            val d = lamps.getValue(step.id); val began = System.nanoTime()
            try {
                wifi(d, keep = true, quick = true) { it.query() }.let { read(d, points(d, it), "wifi") }
                val s = states.getValue(d.id); val l = saved[d.id]
                if (l != null) { if (glowing[d.id] != null && !ours(s, d)) { taken += d.id; quitted(d, s, l); drop(d.id); said[d.id] = LEFT } }
                else if (!s.on && d.id !in light || effects.containsKey(d.id)) { taken += d.id; said[d.id] = LEFT }
                took[d.id] = System.nanoTime() - began
            } catch (_: IOException) { missed(d.id) }
        }
        val go = ready.filter { !said.containsKey(it.id) }
        keep { old -> old + go.filter { it.id !in old && it.id !in taken }.associate { it.id to snapshot(listOf(lamps.getValue(it.id))).getJSONObject(0) } }
        each(go) { step ->
            val d = lamps.getValue(step.id); val began = System.nanoTime(); val bright = step.bright.coerceIn(5, 100)
            val values = LinkedHashMap<String, Any>()
            if (!states.getValue(d.id).on) d.switches.forEach { values[it] = true }
            d.mode?.let { values[it] = if (d.colour != null) "colour" else "white" }
            if (d.colour != null) values[d.colour] = listOf(step.hue.mod(360), step.saturation.coerceIn(0, 100), bright) else values[d.bright!!] = raw(bright, d.range(d.bright))
            val sent = JSONObject()
            values.forEach { (name, value) -> sent.put(d.points.getValue(name).toString(), if (value is List<*>) hex(d, value) else value) }
            try {
                // The person may have taken it over meanwhile: their choice comes first.
                val done = wifi(d, keep = true, quick = true) { if (d.id in taken) false else { it.set(sent); true } }
                if (done) { read(d, points(d, sent), "wifi"); glowing[d.id] = Glow(d.id, step.hue.mod(360), step.saturation.coerceIn(0, 100), bright); mute.remove(d.id); said[d.id] = ((took.getValue(d.id) + System.nanoTime() - began) / 1_000_000).toInt() } else said[d.id] = LEFT
            } catch (_: IOException) { missed(d.id) }
        }
        return said
    }

    /** Does the lamp still carry what it was given? A very pale hue cannot be compared. */
    private fun ours(s: State, d: Device) = s.on && tinted(s, d)
    private fun tinted(s: State, d: Device): Boolean {
        val g = glowing[d.id] ?: return d.colour == null || s.coloured
        if (d.colour == null) return Math.abs(s.bright - g.bright) <= 3
        val apart = Math.abs(s.hue - g.hue).let { minOf(it, 360 - it) }
        return s.coloured && Math.abs(s.saturation - g.saturation) <= 12 && (apart <= 12 || g.saturation < 15)
    }

    /** Turned off during the song by another device: it stays off, but regains its setting. */
    private fun quitted(d: Device, s: State, l: JSONObject) { if (!s.on && tinted(s, d)) try { hush(d, l) } catch (_: TvException) {} }

    /** Turns the lamp off while also giving back its setting: turned on later, it does not keep a song's colour. */
    private fun hush(d: Device, l: JSONObject) {
        val values = LinkedHashMap<String, Any>(); d.switches.forEach { values[it] = false }
        val coloured = l.getBoolean("coloured"); val bright = l.getInt("bright").coerceIn(1, 100)
        d.mode?.let { values[it] = if (coloured) "colour" else "white" }
        if (coloured && d.colour != null) values[d.colour] = listOf(l.getInt("hue"), l.getInt("saturation"), bright) else if (d.bright != null) values[d.bright] = raw(bright, d.range(d.bright))
        order(d, values)
    }

    /** Gives these lamps, or all of them, their previous state back, unless someone has changed them since. */
    @Synchronized
    fun unglow(ids: Set<String>? = null) {
        val saved = before().filterKeys { ids == null || it in ids }; if (saved.isEmpty()) return
        each(saved.values.toList()) { l ->
            devices.firstOrNull { it.id == l.getString("id") }?.let { d ->
                try {
                    wifi(d, keep = true) { it.query() }.let { read(d, points(d, it), "wifi") }
                    val s = states.getValue(d.id)
                    if (d.id in taken) {} else if (ours(s, d)) { if (l.getBoolean("on")) restore(d, l) else hush(d, l) } else quitted(d, s, l)
                } catch (_: IOException) {} catch (_: TvException) {}
            }
            drop(l.getString("id"))
        }
        changed()
    }

    /** These lights receive an order from the person: some may have been following the music. */
    private fun release(list: List<Device>) { val following = before().keys; for (d in list) if (d.id in following) { taken += d.id; drop(d.id) } }

    /** A setting by hand ends the mood, without touching the other lights. */
    private fun stopFilm() { lastAct = ""; for (key in listOf(CINEMA, TINT)) if (store.get(key) != null) store.put(key, null) }

    // ---- Orders in French, already reduced by LocalCommands.plain

    /** Null if the sentence is not about the home. */
    fun command(t: String): (() -> String)? {
        if (CINEMA_ON.matches(t)) return { cinema(true) }
        if (CINEMA_OFF.matches(t)) return { cinema(false) }
        fun order(target: String, said: String, a: () -> JSONObject): (() -> String)? {
            val lights = find(target) ?: return if (ABOUT.containsMatchIn(target.replace(ARTICLES, "")) && !Regex("\\bet\\b|,|;|\\bpuis\\b").containsMatchIn(target)) ({ throw TvException(if (ready) "Je ne trouve pas cette lumière. Vérifie son nom ou sa pièce dans Zappette > Maison." else NOT_READY) }) else null
            return { stopFilm(); val rest = all(lights, a()); (if (lights.size == 1) label(lights[0]).name else "${lights.size} lumières") + " : $said." + rest }
        }
        MOOD.matchEntire(t)?.let { m ->
            val mood = MOODS.first { it.second.matches(m.groupValues[1]) }
            order(m.groupValues[2].ifEmpty { "lumieres" }, "ambiance " + m.groupValues[1]) { JSONObject().put("mood", mood.first) }?.let { return it }
        }
        ALTERNATE.matchEntire(t)?.let { m -> order(m.groupValues[1].ifEmpty { "lumieres" }, "couleurs qui alternent") { JSONObject().put("mood", "cycle") }?.let { return it } }
        ON.matchEntire(t)?.let { m -> order(m.groupValues[1], "allumé") { JSONObject().put("on", true) }?.let { return it } }
        OFF.matchEntire(t)?.let { m -> order(m.groupValues[1], "éteint") { JSONObject().put("on", false) }?.let { return it } }
        DIM.matchEntire(t)?.let { m -> order(m.groupValues[1], "tamisé") { JSONObject().put("bright", 20) }?.let { return it } }
        LEVEL.matchEntire(t)?.let { m ->
            val level = m.groupValues[2].toInt()
            if (level <= 100) order(m.groupValues[1], "$level %") { if (level == 0) JSONObject().put("on", false) else JSONObject().put("bright", level) }?.let { return it }
        }
        COLOUR.matchEntire(t)?.let { m ->
            val (target, colour) = m.destructured
            val (name, a) = COLOURS.first { it.first.matches(colour) }.second
            order(target, name) { JSONObject(a) }?.let { return it }
        }
        MORE.matchEntire(t)?.let { m ->
            val (verb, target) = m.destructured
            val up = verb.startsWith("m") || verb.startsWith("a")
            val lights = find(target) ?: return order(target, "") { JSONObject() }
            return {
                stopFilm()
                if (lights.any { states[it.id] == null }) refresh()
                val rest = lights.filter { it.bright != null }.ifEmpty { throw TvException("Cette lumière ne se tamise pas.") }
                    .map { d -> val s = states[d.id]; all(listOf(d), JSONObject().put("bright", ((s?.takeIf { it.on }?.bright ?: 0) + if (up) 25 else -25).coerceIn(5, 100))) }
                (if (up) "Lumière montée." else "Lumière baissée.") + rest.joinToString("")
            }
        }
        return null
    }

    /** Lights designated by a name, a room, "la lumière" or "le salon et la cuisine". */
    private fun find(words: String): List<Device>? {
        if (!ready) return null
        val target = words.trim().replace(ARTICLES, "").trim()
        if (target.isEmpty()) return null
        val all = devices.map { it to label(it) }
        all.filter { normalize(it.second.name) == normalize(target) }.map { it.first }.ifEmpty { null }?.let { return it }
        room(target, all)?.let { return it }
        GENERIC.matchEntire(target)?.let { m ->
            val where = m.groupValues[1].trim().replace(ARTICLES, "").trim()
            if (where.isEmpty()) return devices.filter(::isLight).ifEmpty { null }
            return room(where, all) ?: all.filter { normalize(it.second.name).endsWith(normalize(where)) }.map { it.first }.ifEmpty { null }
        }
        WALL_WORDS.matchEntire(target)?.let { m ->
            val where = normalize(m.groupValues[1].trim().replace(ARTICLES, "").trim())
            return all.filter { (d, l) -> d.wall && (where.isEmpty() || normalize(l.room) == where || normalize(l.name).endsWith(where)) }.map { it.first }.ifEmpty { null }
        }
        val parts = target.split(Regex("\\bet\\b")).map { it.trim() }
        if (parts.size < 2) return null
        return parts.flatMap { find(it) ?: return null }.distinct()
    }

    private fun room(name: String, all: List<Pair<Device, Label>>) = all.filter { it.second.room.isNotEmpty() && normalize(it.second.room) == normalize(name) && isLight(it.first) }.map { it.first }.ifEmpty { null }

    /** Tools offered to the AI. */
    val tools: List<Tool> = listOf(
        Tool(
            "home_status", "Lumières de la maison",
            "Liste les lumières, interrupteurs muraux et prises Smart Life de la maison : nom, pièce, état et ce qu'ils savent faire.",
            Tools.schema(), readOnly = true, needsTv = false,
        ) { status().toString() },
        Tool(
            "home_light", "Régler une lumière",
            "Allume, éteint ou règle une lumière, un interrupteur mural, une prise ou toutes les lumières d'une pièce. target est un nom ou une pièce de home_status, ou « lumières » pour toutes. " +
                "Une seule fonction de couleur à la fois : color ou warmth. Ne touche à une prise que si la personne la nomme. Une ampoule dont l'interrupteur est coupé se rallume seule : il n'y a rien à faire avant. " +
                "N'éteins pas un interrupteur qui alimente des ampoules connectées, sauf demande : elles n'obéiraient plus.",
            Tools.schema(
                "target" to Tools.string("Nom, pièce, ou « lumières »"),
                "on" to JSONObject().put("type", "boolean").put("description", "Allumer ou éteindre"),
                "brightness" to Tools.integer("Intensité en pourcentage ; 20 tamise", 1, 100),
                "warmth" to Tools.integer("Blanc, de 0 très chaud à 100 très froid", 0, 100),
                "color" to Tools.choice("Couleur", *COLOURS.map { it.second.first }.filter { "blanc" !in it }.toTypedArray()),
                "hue" to Tools.integer("Toute autre couleur : teinte de 0 à 359, à la place de color", 0, 359),
                "saturation" to Tools.integer("Avec hue : 0 pâle, 100 vif", 0, 100),
                "mood" to Tools.choice("Ambiance toute faite, à la place des autres réglages : normal, dim tamisée, read lecture, night veilleuse, disco boîte de nuit, cycle couleurs qui alternent, sunset coucher de soleil, ocean", *MOODS.map { it.first }.toTypedArray()),
                required = listOf("target"),
            ),
            needsTv = false,
        ) { a ->
            needed()
            val target = a.getString("target")
            val lights = find(LocalCommands.plain(target)) ?: throw TvException("Rien ne s'appelle « $target ». home_status donne les noms et les pièces.")
            val change = JSONObject()
            for ((from, to) in listOf("on" to "on", "brightness" to "bright", "warmth" to "warmth")) if (a.has(from)) change.put(to, a.get(from))
            if (a.has("color")) JSONObject((COLOURS.firstOrNull { it.second.first == a.getString("color") } ?: Tools.bad("color")).second.second).let { c -> c.keys().forEach { change.put(it, c.get(it)) } }
            if (a.has("hue")) change.put("hue", a.getInt("hue")).put("saturation", a.optInt("saturation", 100))
            if (a.has("mood")) { mood(a.getString("mood")); change.put("mood", a.getString("mood")) }
            if (change.length() == 0) throw TvException("Dis ce qu'il faut changer : on, brightness, warmth, color, hue ou mood.")
            stopFilm()
            "C'est fait pour ${lights.joinToString { label(it).name }}." + all(lights, change)
        },
        Tool(
            "home_show", "Composer une suite de couleurs",
            "Fait défiler en boucle des couleurs que tu choisis, pour une ambiance décrite librement : plage au coucher du soleil, forêt, Noël. Pour une ambiance fixe, utilise home_light. Seulement pour les lampes en couleur.",
            Tools.schema(
                "target" to Tools.string("Nom, pièce, ou « lumières »"),
                "colors" to JSONObject().put("type", "array").put("minItems", 2).put("maxItems", 8).put("description", "De 2 à 8 couleurs dans l'ordre")
                    .put("items", Tools.schema("hue" to Tools.integer("Teinte", 0, 359), "saturation" to Tools.integer("0 pâle, 100 vif", 0, 100), required = listOf("hue", "saturation"))),
                "transition" to Tools.choice("fade fondu, jump net", "fade", "jump"),
                "speed" to Tools.integer("1 très lent, 100 rapide ; 20 pour une ambiance calme", 1, 100),
                required = listOf("target", "colors"),
            ),
            needsTv = false,
        ) { a ->
            needed()
            val lights = (find(LocalCommands.plain(a.getString("target"))) ?: throw TvException("Rien ne s'appelle « ${a.getString("target")} ». home_status donne les noms et les pièces.")).filter { it.colour != null }
                .ifEmpty { throw TvException("Aucune de ces lumières n'a de couleurs.") }
            val colours = a.getJSONArray("colors").map { JSONArray(listOf(it.getInt("hue"), it.getInt("saturation"))) }
            if (colours.size !in 2..8) Tools.bad("colors")
            stopFilm()
            val failed = all(lights, JSONObject().put("effect", "custom").put("colours", JSONArray(colours)).put("jump", a.optString("transition") == "jump").put("speed", a.optInt("speed", 25)))
            "C'est lancé sur ${lights.joinToString { label(it).name }}." + (if (lights.any { it.scene == null }) " Une de ces lampes ne sait pas enchaîner seule : elle s'arrêtera si Zappette se ferme." else "") + failed
        },
        Tool(
            "home_cinema", "Ambiance cinéma",
            "Baisse les lumières allumées pour un film (on), ou les remet comme avant (off).",
            Tools.schema("action" to Tools.choice("on ou off", "on", "off"), "room" to Tools.string("Pièce, toutes si absent"), required = listOf("action")),
            needsTv = false,
        ) { a ->
            val room = a.optString("room").trim()
            val known = devices.map { label(it).room }.firstOrNull { it.isNotEmpty() && normalize(it) == normalize(room) }
            if (room.isNotEmpty() && known == null) throw TvException("Aucune pièce ne s'appelle « $room ».")
            cinema(when (a.getString("action")) { "on" -> true; "off" -> false; else -> Tools.bad("action") }, known.orEmpty())
        },
    )

    companion object {
        const val DIMMED = 8
        fun knows(act: String) = act in listOf("on", "off", "cinema") || MOODS.any { it.first == act }
        private const val TINT = "home.tint"
        private const val GLOW = "home.glow"
        const val LEFT = -1
        const val MUTE = -2
        const val ACCOUNT = "home.account"
        const val DEVICES = "home.devices"
        const val HOSTS = "home.hosts"
        const val LABELS = "home.labels"
        const val OTHERS = "home.others"
        const val BUTTONS = "home.buttons"
        const val CINEMA = "home.cinema"
        /** Time left for a bulb to start after the power returns, in milliseconds. */
        const val WAKING = 14_000L
        /** How long a connection is kept after an order, in nanoseconds. */
        const val HOLD = 1_200_000_000L
        val NEWER = setOf("bright_value", "temp_value", "colour_data", "scene_data")
        val closer: java.util.concurrent.ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "lumieres").apply { isDaemon = true } }

        /** Colour sequences: hue and saturation, with a sharp or faded transition. */
        class Effect(val jump: Boolean, val slow: Long, val fast: Long, val colours: List<Pair<Int, Int>>)
        val EFFECTS = mapOf(
            // At most two changes per second: any faster, flashes become dangerous for photosensitive people.
            "disco" to Effect(true, 2000, 500, listOf(300 to 100, 200 to 100, 0 to 100, 120 to 100, 270 to 100, 50 to 100, 330 to 90, 225 to 100)),
            "cycle" to Effect(false, 9000, 1500, listOf(0 to 100, 40 to 100, 80 to 100, 130 to 100, 180 to 100, 225 to 100, 275 to 100, 325 to 100)),
            "sunset" to Effect(false, 12000, 3000, listOf(18 to 100, 32 to 95, 5 to 100, 340 to 80)),
            "ocean" to Effect(false, 12000, 3000, listOf(190 to 100, 215 to 100, 170 to 85, 240 to 90)),
        )
        /** Ready-made moods: words recognised, then setting. */
        val MOODS = listOf(
            Triple("normal", Regex("normale?s?"), "{\"white\":true,\"bright\":100,\"warmth\":45}"),
            Triple("dim", Regex("tamisee?s?|douces?|detente|cosy"), "{\"white\":true,\"bright\":20,\"warmth\":0}"),
            Triple("read", Regex("lecture|travail"), "{\"white\":true,\"bright\":85,\"warmth\":60}"),
            Triple("night", Regex("veilleuse"), "{\"white\":true,\"bright\":2,\"warmth\":0}"),
            Triple("disco", Regex("(?:boite|club) de nuit|disco(?:theque)?|fete|club|soiree dansante"), "{\"effect\":\"disco\"}"),
            Triple("cycle", Regex("arc en ciel|arc-en-ciel|multicolore|couleurs? (?:qui )?(?:alternent|tournent|changent|alternees?|changeantes?)"), "{\"effect\":\"cycle\"}"),
            Triple("sunset", Regex("coucher? de soleil"), "{\"effect\":\"sunset\"}"),
            Triple("ocean", Regex("ocean|mer|lagon"), "{\"effect\":\"ocean\"}"),
        )
        val MOOD = Regex("(?:(?:mets?|lance|active|passe|je veux|allume)(?: en| une?| le| la| l')? ?)?(?:mode|ambiance|lumieres?|eclairage)(?: en)? (" + MOODS.joinToString("|") { it.second.pattern } + ")(?: (?:dans |pour |a |au |aux |du |de |sur )?(.+))?")
        val ALTERNATE = Regex("(?:alterner?|fais (?:tourner|alterner|changer|defiler)|change[rz]?) (?:de |les )couleurs?(?: (?:dans |pour |a |au |aux |du |de |des |sur )?(.+))?")
        const val PAUSED = 45
        const val NOT_READY = "Aucune lumière n'est reliée. Dans Zappette, ouvre Zappette > Maison. Pour Claude Code sur le Mac, il faut y toucher « Piloter avec l'IA »."

        /** Tuya device families. Heaters, ovens, locks and shutters are not included: a misunderstood order would have other consequences there. */
        val LIGHTS = setOf("dj", "xdd", "fwd", "dc", "dd", "gyd", "tyndj", "tgq", "sxd")
        val PLUGS = setOf("cz", "pc")
        /** Wall switches and modules hidden behind them; tgkg is a dimmer. */
        val WALLS = setOf("kg", "tgkg", "tdq", "cjkg")
        /** Wireless buttons: they send orders, but receive none. */
        val REMOTES = setOf("wxkg")
        val SWITCH = Regex("switch(_led)?(_\\d)?|switch_usb\\d")
        val GANG_BRIGHT = Regex("bright_value_\\d")
        val NOT_LAMP = Regex("chauff|radiateur|ballon|cumulus|clim|ventil|volet|store|rideau|portail|portillon|garage|porte|pompe|piscine|arros|box|routeur|internet|frigo|congel|four|machine|prise|alarme|camera|serrure")

        /** Usual numbers, if Tuya does not give the model's. */
        fun usual(codes: List<String>): Map<String, Int> {
            val recent = codes.any { it.endsWith("_v2") }
            val lamp = if (recent) mapOf("switch_led" to 20, "work_mode" to 21, "bright_value_v2" to 22, "temp_value_v2" to 23, "colour_data_v2" to 24, "scene_data_v2" to 25)
            else mapOf("switch_led" to 1, "work_mode" to 2, "bright_value" to 3, "temp_value" to 4, "colour_data" to 5)
            val other = mapOf("switch" to 1, "switch_1" to 1, "switch_2" to 2, "switch_3" to 3, "switch_4" to 4, "switch_5" to 5, "switch_6" to 6, "switch_led_1" to 1, "bright_value_1" to 2, "switch_led_2" to 7, "bright_value_2" to 8)
            return (lamp + other).filterKeys { it in codes }
        }

        val CINEMA_ON = Regex("(?:(?:mets?|lance|active|passe|allume)(?: en)? )?(?:le |l'|les )?(?:mode|lumieres?|ambiance) cinema")
        val CINEMA_OFF = Regex("(?:fin|arrete|termine|coupe|quitte|sors|desactive)\\b.*\\b(?:mode|lumieres?|ambiance|du) cinema")
        val ON = Regex("(?:r?allumer?|rallumez?|allumez) (.+)")
        val OFF = Regex("(?:eteins?|eteindre|eteignez|coupe) (.+)")
        val DIM = Regex("tamise[rz]? (.+)")
        val LEVEL = Regex("(?:(?:mets?|regle|passe|baisse|monte|augmente|diminue|allume|tamise) )?(.+?) a (\\d{1,3})(?: ?pour ?cents?)?")
        val MORE = Regex("(monte|augmente|baisse|diminue) (.+)")
        val COLOUR = Regex("(?:(?:mets?|passe|allume) )?(.+?)(?: en)? (bleue?s?|rouges?|verte?s?|jaunes?|oranges?|roses?|violet(?:te)?s?|turquoises?|blanc(?:he)?s?(?: (?:chaude?s?|froide?s?))?)")
        val COLOURS = listOf(
            Regex("rouges?") to ("rouge" to "{\"hue\":0,\"saturation\":100}"),
            Regex("oranges?") to ("orange" to "{\"hue\":28,\"saturation\":100}"),
            Regex("jaunes?") to ("jaune" to "{\"hue\":52,\"saturation\":95}"),
            Regex("verte?s?") to ("vert" to "{\"hue\":125,\"saturation\":100}"),
            Regex("turquoises?") to ("turquoise" to "{\"hue\":175,\"saturation\":90}"),
            Regex("bleue?s?") to ("bleu" to "{\"hue\":225,\"saturation\":100}"),
            Regex("violet(?:te)?s?") to ("violet" to "{\"hue\":275,\"saturation\":95}"),
            Regex("roses?") to ("rose" to "{\"hue\":328,\"saturation\":70}"),
            Regex("blanc.* froid.*") to ("blanc froid" to "{\"warmth\":100}"),
            Regex("blanc.* chaud.*") to ("blanc chaud" to "{\"warmth\":0}"),
            Regex("blanc.*") to ("blanc" to "{\"warmth\":50}"),
        )
        val ABOUT = Regex("^(?:tou(?:te)?s? )?(?:les )?(?:lumieres?|lampes?|ampoules?|eclairage|interrupteurs?)\\b")
        val GENERIC = Regex("(?:toutes? )?(?:les )?(?:lumieres?|lampes?|ampoules?|eclairage)( .+)?")
        val WALL_WORDS = Regex("(?:tous? )?(?:les )?interrupteurs?( .+)?")
        val ARTICLES = Regex("^(?:(?:de la|de l'|du|des|de|dans|les?|la|l'|mes|ma|mon|au|aux) ?(?<=[ ']))+")
    }
}
