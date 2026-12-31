package fr.zappette.core

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Télécommande de Zappette TV : une demande et sa réponse par connexion, chiffrées avec une clé propre à chaque appareil.
 * La TV commence par un nombre tiré au hasard, lié à la demande : une demande recopiée sur le Wi-Fi ne peut pas être rejouée.
 */
object Pilot {
    const val PORT = 8771
    /** Page du lien par lequel un appareil demande à piloter. */
    const val ASK = "piloter"
    const val CHALLENGE = 16
    private const val MAX = 64 * 1024
    /** Un album ou des propositions de vidéos pèsent plus qu'une demande : seule la réponse a droit à cette taille. */
    private const val MAX_ANSWER = 4 * 1024 * 1024
    const val OK = 1
    const val UNKNOWN = 0
    const val REFUSED = 2
    private val random = SecureRandom()

    /** Touches du lecteur, telles que player.js les nomme. */
    val KEYS = setOf("toggle", "play", "pause", "next", "previous", "back", "forward")
    val MUSIC = setOf("toggle", "next", "previous", "shuffle")
    val SPEEDS = listOf(0.75, 1.0, 1.25, 1.5, 2.0)

    fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)
    fun encode(key: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    fun decode(text: String): ByteArray? = try { Base64.getUrlDecoder().decode(text).takeIf { it.size == 32 } } catch (_: IllegalArgumentException) { null }

    private fun digest(use: String, key: ByteArray) = MessageDigest.getInstance("SHA-256").digest(use.toByteArray() + key)
    /** Désigne une clé sans la révéler. */
    fun id(key: ByteArray): ByteArray = digest("id", key).copyOf(8)
    /** Quatre chiffres, les mêmes sur la TV et sur l'appareil : la personne voit que la demande vient bien de lui. */
    fun check(key: ByteArray): String = digest("verif", key).let { d -> "%04d".format(((d[0].toInt() and 255 shl 8) + (d[1].toInt() and 255)) % 10_000) }

    fun seal(key: ByteArray, bound: ByteArray, content: JSONObject): ByteArray {
        val nonce = bytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(bound)
        return nonce + cipher.doFinal(content.toString().toByteArray(Charsets.UTF_8))
    }

    fun open(key: ByteArray, bound: ByteArray, sealed: ByteArray): JSONObject? {
        if (sealed.size < 29) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(bound)
            JSONObject(String(cipher.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8))
        } catch (_: GeneralSecurityException) { null } catch (_: JSONException) { null }
    }

    fun DataOutputStream.block(data: ByteArray) { writeInt(data.size); write(data) }
    fun DataInputStream.block(max: Int = MAX): ByteArray {
        val size = readInt()
        if (size !in 1..max) throw IOException("Taille inattendue")
        return ByteArray(size).also(::readFully)
    }

    /** Réponse d'une TV qui ne connaît pas, ou ne veut pas, cet appareil. */
    class Stranger(val refused: Boolean) : Exception()

    /** [IOException] si Zappette n'est pas à l'écran, [Stranger] si la TV ne connaît pas la clé. */
    fun exchange(host: String, port: Int, key: ByteArray, order: JSONObject, connect: Int = 2500, wait: Int = 25_000): JSONObject = Socket().use { s ->
        s.connect(InetSocketAddress(host, port), connect)
        s.soTimeout = wait
        s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream().buffered())
        val challenge = ByteArray(CHALLENGE).also(input::readFully)
        DataOutputStream(s.getOutputStream().buffered()).apply { write(id(key)); block(seal(key, challenge, order)); flush() }
        when (input.read()) {
            OK -> open(key, challenge + 'r'.code.toByte(), input.block(MAX_ANSWER)) ?: throw IOException("Réponse illisible")
            UNKNOWN -> throw Stranger(false)
            REFUSED -> throw Stranger(true)
            else -> throw IOException("Réponse inattendue")
        }
    }

    private const val HERE = "(?:dans|sur|avec) zappette(?: tv)?(?: sur (?:la |ma )?(?:tele|tv)(?:vision)?)?"
    private const val TV = "sur (?:la |ma )?(?:tele|tv)(?:vision)?"
    private val PHRASES = listOf<Pair<Regex, (String) -> JSONObject>>(
        Regex("(?:(?:re)?cherche|trouve)(?:[- ]moi)? (.+) $HERE") to { q -> order("search").put("query", q) },
        Regex("demande a claude (.+) (?:$TV|$HERE)") to { q -> order("ask").put("text", q) },
        Regex("demande (?:$TV|$HERE) a claude (.+)") to { q -> order("ask").put("text", q) },
        Regex("ajoute (?:la video )?(.+) a la suite(?: $HERE)?") to { q -> order("video").put("query", q).put("add", true) },
        Regex("(?:affiche|montre|ouvre)(?:[- ]moi)? la fiche (?:de |du film |de la serie |d')?(.+) (?:$TV|$HERE)") to { q -> order("film").put("title", q) },
        Regex("(?:mets|met|lance|joue|lis)(?:[- ]moi)? (?:la video |une video de |une video sur )?(.+) $HERE") to { q -> order("video").put("query", q) },
        Regex("(?:lance|mets|met|active|demarre|commence) (?:la |une )?(soiree film)(?: (?:$TV|$HERE))?") to { _ -> order("evening").put("on", true) },
        Regex("(?:arrete|stop|stoppe|termine|coupe|fin de) (?:la )?(soiree film)(?: (?:$TV|$HERE))?") to { _ -> order("evening").put("on", false) },
    )

    fun order(what: String): JSONObject = JSONObject().put("do", what)

    /** « cherche Miyazaki dans Zappette », « demande à Claude un film court sur la TV », « lance la soirée film ». */
    fun asked(plain: String): JSONObject? = PHRASES.firstNotNullOfOrNull { (shape, make) -> shape.matchEntire(plain.replace(Regex("\\s+"), " ").replace("demande a claude de ", "demande a claude "))?.let { make(it.groupValues[1].trim()) } }
}

