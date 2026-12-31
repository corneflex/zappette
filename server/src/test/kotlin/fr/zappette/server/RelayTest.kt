package fr.zappette.server

import fr.zappette.core.FileStore
import fr.zappette.core.Identity
import fr.zappette.core.Relay
import fr.zappette.core.RelayClient
import fr.zappette.core.TvException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

/** The real relay, over TLS, in front of a fake Claude Code written in shell. */
class RelayTest {
    private val home: File = Files.createTempDirectory("relais").toFile()
    private val guests = Guests(File(home, "relais.json"))
    private val mac = Identity.loadOrCreate(FileStore(null))
    private val phoneStore = FileStore(null)
    private val phone = Identity.loadOrCreate(FileStore(null))
    private val port = ServerSocket(0).use { it.localPort }
    private val client = RelayClient(phone, phoneStore, port)
    private val seen = File(home, "vu")
    private val access = Access(File(home, "relais.json"))

    private fun start(body: String, timeout: Long = 20) {
        val claude = File(home, "claude.sh")
        claude.writeText("#!/bin/bash\nprintf '%s\\n' \"\$@\" >> ${seen.path}\ncat > ${seen.path}.question\n$body\n")
        claude.setExecutable(true)
        val server = RelayServer(mac, guests, "MacBook", ClaudeCode(claude.path, File(home, "travail"), File(home, "mcp.json"), timeout), access, home)
        thread(isDaemon = true) { server.serve(port) }
        repeat(50) { try { java.net.Socket("127.0.0.1", port).close(); return } catch (_: java.io.IOException) { Thread.sleep(50) } }
    }

    private fun pair() = client.pair("127.0.0.1", guests.invite(), "Pixel")
    private fun ask(text: String = "Bonjour", fresh: Boolean = false, onAction: (String) -> Unit = {}) = client.ask(text, fresh, null, onAction)
    private fun refused(part: String, block: () -> Unit) {
        try { block() } catch (e: TvException) { assertTrue(e.message, part in e.message!!); return }
        fail("Aurait dû être refusé : $part")
    }

    private fun init(vararg tools: String) = """echo '{"type":"system","subtype":"init","tools":[${tools.joinToString(",") { "\"$it\"" }}]}'"""
    private val fine = init("WebSearch", "WebFetch", "mcp__zappette__tv_channel") + "\n" +
        """echo '{"type":"result","subtype":"success","is_error":false,"result":"Salut","session_id":"s-1"}'"""

    @Test fun pairThenAskThenContinue() {
        start(fine)
        val code = guests.invite()
        assertEquals("Associé à MacBook.", client.pair("127.0.0.1", " ${code.take(5).lowercase()}-${code.drop(5)} ", "Pixel"))
        assertEquals("Pixel", guests.newest)
        assertFalse(guests.inviting)
        assertEquals("Salut", ask("/config verbose=true"))
        assertTrue(File("${seen.path}.question").readText().startsWith("Demande envoyée depuis Zappette"))
        assertFalse("--resume" in seen.readText())
        ask()
        assertTrue("--resume\ns-1" in seen.readText())
        seen.delete()
        ask(fresh = true)
        assertFalse("--resume" in seen.readText())
    }

    @Test fun scenariosAreWrittenWithoutAnyTool() {
        start(init() + "\n" + """echo '{"type":"result","subtype":"success","is_error":false,"result":"{}","session_id":"s-9"}'""")
        pair()
        assertEquals("{}", client.compose("Une soirée film"))
        assertTrue(seen.readText(), "--tools\n\n" in seen.readText()); assertFalse("--resume" in seen.readText())
        ask(); assertFalse("s-9" in seen.readText()) // outside the conversation
        start(init("WebSearch") + "\nsleep 5"); pair()
        refused("") { client.compose("Une soirée film") }
    }

    @Test fun strangersAndRemovedPhonesAreRefused() {
        start(fine)
        phoneStore.put("mac.host", "127.0.0.1")
        phoneStore.put("mac.pin", Identity.fingerprint(mac.certificate))
        refused("plus associé") { ask() }
        pair()
        ask()
        guests.remove(guests.phones.single())
        refused("plus associé") { ask() }
    }

