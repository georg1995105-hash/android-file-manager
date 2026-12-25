package io.personal.filemanager.ui.viewer

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal fun canStartMediaDismiss(
    x: Float, y: Float, width: Float, height: Float,
    left: Float, right: Float, top: Float, bottom: Float,
): Boolean = x.isFinite() && y.isFinite() && width > left + right && height > top + bottom &&
    x >= left && x <= width - right && y >= top && y <= height - bottom

/** Direction ownership at system touch slop, dismissal only after a real drag and release. */
internal class MediaDismissTracker(
    private val downX: Float,
    private val downY: Float,
    private val downTime: Long,
    touchSlop: Float,
    dismissDistance: Float,
    minFlingDistance: Float,
    private val flingVelocity: Float,
    private val longPressTimeout: Long,
) {
    private val slop = touchSlop.coerceAtLeast(1f)
    private val distance = max(slop * 3f, dismissDistance)
    private val flingTravel = max(slop * 3f, minFlingDistance)
    private var maxCross = 0f
    private var maxDown = 0f
    private var lastTime = downTime
    var owned = false
        private set
    var cancelled = false
        private set
    var dragY = 0f
        private set

    fun cancel() { cancelled = true }

    private fun valid(x: Float, y: Float, time: Long, childClaimed: Boolean): Boolean {
        if (cancelled || childClaimed || !x.isFinite() || !y.isFinite() ||
            time < lastTime || time - downTime > 2_500L ||
            (!owned && time - downTime >= longPressTimeout)
        ) {
            cancel()
            return false
        }
        lastTime = time
        return true
    }

    fun move(x: Float, y: Float, time: Long, childClaimed: Boolean = false) {
        if (!valid(x, y, time, childClaimed)) return
        val dy = y - downY
        maxCross = max(maxCross, abs(x - downX))
        if (!owned) {
            // An upward or decisively horizontal gesture belongs to the viewer
            // and its sibling pager. Ambiguous movement stays unconsumed.
            if (dy < -slop || maxCross >= slop && maxCross > max(dy, 0f) * 1.15f) {
                cancel()
                return
            }
            if (dy < slop || dy < maxCross * 1.3f) return
            owned = true
        }
        maxDown = max(maxDown, dy)
        if (dy < -slop || maxCross > slop && maxCross > maxDown * 1.15f) {
            cancel()
            return
        }
        dragY = dy.coerceAtLeast(0f)
    }

    fun release(x: Float, y: Float, time: Long, velocityX: Float, velocityY: Float,
                childClaimed: Boolean = false): Boolean {
        if (!owned || !valid(x, y, time, childClaimed)) return false
        val dy = y - downY
        val peak = max(maxDown, dy)
        maxCross = max(maxCross, abs(x - downX))
        if (dy <= 0f || peak < maxCross * 1.4f || dy < maxCross * 1.15f || dy < peak * 0.6f) return false
        val vy = if (velocityY.isFinite()) velocityY else 0f
        val vx = if (velocityX.isFinite()) abs(velocityX) else Float.POSITIVE_INFINITY
        // A meaningful upward correction should spring back, not close because
        // an earlier peak happened to exceed the distance threshold.
        if (vy < -flingVelocity * 0.65f && dy < peak * 0.85f) return false
        val byDistance = peak >= distance && maxDown >= distance * 0.6f && dy >= distance * 0.78f
        val byFling = vy >= flingVelocity && vy >= vx * 1.35f &&
            dy >= flingTravel && maxDown >= flingTravel * 0.65f
        return byDistance || byFling
    }
}

/**
 * The outer pointer surface stays stationary; only its media child is translated.
 * Layout offset (not a graphics transform on PlayerView's SurfaceView) also moves
 * native video surfaces on older Android versions. A cheap black scrim follows
 * progress and an ordinary cancelled gesture springs back to its original place.
 *
 * A null callback is the unchanged TV path without any extra wrapper or pointer
 * handler. Parent pages decide whether the actual current photo/video may dismiss.
 */
