package io.personal.filemanager.data

import java.io.File

/**
 * MediaStore on older Android can omit ordinary received documents even after
 * a successful system scan. Supplement only known, real shared-storage receipt
 * paths; never crawl storage, manufacture MediaStore rows or trust stale sizes.
 */
internal fun mergeReceivedSearch(
    indexed: List<FileEntry>,
    receivedPaths: List<String>,
    allowedRoots: List<File>,
    text: String,
    limit: Int,
    checkActive: () -> Unit = {},
    mimeTypeFor: (File) -> String? = { null },
): List<FileEntry> {
    val query = text.trim()
    if (query.isEmpty() || receivedPaths.isEmpty() || allowedRoots.isEmpty()) return indexed
    checkActive()
    val roots = allowedRoots.mapNotNull { root ->
        runCatching { root.canonicalFile.takeIf { it.isDirectory }?.toPath() }.getOrNull()
    }.distinct()
    if (roots.isEmpty()) return indexed
    val candidates = ArrayList<FileEntry>()
    for (path in receivedPaths) {
        checkActive()
        val file = File(path)
        if (!file.isAbsolute || !file.name.contains(query, ignoreCase = true)) continue
        val candidate = runCatching {
            val canonical = file.canonicalFile
            // A prior receipt is not a grant to follow a replaced link.
            if (file.absoluteFile != canonical || !canonical.isFile || !canonical.canRead()) return@runCatching null
            val actual = canonical.toPath()
            val root = roots.firstOrNull { actual.startsWith(it) && actual != it } ?: return@runCatching null
            val segments = root.relativize(actual).map { it.toString() }
            // Never surface hidden transfer staging, vault paths or system-private
            // Android subtrees through the history fallback.
            if (segments.any { it.startsWith(".") }) return@runCatching null
            if (segments.size >= 2 && segments[0].equals("Android", true) &&
                (segments[1].equals("data", true) || segments[1].equals("obb", true))) return@runCatching null
            FileEntry.from(canonical).copy(mimeType = runCatching { mimeTypeFor(canonical) }.getOrNull())
                .takeUnless { it.isDirectory }
        }.getOrNull()
        if (candidate != null) candidates += candidate
    }
    if (candidates.isEmpty()) return indexed
    // Preserve native MediaStore metadata and existing ordering wherever we can.
    val seen = HashSet<String>()
    for (entry in indexed) {
        checkActive()
        seen += runCatching { File(entry.path).canonicalPath }.getOrDefault(entry.path)
    }
    val extra = ArrayList<FileEntry>()
    for (entry in candidates) {
        checkActive()
        // Candidate paths are already canonical and actual stat data.
        if (seen.add(entry.path)) extra += entry
    }
    if (extra.isEmpty()) return indexed
    checkActive()
    return (indexed + extra).sortedByDescending { it.lastModified }.take(limit)
}
