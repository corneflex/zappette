package fr.zappette.core

import java.io.IOException
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Un rendez-vous, déjà placé dans le temps. Une journée entière va de minuit à minuit. */
data class Event(val title: String, val start: Long, val end: Long, val allDay: Boolean, val place: String, val notes: String = "")

/** Lit un agenda au format iCalendar, celui de « l'adresse secrète » de Google Agenda, d'iCloud ou d'Outlook. Lecture seule. */
class Agenda(private val zone: ZoneId = ZoneId.of("Europe/Paris")) {

    fun fetch(address: String, from: Long, to: Long): List<Event> {
        val r = try { http(address, max = 16 * 1024 * 1024) } catch (e: IOException) { throw TvException("L'agenda est inaccessible pour le moment.", e) }
        if (r.status == 404 || r.status == 403) throw TvException("L'adresse de l'agenda n'est plus valable. Recopie-la depuis Google Agenda.")
        if (r.status != 200) throw TvException("L'agenda ne répond pas (HTTP ${r.status}).")
        val text = r.text
        if (!text.trimStart().startsWith("BEGIN:VCALENDAR")) throw TvException("Cette adresse n'est pas celle d'un agenda au format iCal.")
        return parse(text, from, to)
    }

    private class Raw(val uid: String, val title: String, val place: String, val notes: String, val start: LocalDateTime, val zone: ZoneId, val minutes: Long, val allDay: Boolean, val rule: String, val skipped: Set<Long>, val extra: List<LocalDateTime>, val replaces: Long?)

    fun parse(text: String, from: Long, to: Long): List<Event> {
        val raws = ArrayList<Raw>()
        var fields: ArrayList<Pair<String, String>>? = null
        var depth = 0
        for (line in unfold(text)) {
            when {
                line == "BEGIN:VEVENT" -> { fields = ArrayList(); depth = 0 }
                line == "END:VEVENT" -> { fields?.let { f -> try { read(f)?.let(raws::add) } catch (_: DateTimeException) {} catch (_: NumberFormatException) {} catch (_: IndexOutOfBoundsException) {} }; fields = null }
                fields != null && line.startsWith("BEGIN:") -> depth++ // les alarmes ont leurs propres champs
                fields != null && line.startsWith("END:") -> depth--
                fields != null && depth == 0 -> { val at = colon(line); if (at > 0) fields!!.add(line.substring(0, at) to line.substring(at + 1)) }
            }
        }
        val moved = HashMap<String, MutableSet<Long>>()
        for (r in raws) if (r.replaces != null) moved.getOrPut(r.uid) { HashSet() }.add(r.replaces)
        val found = ArrayList<Event>()
        for (r in raws) {
            val times = if (r.rule.isEmpty() || r.replaces != null) listOf(r.start) + r.extra else occurrences(r, to) + r.extra
            for (t in times.distinct()) {
                val start = t.atZone(r.zone).toInstant().toEpochMilli()
                if (r.replaces == null && (start in r.skipped || moved[r.uid]?.contains(start) == true)) continue
                // Une journée entière garde ses bornes à minuit même au changement d'heure.
                val end = if (r.allDay) t.plusMinutes(r.minutes).atZone(r.zone).toInstant().toEpochMilli() else start + r.minutes * 60_000
                if ((end > from || start >= from) && start < to) found.add(Event(r.title, start, end, r.allDay, r.place, r.notes))
            }
        }
        return found.distinct().sortedBy { it.start }
    }

    /** Une ligne trop longue se poursuit à la suivante, qui commence alors par une espace. */
    private fun unfold(text: String): List<String> {
        val out = ArrayList<String>()
        val line = StringBuilder()
        for (part in text.lineSequence()) {
            if (part.startsWith(" ") || part.startsWith("\t")) line.append(part, 1, part.length)
            else { if (line.isNotEmpty()) out.add(line.toString()); line.setLength(0); line.append(part) }
        }
        if (line.isNotEmpty()) out.add(line.toString())
        return out
    }

    /** Le premier deux-points hors des guillemets sépare le nom de la valeur. */
    private fun colon(line: String): Int {
        var quoted = false
        for (i in line.indices) if (line[i] == '"') quoted = !quoted else if (line[i] == ':' && !quoted) return i
        return -1
    }

