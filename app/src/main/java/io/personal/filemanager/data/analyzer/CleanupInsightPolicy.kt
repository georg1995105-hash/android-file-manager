package io.personal.filemanager.data.analyzer

import io.personal.filemanager.core.FileKind
import io.personal.filemanager.core.FileTypes
import java.io.File
import java.nio.file.Files

/** The same completed, process-local analysis already used by AnalyzerScreen. */
internal data class CachedStorageAnalysis(
    val result: AnalysisResult,
    val rootPath: String,
    val startedAtMillis: Long,
)

internal enum class CleanupTarget(val routeKey: String, val tab: Int) {
    DUPLICATES("duplicates", 2),
    OLD_APK("old-apk", 0),
    LARGE_DOWNLOADS("large-downloads", 1),
}

internal data class CleanupInsight(
    val target: CleanupTarget,
    val count: Int,
    val bytes: Long,
    val partialAnalysis: Boolean,
)

internal data class CleanupFileStat(val bytes: Long, val modifiedAtMillis: Long)

internal object CleanupInsightPolicy {
    const val DUPLICATE_MIN_SIZE = 64 * 1024L
    const val OLD_APK_AGE = 30L * 24 * 60 * 60 * 1000
    const val LARGE_DOWNLOAD_SIZE = 100L * 1024 * 1024
    private const val DUPLICATE_GROUP_LIMIT = 4
    private const val MEMBERS_PER_GROUP_LIMIT = 24

    /** No directory traversal, index refresh, hashing or writes; at most 136 metadata reads.
     * Counts refer only to verified members of the last bounded Analyzer result, not all storage.
     */
    fun choose(
        snapshot: CachedStorageAnalysis,
        nowMillis: Long = System.currentTimeMillis(),
        stat: (AnalyzedFile) -> CleanupFileStat? = ::readStat,
    ): CleanupInsight? {
        if (snapshot.startedAtMillis !in 1L..nowMillis) return null
        val analysis = snapshot.result
        val root = snapshot.rootPath.trimEnd('/')
        if (root.isEmpty()) return null
        fun metadata(file: AnalyzedFile): CleanupFileStat? {
            if (!file.path.startsWith("$root/") || file.bytes <= 0L) return null
            return stat(file)?.takeIf {
                it.bytes == file.bytes && it.modifiedAtMillis in 1L..snapshot.startedAtMillis
            }
        }
        // Groups come from StorageAnalyzer's full SHA-256 + identical length, never name/size alone.
        val duplicates = analysis.duplicates.asSequence()
            .filter { group ->
                group.bytesPerFile >= DUPLICATE_MIN_SIZE &&
                    group.files.size in 2..MEMBERS_PER_GROUP_LIMIT &&
                    group.files.distinctBy { it.path }.size == group.files.size &&
                    group.files.all {
                        it.bytes == group.bytesPerFile &&
                            FileTypes.kindOf(it.name).let { kind -> kind == FileKind.IMAGE || kind == FileKind.VIDEO }
                    }
            }
            .sortedByDescending { it.reclaimableBytes }
            .take(DUPLICATE_GROUP_LIMIT)
            .mapNotNull { group ->
                // Analyzer keeps the first member when choosing extra copies.
                // Never recommend a stale, partially validated or mixed group;
                // losing the cached first member could otherwise mislead the user.
                if (!group.files.all { metadata(it) != null }) null else CleanupInsight(
                    CleanupTarget.DUPLICATES,
                    group.files.size - 1,
                    group.reclaimableBytes,
                    analysis.incomplete || analysis.duplicatesIncomplete,
                )
            }
            .maxByOrNull { it.bytes }
        if (duplicates != null) return duplicates

        // Analyzer's existing APK section displays at most its 15 largest APK paths.
        val oldApks = analysis.categoryFiles[FileKind.APK].orEmpty()
            .take(15).distinctBy { it.path }
            .filter { file ->
                FileTypes.kindOf(file.name) == FileKind.APK &&
                    metadata(file)?.let { nowMillis - it.modifiedAtMillis >= OLD_APK_AGE } == true
            }
        if (oldApks.isNotEmpty()) return CleanupInsight(
            CleanupTarget.OLD_APK, oldApks.size, oldApks.sumOf { it.bytes }, analysis.incomplete,
        )

        // These are already in the existing Large files tab, never recursive new directory scans.
        val downloads = analysis.largeFiles.take(25).distinctBy { it.path }
            .filter { file ->
                if (!file.path.startsWith("$root/") || file.bytes < LARGE_DOWNLOAD_SIZE) false
                else {
                    val relative = file.path.removePrefix("$root/")
                    val directory = relative.substringBefore('/')
                    '/' in relative &&
                        (directory.equals("Download", true) || directory.equals("Downloads", true)) &&
                        metadata(file) != null
                }
            }
        if (downloads.isNotEmpty()) return CleanupInsight(
            CleanupTarget.LARGE_DOWNLOADS, downloads.size, downloads.sumOf { it.bytes }, analysis.incomplete,
        )
        return null
    }

    private fun readStat(entry: AnalyzedFile): CleanupFileStat? = try {
        val file = File(entry.path)
        if (!file.isFile || Files.isSymbolicLink(file.toPath())) null
        else CleanupFileStat(file.length(), file.lastModified())
    } catch (_: Exception) {
        null
    }
}
