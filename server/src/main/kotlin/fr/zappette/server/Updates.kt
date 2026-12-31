package fr.zappette.server

import fr.zappette.core.Identity
import fr.zappette.core.Relay
import fr.zappette.core.TvException
import fr.zappette.core.isNewer
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

/**
 * Updates the Mac from a "zappette-mac-x.zip" package, sent by a paired phone or dropped into ~/.zappette/a-installer.
 * A package is only valid if all of it carries Zappette's signature, the same as the apps', and if it is newer.
 */
class Updates(private val home: File, private val version: String, private val signer: String = SIGNER, private val java: String = File(System.getProperty("java.home"), "bin/java").path) {
    class Pack(val file: File, val version: String, val phone: String, val tv: String)

    val inbox = File(home, "a-installer")
    private var known: Pair<String, Pack?>? = null

    /** The newest package among those waiting, or null. Read again only when the folder changes. */
    @Synchronized
    fun waiting(): Pack? {
        val files = inbox.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".zip") }.sorted()
        val key = files.joinToString { "${it.name}:${it.length()}:${it.lastModified()}" }
        known?.let { if (it.first == key) return it.second }
        return files.mapNotNull { try { read(it) } catch (_: TvException) { null } }.filter { isNewer(it.version, version) }
            .fold(null as Pack?) { best, p -> if (best == null || isNewer(p.version, best.version)) p else best }.also { known = key to it }
    }

    /** Checks the signature of every file. Nothing is written. */
    fun read(file: File): Pack = open(file) { it }

    private fun <T> open(file: File, use: JarFile.(Pack) -> T, copy: ((String, JarFile, java.util.jar.JarEntry) -> Unit)? = null): T = try {
        JarFile(file, true).use { jar ->
            var phone = ""; var tv = ""; var label = ""; var program = false
            val seen = HashSet<String>()
            for (entry in jar.entries()) {
                if (entry.isDirectory || entry.name.startsWith("META-INF/")) continue
                val name = entry.name.substringAfterLast('/')
                val app = APP.matchEntire(name)
                val useful = name == "zappette.jar" || name == "VERSION" || app != null
                if (useful && !seen.add(name)) throw TvException(FOREIGN)
                var size = 0L
                val text = StringBuilder()
                jar.getInputStream(entry).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        size += n
                        if (size > MAX) throw TvException(FOREIGN)
                        if (name == "VERSION" && size < 100) text.append(String(buffer, 0, n, Charsets.UTF_8))
                    }
                }
                // Signers are only known once the file has been read in full.
                if (entry.codeSigners.orEmpty().none { s -> Identity.fingerprint(s.signerCertPath.certificates[0] as X509Certificate).equals(signer, true) }) throw TvException(FOREIGN)
                when {
                    name == "VERSION" -> label = text.toString().trim()
                    name == "zappette.jar" -> program = true
                    app != null -> if (app.groupValues[1].isEmpty()) phone = app.groupValues[2] else tv = app.groupValues[2]
                }
                if (useful) copy?.invoke(name, jar, entry)
            }
            if (!program || !Regex("\\d+(?:\\.\\d+)*").matches(label)) throw TvException(FOREIGN)
            jar.use(Pack(file, label, phone, tv))
        }
    } catch (e: SecurityException) { throw TvException(FOREIGN, e) } catch (e: IOException) { throw TvException("Ce fichier n'est pas un paquet Zappette lisible.", e) }

    private fun open(file: File, copy: ((String, JarFile, java.util.jar.JarEntry) -> Unit)? = null, use: (Pack) -> Pack): Pack = open(file, { use(it) }, copy)

    /** Receives the package a phone sends, and keeps it only if it is good. */
    @Synchronized
    fun receive(channel: Relay.Channel, size: Long): Pack {
        if (size !in 1..MAX) throw TvException("Ce fichier n'est pas un paquet Zappette.")
        inbox.mkdirs()
        val part = File(inbox, "recu.part")
        try {
            channel.send("go")
            var got = 0L
            part.outputStream().use { out ->
                while (true) {
                    val message = channel.receive()
                    if (message.optString("type") != "part") break
                    val bytes = fr.zappette.core.decode64(message.getString("data"))
                    got += bytes.size
                    if (got > size) throw TvException("Le paquet est arrivé abîmé. Réessaie.")
                    out.write(bytes)
                }
            }
            if (got != size) throw TvException("Le paquet est arrivé abîmé. Réessaie.")
            val pack = read(part)
            if (!isNewer(pack.version, version)) throw TvException(if (pack.version == version) "Le Mac a déjà Zappette $version." else "Ce paquet est plus ancien que la version du Mac.")
            val kept = File(inbox, "zappette-mac-${pack.version}.zip")
            Files.move(part.toPath(), kept.toPath(), REPLACE_EXISTING)
            return Pack(kept, pack.version, pack.phone, pack.tv)
        } finally { part.delete() }
    }

    /** Replaces the program and the apps, after keeping a copy of them. The new program must first start. The relay must then restart. */
    @Synchronized
    fun install(): Pack {
        val pack = waiting() ?: throw TvException("Aucun nouveau paquet n'attend sur le Mac.")
        val stage = File(home, "a-installer/pret")
        stage.deleteRecursively(); stage.mkdirs()
        try {
            open(pack.file, { name, jar, entry -> jar.getInputStream(entry).use { i -> File(stage, name).outputStream().use(i::copyTo) } }) { it }
            tries(File(stage, "zappette.jar"), pack.version)
            val saved = File(home, "sauvegarde-$version").also { it.mkdirs() }
            val old = current()
            old.forEach { it.copyTo(File(saved, it.name), overwrite = true) }
            File(home, MARK).writeText(JSONObject().put("from", version).put("tries", 0).toString())
            // A program already open keeps the old file: the new one takes its place in one go.
            for (f in stage.listFiles().orEmpty()) if (f.name != "VERSION") Files.move(f.toPath(), File(home, f.name).toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            old.filter { it.name != "zappette.jar" && it.name != "Zappette-${pack.phone}.apk" && it.name != "Zappette-TV-${pack.tv}.apk" }
                .forEach { f -> if (if (f.name.startsWith("Zappette-TV-")) pack.tv.isNotEmpty() else pack.phone.isNotEmpty()) f.delete() }
            pack.file.delete()
            return pack
        } catch (e: IOException) {
            throw TvException("Le Mac n'a pas pu copier la nouvelle version. Il manque peut-être de la place.", e)
        } finally { stage.deleteRecursively() }
    }

    private fun current() = home.listFiles().orEmpty().filter { it.isFile && (it.name == "zappette.jar" || APP.matches(it.name)) }

    private fun tries(jar: File, wanted: String) {
        val out = File(jar.parentFile, "essai.txt")
        try {
            val p = ProcessBuilder(java, "-Xmx128m", "-Djava.awt.headless=true", "-jar", jar.path, "verifier").redirectErrorStream(true).redirectOutput(out).start()
            if (!p.waitFor(30, TimeUnit.SECONDS)) p.destroyForcibly()
            else if (p.exitValue() == 0 && out.readText().trim().lines().last() == "Zappette $wanted") return
            throw TvException("La nouvelle version ne démarre pas sur ce Mac. L'ancienne reste en place.")
        } finally { out.delete() }
    }

    /** When the relay opens. Three failed starts in a row after an update bring back the previous version; returns true if a restart is needed. */
    fun starting(): Boolean {
        val mark = File(home, MARK)
        val o = try { JSONObject(mark.readText()) } catch (_: IOException) { return false } catch (_: JSONException) { mark.delete(); return false }
        val n = o.optInt("tries") + 1
        if (n <= 3) { mark.writeText(o.put("tries", n).toString()); return false }
        mark.delete()
        val saved = File(home, "sauvegarde-" + o.optString("from")).listFiles().orEmpty()
        if (saved.none { it.name == "zappette.jar" }) return false
        current().filter { it.name != "zappette.jar" }.forEach { it.delete() }
        saved.forEach { f -> val part = File(home, f.name + ".part"); f.copyTo(part, overwrite = true); Files.move(part.toPath(), File(home, f.name).toPath(), REPLACE_EXISTING, ATOMIC_MOVE) }
        return true
    }

    /** The relay holds: the update is settled. */
    fun settled() { File(home, MARK).delete() }

    companion object {
        /** Fingerprint of the certificate that signs the apps and packages. */
        const val SIGNER = "7aeef8d9731e0d3397a1acc6e8ba7ac5a59a3e54361f0ec786f453ddbb6baaf6"
        private const val MAX = 80L * 1024 * 1024
        private const val MARK = "maj.json"
        private const val FOREIGN = "Ce paquet ne porte pas la signature de Zappette : le Mac le refuse."
        private val APP = Regex("Zappette-(TV-)?(\\d+(?:\\.\\d+)*)\\.apk")
    }
}
