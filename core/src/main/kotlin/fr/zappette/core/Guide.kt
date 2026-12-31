package fr.zappette.core

import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory

/** [rating] : étoiles de Télérama, de 1 à 5, ou 0. [image] : adresse d'une photo, où %d vaut la hauteur, ou « ». */
data class Show(
    val start: Long, val end: Long, val title: String, val category: String, val description: String,
    val rating: Int = 0, val image: String = "", val adult: Boolean = false,
    /** Épisode, année, réalisation et distribution, quand le guide les donne. */
    val credits: String = "",
)

/**
 * Programmes de la TNT et de quelques autres chaînes, au format XMLTV, publiés chaque jour par le projet Catch-up TV & More.
 * Un fichier par jour (250 Ko compressé), réduit à l'essentiel puis gardé sur l'appareil.
 */
class Guide(
    private val store: Store,
    private val base: String = "https://raw.githubusercontent.com/Catch-up-TV-and-More/xmltv/master/tv_guide_fr_",
    val now: () -> Long = System::currentTimeMillis,
    /** Programme d'une chaîne absente de ce guide, autour d'une heure donnée. */
    private val elsewhere: (String, Long) -> List<Show> = { _, _ -> emptyList() },
) {
    private val days = HashMap<String, Map<String, List<Show>>>()

    init {
        // Les copies d'avant la 1.16 n'ont ni notes, ni images, ni distribution.
        if (store.get("guide.format") != "3") {
            store.get("guide.days").orEmpty().split(',').filter(String::isNotEmpty).forEach { store.putBlob("guide.$it", null); store.put("guide.$it", null) }
            store.put("guide.days", null)
            store.put("guide.format", "3")
        }
    }

    /** Émission à l'antenne à cet instant, ou null si le guide ne connaît pas la chaîne. */
    fun at(channel: String, time: Long): Show? = shows(channel, time).firstOrNull { time >= it.start && time < it.end }

    fun after(channel: String, time: Long): Show? = shows(channel, time).firstOrNull { it.start >= time }

    /** Le programme de la soirée : la première émission longue autour de 21 h 15, pas la météo qui la précède. */
    fun evening(channel: String, tomorrow: Boolean = false): Show? {
        val prime = clock(21, 15) + if (tomorrow) DAY else 0
        val candidates = shows(channel, prime).filter { it.end > prime + HOUR / 4 }
        return candidates.firstOrNull { it.start < prime + HOUR && it.end - it.start >= 35 * 60_000L } ?: candidates.firstOrNull()
    }

    /** Vrai si le guide connaît la chaîne sans aller chercher [elsewhere]. */
    fun covers(channel: String): Boolean = try { normalize(channel) in day(now()) } catch (_: TvException) { false }

    /**
     * Trois idées pour la soirée, une par chaîne : les étoiles de Télérama d'abord, puis les favorites et les films.
     * Tard le soir, ce qui commence dans les trois heures.
     */
    fun picks(channels: List<Channel>, count: Int = 3, ranked: Boolean = false): List<Pair<Channel, Show>> {
        val late = now() > clock(22, 45)
        val from = if (late) now() - HOUR / 4 else maxOf(clock(20, 45), now() - HOUR / 4)
        val to = if (late) now() + 3 * HOUR else clock(23, 15)
        return channels.flatMap { c -> shows(c.name, from).map { c to it } }
            .filter { (_, s) -> s.start in from..to && s.end - s.start >= 35 * 60_000L && !s.adult && s.category !in DULL }
            .sortedByDescending { (c, s) -> (if (s.rating > 0) s.rating * 2 else 4) + (if (c.favorite) 2 else 0) + (if (s.category == "film") 2 else 0) + (if (s.category in RICH) 1 else 0) }
            .distinctBy { (c, _) -> c.number }
            .distinctBy { (_, s) -> normalize(s.title) }
            .take(count)
            .let { if (ranked) it else it.sortedBy { (_, s) -> s.start } }
    }

    /** Films de la soirée notés au moins [stars] par Télérama, le meilleur d'abord. */
    fun topFilms(channels: List<Channel>, stars: Int, count: Int = 3): List<Pair<Channel, Show>> {
        val from = clock(20, 30)
        val to = clock(23, 0)
        return channels.flatMap { c -> between(c.name, from, to).map { c to it } }
            .filter { (_, s) -> s.category == "film" && s.rating >= stars && s.start in from..to && !s.adult }
            .sortedByDescending { (c, s) -> s.rating * 2 + if (c.favorite) 1 else 0 }
            .distinctBy { (_, s) -> normalize(s.title) }
            .take(count)
    }

    /** Émissions dont le titre contient [query], de maintenant à demain soir. */
    fun search(channels: List<Channel>, query: String): List<Pair<Channel, Show>> {
        val wanted = normalize(query)
        if (wanted.length < 2) return emptyList()
        val end = clock(23, 59) + DAY
        return channels.flatMap { c -> between(c.name, now(), end).filter { !it.adult && wanted in normalize(it.title) }.map { c to it } }
            .sortedBy { (_, s) -> s.start }
    }

    /** Tout ce qui passe sur une chaîne entre deux heures, y compris ce qui a commencé avant. */
    fun between(channel: String, from: Long, to: Long): List<Show> {
        val found = ArrayList<Show>()
        var failure: TvException? = null
        // Une émission de nuit se trouve dans le fichier de la veille ; six heures d'écart suffisent, chaque lecture rend aussi la suite.
        var time = from - 3 * HOUR
        while (time < to) {
            try { found += shows(channel, time) } catch (e: TvException) { failure = e }
            time += 6 * HOUR
        }
        if (found.isEmpty()) failure?.let { throw it }
        return found.filter { it.end > from && it.start < to }.distinctBy { it.start }.sortedBy { it.start }
    }

    /** Aujourd'hui à cette heure de Paris. */
    fun clock(hour: Int, minute: Int): Long = Calendar.getInstance(PARIS).apply {
        timeInMillis = now()
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun shows(channel: String, time: Long): List<Show> {
        val key = normalize(channel)
        val today = try { day(time)[key] } catch (e: TvException) { elsewhere(channel, time).ifEmpty { throw e } } ?: return elsewhere(channel, time)
        // Juste après minuit, l'émission en cours a commencé la veille : elle n'est que dans le fichier d'hier.
        if (today.none { it.start <= time }) {
            val before = try { day(time - DAY)[key].orEmpty() } catch (_: TvException) { emptyList() }
            return (before + today).distinctBy { it.start }.sortedBy { it.start }
        }
        // En fin de soirée, la suite se trouve dans le fichier du lendemain.
        if (today.none { it.start >= time }) {
            val next = try { day(time + DAY)[key].orEmpty() } catch (_: TvException) { emptyList() }
            return (today + next).distinctBy { it.start }.sortedBy { it.start }
        }
        return today
    }

    @Synchronized
    private fun day(time: Long): Map<String, List<Show>> {
        val name = format("yyyyMMdd").format(Date(time))
        days[name]?.let { return it }
        val saved = store.get("guide.$name")?.toLongOrNull()
        val cached = if (saved != null) store.getBlob("guide.$name") else null
        val fresh = cached != null && now() - saved!! < 12 * HOUR
        val data = if (fresh) decode(cached!!) else try {
            download(name).also { remember(name, it) }
        } catch (e: TvException) {
            if (cached != null) decode(cached) else throw e
        }
        days[name] = data
        return data
    }

    private fun remember(name: String, data: Map<String, List<Show>>) {
        store.putBlob("guide.$name", encode(data))
        store.put("guide.$name", now().toString())
        val known = (store.get("guide.days").orEmpty().split(',') + name).filter(String::isNotEmpty).distinct().sorted()
        val yesterday = format("yyyyMMdd").format(Date(now() - DAY))
        val (old, kept) = known.partition { it < yesterday }
        old.forEach { store.putBlob("guide.$it", null); store.put("guide.$it", null); days.remove(it) }
        store.put("guide.days", kept.joinToString(","))
    }

    private fun download(name: String): Map<String, List<Show>> {
        val connection = URL("$base$name.xml").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            if (connection.responseCode == 404) throw TvException("Le guide TV de ce jour n'est pas encore publié.")
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.use(::parse)
        } catch (e: IOException) {
            throw TvException("Le guide TV est inaccessible pour le moment. Vérifie la connexion Internet.", e)
        } catch (e: org.xml.sax.SAXException) {
            throw TvException("Le guide TV reçu est illisible. Réessaie plus tard.", e)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        val PARIS: TimeZone = TimeZone.getTimeZone("Europe/Paris")

        /** Noms du guide qui diffèrent de ceux de la TNT. */
        private val DULL = setOf("journal", "meteo", "jeunesse", "autre", "divers", "fin", "programmeindetermine", "emissionreligieuse", "loterie", "hippisme", "clips", "")
        private val RICH = setOf("documentaire", "serie", "telefilm", "sport", "musique", "theatre", "spectacle")
        private val SPORT = Regex("sport|hockey|basket|football|rugby|tennis")

        /** Un seul vocabulaire pour les genres des deux guides. */
        internal fun genre(category: String): String = normalize(category).let {
            when {
                SPORT.containsMatchIn(it) -> "sport"
                it == "dessinanime" || it == "emissionjeunesse" -> "jeunesse"
                it == "concert" || it == "emissionmusicale" || it == "opera" -> "musique"
                it == "feuilleton" -> "serie"
                it == "divertissementhumour" || it == "varietes" -> "divertissement"
                else -> it
            }
        }

        private val PICTURE = Regex("https://focus\\.telerama\\.fr/[\\w./-]+")
        private val RENAMED = mapOf("lachaineparlementaire" to "lcp", "cherie25" to "rmclife")

        private fun format(pattern: String) = SimpleDateFormat(pattern, Locale.FRANCE).apply { timeZone = PARIS }
        fun hour(time: Long): String = format("H'h'mm").format(Date(time))

        /** Heures XMLTV : « 20261228201000 » en UTC, ou suivi d'un décalage comme « +0100 ». */
        internal fun time(text: String): Long {
            val utc = SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val base = utc.parse(text.take(14))!!.time
            val offset = Regex("([+-])(\\d{2})(\\d{2})").find(text.drop(14)) ?: return base
            val (sign, hours, minutes) = offset.destructured
            return base - (if (sign == "+") 1 else -1) * (hours.toLong() * 60 + minutes.toLong()) * 60_000L
        }

        internal fun parse(input: InputStream): Map<String, List<Show>> {
            val names = HashMap<String, String>()
            val shows = HashMap<String, ArrayList<Show>>()
            SAXParserFactory.newInstance().newSAXParser().parse(input, object : DefaultHandler() {
                private val text = StringBuilder()
                private var channel = ""
                private var start = 0L
                private var end = 0L
                private var inShow = false
                private var stars = 0
                private val actors = ArrayList<String>()
                private val directors = ArrayList<String>()
                private val fields = HashMap<String, String>()

                override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
                override fun characters(chars: CharArray, from: Int, length: Int) { text.append(chars, from, length) }

                // Selon l'analyseur (Android ou JVM), le nom de la balise arrive dans l'un ou l'autre paramètre.
                override fun startElement(uri: String?, local: String?, qualified: String?, a: Attributes) {
                    text.setLength(0)
                    when (tag(local, qualified)) {
                        "icon" -> if (inShow) a.getValue("src")?.takeIf(PICTURE::matches)?.let { fields["icon"] = it }
                        "channel" -> channel = a.getValue("id").orEmpty()
                        "programme" -> {
                            fields.clear()
                            inShow = true
                            actors.clear()
                            directors.clear()
                            channel = a.getValue("channel").orEmpty()
                            start = time(a.getValue("start"))
                            end = time(a.getValue("stop"))
                        }
                    }
                }

                private fun tag(local: String?, qualified: String?) = if (qualified.isNullOrEmpty()) local.orEmpty() else qualified

                override fun endElement(uri: String?, local: String?, qualified: String?) {
                    val name = tag(local, qualified)
                    when (name) {
                        "display-name" -> normalize(text.toString()).let { names[channel] = RENAMED[it] ?: it }
                        "actor" -> actors.add(text.toString().trim())
                        "director" -> directors.add(text.toString().trim())
                        "title", "category", "desc", "date" -> if (name !in fields) fields[name] = text.toString().trim()
                        "value" -> Regex("\\s*([1-5])/5\\s*").matchEntire(text)?.let { stars = it.groupValues[1].toInt() }
                        "programme" -> {
                            shows.getOrPut(names[channel] ?: channel) { ArrayList() }.add(
                                Show(start, end, fields["title"].orEmpty(), genre(fields["category"].orEmpty()), shorten(fields["desc"].orEmpty()), stars, fields["icon"].orEmpty(),
                                    credits = credits(fields["date"].orEmpty().take(4), directors, actors)),
                            )
                            inShow = false
                            stars = 0
                        }
                    }
                }
            })
            return shows.mapValues { (_, list) -> list.sortedBy { it.start } }
        }

        private fun credits(year: String, directors: List<String>, actors: List<String>) = listOf(
            year, if (directors.isEmpty()) "" else "De " + directors.take(2).joinToString(), if (actors.isEmpty()) "" else "Avec " + actors.take(4).joinToString(),
        ).filter(String::isNotEmpty).joinToString(". ")

        internal fun shorten(text: String) = if (text.length <= 700) text else text.take(700).substringBeforeLast(' ') + "…"

        private fun encode(data: Map<String, List<Show>>): ByteArray {
            val root = JSONObject()
            data.forEach { (channel, list) ->
                root.put(channel, list.toJson { put("s", it.start).put("e", it.end).put("t", it.title).put("c", it.category).put("d", it.description).put("r", it.rating).put("i", it.image).put("p", it.credits) })
            }
            return root.toString().toByteArray(Charsets.UTF_8)
        }

        private fun decode(bytes: ByteArray): Map<String, List<Show>> {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            return root.keys().asSequence().associateWith { channel ->
                root.getJSONArray(channel).map { Show(it.getLong("s"), it.getLong("e"), it.getString("t"), it.getString("c"), it.getString("d"), it.optInt("r"), it.optString("i"), credits = it.optString("p")) }
            }
        }
    }
}

fun Show.toJson(): JSONObject = JSONObject()
    .put("title", title).put("start", start).put("end", end).put("from", Guide.hour(start)).put("to", Guide.hour(end))
    .put("category", category).put("description", description).put("rating", rating).put("credits", credits)
    // Free ne sert que certaines hauteurs, dont ces deux-là.
    .put("image", image.replace("%d", "200").replace("/952x634/", "/400x266/")).put("cover", image.replace("%d", "540"))