    @Test fun codeIsSingleUseAndDiesAfterFiveFailures() {
        start(fine)
        val code = guests.invite()
        val wrong = (if (code[0] == '0') "1" else "0") + code.drop(1)
        repeat(4) { refused("pas le bon") { client.pair("127.0.0.1", wrong, "x") } }
        refused("Trop d'essais") { client.pair("127.0.0.1", wrong, "x") }
        refused("Aucune association") { client.pair("127.0.0.1", code, "x") }
        assertTrue(guests.phones.isEmpty())
        assertFalse(client.paired)
    }

    @Test fun proofIsBoundToBothCertificates() {
        val code = Relay.newCode()
        assertFalse(Relay.same(Relay.proof(code, "telephone", "a", "b"), Relay.proof(code, "telephone", "a", "c")))
        assertFalse(Relay.same(Relay.proof(code, "telephone", "a", "b"), Relay.proof(code, "mac", "a", "b")))
        assertNull(Relay.cleanCode("ABC"))
    }

    @Test fun phoneFetchesItsUpdate() {
        start(fine)
        phoneStore.put("mac.host", "127.0.0.1")
        phoneStore.put("mac.pin", Identity.fingerprint(mac.certificate))
        assertNull(client.app()) // not paired
        pair()
        assertNull(client.app()) // nothing on the Mac
        val bytes = ByteArray(300_000).also { java.util.Random(1).nextBytes(it) }
        File(home, "Zappette-1.9.apk").writeText("vieux")
        File(home, "Zappette-1.10.apk").writeBytes(bytes)
        val app = client.app()!!
        assertEquals("1.10", app.version)
        val target = File(home, "recu.apk")
        val steps = ArrayList<Int>()
        client.download(app, target) { steps += it }
        assertTrue(bytes.contentEquals(target.readBytes()))
        assertEquals(100, steps.last())
        target.delete()
        refused("abîmée") { client.download(RelayClient.App(app.version, app.size, "00"), target) {} }
        refused("n'est plus sur le Mac") { client.download(RelayClient.App("1.8", 5, "00"), target) {} }
        assertFalse(target.exists() || File(target.path + ".part").exists())
        guests.remove(guests.phones.single())
        refused("plus associé") { client.download(app, target) {} }
    }

    @Test fun tvFetchesItsUpdateAndNothingElse() {
        start(fine)
        pair()
        File(home, "Zappette-2.7.apk").writeText("téléphone")
        val tvStore = FileStore(null)
        val tv = RelayClient(Identity.create("tv"), tvStore, client.javaClass.getDeclaredField("port").apply { isAccessible = true }.getInt(client), tv = true)
        val code = client.inviteTv()
        tv.pair("127.0.0.1", code, "Séjour (TV)")
        assertNull(tv.app()) // the phone app is not for it
        File(home, "Zappette-TV-1.2.apk").writeText("télé")
        assertEquals("1.2", tv.app()!!.version)
        assertEquals("2.7", client.app()!!.version)
        val target = File(home, "recu-tv.apk")
        tv.download(tv.app()!!, target) {}
        assertEquals("télé", target.readText())
        // Its questions pass, but never with the folder open to the phone. Neither lights nor a new guest.
        access.open(File(home, "ouvert").apply { mkdirs() }.path)
        seen.delete()
        assertEquals("Salut", tv.ask("Que regarder ?", true) {})
        assertTrue("Read(//**)" in seen.readText()); assertFalse("--settings" in seen.readText())
        access.close()
        refused("plus associé") { tv.home(org.json.JSONObject()) }
        refused("plus associé") { tv.inviteTv() }
        // The phone keeps all its rights, and a normal code gives phone access again.
        assertEquals(2, guests.phones.size)
        assertEquals(listOf(false, true), guests.phones.map { it.tv })
        ask()
    }

