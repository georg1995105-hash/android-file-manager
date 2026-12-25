package io.personal.filemanager

import android.content.Intent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun transferButtonsRespondToRemoteCenter() {
        // A remote or keyboard leaves touch mode; only then Compose buttons take D-pad focus (phones start in touch mode).
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(rule.activity.packageName)
        assertNotNull(rule.activity.packageManager.resolveActivity(launch, 0))
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("hub-tab-TRANSFER").performSemanticsAction(SemanticsActions.RequestFocus)
        rule.onNodeWithTag("hub-tab-TRANSFER").performKeyInput { pressKey(Key.DirectionCenter) }
        // Explicit receive starts the listener. Modal QR dismissal does not stop it.
        rule.waitText("Принять", 15000)
        rule.remoteCenter("Принять")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("QR подключения").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("QR подключения").assertIsDisplayed()
        rule.remoteCenter("Готово")
        rule.waitText("Готов к приёму", 15000)
        rule.remoteCenter("Показать QR-код")
        rule.onNodeWithContentDescription("QR подключения").assertIsDisplayed()
        rule.remoteCenter("Остановить приём")
        rule.waitText("Принять", 15000)
    }

    private fun MainRule.remoteCenter(text: String) {
        onNodeWithText(text).performScrollTo()
        onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus)
        onNodeWithText(text).performKeyInput { pressKey(Key.DirectionCenter) }
    }
}
