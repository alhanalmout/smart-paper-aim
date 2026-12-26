package com.example.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auth.signOutUser
import com.example.cloud.DriveAuthResult
import com.example.cloud.DriveUploadStatus
import com.example.cloud.GoogleDriveImageUploader
import com.example.data.PreferredLanguage
import com.example.data.UiState
import com.example.viewmodel.SmartPaperViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

@Composable
fun SessionSettingsScreen(
    viewModel: SmartPaperViewModel,
    onOpenDiagnostics: () -> Unit = {},
    onRequestSignIn: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val sessionsState by viewModel.sessionsState.collectAsStateWithLifecycle()
    val prefs by viewModel.localPreferences.collectAsStateWithLifecycle()
    val driveUploadStatus by viewModel.driveUploadStatus.collectAsStateWithLifecycle()

    val currentUser = Firebase.auth.currentUser
    val sessions = (sessionsState as? UiState.Success)?.data.orEmpty()

    var showCreateDialog by remember { mutableStateOf(false) }
    var showJoinDialog by remember { mutableStateOf(false) }
    var editingLabel by remember(prefs.deviceLabel) { mutableStateOf(prefs.deviceLabel) }
    var isAuthorizingDrive by remember { mutableStateOf(false) }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        isAuthorizingDrive = false
        if (activityResult.resultCode == Activity.RESULT_OK) {
            when (val parsed = GoogleDriveImageUploader.parseAuthorizationResult(context, activityResult.data)) {
                is DriveAuthResult.Authorized -> {
                    viewModel.onDriveAuthorized(currentUser?.email.orEmpty())
                }
                is DriveAuthResult.Failed -> viewModel.setDriveAuthError(parsed.message)
                is DriveAuthResult.NeedsConsent -> viewModel.setDriveAuthError("Additional consent required.")
            }
        } else {
            viewModel.emitMessage("Google Drive connection cancelled.")
        }
    }

    val connectDrive: () -> Unit = {
        if (!isAuthorizingDrive) {
            isAuthorizingDrive = true
            scope.launch {
                when (val auth = GoogleDriveImageUploader.authorize(context)) {
                    is DriveAuthResult.Authorized -> {
                        isAuthorizingDrive = false
                        viewModel.onDriveAuthorized(currentUser?.email.orEmpty())
                    }
                    is DriveAuthResult.NeedsConsent -> {
                        try {
                            driveAuthLauncher.launch(
                                IntentSenderRequest.Builder(auth.pendingIntent.intentSender).build()
                            )
                        } catch (e: Exception) {
                            isAuthorizingDrive = false
                            viewModel.setDriveAuthError(
                                e.localizedMessage ?: "Unable to open Google Drive consent screen."
                            )
                        }
                    }
                    is DriveAuthResult.Failed -> {
                        isAuthorizingDrive = false
                        viewModel.setDriveAuthError(auth.message)
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = stringResource(R.string.session_title),
            style = MaterialTheme.typography.headlineMedium
        )

        // Active Shared Session Hero Card
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Shared Session Sync",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = if (activeSession != null) "LIVE" else "SYNCING",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                if (activeSession != null) {
                    val session = activeSession!!
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "SESSION ID  •  PIN ${session.joinPin}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = session.id,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${session.name} • ${session.memberUids.size}/10 accounts • ${session.paperCount} papers",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = {
                                    clipboard.setText(
                                        AnnotatedString("Session ID: ${session.id}\nJoin PIN: ${session.joinPin}")
                                    )
                                    viewModel.emitMessage("Copied Session ID and PIN.")
                                },
                                modifier = Modifier.testTag("copy_session_code_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy Session ID and PIN"
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "Sign in with the same Google account on both Galaxy Tab A7 and Galaxy A11 to sync automatically, or share the Session ID + Join PIN with another account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("new_session_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.session_create))
                    }
                    FilledTonalButton(
                        onClick = { showJoinDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("join_session_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GroupAdd,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.session_join))
                    }
                }
            }
        }

        // Google Drive Image-Only Cloud Backup Card
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("google_drive_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (prefs.driveLinked) Icons.Rounded.CloudDone else Icons.Rounded.CloudUpload,
                            contentDescription = null,
                            tint = if (prefs.driveLinked) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.drive_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    val badgeLabel = when {
                        driveUploadStatus is DriveUploadStatus.Uploading -> stringResource(R.string.drive_status_uploading)
                        driveUploadStatus is DriveUploadStatus.NeedsReauth -> stringResource(R.string.drive_status_reauth)
                        prefs.driveLinked -> stringResource(R.string.drive_status_connected)
                        else -> stringResource(R.string.drive_status_disconnected)
                    }
                    val badgeBg = when {
                        driveUploadStatus is DriveUploadStatus.NeedsReauth -> MaterialTheme.colorScheme.errorContainer
                        prefs.driveLinked -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val badgeFg = when {
                        driveUploadStatus is DriveUploadStatus.NeedsReauth -> MaterialTheme.colorScheme.onErrorContainer
                        prefs.driveLinked -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(color = badgeBg, shape = RoundedCornerShape(50)) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeFg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.drive_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (prefs.driveLinked) {
                    if (prefs.driveAccountEmail.isNotBlank()) {
                        Text(
                            text = "Account: ${prefs.driveAccountEmail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.drive_auto_upload_label),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = prefs.driveAutoUploadEnabled,
                            onCheckedChange = { viewModel.setDriveAutoUploadEnabled(it) },
                            modifier = Modifier.testTag("drive_auto_upload_switch")
                        )
                    }
                }

                when (val status = driveUploadStatus) {
                    is DriveUploadStatus.Uploading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Uploading ${status.fileName}…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    is DriveUploadStatus.Success -> {
                        Text(
                            text = "Last uploaded: ${status.fileName} (folder: ${GoogleDriveImageUploader.DRIVE_FOLDER_NAME})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    is DriveUploadStatus.NeedsReauth -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    is DriveUploadStatus.Error -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    DriveUploadStatus.Idle -> Unit
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!prefs.driveLinked || driveUploadStatus is DriveUploadStatus.NeedsReauth) {
                        Button(
                            onClick = connectDrive,
                            enabled = !isAuthorizingDrive,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("drive_connect_button")
                        ) {
                            if (isAuthorizingDrive) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                text = if (prefs.driveLinked) {
                                    stringResource(R.string.drive_reconnect)
                                } else {
                                    stringResource(R.string.drive_connect)
                                }
                            )
                        }
                    }
                    if (prefs.driveLinked) {
                        OutlinedButton(
                            onClick = { viewModel.disconnectDrive() },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("drive_disconnect_button")
                        ) {
                            Text(stringResource(R.string.drive_disconnect))
                        }
                    }
                }
            }
        }

        // Session Switcher
        if (sessions.size > 1 || (activeSession != null && activeSession!!.ownerUid != viewModel.currentUserId)) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Your Sessions", style = MaterialTheme.typography.titleMedium)
                    sessions.forEach { session ->
                        val isCurrent = session.id == activeSession?.id
                        Surface(
                            onClick = { viewModel.selectSession(session.id) },
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = "${session.name} (${session.id})",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "${session.paperCount} papers • ${session.memberUids.size} accounts",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Active session",
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }

                    if (activeSession != null && activeSession!!.ownerUid != viewModel.currentUserId) {
                        OutlinedButton(
                            onClick = { viewModel.leaveCurrentSession() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Leave Active Session")
                        }
                    }
                }
            }
        }

        // Device Label & AI Answer Language
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Device & Language", style = MaterialTheme.typography.titleMedium)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = editingLabel,
                        onValueChange = { editingLabel = it.take(40) },
                        label = { Text("Device label") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_label_input")
                    )
                    FilledTonalButton(
                        onClick = { viewModel.updateDeviceLabel(editingLabel) },
                        modifier = Modifier.height(52.dp)
                    ) {
                        Text("Save")
                    }
                }

                Text(
                    text = "AI Answer Language",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    PreferredLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = prefs.preferredLanguage == lang,
                            onClick = { viewModel.updatePreferredLanguage(lang) },
                            label = { Text(lang.label) },
                            modifier = Modifier.testTag("lang_chip_${lang.code.lowercase()}")
                        )
                    }
                }
            }
        }

        // Paper Detection Thresholds
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            val detection = prefs.detectionSettings
            var focusSlider by remember(detection.focusThreshold) {
                mutableFloatStateOf(detection.focusThreshold.toFloat())
            }
            var stabilitySlider by remember(detection.stabilityFramesRequired) {
                mutableFloatStateOf(detection.stabilityFramesRequired.toFloat())
            }
            var dupSlider by remember(detection.duplicateHammingThreshold) {
                mutableFloatStateOf(detection.duplicateHammingThreshold.toFloat())
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text("Detection Tuning", style = MaterialTheme.typography.titleMedium)
                }

                Text(
                    text = "Minimum sharpness (Laplacian): ${focusSlider.roundToInt()}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = focusSlider,
                    onValueChange = { focusSlider = it },
                    onValueChangeFinished = {
                        viewModel.updateDetectionSettings(
                            detection.copy(focusThreshold = focusSlider.toDouble())
                        )
                    },
                    valueRange = 35f..220f
                )

                Text(
                    text = "Stability hold frames: ${stabilitySlider.roundToInt()}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = stabilitySlider,
                    onValueChange = { stabilitySlider = it },
                    onValueChangeFinished = {
                        viewModel.updateDetectionSettings(
                            detection.copy(stabilityFramesRequired = stabilitySlider.roundToInt())
                        )
                    },
                    valueRange = 2f..10f,
                    steps = 7
                )

                Text(
                    text = "Duplicate hash threshold (Hamming ≤ ${dupSlider.roundToInt()}/64)",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = dupSlider,
                    onValueChange = { dupSlider = it },
                    onValueChangeFinished = {
                        viewModel.updateDetectionSettings(
                            detection.copy(duplicateHammingThreshold = dupSlider.roundToInt())
                        )
                    },
                    valueRange = 3f..16f,
                    steps = 12
                )
            }
        }

        // AI Engine Info (Keyless Firebase AI Logic)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.session_ai_info_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.session_ai_info_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // On-Device Debug Diagnostics Entry Card
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.diagnostics_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.diagnostics_entry_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                FilledTonalButton(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_open_diagnostics_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.diagnostics_open))
                }
            }
        }

        // Account & Sign Out / Sign In
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (viewModel.isLocalMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.local_mode_account_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.local_mode_account_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            viewModel.stopMonitoring()
                            onRequestSignIn()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("session_sign_in_button")
                    ) {
                        Text(stringResource(R.string.auth_sign_in_google))
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentUser?.displayName ?: "Signed-in Account",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = currentUser?.email ?: viewModel.currentUserId,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.stopMonitoring()
                            signOutUser(credentialManager, scope)
                        },
                        modifier = Modifier.testTag("sign_out_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.session_sign_out))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showCreateDialog) {
        CreateSessionDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { id, name, pin ->
                showCreateDialog = false
                viewModel.createSession(id, name, pin)
            }
        )
    }

    if (showJoinDialog) {
        JoinSessionDialog(
            onDismiss = { showJoinDialog = false },
            onJoin = { id, pin ->
                showJoinDialog = false
                viewModel.joinSession(id, pin)
            }
        )
    }
}

