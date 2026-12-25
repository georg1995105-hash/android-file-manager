package io.personal.filemanager

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferV71UiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun sourceChoicesAndCompactQrKeepCurrentOrientation() {
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("hub-tab-TRANSFER").performClick()
        rule.waitUntil(20_000) { runCatching { rule.onNodeWithText("Отправить").assertIsEnabled() }.isSuccess }
        rule.onNodeWithText("Отправить").performClick()
        rule.onNodeWithTag("transfer-source-gallery").assertIsDisplayed()
        rule.onNodeWithTag("transfer-source-files").assertIsDisplayed()
        rule.onNodeWithText("Отмена").performClick()
        val previous = rule.activity.resources.configuration.orientation
        assertTrue(rule.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY))
        rule.onNodeWithTag("transfer.add.device").performScrollTo().performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithTag("transfer.qr.scanner").fetchSemanticsNodes().isNotEmpty() }
        val panel = rule.onNodeWithTag("transfer.qr.scanner").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val dimensions = rule.activity.resources.displayMetrics
        assertTrue(panel.height > 0 && panel.height < dimensions.heightPixels * .85f)
        assertTrue(panel.width > 0 && panel.width < dimensions.widthPixels)
        assertEquals(previous, rule.activity.resources.configuration.orientation)
        rule.onNodeWithTag("transfer.qr.close").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("transfer.qr.scanner").fetchSemanticsNodes().isEmpty() }
    }
}
