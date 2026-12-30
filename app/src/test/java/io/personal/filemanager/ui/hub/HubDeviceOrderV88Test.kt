package io.personal.filemanager.ui.hub

import io.personal.filemanager.ui.Routes
import org.junit.Assert.*
import org.junit.Test

class HubDeviceOrderV88Test {
    @Test fun onlyTvSwapsTransferAndStorageAndPreservesLinksPreference() {
        val tv = listOf(HubTab.TRANSFER, HubTab.STORAGE, HubTab.SETTINGS)
        assertEquals(tv, hubTabsForDevice(true, false))
        assertEquals(listOf(HubTab.TRANSFER, HubTab.STORAGE, HubTab.LINKS, HubTab.SETTINGS), hubTabsForDevice(true, true))
        for (links in listOf(false, true)) assertEquals(listOf(HubTab.STORAGE, HubTab.TRANSFER, HubTab.LINKS, HubTab.SETTINGS),
            hubTabsForDevice(false, links))
    }

    @Test fun transferOptionsIsNotTheSendPickerOrASecondHistoryRoute() {
        assertTrue(Routes.transferOptions().endsWith("?transferMode=options"))
        assertNotEquals(Routes.transfer(true), Routes.transferOptions())
        assertNotEquals(Routes.transfer(false), Routes.transferOptions())
        assertNotEquals(Routes.TRANSFER_HISTORY, Routes.transferOptions())
    }
}
