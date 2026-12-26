package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.camera.CameraController
import com.example.camera.CameraPreviewSurface
import com.example.camera.CaptureHaptics
import com.example.camera.OfflineCaptureCoordinator
import com.example.camera.PaperAnalyzer
import com.example.data.DetectionPhase
import com.example.data.DetectionSettings
import com.example.data.DetectionSnapshot
import com.example.ui.theme.AmberFocus
import com.example.ui.theme.OpticalNavy
import com.example.ui.theme.ScannerTealBright

/**
 * Local-only CameraX monitor shown when Firebase configuration is missing.
 * Keeps live frame analysis, sharpness checks, duplicate hashing, and local JPEG capture
 * accessible without any Firebase dependency, while explicitly reporting cloud features offline.
 */
@Composable
fun OfflineMonitorScreen(
    configurationMessage: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    BackHandler(onBack = onBack)

    val captureCoordinator = remember(context, scope) {
        OfflineCaptureCoordinator(
            appContext = context.applicationContext,
            scope = scope,
        )
    }
    val settings = remember { DetectionSettings() }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val isMonitoring by captureCoordinator.isMonitoring.collectAsStateWithLifecycle()
    val isCapturing by captureCoordinator.isCapturing.collectAsStateWithLifecycle()
    var cameraReady by remember { mutableStateOf(false) }
    var useBackCamera by remember { mutableStateOf(true) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val localCaptureCount by captureCoordinator.localCaptureCount.collectAsStateWithLifecycle()
    val lastLocalStatus by captureCoordinator.lastLocalStatus.collectAsStateWithLifecycle()
    var snapshot by remember { mutableStateOf(DetectionSnapshot()) }

    val currentIsMonitoring by rememberUpdatedState(isMonitoring)
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                hasCameraPermission = granted
                if (!granted && currentIsMonitoring) {
                    captureCoordinator.setMonitoring(false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            cameraError = null
            captureCoordinator.setMonitoring(true)
        } else {
            captureCoordinator.updateStatus("Camera permission denied.")
        }
    }

    val controller = remember { CameraController() }

    val analyzer = remember(controller, captureCoordinator) {
        lateinit var instance: PaperAnalyzer
        instance = PaperAnalyzer(
            settingsProvider = { settings },
            knownHashesProvider = { captureCoordinator.currentKnownHashes() },
            isMonitoringProvider = { captureCoordinator.isMonitoringActive() },
            isBusyCapturingProvider = { captureCoordinator.isCaptureBusy() },
            onStatusUpdate = { snap -> snapshot = snap },
            onAutoCaptureTriggeredWithToken = { snap, analyzerToken ->
                val offlineToken = captureCoordinator.beginCapture(
                    analyzerToken = analyzerToken,
                    onTimeout = { instance.completeCapture(analyzerToken) },
                )
                if (offlineToken == null) {
                    instance.completeCapture(analyzerToken)
                } else {
                    controller.capturePhoto(
                        onCaptured = { bitmap ->
                            CaptureHaptics.vibrateOnCapture(context)
                            captureCoordinator.completeWithBitmap(
                                token = offlineToken,
                                bitmap = bitmap,
                                snapshotHashHex = snap.currentHashHex,
                                sourceLabel = "Auto-capture",
                                onAnalyzerComplete = { instance.completeCapture(analyzerToken) },
                            )
                        },
                        onError = { err ->
                            captureCoordinator.failCapture(
                                token = offlineToken,
                                errorMessage = err,
                                onAnalyzerComplete = { instance.completeCapture(analyzerToken) },
                            )
                        }
                    )
                }
            },
            onPendingCaptureTimedOut = { timedOutAnalyzerToken ->
                captureCoordinator.onAnalyzerTimeout(timedOutAnalyzerToken)
            },
        )
        instance
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("offline_monitor_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to sign-in"
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Local Paper Monitor",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Offline mode • $localCaptureCount saved locally",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(50)
            ) {
                Text(
                    text = "NO CLOUD",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // Cloud configuration notice
        Surface(
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_cloud_error_banner")
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "$configurationMessage Cloud AI solving, Google Sign-In, and Firestore sync are disabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        // Live CameraX Viewfinder
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(22.dp)),
            color = OpticalNavy,
            shape = RoundedCornerShape(22.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (hasCameraPermission && isMonitoring && cameraError == null) {
                    CameraPreviewSurface(
                        modifier = Modifier.fillMaxSize(),
                        controller = controller,
                        analyzer = analyzer,
                        isActive = true,
                        useBackCamera = useBackCamera,
                        onCameraError = { err -> cameraError = err },
                        onCameraReady = { ready -> cameraReady = ready },
                    )
                    Surface(
                        color = OpticalNavy.copy(alpha = 0.82f),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp, start = 14.dp, end = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (snapshot.paperFound) ScannerTealBright else AmberFocus
                                    )
                            )
                            Text(
                                text = snapshot.statusMessage,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else if (!hasCameraPermission) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideocamOff,
                            contentDescription = null,
                            tint = ScannerTealBright,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Allow camera access to test local paper detection.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ScannerTealBright,
                                contentColor = OpticalNavy
                            )
                        ) {
                            Text("Allow Camera")
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DocumentScanner,
                            contentDescription = null,
                            tint = ScannerTealBright,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = cameraError ?: "Local monitor paused. Tap Start to test CameraX detection.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFCAD5E4),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Telemetry strip
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "FOCUS ${snapshot.sharpnessScore.toInt()}/${settings.focusThreshold.toInt()}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "STABILITY ${(snapshot.stabilityProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (snapshot.phase == DetectionPhase.DUPLICATE) "DUPLICATE" else snapshot.currentHashHex.take(6).ifBlank { "—" },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (snapshot.phase == DetectionPhase.DUPLICATE) AmberFocus else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LinearProgressIndicator(
                    progress = { snapshot.stabilityProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(50))
                )
                Text(
                    text = lastLocalStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    if (isMonitoring) {
                        captureCoordinator.setMonitoring(false)
                        analyzer.resetCycle()
                        snapshot = DetectionSnapshot(phase = DetectionPhase.STOPPED, statusMessage = "Monitor paused")
                    } else if (hasCameraPermission) {
                        cameraError = null
                        analyzer.resetCycle()
                        captureCoordinator.setMonitoring(true)
                    } else {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isMonitoring) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("offline_toggle_monitor_button")
            ) {
                Icon(
                    imageVector = if (isMonitoring) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (isMonitoring) "Stop Monitor" else "Start Monitor")
            }

            FilledTonalIconButton(
                onClick = {
                    if (isMonitoring && cameraReady && !captureCoordinator.isCaptureBusy()) {
                        val analyzerToken = analyzer.tryBeginCapture()
                        if (analyzerToken != null) {
                            val offlineToken = captureCoordinator.beginCapture(
                                analyzerToken = analyzerToken,
                                onTimeout = { analyzer.completeCapture(analyzerToken) },
                            )
                            if (offlineToken == null) {
                                analyzer.completeCapture(analyzerToken)
                            } else {
                                controller.capturePhoto(
                                    onCaptured = { bitmap ->
                                        captureCoordinator.completeWithBitmap(
                                            token = offlineToken,
                                            bitmap = bitmap,
                                            snapshotHashHex = null,
                                            sourceLabel = "Manual capture",
                                            onAnalyzerComplete = { analyzer.completeCapture(analyzerToken) },
                                        )
                                    },
                                    onError = { err ->
                                        captureCoordinator.failCapture(
                                            token = offlineToken,
                                            errorMessage = err,
                                            onAnalyzerComplete = { analyzer.completeCapture(analyzerToken) },
                                        )
                                    }
                                )
                            }
                        }
                    }
                },
                enabled = isMonitoring && cameraReady && !isCapturing,
                modifier = Modifier
                    .size(52.dp)
                    .testTag("offline_manual_capture_button")
            ) {
                if (isCapturing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = "Capture paper locally")
                }
            }

            FilledTonalIconButton(
                onClick = { useBackCamera = !useBackCamera },
                modifier = Modifier
                    .size(52.dp)
                    .testTag("offline_switch_camera_button")
            ) {
                Icon(Icons.Rounded.Cameraswitch, contentDescription = "Switch camera lens")
            }
        }
    }
}
