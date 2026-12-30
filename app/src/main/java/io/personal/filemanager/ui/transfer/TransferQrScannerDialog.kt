package io.personal.filemanager.ui.transfer

import android.Manifest
import android.content.pm.PackageManager
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera scanning stays in the existing Activity, in a square preview inside a
 * normal modal dialog. No CaptureActivity or orientation override is involved.
 */
@Composable
internal fun TransferQrScannerDialog(
    onDecoded: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    var granted by remember(context) {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED)
    }
    var requested by rememberSaveable { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        cameraError = false
    }
    fun requestCamera() {
        requested = true
        cameraError = false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            granted = true
        } else {
            runCatching { requestPermission.launch(Manifest.permission.CAMERA) }
                .onFailure { cameraError = true }
        }
    }
    // This dialog is composed only after the user chooses the scanner. A denied
    // permission never creates a camera view or continually launches prompts.
    LaunchedEffect(Unit) {
        if (!granted && !requested) requestCamera()
    }

    // Height as well as width bounds the camera in landscape/split-screen.
    val maxPreview = (configuration.screenHeightDp - 180).coerceIn(112, 320).dp
    val shape = RoundedCornerShape(14.dp)
    AlertDialog(
        modifier = Modifier.testTag("transfer.qr.scanner"),
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
        title = { Text("QR устройства") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    cameraError -> Text(
                        "Камера недоступна. Закройте сканер и попробуйте снова.",
                        modifier = Modifier.testTag("transfer.qr.camera.error"),
                    )
                    !granted -> {
                        Text(
                            "Для сканирования QR-кода необходим доступ к камере.",
                            modifier = Modifier.testTag("transfer.qr.permission"),
                        )
                        TextButton(onClick = ::requestCamera, modifier = Modifier.testTag("transfer.qr.permission.request")) {
                            Text("Разрешить камеру")
                        }
                    }
                    else -> {
                        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val edge = minOf(maxWidth, maxPreview)
                            TransferQrCameraPreview(
                                onDecoded = onDecoded,
                                onError = { cameraError = true },
                                edge = edge,
                                shape = shape,
                            )
                        }
                        Text("Наведите камеру на QR-код устройства для обмена файлами.")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("transfer.qr.close")) {
                Text("Закрыть")
            }
        },
    )
}

@Composable
private fun TransferQrCameraPreview(
    onDecoded: (String) -> Unit,
    onError: () -> Unit,
    edge: Dp,
    shape: RoundedCornerShape,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val decoded by rememberUpdatedState(onDecoded)
    val error by rememberUpdatedState(onError)
    val view = remember(context) {
        BarcodeView(context).apply {
            // The TextureView remains inside the square dialog clip; default
            // framing is square in a square preview. Decode only QR_CODE.
            setUseTextureView(true)
            setDecoderFactory(DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE)))
        }
    }
    val delivered = remember(view) { AtomicBoolean(false) }
    val zoom = remember(view) { QrCameraZoomController(view) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(edge).testTag("transfer.qr.camera").clip(shape).background(Color.Black)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        ) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("transfer.qr.camera.view"))
        }
        zoom.snapshot?.let { current ->
            // Outside the preview, so neither the QR image nor its framing area is covered.
            Row(
                Modifier.testTag("transfer.qr.zoom"),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { zoom.step(false) },
                    enabled = current.index > 0,
                    modifier = Modifier.testTag("transfer.qr.zoom.out"),
                ) { Icon(Icons.Filled.Remove, contentDescription = "Уменьшить") }
                Text(
                    String.format(java.util.Locale.getDefault(), "%.1f×", current.range.ratios[current.index] / 100f),
                    modifier = Modifier.testTag("transfer.qr.zoom.ratio"),
                    style = MaterialTheme.typography.labelLarge,
                )
                IconButton(
                    onClick = { zoom.step(true) },
                    enabled = current.index < current.range.ratios.lastIndex,
                    modifier = Modifier.testTag("transfer.qr.zoom.in"),
                ) { Icon(Icons.Filled.Add, contentDescription = "Увеличить") }
            }
        }
    }

    DisposableEffect(view, lifecycle) {
        val active = AtomicBoolean(true)
        fun resumeCamera() {
            if (active.get() && !delivered.get()) {
                runCatching { view.resume() }.onFailure { if (active.get()) error() }
            }
        }
        val gestures = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = zoom.snapshot != null
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom.scale(detector.scaleFactor)
                return true
            }
        }).apply { isQuickScaleEnabled = false }
        view.setOnTouchListener { touched, event ->
            if (zoom.snapshot == null && event.actionMasked == MotionEvent.ACTION_DOWN) {
                false
            } else {
                // Keep an active pinch within the camera, not in the dialog's scrolling column.
                touched.parent?.requestDisallowInterceptTouchEvent(true)
                gestures.onTouchEvent(event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    touched.parent?.requestDisallowInterceptTouchEvent(false)
                }
                true
            }
        }
        view.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() {
                if (active.get() && !delivered.get()) zoom.start()
            }
            override fun previewStopped() { zoom.stop() }
            override fun cameraClosed() = Unit
            override fun cameraError(exception: Exception) {
                zoom.stop()
                if (active.get() && !delivered.get()) error()
            }
        })
        view.decodeSingle(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                val raw = result.text
                if (active.get() && delivered.compareAndSet(false, true)) {
                    view.stopDecoding()
                    view.pause()
                    decoded(raw)
                }
            }
        })
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumeCamera()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> view.pause()
                else -> Unit
            }
        }
        // Adding an observer synchronizes it to the Activity's current state.
        lifecycle.addObserver(observer)
        onDispose {
            active.set(false)
            zoom.stop()
            view.setOnTouchListener(null)
            view.parent?.requestDisallowInterceptTouchEvent(false)
            lifecycle.removeObserver(observer)
            view.stopDecoding()
            view.pause()
        }
    }
}