@Composable
private fun CreateSessionDialog(
    onDismiss: () -> Unit,
    onCreate: (id: String, name: String, pin: String) -> Unit,
) {
    val suggestedId = remember { "LAB-${Random.nextInt(1000, 9999)}" }
    val suggestedPin = remember { Random.nextInt(1000, 9999).toString() }
    var sessionId by remember { mutableStateOf(suggestedId) }
    var sessionName by remember { mutableStateOf("Study Desk") }
    var joinPin by remember { mutableStateOf(suggestedPin) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Shared Session") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = sessionId,
                    onValueChange = { sessionId = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' }.take(32) },
                    label = { Text("Session ID (4-32 chars)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = sessionName,
                    onValueChange = { sessionName = it.take(60) },
                    label = { Text("Session Name") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = joinPin,
                    onValueChange = { joinPin = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(8) },
                    label = { Text("Join PIN (4-8 chars)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(sessionId, sessionName, joinPin) },
                enabled = sessionId.length >= 4 && joinPin.length >= 4
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun JoinSessionDialog(
    onDismiss: () -> Unit,
    onJoin: (id: String, pin: String) -> Unit,
) {
    var sessionId by remember { mutableStateOf("") }
    var joinPin by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join Shared Session") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter the Session ID from your other device. Leave Join PIN blank only if both devices use the same Google account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = sessionId,
                    onValueChange = { sessionId = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' }.take(32) },
                    label = { Text("Session ID") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = joinPin,
                    onValueChange = { joinPin = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(8) },
                    label = { Text("Join PIN (4-8 chars)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onJoin(sessionId, joinPin) },
                enabled = sessionId.length >= 4
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
