package fr.zappette.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Le téléphone confie ses chaînes, ses lumières et ses films à Zappette TV. Le message traverse le Wi-Fi chiffré par le code
 * de dix caractères que la TV affiche : qui n'a pas vu l'écran ne peut ni le lire ni en fabriquer un.
 */
object Handover {
    const val PACKAGE = "fr.zappette.tv"
    const val PORT = 8770
    const val PATH = "/confier"
    private const val ROUNDS = 200_000

    /** Pages que Zappette TV sait ouvrir par un lien, avec les mots qui les désignent. */
    val PAGES = linkedMapOf(
        "accueil" to "accueil de zappette|zappette(?: tv)?", "recherche" to "recherche", "claude" to "claude", "maintenant" to "programmes?(?: tv)?|en ce moment|guide", "soir" to "(?:programmes? de |programmes? du )?ce soir|programmes? (?:de la soiree|du soir)",
        "demain" to "(?:programmes? de )?demain(?: soir)?", "grille" to "grille(?: des programmes)?", "musique" to "musiques?|playlists?", "platine" to "platine|disque",
        "pourtoi" to "pour toi|(?:films?|series?)(?: et (?:series?|films?))?|idees? de (?:films?|series?)", "videos" to "videos?(?: youtube)?|playlists? (?:de )?(?:videos?|youtube)", "photos" to "photos|album(?: photos?)?", "diaporama" to "diaporama(?: photos?)?", "meteo" to "meteo|temps qu'il fait", "agenda" to "agenda|calendrier|rendez[- ]vous", "maison" to "maison|lumieres", "matin" to "(?:page |ecran )?(?:du )?matin",
    )

    private val ORDER = Regex("^(?:affiche|montre|ouvre|mets?|lance|va (?:sur|a|dans))(?:[- ]moi)? (?:(?:la|le|les|mes|mon|ma|une?) |l')?(.+?)(?: sur (?:la |ma )?(?:tele|tv)(?:vision)?)?$")

    /** « affiche la météo sur la TV », « ouvre Zappette TV ». Sans « sur la TV », la phrase peut viser autre chose. */
    fun asked(plain: String): String? {
        val words = ORDER.find(plain)?.groupValues?.get(1)?.trim() ?: return null
        if (!Regex(" sur (?:la |ma )?(?:tele|tv)(?:vision)?$").containsMatchIn(plain) && words != "zappette tv") return null
        return PAGES.entries.firstOrNull { Regex(it.value).matches(words) }?.key
    }

    fun link(page: String) = "zappette://tv/$page"

    private fun key(code: String, salt: ByteArray) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded, "AES")

    fun seal(code: String, content: JSONObject): ByteArray {
        val random = ByteArray(28).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(code, random.copyOf(16)), GCMParameterSpec(128, random, 16, 12))
        return random + cipher.doFinal(content.toString().toByteArray(Charsets.UTF_8))
    }

    /** Null si le code n'est pas le bon ou si le message a été modifié. */
    fun open(code: String, sealed: ByteArray): JSONObject? {
        if (sealed.size < 45) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(code, sealed.copyOf(16)), GCMParameterSpec(128, sealed, 16, 12))
            JSONObject(String(cipher.doFinal(sealed, 28, sealed.size - 28), Charsets.UTF_8))
        } catch (_: GeneralSecurityException) { null } catch (_: JSONException) { null }
    }

    fun send(host: String, typed: String, content: JSONObject, port: Int = PORT): String {
        val code = Relay.cleanCode(typed) ?: throw TvException("Le code compte dix caractères. Recopie-le depuis les réglages de Zappette, sur la TV.")
        val body = seal(code, content)
        val answer = try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 5000)
                s.soTimeout = 45_000 // la TV va aussi voir le Mac, avant de répondre
                s.getOutputStream().apply {
                    write("POST $PATH HTTP/1.1\r\nHost: $host\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(body)
                    flush()
                }
                String(s.getInputStream().readBytes(), Charsets.UTF_8)
            }
        } catch (e: IOException) {
            throw TvException("Zappette n'écoute pas sur la TV. Ouvre ses réglages sur la TV et laisse-les à l'écran.", e)
        }
        val text = answer.substringAfter("\r\n\r\n", "").trim()
        if (!answer.startsWith("HTTP/1.1 200")) throw TvException(text.ifEmpty { "La TV a refusé l'envoi." })
        return text
    }
}
