package io.personal.filemanager.ui.transfer

import org.junit.Assert.*
import org.junit.Test

class QrCameraZoomRangeTest {
    @Test fun noControlsForAbsentOrDegenerateCameraZoom() {
        assertNull(QrZoomRange.from(false, 1, listOf(100, 200)))
        assertNull(QrZoomRange.from(true, 0, listOf(100)))
        assertNull(QrZoomRange.from(true, 2, null))
        assertNull(QrZoomRange.from(true, 2, listOf(100, 200)))
        assertNull(QrZoomRange.from(true, 1, listOf(100, 100)))
        assertNull(QrZoomRange.from(true, 2, listOf(100, 200, 150)))
    }

    @Test fun unevenRealRatiosClampAndButtonsReachEndpoints() {
        val range = requireNotNull(QrZoomRange.from(true, 5, listOf(100, 125, 150, 200, 300, 400)))
        assertEquals(0, range.nearest(-100f))
        assertEquals(5, range.nearest(10000f))
        assertEquals(2, range.nearest(151f))
        assertEquals(2, range.step(0, true))
        assertEquals(3, range.step(4, false))
        assertEquals(0, range.step(0, false))
        assertEquals(5, range.step(5, true))
    }

    @Test fun smallPinchesAccumulateAndDoNotRequestAnUnsupportedIndex() {
        val range = requireNotNull(QrZoomRange.from(true, 2, listOf(100, 150, 200)))
        var target = 100f
        repeat(5) { target = range.clamp(target * 1.1f) }
        assertEquals(1, range.nearest(target))
        repeat(100) { target = range.clamp(target * 1.1f) }
        assertEquals(2, range.nearest(target))
        repeat(100) { target = range.clamp(target / 1.1f) }
        assertEquals(0, range.nearest(target))
    }
}