    private fun read(fields: List<Pair<String, String>>): Raw? {
        fun all(name: String) = fields.filter { it.first.substringBefore(';') == name }
        fun value(name: String) = all(name).firstOrNull()?.second.orEmpty()
        if (value("STATUS") == "CANCELLED") return null
        val begin = all("DTSTART").firstOrNull() ?: return null
        val allDay = 'T' !in begin.second
        val z = zoneOf(begin)
        val start = local(begin.second)
        val stop = all("DTEND").firstOrNull()
        val minutes = when {
            stop != null && allDay -> ChronoUnit.MINUTES.between(start, local(stop.second))
            stop != null -> (instant(stop, zoneOf(stop)) - instant(begin, z)) / 60_000
            value("DURATION").isNotEmpty() -> duration(value("DURATION"))
            else -> if (allDay) 1440L else 0L
        }.coerceAtLeast(0)
        val skipped = all("EXDATE").flatMap { f -> f.second.split(',').map { instant(f.first to it, zoneOf(f.first to it)) } }.toSet()
        val extra = all("RDATE").filter { "PERIOD" !in it.first }.flatMap { f -> f.second.split(',').map { Instant.ofEpochMilli(instant(f.first to it, zoneOf(f.first to it))).atZone(z).toLocalDateTime() } }
        val replaces = all("RECURRENCE-ID").firstOrNull()?.let { instant(it, zoneOf(it)) }
        return Raw(value("UID"), unescape(value("SUMMARY")).ifEmpty { "Occupé" }, unescape(value("LOCATION")), notes(value("DESCRIPTION")), start, z, minutes, allDay, value("RRULE"), skipped, extra, replaces)
    }

    private fun zoneOf(f: Pair<String, String>): ZoneId {
        if (f.second.endsWith("Z")) return ZoneOffset.UTC
        val name = Regex("TZID=\"?([^\";]+)").find(f.first)?.groupValues?.get(1) ?: return zone
        // Outlook nomme les fuseaux à sa manière.
        return try { ZoneId.of(WINDOWS[name] ?: name) } catch (_: DateTimeException) { zone }
    }

    private fun local(v: String): LocalDateTime {
        val d = LocalDate.of(v.substring(0, 4).toInt(), v.substring(4, 6).toInt(), v.substring(6, 8).toInt())
        return if (v.length < 13) d.atStartOfDay() else d.atTime(LocalTime.of(v.substring(9, 11).toInt(), v.substring(11, 13).toInt()))
    }

    private fun instant(f: Pair<String, String>, z: ZoneId) = local(f.second.trim()).atZone(z).toInstant().toEpochMilli()

    private fun duration(v: String): Long {
        val m = Regex("P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:\\d+S)?)?").matchEntire(v.removePrefix("+")) ?: return 0
        val (w, d, h, min) = m.destructured
        fun n(s: String) = s.toLongOrNull() ?: 0
        return ((n(w) * 7 + n(d)) * 24 + n(h)) * 60 + n(min)
    }

