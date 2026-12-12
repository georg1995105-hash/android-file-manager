package io.personal.filemanager.ui.viewer

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.*
import androidx.test.core.app.ApplicationProvider
import io.personal.filemanager.ui.*
import io.personal.filemanager.ui.ops.LocalFileOps
import io.personal.filemanager.ui.ops.NoopFileOps
import io.personal.filemanager.ui.theme.FileManagerTheme
import java.io.File
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvReaderRemoteTest {
    @get:Rule val compose = createComposeRule()

    @Test fun remoteScrollCopiesOneLineAndCanReachActions() {
        val text = (1..180).joinToString("\r\n") { "Запись $it" }
        val offsets = lineStarts(text)
        var copied = ""
        val actions = FocusRequester()
        compose.setContent {
            Column {
                Box(Modifier.height(200.dp)) {
                    TvTextReader(text, offsets, false, SyntaxHighlight("txt"), 0, {},
                        { copied = text.substring(it.min, it.max) }, {}, actions)
                }
                TextButton(onClick = {}, modifier = Modifier.focusRequester(actions)) { Text("Выделить") }
            }
        }
        repeat(8) { i ->
            compose.onNodeWithText("Запись ${i+1}").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
        }
        compose.onNodeWithText("Запись 9").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("Запись 9", copied) }
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Выделить").assertIsFocused()
    }
    private object NoopNavigator : AppNavigator {
        override fun openSection(id: io.personal.filemanager.core.SectionId) = Unit
        override fun openFile(entry: io.personal.filemanager.data.FileEntry, siblings: List<io.personal.filemanager.data.FileEntry>) = Unit
        override fun openSearch() = Unit
        override fun openTileSettings() = Unit
        override fun openTabSettings() = Unit
        override fun open(route: String) = Unit
        override fun back() = Unit
    }


    @Test fun remoteCutsOnlySelectedFragmentIntoDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("tv-reader-", ".txt", context.cacheDir)
        try {
            val source = "alpha\r\nbravo"
            file.writeText(source)
            compose.setContent {
                CompositionLocalProvider(LocalNavigator provides NoopNavigator, LocalFileOps provides NoopFileOps) {
                    FileManagerTheme { TextViewerScreen(file.path) }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("alpha").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("alpha").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Выделить").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("Копировать").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Вырезать").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("a\r\nbravo").assertExists()
            val clip = context.getSystemService(ClipboardManager::class.java)!!.primaryClip!!
            assertEquals("alph", clip.getItemAt(0).text.toString())
            assertEquals(source, file.readText())
        } finally { file.delete() }
    }

    @Test fun markCopiesOnlyItsFragmentAndDoesNotModifyTxt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("tv-mono-", ".txt", context.cacheDir)
        try {
            val source = "alpha\nbravo"
            file.writeText(source)
            compose.setContent {
                CompositionLocalProvider(LocalNavigator provides NoopNavigator, LocalFileOps provides NoopFileOps) {
                    FileManagerTheme { TextViewerScreen(file.path) }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("alpha").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Выделить").performClick()
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
            compose.onNodeWithText("Моно").performClick()
            compose.onNodeWithText("Моно · 1").assertExists()
            compose.onNodeWithText("alpha").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.runOnIdle {
                val clip = context.getSystemService(ClipboardManager::class.java)!!.primaryClip!!
                assertEquals("alph", clip.getItemAt(0).text.toString())
                assertEquals(source, file.readText())
                val hash = io.personal.filemanager.data.TextFileEditor.snapshot(file, "UTF-8")!!.sha256
                val restored = TextMarks(context, file.path)
                assertEquals(listOf(androidx.compose.ui.text.TextRange(0, 4)), restored.read(hash, source.length))
                assertEquals(emptyList<androidx.compose.ui.text.TextRange>(), restored.read("changed", source.length))
            }
        } finally { file.delete() }
    }

    @Test fun remoteScrollsInsideLongUnbrokenLine() {
        val text = "sample".repeat(240)
        compose.setContent {
            Box(Modifier.width(300.dp).height(160.dp)) {
                TvTextReader(text, lineStarts(text), true, SyntaxHighlight("txt"), 0, {}, {}, {}, FocusRequester())
            }
        }
        val row = compose.onNodeWithText(text)
        val before = row.assertIsFocused().fetchSemanticsNode().positionInRoot.y
        row.performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        val after = row.assertIsFocused().fetchSemanticsNode().positionInRoot.y
        org.junit.Assert.assertTrue("Wrapped text must scroll", after < before)
        row.performKeyInput { pressKey(Key.DirectionUp) }
        compose.waitForIdle()
        assertEquals(before, row.fetchSemanticsNode().positionInRoot.y, 1f)
    }
}
