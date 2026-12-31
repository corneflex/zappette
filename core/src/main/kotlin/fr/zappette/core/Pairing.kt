package fr.zappette.core

import java.io.Closeable
import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/** Erreur dont le message est destiné à la personne (affiché tel quel, ou transmis à l'IA). */
open class TvException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Appairage (port 6467). [start] fait apparaître un code à 6 caractères sur la TV,
 * [finish] prouve qu'on l'a lu.
 */
class Pairing(val identity: Identity, private val host: String, private val port: Int = 6467) : Closeable {
    private var socket: SSLSocket? = null

    fun start(clientName: String) {
        val s = identity.connect(host, port)
        socket = s
        send { message(10) { string(1, "atvremote"); string(2, clientName) } }
        expect(11)
        send {
            message(20) {
                message(1) { int(1, ENCODING_HEX); int(2, CODE_LENGTH) }
                int(3, ROLE_INPUT)
            }
        }
        expect(20)
        send {
            message(30) {
                message(1) { int(1, ENCODING_HEX); int(2, CODE_LENGTH) }
                int(2, ROLE_INPUT)
            }
        }
        expect(31)
    }

    fun finish(rawCode: String) {
        val s = socket ?: throw TvException("Relance l'appairage : la connexion est fermée.")
        val code = rawCode.trim().uppercase()
        if (!Regex("[0-9A-F]{6}").matches(code)) {
            throw TvException("Le code compte 6 caractères : des chiffres et des lettres de A à F.")
        }
        val secret = secret(identity.certificate, s.session.peerCertificates[0] as X509Certificate, code)
        // Le premier octet du code est une somme de contrôle : une faute de frappe se voit sans déranger la TV.
        if (secret[0] != hex(code.substring(0, 2))[0]) throw TvException("Code incorrect. Vérifie-le sur l'écran de la TV.")
        send { message(40) { bytes(1, secret) } }
        expect(41)
        close()
    }

    override fun close() {
        socket?.closeNow()
        socket = null
    }

    private fun send(build: ProtoWriter.() -> Unit) {
        val s = socket ?: throw TvException("La connexion d'appairage est fermée.")
        s.outputStream.writeDelimited(proto { int(1, 2); int(2, STATUS_OK); build() })
    }

    private fun expect(field: Int) {
        val message = socket!!.inputStream.readDelimited()
        when (val status = message.int(2)) {
            STATUS_OK -> if (!message.has(field)) throw TvException("Réponse inattendue de la TV pendant l'appairage.")
            402 -> throw TvException("La TV a refusé le code. Relance l'appairage.")
            else -> throw TvException("La TV a refusé l'appairage (code $status).")
        }
    }

    companion object {
        private const val STATUS_OK = 200
        private const val ENCODING_HEX = 3
        private const val ROLE_INPUT = 1
        private const val CODE_LENGTH = 6

        internal fun secret(client: X509Certificate, server: X509Certificate, code: String): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            for (cert in listOf(client, server)) {
                val key = cert.publicKey as? RSAPublicKey ?: throw TvException("Cette TV utilise un certificat non pris en charge.")
                digest.update(key.modulus.unsigned())
                digest.update(key.publicExponent.unsigned())
            }
            digest.update(hex(code.substring(2)))
            return digest.digest()
        }

        private fun BigInteger.unsigned(): ByteArray {
            val bytes = toByteArray()
            return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        }
    }
}
