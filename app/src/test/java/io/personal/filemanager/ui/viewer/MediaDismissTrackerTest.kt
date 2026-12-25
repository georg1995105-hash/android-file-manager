package io.personal.filemanager.ui.viewer

import org.junit.Assert.*
import org.junit.Test

class MediaDismissTrackerTest {
    private fun tracker() = MediaDismissTracker(
        downX = 180f, downY = 200f, downTime = 0L,
        touchSlop = 8f, dismissDistance = 112f, minFlingDistance = 48f,
        flingVelocity = 850f, longPressTimeout = 500L,
    )

    @Test fun downwardDistanceClaimsAtSlopThenDismissesOnRelease() {
        val drag = tracker()
        drag.move(182f, 205f, 40)
        assertFalse(drag.owned)
        drag.move(182f, 212f, 70)
        assertTrue(drag.owned)
        assertEquals(12f, drag.dragY, 0.01f)
        drag.move(189f, 325f, 260)
        assertTrue(drag.release(190f, 322f, 300, 10f, 120f))
    }

    @Test fun quickDownwardFlingCanDismissWithShorterActualTravel() {
        val drag = tracker()
        drag.move(182f, 213f, 30)
        drag.move(185f, 254f, 80)
        assertTrue(drag.release(187f, 260f, 90, 90f, 950f))
    }

    @Test fun smallSlowDragReturnsInsteadOfClosing() {
        val drag = tracker()
        drag.move(181f, 215f, 60)
        drag.move(182f, 248f, 210)
        assertFalse(drag.release(182f, 251f, 300, 30f, 200f))
    }

    @Test fun tapOrLargeDisplacementOnlyOnReleaseCannotDismiss() {
        assertFalse(tracker().release(180f, 200f, 50, 0f, 0f))
        val drag = tracker()
        drag.move(181f, 205f, 50)
        assertFalse(drag.release(181f, 400f, 100, 0f, 1500f))
        val tiny = tracker()
        tiny.move(181f, 210f, 50)
        assertFalse(tiny.release(181f, 400f, 100, 0f, 1500f))
    }

    @Test fun horizontalSiblingSwipeAndUpwardSwipeAreNotOwned() {
        val horizontal = tracker()
        horizontal.move(245f, 207f, 70)
        assertTrue(horizontal.cancelled)
        assertFalse(horizontal.owned)
        val upward = tracker()
        upward.move(182f, 157f, 70)
        assertTrue(upward.cancelled)
        assertFalse(upward.owned)
    }

    @Test fun ambiguousDiagonalWaitsAndNeverDismissesAsAHorizontalDrag() {
        val diagonal = tracker()
        diagonal.move(191f, 211f, 70)
        assertFalse(diagonal.owned)
        assertFalse(diagonal.release(260f, 280f, 130, 800f, 800f))
        val clearing = tracker()
        clearing.move(190f, 211f, 40)
        clearing.move(192f, 230f, 90)
        assertTrue(clearing.owned)
        clearing.move(200f, 328f, 220)
        assertTrue(clearing.release(201f, 324f, 260, 100f, 180f))
    }

    @Test fun childPanScrollOrSeekOwnershipAlwaysWins() {
        val child = tracker()
        child.move(182f, 220f, 50, childClaimed = true)
        assertTrue(child.cancelled)
        assertFalse(child.owned)
        val owned = tracker()
        owned.move(182f, 215f, 40)
        assertTrue(owned.owned)
        owned.move(182f, 330f, 100, childClaimed = true)
        assertFalse(owned.release(182f, 340f, 150, 0f, 1200f))
        val consumedUp = tracker()
        consumedUp.move(182f, 330f, 100)
        assertFalse(consumedUp.release(182f, 340f, 150, 0f, 1200f, childClaimed = true))
    }

    @Test fun secondFingerOrPointerCancellationInvalidatesOwnedDrag() {
        val drag = tracker()
        drag.move(182f, 230f, 70)
        assertTrue(drag.owned)
        drag.cancel() // dispatch rejects every multi-pointer or canceled event
        assertFalse(drag.release(183f, 360f, 140, 0f, 1000f))
    }

    @Test fun longPressBeforeSlopCannotDismiss() {
        val hold = tracker()
        hold.move(182f, 340f, 650)
        assertTrue(hold.cancelled)
        assertFalse(hold.release(183f, 350f, 700, 0f, 1000f))
    }

    @Test fun reversalOrFastUpwardCorrectionSpringsBack() {
        val reversal = tracker()
        reversal.move(182f, 360f, 180)
        assertFalse(reversal.release(182f, 250f, 260, 0f, -500f))
        val correction = tracker()
        correction.move(183f, 360f, 170)
        assertFalse(correction.release(183f, 330f, 220, 0f, -700f))
    }

    @Test fun horizontalVelocityAndCrossAxisCannotFakeAFlungDismissal() {
        val drag = tracker()
        drag.move(182f, 215f, 50)
        drag.move(193f, 254f, 80)
        assertFalse(drag.release(198f, 258f, 90, 1100f, 950f))
        val cross = tracker()
        cross.move(182f, 230f, 60)
        cross.move(225f, 233f, 90)
        assertTrue(cross.cancelled)
        assertFalse(cross.release(220f, 340f, 160, 0f, 1200f))
    }

    @Test fun systemEdgesAndTooSmallViewportCannotStartDrag() {
        assertFalse(canStartMediaDismiss(10f, 300f, 400f, 800f, 28f, 28f, 32f, 40f))
        assertFalse(canStartMediaDismiss(390f, 300f, 400f, 800f, 28f, 28f, 32f, 40f))
        assertFalse(canStartMediaDismiss(200f, 12f, 400f, 800f, 28f, 28f, 32f, 40f))
        assertFalse(canStartMediaDismiss(200f, 775f, 400f, 800f, 28f, 28f, 32f, 40f))
        assertTrue(canStartMediaDismiss(200f, 300f, 400f, 800f, 28f, 28f, 32f, 40f))
        assertFalse(canStartMediaDismiss(30f, 50f, 56f, 80f, 28f, 28f, 40f, 40f))
    }
}
