package io.personal.filemanager.ui.transfer

import android.hardware.Camera
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.camera.CameraInstance
import kotlin.math.abs

/** Camera API 1 ratios are hundredths (100 = 1x), indexed by Camera.Parameters.zoom. */
internal data class QrZoomRange private constructor(val ratios: List<Int>) {
    fun clamp(ratio: Float): Float = if (ratio.isNaN()) ratios.first().toFloat()
        else ratio.coerceIn(ratios.first().toFloat(), ratios.last().toFloat())

    fun nearest(ratio: Float): Int {
        val target = clamp(ratio)
        return ratios.indices.minBy { abs(ratios[it] - target) }
    }

    fun step(index: Int, increase: Boolean): Int {
        val from = index.coerceIn(ratios.indices)
        val ratio = ratios[from] * if (increase) 1.5f else 1f / 1.5f
        val to = nearest(ratio)
        return if (increase) maxOf(to, (from + 1).coerceAtMost(ratios.lastIndex))
            else minOf(to, (from - 1).coerceAtLeast(0))
    }

    companion object {
        fun from(supported: Boolean, maxIndex: Int, ratios: List<Int>?): QrZoomRange? {
            if (!supported || maxIndex <= 0 || ratios == null || maxIndex >= ratios.size) return null
            val usable = ratios.take(maxIndex + 1)
            if (usable.first() <= 0 || usable.first() == usable.last() ||
                usable.zipWithNext().any { (a, b) -> a > b }) return null
            return QrZoomRange(usable)
        }
    }
}

internal data class QrZoomSnapshot(val range: QrZoomRange, val index: Int)

/**
 * The existing JourneyApps camera owns its worker thread and autofocus. Only the
 * zoom field of the live camera parameters is changed. One update/readback is
 * queued at a time; a new preview generation invalidates stale callback results.
 */
internal class QrCameraZoomController(private val view: BarcodeView) {
    var snapshot: QrZoomSnapshot? by mutableStateOf(null)
        private set
    private var instance: CameraInstance? = null
    private var generation = 0L
    private var targetRatio: Float? = null
    private var inFlight = false

    fun start() {
        stop()
        instance = view.cameraInstance ?: return
        readBack(null)
    }

    fun stop() {
        generation++
        instance = null
        snapshot = null
        targetRatio = null
        inFlight = false
    }

    fun scale(factor: Float) {
        val current = snapshot ?: return
        if (!factor.isFinite() || factor <= 0f) return
        // Accumulate small pinch movements even when the camera exposes coarse steps.
        val before = targetRatio ?: current.range.ratios[current.index].toFloat()
        targetRatio = current.range.clamp(before * factor)
        applyTarget()
    }

    fun step(increase: Boolean) {
        val current = snapshot ?: return
        val from = current.range.nearest(targetRatio ?: current.range.ratios[current.index].toFloat())
        targetRatio = current.range.ratios[current.range.step(from, increase)].toFloat()
        applyTarget()
    }

    @Suppress("DEPRECATION")
    private fun readBack(expectedIndex: Int?) {
        val camera = instance ?: return
        val stamp = generation
        inFlight = true
        runCatching {
            camera.changeCameraParameters { params ->
                val actual = runCatching { inspect(params) }.getOrNull()
                view.post {
                    if (generation == stamp && instance === camera &&
                        view.cameraInstance === camera && view.isPreviewActive) {
                        inFlight = false
                        // A driver may reject its declared zoom steps. Do not claim a ratio
                        // that the camera didn't apply or repeatedly send a rejected parameter.
                        if (actual == null || (expectedIndex != null && actual.index != expectedIndex)) {
                            stop()
                        } else {
                            snapshot = actual
                            targetRatio = actual.range.clamp(targetRatio ?: actual.range.ratios[actual.index].toFloat())
                            applyTarget()
                        }
                    }
                }
                params
            }
        }.onFailure { stop() }
    }

    @Suppress("DEPRECATION")
    private fun applyTarget() {
        if (inFlight) return
        val current = snapshot ?: return
        val camera = instance ?: return
        val wanted = targetRatio ?: return
        val index = current.range.nearest(wanted)
        if (current.index == index) return
        inFlight = true
        runCatching {
            camera.changeCameraParameters { params ->
                // Recheck the driver's live capabilities before setting anything.
                runCatching { inspect(params)?.let { live -> params.zoom = live.range.nearest(wanted) } }
                params
            }
            // CameraInstance queues both operations serially. This is the actual camera's
            // readback, not the requested or visually simulated scale.
            readBack(index)
        }.onFailure { stop() }
    }

    @Suppress("DEPRECATION")
    private fun inspect(params: Camera.Parameters): QrZoomSnapshot? {
        if (!params.isZoomSupported) return null
        val range = QrZoomRange.from(true, params.maxZoom, params.zoomRatios) ?: return null
        val index = params.zoom
        return if (index in range.ratios.indices) QrZoomSnapshot(range, index) else null
    }
}