    @Test fun photoReachesClaudeCode() {
        start(fine)
        pair()
        val photo = ByteArray(700_000).also { java.util.Random(2).nextBytes(it); it[0] = -1; it[1] = -40; it[2] = -1 }
        assertEquals("Salut", client.ask("Que vois-tu ?", false, photo) {})
        assertTrue("--input-format\nstream-json" in seen.readText())
        val lines = File("${seen.path}.question").readText().trimEnd('\n').lines()
        assertEquals(1, lines.size)
        val content = org.json.JSONObject(lines[0]).getJSONObject("message").getJSONArray("content")
        assertEquals("image/jpeg", content.getJSONObject(0).getJSONObject("source").getString("media_type"))
        assertTrue(photo.contentEquals(fr.zappette.core.decode64(content.getJSONObject(0).getJSONObject("source").getString("data"))))
        assertTrue(content.getJSONObject(1).getString("text").endsWith("Que vois-tu ?"))
        seen.delete()
        ask() // the next question, without a photo, keeps the usual format
        assertFalse("--input-format" in seen.readText())
        refused("ne peut pas être lue") { client.ask("x", false, ByteArray(500)) {} }
        refused("") { client.ask("x", false, ByteArray(Relay.MAX_PHOTO + 200_000).also { photo.copyInto(it) }) {} }
        guests.remove(guests.phones.single())
        refused("plus associé") { client.ask("x", false, photo) {} }
    }

    @Test fun anotherMacIsNotTrusted() {
        start(fine)
        pair()
        phoneStore.put("mac.pin", "00".repeat(32))
        refused("Un autre appareil") { ask() }
    }

    @Test fun unexpectedToolStopsEverything() {
        start(init("WebSearch", "Bash") + "\nsleep 1\ntouch ${home.path}/action\n")
        pair()
        refused("Bash") { ask() }
        Thread.sleep(1300)
        assertFalse(File(home, "action").exists())
    }

    @Test fun failuresAreExplained() {
        start("""echo '{"type":"result","subtype":"success","is_error":true,"result":"Not logged in · Please run /login"}'""")
        pair()
        refused("n'est pas connecté") { ask() }
    }

    @Test fun oneQuestionAtATimeAndTimeout() {
        start("sleep 30", timeout = 2)
        pair()
        val first = CompletableFuture<String>()
        thread { first.complete(try { ask() } catch (e: TvException) { e.message!! }) }
        Thread.sleep(700)
        refused("déjà") { ask() }
        assertTrue("à temps" in first.get())
    }

    private fun opened(version: String) = """echo '{"type":"system","subtype":"init","claude_code_version":"$version","tools":["Bash","Read","WebSearch"]}'""" + "\n" +
        """echo '{"type":"result","subtype":"success","is_error":false,"result":"Fait","session_id":"s-2"}'"""

    @Test fun openFolderIsConfined() {
        start(opened("2.1.358"))
        pair()
        refused("Bash") { ask() }
        val project = File(home, "projet").apply { mkdirs() }.canonicalFile
        access.open(project.path)
        seen.delete()
        assertEquals("Fait", ask())
        val arguments = seen.readText()
        assertTrue("\ndontAsk\n" in arguments)
        assertTrue("Read(/$project/**)" in arguments && "Edit(/$project/**)" in arguments)
        assertTrue("\"failIfUnavailable\":true" in arguments && "\"allowUnsandboxedCommands\":false" in arguments && "\"strictAllowlist\":true" in arguments)
        assertFalse("bypass" in arguments)
        access.close()
        refused("Bash") { ask() }
    }

    @Test fun oldClaudeCodeGetsNoFolder() {
        start(opened("2.1.200"))
        pair()
        access.open(home.path)
        refused("claude update") { ask() }
        refused("plus précis") { access.open("/") }
    }

    // ---- Mac update

