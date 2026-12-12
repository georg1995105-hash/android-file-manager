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
    ) {
        val name get() = File(path).name
        val installable get() = received && verified && name.endsWith(".apk", true) && apkHash.matches(Regex("[a-f0-9]{64}"))
    }

    private val records = MutableStateFlow(runCatching {
        val array = JSONArray(prefs.getString("records", "[]") ?: "[]")
        List(minOf(array.length(), 50)) { i ->
            with(array.getJSONObject(i)) {
                Entry(getLong("time"), getString("peer"), getLong("size"), getString("path"),
                    getBoolean("received"), getBoolean("verified"), optString("apkHash"))
            }
        }
    }.getOrDefault(emptyList()))
    val entries = records.asStateFlow()

    fun sent(item: TransferManager.Shared, device: String, verified: Boolean) =
        add(Entry(System.currentTimeMillis(), device.take(100), item.size, item.name, false, verified, ""))

    /** Передавать SHA-256 только после проверенного приёма от приложения по TLS. */
    fun received(file: File, size: Long, hash: String, peer: String = "") {
        val verified = hash.matches(Regex("[a-f0-9]{64}"))
        val apkHash = if (verified && file.extension.equals("apk", true)) hash else ""
        // Android may alias /data/user/0 to /data/data. Resolve only the app-owned base,
        // keeping all checks on the actual received path and any links below it.
        val base = listOf(context.filesDir, context.cacheDir).firstOrNull { file.toPath().startsWith(it.toPath()) }
        val path = if (base == null) file else File(base.canonicalFile, file.relativeTo(base).path)
        add(Entry(System.currentTimeMillis(), peer.take(100), size, path.absolutePath, true, verified, apkHash))
    }

    @Synchronized
    private fun add(entry: Entry) {
        val next = listOf(entry) + records.value.take(49)
        val array = JSONArray()
        for (e in next) array.put(JSONObject().put("time", e.time).put("peer", e.peer)
            .put("size", e.size).put("path", e.path).put("received", e.received)
            .put("verified", e.verified).put("apkHash", e.apkHash))
        prefs.edit().putString("records", array.toString()).apply()
        records.value = next
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove("records").apply()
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
