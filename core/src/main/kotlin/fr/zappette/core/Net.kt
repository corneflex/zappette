package fr.zappette.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Réponse HTTP, erreurs comprises : chaque service dit à sa façon ce qui ne va pas. */
class Reply(val status: Int, val body: ByteArray, val location: String = "", val retryAfter: Int = 0) {
    val text: String get() = String(body, Charsets.UTF_8)
}

fun http(
    address: String, method: String = "GET", body: ByteArray? = null, headers: Map<String, String> = emptyMap(),
    max: Int = 4 * 1024 * 1024, follow: Boolean = true,
): Reply {
    val c = URL(address).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.instanceFollowRedirects = follow
        c.requestMethod = method
        c.setRequestProperty("Accept-Encoding", "gzip")
        c.setRequestProperty("User-Agent", "Mozilla/5.0 Zappette")
        c.setRequestProperty("Accept-Language", "fr")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null || method == "PUT" || method == "POST") {
            c.doOutput = true
            c.setFixedLengthStreamingMode(body?.size ?: 0)
            c.outputStream.use { if (body != null) it.write(body) }
        }
        val status = c.responseCode
        val raw = if (status >= 400) c.errorStream else c.inputStream
        val out = ByteArrayOutputStream()
        if (raw != null) (if (c.contentEncoding == "gzip") GZIPInputStream(raw) else raw).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > max) throw IOException("Réponse trop longue")
            }
        }
        return Reply(status, out.toByteArray(), c.getHeaderField("Location").orEmpty(), c.getHeaderField("Retry-After")?.toIntOrNull() ?: 0)
    } finally {
        c.disconnect()
    }
}
