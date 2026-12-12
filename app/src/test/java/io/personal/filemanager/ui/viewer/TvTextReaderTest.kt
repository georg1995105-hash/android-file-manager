package io.personal.filemanager.ui.viewer

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class TvTextReaderTest {
    @Test fun linesKeepOriginalOffsetsAndWhitespace() {
        val text = " a  \r\n\r\nб\rc\n"
        val starts = lineStarts(text)
        assertEquals(listOf(" a  ", "", "б", "c", ""), starts.indices.map {
            val range = lineSelection(text, starts, it)
            text.substring(range.min, range.max)
        })
        assertEquals(TextRange.Zero, lineSelection("", lineStarts(""), 0))
    }

    @Test fun selectionDoesNotSplitEmojiOrWindowsLineBreaks() {
        val text = "A\r\n📎B"
        assertEquals(TextRange(0, 3), moveTextEdge(text, TextRange(0, 1), 1, true))
        assertEquals(TextRange(1), moveTextEdge(text, TextRange(3), -1, false))
        val backwards = moveTextEdge(text, TextRange(5), -1, true)
        assertEquals(TextRange(5, 3), backwards)
        val cut = insertAtSelection(TextFieldValue(text, backwards), "")
        assertEquals("A\r\nB", cut.text)
        assertEquals(TextRange(3), cut.selection)
    }

    @Test fun marksFollowUnchangedTextAndNeverCopyReplacedText() {
        val marks = listOf(TextRange(0, 2), TextRange(4, 6))
        assertEquals(listOf(TextRange(5, 7)), shiftMarks("abcdEF", "xxxcdEF", marks))
        assertEquals(listOf(TextRange(0, 2)), shiftMarks("abcdEF", "abcd", marks))
    }
}
