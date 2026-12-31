package fr.zappette.server

import fr.zappette.core.AppController
import fr.zappette.core.FileStore
import fr.zappette.core.HttpServer
import fr.zappette.core.Identity
import fr.zappette.core.Relay
import fr.zappette.core.RelayClient
import fr.zappette.core.TvException
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

internal const val VERSION = "2.23"
private const val NAME = "zappette-mac"

/** Quitter aussitôt couperait la connexion avant que la TV ait lu les dernières touches. */
private const val LINGER = 500L
private val userHome = System.getenv("HOME") ?: System.getProperty("user.home")
private val computer by lazy { try { InetAddress.getLocalHost().hostName.substringBefore('.') } catch (_: IOException) { "Mac" } }
private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")

private const val HELP = """Zappette $VERSION, pour piloter la TV depuis cet ordinateur.

  zappette appairer [adresse]   relie cet ordinateur à la TV
  zappette "mets Arte"          envoie un ordre simple
  zappette ecran [non]          lit la chaîne affichée (la TV demande une fois ton accord)
  zappette mcp                  serveur MCP, lancé par Claude (entrée et sortie standard)
  zappette partager             serveur MCP pour les autres ordinateurs du réseau
  zappette service              serveur MCP permanent, réservé à cette machine (voir distance.sh)
  zappette jeton                affiche le jeton du serveur permanent
  zappette relais <claude>      relais permanent vers Claude Code (voir relais.sh)
  zappette associer             donne le code qui autorise un téléphone à questionner Claude Code
  zappette acces <dossier>      ouvre ce dossier et le Terminal, limité à lui, aux téléphones associés
  zappette acces non            referme cet accès
  zappette dissocier            retire un téléphone
  zappette essai [question]     pose une question à travers le relais
  zappette desktop <commande>   ajoute Zappette à la configuration de Claude Desktop"""

/** Image de la TV en JPEG de 1280 points de large, assez pour lire ses textes. */
private fun shrink(png: ByteArray): ByteArray {
    System.setProperty("java.awt.headless", "true") // sinon une icône apparaît dans le Dock du Mac
    val source = javax.imageio.ImageIO.read(png.inputStream()) ?: throw TvException("L'image de la TV est illisible.")
    val width = minOf(1280, source.width)
    val height = maxOf(1, source.height * width / source.width)
    val small = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
    small.createGraphics().apply {
        setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(source, 0, 0, width, height, null)
        dispose()
    }
    return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(small, "jpg", it) }.toByteArray()
}

fun main(args: Array<String>) {
    val home = File(System.getenv("ZAPPETTE_HOME") ?: "$userHome/.zappette")
    val controller by lazy { AppController(FileStore(File(home, "zappette.json")), VERSION, device = computer, shrink = ::shrink).also { it.start() } }
    try {
        when (args.firstOrNull()) {
            null, "aide", "help", "--help", "-h" -> out.println(HELP)
            "ecran" -> {
                val on = args.getOrNull(1) != "non"
                if (on) out.println("Regarde la TV : coche « Toujours autoriser », puis appuie sur OK avec sa télécommande.")
                out.println(controller.run("screen", "on" to on))
            }
            "mcp" -> stdio(controller)
            "appairer" -> pair(controller, args.getOrNull(1))
            "partager" -> share(controller)
            "service" -> {
                controller.startMcp(loopbackOnly = true)
                Thread.currentThread().join()
            }
            "jeton" -> out.println((controller.run("state") as JSONObject).getJSONObject("mcp").getString("token"))
            "relais" -> relay(controller, home, args.getOrNull(1) ?: throw TvException("Indique le chemin de la commande claude."))
            // Lancé par l'ancienne version sur la nouvelle, avant de lui laisser la place.
            "verifier" -> { AppController(FileStore(null), VERSION); Identity.loadOrCreate(FileStore(null)); out.println("Zappette $VERSION") }
            "associer" -> invite(home)
            "acces" -> open(Access(File(home, "relais.json")), args.getOrNull(1))
            "dissocier" -> dismiss(home)
            "essai" -> out.println(tryRelay(home, args.drop(1).joinToString(" ").ifEmpty { "Réponds seulement : prêt." }))
            "desktop" -> addToDesktop(args.getOrNull(1) ?: throw TvException("Indique le chemin de la commande zappette."))
            else -> {
                out.println((controller.run("ask", "text" to args.joinToString(" ")) as JSONObject).getString("answer"))
                finishTimers(controller)
            }
        }
    } catch (e: TvException) {
        System.out.flush()
        PrintStream(FileOutputStream(FileDescriptor.err), true, "UTF-8").println(e.message)
        exitProcess(1)
    }
    exitProcess(0)
}

