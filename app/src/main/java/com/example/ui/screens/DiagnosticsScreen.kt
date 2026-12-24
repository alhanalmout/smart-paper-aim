package com.example.ui.screens

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.data.UiState
import com.example.diagnostics.CheckStatus
import com.example.diagnostics.DiagnosticsHelper
import com.example.getAppCheckDebugToken
import com.example.getAppCheckDebugTokenSource
import com.example.isAppCheckDebugBuild
import com.example.viewmodel.SmartPaperViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

@Composable
fun DiagnosticsScreen(
    viewModel: SmartPaperViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val appCheckState by viewModel.appCheckDiagState.collectAsStateWithLifecycle()
    val firestoreState by viewModel.firestoreDiagState.collectAsStateWithLifecycle()
    val geminiState by viewModel.geminiDiagState.collectAsStateWithLifecycle()
    val detectionSnapshot by viewModel.detectionSnapshot.collectAsStateWithLifecycle()
    val prefs by viewModel.localPreferences.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val papersState by viewModel.papersState.collectAsStateWithLifecycle()
    val lastTrace by viewModel.lastPipelineTrace.collectAsStateWithLifecycle()
    val timingSummary = remember(lastTrace) { DiagnosticsHelper.buildLastSolveSummary(lastTrace) }

    val isDebugBuild = remember { isAppCheckDebugBuild() }
    val debugToken = remember(context) { getAppCheckDebugToken(context) }
    val debugTokenSource = remember { getAppCheckDebugTokenSource() }
    val appSha1 = remember(context) { DiagnosticsHelper.getAppSigningSha1(context) }
    val webClientConfigured = remember(context) { DiagnosticsHelper.isDefaultWebClientIdConfigured(context) }
    val databaseId = stringResource(R.string.firestore_database_id)

    val currentUser = Firebase.auth.currentUser
    val providers = currentUser?.providerData
        ?.map { it.providerId }
        ?.filter { it != "firebase" }
        ?.joinToString(", ")
        ?.ifBlank { "google.com" }
        ?: "None"

    val syncedPaperCount = (papersState as? UiState.Success)?.data?.size ?: 0
    val streamStatusText = when (val state = papersState) {
        is UiState.Success -> "Listening (${state.data.size} papers)"
        is UiState.Loading -> "Connecting…"
        is UiState.Error -> "Error: ${state.message}"
    }

    val isAnyRunning = appCheckState.status == CheckStatus.RUNNING ||
        firestoreState.status == CheckStatus.RUNNING ||
        geminiState.status == CheckStatus.RUNNING

    val cameraPipelineStatus = when {
        geminiState.sampleCameraResult?.paperFound == true -> CheckStatus.PASS
        detectionSnapshot.paperFound -> CheckStatus.PASS
        else -> CheckStatus.IDLE
    }
    val aiPipelineStatus = when {
        geminiState.status == CheckStatus.RUNNING || appCheckState.status == CheckStatus.RUNNING -> CheckStatus.RUNNING
        geminiState.status == CheckStatus.FAIL || appCheckState.status == CheckStatus.FAIL -> CheckStatus.FAIL
        geminiState.status == CheckStatus.PASS -> CheckStatus.PASS
        else -> CheckStatus.IDLE
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("diagnostics_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back"
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.diagnostics_title),
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isDebugBuild) "On-device Debug Build" else "Release Build",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Button(
                onClick = { viewModel.runAllDiagnostics() },
                enabled = !isAnyRunning,
                modifier = Modifier.testTag("diagnostics_run_all_button")
            ) {
                if (isAnyRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text("Run All")
            }
        }

        // Explicit pipeline separation banner (Camera vs AI)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Two Independent Pipelines",
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PipelineSummaryPill(
                        label = "Camera Detection",
                        icon = Icons.Rounded.DocumentScanner,
                        status = cameraPipelineStatus,
                        detail = if (cameraPipelineStatus == CheckStatus.PASS) "Offline OK" else "Run / Scan",
                        modifier = Modifier.weight(1f)
                    )
                    PipelineSummaryPill(
                        label = "AI Processing",
                        icon = Icons.Rounded.AutoAwesome,
                        status = aiPipelineStatus,
                        detail = when (aiPipelineStatus) {
                            CheckStatus.PASS -> "Cloud OK"
                            CheckStatus.FAIL -> "Check Error"
                            CheckStatus.RUNNING -> "Running…"
                            CheckStatus.IDLE -> "Not Tested"
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "Paper detection runs locally with zero internet or App Check. Gemini solving requires both valid App Check attestation and network access.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. Firebase App Check card
        DiagnosticsCard(
            title = "Firebase App Check",
            icon = Icons.Rounded.Security,
            status = appCheckState.status,
        ) {
            if (isDebugBuild) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "DEBUG TOKEN ($debugTokenSource)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = debugToken ?: "Not initialized",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        IconButton(
                            onClick = {
                                if (!debugToken.isNullOrBlank()) {
                                    clipboard.setText(AnnotatedString(debugToken))
                                    viewModel.emitMessage("App Check debug token copied.")
                                }
                            },
                            enabled = !debugToken.isNullOrBlank(),
                            modifier = Modifier.testTag("copy_appcheck_token_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy App Check debug token"
                            )
                        }
                    }
                }
                Text(
                    text = "Register once in Firebase Console → App Check → Apps → Manage debug tokens to test Gemini and Firestore on a sideloaded APK.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "Release build uses reCAPTCHA Enterprise attestation. Debug token is hidden in release APKs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = appCheckState.summary +
                    (appCheckState.expiresInMinutes?.let { " Expires in ~${it}m." }.orEmpty()) +
                    (appCheckState.latencyMs?.let { " (${it} ms)" }.orEmpty()),
                style = MaterialTheme.typography.bodySmall
            )
            if (appCheckState.errorDetail != null) {
                DiagErrorBox(errorDetail = appCheckState.errorDetail!!, hint = appCheckState.hint)
            }
            FilledTonalButton(
                onClick = { viewModel.runAppCheckTest() },
                enabled = appCheckState.status != CheckStatus.RUNNING,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("test_appcheck_button")
            ) {
                Text(if (appCheckState.status == CheckStatus.RUNNING) "Testing App Check…" else "Test App Check")
            }
        }

        // 2. Firebase Authentication card
        DiagnosticsCard(
            title = "Firebase Authentication",
            icon = Icons.Rounded.VerifiedUser,
            status = if (currentUser != null) CheckStatus.PASS else CheckStatus.FAIL,
        ) {
            DiagKeyValueRow(
                label = "Status",
                value = if (currentUser != null) "Signed in" else "Signed out"
            )
            DiagKeyValueRow(
                label = "User UID",
                value = currentUser?.uid ?: "Unavailable",
                monospace = true,
                copyTag = "copy_uid_button",
                copyContentDesc = "Copy User UID",
                onCopy = currentUser?.uid?.let { uid ->
                    {
                        clipboard.setText(AnnotatedString(uid))
                        viewModel.emitMessage("User UID copied.")
                    }
                }
            )
            DiagKeyValueRow(label = "Provider", value = providers)
            DiagKeyValueRow(
                label = "default_web_client_id",
                value = if (webClientConfigured) "Configured" else "Missing",
                valueColor = if (webClientConfigured) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            DiagKeyValueRow(
                label = "App Signing SHA-1",
                value = appSha1,
                monospace = true,
                copyTag = "copy_sha1_button",
                copyContentDesc = "Copy app signing SHA-1 fingerprint",
                onCopy = {
                    clipboard.setText(AnnotatedString(appSha1))
                    viewModel.emitMessage("App signing SHA-1 copied.")
                }
            )
        }

        // 3. Firestore Sync card
        DiagnosticsCard(
            title = "Cloud Firestore Sync",
            icon = Icons.Rounded.CloudDone,
            status = firestoreState.status,
        ) {
            DiagKeyValueRow(label = "Database ID", value = databaseId, monospace = true)
            DiagKeyValueRow(
                label = "Active Session",
                value = activeSessionId.ifBlank { "Initializing…" },
                monospace = true
            )
            DiagKeyValueRow(
                label = "Members / Papers",
                value = "${activeSession?.memberUids?.size ?: 0} accounts • $syncedPaperCount synced papers"
            )
            DiagKeyValueRow(label = "Realtime Listener", value = streamStatusText)
            Text(
                text = firestoreState.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (firestoreState.errorDetail != null) {
                DiagErrorBox(errorDetail = firestoreState.errorDetail!!)
            }
            FilledTonalButton(
                onClick = { viewModel.runFirestorePingTest() },
                enabled = firestoreState.status != CheckStatus.RUNNING,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("test_firestore_ping_button")
            ) {
                Text(if (firestoreState.status == CheckStatus.RUNNING) "Pinging Server…" else "Test Server Ping")
            }
        }

        // 4. Camera Detection Live Pipeline card
        DiagnosticsCard(
            title = "Live Camera Pipeline (Local)",
            icon = Icons.Rounded.DocumentScanner,
            status = if (detectionSnapshot.paperFound) CheckStatus.PASS else CheckStatus.IDLE,
        ) {
            DiagKeyValueRow(
                label = "Phase",
                value = detectionSnapshot.phase.name
            )
            DiagKeyValueRow(
                label = "Sharpness / Threshold",
                value = "${detectionSnapshot.sharpnessScore.toInt()} / ${prefs.detectionSettings.focusThreshold.toInt()}"
            )
            DiagKeyValueRow(
                label = "Stability / Latest dHash",
                value = "${(detectionSnapshot.stabilityProgress * 100).toInt()}% • ${detectionSnapshot.currentHashHex.ifBlank { "—" }}"
            )
        }

        // 5. Gemini AI & Sample Question Image Test card
        DiagnosticsCard(
            title = "Gemini AI & Sample Test",
            icon = Icons.Rounded.AutoAwesome,
            status = geminiState.status,
        ) {
            DiagKeyValueRow(
                label = "Models",
                value = "${DiagnosticsHelper.PRIMARY_MODEL_NAME} → ${DiagnosticsHelper.FALLBACK_MODEL_NAME}",
                monospace = true
            )
            Text(
                text = geminiState.summary,
                style = MaterialTheme.typography.bodySmall
            )

            Button(
                onClick = { viewModel.runGeminiSampleTest() },
                enabled = geminiState.status != CheckStatus.RUNNING,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("test_gemini_sample_button")
            ) {
                if (geminiState.status == CheckStatus.RUNNING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Testing Sample Worksheet…")
                } else {
                    Text("Test Sample Question Image")
                }
            }

            if (geminiState.sampleBitmap != null) {
                Image(
                    bitmap = geminiState.sampleBitmap!!.asImageBitmap(),
                    contentDescription = "Generated diagnostic worksheet sample image",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(12.dp))
                )
            }

            val sampleCam = geminiState.sampleCameraResult
            if (sampleCam != null) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sample Camera Check", style = MaterialTheme.typography.titleSmall)
                    DiagStatusBadge(
                        status = if (sampleCam.paperFound) CheckStatus.PASS else CheckStatus.FAIL,
                        overrideLabel = if (sampleCam.paperFound) "Paper Found" else "Not Detected"
                    )
                }
                Text(
                    text = "Sharpness: ${sampleCam.sharpnessScore.toInt()} • Edges: ${(sampleCam.edgeDensity * 100).toInt()}% • dHash: ${sampleCam.dHashHex.take(12)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val ai = geminiState.aiResult
            if (ai != null) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sample AI Output", style = MaterialTheme.typography.titleSmall)
                    DiagStatusBadge(status = CheckStatus.PASS, overrideLabel = ai.modelUsed)
                }
                DiagKeyValueRow(label = "Title", value = "${ai.title} (${ai.subject}, ${ai.language})")
                DiagKeyValueRow(label = "Q1", value = ai.firstQuestion)
                DiagKeyValueRow(
                    label = "Answer (${ai.stepCount} steps, ${ai.questionCount} questions)",
                    value = ai.firstAnswer,
                    valueColor = MaterialTheme.colorScheme.secondary
                )
            }

            if (geminiState.errorDetail != null) {
                HorizontalDivider()
                DiagErrorBox(errorDetail = geminiState.errorDetail!!, hint = geminiState.hint)
            }
        }

        // 6. Last Solve Timing card
        val timingCardStatus = when {
            !timingSummary.hasSolve -> CheckStatus.IDLE
            timingSummary.overallStatus == "SUCCEEDED" -> CheckStatus.PASS
            else -> CheckStatus.FAIL
        }
        DiagnosticsCard(
            title = "Last Solve Timing",
            icon = Icons.Rounded.Timer,
            status = timingCardStatus,
        ) {
            Text(
                text = "Latest capture/import solve only (excludes Sample Worksheet Test).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!timingSummary.hasSolve) {
                Text(
                    text = "No capture or import solve recorded yet in this session.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                val guidedDisplay = when (timingSummary.guidedGenerationStatus) {
                    "SKIPPED" -> "Skipped (${timingSummary.guidedTriggerReason})"
                    "UNAVAILABLE" -> "Unavailable"
                    "NOT_RECORDED" -> "Not recorded"
                    else -> "${DiagnosticsHelper.formatDurationMs(timingSummary.guidedGenerationMs)} (${timingSummary.guidedGenerationStatus})"
                }
                val firestoreDisplay = when (timingSummary.persistenceStatus) {
                    "Confirmed" -> "${DiagnosticsHelper.formatDurationMs(timingSummary.persistenceMs)} (Confirmed)"
                    "Not recorded" -> "Not recorded"
                    else -> "${DiagnosticsHelper.formatDurationMs(timingSummary.persistenceMs)} (${timingSummary.persistenceStatus})"
                }
                DiagKeyValueRow(
                    label = "Overall Status",
                    value = timingSummary.overallStatus,
                    valueColor = if (timingSummary.overallStatus == "SUCCEEDED") {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                DiagKeyValueRow(
                    label = "Total Pipeline Duration",
                    value = DiagnosticsHelper.formatDurationMs(timingSummary.totalDurationMs),
                    monospace = true
                )
                DiagKeyValueRow(
                    label = DiagnosticsHelper.INITIAL_SOLVE_STAGE_LABEL,
                    value = "${DiagnosticsHelper.formatDurationMs(timingSummary.initialSolveMs)} (${timingSummary.initialSolveStatus})",
                    monospace = true
                )
                DiagKeyValueRow(
                    label = "Guided Generation",
                    value = guidedDisplay,
                    monospace = true
                )
                DiagKeyValueRow(
                    label = "Firestore Save",
                    value = firestoreDisplay,
                    monospace = true
                )
                HorizontalDivider()
                val domainsText = timingSummary.primaryDomains.ifEmpty { listOf("none") }.joinToString(",")
                val toolsText = timingSummary.toolIdsUsed.ifEmpty { listOf("none") }.joinToString(",")
                Text(
                    text = "trace=${timingSummary.traceId} • calls=${timingSummary.geminiCallCount} • fallbacks=${timingSummary.fallbackUsedCount} • domains=$domainsText • tools=$toolsText • failedStage=${timingSummary.failedStage} • failureCategory=${timingSummary.failureCategory}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = {
                    val report = DiagnosticsHelper.formatDiagnosticTimingReport(
                        summary = timingSummary,
                        appVersionName = BuildConfig.VERSION_NAME,
                        appVersionCode = BuildConfig.VERSION_CODE,
                        androidApiLevel = Build.VERSION.SDK_INT,
                    )
                    clipboard.setText(AnnotatedString(report))
                    viewModel.emitMessage("Diagnostic timing report copied.")
                },
                enabled = timingSummary.hasSolve,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("copy_last_solve_report_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Copy Report")
            }
        }

        // Security note footer
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.diagnostics_security_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun PipelineSummaryPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    status: CheckStatus,
    detail: String,
    modifier: Modifier = Modifier,
) {
    val bg = when (status) {
        CheckStatus.PASS -> MaterialTheme.colorScheme.secondaryContainer
        CheckStatus.FAIL -> MaterialTheme.colorScheme.errorContainer
        CheckStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer
        CheckStatus.IDLE -> MaterialTheme.colorScheme.surface
    }
    val fg = when (status) {
        CheckStatus.PASS -> MaterialTheme.colorScheme.onSecondaryContainer
        CheckStatus.FAIL -> MaterialTheme.colorScheme.onErrorContainer
        CheckStatus.RUNNING -> MaterialTheme.colorScheme.onPrimaryContainer
        CheckStatus.IDLE -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = fg
                )
            }
        }
    }
}
