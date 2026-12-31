package fr.zappette.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Stockage clé/valeur fourni par la plateforme. Les secrets sont chiffrés côté Android. */
interface Store {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    fun getSecret(key: String): String?
    fun putSecret(key: String, value: String?)
    fun getBlob(key: String): ByteArray?
    fun putBlob(key: String, value: ByteArray?)
}

/** Certificat de cet appareil. La TV le mémorise à l'appairage : c'est lui qui nous authentifie ensuite. */
class Identity private constructor(val certificate: X509Certificate, private val privateKey: PrivateKey) {

    private val keyManager = object : X509ExtendedKeyManager() {
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = if (type == "RSA") arrayOf(ALIAS) else null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = if (type == "RSA") ALIAS else null
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = privateKey
    }

    /**
     * Ouvre une connexion TLS vers la TV. Son certificat est auto-signé, donc invérifiable par une autorité :
     * on compare plutôt son empreinte à celle vue la première fois ([pinned]).
     */
    fun connect(host: String, port: Int, pinned: String? = null, timeoutMs: Int = 5000): SSLSocket {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) {
                val cert = chain?.firstOrNull() ?: throw CertificateException("Certificat absent")
                if (pinned != null && fingerprint(cert) != pinned) throw CertificateChanged()
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keyManager), arrayOf(trust), SecureRandom())
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.tcpNoDelay = true
            plain.soTimeout = 10_000
            val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            socket.startHandshake()
            return socket
        } catch (e: Exception) {
            plain.close()
            throw e
        }
    }

    /**
     * Habille en TLS une connexion entrante, en exigeant un certificat du visiteur. TLS vérifie qu'il en détient la clé ;
     * décider si son empreinte est la bienvenue revient à l'appelant.
     */
    fun accept(plain: Socket): SSLSocket {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = throw CertificateException()
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keyManager), arrayOf(trust), SecureRandom())
        val socket = context.socketFactory.createSocket(plain, null, plain.port, true) as SSLSocket
        socket.useClientMode = false
        socket.needClientAuth = true
        socket.startHandshake()
        return socket
    }

    val print: String by lazy { fingerprint(certificate) }

    fun save(store: Store, slot: String) {
        store.putSecret("$slot.cert", encode64(certificate.encoded))
        store.putSecret("$slot.key", encode64(privateKey.encoded))
    }

    companion object {
        private const val ALIAS = "zappette"

        /** Une identité illisible est recréée : il faudra réappairer. */
        fun loadOrCreate(store: Store): Identity = load(store, "identity") ?: create("zappette").also { it.save(store, "identity") }

        fun load(store: Store, slot: String): Identity? {
            val cert = store.getSecret("$slot.cert") ?: return null
            val key = store.getSecret("$slot.key") ?: return null
            return try { Identity(parseCertificate(decode64(cert)), parseKey(decode64(key))) } catch (_: Exception) { null }
        }

        fun create(name: String): Identity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return Identity(parseCertificate(selfSigned(name, pair.public.encoded, pair.private)), pair.private)
        }

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHex()

        private fun parseCertificate(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        private fun parseKey(pkcs8: ByteArray): PrivateKey =
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

        /** Certificat X.509 v3 auto-signé, écrit directement en DER pour éviter d'embarquer BouncyCastle. */
        private fun selfSigned(commonName: String, publicKeyInfo: ByteArray, key: PrivateKey): ByteArray {
            val sha256WithRsa = der(0x30, der(0x06, hex("2A864886F70D01010B")), der(0x05))
            val name = der(0x30, der(0x31, der(0x30, der(0x06, hex("550403")), der(0x0C, commonName.toByteArray()))))
            val now = System.currentTimeMillis()
            val validity = der(0x30, utcTime(now - DAY), utcTime(now + 20 * 365 * DAY))
            val basicConstraints = der(0x30, der(0x06, hex("551D13")), der(0x04, der(0x30, der(0x01, byteArrayOf(-1)))))
            val tbs = der(
                0x30,
                der(0xA0, der(0x02, byteArrayOf(2))),
                der(0x02, BigInteger(63, SecureRandom()).add(BigInteger.ONE).toByteArray()),
                sha256WithRsa, name, validity, name, publicKeyInfo,
                der(0xA3, der(0x30, basicConstraints)),
            )
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(key)
                update(tbs)
                sign()
            }
            return der(0x30, tbs, sha256WithRsa, der(0x03, byteArrayOf(0) + signature))
        }

        private const val DAY = 24 * 3600 * 1000L

        private fun utcTime(millis: Long): ByteArray {
            val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return der(0x17, format.format(Date(millis)).toByteArray(Charsets.US_ASCII))
        }

        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            val out = ByteArrayOutputStream()
            out.write(tag)
            if (size < 0x80) {
                out.write(size)
            } else {
                val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
                out.write(0x80 or length.size)
                out.write(length)
            }
            parts.forEach { out.write(it) }
            return out.toByteArray()
        }
    }
}

/** Ferme sans attendre l'accord d'une TV qui ne répond plus : par défaut, TLS patiente jusqu'au délai de lecture. */
internal fun SSLSocket.closeNow() {
    try {
        soTimeout = 200
        close()
    } catch (_: Exception) {
        // Déjà coupée. Android lève parfois autre chose qu'une IOException quand deux threads ferment à la fois.
    }
}

/** La TV présente un autre certificat que celui mémorisé : réinitialisation d'usine, ou usurpation. */
class CertificateChanged : CertificateException("Le certificat de la TV a changé")

fun Throwable.isCertificateChanged(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is CertificateChanged }

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

internal fun hex(text: String): ByteArray {
    require(text.length % 2 == 0)
    return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

@OptIn(ExperimentalEncodingApi::class)
fun encode64(data: ByteArray): String = Base64.encode(data)

@OptIn(ExperimentalEncodingApi::class)
fun decode64(text: String): ByteArray = Base64.decode(text)
