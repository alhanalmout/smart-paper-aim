package com.example.camera

import android.graphics.Bitmap
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "CameraPreviewSurface"

class CameraController {
    @Volatile
    internal var imageCapture: ImageCapture? = null
    private val executorLock = Any()
    private var cameraExecutor = Executors.newSingleThreadExecutor()

    fun ensureExecutor(): java.util.concurrent.ExecutorService = synchronized(executorLock) {
        if (cameraExecutor.isShutdown || cameraExecutor.isTerminated) {
            cameraExecutor = Executors.newSingleThreadExecutor()
        }
        cameraExecutor
    }

    fun capturePhoto(
        onCaptured: (Bitmap) -> Unit,
        onError: (String) -> Unit,
    ) {
        val capture = imageCapture
        if (capture == null) {
            onError("Camera is not ready yet.")
            return
        }
        val terminalDelivered = AtomicBoolean(false)
        fun deliverErrorOnce(message: String) {
            if (terminalDelivered.compareAndSet(false, true)) {
                onError(message)
            }
        }
        try {
            capture.takePicture(
                ensureExecutor(),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val bitmap: Bitmap? = try {
                            PaperImageProcessor.imageProxyToUprightBitmap(image)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed processing captured image", e)
                            deliverErrorOnce(e.localizedMessage ?: "Failed processing captured image.")
                            return
                        } finally {
                            image.close()
                        }
                        if (bitmap != null) {
                            if (terminalDelivered.compareAndSet(false, true)) {
                                try {
                                    onCaptured(bitmap)
                                } catch (e: Exception) {
                                    Log.e(TAG, "Capture consumer failed", e)
                                }
                            }
                        } else {
                            deliverErrorOnce("Could not decode camera image.")
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        Log.e(TAG, "Image capture failed", exception)
                        deliverErrorOnce(exception.localizedMessage ?: "Capture failed.")
                    }
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected capture error", e)
            deliverErrorOnce(e.localizedMessage ?: "Capture failed.")
        }
    }

    internal fun shutdown() {
        synchronized(executorLock) {
            cameraExecutor.shutdownNow()
        }
    }
}

@Composable
fun CameraPreviewSurface(
    modifier: Modifier = Modifier,
    controller: CameraController,
    analyzer: PaperAnalyzer,
    isActive: Boolean,
    useBackCamera: Boolean = true,
    onCameraError: (String) -> Unit,
    onCameraReady: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    val boundProvider = remember { arrayOfNulls<ProcessCameraProvider>(1) }

    DisposableEffect(Unit) {
        onDispose {
            try {
                boundProvider[0]?.unbindAll()
            } catch (e: Exception) {
                Log.w(TAG, "Error unbinding camera provider on dispose", e)
            }
            boundProvider[0] = null
            controller.imageCapture = null
            onCameraReady(false)
            controller.shutdown()
        }
    }

    LaunchedEffect(isActive, useBackCamera, lifecycleOwner) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                boundProvider[0] = cameraProvider
                cameraProvider.unbindAll()

                if (!isActive) {
                    controller.imageCapture = null
                    onCameraReady(false)
                    return@addListener
                }

                val preferredSelector = if (useBackCamera) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }
                val selector = when {
                    cameraProvider.hasCamera(preferredSelector) -> preferredSelector
                    cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> {
                        onCameraError("No camera detected on this device. Use Import Photo instead.")
                        onCameraReady(false)
                        return@addListener
                    }
                }

                val preview = Preview.Builder()
                    .build()
                    .also { it.surfaceProvider = previewView.surfaceProvider }

                val analysisResolution = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(analysisResolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(controller.ensureExecutor(), analyzer)
                    }

                val captureResolution = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 960),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(captureResolution)
                    .build()

                controller.imageCapture = imageCapture
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageAnalysis,
                    imageCapture
                )
                onCameraReady(true)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind CameraX use cases", e)
                controller.imageCapture = null
                onCameraError(e.localizedMessage ?: "Unable to start camera preview.")
                onCameraReady(false)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}
