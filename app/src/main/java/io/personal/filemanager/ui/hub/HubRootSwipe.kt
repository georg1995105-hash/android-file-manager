package io.personal.filemanager.ui.hub

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max

internal enum class HubSwipeDirection(val step: Int) { LEFT(1), RIGHT(-1) }

/** No wrap, and no ownership of outward gestures at either end of the dock. */
internal fun adjacentHubIndex(index: Int, count: Int, direction: HubSwipeDirection): Int? =
    (index + direction.step).takeIf { index in 0 until count && it in 0 until count }

internal fun canStartHubSwipe(x: Float, width: Float, leftGuard: Float, rightGuard: Float): Boolean =
    x.isFinite() && width.isFinite() && width > leftGuard + rightGuard &&
        x >= leftGuard && x <= width - rightGuard

/**
 * Pure decision state, separate from Compose event dispatch. A direction is
 * claimed only on a real pressed move, never inferred from an UP or a tap.
 */
internal class HubSwipeTracker(
    private val downX: Float,
    private val downY: Float,
    private val downTime: Long,
    touchSlop: Float,
    minDistance: Float,
    private val longPressTimeout: Long,
    private val allowLeft: Boolean,
    private val allowRight: Boolean,
) {
    private val slop = touchSlop.coerceAtLeast(1f)
    private val distance = max(slop, minDistance)
    private val ratio = 1.7f
    private var intent: HubSwipeDirection? = null
    private var maxCross = 0f
    private var maxForward = 0f
    private var lastTime = downTime
    var cancelled = false
        private set
    var claimed: HubSwipeDirection? = null
        private set

    fun cancel() {
        cancelled = true
    }

    private fun validSample(x: Float, y: Float, time: Long, childClaimed: Boolean): Boolean {
        if (cancelled || childClaimed || !x.isFinite() || !y.isFinite() ||
            time < lastTime || time - downTime > 1_000L ||
            (claimed == null && time - downTime >= longPressTimeout)
        ) {
            cancel()
            return false
        }
        lastTime = time
        return true
    }

    fun move(x: Float, y: Float, time: Long, childClaimed: Boolean = false) {
        if (!validSample(x, y, time, childClaimed)) return
        val dx = x - downX
        val dy = abs(y - downY)
        maxCross = max(maxCross, dy)
        if (intent == null) {
            if (max(abs(dx), dy) < slop) return
            // Give a vertical or ambiguous first slop crossing to scroll/drag.
            if (abs(dx) < ratio * maxCross) { cancel(); return }
            intent = if (dx < 0f) HubSwipeDirection.LEFT else HubSwipeDirection.RIGHT
            if (intent == HubSwipeDirection.LEFT && !allowLeft ||
                intent == HubSwipeDirection.RIGHT && !allowRight
            ) { cancel(); return }
        }
        val forward = if (intent == HubSwipeDirection.LEFT) -dx else dx
        maxForward = max(maxForward, forward)
        // Reject direction reversal and a drag that strays vertically, even if
        // it later comes back to the original Y coordinate.
        if (forward < -slop || maxCross > slop && forward < ratio * maxCross) {
            cancel()
            return
        }
        if (claimed == null && forward >= distance && forward >= ratio * maxCross) {
            claimed = intent
        }
    }

    fun release(x: Float, y: Float, time: Long, childClaimed: Boolean = false): HubSwipeDirection? {
        // Deliberately cannot claim a swipe for the first time on release.
        val direction = claimed ?: return null
        if (!validSample(x, y, time, childClaimed)) return null
        val forward = if (direction == HubSwipeDirection.LEFT) downX - x else x - downX
        maxCross = max(maxCross, abs(y - downY))
        return direction.takeIf {
            forward >= distance && forward >= ratio * maxCross && forward >= maxForward * 0.65f
        }
    }
}

/**
 * Root content only. Observe child-first Main events and never consume an
 * ordinary DOWN/tap. Once a horizontal *pressed movement* crosses the strict
 * claim threshold and no child has consumed it, consuming that move cancels
 * a pending child's tap at Final pass. Never navigate on DOWN or on a lone UP.
 */
@Composable
internal fun Modifier.hubRootSwipe(
    current: HubTab?,
    tv: Boolean,
    onSelect: (HubTab) -> Unit,
): Modifier {
    if (tv || current == null) return this
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // An active software text editor keeps its own gestures. Reading the
    // animated inset also removes/cancels the observer when its IME opens.
    if (WindowInsets.ime.getBottom(density) > 0) return this
    val mandatory = WindowInsets.mandatorySystemGestures
    val system = WindowInsets.systemGestures
    val extra = with(density) { 32.dp.toPx() }
    val left = max(mandatory.getLeft(density, layoutDirection), system.getLeft(density, layoutDirection)).toFloat() + extra
    val right = max(mandatory.getRight(density, layoutDirection), system.getRight(density, layoutDirection)).toFloat() + extra
    val latestSelect = rememberUpdatedState(onSelect)
    return this.pointerInput(current, left, right) {
        val tabIndex = HubTab.entries.indexOf(current)
        val count = HubTab.entries.size
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            if (down.type != PointerType.Touch || currentEvent.changes.size != 1 ||
                !canStartHubSwipe(down.position.x, size.width.toFloat(), left, right)
            ) return@awaitEachGesture
            // A clickable may consume DOWN as a tentative tap. It must not be
            // mistaken for a consumed drag: all motion and UP are checked.
            val downFinal = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull()
            if (downFinal == null || downFinal.id != down.id || downFinal.type != PointerType.Touch || !downFinal.pressed) return@awaitEachGesture
            val tracker = HubSwipeTracker(
                down.position.x, down.position.y, down.uptimeMillis,
                viewConfiguration.touchSlop, 56.dp.toPx(), viewConfiguration.longPressTimeoutMillis,
                allowLeft = adjacentHubIndex(tabIndex, count, HubSwipeDirection.LEFT) != null,
                allowRight = adjacentHubIndex(tabIndex, count, HubSwipeDirection.RIGHT) != null,
            )
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.singleOrNull()
                if (change == null || change.id != down.id || change.type != PointerType.Touch || change.isConsumed) {
                    // Child scroll/drag/selection or any second touch owns it.
                    tracker.cancel()
                    return@awaitEachGesture
                }
                if (!change.pressed) {
                    if (!change.previousPressed) return@awaitEachGesture
                    val direction = tracker.release(change.position.x, change.position.y, change.uptimeMillis)
                    if (direction != null) {
                        val target = adjacentHubIndex(tabIndex, count, direction)
                        if (target != null) {
                            change.consume()
                            latestSelect.value(HubTab.entries[target])
                        }
                    }
                    return@awaitEachGesture
                }
                tracker.move(change.position.x, change.position.y, change.uptimeMillis)
                if (tracker.cancelled) return@awaitEachGesture
                if (tracker.claimed != null) {
                    // Child Main has already declined this motion. Cancel its
                    // tentative tap before Child Final; consume only this and
                    // subsequent events of the owned horizontal gesture.
                    change.consume()
                } else {
                    val finalChange = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull()
                    if (finalChange == null || finalChange.id != down.id || finalChange.isConsumed) {
                        tracker.cancel()
                        return@awaitEachGesture
                    }
                }
            }
        }
    }
}
