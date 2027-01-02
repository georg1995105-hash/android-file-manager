package io.personal.filemanager.data.transfer

import android.content.Context
import android.content.pm.PackageManager
import io.personal.filemanager.data.StorageRepository
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Журнал не содержит токенов, ключей сеанса или права удаления оригиналов. */
internal class TransferHistory(private val context: Context) {
    private val prefs = context.getSharedPreferences("transfer-history", Context.MODE_PRIVATE)
    private val storage = StorageRepository(context)
    private val privateFolder = File(context.filesDir.canonicalFile, "received")
    private fun defaultFolder() = if (storage.hasAllFilesAccess()) File(storage.downloadsPath, "Передача") else privateFolder
    private val folder = MutableStateFlow(prefs.getString("folder", null)?.let { File(it) } ?: defaultFolder())
    val directory = folder.asStateFlow()

    data class Entry(
        val time: Long, val peer: String, val size: Long, val path: String,
        val received: Boolean, val verified: Boolean, val apkHash: String,
        val sourcePath: String = "", val sourceUri: String = "",
        val sourceModified: Long = 0L, val sourceHash: String = "",
    ) {
        val name get() = File(path).name
        val installable get() = received && verified && name.endsWith(".apk", true) && apkHash.matches(Regex("[a-f0-9]{64}"))
    }

    private val records = MutableStateFlow(runCatching {
        val array = JSONArray(prefs.getString("records", "[]") ?: "[]")
        List(minOf(array.length(), 50)) { i ->
            with(array.getJSONObject(i)) {
                Entry(getLong("time"), getString("peer"), getLong("size"), getString("path"),
                    getBoolean("received"), getBoolean("verified"), optString("apkHash"),
                    optString("sourcePath"), optString("sourceUri"), optLong("sourceModified"), optString("sourceHash"))
            }
        }
    }.getOrDefault(emptyList()))
    val entries = records.asStateFlow()

    fun sent(item: TransferManager.Shared, device: String, verified: Boolean) {
        // Never mistake a disposable staging copy for the original. It is
        // deleted on process restart; the provider UA remains authoritative.
        val ordinary = runCatching {
            val file = item.file.canonicalFile
            file.takeIf { it.isFile && it.canRead() &&
                it == item.file.absoluteFile &&
                !it.toPath().startsWith(context.cacheDir.canonicalFile.toPath()) &&
                it.length() == item.size && it.lastModified() == item.modified }
        }.getOrNull()
        add(Entry(System.currentTimeMillis(), device.take(100), item.size, item.name, false, verified, "",
            sourcePath = ordinary?.path.orEmpty(), sourceUri = item.sourceUri,
            sourceModified = ordinary?.lastModified() ?: 0L, sourceHash = item.hash))
    }

