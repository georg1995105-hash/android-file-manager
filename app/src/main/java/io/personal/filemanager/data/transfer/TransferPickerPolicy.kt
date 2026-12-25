package io.personal.filemanager.data.transfer

import io.personal.filemanager.data.FileSystemRepository
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Only actual, shared, readable paths from the in-app chooser may become originals. */
internal object TransferPickerPolicy {
    const val MAX_FILES = 100

    fun root(file: File): File? = runCatching {
        file.canonicalFile.takeIf { it.isDirectory && it.canRead() }
    }.getOrNull()

    fun allowed(file: File, roots: List<File>): Boolean {
        if (!file.isAbsolute) return false
        val path = file.toPath()
        val root = roots.firstOrNull { path.startsWith(it.toPath()) } ?: return false
        if (path == root.toPath()) return true
        val parts = root.toPath().relativize(path).map { it.toString() }
        if (parts.any { FileSystemRepository.validateName(it) != null || it.startsWith(".") || '\\' in it }) return false
        if (parts.size >= 2 && parts[0].equals("Android", true) &&
            (parts[1].equals("data", true) || parts[1].equals("obb", true))) return false
        return true
    }

    fun readableDirectory(file: File, roots: List<File>): Boolean = runCatching {
        allowed(file, roots) && file.canonicalFile == file &&
            Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.canRead()
    }.getOrDefault(false)

    fun readableFile(file: File, roots: List<File>): Boolean = runCatching {
        allowed(file, roots) && file.canonicalFile == file &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.canRead()
    }.getOrDefault(false)

    fun confirm(files: List<File>, roots: List<File>): List<File> {
        require(files.size in 1..MAX_FILES && files.distinct().size == files.size &&
            files.all { readableFile(it, roots) }) { "Один из выбранных файлов больше недоступен" }
        return files.toList()
    }
}
