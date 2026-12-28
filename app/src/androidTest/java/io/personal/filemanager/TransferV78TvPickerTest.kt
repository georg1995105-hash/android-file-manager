package io.personal.filemanager

import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.TransferPickerPolicy
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real input on Android TV9, no semantics action, touch or focus injection.
 * A/B uses the same installed debug identity and disposable local documents. */
@RunWith(AndroidJUnit4::class)
class TransferV78TvPickerTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    val inst get() = InstrumentationRegistry.getInstrumentation()
    private val proof by lazy { File(inst.targetContext.getExternalFilesDir(null), "v78-picker-proof").apply { mkdirs() } }
    private fun report(s: String) {
        android.util.Log.i("TransferV78Picker", s)
        File(proof, "results.txt").appendText(s + "\n")
    }
    private fun shot(name: String) {
        val b = inst.uiAutomation.takeScreenshot()
        assertNotNull(b)
        File(proof, "$name.png").outputStream().use { assertTrue(b!!.compress(Bitmap.CompressFormat.PNG, 95, it)) }
        b!!.recycle()
    }
    private fun press(code: Int) {
        inst.sendKeyDownUpSync(code)
        SystemClock.sleep(140)
        rule.waitForIdle()
    }
    private val center = KeyEvent.KEYCODE_DPAD_CENTER
    private val up = KeyEvent.KEYCODE_DPAD_UP
    private val down = KeyEvent.KEYCODE_DPAD_DOWN
    private val left = KeyEvent.KEYCODE_DPAD_LEFT
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT
    private fun tag(s: String) = hasTestTag(s)
    private fun observed(m: SemanticsMatcher) = runCatching { rule.onAllNodes(m).fetchSemanticsNodes() }.getOrDefault(emptyList())
    private fun await(m: SemanticsMatcher, timeout: Long = 8000) = rule.waitUntil(timeout) { observed(m).isNotEmpty() }
    private fun currentTag(): String? = observed(isFocused()).mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }.lastOrNull()
    private fun focusedLabel(): String = observed(isFocused()).joinToString("|") {
        it.config.getOrNull(SemanticsProperties.TestTag) ?: it.config.getOrNull(SemanticsProperties.Text)?.joinToString { x -> x.text } ?: "untagged"
    }
    private fun focusByDpad(m: SemanticsMatcher) {
        await(m)
        repeat(30) {
            if (observed(m and isFocused()).isNotEmpty()) return
            val target = observed(m).first().boundsInRoot.center
            val focus = observed(isFocused()).lastOrNull()?.boundsInRoot?.center
            val key = if (focus == null) down else {
                val dx = target.x - focus.x
                val dy = target.y - focus.y
                if (kotlin.math.abs(dy) > 40f) { if (dy > 0) down else up }
                else if (dx > 0) right else left
            }
            report("route target=$target focus=$focus key=$key current=${focusedLabel()}")
            press(key)
        }
        fail("No actual D-pad route to control; focused ${focusedLabel()}")
    }
    private fun checkFocused(m: SemanticsMatcher) {
        await(m and isFocused(), 5000)
    }
    private fun actualRows(dir: File, roots: List<File>): List<File> =
        requireNotNull(dir.listFiles()).filter { TransferPickerPolicy.readableDirectory(it, roots) ||
            TransferPickerPolicy.readableFile(it, roots) }
            .sortedWith(compareBy<File> { it.isFile }.thenBy { it.name.lowercase() })
    private fun pathTag(f: File) = "transfer-picker-row-${f.absolutePath}"
    private fun focusFile(f: File, rows: List<File>, columns: Int) {
        val wanted = rows.indexOf(f)
        assertTrue("Fixture row absent $f", wanted >= 0)
        repeat(rows.size + 10) {
            val current = rows.indexOfFirst { pathTag(it) == currentTag() }
            if (current == wanted) return
            if (current < 0) { press(down); return@repeat }
            val key = if (current / columns != wanted / columns) { if (wanted > current) down else up }
                else { if (wanted > current) right else left }
            press(key)
        }
        fail("File unreachable via remote: $f; focused=${focusedLabel()}")
    }
    @Test fun physicalRemoteRoute() {
        assertEquals(28, Build.VERSION.SDK_INT)
        assertTrue(inst.targetContext.packageManager.hasSystemFeature("android.hardware.type.television"))
        inst.setInTouchMode(false)
        val mode = InstrumentationRegistry.getArguments().getString("phase") ?: error("Missing phase")
        val root = Environment.getExternalStorageDirectory().canonicalFile
        val fixture = File(root, "Download/PFM-V78-DPAD-QA")
        fixture.mkdirs()
        val folders = (0..7).map { File(fixture, "Folder-$it").apply { mkdirs() } }
        val picture = File(fixture, "QA78-Photo.jpg")
        val note = File(fixture, "QA78-Report.txt")
        if (!picture.exists()) {
            val img = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            img.eraseColor(0xff29795a.toInt())
            picture.outputStream().use { img.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            img.recycle()
        }
        if (!note.exists()) note.writeText("Only disposable TV D-pad proof.")
        fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
        val expected = listOf(picture, note).associate { it.name to digest(it) }

        await(tag("hub-tab-TRANSFER"), 20000)
        focusByDpad(tag("hub-tab-TRANSFER")); press(center)
        await(tag("transfer.mode.send"), 20000)
        focusByDpad(tag("transfer.mode.send")); press(center)
        await(tag("transfer-local-picker"))
        val width = observed(tag("transfer-local-picker")).first().boundsInRoot.width
        val screenWidth = rule.activity.resources.displayMetrics.widthPixels
        report("phase=$mode screen_width=$screenWidth picker_width=$width uid=${android.os.Process.myUid()}")
        shot("$mode-root")
        if (mode == "base") {
            assertTrue("Old TV picker unexpectedly fills the screen", width < 0.85 * screenWidth)
            focusByDpad(hasText("Встроенная память") and hasClickAction()); press(center)
            await(hasText("На уровень выше"))
            shot("old-narrow-folder-list")
            report("old_narrow_modal_reproduced=true")
            press(KeyEvent.KEYCODE_BACK); press(KeyEvent.KEYCODE_BACK)
            assertEquals(expected, listOf(picture,note).associate { it.name to digest(it) })
            return
        }
        assertEquals("candidate", mode)
        assertTrue("Wide picker leaves unused horizontal space", width > .89 * screenWidth)
        await(tag("transfer-wide-file-grid"))
        checkFocused(tag(pathTag(root))); press(center)
        val cols = if (rule.activity.resources.configuration.screenWidthDp >= 850) 3 else 2
        val download = fixture.parentFile!!
        val rootRows = actualRows(root,listOf(root))
        await(tag("transfer-wide-file-grid"))
        focusFile(download, rootRows, cols); press(center)
        val downloadRows = actualRows(download,listOf(root))
        await(tag("transfer-wide-file-grid"))
        focusFile(fixture, downloadRows, cols); press(center)
        val rows = actualRows(fixture,listOf(root))
        await(tag("transfer-wide-file-grid"))
        focusFile(folders.first(), rows, cols); press(center)
        await(hasText("Здесь нет доступных файлов или папок."))
        press(KeyEvent.KEYCODE_BACK); checkFocused(tag(pathTag(folders.first())))
        report("folder_back_exact_focus=true")
        focusFile(picture, rows, cols); press(center)
        rule.onNodeWithTag(pathTag(picture)).assertIsSelected()
        await(hasText("Выбрано: 1"))
        press(center)
        rule.onNodeWithTag(pathTag(picture)).assertIsNotSelected()
        press(center)
        rule.onNodeWithTag(pathTag(picture)).assertIsSelected()
        focusFile(note, rows, cols); press(center)
        await(hasText("Выбрано: 2"))
        rule.onNodeWithTag(pathTag(note)).assertIsSelected()
        shot("two-files-selected")
        assertTrue(rows.indexOf(note) == rows.lastIndex)
        press(right); checkFocused(tag("transfer-picker-confirm"))
        press(up); checkFocused(tag(pathTag(note)))
        press(right); checkFocused(tag("transfer-picker-confirm"))
        shot("send-action-focused"); press(center)
        val manager = (rule.activity.application as FileManagerApp).container.transfer
        rule.waitUntil(20_000) { manager.selectedFiles().size == 2 }
        await(hasText("Выберите получателя · 2"), 15_000)
        val selected = manager.selectedFiles().associate { it.name to it.hash }
        assertEquals(expected, selected)
        assertEquals(expected, listOf(picture,note).associate { it.name to digest(it) })
        report("actual_files_selected_two=true original_hashes_retained=true recipient_selection_reached=true")
        shot("recipient-stage")
        report("candidate_complete=true")
    }
}
