package io.personal.filemanager.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusThemeDefaultTest {
    @Test
    fun absentAndUnknownUseTheNewSafeDefault() {
        assertEquals(NexusTheme.DEEP_OCEAN, NexusTheme.DEFAULT)
        assertEquals(NexusTheme.DEEP_OCEAN, NexusTheme.fromKey(null))
        assertEquals(NexusTheme.DEEP_OCEAN, NexusTheme.fromKey(""))
        assertEquals(NexusTheme.DEEP_OCEAN, NexusTheme.fromKey("INVALID"))
    }

    @Test
    fun everyExplicitPersistedChoiceSurvivesUnchanged() {
        assertEquals(NexusTheme.NEXUS_FLUID, NexusTheme.fromKey("NEXUS_FLUID"))
        assertEquals(NexusTheme.OBSIDIAN, NexusTheme.fromKey("OBSIDIAN"))
        assertEquals(NexusTheme.DEEP_OCEAN, NexusTheme.fromKey("DEEP_OCEAN"))
        NexusTheme.entries.forEach { assertEquals(it, NexusTheme.fromKey(it.name)) }
    }
}