/** Côté téléphone et Mac : envoie les demandes, ouvre Zappette sur la TV si besoin et s'y fait connaître la première fois. */
class PilotClient(
    private val store: Store,
    private val host: () -> String,
    /** Appli à l'écran de la TV, vide si inconnue. */
    private val screen: () -> String,
    /** Ouvre un lien sur la TV, par la télécommande déjà associée. */
    private val link: (String) -> Unit,
    private val device: String,
    private val port: Int = Pilot.PORT,
    /** La TV pose la question : à dire à la personne, avec le nombre qu'elle doit y lire. */
    private val onAsk: (String) -> Unit = {},
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val key: ByteArray by lazy {
        store.getSecret(KEY)?.let(Pilot::decode) ?: Pilot.bytes(32).also { store.putSecret(KEY, Pilot.encode(it)) }
    }
    val check: String get() = Pilot.check(key)

    /** La TV a déjà accepté cet appareil : l'interface peut proposer ses raccourcis. */
    val known: Boolean get() = store.get(KNOWN) == "1"

    private fun exchange(order: JSONObject, connect: Int = 2500, wait: Int = 25_000): JSONObject = try {
        Pilot.exchange(host(), port, key, order, connect, wait).also { if (!known) store.put(KNOWN, "1") }
    } catch (e: Pilot.Stranger) { store.put(KNOWN, null); throw e }

    /** Joint à l'envoi des réglages, que le code affiché par la TV protège : la TV n'aura rien à demander. */
    fun introduce(): JSONObject = JSONObject().put("key", Pilot.encode(key)).put("name", device)

    /** Ce que montre la TV, sans jamais rien y ouvrir. */
    fun state(): JSONObject {
        val app = screen()
        val closed = JSONObject().put("open", false)
        if (app.isNotEmpty() && app != Handover.PACKAGE) return closed
        return try {
            exchange(Pilot.order("state"), 1500, 5000).getJSONObject("state").put("open", true)
        } catch (e: Pilot.Stranger) { closed.put("ask", true) } catch (_: IOException) { closed.put("silent", app == Handover.PACKAGE) }
    }

    /** Demande faite sans rien attendre ni ouvrir : null si la TV ne répond pas tout de suite, à l'appelant de passer par un lien. */
    fun quick(order: JSONObject): String? {
        if (!known || screen() != Handover.PACKAGE) return null
        return try { exchange(order, 700, 2500).takeIf { it.optBoolean("ok") }?.optString("text") } catch (_: Pilot.Stranger) { null } catch (_: IOException) { null }
    }

    /** Ce que joue Zappette sur la TV, pour l'écran verrouillé : null si elle n'y est pas. Ne demande et n'ouvre jamais rien. */
    fun playing(): JSONObject? {
        if (!known || screen() != Handover.PACKAGE) return null
        val s = try { exchange(Pilot.order("state"), 1500, 4000).optJSONObject("state") } catch (_: Pilot.Stranger) { null } catch (_: IOException) { null } ?: return null
        s.optJSONObject("player")?.takeIf { it.optString("title").isNotEmpty() }?.let { p ->
            return JSONObject().put("kind", "video").put("title", p.getString("title")).put("detail", p.optString("channel")).put("image", p.optString("image")).put("playing", p.optBoolean("playing"))
                .put("at", p.optLong("at") * 1000).put("length", p.optLong("duration") * 1000).put("skips", p.optString("next").isNotEmpty())
        }
        return s.optJSONObject("music")?.let { m ->
            JSONObject().put("kind", m.optString("source")).put("title", m.optString("title")).put("detail", m.optString("detail")).put("image", m.optString("image")).put("playing", m.optBoolean("playing"))
                .put("at", m.optLong("progress")).put("length", m.optLong("duration")).put("skips", m.optString("source") == "spotify")
        }
    }

    /** Touche de l'écran verrouillé. Si Zappette n'est plus à l'écran de la TV, on le dit au lieu de la rouvrir. */
    fun touch(key: String) {
        val order = when {
            key.startsWith("seek:") -> key.removePrefix("seek:").toLong().let { ms -> if (playing()?.optString("kind") == "video") Pilot.order("seek").put("at", ms / 1000) else Pilot.order("read").put("what", "musicDo").put("action", "seek:$ms") }
            else -> Pilot.order("key").put("key", key)
        }
        val answer = if (screen() != Handover.PACKAGE) null else try { exchange(order, 1500, 8000) } catch (_: Pilot.Stranger) { null } catch (_: IOException) { null }
        if (answer == null) throw TvException("Zappette n'est plus à l'écran de la TV.")
        if (!answer.optBoolean("ok")) throw TvException(answer.optString("text").ifEmpty { "La TV n'a pas pu le faire." })
    }

    /** Contenu gardé par la TV (vidéos, musique, agenda, photos, météo), pour l'écran dédié du téléphone. N'ouvre rien : « closed » ou « ask » disent pourquoi il manque. */
    fun read(what: JSONObject): JSONObject {
        val app = screen()
        if (app.isNotEmpty() && app != Handover.PACKAGE) return JSONObject().put("closed", true)
        val answer = try { exchange(JSONObject(what.toString()).put("do", "read"), 1500) } catch (_: Pilot.Stranger) { return JSONObject().put("ask", true) } catch (_: IOException) { return JSONObject().put("closed", true) }
        if (!answer.optBoolean("ok")) throw TvException(answer.optString("text").ifEmpty { "La TV n'a pas pu répondre." })
        return JSONObject().put("data", answer.opt("data") ?: JSONObject.NULL)
    }

    /** Envoie [order] et rend la phrase de la TV. Ouvre Zappette s'il le faut. */
    fun send(order: JSONObject): String = demand(order).optString("text")

    /** Comme [send], avec la réponse entière. */
    fun demand(order: JSONObject): JSONObject {
        val answer = try { exchange(order) } catch (e: Pilot.Stranger) { pair(); retry(order) } catch (_: IOException) { wake(order) }
        if (!answer.optBoolean("ok")) throw TvException(answer.optString("text").ifEmpty { "La TV n'a pas pu le faire." })
        return answer
    }

    private fun retry(order: JSONObject) = try { exchange(order) } catch (_: Pilot.Stranger) { throw TvException(DENIED) } catch (e: IOException) { throw TvException(SILENT, e) }

    /** Rien n'écoute : Zappette n'est pas à l'écran. On l'ouvre sans changer sa page, puis on réessaie. */
    private fun wake(order: JSONObject): JSONObject {
        link(Handover.link("ici"))
        val end = now() + OPENING
        while (true) {
            try { return exchange(order) } catch (_: Pilot.Stranger) { pair(); return retry(order) } catch (_: IOException) {}
            if (now() >= end) throw TvException(if (screen().let { it.isNotEmpty() && it != Handover.PACKAGE }) "Zappette ne s'est pas ouverte sur la TV. L'appli « Zappette » y est-elle installée ?" else SILENT)
            sleep(400)
        }
    }

    /** La TV demande à la personne si cet appareil peut la piloter ; on attend sa réponse. */
    fun pair(): String {
        link(Handover.link(Pilot.ASK) + "?cle=" + Pilot.encode(key) + "&nom=" + java.net.URLEncoder.encode(device.take(40), "UTF-8"))
        onAsk(check)
        val end = now() + ANSWER
        while (now() < end) {
            sleep(700)
            try { exchange(Pilot.order("state")); return "La TV accepte : tu peux piloter Zappette." }
            catch (e: Pilot.Stranger) { if (e.refused) throw TvException(DENIED) } catch (_: IOException) {}
        }
        throw TvException("La TV attend ta réponse. Choisis « Autoriser » sur la TV (vérification $check), puis recommence.")
    }

    private companion object {
        const val KEY = "pilot.key"
        const val KNOWN = "pilot.known"
        const val OPENING = 12_000L
        const val ANSWER = 45_000L
        const val SILENT = "Zappette ne répond pas sur la TV. Il lui faut la version 1.3 ou une plus récente."
        const val DENIED = "La TV a refusé cet appareil. Pour l'autoriser, ferme puis rouvre Zappette sur la TV et recommence."
    }
}
