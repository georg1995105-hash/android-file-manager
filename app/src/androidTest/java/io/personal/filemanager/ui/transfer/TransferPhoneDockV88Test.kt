package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TransferPhoneDockV88Test {
    @get:Rule val rule = createComposeRule()

    @Test fun narrowAndLargeTypeDockIsBelowScrollableSpaceAndEachTapHasOneOwner() {
        val taps = IntArray(3)
        rule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.5f)) {
                MaterialTheme {
                    Column(Modifier.width(320.dp).fillMaxHeight()) {
                        Box(Modifier.weight(1f).fillMaxWidth().testTag("scroll-space"))
                        TransferPhoneActionDock(true, true, { taps[0]++ }, { taps[1]++ }, { taps[2]++ })
                    }
                }
            }
        }
        val scan = rule.onNodeWithTag("transfer.add.device")
        val own = rule.onNodeWithTag("transfer.my.qr")
        val send = rule.onNodeWithTag("transfer.send.files")
        for (node in listOf(scan, own, send)) node.assertIsDisplayed().assertHasClickAction().performClick()
        val a = scan.fetchSemanticsNode().boundsInRoot
        val b = own.fetchSemanticsNode().boundsInRoot
        val c = send.fetchSemanticsNode().boundsInRoot
        val scroll = rule.onNodeWithTag("scroll-space").fetchSemanticsNode().boundsInRoot
        assertEquals(a.width, b.width, 1f)
        assertEquals(a.top, b.top, 1f)
        assertTrue(scroll.bottom <= a.top && a.right <= b.left && a.bottom <= c.top && b.bottom <= c.top)
        assertTrue(c.width >= a.width + b.width)
        rule.runOnIdle { assertArrayEquals(intArrayOf(1,1,1), taps) }
    }
}
