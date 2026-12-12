package io.personal.filemanager.ui.viewer

import android.content.Context
import androidx.compose.ui.text.TextRange
import java.security.MessageDigest

/** Only offsets and hashes are persisted. TXT contents and file names stay out of preferences. */
internal class TextMarks(context: Context, path: String) {
    private val prefs = context.getSharedPreferences("tv_text_marks", Context.MODE_PRIVATE)
    private val key = MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }

    fun read(hash: String, length: Int): List<TextRange> {
        val fields = prefs.getString(key, null)?.split(';') ?: return emptyList()
        if (fields.first() != hash) return emptyList()
        return fields.drop(1).mapNotNull { item ->
            val start = item.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
            val end = item.substringAfter(':').toIntOrNull() ?: return@mapNotNull null
            if (start >= 0 && start < end && end <= length) TextRange(start, end) else null
        }
    }

    fun write(hash: String, ranges: List<TextRange>) {
        val edit = prefs.edit()
        if (ranges.isEmpty()) edit.remove(key)
        else edit.putString(key, hash + ranges.joinToString("") { ";${it.min}:${it.max}" })
        edit.apply()
    }
}

/** Preserve unmodified spans across an insertion or deletion. Never copy a changed value by an old mark. */
internal fun shiftMarks(before: String, after: String, marks: List<TextRange>): List<TextRange> {
    if (marks.isEmpty() || before == after) return marks
    val limit = minOf(before.length, after.length)
    var left = 0
    var right = 0
    while (left < limit && before[left] == after[left]) left++
    while (right < limit - left && before[before.lastIndex - right] == after[after.lastIndex - right]) right++
    val delta = after.length - before.length
    return marks.mapNotNull {
        when {
            it.max <= left -> it
            it.min >= before.length - right -> TextRange(it.min + delta, it.max + delta)
            else -> null
        }
    }
}