    private val keys = File(home, "cles.p12")
    private fun jdk(vararg c: String) { val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/" + c[0]).path, *c.drop(1).toTypedArray()).redirectErrorStream(true).start(); val said = p.inputStream.bufferedReader().readText(); assertEquals(said, 0, p.waitFor()) }
    private fun signer(): String {
        jdk("keytool", "-genkeypair", "-keystore", keys.path, "-storepass", "essai123", "-alias", "z", "-keyalg", "RSA", "-dname", "CN=Essai", "-validity", "10")
        val store = java.security.KeyStore.getInstance("PKCS12").apply { load(keys.inputStream(), "essai123".toCharArray()) }
        return Identity.fingerprint(store.getCertificate("z") as java.security.cert.X509Certificate)
    }
    private fun pack(version: String, sign: Boolean = true, extra: String = "", file: File = File(home, "paquet-$version.zip")): File {
        java.util.zip.ZipOutputStream(file.outputStream()).use { z ->
            for ((n, t) in listOf("VERSION" to version, "zappette.jar" to "programme $version", "Zappette-$version.apk" to "tel $version", "Zappette-TV-1.9.apk" to "tv", "installer.sh" to "exit 1")) { z.putNextEntry(java.util.zip.ZipEntry("zappette-mac-$version/$n")); z.write(t.toByteArray()) }
        }
        if (sign) jdk("jarsigner", "-keystore", keys.path, "-storepass", "essai123", file.path, "z")
        if (extra.isNotEmpty()) java.nio.file.FileSystems.newFileSystem(file.toPath(), null as ClassLoader?).use { Files.write(it.getPath("zappette-mac-$version/$extra"), "autre".toByteArray()) }
        return file
    }
    private fun java(version: String) = File(home, "java-$version").apply { writeText("#!/bin/bash\necho 'Zappette $version'\n"); setExecutable(true) }.path
    private fun installed() = home.listFiles()!!.filter { it.name == "zappette.jar" || it.name.endsWith(".apk") }.associate { it.name to it.readText() }

    @Test fun aSignedPackageReplacesTheMacProgram() {
        val print = signer()
        File(home, "zappette.jar").writeText("ancien"); File(home, "Zappette-2.0.apk").writeText("vieux"); File(home, "Zappette-TV-1.0.apk").writeText("vieux")
        val updates = Updates(home, "2.0", print, java("2.1"))
        var restarted = 0
        val server = RelayServer(mac, guests, "MacBook", ClaudeCode("rien", File(home, "travail"), File(home, "mcp.json"), 5), access, home, updates, null, { restarted++ })
        thread(isDaemon = true) { server.serve(port) }; Thread.sleep(300)
        refused("Associe") { client.sendPackage(pack("2.1")) {} }
        pair()
        refused("Aucun nouveau paquet") { client.install("macUpdate") }
        refused("signature") { client.sendPackage(pack("2.3", sign = false)) {} }
        refused("signature") { client.sendPackage(pack("2.3", extra = "zappette.jar")) {} } // modified after signing
        refused("signature") { client.sendPackage(pack("2.3", extra = "ajout.sh")) {} } // added after signing
        refused("plus ancien") { client.sendPackage(pack("1.9")) {} }
        refused("déjà") { client.sendPackage(pack("2.0")) {} }
        assertTrue(client.versions()!!.isNull("next")); assertEquals("ancien", installed()["zappette.jar"])
        var last = 0
        assertEquals("2.1", client.sendPackage(pack("2.1")) { last = it }); assertEquals(100, last)
        assertEquals("1.9", client.versions()!!.getJSONObject("next").getString("tv"))
        assertEquals("2.1", client.install("macUpdate").getString("version")); Thread.sleep(200); assertEquals(1, restarted)
        assertEquals(mapOf("zappette.jar" to "programme 2.1", "Zappette-2.1.apk" to "tel 2.1", "Zappette-TV-1.9.apk" to "tv"), installed())
        assertEquals("ancien", File(home, "sauvegarde-2.0/zappette.jar").readText())
        // Three failed starts: the old version comes back.
        val next = Updates(home, "2.1", print)
        repeat(3) { assertFalse(next.starting()) }
        assertTrue(next.starting()); assertEquals(mapOf("zappette.jar" to "ancien", "Zappette-2.0.apk" to "vieux", "Zappette-TV-1.0.apk" to "vieux"), installed())
        assertFalse(next.starting())
    }

    @Test fun aProgramThatDoesNotStartIsNotInstalled() {
        val print = signer(); File(home, "zappette.jar").writeText("ancien")
        val updates = Updates(home, "2.0", print, "/bin/false")
        updates.inbox.mkdirs(); pack("2.1").copyTo(File(updates.inbox, "depose.zip"))
        assertEquals("2.1", updates.waiting()!!.version)
        refused("ne démarre pas") { updates.install() }
        assertEquals(mapOf("zappette.jar" to "ancien"), installed()); assertFalse(updates.starting())
    }

    @Test fun aTelevisionCannotUpdateTheMac() {
        start("true")
        val tv = RelayClient(Identity.loadOrCreate(FileStore(null)), FileStore(null), port, tv = true)
        tv.pair("127.0.0.1", guests.invite(tv = true), "TV")
        refused("plus associé") { tv.versions(); tv.install("macUpdate") }
        refused("plus associé") { tv.install("tvUpdate") }
    }
}
