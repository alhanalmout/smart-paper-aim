package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.camera.CameraController
import com.example.camera.CameraPreviewSurface
import com.example.camera.CaptureHaptics
import com.example.camera.PaperAnalyzer
import com.example.data.CaptureSource
import com.example.data.DetectionPhase
import com.example.data.DetectionSnapshot
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.UiState
import com.example.ui.theme.AmberFocus
import com.example.ui.theme.OpticalNavy
import com.example.ui.theme.ScannerTealBright
import com.example.viewmodel.SmartPaperViewModel

@Composable
fun MonitorScreen(
    viewModel: SmartPaperViewModel,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isMonitoring by viewModel.isMonitoring.collectAsStateWithLifecycle()
    val isCapturing by viewModel.isCapturingPhoto.collectAsStateWithLifecycle()
    val snapshot by viewModel.detectionSnapshot.collectAsStateWithLifecycle()
    val prefs by viewModel.localPreferences.collectAsStateWithLifecycle()
    val knownHashes by viewModel.knownHashes.collectAsStateWithLifecycle()
    val solvingCount by viewModel.activeSolvingCount.collectAsStateWithLifecycle()
    val solvingProgress by viewModel.solvingProgress.collectAsStateWithLifecycle()
    val papersState by viewModel.papersState.collectAsStateWithLifecycle()
    val useBackCamera by viewModel.useBackCamera.collectAsStateWithLifecycle()
    val cameraError by viewModel.cameraError.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraReady by remember { mutableStateOf(false) }

    val currentIsMonitoring by androidx.compose.runtime.rememberUpdatedState(isMonitoring)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                hasCameraPermission = granted
                if (!granted && currentIsMonitoring) {
                    viewModel.stopMonitoring()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            viewModel.startMonitoring()
        } else {
            viewModel.emitMessage("Camera permission denied. You can still import photos.")
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importPhotoFromUri(uri)
        }
    }

    val controller = remember { CameraController() }

    val latestPapers = (papersState as? UiState.Success)?.data.orEmpty()
    val latestPaper = latestPapers.firstOrNull()

    // Analyzer reads ViewModel atomic/volatile state directly (independent of Compose recomposition).
    val analyzer = remember(controller, viewModel) {
        lateinit var instance: PaperAnalyzer
        instance = PaperAnalyzer(
            settingsProvider = { viewModel.currentDetectionSettings() },
            knownHashesProvider = { viewModel.currentKnownHashes() },
            isMonitoringProvider = { viewModel.isMonitoringActive() },
            isBusyCapturingProvider = { viewModel.isCaptureBusy() },
            onStatusUpdate = { snap -> viewModel.onDetectionUpdate(snap) },
            onAutoCaptureTriggeredWithToken = { snap, analyzerToken ->
                val vmToken = viewModel.beginCaptureAttempt(
                    source = CaptureSource.CAMERA_AUTO,
                    analyzerToken = analyzerToken,
                    onTimeout = { instance.completeCapture(analyzerToken) },
                )
                if (vmToken == null) {
                    instance.completeCapture(analyzerToken)
                } else {
                    controller.capturePhoto(
                        onCaptured = { bitmap ->
                            CaptureHaptics.vibrateOnCapture(context)
                            viewModel.processCapturedBitmap(
                                bitmap = bitmap,
                                source = CaptureSource.CAMERA_AUTO,
                                snapshotHashHex = snap.currentHashHex,
                                snapshotSharpness = snap.sharpnessScore,
                                captureToken = vmToken,
                                onComplete = { instance.completeCapture(analyzerToken) },
                            )
                        },
                        onError = { err ->
                            instance.completeCapture(analyzerToken)
                            viewModel.failCaptureAttempt(vmToken, err)
                        }
                    )
                }
            },
            onPendingCaptureTimedOut = { timedOutAnalyzerToken ->
                viewModel.onAnalyzerCaptureTimeout(timedOutAnalyzerToken)
            },
        )
        instance
    }

    val startOrRequestCamera = {
        if (hasCameraPermission) {
            analyzer.resetCycle()
            viewModel.startMonitoring()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val triggerManualCapture = {
        if (!isMonitoring || !cameraReady) {
            viewModel.emitMessage("Start monitoring first to capture from the live camera.")
        } else if (!viewModel.isCaptureBusy()) {
            val analyzerToken = analyzer.tryBeginCapture()
            if (analyzerToken != null) {
                val vmToken = viewModel.beginCaptureAttempt(
                    source = CaptureSource.CAMERA_MANUAL,
                    analyzerToken = analyzerToken,
                    onTimeout = { analyzer.completeCapture(analyzerToken) },
                )
                if (vmToken == null) {
                    analyzer.completeCapture(analyzerToken)
                } else {
                    controller.capturePhoto(
                        onCaptured = { bitmap ->
                            CaptureHaptics.vibrateOnCapture(context)
                            viewModel.processCapturedBitmap(
                                bitmap = bitmap,
                                source = CaptureSource.CAMERA_MANUAL,
                                captureToken = vmToken,
                                onComplete = { analyzer.completeCapture(analyzerToken) },
                            )
                        },
                        onError = { err ->
                            analyzer.completeCapture(analyzerToken)
                            viewModel.failCaptureAttempt(vmToken, err)
                        }
                    )
                }
            }
        }
    }

    val pickPhotoAction = {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        val isWideTablet = maxWidth >= 760.dp

        if (isWideTablet) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1.35f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MonitorTopHeader(
                        sessionId = activeSession?.id.orEmpty(),
                        solvingCount = solvingCount,
                        isMonitoring = isMonitoring,
                        onOpenDiagnostics = onOpenDiagnostics
                    )
                    ViewfinderCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        controller = controller,
                        analyzer = analyzer,
                        hasCameraPermission = hasCameraPermission,
                        isMonitoring = isMonitoring,
                        useBackCamera = useBackCamera,
                        snapshot = snapshot,
                        cameraError = cameraError,
                        onCameraError = viewModel::onCameraError,
                        onCameraReady = { ready -> cameraReady = ready },
                        onRequestPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                        onStartMonitoring = startOrRequestCamera,
                    )
                    TelemetryStrip(
                        snapshot = snapshot,
                        focusThreshold = prefs.detectionSettings.focusThreshold,
                    )
                    MonitorControlsBar(
                        isMonitoring = isMonitoring,
                        isCapturing = isCapturing,
                        cameraReady = cameraReady,
                        onToggleMonitoring = {
                            if (isMonitoring) {
                                viewModel.stopMonitoring()
                                analyzer.resetCycle()
                            } else {
                                startOrRequestCamera()
                            }
                        },
                        onCaptureNow = triggerManualCapture,
                        onPickPhoto = pickPhotoAction,
                        onSwitchCamera = viewModel::toggleCameraFacing,
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SolvingStatusBanner(
                        solvingCount = solvingCount,
                        solvingProgress = solvingProgress
                    )
                    LatestCapturePreviewCard(
                        paper = latestPaper,
                        totalCaptured = latestPapers.size,
                        onOpenResult = { paper -> viewModel.openPaperResult(paper.id) }
                    )
                    ForegroundNoticeCard()
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MonitorTopHeader(
                    sessionId = activeSession?.id.orEmpty(),
                    solvingCount = solvingCount,
                    isMonitoring = isMonitoring,
                    onOpenDiagnostics = onOpenDiagnostics
                )
                SolvingStatusBanner(
                    solvingCount = solvingCount,
                    solvingProgress = solvingProgress
                )
                ViewfinderCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    controller = controller,
                    analyzer = analyzer,
                    hasCameraPermission = hasCameraPermission,
                    isMonitoring = isMonitoring,
                    useBackCamera = useBackCamera,
                    snapshot = snapshot,
                    cameraError = cameraError,
                    onCameraError = viewModel::onCameraError,
                    onCameraReady = { ready -> cameraReady = ready },
                    onRequestPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                    onStartMonitoring = startOrRequestCamera,
                )
                TelemetryStrip(
                    snapshot = snapshot,
                    focusThreshold = prefs.detectionSettings.focusThreshold,
                )
                MonitorControlsBar(
                    isMonitoring = isMonitoring,
                    isCapturing = isCapturing,
                    cameraReady = cameraReady,
                    onToggleMonitoring = {
                        if (isMonitoring) {
                            viewModel.stopMonitoring()
                            analyzer.resetCycle()
                        } else {
                            startOrRequestCamera()
                        }
                    },
                    onCaptureNow = triggerManualCapture,
                    onPickPhoto = pickPhotoAction,
                    onSwitchCamera = viewModel::toggleCameraFacing,
                )
                if (latestPaper != null) {
                    CompactLatestBanner(
                        paper = latestPaper,
                        onClick = { viewModel.openPaperResult(latestPaper.id) }
                    )
                } else {
                    ForegroundNoticeCard()
                }
            }
        }
    }
}

