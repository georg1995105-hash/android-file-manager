package io.personal.filemanager.data.analyzer

import io.personal.filemanager.core.FileKind
import org.junit.Assert.*
import org.junit.Test

class CleanupInsightPolicyTest {
    private val now = 4_000_000_000L
    private val old = now - CleanupInsightPolicy.OLD_APK_AGE
    private val root = "/storage/emulated/0"
    private val mib = 1024L * 1024
    private fun f(name: String, bytes: Long = mib) = AnalyzedFile("$root/$name", bytes)
    private fun snapshot(
        duplicates: List<DuplicateGroup> = emptyList(),
        apks: List<AnalyzedFile> = emptyList(),
        large: List<AnalyzedFile> = emptyList(),
        incomplete: Boolean = false,
    ) = CachedStorageAnalysis(
        AnalysisResult(0, 0, 0, incomplete, incomplete, emptyList(), large, duplicates,
            categoryFiles = mapOf(FileKind.APK to apks)),
        root, now - 1000L,
    )
    private fun choose(s: CachedStorageAnalysis, timestamps: Map<String, Long> = emptyMap()) =
        CleanupInsightPolicy.choose(s, now) { file ->
            timestamps[file.path]?.let { CleanupFileStat(file.bytes, it) }
        }

    @Test fun exactVerifiedMediaPreferredAndOriginalPreserved() {
        val a = f("Pictures/a.jpg")
        val b = f("Pictures/b.jpg")
        val c = f("Pictures/c.jpg")
        val apk = f("Download/a.apk", 20 * mib)
        val s = snapshot(listOf(DuplicateGroup(listOf(a,b,c), mib)), listOf(apk), incomplete = true)
        val result = choose(s, listOf(a,b,c,apk).associate { it.path to old })!!
        assertEquals(CleanupTarget.DUPLICATES, result.target)
        assertEquals(2, result.count)
        assertEquals(2 * mib, result.bytes)
        assertTrue(result.partialAnalysis)
    }

    @Test fun changedMissingOrNonMediaCannotBecomeDuplicate() {
        val a = f("Pictures/a.jpg")
        val b = f("Pictures/b.jpg")
        val c = f("Pictures/c.jpg")
        val d = f("Documents/a.txt")
        val s = snapshot(listOf(DuplicateGroup(listOf(a,b,c), mib)))
        assertNull(choose(snapshot(listOf(DuplicateGroup(listOf(a,d), mib))), mapOf(a.path to old, d.path to old)))
        assertNull(choose(s, mapOf(b.path to old, c.path to old)))
        assertNull(choose(s, mapOf(a.path to old, b.path to now, d.path to old)))
        assertNull(CleanupInsightPolicy.choose(s, now) { file ->
            if (file == a) CleanupFileStat(file.bytes + 1, old)
            else if (file == b) CleanupFileStat(file.bytes, old) else null
        })
        assertNull(choose(snapshot(large = listOf(a,b)), mapOf(a.path to old,b.path to old)))
    }

    @Test fun apkAgeAndScopeAreObjectiveWithExactBoundary() {
        val oldApk = f("Download/a.apk", 25 * mib)
        val younger = f("Download/b.apk", 20 * mib)
        val noDate = f("Download/c.apk", 12 * mib)
        val s = snapshot(apks = listOf(oldApk, younger, noDate))
        val r = choose(s, mapOf(oldApk.path to old, younger.path to old + 1, noDate.path to 0))!!
        assertEquals(CleanupTarget.OLD_APK, r.target)
        assertEquals(1, r.count)
        assertEquals(oldApk.bytes, r.bytes)
    }

    @Test fun downloadsOnlyAndInclusiveSizeBoundary() {
        val good = f("Download/archive.zip", CleanupInsightPolicy.LARGE_DOWNLOAD_SIZE)
        val good2 = f("Downloads/movie.mp4", 150*mib)
        val camera = f("DCIM/big.mp4", 500*mib)
        val nested = f("Documents/Download/big.mp4", 500*mib)
        val tiny = f("Download/tiny.zip", CleanupInsightPolicy.LARGE_DOWNLOAD_SIZE - 1)
        val paths = listOf(good,good2,camera,nested,tiny)
        val result = choose(snapshot(large = paths), paths.associate { it.path to old })!!
        assertEquals(CleanupTarget.LARGE_DOWNLOADS, result.target)
        assertEquals(2, result.count)
        assertEquals(good.bytes + good2.bytes, result.bytes)
    }

    @Test fun validationBoundedAndNoFindingsReturnNull() {
        val groups = (1..30).map { i ->
            DuplicateGroup((1..24).map { j -> f("Pictures/$i-$j.jpg") }, mib)
        }
        val apks = (1..25).map { f("Download/$it.apk") }
        val large = (1..25).map { f("Download/$it.zip", 100*mib) }
        var reads = 0
        val r = CleanupInsightPolicy.choose(snapshot(groups, apks, large), now) { file ->
            reads++
            // Fail at the last member, forcing the worst-case metadata bound.
            if (file.name.endsWith("-24.jpg")) null
            else if (file.path.contains("/Pictures/")) CleanupFileStat(file.bytes, old)
            else null
        }
        assertNull(r)
        assertEquals(4*24 + 15 + 25, reads)
        assertNull(choose(snapshot()))
        val huge = DuplicateGroup((1..25).map { f("Pictures/huge-$it.jpg") }, mib)
        assertNull(CleanupInsightPolicy.choose(snapshot(listOf(huge)), now) { error("oversized group must not be probed") })
    }
}
