package fr.zappette.core

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Storage in a JSON file readable only by its owner, for a computer. Without a file, everything stays in memory.
 * Several processes share it (Claude Desktop, Claude Code, the relay): each write starts again from the current content.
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
                // Write alongside then rename: an interruption cannot leave a half-written file.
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
        /** Shared by all instances: one program cannot lock a file twice. */
        val LOCK = Any()
    }
}
