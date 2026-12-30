package io.personal.filemanager.ui.transfer

import org.junit.Assert.*
import org.junit.Test

class TransferDeviceRowsTest {
    @Test fun oneIdentityOneRowEvenAcrossAliasesAndInterfaces() {
        val known = linkedMapOf("TV" to "t", "Телефон" to "p", "TV (дубль)" to "t")
        val verified = mapOf("https://wifi" to "t", "https://ethernet" to "t", "https://gone" to "p")
        val rows = transferDeviceRows(known, verified, listOf("https://wifi","https://ethernet"), "p", "Телефон")
        assertEquals(listOf("t","p"), rows.map { it.pin })
        assertEquals("https://ethernet", rows[0].endpoint)
        assertFalse(rows[0].selected)
        assertNull(rows[1].endpoint)
        assertTrue(rows[1].selected)
    }

    @Test fun discoveryOrderDoesNotMoveRowsOrPromoteAnUnverifiedIdentity() {
        val known = linkedMapOf("Рабочий" to "b", "Дом" to "a")
        val visible = listOf("1","2","3")
        val verified = mapOf("1" to "a","3" to "x")
        val first = transferDeviceRows(known,verified,visible,null,"")
        val after = transferDeviceRows(known.toList().reversed().toMap(),verified,visible.reversed(),"b","Рабочий")
        assertEquals(first.map { it.pin }, after.map { it.pin })
        assertEquals(listOf("a","b"),after.map { it.pin })
        assertEquals(listOf("1",null),after.map { it.endpoint })
    }

    @Test fun temporaryConnectedSessionIsNotInventedInTrustedOrOnlineListAfterDisconnect() {
        val known = mapOf("Дом" to "a")
        val during = transferDeviceRows(known, emptyMap(),emptyList(), "b", "Разовое")
        assertEquals(2,during.size)
        assertTrue(during.last().selected)
        assertNull(during.last().endpoint)
        assertEquals(listOf("a"),transferDeviceRows(known,emptyMap(),emptyList(),null,"").map { it.pin })
        assertEquals(mapOf("Дом" to "a"),known)
    }
    @Test fun collapseOnlyInactivePeersNeverMergesDifferentPins() {
        val rows = listOf(TransferDeviceRow("a","TV",null,false),
            TransferDeviceRow("b","TV","https://verified",false),
            TransferDeviceRow("c","Selected",null,true),
            TransferDeviceRow("d","TV",null,false))
        assertEquals(listOf("b","c"),transferVisibleRows(rows,false).map { it.pin })
        assertEquals(listOf("b","c","a","d"),transferVisibleRows(rows,true).map { it.pin })
        assertEquals(4,rows.size)
    }
}
