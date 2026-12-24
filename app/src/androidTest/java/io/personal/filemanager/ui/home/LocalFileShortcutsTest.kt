package io.personal.filemanager.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.filemanager.core.SectionId
import io.personal.filemanager.data.settings.UiConfig
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalFileShortcutsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun followsSavedOrderAcrossRestylingRemovalAndCreate() {
        var config by mutableStateOf(listOf(SectionId.NOTES, SectionId.RECENT).map { UiConfig.defaultTab(it) })
        var opened: SectionId? = null
        var openedCreate = false
        var configured = false
        compose.setContent {
            MaterialTheme {
                LocalFileShortcuts(config, onOpen = { opened = it }, onConfigure = { configured = true },
                    onCreateRecent = { openedCreate = true })
            }
        }
        val notes = compose.onNodeWithTag("local-shortcut-NOTES")
        val recent = compose.onNodeWithTag("local-shortcut-RECENT")
        assertTrue(notes.fetchSemanticsNode().boundsInRoot.left < recent.fetchSemanticsNode().boundsInRoot.left)
        notes.performClick()
        compose.runOnIdle { assertEquals(SectionId.NOTES, opened) }
        recent.performTouchInput { longClick() }
        compose.onNodeWithText("Создать файл или папку").performClick()
        compose.runOnIdle { assertTrue(openedCreate); assertEquals(SectionId.NOTES, opened) }
        compose.onNodeWithContentDescription("Настроить быстрый доступ").performClick()
        compose.runOnIdle { assertTrue(configured); config = listOf(SectionId.RECENT, SectionId.FILES).map { UiConfig.defaultTab(it) } }
        notes.assertDoesNotExist()
        val files = compose.onNodeWithTag("local-shortcut-FILES")
        assertTrue(recent.fetchSemanticsNode().boundsInRoot.left < files.fetchSemanticsNode().boundsInRoot.left)
        files.performClick()
        compose.runOnIdle { assertEquals(SectionId.FILES, opened) }
    }
}
