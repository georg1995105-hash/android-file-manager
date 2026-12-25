package io.personal.filemanager.ui.hub

import org.junit.Assert.*
import org.junit.Test

class HubRootSwipeTest {
    private fun tracker(left: Boolean = true, right: Boolean = true) =
        HubSwipeTracker(200f, 100f, 0L, 8f, 56f, 500L, left, right)

    @Test fun claimsHorizontalMoveThenChangesOnlyOnRelease() {
        val swipe = tracker()
        swipe.move(180f, 102f, 80)
        assertNull(swipe.claimed)
        swipe.move(140f, 104f, 140)
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(130f, 106f, 190))
        val right = tracker()
        right.move(264f, 102f, 100)
        assertEquals(HubSwipeDirection.RIGHT, right.release(270f, 103f, 150))
    }

    @Test fun upCannotClaimEvenIfItsDisplacementIsLarge() {
        val swipe = tracker()
        swipe.move(170f, 103f, 120)
        assertNull(swipe.release(110f, 102f, 140))
        assertNull(tracker().release(200f, 100f, 55))
        assertNull(tracker().release(202f, 103f, 50))
    }

    @Test fun verticalOrDiagonalIntentIsNotStolen() {
        val vertical = tracker()
        vertical.move(196f, 123f, 40)
        assertTrue(vertical.cancelled)
        assertNull(vertical.release(110f, 100f, 140))
        val diagonal = tracker()
        diagonal.move(180f, 118f, 80)
        assertTrue(diagonal.cancelled)
    }

    @Test fun childOwnershipBeforeOrAfterClaimAlwaysCancels() {
        val observed = tracker()
        observed.move(187f, 101f, 40, childClaimed = true)
        observed.move(120f, 100f, 100)
        assertNull(observed.claimed)
        assertNull(observed.release(110f, 100f, 130))
        val owned = tracker()
        owned.move(140f, 102f, 90)
        assertEquals(HubSwipeDirection.LEFT, owned.claimed)
        owned.move(130f, 102f, 105, childClaimed = true)
        assertNull(owned.release(120f, 101f, 150))
    }

    @Test fun secondTouchOrCancellationInvalidatesAlreadyClaimedGesture() {
        val swipe = tracker()
        swipe.move(140f, 102f, 90)
        assertNotNull(swipe.claimed)
        swipe.cancel() // dispatch maps any additional pointer or cancel here
        assertNull(swipe.release(120f, 100f, 140))
    }

    @Test fun longPressAndSlowDragCannotClaim() {
        val longPress = tracker()
        longPress.move(120f, 103f, 550)
        assertTrue(longPress.cancelled)
        assertNull(longPress.release(110f, 100f, 600))
        val slow = tracker()
        slow.move(180f, 101f, 80)
        slow.move(130f, 102f, 530)
        assertNull(slow.claimed)
    }

    @Test fun verticalExcursionOrReversalIsNotHiddenByReturningToStartY() {
        val cross = tracker()
        cross.move(140f, 101f, 80)
        cross.move(135f, 155f, 100)
        assertTrue(cross.cancelled)
        assertNull(cross.release(125f, 100f, 150))
        val reversal = tracker()
        reversal.move(100f, 101f, 80)
        assertNull(reversal.release(141f, 101f, 140))
    }

    @Test fun noWrapAndNoClaimAtOuterTabs() {
        assertNull(adjacentHubIndex(0, 4, HubSwipeDirection.RIGHT))
        assertEquals(1, adjacentHubIndex(0, 4, HubSwipeDirection.LEFT))
        assertEquals(2, adjacentHubIndex(3, 4, HubSwipeDirection.RIGHT))
        assertNull(adjacentHubIndex(3, 4, HubSwipeDirection.LEFT))
        val first = tracker(right = false)
        first.move(270f, 101f, 100)
        assertTrue(first.cancelled)
        assertNull(first.claimed)
        val last = tracker(left = false)
        last.move(130f, 100f, 100)
        assertTrue(last.cancelled)
        assertNull(last.claimed)
    }

    @Test fun reservedLeftAndRightEdgesAndNarrowWindowsAreExcluded() {
        assertFalse(canStartHubSwipe(20f, 400f, 32f, 40f))
        assertFalse(canStartHubSwipe(365f, 400f, 32f, 40f))
        assertTrue(canStartHubSwipe(200f, 400f, 32f, 40f))
        assertFalse(canStartHubSwipe(40f, 64f, 32f, 32f))
    }
}