@Composable
private fun MonitorTopHeader(
    sessionId: String,
    solvingCount: Int,
    isMonitoring: Boolean,
    onOpenDiagnostics: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Paper Monitor",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = if (sessionId.isNotBlank()) "SESSION $sessionId" else "Connecting session…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Surface(
                color = when {
                    solvingCount > 0 -> MaterialTheme.colorScheme.primaryContainer
                    isMonitoring -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(50)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    solvingCount > 0 -> MaterialTheme.colorScheme.primary
                                    isMonitoring -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            )
                    )
                    Text(
                        text = when {
                            solvingCount > 0 -> "SOLVING ($solvingCount)"
                            isMonitoring -> "LIVE SCAN"
                            else -> "PAUSED"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            solvingCount > 0 -> MaterialTheme.colorScheme.onPrimaryContainer
                            isMonitoring -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
            IconButton(
                onClick = onOpenDiagnostics,
                modifier = Modifier.testTag("open_diagnostics_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.BugReport,
                    contentDescription = "Open Debug Diagnostics",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ViewfinderCard(
    modifier: Modifier,
    controller: CameraController,
    analyzer: PaperAnalyzer,
    hasCameraPermission: Boolean,
    isMonitoring: Boolean,
    useBackCamera: Boolean,
    snapshot: DetectionSnapshot,
    cameraError: String?,
    onCameraError: (String) -> Unit,
    onCameraReady: (Boolean) -> Unit,
    onRequestPermission: () -> Unit,
    onStartMonitoring: () -> Unit,
) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(24.dp)),
        color = OpticalNavy,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 2.dp
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (hasCameraPermission && isMonitoring && cameraError == null) {
                CameraPreviewSurface(
                    modifier = Modifier.fillMaxSize(),
                    controller = controller,
                    analyzer = analyzer,
                    isActive = true,
                    useBackCamera = useBackCamera,
                    onCameraError = onCameraError,
                    onCameraReady = onCameraReady,
                )

                DetectionOverlayCanvas(
                    snapshot = snapshot,
                    modifier = Modifier.fillMaxSize()
                )

                // Top status pill over live viewfinder
                Surface(
                    color = OpticalNavy.copy(alpha = 0.80f),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 14.dp, start = 16.dp, end = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val indicatorColor = phaseAccentColor(snapshot.phase)
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(indicatorColor)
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
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideocamOff,
                        contentDescription = null,
                        tint = ScannerTealBright,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.permission_camera_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.permission_camera_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFBAC8DC),
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = onRequestPermission,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScannerTealBright,
                            contentColor = OpticalNavy
                        ),
                        modifier = Modifier.testTag("grant_camera_permission_button")
                    ) {
                        Text(stringResource(R.string.permission_camera_grant))
                    }
                }
            } else if (cameraError != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = AmberFocus,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = cameraError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFFDE68A),
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    FilledTonalButton(onClick = onStartMonitoring) {
                        Text("Retry Camera")
                    }
                }
            } else {
                // Monitoring paused: camera is explicitly OFF until user taps Start.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        color = ScannerTealBright.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.size(68.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.DocumentScanner,
                                contentDescription = null,
                                tint = ScannerTealBright,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.monitor_stopped_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.monitor_stopped_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFBAC8DC),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun DetectionOverlayCanvas(
    snapshot: DetectionSnapshot,
    modifier: Modifier = Modifier,
) {
    val accent by animateColorAsState(
        targetValue = phaseAccentColor(snapshot.phase),
        animationSpec = tween(220),
        label = "bracket_color"
    )
    val leftAnim by animateFloatAsState(snapshot.paperBounds?.left ?: 0.12f, tween(180), label = "l")
    val topAnim by animateFloatAsState(snapshot.paperBounds?.top ?: 0.12f, tween(180), label = "t")
    val rightAnim by animateFloatAsState(snapshot.paperBounds?.right ?: 0.88f, tween(180), label = "r")
    val bottomAnim by animateFloatAsState(snapshot.paperBounds?.bottom ?: 0.88f, tween(180), label = "b")

    Canvas(modifier = modifier) {
        val x0 = leftAnim * size.width
        val y0 = topAnim * size.height
        val x1 = rightAnim * size.width
        val y1 = bottomAnim * size.height
        val w = (x1 - x0).coerceAtLeast(40f)
        val h = (y1 - y0).coerceAtLeast(40f)

        // Subtle tinted fill when paper is locked/detected
        if (snapshot.paperFound) {
            drawRect(
                color = accent.copy(alpha = 0.08f),
                topLeft = Offset(x0, y0),
                size = Size(w, h)
            )
        }

        val strokeWidth = if (snapshot.paperFound) 4.5.dp.toPx() else 2.5.dp.toPx()
        val cornerLen = (minOf(w, h) * 0.16f).coerceIn(24.dp.toPx(), 64.dp.toPx())

        val corners = listOf(
            // Top-left
            Triple(Offset(x0, y0), Offset(x0 + cornerLen, y0), Offset(x0, y0 + cornerLen)),
            // Top-right
            Triple(Offset(x1, y0), Offset(x1 - cornerLen, y0), Offset(x1, y0 + cornerLen)),
            // Bottom-left
            Triple(Offset(x0, y1), Offset(x0 + cornerLen, y1), Offset(x0, y1 - cornerLen)),
            // Bottom-right
            Triple(Offset(x1, y1), Offset(x1 - cornerLen, y1), Offset(x1, y1 - cornerLen)),
        )
        corners.forEach { (origin, hEnd, vEnd) ->
            drawLine(accent, origin, hEnd, strokeWidth, StrokeCap.Round)
            drawLine(accent, origin, vEnd, strokeWidth, StrokeCap.Round)
        }

        // Thin hairline guide
        drawRect(
            color = accent.copy(alpha = if (snapshot.paperFound) 0.35f else 0.16f),
            topLeft = Offset(x0, y0),
            size = Size(w, h),
            style = Stroke(width = 1.dp.toPx())
        )
    }
}