    /** Explicit document-picker result only, never guess a legacy original by display name. */
    suspend fun locate(entry: Entry, uri: android.net.Uri): Entry {
        require(uri.scheme == "content") { "Выберите локальный файл" }
        val resolver = context.contentResolver
        val matched = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,
            android.provider.OpenableColumns.SIZE), null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == entry.name && !it.isNull(1) && it.getLong(1) == entry.size
        } == true
        check(matched) { "Имя или размер не совпадает. Выберите исходный файл." }
        verifyLocated(entry) { resolver.openInputStream(uri) ?: error("Файл недоступен") }
        // This is a narrow existing OpenDocument grant, not any global permission.
        runCatching { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return attachSource(entry, uri = uri.toString())
    }

    /** Local picker alternative for TV without a system DocumentsUI provider. */
    suspend fun locateLocal(entry: Entry, file: File): Entry {
        check(file.absoluteFile == file.canonicalFile && file.isFile && file.canRead() &&
            file.name == entry.name && file.length() == entry.size) { "Имя или размер не совпадает. Выберите исходный файл." }
        verifyLocated(entry) { Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS) }
        return attachSource(entry, path = file.path, modified = file.lastModified())
    }

    private suspend fun verifyLocated(entry: Entry, stream: () -> java.io.InputStream) {
        val expected = entry.sourceHash.ifBlank { entry.apkHash }
        if (!expected.matches(Regex("[a-f0-9]{64}"))) return
        val hash = MessageDigest.getInstance("SHA-256")
        stream().use {
            val buffer = ByteArray(256 * 1024)
            var remaining = entry.size
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                val n = it.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                check(n > 0) { "Файл изменился" }
                hash.update(buffer, 0, n)
                remaining -= n
            }
            check(it.read() == -1 && hash.digest().hex() == expected) { "Файл не совпадает с историей передачи" }
        }
    }

    @Synchronized
    private fun attachSource(entry: Entry, path: String = "", uri: String = "", modified: Long = 0L): Entry {
        check(entry in records.value) { "Запись истории уже недоступна" }
        val updated = entry.copy(sourcePath = path, sourceUri = uri, sourceModified = modified)
        persist(records.value.map { if (it == entry) updated else it })
        return updated
    }

    /** Передавать SHA-256 только после проверенного приёма от приложения по TLS. */
    // Called on the transfer worker only. A failed disk commit does not undo
    // the published file or the row already visible in this process.
    fun generation(): String = prefs.getString("generation", "").orEmpty()

    @Synchronized
    fun received(file: File, size: Long, hash: String, peer: String = "",
                 time: Long = System.currentTimeMillis(), epoch: String = generation()): Boolean {
        if (epoch != generation()) return true
        val verified = hash.matches(Regex("[a-f0-9]{64}"))
        val apkHash = if (verified && file.extension.equals("apk", true)) hash else ""
        // Android may alias /data/user/0 to /data/data. Resolve only the app-owned base,
        // keeping all checks on the actual received path and any links below it.
        val base = listOf(context.filesDir, context.cacheDir).firstOrNull { file.toPath().startsWith(it.toPath()) }
        val path = if (base == null) file else File(base.canonicalFile, file.relativeTo(base).path)
        if (records.value.any { it.received && it.path == path.absolutePath &&
                it.time == time && it.size == size && it.sourceHash == (if (verified) hash else "") }) {
            return persist(records.value, durable = true)
        }
        return add(Entry(time, peer.take(100), size, path.absolutePath, true, verified, apkHash,
            sourceHash = if (verified) hash else ""))
    }

    @Synchronized
    /** Removes received files and their history rows. Returns how many files could not be deleted. */
    fun deleteReceived(entries: Collection<Entry>): Int {
        val gone = entries.distinct().filter { entry ->
            // Never delete a separately located source or a stale history selection.
            entry.received && entry in records.value &&
                ReceivedFileDeletion.remove(File(entry.path), entry.size, entry.sourceHash.ifBlank { entry.apkHash })
        }.toSet()
        persist(records.value.filterNot { it in gone })
        return entries.size - gone.size
    }

    /** Explicitly remove old unavailable received records only: never touch any filesystem object. */
    @Synchronized
    fun removeReceivedHistoryRows(entries: Collection<Entry>): Int {
        val current = records.value
        val gone = entries.distinct().filter { it.received && it in current }.toSet()
        if (gone.isNotEmpty()) persist(current.filterNot { it in gone })
        return entries.size - gone.size
    }

    @Synchronized
    private fun add(entry: Entry): Boolean =
        persist(listOf(entry) + records.value.take(49), durable = entry.received)

    private fun persist(next: List<Entry>, durable: Boolean = false): Boolean {
        val array = JSONArray()
        for (e in next) array.put(JSONObject().put("time", e.time).put("peer", e.peer)
            .put("size", e.size).put("path", e.path).put("received", e.received)
            .put("verified", e.verified).put("apkHash", e.apkHash)
            .put("sourcePath", e.sourcePath).put("sourceUri", e.sourceUri)
            .put("sourceModified", e.sourceModified).put("sourceHash", e.sourceHash))
        val edit = prefs.edit().putString("records", array.toString())
        val saved = if (durable) edit.commit() else { edit.apply(); true }
        records.value = next
        return saved
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove("records").putString("generation", java.util.UUID.randomUUID().toString()).apply()
        records.value = emptyList()
    }

    fun roots(): List<Pair<File, String>> = buildList {
        if (storage.hasAllFilesAccess()) add(File(storage.rootPath) to "Встроенная память")
        storage.removableVolumes().filterNot { it.readOnly }.forEach { add(File(it.path) to "USB / SD · ${it.title}") }
    }

    @Synchronized
    fun refreshDefault() {
        if (!prefs.contains("folder")) folder.value = defaultFolder()
    }

    fun selectFolder(selected: File?) {
        val target = validateFolder(selected ?: defaultFolder(), selected == null)
        synchronized(this) {
            prefs.edit().putString("folder", selected?.absolutePath).apply()
            folder.value = target
        }
    }

    fun requireDestination(): File {
        val (target, default) = synchronized(this) {
            refreshDefault()
            directory.value to !prefs.contains("folder")
        }
        return validateFolder(target, default)
    }

    private fun validateFolder(target: File, default: Boolean): File {
        val unavailable = "Папка недоступна. Подключите накопитель или выберите другую папку приёма."
        if (!default) {
            check(roots().any { target.toPath().startsWith(it.first.toPath()) }) { unavailable }
        }
        check(target.absoluteFile == target.canonicalFile) { unavailable }
        check((target.isDirectory || default && (target.mkdirs() || target.isDirectory)) && target.canWrite()) { unavailable }
        val staging = File(target, ".staging")
        check(!Files.isSymbolicLink(staging.toPath()) && (!staging.exists() || staging.isDirectory)) { unavailable }
        return target
    }

    /** Проверяем те же байты, которые получит Android, даже если на USB подменят исходный файл. */
    @Suppress("DEPRECATION")
    suspend fun prepareApk(entry: Entry): File {
        val source = File(entry.path)
        val changed = "APK изменён или недоступен. Получите файл заново."
        check(entry.installable && entry in entries.value && source.absoluteFile == source.canonicalFile &&
            source.isFile && source.length() == entry.size) { changed }
        val root = File(context.cacheDir, "imported-files/transfer-apk")
        check(root.isDirectory || root.mkdirs()) { "Недоступен кэш приложения" }
        root.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000 }?.forEach { it.delete() }
        check(root.usableSpace - 64L * 1024 * 1024 >= entry.size) { "Недостаточно места для проверки APK" }
        val copy = File.createTempFile("received-", ".apk", root)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
                copy.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var left = entry.size
                    while (left > 0) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                        check(n > 0) { changed }
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        left -= n
                    }
                    check(input.read() == -1) { changed }
                }
            }
            check(digest.digest().hex() == entry.apkHash) { changed }
            val info = context.packageManager.getPackageArchiveInfo(copy.path, PackageManager.GET_SIGNATURES)
            check(!info?.signatures.isNullOrEmpty()) { "Android не смог проверить подпись APK" }
            return copy
        } catch (e: Exception) {
            copy.delete()
            throw e
        }
    }
}