/** Version bloquante de [AppController.call]. */
private fun AppController.run(method: String, vararg args: Pair<String, Any>): Any {
    val result = CompletableFuture<Pair<Boolean, Any>>()
    call(method, JSONObject().also { o -> args.forEach { (k, v) -> o.put(k, v) } }) { ok, value -> result.complete(ok to value) }
    val (ok, value) = result.get()
    if (!ok) throw TvException(value.toString())
    return value
}

/** Transport stdio : un message JSON par ligne. Rien d'autre ne doit sortir sur la sortie standard. */
private fun stdio(controller: AppController) {
    val calls = Executors.newCachedThreadPool()
    fun answer(line: String) {
        val body = controller.mcp.handle(line).body ?: return
        synchronized(out) { out.println(body.toString()) }
    }
    System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
        when {
            line.isBlank() -> Unit
            // Une commande peut durer plusieurs secondes : les autres messages ne doivent pas l'attendre.
            "\"tools/call\"" in line -> calls.execute { answer(line) }
            else -> answer(line)
        }
    }
    calls.shutdown()
    calls.awaitTermination(20, TimeUnit.SECONDS)
    finishTimers(controller)
}

/** « Éteins dans 30 minutes » doit aboutir même si la conversation se ferme entre-temps. */
private fun finishTimers(controller: AppController) {
    while (controller.hasTimers) Thread.sleep(500)
    Thread.sleep(LINGER)
}

private fun pair(controller: AppController, address: String?) {
    var host = address?.ifBlank { null } ?: askAddress()
    while (true) {
        try {
            controller.run("pairStart", "host" to host, "name" to "TV")
            break
        } catch (e: TvException) {
            out.println(e.message)
            host = askAddress()
        }
    }
    while (true) {
        try {
            controller.run("pairFinish", "code" to ask("Code affiché sur la TV : "))
            break
        } catch (e: TvException) {
            out.println(e.message)
            // Code mal recopié : la TV l'affiche encore. Sinon, l'appairage est à reprendre depuis le début.
            if (listOf("incorrect", "6 caractères").none { it in e.message!! }) controller.run("pairStart", "host" to host, "name" to "TV")
        }
    }
    val tv = controller.awaitTv()
    out.println("Connecté à ${tv.getString("model").ifEmpty { "la TV" }}.")
    while (true) {
        val reply = ask("\nMets une chaîne TNT à l'écran, puis appuie sur Entrée (ou tape n pour passer) : ")
        if (reply.startsWith("n", ignoreCase = true)) return
        try {
            out.println(controller.run("learnTuner"))
            return
        } catch (e: TvException) {
            out.println(e.message)
        }
    }
}

private fun AppController.awaitTv(): JSONObject {
    repeat(50) {
        val tv = (run("state") as JSONObject).getJSONObject("tv")
        if (tv.getString("link") == "CONNECTED") return tv
        Thread.sleep(200)
    }
    throw TvException("L'appairage a réussi, mais la TV ne répond pas encore. Réessaie dans un instant.")
}

private fun askAddress() = ask("Adresse IP de la TV (visible dans Zappette > Réglages) : ")

private fun ask(question: String): String {
    out.print(question)
    out.flush()
    return readLine()?.trim() ?: throw TvException("\nInterrompu.")
}

private fun share(controller: AppController) {
    controller.startMcp()
    val mcp = (controller.run("state") as JSONObject).getJSONObject("mcp")
    out.println("Serveur actif sur ${mcp.getString("url")}. Laisse cette fenêtre ouverte, Ctrl+C pour arrêter.\n\nSur l'autre ordinateur :\n")
    out.println("claude mcp add --transport http --scope user zappette ${mcp.getString("url")} --header \"Authorization: Bearer ${mcp.getString("token")}\"")
    Thread.currentThread().join()
}

// ---- Relais vers Claude Code

private val relayPort = System.getenv("ZAPPETTE_RELAIS")?.toIntOrNull() ?: Relay.PORT
private fun guests(home: File) = Guests(File(home, "relais.json"))
private fun identity(home: File) = Identity.loadOrCreate(FileStore(File(home, "zappette.json")))

