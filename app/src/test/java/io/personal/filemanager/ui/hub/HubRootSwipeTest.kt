package io.personal.filemanager.ui.hub

import org.junit.Assert.*
import org.junit.Test

class HubRootSwipeTest {
    private fun tracker(left: Boolean = true, right: Boolean = true) =
        HubSwipeTracker(200f, 100f, 0L, 8f, 40f, 500L, left, right)

    @Test fun clearHorizontalOwnsAtTouchSlopButChangesOnlyOnRelease() {
        val swipe = tracker()
        swipe.move(195f, 101f, 30)
        assertNull(swipe.claimed)
        swipe.move(190f, 102f, 70)
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        swipe.move(154f, 104f, 140)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(150f, 106f, 190))
        val right = tracker()
        right.move(210f, 102f, 70)
        right.move(248f, 103f, 100)
        assertEquals(HubSwipeDirection.RIGHT, right.release(250f, 103f, 150))
    }

    @Test fun modestInitialDiagonalBecomesAnOrdinaryHorizontalSwipe() {
        val swipe = tracker()
        swipe.move(188f, 108f, 60) // dx=12, dy=8: old 1.7 would cancel permanently
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        swipe.move(170f, 115f, 100)
        swipe.move(130f, 140f, 180)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(120f, 150f, 220))
    }

    @Test fun ambiguousFirstCrossingWaitsForDirectionInsteadOfCancelling() {
        val swipe = tracker()
        swipe.move(190f, 109.5f, 50)
        assertNull(swipe.claimed)
        assertFalse(swipe.cancelled)
        swipe.move(176f, 115f, 100)
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        swipe.move(143f, 122f, 160)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(140f, 124f, 190))
    }

    @Test fun shortNormalSwipeAndSmallReleaseRecoilWork() {
        val swipe = tracker()
        swipe.move(187f, 101f, 60)
        swipe.move(158f, 107f, 150)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(165f, 107f, 200))
        val right = tracker()
        right.move(212f, 101f, 45)
        right.move(247f, 105f, 120)
        assertEquals(HubSwipeDirection.RIGHT, right.release(245f, 105f, 170))
    }

    @Test fun aPromptHorizontalStartCanFinishAtHumanPace() {
        val swipe = tracker()
        swipe.move(188f, 102f, 120)
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        swipe.move(174f, 104f, 400)
        swipe.move(142f, 107f, 730)
        assertEquals(HubSwipeDirection.LEFT, swipe.release(136f, 107f, 810))
    }

    @Test fun upCannotClaimEvenIfItsDisplacementIsLarge() {
        val noClaim = tracker()
        noClaim.move(195f, 103f, 120)
        assertNull(noClaim.release(110f, 102f, 140))
        val tinyClaim = tracker()
        tinyClaim.move(190f, 101f, 100)
        assertNotNull(tinyClaim.claimed)
        assertNull(tinyClaim.release(100f, 102f, 140)) // insufficient actual pressed travel
        assertNull(tracker().release(200f, 100f, 55))
        assertNull(tracker().release(202f, 103f, 50))
    }

    @Test fun smallHorizontalMovementDoesNotActivateATab() {
        val swipe = tracker()
        swipe.move(188f, 101f, 60)
        swipe.move(177f, 103f, 120)
        assertEquals(HubSwipeDirection.LEFT, swipe.claimed)
        assertNull(swipe.release(174f, 104f, 160))
    }

    @Test fun verticalOrUnresolvedDiagonalIntentIsNotStolen() {
        val vertical = tracker()
        vertical.move(196f, 123f, 40)
        assertTrue(vertical.cancelled)
        assertNull(vertical.release(110f, 100f, 140))
        val diagonal = tracker()
        diagonal.move(180f, 118f, 80)
        assertNull(diagonal.claimed)
        diagonal.move(150f, 150f, 130)
        assertNull(diagonal.claimed)
        assertNull(diagonal.release(120f, 180f, 160))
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
        val claimedUp = tracker()
        claimedUp.move(145f, 101f, 90)
        assertNull(claimedUp.release(140f, 102f, 140, childClaimed = true))
    }

    @Test fun secondTouchOrCancellationInvalidatesAlreadyClaimedGesture() {
        val swipe = tracker()
        swipe.move(140f, 102f, 90)
        assertNotNull(swipe.claimed)
        swipe.cancel() // dispatch maps any additional pointer or cancel here
        assertNull(swipe.release(120f, 100f, 140))
    }

    @Test fun aLongPressBeforeTouchSlopAndProlongedDragCannotActivate() {
        val longPress = tracker()
        longPress.move(120f, 103f, 550)
        assertTrue(longPress.cancelled)
        assertNull(longPress.release(110f, 100f, 600))
        val prolonged = tracker()
        prolonged.move(180f, 101f, 80)
        prolonged.move(130f, 102f, 1550)
        assertTrue(prolonged.cancelled)
        assertNull(prolonged.release(120f, 102f, 1600))
    }

    @Test fun verticalExcursionOrReversalIsNotHiddenByReturningToStartY() {
        val cross = tracker()
        cross.move(140f, 101f, 80)
        cross.move(135f, 155f, 100)
        assertNull(cross.release(125f, 100f, 150))
        val takeover = tracker()
        takeover.move(180f, 102f, 40)
        takeover.move(178f, 140f, 90)
        assertTrue(takeover.cancelled)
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
        assertEquals(32f, hubSwipeEdgeGuard(18f, 32f, 8f), 0.01f)
        assertEquals(48f, hubSwipeEdgeGuard(40f, 32f, 8f), 0.01f)
    }
}
