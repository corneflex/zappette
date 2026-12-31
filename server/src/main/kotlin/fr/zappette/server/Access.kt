package fr.zappette.server

import fr.zappette.core.FileStore
import fr.zappette.core.TvException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Folder open to paired phones. It is chosen on the Mac, and nowhere else. */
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
         * Claude Code settings that lock its commands into [folder]: macOS refuses to let them write elsewhere, read the rest
         * of the home folder or reach the network. If this protection does not start, neither does Claude Code.
         */
        fun settings(folder: File): String {
            val root = "/${folder.path}" // "//path" designates an absolute path in Claude Code's rules
            // These files run programs when the project is opened: changing them would allow leaving the folder later.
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
