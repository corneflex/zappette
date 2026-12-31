package fr.zappette.core

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Stockage dans un fichier JSON lisible par son seul propriétaire, pour un ordinateur. Sans fichier, tout reste en mémoire.
 * Plusieurs processus se le partagent (Claude Desktop, Claude Code, le relais) : chaque écriture repart du contenu actuel.
 */
class FileStore(private val file: File?) : Store {
    private var data = JSONObject()
    private var seen = 0L to 0L

    init { synchronized(LOCK) { refresh() } }

    override fun get(key: String): String? = synchronized(LOCK) {
        refresh()
        data.opt(key) as? String
    }

    override fun put(key: String, value: String?): Unit = synchronized(LOCK) {
        if (get(key) == value) return
        if (file == null) {
            data.put(key, value)
            return
        }
        val folder = file.absoluteFile.parentFile
        if (folder.mkdirs()) restrict(folder)
        RandomAccessFile(File(folder, "${file.name}.verrou"), "rw").use { guard ->
            guard.channel.lock().use {
                if (file.isFile) data = JSONObject(file.readText())
                data.put(key, value)
                // Écrire à côté puis renommer : une coupure ne peut pas laisser un fichier à moitié écrit.
                val next = File(folder, "${file.name}.${System.nanoTime()}")
                next.createNewFile()
                restrict(next)
                next.writeText(data.toString())
                next.renameTo(file)
                seen = stamp(file)
            }
        }
    }

    private fun refresh() {
        if (file?.isFile != true) return
        val now = stamp(file)
        if (now == seen) return
        data = JSONObject(file.readText())
        seen = now
    }

    private fun stamp(f: File) = f.lastModified() to f.length()

    override fun getSecret(key: String) = get("secret.$key")
    override fun putSecret(key: String, value: String?) = put("secret.$key", value)
    override fun getBlob(key: String) = get("blob.$key")?.let(::decode64)
    override fun putBlob(key: String, value: ByteArray?) = put("blob.$key", value?.let(::encode64))

    private fun restrict(f: File) {
        f.setReadable(false, false)
        f.setWritable(false, false)
        f.setReadable(true, true)
        f.setWritable(true, true)
        if (f.isDirectory) { f.setExecutable(false, false); f.setExecutable(true, true) }
    }

    private companion object {
        /** Commun à toutes les instances : un même programme ne peut pas verrouiller deux fois un fichier. */
        val LOCK = Any()
    }
}
