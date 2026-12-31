package fr.zappette.server

import fr.zappette.core.FileStore
import fr.zappette.core.TvException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Dossier ouvert aux téléphones associés. Il se choisit sur le Mac, et nulle part ailleurs. */
class Access(private val file: File) {
    val folder: File? get() = FileStore(file).get(KEY)?.let(::File)?.takeIf { it.isDirectory }

    fun open(path: String): File {
        val folder = File(path).canonicalFile
        if (!folder.isDirectory) throw TvException("Ce dossier n'existe pas : $folder")
        val home = File(System.getenv("HOME") ?: System.getProperty("user.home")).canonicalFile
        if (home.startsWith(folder)) throw TvException("Choisis un dossier plus précis que $folder : il contient tes mots de passe et tes réglages.")
        FileStore(file).put(KEY, folder.path)
        return folder
    }

    fun close() = FileStore(file).put(KEY, null)

    companion object {
        private const val KEY = "access.folder"

        /**
         * Réglages de Claude Code qui enferment ses commandes dans [folder] : macOS leur refuse d'écrire ailleurs, de lire le reste
         * du dossier personnel et de joindre le réseau. Si cette protection ne démarre pas, Claude Code ne démarre pas non plus.
         */
        fun settings(folder: File): String {
            val root = "/${folder.path}" // « //chemin » désigne un chemin absolu dans les règles de Claude Code
            // Ces fichiers lancent des programmes quand on ouvre le projet : les modifier permettrait de sortir du dossier plus tard.
            val traps = listOf(".git/hooks/**", ".git/config", ".claude/settings*.json", ".claude/hooks/**", ".mcp.json", ".vscode/**", ".idea/**")
            return JSONObject()
                .put("permissions", JSONObject()
                    .put("blockReadsOutsideWorkingDirectories", true)
                    .put("blockWritesOutsideWorkingDirectories", true)
                    .put("deny", JSONArray(traps.map { "Edit($root/$it)" })))
                .put("sandbox", JSONObject()
                    .put("enabled", true)
                    .put("failIfUnavailable", true)
                    .put("autoAllowBashIfSandboxed", true)
                    .put("allowUnsandboxedCommands", false)
                    .put("network", JSONObject().put("strictAllowlist", true).put("allowedDomains", JSONArray())))
                .toString()
        }
    }
}