    private fun occurrences(r: Raw, to: Long): List<LocalDateTime> {
        val rule = r.rule.split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val every = (rule["INTERVAL"]?.toLongOrNull() ?: 1).coerceAtLeast(1)
        val count = rule["COUNT"]?.toIntOrNull() ?: Int.MAX_VALUE
        val until = rule["UNTIL"]?.let { u ->
            if ('T' in u) local(u).atZone(if (u.endsWith("Z")) ZoneOffset.UTC else r.zone).toInstant().toEpochMilli()
            else local(u).plusDays(1).atZone(r.zone).toInstant().toEpochMilli() - 1
        } ?: Long.MAX_VALUE
        val limit = minOf(to, until)
        val days = rule["BYDAY"]?.split(',').orEmpty().mapNotNull { d -> DAYS[d.takeLast(2)]?.let { (d.dropLast(2).toIntOrNull() ?: 0) to it } }
        val monthDays = rule["BYMONTHDAY"]?.split(',').orEmpty().mapNotNull(String::toIntOrNull)
        val months = rule["BYMONTH"]?.split(',').orEmpty().mapNotNull(String::toIntOrNull)
        val positions = rule["BYSETPOS"]?.split(',').orEmpty().mapNotNull(String::toIntOrNull)
        val firstDay = DAYS[rule["WKST"]] ?: DayOfWeek.MONDAY
        val origin = r.start.toLocalDate()
        val out = ArrayList<LocalDateTime>()
        var made = 0
        for (turn in 0L until 20_000L) {
            val step = turn * every
            val period: LocalDate
            val dates: List<LocalDate> = when (rule["FREQ"]) {
                "DAILY" -> { period = origin.plusDays(step); listOf(period).filter { d -> days.isEmpty() || days.any { it.second == d.dayOfWeek } } }
                "WEEKLY" -> {
                    period = origin.with(TemporalAdjusters.previousOrSame(firstDay)).plusWeeks(step)
                    val wanted = if (days.isEmpty()) listOf(origin.dayOfWeek) else days.map { it.second }
                    (0L..6L).map(period::plusDays).filter { it.dayOfWeek in wanted }
                }
                "MONTHLY" -> { period = origin.withDayOfMonth(1).plusMonths(step); month(period, days, monthDays, origin.dayOfMonth) }
                "YEARLY" -> {
                    period = origin.withDayOfYear(1).plusYears(step)
                    (if (months.isEmpty()) listOf(origin.monthValue) else months.sorted()).flatMap { month(period.withMonth(it), days, monthDays, origin.dayOfMonth) }
                }
                else -> return listOf(r.start) // à la minute ou à l'heure : hors sujet pour un agenda affiché
            }.filter { months.isEmpty() || it.monthValue in months }
            if (period.atStartOfDay(r.zone).toInstant().toEpochMilli() > limit) break
            val chosen = if (positions.isEmpty()) dates else positions.mapNotNull { p -> dates.getOrNull(if (p > 0) p - 1 else dates.size + p) }.sorted()
            for (d in chosen) {
                if (d < origin) continue
                val at = d.atTime(r.start.toLocalTime())
                if (made >= count || at.atZone(r.zone).toInstant().toEpochMilli() > limit) return out
                made++
                out.add(at)
            }
        }
        return out
    }

    private fun month(first: LocalDate, days: List<Pair<Int, DayOfWeek>>, monthDays: List<Int>, fallback: Int): List<LocalDate> {
        val length = first.lengthOfMonth()
        val all = (1..length).map(first::withDayOfMonth)
        if (monthDays.isNotEmpty()) {
            val wanted = monthDays.map { if (it < 0) length + 1 + it else it }
            return all.filter { it.dayOfMonth in wanted && (days.isEmpty() || days.any { d -> d.second == it.dayOfWeek }) }
        }
        if (days.isEmpty()) return if (fallback <= length) listOf(first.withDayOfMonth(fallback)) else emptyList()
        return days.flatMap { (rank, day) ->
            val same = all.filter { it.dayOfWeek == day }
            if (rank == 0) same else listOfNotNull(same.getOrNull(if (rank > 0) rank - 1 else same.size + rank))
        }.distinct().sorted()
    }

    /** Description du rendez-vous, en texte simple : Google y laisse parfois des balises. */
    private fun notes(v: String) = Regex("\\\\([nN,;\\\\])").replace(v) { m -> if (m.groupValues[1].lowercase() == "n") "\n" else m.groupValues[1] }
        .replace(Regex("(?i)<br\\s*/?>|</(?:p|div|li)>"), "\n").replace(Regex("<[^>]{0,500}>"), "").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace(Regex("[ \\t]+"), " ").replace(Regex(" ?\n[ \n]*"), "\n").trim().let { if (it.length > 600) it.take(600).trimEnd() + "…" else it }

    private fun unescape(v: String) = Regex("\\\\([nN,;\\\\])").replace(v) { m -> if (m.groupValues[1].lowercase() == "n") " " else m.groupValues[1] }.trim()

    private companion object {
        val DAYS = mapOf("MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY)
        val WINDOWS = mapOf("Romance Standard Time" to "Europe/Paris", "W. Europe Standard Time" to "Europe/Berlin", "GMT Standard Time" to "Europe/London", "Central Europe Standard Time" to "Europe/Budapest")
    }
}
