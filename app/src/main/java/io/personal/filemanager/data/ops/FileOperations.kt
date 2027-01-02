package io.personal.filemanager.data.ops

import io.personal.filemanager.data.FileSystemRepository
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/** Что делать, если в папке назначения уже есть объект с тем же именем. */
enum class ConflictPolicy { SKIP, RENAME, REPLACE }

class OperationCancelledException : Exception("Операция отменена")

data class OpProgress(
    val totalBytes: Long,
    val doneBytes: Long,
    val totalItems: Int,
    val doneItems: Int,
    val current: String,
) {
    val fraction: Float get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class OpReport(
    val done: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val failed: List<Pair<String, String>> = emptyList(),
    val cancelled: Boolean = false,
    /** Новые пути (для обновления индекса Android). */
    val created: List<String> = emptyList(),
    /** Пути, которых больше нет (для обновления индекса Android). */
    val removed: List<String> = emptyList(),
    /** Пояснение для пользователя (куда распаковано и т. п.). */
    val note: String? = null,
    /** Перемещённые объекты: старый путь → новый (для обновления избранного). */
    val moved: List<Pair<String, String>> = emptyList(),
) {
    val ok: Boolean get() = failed.isEmpty() && !cancelled
}

sealed interface RenameResult {
    data class Ok(val file: File) : RenameResult
    data class Error(val message: String) : RenameResult
}

/** «имя (1).ext», «имя (2).ext»…; для «.tar.gz» и подобных номер ставится до двойного расширения. */
fun uniqueTarget(dir: File, name: String): File {
    val (base, ext) = splitName(name)
    var i = 1
    while (true) {
        val candidate = File(dir, "$base ($i)$ext")
        if (!candidate.exists()) return candidate
        i++
    }
}

private val doubleExtensions = listOf(".tar.gz", ".tar.xz", ".tar.zst", ".tar.bz2", ".tar.lz4")

internal fun splitName(name: String): Pair<String, String> {
    doubleExtensions.firstOrNull { name.lowercase().endsWith(it) && name.length > it.length }?.let {
        return name.dropLast(it.length) to name.takeLast(it.length)
    }
    val dot = name.lastIndexOf('.')
    return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
}

/**
 * Безопасные операции с файлами (ТЗ §3, §8):
 * - копирование потоком во временный файл `.pfm-partial-*`, проверка размера, затем rename в итоговое имя;
 * - существующие объекты не перезаписываются без явного REPLACE, а при REPLACE старый уходит в корзину;
 * - перенос: сначала rename (тот же носитель), иначе копия → проверка → только потом удаление оригинала;
 * - при ошибке или отмене оригинал не трогается, недописанная копия удаляется.
 */
class FileOperations(
    private val trash: TrashStore?,
    /** Корень носителя для пути; null — неизвестен (тогда носители считаются одинаковыми). */
    private val volumeRootOf: (File) -> String? = ::defaultVolumeRoot,
) {
    private data class Stamp(val key: Any?, val size: Long, val modified: java.nio.file.attribute.FileTime, val directory: Boolean)

    private fun stamp(file: File): Stamp {
        val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!a.isRegularFile && !a.isDirectory) throw IOException("Неподдерживаемый тип файла")
        return Stamp(a.fileKey(), a.size(), a.lastModifiedTime(), a.isDirectory)
    }

    private data class Copied(val source: File, val before: Stamp, val destination: File, val after: Stamp)
    private fun removeCopied(items: List<Copied>) {
        // Do not enumerate the source again for deletion. A late arrival was
        // never copied. Non-empty directories must survive a partial move.
        if (items.any { stamp(it.source) != it.before || stamp(it.destination) != it.after })
            throw IOException("Файлы изменились во время переноса. Оригиналы сохранены")
        for (item in items) {
            val current = stamp(item.source)
            val intact = if (item.before.directory) current.directory && current.key == item.before.key
                else current == item.before && stamp(item.destination) == item.after
            if (!intact || !item.source.delete()) throw IOException("Копия создана, но оригинал удалить не удалось")
        }
    }

    private class Ctx(
        val totalBytes: Long,
        val totalItems: Int,
        val onProgress: (OpProgress) -> Unit,
        val isCancelled: () -> Boolean,
    ) {
        var copied: MutableList<Copied>? = null
        val published = mutableMapOf<String, Stamp>()
        var doneBytes = 0L
        var doneItems = 0
        var current = ""
        private var lastReport = 0L

        fun advance(bytes: Long) {
            doneBytes += bytes
            val now = System.nanoTime()
            if (now - lastReport > 100_000_000L) {
                lastReport = now
                report()
            }
        }

        fun report() = onProgress(OpProgress(totalBytes, doneBytes, totalItems, doneItems, current))

        fun checkCancel() {
            if (isCancelled()) throw OperationCancelledException()
        }
    }

    /** Имена, которые уже существуют в папке назначения. */
    fun conflicts(sources: List<File>, destDir: File): List<String> =
        independentSources(sources).map { it.name }.filter { File(destDir, it).exists() }.distinct()

    fun copy(
        sources: List<File>,
        destDir: File,
        policy: ConflictPolicy,
        onProgress: (OpProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): OpReport = transfer(sources, destDir, policy, move = false, onProgress, isCancelled)

    fun move(
        sources: List<File>,
        destDir: File,
        policy: ConflictPolicy,
        onProgress: (OpProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): OpReport = transfer(sources, destDir, policy, move = true, onProgress, isCancelled)

    private fun transfer(
        sources: List<File>,
        destDir: File,
        policy: ConflictPolicy,
        move: Boolean,
        onProgress: (OpProgress) -> Unit,
        isCancelled: () -> Boolean,
    ): OpReport {
        if (!destDir.isDirectory) return OpReport(failed = listOf(destDir.path to "Папка назначения не найдена"))
        if (!destDir.canWrite()) return OpReport(failed = listOf(destDir.path to "Нет права записи в папку назначения"))

        // Проверки до начала: источник существует, нельзя копировать папку в саму себя.
        val failed = mutableListOf<Pair<String, String>>()
        val valid = independentSources(sources).filter { src ->
            when {
                !src.exists() -> { failed += src.path to "Источник не найден"; false }
                Files.isSymbolicLink(src.toPath()) -> { failed += src.path to "Символическая ссылка не поддерживается"; false }
                src.isDirectory && isInside(destDir, src) -> { failed += src.path to "Нельзя поместить папку внутрь самой себя"; false }
                move && src.parentFile?.absolutePath == destDir.absolutePath -> { failed += src.path to "Файл уже в этой папке"; false }
                else -> true
            }
        }
        val sameVolume = valid.all { sameVolume(it, destDir) }
        val needsBytes = if (move && sameVolume) 0L else valid.sumOf { TrashStore.treeSize(it) }
        if (needsBytes > 0 && needsBytes > destDir.usableSpace - SPACE_RESERVE) {
            return OpReport(
                failed = failed + valid.map {
                    it.path to "Недостаточно места: нужно ${needsBytes / 1_000_000} МБ, свободно ${destDir.usableSpace / 1_000_000} МБ"
                },
            )
        }

        val ctx = Ctx(needsBytes, valid.size, onProgress, isCancelled)
        val done = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val created = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val moved = mutableListOf<Pair<String, String>>()
        var cancelled = false

        for (src in valid) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            ctx.current = src.name
            ctx.report()
            var target = File(destDir, src.name)
            if (Files.isSymbolicLink(target.toPath())) {
                failed += src.path to "Назначение является символической ссылкой"
                continue
            }
            if (policy == ConflictPolicy.REPLACE && runCatching { target.canonicalFile == src.canonicalFile }.getOrDefault(false)) {
                skipped += src.path
                continue
            }
            if (target.exists()) {
                when (policy) {
                    ConflictPolicy.SKIP -> {
                        skipped += src.path
                        continue
                    }
                    ConflictPolicy.RENAME -> target = uniqueTarget(destDir, src.name)
                    ConflictPolicy.REPLACE -> {
                        if (target.isFile && src.isFile) {
                            // Keep the destination live until copyFile commits.
                        } else if (target.isDirectory && src.isDirectory && !move) {
                            // Слияние папок: внутри заменяются только совпадающие файлы.
                        } else {
                            val moved = trash?.moveToTrash(target)
                            if (moved == null || moved.isFailure) {
                                failed += src.path to "Не удалось убрать существующий «${target.name}» в корзину — замена отменена"
                                continue
                            }
                            removed += target.absolutePath
                        }
                    }
                }
            }
            try {
                if (move && sameVolume && !target.exists() && src.renameTo(target)) {
                    created += target.absolutePath
                    removed += src.absolutePath
                    moved += src.absolutePath to target.absolutePath
                } else {
                    ctx.copied = if (move) mutableListOf() else null
                    copyTree(src, target, ctx, policy, created)
                    if (move) {
                        // A file has already committed. Complete that move even
                        // if cancellation arrives after publication.
                        val copied = checkNotNull(ctx.copied)
                        if (copied.last().before.directory) ctx.checkCancel()
                        removeCopied(copied)
                        removed += src.absolutePath
                        moved += src.absolutePath to target.absolutePath
                    }
                }
                done += src.path
            } catch (e: OperationCancelledException) {
                cancelled = true
                break
            } catch (e: Exception) {
                failed += src.path to (e.message ?: e.javaClass.simpleName)
            }
            ctx.doneItems++
        }
        ctx.report()
        return OpReport(done, skipped, failed, cancelled, created, removed, moved = moved)
    }

    private fun copyTree(src: File, target: File, ctx: Ctx, policy: ConflictPolicy, created: MutableList<String>) {
        ctx.checkCancel()
        if (Files.isSymbolicLink(target.toPath())) throw IOException("Назначение является символической ссылкой")
        if (Files.isSymbolicLink(src.toPath())) throw IOException("Символическая ссылка не поддерживается: ${src.name}")
        val before = stamp(src)
        val after = if (before.directory) {
            val createdHere = !target.exists()
            if (createdHere && !target.mkdir()) throw IOException("Не удалось создать папку «${target.name}»")
            val start = created.size
            try {
                val children = src.listFiles() ?: throw IOException("Не удалось прочитать папку «${src.name}»")
                for (child in children) {
                    val childTarget = File(target, child.name)
                    if (Files.isSymbolicLink(childTarget.toPath()) || Files.isSymbolicLink(child.toPath()))
                        throw IOException("Символическая ссылка не поддерживается")
                    if (childTarget.exists() && !createdHere && !(child.isFile && childTarget.isFile)) {
                        // Слияние в существующую папку (REPLACE): старый файл — в корзину.
                        if (childTarget.isDirectory && child.isDirectory) {
                            copyTree(child, childTarget, ctx, policy, created)
                            continue
                        }
                        val moved = trash?.moveToTrash(childTarget)
                        if (moved == null || moved.isFailure) throw IOException("Не удалось заменить «${childTarget.name}»")
                    }
                    copyTree(child, childTarget, ctx, policy, created)
                }
            } catch (e: Exception) {
                if (createdHere) {
                    // Only clean up our own finished children. A concurrent
                    // writer may have placed additional data in this directory.
                    for (i in start until created.size) {
                        val child = File(created[i])
                        val expected = ctx.published.remove(child.path) ?: continue
                        val now = runCatching { stamp(child) }.getOrNull() ?: continue
                        if (expected == now || (now.directory && expected.directory && now.key == expected.key))
                            child.delete()
                    }
                    target.delete()
                    created.subList(start, created.size).removeAll { !File(it).exists() }
                }
                throw e
            }
            target.setLastModified(src.lastModified())
            if (createdHere) created += target.absolutePath
            stamp(target)
        } else {
            val staged = copyFile(src, target, ctx, before, policy)
            if (stamp(target) != staged) throw IOException("Файл назначения изменился после копирования")
            created += target.absolutePath
            staged
        }
        ctx.published[target.absolutePath] = after
        ctx.copied?.add(Copied(src, before, target, after))
    }

    private fun copyFile(src: File, target: File, ctx: Ctx, source: Stamp, policy: ConflictPolicy): Stamp {
        val dir = target.parentFile ?: throw IOException("Нет папки назначения")
        val prior = if (policy == ConflictPolicy.REPLACE && target.isFile) stamp(target) else null
        // During replacement both the staged copy and the trash snapshot
        // coexist with the original, even for moves within one volume.
        if (source.size > dir.usableSpace - SPACE_RESERVE - (prior?.size ?: 0L))
            throw IOException("Недостаточно места для безопасного копирования")
        val tmp = File.createTempFile(PARTIAL_PREFIX, ".tmp", dir)
        try {
            src.inputStream().use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        ctx.checkCancel()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        ctx.advance(n.toLong())
                    }
                    out.fd.sync()
                }
            }
            fun checkSource() {
                if (tmp.length() != source.size || stamp(src) != source)
                    throw IOException("Исходный файл изменился во время копирования: «${src.name}»")
            }
            checkSource()
            tmp.setLastModified(src.lastModified())
            ctx.checkCancel()
            val staged = stamp(tmp)
            if (prior != null) {
                val bin = trash ?: throw IOException("Корзина недоступна")
                if (stamp(target) != prior) throw IOException("Файл назначения изменился")
                bin.snapshot(target, ctx::checkCancel)
                checkSource()
                if (stamp(target) != prior) throw IOException("Файл назначения изменился")
                if (stamp(tmp) != staged) throw IOException("Временная копия изменилась")
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } else {
                checkSource()
                Files.move(tmp.toPath(), target.toPath())
            }
            return staged
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    fun rename(file: File, rawName: String): RenameResult {
        val name = rawName.trim()
        FileSystemRepository.validateName(name)?.let { return RenameResult.Error(it) }
        if (!file.exists()) return RenameResult.Error("Файл не найден")
        if (name == file.name) return RenameResult.Ok(file)
        val target = File(file.parentFile, name)
        // На файловых системах без учёта регистра «a» и «A» — один файл: разрешаем смену регистра.
        if (target.exists() && !target.absolutePath.equals(file.absolutePath, ignoreCase = true)) {
            return RenameResult.Error("Объект с таким именем уже существует")
        }
        return if (file.renameTo(target)) RenameResult.Ok(target) else RenameResult.Error("Не удалось переименовать")
    }

    /** Массовое перемещение в корзину с реальным прогрессом и отменой между файлами. */
    fun moveToTrash(
        files: List<File>,
        onProgress: (OpProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): OpReport {
        val done = ArrayList<String>(files.size)
        val failed = ArrayList<Pair<String, String>>()
        var cancelled = false
        files.forEachIndexed { index, file ->
            if (isCancelled()) { cancelled = true; return@forEachIndexed }
            if (cancelled) return@forEachIndexed
            val result = trash?.moveToTrash(file)
                ?: Result.failure(IllegalStateException("Корзина недоступна"))
            result.fold(
                onSuccess = { done += file.absolutePath },
                onFailure = { failed += file.path to (it.message ?: "Ошибка") },
            )
            if (index % 10 == 0 || index == files.lastIndex) {
                onProgress(OpProgress(0, 0, files.size, index + 1, file.name))
            }
        }
        return OpReport(done = done, failed = failed, cancelled = cancelled, removed = done)
    }

    /** Необратимое удаление: только после подтверждения, с реальным счётчиком результатов. */
    fun deletePermanently(
        files: List<File>,
        onProgress: (OpProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): OpReport {
        val done = ArrayList<String>(files.size)
        val failed = ArrayList<Pair<String, String>>()
        var cancelled = false
        files.forEachIndexed { index, file ->
            if (isCancelled()) { cancelled = true; return@forEachIndexed }
            if (cancelled) return@forEachIndexed
            if (file.deleteRecursively()) done += file.absolutePath
            else failed += file.path to "Не удалось удалить"
            if (index % 10 == 0 || index == files.lastIndex) {
                onProgress(OpProgress(0, 0, files.size, index + 1, file.name))
            }
        }
        return OpReport(done = done, failed = failed, cancelled = cancelled, removed = done)
    }

    private fun sameVolume(a: File, b: File): Boolean = volumeRootOf(a) == volumeRootOf(b)

    companion object {
        const val PARTIAL_PREFIX = ".pfm-partial-"
        private const val BUFFER = 256 * 1024
        private const val SPACE_RESERVE = 1_000_000L

        private val volumeRegex = Regex("""^(/storage/emulated/\d+|/storage/[^/]+|/sdcard)(/|$)""")

        fun defaultVolumeRoot(file: File): String? = volumeRegex.find(file.absolutePath)?.groupValues?.get(1)

        /** A folder selection already covers its children. */
        fun independentSources(sources: List<File>): List<File> {
            val unique = sources.distinctBy { it.absoluteFile.normalize().path }
            val folders = unique.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
                .mapTo(HashSet()) { it.absoluteFile.normalize().path }
            return unique.filter { source ->
                generateSequence(source.absoluteFile.normalize().parentFile) { it.parentFile }
                    .none { it.path in folders }
            }
        }

        /** true, если [child] — это [parent] или лежит внутри него. */
        fun isInside(child: File, parent: File): Boolean {
            val c = runCatching { child.canonicalPath }.getOrElse { child.absoluteFile.normalize().path }
            val p = runCatching { parent.canonicalPath }.getOrElse { parent.absoluteFile.normalize().path }
            return c == p || c.startsWith("$p/")
        }
    }
}
