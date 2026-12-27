package io.personal.filemanager.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import java.io.File

/** Максимальная сторона декодируемого кадра: защищает память на снимках 50–200 Мп. */
private const val MAX_DECODE_PX = 4096

/** Remote-only state; transforms a single already bounded decoded image. */
internal class TvPhotoZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    private var viewport = IntSize.Zero
    private var imageSize = IntSize.Zero
    val zoomed: Boolean get() = scale > 1f

    fun viewportChanged(size: IntSize) {
        viewport = size
        offset = clamp(offset)
    }
    fun imageChanged(width: Int, height: Int) {
        imageSize = IntSize(width.coerceAtLeast(0), height.coerceAtLeast(0))
        offset = clamp(offset)
    }
    fun toggle() {
        if (imageSize.width <= 0 || imageSize.height <= 0) return
        scale = if (zoomed) 1f else 2.5f
        offset = Offset.Zero
    }
    fun pan(horizontal: Int, vertical: Int) {
        if (!zoomed) return
        offset = clamp(offset - Offset(
            horizontal * viewport.width * .18f,
            vertical * viewport.height * .18f,
        ))
    }
    private fun clamp(value: Offset): Offset {
        if (!zoomed || viewport.width <= 0 || viewport.height <= 0 ||
            imageSize.width <= 0 || imageSize.height <= 0) return Offset.Zero
        val fit = minOf(viewport.width.toFloat() / imageSize.width, viewport.height.toFloat() / imageSize.height)
        val maxX = ((imageSize.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((imageSize.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return Offset(value.x.coerceIn(-maxX, maxX), value.y.coerceIn(-maxY, maxY))
    }
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Фото с жестами: щипок — масштаб, двойное касание — ×2,5/обратно, перетаскивание при увеличении.
 * Без увеличения горизонталь листает соседние файлы; явный drag вниз закрывает текущий просмотр.
 */
@Composable
internal fun ZoomableImage(
    path: String,
    isCurrent: Boolean,
    dismissEnabled: Boolean = false,
    onDismiss: (() -> Unit)? = null,
    onTap: () -> Unit,
    tvZoom: TvPhotoZoom? = null,
) {
    val context = LocalContext.current
    val tap by rememberUpdatedState(onTap)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var decodedSize by remember(path) { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(tvZoom, size, decodedSize) {
        tvZoom?.viewportChanged(size)
        tvZoom?.imageChanged(decodedSize.width, decodedSize.height)
    }

    LaunchedEffect(isCurrent) {
        if (!isCurrent) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = size.width * (s - 1f) / 2f
        val maxY = size.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val request = remember(path) {
        ImageRequest.Builder(context)
            .data(File(path))
            .size(MAX_DECODE_PX)
            .build()
    }

    // Only the ordinary scale owns drag-down. Keep both existing photo
    // gesture recognizers first in Main (pinch/pan and tap/double tap).
    MediaDismissSurface(
        enabled = dismissEnabled && isCurrent && scale <= 1.001f &&
            kotlin.math.abs(offset.x) <= 0.5f && kotlin.math.abs(offset.y) <= 0.5f,
        onDismiss = onDismiss,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (tvZoom != null) Modifier.clipToBounds() else Modifier)
                .onSizeChanged { size = it; tvZoom?.viewportChanged(it) }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tap() },
                        onDoubleTap = { point ->
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                val target = 2.5f
                                val center = Offset(size.width / 2f, size.height / 2f)
                                offset = clamp((center - point) * (target - 1f), target)
                                scale = target
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            // Один палец без увеличения — жест отдаётся перелистыванию.
                            if (pressed >= 2 || scale > 1f) {
                                val newScale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                                offset = if (newScale <= 1f) Offset.Zero else clamp(offset + event.calculatePan(), newScale)
                                scale = newScale
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            SubcomposeAsyncImage(
                model = request,
                contentDescription = File(path).name,
                contentScale = ContentScale.Fit,
                onSuccess = { success -> decodedSize = IntSize(success.result.image.width, success.result.image.height) },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = tvZoom?.scale ?: scale
                        scaleY = tvZoom?.scale ?: scale
                        translationX = tvZoom?.offset?.x ?: offset.x
                        translationY = tvZoom?.offset?.y ?: offset.y
                    },
                loading = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                },
                error = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Не удалось открыть изображение", color = Color.White)
                    }
                },
            )
        }
    }
}