@Composable
internal fun MediaDismissSurface(
    enabled: Boolean,
    onDismiss: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val callback = onDismiss ?: run {
        content()
        return
    }

    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val mandatory = WindowInsets.mandatorySystemGestures
    val system = WindowInsets.systemGestures
    val minimum = with(density) { 28.dp.toPx() }
    val safety = with(density) { 8.dp.toPx() }
    fun guard(a: Int, b: Int) = max(minimum, max(a, b).toFloat() + safety)
    val left = guard(mandatory.getLeft(density, direction), system.getLeft(density, direction))
    val right = guard(mandatory.getRight(density, direction), system.getRight(density, direction))
    val top = guard(mandatory.getTop(density), system.getTop(density))
    val bottom = guard(mandatory.getBottom(density), system.getBottom(density))
    val allowed = enabled && WindowInsets.ime.getBottom(density) == 0
    val latestAllowed = rememberUpdatedState(allowed)
    val latestDismiss = rememberUpdatedState(callback)
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var committed by remember { mutableStateOf(false) }
    LaunchedEffect(allowed) {
        if (!allowed && !committed) {
            dragOffset = 0f
            dragging = false
        }
    }
    val animatedOffset by animateFloatAsState(
        targetValue = dragOffset,
        animationSpec = if (dragging || !allowed) snap() else spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "media-dismiss-return",
    )
    fun displayedOffset() = if (dragging || committed) dragOffset else animatedOffset

    val dragModifier = if (allowed && !committed) Modifier.pointerInput(left, right, top, bottom) {
        awaitEachGesture {
            try {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                if (down.type != PointerType.Touch || currentEvent.changes.size != 1 ||
                    !canStartMediaDismiss(down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat(),
                        left, right, top, bottom)
                ) return@awaitEachGesture
                // A tentative tap may consume DOWN, not actual motion. Allow
                // child controls/zoom/pan to claim every Main event first.
                val downFinal = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull()
                if (downFinal == null || downFinal.id != down.id || downFinal.type != PointerType.Touch ||
                    !downFinal.pressed
                ) return@awaitEachGesture
                val tracker = MediaDismissTracker(
                    down.position.x, down.position.y, down.uptimeMillis,
                    viewConfiguration.touchSlop,
                    (size.height * 0.16f).coerceIn(88.dp.toPx(), 136.dp.toPx()),
                    48.dp.toPx(), 850.dp.toPx(), viewConfiguration.longPressTimeoutMillis,
                )
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val change = event.changes.singleOrNull()
                    if (!latestAllowed.value || change == null || change.id != down.id ||
                        change.type != PointerType.Touch || change.isConsumed
                    ) return@awaitEachGesture
                    velocity.addPosition(change.uptimeMillis, change.position)
                    if (!change.pressed) {
                        if (!change.previousPressed) return@awaitEachGesture
                        val speed = runCatching { velocity.calculateVelocity() }.getOrNull()
                        if (tracker.release(change.position.x, change.position.y, change.uptimeMillis,
                                speed?.x ?: 0f, speed?.y ?: 0f) && latestAllowed.value
                        ) {
                            // Only a gesture actually owned on a pressed move
                            // can close. The child's tentative tap has been
                            // cancelled at Final pass before this release.
                            change.consume()
                            dragOffset = (change.position.y - down.position.y).coerceIn(0f, size.height.toFloat())
                            committed = true
                            dragging = false
                            latestDismiss.value.invoke()
                        }
                        return@awaitEachGesture
                    }
                    tracker.move(change.position.x, change.position.y, change.uptimeMillis)
                    if (tracker.cancelled) return@awaitEachGesture
                    if (tracker.owned) {
                        change.consume()
                        dragging = true
                        dragOffset = tracker.dragY.coerceIn(0f, size.height.toFloat())
                    } else {
                        // Also observe any parent pager consumption after Main.
                        val finalChange = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull()
                        if (finalChange == null || finalChange.id != down.id || finalChange.isConsumed)
                            return@awaitEachGesture
                    }
                }
            } finally {
                if (!committed) {
                    dragOffset = 0f
                    dragging = false
                }
            }
        }
    } else Modifier

    Box(Modifier.fillMaxSize().then(dragModifier)) {
        Box(Modifier.fillMaxSize().offset { IntOffset(0, displayedOffset().roundToInt()) }) {
            content()
            Canvas(Modifier.matchParentSize()) {
                val progress = (displayedOffset() / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                if (progress > 0f) drawRect(Color.Black.copy(alpha = progress * 0.28f))
            }
        }
    }
}
