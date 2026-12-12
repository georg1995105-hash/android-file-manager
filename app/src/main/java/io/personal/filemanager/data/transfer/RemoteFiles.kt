package io.personal.filemanager.data.transfer

import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** One locally approved root and one paired TLS session. IDs are valid for one page only. */
internal class RemoteFiles(val root: File, private val rescan: (String) -> Unit = {}) {
    private class Entry(val file: File, val stamp: FileStamp, val size: Long, val modified: Long) {
        var hash: String? = null
    }

    private val entries = mutableMapOf<String, Entry>()
    @Volatile private var revoked = false

    private fun directoryIdentity(dir: File): Pair<Long, Long> {
        require(dir.isAbsolute && dir.canonicalFile == dir && dir.toPath().startsWith(root.toPath()))
        val stat = Os.lstat(dir.path)
        require(OsConstants.S_ISDIR(stat.st_mode))
        return stat.st_dev to stat.st_ino
    }

    private val identity = directoryIdentity(root)

    @Synchronized fun revoke() {
        revoked = true
        entries.clear()
    }

    private fun checkRoot() {
        check(!revoked && directoryIdentity(root) == identity) { "Доступ к папке закрыт" }
    }

    private fun allowed(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith('.') && name.none {
            it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '/' || it == '\\'
        }

    fun list(request: JSONObject): JSONObject {
        checkRoot()
        val path = request.getString("path")
        val offset = request.optInt("offset", 0)
        require(offset >= 0 && path.length <= 4096)
        var folder = root
        if (path.isNotEmpty()) for (part in path.split('/')) {
            require(allowed(part))
            folder = File(folder, part)
            directoryIdentity(folder)
        }
        val before = directoryIdentity(folder)
        val names = folder.list()?.filter(::allowed)?.sorted() ?: error("Папка недоступна")
        val page = mutableMapOf<String, Entry>()
        val rows = JSONArray()
        var next = offset
        while (next < names.size && rows.length() < 100) {
            val child = File(folder, names[next++])
            if (Files.isSymbolicLink(child.toPath())) continue
            val row = JSONObject().put("name", child.name)
            if (child.isDirectory) {
                rows.put(row.put("directory", true))
            } else {
                val stamp = child.stamp() ?: continue
                if (!child.canRead() || runCatching { IncomingTransfer.validatePath(child.name) }.isFailure) continue
                val id = "r" + randomKey()
                val entry = Entry(child, stamp, child.length(), child.lastModified())
                page[id] = entry
                rows.put(row.put("directory", false).put("id", id).put("size", entry.size))
            }
        }
        synchronized(this) {
            checkRoot()
            check(directoryIdentity(folder) == before)
            entries.clear()
            entries.putAll(page)
        }
        return JSONObject().put("root", root.name).put("path", path).put("items", rows)
            .put("next", if (next < names.size) next else -1)
    }

    @Synchronized private fun checked(id: String): Entry {
        checkRoot()
        val e = entries[id] ?: error("Обновите список файлов")
        check(e.file.length() == e.size && e.file.lastModified() == e.modified && e.file.stamp() == e.stamp) {
            "Файл изменился или недоступен. Обновите список"
        }
        return e
    }

    /** Hash outside the lock so that the owner can revoke access during long reads. */
    private fun digest(entry: Entry) = fileHashes(entry.file) { check(!revoked) { "Доступ закрыт" } }.first

    fun file(request: JSONObject): JSONObject {
        val id = request.getString("id")
        val entry = checked(id)
        val hash = digest(entry)
        synchronized(this) {
            check(checked(id) === entry)
            entry.hash = hash
        }
        return JSONObject().put("id", id).put("name", entry.file.name)
            .put("size", entry.size).put("sha256", hash)
    }

    @Synchronized fun shared(id: String): TransferManager.Shared {
        val e = checked(id)
        return TransferManager.Shared(e.file, e.file.name, e.size, e.modified, checkNotNull(e.hash))
    }

    fun delete(request: JSONObject): JSONObject {
        val id = request.getString("id")
        val hash = request.getString("sha256")
        val entry = checked(id)
        require(request.getBoolean("confirmed") && shared(id).hash == hash)
        check(digest(entry) == hash) { "Содержимое файла изменилось" }
        synchronized(this) {
            check(checked(id) === entry && entry.hash == hash)
            Files.delete(entry.file.toPath())
            entries.remove(id)
        }
        runCatching { rescan(entry.file.absolutePath) }
        return JSONObject().put("deleted", true)
    }
}
