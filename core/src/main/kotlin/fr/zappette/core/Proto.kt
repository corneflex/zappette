package fr.zappette.core

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Le strict nécessaire de protobuf pour parler à la TV, sans dépendance ni génération de code. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun int(field: Int, value: Int) = long(field, value.toLong())
    fun bool(field: Int, value: Boolean) = long(field, if (value) 1 else 0)
    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun long(field: Int, value: Long): ProtoWriter {
        writeVarint(out, (field shl 3).toLong())
        writeVarint(out, value)
        return this
    }

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, value.size.toLong())
        out.write(value)
        return this
    }

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, proto(build))
    fun toByteArray(): ByteArray = out.toByteArray()
}

fun proto(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()

/** Message décodé : numéro de champ -> dernière valeur reçue (Long ou ByteArray). */
class ProtoMessage private constructor(private val fields: Map<Int, Any>) {
    fun has(field: Int) = field in fields
    fun long(field: Int): Long = fields[field] as? Long ?: 0L
    fun int(field: Int): Int = long(field).toInt()
    fun bool(field: Int): Boolean = long(field) != 0L
    fun bytes(field: Int): ByteArray = fields[field] as? ByteArray ?: ByteArray(0)
    fun string(field: Int): String = String(bytes(field), Charsets.UTF_8)
    fun message(field: Int): ProtoMessage = parse(bytes(field))

    companion object {
        fun parse(data: ByteArray): ProtoMessage {
            val fields = HashMap<Int, Any>()
            val input = data.inputStream()
            while (input.available() > 0) {
                val tag = readVarint(input)
                val field = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> fields[field] = readVarint(input)
                    1 -> readExactly(input, 8)
                    2 -> {
                        val size = readVarint(input)
                        if (size < 0 || size > input.available()) throw IOException("Champ $field tronqué")
                        fields[field] = readExactly(input, size.toInt())
                    }
                    5 -> readExactly(input, 4)
                    else -> throw IOException("Type protobuf inconnu")
                }
            }
            return ProtoMessage(fields)
        }
    }
}

internal fun writeVarint(out: OutputStream, value: Long) {
    var v = value
    while (v and 0x7FL.inv() != 0L) {
        out.write(((v and 0x7F) or 0x80).toInt())
        v = v ushr 7
    }
    out.write(v.toInt())
}

internal fun readVarint(input: InputStream): Long {
    var result = 0L
    var shift = 0
    while (shift < 64) {
        val b = input.read()
        if (b < 0) throw EOFException()
        result = result or ((b and 0x7F).toLong() shl shift)
        if (b and 0x80 == 0) return result
        shift += 7
    }
    throw IOException("Varint trop long")
}

internal fun readExactly(input: InputStream, size: Int): ByteArray {
    val buffer = ByteArray(size)
    var read = 0
    while (read < size) {
        val n = input.read(buffer, read, size - read)
        if (n < 0) throw EOFException()
        read += n
    }
    return buffer
}

private const val MAX_FRAME = 1 shl 20

/** Trames de la télécommande Android TV : longueur en varint puis message. */
internal fun OutputStream.writeDelimited(message: ByteArray) {
    val frame = ByteArrayOutputStream(message.size + 5)
    writeVarint(frame, message.size.toLong())
    frame.write(message)
    write(frame.toByteArray())
    flush()
}

internal fun InputStream.readDelimited(): ProtoMessage {
    val size = readVarint(this)
    if (size < 0 || size > MAX_FRAME) throw IOException("Trame invalide")
    return ProtoMessage.parse(readExactly(this, size.toInt()))
}
