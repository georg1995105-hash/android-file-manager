package io.personal.filemanager.ui.hub

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.MainActivity
import io.personal.filemanager.back
import io.personal.filemanager.shot
import io.personal.filemanager.waitText
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Phone emulator with the normal storage permission. All destructive actions target only
 * unique images this test itself inserted through MediaStore into Pictures/. */
@RunWith(AndroidJUnit4::class)
class StorageRecentHome40Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun assertEqualCompactActions(expectRecentVisible: Boolean) {
        val tags = listOf("nexus-storage-receive","nexus-storage-send","nexus-storage-received","nexus-storage-cloud")
        ui.waitUntil(15000) { tags.all { ui.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() } }
        val sizes = tags.map { ui.onNodeWithTag(it).fetchSemanticsNode().size }
        assertTrue("All four actual action heights must be identical: $sizes", sizes.maxOf { it.height }-sizes.minOf { it.height }<=1)
        assertTrue("All four action widths must be identical: $sizes", sizes.maxOf { it.width }-sizes.minOf { it.width }<=1)
        val cloud = ui.onNodeWithText("Google Диск",useUnmergedTree=true)
        cloud.performScrollTo().assertIsDisplayed()
        val count = ui.onNodeWithText("0 · 0 Б",useUnmergedTree=true)
        ui.waitUntil(12000) { ui.onAllNodesWithText("0 · 0 Б",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        count.performScrollTo().assertIsDisplayed()
        for (text in listOf("Google Диск","0 · 0 Б")) {
            val node=ui.onNodeWithText(text,useUnmergedTree=true)
            node.performScrollTo()
            val m=node.fetchSemanticsNode()
            assertTrue("Subheading must be readable: $text",m.boundsInRoot.height>=m.size.height-1f)
        }
        if (expectRecentVisible) {
            val recent = ui.onNodeWithText("Недавние файлы").fetchSemanticsNode().boundsInRoot
            val bottom = tags.maxOf { ui.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.bottom }
            val scale = ui.activity.resources.displayMetrics.density
            assertTrue("No former tall-card reserved gap",recent.top-bottom <= 25f*scale)
            assertTrue("Recent should start in upper half of phone: $recent",recent.top < ui.activity.resources.displayMetrics.heightPixels*.52f)
        }
    }

    @Test fun compactCardsSamePhysicalHeightAt320LargeText() {
        val conf=ui.activity.resources.configuration
        assertTrue("Actual 320dp-large font phone required",conf.screenWidthDp<=335 && conf.fontScale>=1.4f)
        ui.onNodeWithTag("hub-tab-STORAGE").performClick()
        assertEqualCompactActions(false)
        ui.onNodeWithTag("nexus-storage-receive").performScrollTo()
        ui.shot("storage40_home_large_top")
        ui.onNodeWithTag("nexus-storage-cloud").performScrollTo()
        ui.shot("storage40_home_large_bottom")
    }

    @Test fun liveHomeSelectCancelDeleteAndSharedLayout() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = ctx.contentResolver
        val unique = "pfm40_" + System.nanoTime()
        val uris = mutableListOf<Uri>()
        fun image(index: Int): File {
            val label = "${unique}_${index}.jpg"
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, label)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FilesNativeQA")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            uris += uri
            val bmp = Bitmap.createBitmap(72, 48, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(if (index == 1) Color.MAGENTA else Color.CYAN)
            requireNotNull(resolver.openOutputStream(uri)).use { check(bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
            bmp.recycle()
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)!!.use {
                check(it.moveToFirst()); File(it.getString(0))
            }.also { check(it.isFile && it.length() > 0) }
        }
        try {
            val a = image(1); val b = image(2)
            ui.onNodeWithTag("hub-tab-STORAGE").performClick()
            ui.waitText(a.name, 25000); ui.waitText(b.name, 25000)
            ui.onNodeWithTag("home-recent-layout.list").performScrollTo().performClick()
            assertEqualCompactActions(true)
            ui.shot("storage40_home_compact")
            fun row(f: File) = ui.onNodeWithTag("home-recent-file-${f.absolutePath}")
            row(a).performScrollTo().performTouchInput { longClick() }
            row(b).performScrollTo().performClick()
            ui.waitText("Выбрано: 2")
            ui.onNodeWithText("Удалить").performScrollTo().performClick()
            ui.onNode(isDialog()).assertExists()
            ui.onNode(hasText("Отмена") and hasAnyAncestor(isDialog())).performClick()
            assertTrue(a.isFile && b.isFile)
            ui.waitText("Выбрано: 2")
            ui.onNodeWithText("Отмена").performScrollTo().performClick()
            ui.onNodeWithTag("home-recent-layout.grid").performScrollTo().performClick()
            row(a).performScrollTo().assertIsDisplayed()
            // Verify actual distinctive JPEG pixels, not a loaded-state flag or file-kind icon.
            ui.waitUntil(10000) {
                val bitmap = row(a).captureToImage().asAndroidBitmap()
                var hits = 0
                for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                    val pixel = bitmap.getPixel(x, y)
                    if (Color.red(pixel) > 205 && Color.green(pixel) < 60 && Color.blue(pixel) > 205) hits++
                }
                hits >= 12
            }
            ui.shot("storage40_home_recent_grid")
            ui.onNodeWithText("Все недавние файлы").performScrollTo().performClick()
            ui.onNodeWithTag("all-recent-layout.grid").assertIsSelected()
            ui.onNodeWithTag("all-recent-layout.list").performClick()
            ui.back()
            ui.onNodeWithTag("home-recent-layout.list").assertIsSelected()
            row(a).performScrollTo().performTouchInput { longClick() }
            ui.onNodeWithText("Удалить").performScrollTo().performClick()
            ui.onNodeWithText("Удалить навсегда").performClick()
            ui.waitUntil(20000) { !a.exists() }
            assertTrue("unselected original must survive", b.isFile)
            ui.waitUntil(20000) {
                ui.onAllNodesWithTag("home-recent-file-${a.absolutePath}").fetchSemanticsNodes().isEmpty()
            }
            ui.shot("storage40_home_recent_list")
        } finally {
            // Only own URIs, never an old fixture or user file.
            uris.forEach { resolver.delete(it, null, null) }
        }
    }
}