private fun phaseAccentColor(phase: DetectionPhase): Color = when (phase) {
    DetectionPhase.STABILIZING,
    DetectionPhase.READY_TO_CAPTURE,
    DetectionPhase.CAPTURING -> ScannerTealBright
    DetectionPhase.LOW_FOCUS,
    DetectionPhase.DUPLICATE -> Color(0xFFFBBF24)
    DetectionPhase.COOLDOWN -> Color(0xFF93C5FD)
    DetectionPhase.SEARCHING -> Color.White.copy(alpha = 0.78f)
    DetectionPhase.STOPPED -> Color.White.copy(alpha = 0.45f)
}

@Composable
private fun TelemetryStrip(
    snapshot: DetectionSnapshot,
    focusThreshold: Double,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TelemetryMetric(
                    label = "FOCUS",
                    value = "${snapshot.sharpnessScore.toInt()} / ${focusThreshold.toInt()}",
                    highlight = if (snapshot.focusMet) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                TelemetryMetric(
                    label = "STABILITY",
                    value = "${(snapshot.stabilityProgress * 100).toInt()}%",
                    highlight = if (snapshot.stabilityProgress >= 0.6f) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                TelemetryMetric(
                    label = "HASH",
                    value = when {
                        snapshot.phase == DetectionPhase.DUPLICATE && snapshot.closestHammingDistance != null ->
                            "DUP d=${snapshot.closestHammingDistance}"
                        snapshot.currentHashHex.isNotBlank() -> snapshot.currentHashHex.take(6)
                        else -> "—"
                    },
                    highlight = if (snapshot.phase == DetectionPhase.DUPLICATE) AmberFocus else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LinearProgressIndicator(
                progress = { snapshot.stabilityProgress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50)),
                color = when (snapshot.phase) {
                    DetectionPhase.DUPLICATE, DetectionPhase.LOW_FOCUS -> AmberFocus
                    else -> MaterialTheme.colorScheme.secondary
                },
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
    }
}

@Composable
private fun TelemetryMetric(
    label: String,
    value: String,
    highlight: Color,
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = highlight,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun MonitorControlsBar(
    isMonitoring: Boolean,
    isCapturing: Boolean,
    cameraReady: Boolean,
    onToggleMonitoring: () -> Unit,
    onCaptureNow: () -> Unit,
    onPickPhoto: () -> Unit,
    onSwitchCamera: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onToggleMonitoring,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isMonitoring) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                contentColor = if (isMonitoring) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .testTag(if (isMonitoring) "stop_monitoring_button" else "start_monitoring_button")
        ) {
            Icon(
                imageVector = if (isMonitoring) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isMonitoring) stringResource(R.string.monitor_stop) else stringResource(R.string.monitor_start),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        FilledTonalIconButton(
            onClick = onCaptureNow,
            enabled = isMonitoring && cameraReady && !isCapturing,
            modifier = Modifier
                .size(52.dp)
                .testTag("manual_capture_button")
        ) {
            if (isCapturing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = stringResource(R.string.monitor_capture)
                )
            }
        }

        FilledTonalIconButton(
            onClick = onPickPhoto,
            enabled = !isCapturing,
            modifier = Modifier
                .size(52.dp)
                .testTag("import_photo_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = stringResource(R.string.permission_pick_photo)
            )
        }

        FilledTonalIconButton(
            onClick = onSwitchCamera,
            modifier = Modifier
                .size(52.dp)
                .testTag("switch_camera_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.Cameraswitch,
                contentDescription = "Switch camera lens"
            )
        }
    }
}

