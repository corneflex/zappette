package fr.zappette.core

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Le strict nécessaire du protocole adb, pour lire ce que la télécommande Android TV ne dit pas.
 * La TV n'obéit qu'après un accord donné à l'écran (« Autoriser le débogage ? »), puis reconnaît cette clé.
 */
class Adb(private val store: Store, private val port: Int = 5555) : Closeable {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var host = ""
    private var nextId = 0

    /** La TV n'a pas (ou plus) autorisé cet appareil. */
    class NotAllowed : IOException("La TV n'a pas autorisé la lecture de l'écran.")

    /**
     * Exécute une commande sur la TV et renvoie sa sortie. Sans [ask], une TV qui ne connaît pas cet appareil est laissée
     * tranquille ; avec, elle affiche sa demande et on attend la réponse.
     */
    @Synchronized
    fun shell(target: String, command: String, ask: Boolean = false, timeoutMs: Int = 8000, max: Int = MAX_OUTPUT): String {
        if (socket == null || host != target) open(target, ask)
        socket?.soTimeout = timeoutMs
        try {
            return run(command, max)
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** Installe une appli déjà présente sur la TV dans une version plus récente. Android vérifie qu'elle porte la même signature. */
    @Synchronized
    fun install(target: String, file: java.io.File): String {
        if (socket == null || host != target) open(target, false)
        socket?.soTimeout = 90_000 // la TV compile l'appli avant de répondre
        try {
            val local = ++nextId
            send(OPEN, local, 0, "exec:cmd package install -r -S ${file.length()}\u0000".toByteArray())
            val out = ByteArrayOutputStream()
            var remote = 0
            /** Attend l'accord de la TV pour la suite. False si elle a déjà conclu. */
            fun next(): Boolean {
                while (true) {
                    val m = receive()
                    if (m.arg1 != local) continue
                    when (m.command) {
                        OKAY -> { remote = m.arg0; return true }
                        WRTE -> { out.write(m.data); send(OKAY, local, m.arg0) }
                        CLSE -> { send(CLSE, local, m.arg0); return false }
                        else -> throw IOException("Réponse adb inattendue")
                    }
                }
            }
            var open = next()
            file.inputStream().use { input ->
                val buffer = ByteArray(CHUNK)
                while (open) {
                    val n = input.read(buffer); if (n < 0) break
                    send(WRTE, local, remote, buffer.copyOf(n))
                    open = next()
                }
            }
            while (open) open = next()
            return out.toString("UTF-8").trim()
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun run(command: String, max: Int): String {
        val local = ++nextId
        send(OPEN, local, 0, "shell:$command\u0000".toByteArray())
        val out = ByteArrayOutputStream()
        while (true) {
            val m = receive()
            if (m.arg1 != local) continue // fin d'une commande précédente
            when (m.command) {
                OKAY -> Unit
                WRTE -> {
                    out.write(m.data)
                    if (out.size() > max) throw IOException("Réponse trop longue")
                    send(OKAY, local, m.arg0)
                }
                CLSE -> { send(CLSE, local, m.arg0); return out.toString("UTF-8") }
                else -> throw IOException("Réponse adb inattendue")
            }
        }
    }

    private fun open(target: String, ask: Boolean) {
        close()
        val s = Socket()
        try {
            s.connect(InetSocketAddress(target, port), 3000)
            s.tcpNoDelay = true
            s.soTimeout = 8000
            socket = s
            input = DataInputStream(s.getInputStream().buffered())
            host = target
            send(CNXN, VERSION, MAX_DATA, "host::zappette\u0000".toByteArray())
            var signed = false
            while (true) {
                val m = receive()
                when {
                    m.command == CNXN -> { s.soTimeout = 8000; return }
                    m.command != AUTH || m.arg0 != TOKEN -> throw IOException("Réponse adb inattendue")
                    !signed -> { signed = true; send(AUTH, SIGNATURE, 0, sign(m.data)) }
                    !ask -> throw NotAllowed()
                    else -> {
                        s.soTimeout = 60_000 // le temps de prendre la télécommande
                        send(AUTH, PUBLIC_KEY, 0, publicKey())
                        val answer = try { receive() } catch (_: IOException) { throw NotAllowed() }
                        if (answer.command != CNXN) throw NotAllowed()
                        s.soTimeout = 8000
                        return
                    }
                }
            }
        } catch (e: IOException) {
            s.close()
            close()
            throw e
        }
    }

    @Synchronized
    override fun close() {
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        input = null
    }

    private class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv()).put(data)
        (socket ?: throw IOException("Connexion fermée")).getOutputStream().run { write(b.array()); flush() }
    }

    private fun receive(): Message {
        val source = input ?: throw IOException("Connexion fermée")
        val head = ByteArray(24).also(source::readFully)
        val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val (command, arg0, arg1, size) = List(4) { b.getInt() }
        if (size !in 0..MAX_DATA) throw IOException("Message adb trop long")
        return Message(command, arg0, arg1, ByteArray(size).also(source::readFully))
    }

    private val key: RSAPrivateCrtKey by lazy {
        val saved = store.getSecret(KEY)?.let { try { decode64(it) } catch (_: IllegalArgumentException) { null } }
            ?: KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded.also { store.putSecret(KEY, encode64(it)) }
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(saved)) as RSAPrivateCrtKey
    }

    /** adb signe le jeton comme s'il était déjà une empreinte SHA-1. */
    private fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(key)
        update(hex("3021300906052B0E03021A05000414") + token)
        sign()
    }

    /** Format propre à Android : module, inverse de Montgomery et R² mod n, en mots petit-boutistes. */
    private fun publicKey(): ByteArray {
        val n = key.modulus
        val word = BigInteger.ONE.shiftLeft(32)
        val b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(64).putInt(word.subtract(n.modInverse(word)).toInt())
        b.put(n.littleEndian()).put(BigInteger.ONE.shiftLeft(4096).mod(n).littleEndian()).putInt(key.publicExponent.toInt())
        return (encode64(b.array()) + " zappette\u0000").toByteArray()
    }

    private fun BigInteger.littleEndian() = ByteArray(256).also { out ->
        val bytes = toByteArray()
        for (i in 0 until minOf(256, bytes.size)) out[i] = bytes[bytes.size - 1 - i]
    }

    private companion object {
        const val KEY = "adb.key"
        const val VERSION = 0x01000000
        const val MAX_DATA = 256 * 1024
        const val MAX_OUTPUT = 1024 * 1024
        /** Accepté par toutes les versions d'adb. */
        const val CHUNK = 64 * 1024
        const val TOKEN = 1
        const val SIGNATURE = 2
        const val PUBLIC_KEY = 3
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43
    }
}