/** Claude Code pilote la TV par un serveur MCP propre au relais, joignable de ce seul Mac, avec un jeton refait à chaque démarrage. */
private fun relay(controller: AppController, home: File, claude: String) {
    val updates = Updates(home, VERSION)
    if (updates.starting()) { System.err.println("La nouvelle version ne tenait pas : retour à l'ancienne."); exitProcess(1) }
    val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    val tv = HttpServer(0, { token }, controller.mcp).also { it.start(loopbackOnly = true) }
    val server = JSONObject().put("type", "http").put("url", "http://127.0.0.1:${tv.localPort}/mcp").put("headers", JSONObject().put("Authorization", "Bearer $token"))
    // Le jeton passe par un fichier privé : en argument, tout programme du Mac le verrait dans la liste des processus.
    val config = File(home, "relais-mcp.json")
    config.delete()
    Files.createFile(config.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    config.writeText(JSONObject().put("mcpServers", JSONObject().put(ClaudeCode.SERVER, server)).toString())
    var link = ""
    controller.listener = { event, data ->
        val now = data.optJSONObject("tv")?.optString("link").orEmpty()
        if (event == "state" && now != link) { link = now; System.err.println("${java.time.LocalDateTime.now().withNano(0)} TV : $now") }
    }
    kotlin.concurrent.thread(isDaemon = true) { Thread.sleep(20_000); updates.settled() }
    val tvApp = object : RelayServer.TvSide {
        override fun version() = controller.tvAppVersion()
        override fun install(file: File, version: String) = controller.installTvApp(file, version)
    }
    // launchd relance aussitôt le relais, avec la nouvelle version.
    val restart = { kotlin.concurrent.thread { Thread.sleep(700); System.err.println("Mise à jour : le relais redémarre."); Runtime.getRuntime().halt(0) }; Unit }
    RelayServer(identity(home), guests(home), computer, ClaudeCode(claude, File(home, "claude"), config), Access(File(home, "relais.json")), home, updates, tvApp, restart) { controller.run("homeAdopt", "home" to it) }.serve(relayPort)
}

private fun tryRelay(home: File, question: String): String {
    val identity = identity(home)
    val memory = FileStore(null).apply { put("mac.host", "127.0.0.1"); put("mac.pin", Identity.fingerprint(identity.certificate)) }
    return RelayClient(identity, memory, relayPort).ask(question, fresh = true) { out.println(it) }
}

private fun invite(home: File) {
    try { Socket("127.0.0.1", relayPort).close() } catch (_: IOException) { throw TvException("Le relais ne tourne pas. Lance d'abord relais.sh.") }
    val guests = guests(home)
    val code = guests.invite()
    out.println("Dans Zappette, sur le téléphone : Réglages > Mac\n")
    out.println("  Adresse : ${AppController.localAddress() ?: "voir Réglages Système > Réseau"}")
    out.println("  Code    : ${code.take(5)}-${code.drop(5)}\n")
    out.println("Le code sert une fois et expire dans dix minutes. J'attends le téléphone (Ctrl+C pour abandonner)…")
    while (guests.inviting) Thread.sleep(500)
    out.println(guests.newest?.let { "Associé : $it." } ?: "Aucun téléphone ne s'est associé. Relance la commande pour un nouveau code.")
}

private fun open(access: Access, path: String?) = when (path) {
    null -> out.println(access.folder?.let { "Dossier ouvert aux téléphones associés : $it" } ?: "Aucun dossier n'est ouvert aux téléphones.")
    "non" -> { access.close(); out.println("Les téléphones n'ont plus accès qu'au web et à la TV.") }
    else -> out.println("Dossier ouvert : ${access.open(path)}\nClaude Code peut y lire, modifier et lancer des commandes sans demander. Le reste du Mac lui est fermé.")
}

private fun dismiss(home: File) {
    val guests = guests(home)
    val phones = guests.phones
    if (phones.isEmpty()) return out.println("Aucun téléphone n'est associé.")
    phones.forEachIndexed { i, phone -> out.println("  ${i + 1}. ${phone.name}") }
    val phone = ask("Numéro du téléphone à retirer : ").toIntOrNull()?.let { phones.getOrNull(it - 1) } ?: throw TvException("Rien n'a été changé.")
    guests.remove(phone)
    out.println("${phone.name} ne peut plus questionner Claude Code.")
}

/** Ajoute le serveur au fichier de Claude Desktop sans toucher au reste, après en avoir gardé une copie. */
private fun addToDesktop(command: String) {
    val folder = File(userHome, "Library/Application Support/Claude")
    val file = File(folder, "claude_desktop_config.json")
    val config = try {
        if (file.isFile && file.length() > 0) JSONObject(file.readText()) else JSONObject()
    } catch (_: JSONException) {
        throw TvException("La configuration de Claude Desktop contient une erreur, je n'y touche pas : $file")
    }
    if (file.isFile) file.copyTo(File(folder, "claude_desktop_config.avant-zappette.json"), overwrite = true)
    val servers = config.optJSONObject("mcpServers") ?: JSONObject().also { config.put("mcpServers", it) }
    servers.put(NAME, JSONObject().put("command", command).put("args", org.json.JSONArray(listOf("mcp"))))
    folder.mkdirs()
    file.writeText(config.toString(2).replace("\\/", "/") + "\n")
    out.println("Zappette est ajoutée à Claude Desktop.")
}