@Composable
private fun SolvingStatusBanner(
    solvingCount: Int,
    solvingProgress: String?,
) {
    AnimatedVisibility(visible = solvingCount > 0) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Solving ($solvingCount active)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = solvingProgress ?: "Analyzing worksheet image…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun LatestCapturePreviewCard(
    paper: PaperCapture?,
    totalCaptured: Int,
    onOpenResult: (PaperCapture) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Latest Capture",
                    style = MaterialTheme.typography.titleMedium
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "$totalCaptured TOTAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (paper == null) {
                Text(
                    text = "No worksheets captured in this session yet. Start monitoring to auto-detect sharp, stable pages or import a photo.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = paper.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip(status = PaperStatus.fromRaw(paper.status))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = paper.subject,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                val firstQ = paper.questions.firstOrNull()
                if (firstQ != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = firstQ.number,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = firstQ.finalAnswer,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Button(
                    onClick = { onOpenResult(paper) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Open Full Solution")
                }
            }
        }
    }
}

@Composable
private fun CompactLatestBanner(
    paper: PaperCapture,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("latest_capture_banner")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val status = PaperStatus.fromRaw(paper.status)
            Icon(
                imageVector = when (status) {
                    PaperStatus.SOLVED -> Icons.Rounded.CheckCircle
                    PaperStatus.SOLVING -> Icons.Rounded.AutoAwesome
                    PaperStatus.FAILED -> Icons.Rounded.ErrorOutline
                },
                contentDescription = null,
                tint = when (status) {
                    PaperStatus.SOLVED -> MaterialTheme.colorScheme.secondary
                    PaperStatus.SOLVING -> MaterialTheme.colorScheme.primary
                    PaperStatus.FAILED -> MaterialTheme.colorScheme.error
                },
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = paper.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Fingerprint,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "${paper.subject} • ${paper.questions.size} Q • ${paper.imageHash.take(6)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = "View",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ForegroundNoticeCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = stringResource(R.string.monitor_foreground_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun StatusChip(status: PaperStatus) {
    val bg = when (status) {
        PaperStatus.SOLVED -> MaterialTheme.colorScheme.secondaryContainer
        PaperStatus.SOLVING -> MaterialTheme.colorScheme.primaryContainer
        PaperStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
    }
    val fg = when (status) {
        PaperStatus.SOLVED -> MaterialTheme.colorScheme.onSecondaryContainer
        PaperStatus.SOLVING -> MaterialTheme.colorScheme.onPrimaryContainer
        PaperStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(
            text = status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
