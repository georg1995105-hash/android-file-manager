package io.personal.filemanager.data

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.PriorityQueue
import io.personal.filemanager.core.FileTypes
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Наборы файлов, которые берутся из индекса Android (MediaStore), а не сканированием накопителя. */
enum class MediaCategory {
    RECENT, PHOTOS, VIDEOS, AUDIO, DOCUMENTS, ARCHIVES, APKS, DOWNLOADS
}

enum class MediaSort { ADDED, MODIFIED, SIZE, NAME }

data class CategoryStats(val totalBytes: Long, val count: Int)

/**
 * Запросы к MediaStore. С разрешением «доступ ко всем файлам» индекс содержит все файлы
 * общего хранилища, включая документы и архивы. Даты MediaStore — в секундах.
 */
class MediaRepository(context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val filesUri: Uri = MediaStore.Files.getContentUri("external")
    // Keep background tile scans from competing with interactive searches for every I/O thread.
    private val statsDispatcher = Dispatchers.IO.limitedParallelism(2)

    @Suppress("DEPRECATION")
    private val dataColumn = FileColumns.DATA

    private val projection = arrayOf(
        FileColumns._ID,
        dataColumn,
        FileColumns.DISPLAY_NAME,
        FileColumns.SIZE,
        FileColumns.DATE_ADDED,
        FileColumns.DATE_MODIFIED,
        FileColumns.MIME_TYPE,
    )

    private data class Selection(val sql: String, val args: Array<String>)

    private fun likeAny(column: String, patterns: Collection<String>): Selection =
        Selection(
            sql = patterns.joinToString(" OR ", prefix = "(", postfix = ")") { "$column LIKE ?" },
            args = patterns.toTypedArray(),
        )

    private fun selectionFor(category: MediaCategory): Selection {
        // Папки в индексе не имеют MIME-типа.
        val base = "${FileColumns.MIME_TYPE} IS NOT NULL"
        val extra: Selection? = when (category) {
            MediaCategory.RECENT -> null
            MediaCategory.PHOTOS -> Selection("${FileColumns.MEDIA_TYPE} = ?", arrayOf(FileColumns.MEDIA_TYPE_IMAGE.toString()))
            MediaCategory.VIDEOS -> Selection("${FileColumns.MEDIA_TYPE} = ?", arrayOf(FileColumns.MEDIA_TYPE_VIDEO.toString()))
            MediaCategory.AUDIO -> {
                val extensions = likeAny(FileColumns.DISPLAY_NAME, FileTypes.audioExtensions.map { "%.$it" })
                Selection("(${FileColumns.MEDIA_TYPE} = ? OR ${extensions.sql})",
                    arrayOf(FileColumns.MEDIA_TYPE_AUDIO.toString()) + extensions.args)
            }
            MediaCategory.DOCUMENTS -> likeAny(FileColumns.DISPLAY_NAME, FileTypes.documentExtensions.map { "%.$it" })
            MediaCategory.ARCHIVES -> likeAny(FileColumns.DISPLAY_NAME, FileTypes.archiveLikePatterns)
            MediaCategory.APKS -> likeAny(FileColumns.DISPLAY_NAME, FileTypes.apkExtensions.map { "%.$it" })
            MediaCategory.DOWNLOADS -> if (Build.VERSION.SDK_INT >= 29) {
                Selection("${FileColumns.RELATIVE_PATH} LIKE ?", arrayOf("Download/%"))
            } else {
                val path = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
                Selection("$dataColumn LIKE ?", arrayOf("$path/%"))
            }
        }
        return if (extra == null) Selection(base, emptyArray()) else Selection("$base AND ${extra.sql}", extra.args)
    }

    private fun query(selection: Selection, sortOrder: String?, limit: Int, columns: Array<String> = projection, signal: CancellationSignal? = null): Cursor? {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection.sql)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selection.args)
            if (sortOrder != null) putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
            if (limit > 0) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        return resolver.query(filesUri, columns, args, signal)
    }

    private fun Cursor.readEntries(skipHidden: Boolean, maxItems: Int, signal: CancellationSignal? = null): List<FileEntry> {
        val iData = getColumnIndexOrThrow(dataColumn)
        val iName = getColumnIndexOrThrow(FileColumns.DISPLAY_NAME)
        val iSize = getColumnIndexOrThrow(FileColumns.SIZE)
        val iAdded = getColumnIndexOrThrow(FileColumns.DATE_ADDED)
        val iModified = getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
        val iMime = getColumnIndexOrThrow(FileColumns.MIME_TYPE)
        val iId = getColumnIndex(FileColumns._ID)
        val result = ArrayList<FileEntry>(maxItems.coerceAtMost(512))
        while (result.size < maxItems && moveToNext()) {
            signal?.throwIfCanceled()
            val path = getString(iData) ?: continue
            // MediaScannerConnection is asynchronous: do not show stale index rows.
            if (!File(path).isFile) continue
            if (skipHidden && FileSystemRepository.hasHiddenSegment(path)) continue
            val name = getString(iName) ?: path.substringAfterLast('/')
            result += FileEntry(
                path = path,
                name = name,
                isDirectory = false,
                size = getLong(iSize),
                lastModified = getLong(iModified) * 1000L,
                dateAdded = getLong(iAdded).takeIf { it > 0 }?.times(1000L),
                mimeType = getString(iMime),
                mediaId = if (iId >= 0) getLong(iId) else null,
            )
        }
        return result
    }

    /**
     * Recent candidates may have been re-indexed today. DATE_ADDED makes a row
     * worth inspecting but never supplies membership/order/display date.
     * File metadata is read only after inexpensive path filtering. No full disk
     * traversal and no MediaStore writes.
     */
    private fun recentCursor(minMs: Long, signal: CancellationSignal?): Cursor? {
        val takenColumn = MediaStore.Images.ImageColumns.DATE_TAKEN
        fun openCursor(withTaken: Boolean): Cursor? {
            val seconds = (minMs / 1000L).toString()
            val terms = mutableListOf("${FileColumns.DATE_MODIFIED} >= ?", "${FileColumns.DATE_ADDED} >= ?")
            val args = mutableListOf(seconds, seconds)
            if (withTaken) {
                terms += "$takenColumn >= ?"
                args += minMs.toString()
            }
            val base = selectionFor(MediaCategory.RECENT)
            val filter = Selection("${base.sql} AND (${terms.joinToString(" OR ")})", base.args + args)
            val columns = if (withTaken) projection + takenColumn else projection
            return query(filter, "${FileColumns.DATE_MODIFIED} DESC", 0, columns, signal)
        }
        // Some Android providers (including older TV builds) do not expose
        // DATE_TAKEN in Files. Fall back only to the same existing base columns.
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                openCursor(true)?.let { return it }
            } catch (_: IllegalArgumentException) {
                signal?.throwIfCanceled()
            } catch (_: SQLiteException) {
                signal?.throwIfCanceled()
            }
        }
        return openCursor(false)
    }

    private data class ActualFileTimes(val modified: Long, val created: Long?)

    private fun actualFileTimes(path: String): ActualFileTimes? {
        val file = File(path)
        val attrs = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (attrs != null) {
            if (!attrs.isRegularFile) return null
            return ActualFileTimes(attrs.lastModifiedTime().toMillis(), attrs.creationTime().toMillis())
        }
        // Existing File APIs on filesystems/providers with no basic attributes.
        if (!file.isFile) return null
        return ActualFileTimes(file.lastModified(), null)
    }

    /** One predicate and one effective file timestamp for the dashboard, full list and tile counts. */
    private fun forEachRecent(nowMs: Long, minMs: Long, signal: CancellationSignal?, accept: (FileEntry) -> Unit) {
        recentCursor(minMs, signal)?.use { c ->
            val iData = c.getColumnIndexOrThrow(dataColumn)
            val iName = c.getColumnIndexOrThrow(FileColumns.DISPLAY_NAME)
            val iSize = c.getColumnIndexOrThrow(FileColumns.SIZE)
            val iAdded = c.getColumnIndexOrThrow(FileColumns.DATE_ADDED)
            val iModified = c.getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
            val iTaken = c.getColumnIndex(MediaStore.Images.ImageColumns.DATE_TAKEN)
            val iMime = c.getColumnIndexOrThrow(FileColumns.MIME_TYPE)
            val iId = c.getColumnIndexOrThrow(FileColumns._ID)
            while (c.moveToNext()) {
                signal?.throwIfCanceled()
                val path = c.getString(iData) ?: continue
                if (!RecentFilePolicy.allowsPath(path)) continue
                val actual = actualFileTimes(path) ?: continue
                val indexedModified = RecentFilePolicy.millisFromSeconds(c.getLong(iModified))
                val taken = if (iTaken >= 0 && !c.isNull(iTaken)) c.getLong(iTaken) else null
                val event = RecentFilePolicy.recentAt(nowMs, minMs, actual.modified, actual.created,
                    indexedModified, taken) ?: continue
                accept(FileEntry(
                    path = path,
                    name = c.getString(iName) ?: path.substringAfterLast('/'),
                    isDirectory = false,
                    size = c.getLong(iSize),
                    lastModified = actual.modified.takeIf { it > 0L } ?: indexedModified ?: 0L,
                    dateAdded = RecentFilePolicy.millisFromSeconds(c.getLong(iAdded)),
                    mimeType = c.getString(iMime),
                    mediaId = c.getLong(iId),
                    recentAt = event,
                ))
            }
        }
    }

    private fun listRecent(sort: MediaSort, limit: Int, signal: CancellationSignal?): List<FileEntry> {
        if (limit <= 0) return emptyList()
        val byDate = compareByDescending<FileEntry> { it.recentAt ?: 0L }.thenBy { it.path }
        val ordering = when (sort) {
            MediaSort.ADDED, MediaSort.MODIFIED -> byDate  // existing saved date preferences remain valid
            MediaSort.SIZE -> compareByDescending<FileEntry> { it.size }.then(byDate)
            MediaSort.NAME -> compareBy<FileEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.then(byDate)
        }
        // Filter before limiting and retain only the best N eligible records.
        // This is correct even when a re-index supplied thousands of stale candidates.
        val best = PriorityQueue<FileEntry>(limit.coerceIn(1, 512), ordering.reversed())
        val nowMs = System.currentTimeMillis()
        forEachRecent(nowMs, RecentFilePolicy.windowStart(nowMs), signal) { entry ->
            if (best.size < limit) best.add(entry)
            else if (ordering.compare(entry, best.peek()) < 0) {
                best.poll()
                best.add(entry)
            }
        }
        return best.sortedWith(ordering)
    }

    fun list(category: MediaCategory, sort: MediaSort = MediaSort.ADDED, limit: Int = DEFAULT_LIMIT, signal: CancellationSignal? = null): List<FileEntry> {
        if (category == MediaCategory.RECENT) return listRecent(sort, limit, signal)
        val sortOrder = when (sort) {
            MediaSort.ADDED -> "${FileColumns.DATE_ADDED} DESC"
            MediaSort.MODIFIED -> "${FileColumns.DATE_MODIFIED} DESC"
            MediaSort.SIZE -> "${FileColumns.SIZE} DESC"
            MediaSort.NAME -> "${FileColumns.DISPLAY_NAME} ASC"
        }
        val entries = query(selectionFor(category), sortOrder, 0, signal = signal)?.use { it.readEntries(skipHidden = true, maxItems = limit, signal = signal) }.orEmpty()
        // SQLite сравнивает имена побайтно (заглавные раньше строчных) — итог упорядочиваем без учёта регистра.
        return if (sort == MediaSort.NAME) entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) else entries
    }

    /** Поиск по имени во всём индексе; спецсимволы LIKE экранируются. */
    fun search(text: String, limit: Int = DEFAULT_LIMIT, signal: CancellationSignal? = null): List<FileEntry> {
        val q = text.trim()
        if (q.isEmpty()) return emptyList()
        val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val selection = Selection(
            "${FileColumns.MIME_TYPE} IS NOT NULL AND ${FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'",
            arrayOf("%$escaped%"),
        )
        return query(selection, "${FileColumns.DATE_MODIFIED} DESC", 0, signal = signal)?.use { it.readEntries(skipHidden = false, maxItems = limit, signal = signal) }.orEmpty()
    }

    /** Размер и количество файлов категории (для плиток главной). */
    fun stats(category: MediaCategory, addedAfterSeconds: Long? = null, signal: CancellationSignal? = null): CategoryStats {
        if (category == MediaCategory.RECENT) {
            val nowMs = System.currentTimeMillis()
            val minMs = maxOf(RecentFilePolicy.windowStart(nowMs),
                addedAfterSeconds?.let { RecentFilePolicy.millisFromSeconds(it) } ?: 0L)
            var total = 0L
            var count = 0
            forEachRecent(nowMs, minMs, signal) { entry ->
                total += entry.size
                count++
            }
            return CategoryStats(total, count)
        }
        var selection = selectionFor(category)
        if (addedAfterSeconds != null) {
            selection = Selection(
                "${selection.sql} AND ${FileColumns.DATE_ADDED} >= ?",
                selection.args + addedAfterSeconds.toString(),
            )
        }
        val columns = arrayOf(dataColumn, FileColumns.SIZE)
        return query(selection, null, 0, columns, signal)?.use { c ->
            val iData = c.getColumnIndexOrThrow(dataColumn)
            val iSize = c.getColumnIndexOrThrow(FileColumns.SIZE)
            var total = 0L
            var count = 0
            while (c.moveToNext()) {
                signal?.throwIfCanceled()
                val path = c.getString(iData) ?: continue
                if (!File(path).isFile || FileSystemRepository.hasHiddenSegment(path)) continue
                total += c.getLong(iSize)
                count++
            }
            CategoryStats(total, count)
        } ?: CategoryStats(0, 0)
    }

    suspend fun listCancellable(category: MediaCategory, sort: MediaSort = MediaSort.ADDED, limit: Int = DEFAULT_LIMIT): List<FileEntry> =
        withContext(Dispatchers.IO) { cancellableMediaRead { list(category, sort, limit, it) } }

    suspend fun searchCancellable(text: String): List<FileEntry> =
        withContext(Dispatchers.IO) { cancellableMediaRead { search(text, signal = it) } }

    suspend fun statsCancellable(category: MediaCategory, addedAfterSeconds: Long? = null): CategoryStats =
        withContext(statsDispatcher) { cancellableMediaRead { stats(category, addedAfterSeconds, it) } }

    /** Сигнал об изменениях в индексе: экраны обновляются сами, без кнопки «Обновить». */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(filesUri, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    companion object {
        const val DEFAULT_LIMIT = 300
        /** Аудио часто содержит десятки тысяч голосовых: 300 — не «всё». */
        const val AUDIO_LIMIT = 25_000
    }
}

/** Cancel the provider query and stop cursor traversal when a newer screen request supersedes it. */
internal suspend fun <T> cancellableMediaRead(block: (CancellationSignal) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        try {
            continuation.resumeWith(Result.success(block(signal)))
        } catch (e: Exception) {
            continuation.resumeWith(Result.failure(e))
        }
    }
