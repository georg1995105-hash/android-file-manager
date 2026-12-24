package io.personal.filemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusChromeModeTest {
    @Test fun smallWindowsKeepBottomNavigation() {
        assertEquals(NexusChrome.Phone, nexusChromeMode(false, 359))
        assertEquals(NexusChrome.Phone, nexusChromeMode(false, 599))
    }
    @Test fun tabletsReflowOnResizeWithoutDeviceBrandChecks() {
        assertEquals(NexusChrome.Rail, nexusChromeMode(false, 600))
        assertEquals(NexusChrome.Rail, nexusChromeMode(false, 1280))
    }
    @Test fun televisionHasTopNavigationEvenWithNarrowConfiguration() {
        assertEquals(NexusChrome.Television, nexusChromeMode(true, 540))
        assertEquals(NexusChrome.Television, nexusChromeMode(true, 1920))
    }
}
