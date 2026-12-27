package io.personal.filemanager.ui.hub

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusStorageDashboardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun liveValuesAndDifferentDestinations() {
        var route = ""
        compose.setContent {
            MaterialTheme {
                StorageDashboard(false, 1024L to 256L, "2 · 32 КБ",
                    onFiles = { route = "files" }, onSend = { route = "transfer" }, onStartReceive = { route = "receive-start" },
                    onReceive = { route = "received" }, onCloud = { route = "drive" }, onSearch = { route = "search" }, onRecent = { route = "recent" },
                    recent = { Text("Документ.txt") })
            }
        }
        compose.onNodeWithContentDescription("Заполнено: 75%", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("nexus-storage-memory").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("files", route) }
        compose.onNodeWithTag("nexus-storage-send").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("transfer", route) }
        compose.onNodeWithTag("nexus-storage-receive").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("receive-start", route) }
        compose.onNode(hasText("Полученные файлы") and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("received", route) }
        compose.onNode(hasText("Личное облако") and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("drive", route) }
        if (compose.onAllNodesWithTag("nexus-storage-recent").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText("Документ.txt").assertDoesNotExist()
            compose.onNodeWithTag("nexus-storage-recent").performScrollTo().performClick()
            compose.runOnIdle { assertEquals("recent", route) }
        } else compose.onNodeWithText("Документ.txt").performScrollTo().assertIsDisplayed()
    }

    @Test fun tvUsesCompactRecentDestination() {
        var route = ""
        compose.setContent {
            MaterialTheme {
                StorageDashboard(true, 1024L to 256L, "2 · 32 КБ",
                    onFiles = {}, onSend = {}, onStartReceive = {}, onReceive = {}, onCloud = {}, onSearch = {},
                    onRecent = { route = "recent" }, recent = { Text("Не показывать ленту.txt") })
            }
        }
        compose.onNodeWithText("Не показывать ленту.txt").assertDoesNotExist()
        compose.onNodeWithTag("nexus-storage-recent").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("recent", route) }
    }

    @Test fun phoneCardsHaveEqualHeightWhenOneWraps() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp)) {
                    StorageDashboard(false, 1024L to 256L, "Пока нет полученных файлов",
                        onFiles = {}, onSend = {}, onStartReceive = {}, onReceive = {}, onCloud = {}, onSearch = {}, onRecent = {},
                        recent = { Text("Документ.txt") })
                }
            }
        }
        val received = compose.onNodeWithTag("nexus-storage-received")
        received.performScrollTo()
        val r = received.fetchSemanticsNode().boundsInRoot
        val c = compose.onNodeWithTag("nexus-storage-cloud").fetchSemanticsNode().boundsInRoot
        assertEquals(r.top, c.top, 1f)
        assertEquals(r.bottom, c.bottom, 1f)
    }

    @Test fun unknownStorageIsNotRenderedAsZero() {
        compose.setContent {
            MaterialTheme {
                StorageDashboard(false, null, "Открыть папку приёма",
                    onFiles = {}, onSend = {}, onStartReceive = {}, onReceive = {}, onCloud = {}, onSearch = {}, onRecent = {},
                    recent = { Text("Нет доступа к файлам устройства") })
            }
        }
        compose.onNodeWithText("Объём недоступен", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Заполнено: 0%", useUnmergedTree = true).assertDoesNotExist()
    }
}
