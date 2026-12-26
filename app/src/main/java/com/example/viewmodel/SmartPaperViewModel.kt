package com.example.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiPaperSolver
import com.example.camera.PaperImageProcessor
import com.example.cloud.DriveAuthResult
import com.example.cloud.DriveImageUploaderGateway
import com.example.cloud.DriveUploadResult
import com.example.cloud.DriveUploadStatus
import com.example.cloud.GoogleDriveImageUploader
import com.example.data.CaptureSource
import com.example.data.DetectionPhase
import com.example.data.DetectionSettings
import com.example.data.DetectionSnapshot
import com.example.data.LocalAppPreferences
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.PreferencesRepository
import com.example.data.PreferredLanguage
import com.example.data.SmartPaperRepository
import com.example.data.SolvedQuestion
import com.example.data.StudySession
import com.example.data.UiState
import com.example.data.UserSettings
import com.example.diagnostics.AppCheckDiagState
import com.example.diagnostics.CheckStatus
import com.example.diagnostics.DiagnosticsHelper
import com.example.diagnostics.FirestoreDiagState
import com.example.diagnostics.GeminiDiagState
import com.example.diagnostics.SampleAiParsedResult
import com.example.diagnostics.SampleCameraCheckResult
import com.example.pipeline.PaperSolverGateway
import com.example.pipeline.PipelineMetadataSerializer
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageRecord
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.PipelineTrace
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.presentation.PresentationContext
import com.example.ui.solution.ParsedSolution
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

private const val TAG = "SmartPaperVM"
private const val STOP_TIMEOUT_MS = 5000L
private const val MAX_CACHED_CONTEXT_PAPERS = 20
internal const val DEFAULT_CAPTURE_TIMEOUT_MS = 10_000L

internal data class PendingCaptureAttempt(
    val token: Long,
    val source: CaptureSource,
    val analyzerToken: Long? = null,
)

enum class AppTab(val label: String) {
    MONITOR("Monitor"),
    RESULTS("Results"),
    HISTORY("History"),
    SESSION("Session")
}

@OptIn(ExperimentalCoroutinesApi::class)
class SmartPaperViewModel(
    private val repository: SmartPaperRepository,
    private val preferences: PreferencesRepository,
    private val solver: PaperSolverGateway,
    private val appContext: Context,
    val currentUserId: String,
    private val pipelineCoordinator: SmartPaperPipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val captureTimeoutMs: Long = DEFAULT_CAPTURE_TIMEOUT_MS,
    val isLocalMode: Boolean = false,
    private val driveImageUploader: DriveImageUploaderGateway = GoogleDriveImageUploader,
) : ViewModel() {

    constructor(
        repository: SmartPaperRepository,
        preferences: PreferencesRepository,
        solver: GeminiPaperSolver,
        appContext: Context,
        currentUserId: String,
    ) : this(
        repository = repository,
        preferences = preferences,
        solver = solver as PaperSolverGateway,
        appContext = appContext,
        currentUserId = currentUserId,
        pipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
    )

    private val _selectedTab = MutableStateFlow(AppTab.MONITOR)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring.asStateFlow()

    private val _isCapturingPhoto = MutableStateFlow(false)
    val isCapturingPhoto: StateFlow<Boolean> = _isCapturingPhoto.asStateFlow()

    private val _detectionSnapshot = MutableStateFlow(DetectionSnapshot())
    val detectionSnapshot: StateFlow<DetectionSnapshot> = _detectionSnapshot.asStateFlow()

    private val _solvingProgress = MutableStateFlow<String?>(null)
    val solvingProgress: StateFlow<String?> = _solvingProgress.asStateFlow()

    private val _activeSolvingCount = MutableStateFlow(0)
    val activeSolvingCount: StateFlow<Int> = _activeSolvingCount.asStateFlow()

    private val _selectedPaperId = MutableStateFlow<String?>(null)
    val selectedPaperId: StateFlow<String?> = _selectedPaperId.asStateFlow()

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

    private val _useBackCamera = MutableStateFlow(true)
    val useBackCamera: StateFlow<Boolean> = _useBackCamera.asStateFlow()

    private val _appCheckDiagState = MutableStateFlow(AppCheckDiagState())
    val appCheckDiagState: StateFlow<AppCheckDiagState> = _appCheckDiagState.asStateFlow()

    private val _firestoreDiagState = MutableStateFlow(FirestoreDiagState())
    val firestoreDiagState: StateFlow<FirestoreDiagState> = _firestoreDiagState.asStateFlow()

    private val _geminiDiagState = MutableStateFlow(GeminiDiagState())
    val geminiDiagState: StateFlow<GeminiDiagState> = _geminiDiagState.asStateFlow()

    private val _lastPipelineTrace = MutableStateFlow<PipelineTrace?>(null)
    val lastPipelineTrace: StateFlow<PipelineTrace?> = _lastPipelineTrace.asStateFlow()

    private val _localSolvedFallbacks = MutableStateFlow<Map<String, PaperCapture>>(emptyMap())
    val localSolvedFallbacks: StateFlow<Map<String, PaperCapture>> = _localSolvedFallbacks.asStateFlow()

    val pendingCloudUploadCount: StateFlow<Int> = _localSolvedFallbacks
        .map { it.size }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = 0,
        )

    private val _isAutoSyncingCloud = MutableStateFlow(false)
    val isAutoSyncingCloud: StateFlow<Boolean> = _isAutoSyncingCloud.asStateFlow()

    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _driveUploadStatus = MutableStateFlow<DriveUploadStatus>(DriveUploadStatus.Idle)
    val driveUploadStatus: StateFlow<DriveUploadStatus> = _driveUploadStatus.asStateFlow()

    private val autoSyncInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val captureStateLock = Any()
    private val captureGeneration = AtomicLong(0L)
    private val activeCaptureAttempt = AtomicReference<PendingCaptureAttempt?>(null)
    private val captureWatchdogs = mutableMapOf<Long, Job>()
    private val captureTimeoutCallbacks = mutableMapOf<Long, () -> Unit>()

    private val solveConcurrencyLock = Any()
    private val presentationContextsByPaperId = LinkedHashMap<String, Map<Int, PresentationContext>>()
    private val inFlightHashesSet = mutableSetOf<String>()
    private val inFlightHashes = MutableStateFlow<Set<String>>(emptySet())
    private val inFlightPaperIdsSet = mutableSetOf<String>()
    private val inFlightPaperIds = MutableStateFlow<Set<String>>(emptySet())
    private var activeSolveCounter = 0
    private val activeSolveJobs = mutableMapOf<String, Job>()
    @Volatile
    private var persistedPaperHashes: Set<String> = emptySet()
    @Volatile
    private var latestLocalPreferences: LocalAppPreferences = LocalAppPreferences(
        deviceLabel = "Android Device",
        activeSessionId = "",
        preferredLanguage = PreferredLanguage.AUTO,
        detectionSettings = DetectionSettings()
    )
    private var autoSessionCreated = false

    val localPreferences: StateFlow<LocalAppPreferences> = preferences.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = LocalAppPreferences(
                deviceLabel = "Android Device",
                activeSessionId = "",
                preferredLanguage = PreferredLanguage.AUTO,
                detectionSettings = DetectionSettings()
            )
        )

    val userSettingsState: StateFlow<UserSettings?> = repository.observeUserSettings(currentUserId)
        .catch { error ->
            val firestoreError = unwrapFirestoreError(error)
            if (firestoreError == null && error is CancellationException) throw error
            Log.w(TAG, "Error observing user settings", firestoreError ?: error)
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = null
        )

    val sessionsState: StateFlow<UiState<List<StudySession>>> =
        repository.observeMemberSessions(currentUserId)
            .map<List<StudySession>, UiState<List<StudySession>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing sessions", root)
                emit(UiState.Error(root.message ?: "Unable to load sync sessions."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UiState.Loading
            )

    val activeSession: StateFlow<StudySession?> = combine(
        sessionsState,
        activeSessionId
    ) { state, sessionId ->
        val list = (state as? UiState.Success)?.data ?: return@combine null
        list.firstOrNull { it.id == sessionId } ?: list.firstOrNull()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = null
    )

    val papersState: StateFlow<UiState<List<PaperCapture>>> = activeSessionId
        .flatMapLatest { sessionId ->
            if (sessionId.isBlank()) {
                persistedPaperHashes = emptySet()
                flowOf<UiState<List<PaperCapture>>>(UiState.Success(emptyList()))
            } else {
                repository.observeSessionPapers(sessionId, currentUserId)
                    .map<List<PaperCapture>, UiState<List<PaperCapture>>> { papers ->
                        persistedPaperHashes = papers.map { it.imageHash.uppercase() }.toSet()
                        UiState.Success(papers)
                    }
                    .catch { error ->
                        val firestoreError = unwrapFirestoreError(error)
                        if (firestoreError == null && error is CancellationException) throw error
                        val root = firestoreError ?: error
                        Log.w(TAG, "Error observing papers for session $sessionId", root)
                        emit(UiState.Error(root.message ?: "Unable to sync captured papers."))
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val knownHashes: StateFlow<Set<String>> = combine(papersState, inFlightHashes) { state, pending ->
        val persisted = (state as? UiState.Success)?.data
            ?.map { it.imageHash.uppercase() }
            ?.toSet()
            ?: emptySet()
        persisted + pending
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = emptySet()
    )

    init {
        viewModelScope.launch {
            preferences.preferencesFlow.collect { prefs ->
                latestLocalPreferences = prefs
                if (!isLocalMode && _activeSessionId.value.isBlank() && prefs.activeSessionId.isNotBlank()) {
                    _activeSessionId.value = prefs.activeSessionId
                }
            }
        }

        // Ensure first-time user automatically gets a real Firestore study session.
        viewModelScope.launch {
            sessionsState.collect { state ->
                if (state is UiState.Success) {
                    val sessions = state.data
                    if (sessions.isEmpty() && !autoSessionCreated) {
                        autoSessionCreated = true
                        createDefaultPersonalSession()
                    } else if (sessions.isNotEmpty()) {
                        val current = _activeSessionId.value
                        val preferred = userSettingsState.value?.activeSessionId.orEmpty()
                        val validTarget = when {
                            sessions.any { it.id == current } -> current
                            sessions.any { it.id == preferred } -> preferred
                            else -> sessions.first().id
                        }
                        if (validTarget != current) {
                            _activeSessionId.value = validTarget
                            if (!isLocalMode) {
                                preferences.setActiveSessionId(validTarget)
                            }
                        }
                    }
                }
            }
        }

        // Propagate session member list onto existing papers if a second account joined the session.
        viewModelScope.launch {
            combine(activeSession, papersState) { session, pState ->
                session to (pState as? UiState.Success)?.data.orEmpty()
            }.collect { (session, papers) ->
                if (session == null) return@collect
                val sessionMembers = session.memberUids.toSet()
                papers.filter { it.authorUid == currentUserId && it.memberUids.toSet() != sessionMembers }
                    .forEach { paper ->
                        repository.syncPaperMembers(session.id, session.memberUids, paper.id)
                    }
                if (_localSolvedFallbacks.value.isNotEmpty() && _isOnline.value) {
                    syncPendingLocalUploads()
                }
            }
        }

        registerAutoUploadNetworkObserver()
    }

    private fun registerAutoUploadNetworkObserver() {
        runCatching {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
            val initialOnline = cm.activeNetwork?.let { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            } ?: false
            _isOnline.value = initialOnline

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _isOnline.value = true
                    if (_localSolvedFallbacks.value.isNotEmpty()) {
                        syncPendingLocalUploads()
                    }
                }

                override fun onLost(network: Network) {
                    val stillOnline = cm.activeNetwork?.let { net ->
                        cm.getNetworkCapabilities(net)
                            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                    } ?: false
                    _isOnline.value = stillOnline
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }.onFailure { err ->
            Log.w(TAG, "Network observer unavailable for auto cloud upload", err)
        }
    }

    /**
     * Automatically retries uploading any locally queued solved papers to Firestore.
     * Safe to invoke repeatedly; guarded against overlapping duplicate runs.
     */
    fun syncPendingLocalUploads(): Job {
        val pendingSnapshot = _localSolvedFallbacks.value
        if (pendingSnapshot.isEmpty()) return Job().apply { complete() }
        if (!autoSyncInFlight.compareAndSet(false, true)) return Job().apply { complete() }

        return viewModelScope.launch {
            _isAutoSyncingCloud.value = true
            var uploadedCount = 0
            try {
                pendingSnapshot.forEach { (paperId, paper) ->
                    val lang = PreferredLanguage.entries.firstOrNull { it.name == paper.language }
                        ?: PreferredLanguage.AUTO
                    val res = repository.updatePaperSolved(
                        sessionId = paper.sessionId,
                        paperId = paperId,
                        title = paper.title,
                        subject = paper.subject,
                        language = lang,
                        questions = paper.questions,
                        pipelineTraceSummary = paper.pipelineTraceSummary,
                    )
                    if (res.isSuccess) {
                        _localSolvedFallbacks.value = _localSolvedFallbacks.value - paperId
                        uploadedCount++
                    }
                }
                if (uploadedCount > 0) {
                    emitMessage("Auto-uploaded $uploadedCount solved paper(s) to cloud.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Auto cloud upload retry failed", e)
            } finally {
                _isAutoSyncingCloud.value = false
                autoSyncInFlight.set(false)
            }
        }
    }

    override fun onCleared() {
        networkCallback?.let { cb ->
            runCatching {
                appContext.getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(cb)
            }
            networkCallback = null
        }
        super.onCleared()
    }

    private suspend fun createDefaultPersonalSession() {
        val codeSuffix = Random.nextInt(1000, 9999)
        val generatedId = "SP-${currentUserId.take(4).uppercase().replace(Regex("[^A-Z0-9]"), "X")}-$codeSuffix"
        val pin = Random.nextInt(1000, 9999).toString()
        val result = repository.createSession(
            sessionId = generatedId,
            name = "My Study Session",
            joinPin = pin
        )
        result.onSuccess { sessionId ->
            _activeSessionId.value = sessionId
            preferences.setActiveSessionId(sessionId)
            repository.saveUserSettings(
                deviceLabel = localPreferences.value.deviceLabel,
                activeSessionId = sessionId,
                preferredLanguage = localPreferences.value.preferredLanguage
            )
            emitMessage("Created sync session $sessionId (PIN $pin)")
        }.onFailure { err ->
            emitMessage(err.localizedMessage ?: "Failed to create initial sync session.")
        }
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun openPaperResult(paperId: String) {
        _selectedPaperId.value = paperId
        _selectedTab.value = AppTab.RESULTS
    }

    fun startMonitoring() {
        _cameraError.value = null
        _isMonitoring.value = true
        _detectionSnapshot.value = DetectionSnapshot(
            phase = DetectionPhase.SEARCHING,
            statusMessage = "Searching for a paper sheet…"
        )
    }

    fun stopMonitoring() {
        _isMonitoring.value = false
        _detectionSnapshot.value = DetectionSnapshot(
            phase = DetectionPhase.STOPPED,
            statusMessage = "Monitor paused"
        )
    }

    fun toggleCameraFacing() {
        _useBackCamera.value = !_useBackCamera.value
    }

    fun onCameraError(message: String) {
        _cameraError.value = message
        emitMessage(message)
    }

    fun onDetectionUpdate(snapshot: DetectionSnapshot) {
        if (_isMonitoring.value) {
            _detectionSnapshot.value = snapshot
        }
    }

    fun isMonitoringActive(): Boolean = _isMonitoring.value

    fun isCaptureBusy(): Boolean = activeCaptureAttempt.get() != null

    fun currentCaptureToken(): Long? = activeCaptureAttempt.get()?.token

    fun currentDetectionSettings(): DetectionSettings = latestLocalPreferences.detectionSettings

    fun currentKnownHashes(): Set<String> {
        val persistedFromState = (papersState.value as? UiState.Success)?.data
            ?.map { it.imageHash.uppercase() }
            ?.toSet()
            .orEmpty()
        val active = synchronized(solveConcurrencyLock) { inFlightHashesSet.toSet() }
        return persistedPaperHashes + persistedFromState + active
    }

    /**
     * Atomically starts a token-scoped capture acquisition (shutter / URI decode / validation / handoff).
     * Returns null if another capture acquisition is currently active.
     */
    fun beginCaptureAttempt(
        source: CaptureSource,
        analyzerToken: Long? = null,
        timeoutMs: Long = captureTimeoutMs,
        onTimeout: () -> Unit = {},
    ): Long? {
        val token: Long
        synchronized(captureStateLock) {
            if (activeCaptureAttempt.get() != null) {
                return null
            }
            token = captureGeneration.incrementAndGet()
            activeCaptureAttempt.set(
                PendingCaptureAttempt(
                    token = token,
                    source = source,
                    analyzerToken = analyzerToken,
                )
            )
            _isCapturingPhoto.value = true
            captureTimeoutCallbacks[token] = onTimeout
        }

        val watchdog = viewModelScope.launch {
            delay(timeoutMs)
            onCaptureTimeout(token)
        }
        synchronized(captureStateLock) {
            if (activeCaptureAttempt.get()?.token == token) {
                captureWatchdogs[token] = watchdog
            } else {
                watchdog.cancel()
            }
        }
        return token
    }

    fun isCaptureTokenActive(token: Long): Boolean = activeCaptureAttempt.get()?.token == token

    private fun releaseCaptureAttempt(token: Long): Boolean {
        synchronized(captureStateLock) {
            val current = activeCaptureAttempt.get() ?: return false
            if (current.token != token) return false
            activeCaptureAttempt.set(null)
            _isCapturingPhoto.value = false
            captureWatchdogs.remove(token)?.cancel()
            captureTimeoutCallbacks.remove(token)
            return true
        }
    }

    fun onCaptureTimeout(token: Long): Boolean {
        val onTimeoutCallback: (() -> Unit)?
        synchronized(captureStateLock) {
            val current = activeCaptureAttempt.get() ?: return false
            if (current.token != token) return false
            activeCaptureAttempt.set(null)
            _isCapturingPhoto.value = false
            captureWatchdogs.remove(token)?.cancel()
            onTimeoutCallback = captureTimeoutCallbacks.remove(token)
        }
        try {
            onTimeoutCallback?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Timeout cleanup callback failed for token=$token", e)
        }
        emitMessage("Capture timed out — ready to try again.")
        return true
    }

    fun onAnalyzerCaptureTimeout(analyzerToken: Long): Boolean {
        val matchingToken = activeCaptureAttempt.get()
            ?.takeIf { it.analyzerToken == analyzerToken }
            ?.token
            ?: return false
        return onCaptureTimeout(matchingToken)
    }

    fun failCaptureAttempt(token: Long, errorMessage: String): Boolean {
        val released = releaseCaptureAttempt(token)
        if (released) {
            emitMessage(errorMessage)
        }
        return released
    }

    fun setBusyCapturing(busy: Boolean) {
        if (busy) {
            beginCaptureAttempt(CaptureSource.CAMERA_MANUAL)
        } else {
            val current = activeCaptureAttempt.get()
            if (current != null) {
                releaseCaptureAttempt(current.token)
            } else {
                synchronized(captureStateLock) {
                    if (activeCaptureAttempt.get() == null) {
                        _isCapturingPhoto.value = false
                    }
                }
            }
        }
    }

    fun processCapturedBitmap(
        bitmap: Bitmap,
        source: CaptureSource,
        snapshotHashHex: String? = null,
        snapshotSharpness: Double? = null,
        captureToken: Long? = null,
        onComplete: () -> Unit = {},
    ): Job {
        val effectiveToken: Long = if (captureToken != null) {
            if (!isCaptureTokenActive(captureToken)) {
                return Job().apply { complete() }
            }
            captureToken
        } else {
            beginCaptureAttempt(source) ?: run {
                emitMessage("Capture already in progress — please wait.")
                onComplete()
                return Job().apply { complete() }
            }
        }

        return viewModelScope.launch {
            var completed = false
            try {
                acquireAndHandoffBitmap(
                    bitmap = bitmap,
                    source = source,
                    snapshotHashHex = snapshotHashHex,
                    snapshotSharpness = snapshotSharpness,
                    captureToken = effectiveToken,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Capture processing failed before handoff", e)
                emitMessage(e.localizedMessage ?: "Failed to process captured image.")
            } finally {
                if (releaseCaptureAttempt(effectiveToken)) {
                    completed = true
                }
                if (completed || captureToken == null) {
                    onComplete()
                }
            }
        }
    }

    private suspend fun acquireAndHandoffBitmap(
        bitmap: Bitmap,
        source: CaptureSource,
        snapshotHashHex: String?,
        snapshotSharpness: Double?,
        captureToken: Long,
    ) {
        if (!isCaptureTokenActive(captureToken)) return
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            emitMessage("Captured image is invalid or recycled.")
            return
        }
        val sessionId = _activeSessionId.value
        if (sessionId.isBlank()) {
            emitMessage("Waiting for sync session to initialize. Please try again.")
            return
        }

        val metrics = withContext(defaultDispatcher) {
            if (snapshotHashHex != null && snapshotSharpness != null) {
                null
            } else {
                PaperImageProcessor.analyzeBitmap(bitmap)
            }
        }
        if (!isCaptureTokenActive(captureToken)) return

        val hashHex = (snapshotHashHex ?: metrics?.dHashHex ?: "0000000000000000").uppercase()
        val sharpness = snapshotSharpness ?: metrics?.sharpnessScore ?: 0.0
        val normalizedHash = hashHex.uppercase()

        if (source == CaptureSource.CAMERA_AUTO) {
            val threshold = latestLocalPreferences.detectionSettings.duplicateHammingThreshold
            val minDist = PaperImageProcessor.minHammingDistanceToKnown(normalizedHash, currentKnownHashes())
            if (minDist != null && minDist <= threshold) {
                emitMessage("Skipped duplicate paper (hash distance $minDist).")
                return
            }
        }

        if (!tryReserveInFlightHash(normalizedHash)) {
            emitMessage("Already solving this paper — please wait.")
            return
        }

        var handoffSucceeded = false
        try {
            if (!isCaptureTokenActive(captureToken)) return

            val localFileKey = "paper_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val savedPath = withContext(ioDispatcher) {
                PaperImageProcessor.saveCaptureJpeg(appContext, bitmap, localFileKey)
            }
            if (!isCaptureTokenActive(captureToken)) return

            // Upload ONLY the captured JPEG image to Google Drive immediately upon capture.
            savedPath?.let { triggerInstantDriveImageUpload(it) }

            val memberUids = activeSession.value?.memberUids.orEmpty().ifEmpty { listOf(currentUserId) }
            val deviceLabel = latestLocalPreferences.deviceLabel
            val preferredLang = latestLocalPreferences.preferredLanguage

            val createResult = repository.createPaperCapture(
                sessionId = sessionId,
                memberUids = memberUids,
                deviceLabel = deviceLabel,
                imageHashHex = normalizedHash,
                source = source,
                language = preferredLang,
                title = if (source == CaptureSource.PHOTO_PICKER) "Imported worksheet…" else "Captured paper…",
                sharpnessScore = sharpness,
                localImagePath = savedPath,
            )

            val paperId = createResult.getOrNull()
            if (paperId == null) {
                emitMessage(createResult.exceptionOrNull()?.localizedMessage ?: "Failed to save capture.")
                return
            }

            _selectedPaperId.value = paperId
            emitMessage(
                when (source) {
                    CaptureSource.CAMERA_AUTO -> "New paper captured — solving with AI…"
                    CaptureSource.CAMERA_MANUAL -> "Captured — solving with AI…"
                    CaptureSource.PHOTO_PICKER -> "Photo imported — solving with AI…"
                }
            )

            var solveEntered = false
            val solveJob = viewModelScope.launch {
                solveEntered = true
                solveAndPersistPaperInternal(
                    sessionId = sessionId,
                    paperId = paperId,
                    bitmap = bitmap,
                    hashHex = normalizedHash,
                    preferredLang = preferredLang,
                    hashPreReserved = true,
                )
            }
            solveJob.invokeOnCompletion { err ->
                if (err != null && !solveEntered) {
                    releaseInFlightHash(normalizedHash)
                }
            }
            handoffSucceeded = true
        } finally {
            if (!handoffSucceeded) {
                releaseInFlightHash(normalizedHash)
            }
        }
    }

    fun importPhotoFromUri(uri: Uri) {
        importPhotoFromUri(uri) { ctx, targetUri ->
            PaperImageProcessor.decodeUriToScaledBitmap(ctx, targetUri)
        }
    }

    internal fun importPhotoFromUri(
        uri: Uri,
        uriDecoder: suspend (Context, Uri) -> Bitmap? = { ctx, targetUri ->
            PaperImageProcessor.decodeUriToScaledBitmap(ctx, targetUri)
        },
    ): Job {
        val token = beginCaptureAttempt(CaptureSource.PHOTO_PICKER)
        if (token == null) {
            emitMessage("Capture already in progress — please wait.")
            return Job().apply { complete() }
        }
        return viewModelScope.launch {
            try {
                val bitmap = withContext(ioDispatcher) {
                    uriDecoder(appContext, uri)
                }
                if (!isCaptureTokenActive(token)) {
                    return@launch
                }
                if (bitmap == null) {
                    emitMessage("Could not open the selected image.")
                    return@launch
                }
                acquireAndHandoffBitmap(
                    bitmap = bitmap,
                    source = CaptureSource.PHOTO_PICKER,
                    snapshotHashHex = null,
                    snapshotSharpness = null,
                    captureToken = token,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Photo Picker URI import failed", e)
                emitMessage(e.localizedMessage ?: "Could not open the selected image.")
            } finally {
                releaseCaptureAttempt(token)
            }
        }
    }

    fun retryPaper(paper: PaperCapture) {
        if (paper.id in inFlightPaperIds.value) {
            emitMessage("Already solving this paper — please wait.")
            return
        }
        val localPath = paper.localImagePath
        if (localPath.isNullOrBlank() || !File(localPath).exists()) {
            emitMessage("Original image is only stored on ${paper.deviceLabel}.")
            return
        }
        viewModelScope.launch {
            if (paper.id in inFlightPaperIds.value) {
                emitMessage("Already solving this paper — please wait.")
                return@launch
            }
            val bitmap = withContext(Dispatchers.IO) {
                PaperImageProcessor.decodeFileToScaledBitmap(localPath)
            }
            if (bitmap == null) {
                emitMessage("Could not reload saved paper image.")
                return@launch
            }
            repository.markPaperSolving(paper.sessionId, paper.id)
            solveAndPersistPaper(
                sessionId = paper.sessionId,
                paperId = paper.id,
                bitmap = bitmap,
                hashHex = paper.imageHash,
                preferredLang = localPreferences.value.preferredLanguage
            )
        }
    }

    /**
     * Cancels an active in-flight solve cleanly without writing a partial/corrupt SOLVED document.
     */
    fun cancelActiveSolve(paperId: String) {
        activeSolveJobs.remove(paperId)?.cancel(CancellationException("Cancelled by user."))
    }

    /**
     * Returns the rich live [PresentationContext] for a freshly solved paper, or reconstructs
     * a lightweight read-only context from persisted optional fields for reloaded/legacy papers
     * without making any Gemini calls.
     */
    fun getPresentationContext(
        paperId: String,
        questionIndex: Int,
        question: SolvedQuestion,
        parsedSolution: ParsedSolution,
    ): PresentationContext {
        val cached = synchronized(presentationContextsByPaperId) {
            presentationContextsByPaperId[paperId]?.get(questionIndex)
        }
        if (cached != null &&
            cached.question.finalAnswer == question.finalAnswer &&
            cached.question.blocksJson == question.blocksJson &&
            cached.question.steps == question.steps
        ) {
            return cached.copy(parsedSolution = parsedSolution)
        }
        return PipelineMetadataSerializer.buildPersistedPresentationContext(
            question = question,
            parsedSolution = parsedSolution,
            questionIndex = questionIndex,
        )
    }

    private fun tryReserveInFlightHash(normalizedHash: String): Boolean {
        synchronized(solveConcurrencyLock) {
            if (!inFlightHashesSet.add(normalizedHash)) {
                return false
            }
            inFlightHashes.value = inFlightHashesSet.toSet()
            return true
        }
    }

    private fun releaseInFlightHash(normalizedHash: String) {
        synchronized(solveConcurrencyLock) {
            if (inFlightHashesSet.remove(normalizedHash)) {
                inFlightHashes.value = inFlightHashesSet.toSet()
            }
        }
    }

    internal suspend fun solveAndPersistPaper(
        sessionId: String,
        paperId: String,
        bitmap: Bitmap,
        hashHex: String,
        preferredLang: PreferredLanguage,
    ) {
        solveAndPersistPaperInternal(
            sessionId = sessionId,
            paperId = paperId,
            bitmap = bitmap,
            hashHex = hashHex,
            preferredLang = preferredLang,
            hashPreReserved = false,
        )
    }

    private suspend fun solveAndPersistPaperInternal(
        sessionId: String,
        paperId: String,
        bitmap: Bitmap,
        hashHex: String,
        preferredLang: PreferredLanguage,
        hashPreReserved: Boolean,
    ) {
        val normalizedHash = hashHex.uppercase()
        val currentJob = coroutineContext[Job]
        val reserved = synchronized(solveConcurrencyLock) {
            if (paperId in inFlightPaperIdsSet) {
                false
            } else {
                inFlightPaperIdsSet.add(paperId)
                inFlightPaperIds.value = inFlightPaperIdsSet.toSet()
                inFlightHashesSet.add(normalizedHash)
                inFlightHashes.value = inFlightHashesSet.toSet()
                activeSolveCounter += 1
                _activeSolvingCount.value = activeSolveCounter
                _solvingProgress.value = "Sending image to Gemini…"
                if (currentJob != null) {
                    activeSolveJobs[paperId] = currentJob
                }
                true
            }
        }
        if (!reserved) {
            if (hashPreReserved) {
                releaseInFlightHash(normalizedHash)
            }
            emitMessage("Already solving this paper — please wait.")
            return
        }
        val solveStartNs = System.nanoTime()
        var terminalTraceReceived = false
        var lastCoordinatorTrace: PipelineTrace? = null
        var currentVmStage: PipelineStage? = null
        var persistStartNs: Long? = null
        try {
            val pipelineResult = pipelineCoordinator.execute(
                bitmap = bitmap,
                preferredLanguage = preferredLang,
                onProgress = { msg -> _solvingProgress.value = msg },
                onTerminalTrace = { trace ->
                    terminalTraceReceived = true
                    _lastPipelineTrace.value = trace
                },
            )
            pipelineResult.onSuccess { result ->
                val solution = result.paperSolution
                val traceSummary = result.trace.toSafeSummaryJson()
                lastCoordinatorTrace = result.trace

                // Cache rich Phase 4-8 contexts in memory (bounded LRU) for immediate ResultsScreen handoff
                synchronized(presentationContextsByPaperId) {
                    presentationContextsByPaperId.remove(paperId)
                    presentationContextsByPaperId[paperId] = result.questionResults.associate { qr ->
                        qr.questionIndex to qr.presentationContext
                    }
                    while (presentationContextsByPaperId.size > MAX_CACHED_CONTEXT_PAPERS) {
                        val oldestKey = presentationContextsByPaperId.keys.firstOrNull() ?: break
                        presentationContextsByPaperId.remove(oldestKey)
                    }
                }

                currentVmStage = PipelineStage.HISTORY_PERSISTENCE
                val persistStart = System.nanoTime()
                persistStartNs = persistStart
                val updateRes = repository.updatePaperSolved(
                    sessionId = sessionId,
                    paperId = paperId,
                    title = solution.title,
                    subject = solution.subject,
                    language = solution.detectedLanguage,
                    questions = solution.questions,
                    pipelineTraceSummary = traceSummary,
                )
                val persistMs = ((System.nanoTime() - persistStart) / 1_000_000L).coerceAtLeast(0L)
                val finalTrace = result.trace.copy(
                    stages = result.trace.stages + PipelineStageRecord(
                        stage = PipelineStage.HISTORY_PERSISTENCE,
                        status = if (updateRes.isSuccess) PipelineStageStatus.EXECUTED else PipelineStageStatus.FAILED,
                        durationMs = persistMs,
                        reason = if (updateRes.isSuccess) "persisted" else (updateRes.exceptionOrNull()?.javaClass?.simpleName ?: "persist_failed"),
                    ),
                    failedStage = if (updateRes.isSuccess) result.trace.failedStage else PipelineStage.HISTORY_PERSISTENCE,
                    failureReasonSafe = if (updateRes.isSuccess) result.trace.failureReasonSafe else "persistence_error",
                    totalDurationMs = ((System.nanoTime() - solveStartNs) / 1_000_000L).coerceAtLeast(0L),
                )
                _lastPipelineTrace.value = finalTrace

                if (updateRes.isSuccess) {
                    _localSolvedFallbacks.value = _localSolvedFallbacks.value - paperId
                    emitMessage("Solved: ${solution.title}")
                } else {
                    // Preserve the solved result locally so user effort is never silently lost on sync failure
                    _localSolvedFallbacks.value = _localSolvedFallbacks.value + (
                        paperId to PaperCapture(
                            id = paperId,
                            sessionId = sessionId,
                            authorUid = currentUserId,
                            deviceLabel = localPreferences.value.deviceLabel,
                            imageHash = normalizedHash,
                            status = PaperStatus.SOLVED.name,
                            subject = solution.subject,
                            language = solution.detectedLanguage.name,
                            title = solution.title,
                            questions = solution.questions,
                            pipelineTraceSummary = traceSummary,
                        )
                    )
                    emitMessage("Solved locally, but sync failed.")
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (!terminalTraceReceived) {
                    val errName = err.javaClass.simpleName
                    _lastPipelineTrace.value = PipelineTrace(
                        traceId = "",
                        stages = emptyList(),
                        failedStage = null,
                        failureReasonSafe = errName,
                        totalDurationMs = ((System.nanoTime() - solveStartNs) / 1_000_000L).coerceAtLeast(0L),
                    )
                }
                val msg = err.localizedMessage ?: "AI solving failed."
                repository.updatePaperFailed(sessionId, paperId, msg)
                emitMessage(msg)
            }
        } catch (e: CancellationException) {
            val baseTrace = lastCoordinatorTrace
            if (currentVmStage == PipelineStage.HISTORY_PERSISTENCE && baseTrace != null) {
                val persistMs = persistStartNs?.let { ((System.nanoTime() - it) / 1_000_000L).coerceAtLeast(0L) } ?: -1L
                _lastPipelineTrace.value = baseTrace.copy(
                    stages = baseTrace.stages + PipelineStageRecord(
                        stage = PipelineStage.HISTORY_PERSISTENCE,
                        status = PipelineStageStatus.CANCELLED,
                        durationMs = persistMs,
                        reason = "cancelled",
                    ),
                    failedStage = PipelineStage.HISTORY_PERSISTENCE,
                    failureReasonSafe = "cancelled",
                    totalDurationMs = ((System.nanoTime() - solveStartNs) / 1_000_000L).coerceAtLeast(0L),
                )
            } else if (!terminalTraceReceived) {
                _lastPipelineTrace.value = PipelineTrace(
                    traceId = "",
                    stages = emptyList(),
                    failedStage = null,
                    failureReasonSafe = "cancelled",
                    totalDurationMs = ((System.nanoTime() - solveStartNs) / 1_000_000L).coerceAtLeast(0L),
                )
            }
            // Do not write a partial SOLVED status when cancelled mid-flight
            throw e
        } finally {
            synchronized(solveConcurrencyLock) {
                if (activeSolveJobs[paperId] === currentJob) {
                    activeSolveJobs.remove(paperId)
                }
                activeSolveCounter = (activeSolveCounter - 1).coerceAtLeast(0)
                _activeSolvingCount.value = activeSolveCounter
                if (activeSolveCounter == 0) {
                    _solvingProgress.value = null
                }
                if (inFlightPaperIdsSet.remove(paperId)) {
                    inFlightPaperIds.value = inFlightPaperIdsSet.toSet()
                }
                if (inFlightHashesSet.remove(normalizedHash)) {
                    inFlightHashes.value = inFlightHashesSet.toSet()
                }
            }
        }
    }

    fun deletePaper(paper: PaperCapture) {
        viewModelScope.launch {
            val result = repository.deletePaper(paper.sessionId, paper.id)
            result.onSuccess {
                withContext(Dispatchers.IO) {
                    PaperImageProcessor.deleteLocalCapture(paper.localImagePath)
                }
                if (_selectedPaperId.value == paper.id) {
                    _selectedPaperId.value = null
                }
                emitMessage("Deleted from session history.")
            }.onFailure { err ->
                emitMessage(err.localizedMessage ?: "Could not delete paper.")
            }
        }
    }

    fun createSession(sessionId: String, name: String, joinPin: String) {
        viewModelScope.launch {
            val result = repository.createSession(sessionId, name, joinPin)
            result.onSuccess { createdId ->
                selectSession(createdId)
                emitMessage("Created session $createdId")
            }.onFailure { err ->
                emitMessage(err.localizedMessage ?: "Could not create session.")
            }
        }
    }

    fun joinSession(sessionId: String, joinPin: String) {
        viewModelScope.launch {
            val result = repository.joinSessionWithPin(sessionId, joinPin)
            result.onSuccess { joinedId ->
                selectSession(joinedId)
                emitMessage("Connected to session $joinedId")
            }.onFailure { err ->
                emitMessage(err.localizedMessage ?: "Failed to join session.")
            }
        }
    }

    fun selectSession(sessionId: String) {
        viewModelScope.launch {
            _activeSessionId.value = sessionId
            preferences.setActiveSessionId(sessionId)
            repository.saveUserSettings(
                deviceLabel = localPreferences.value.deviceLabel,
                activeSessionId = sessionId,
                preferredLanguage = localPreferences.value.preferredLanguage
            )
        }
    }

    fun leaveCurrentSession() {
        val current = activeSession.value ?: return
        if (current.ownerUid == currentUserId) {
            emitMessage("Session owners cannot leave their own session.")
            return
        }
        viewModelScope.launch {
            repository.leaveSession(current.id).onSuccess {
                emitMessage("Left session ${current.id}")
            }.onFailure { err ->
                emitMessage(err.localizedMessage ?: "Failed to leave session.")
            }
        }
    }

    fun updateDeviceLabel(label: String) {
        viewModelScope.launch {
            preferences.setDeviceLabel(label)
            val session = _activeSessionId.value
            if (session.isNotBlank()) {
                repository.saveUserSettings(
                    deviceLabel = label,
                    activeSessionId = session,
                    preferredLanguage = localPreferences.value.preferredLanguage
                )
            }
            emitMessage("Device label updated.")
        }
    }

    fun updatePreferredLanguage(language: PreferredLanguage) {
        viewModelScope.launch {
            preferences.setPreferredLanguage(language)
            val session = _activeSessionId.value
            if (session.isNotBlank()) {
                repository.saveUserSettings(
                    deviceLabel = localPreferences.value.deviceLabel,
                    activeSessionId = session,
                    preferredLanguage = language
                )
            }
        }
    }

    fun updateDetectionSettings(settings: DetectionSettings) {
        viewModelScope.launch {
            preferences.updateDetectionSettings(settings)
        }
    }

    fun onDriveAuthorized(accountEmail: String = "") {
        viewModelScope.launch {
            preferences.setDriveLinked(accountEmail)
            _driveUploadStatus.value = DriveUploadStatus.Idle
            emitMessage("Google Drive connected — captured images will auto-upload.")
        }
    }

    fun setDriveAutoUploadEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setDriveAutoUploadEnabled(enabled)
        }
    }

    fun disconnectDrive() {
        viewModelScope.launch {
            preferences.clearDriveLink()
            _driveUploadStatus.value = DriveUploadStatus.Idle
            emitMessage("Google Drive disconnected.")
        }
    }

    fun setDriveAuthError(message: String) {
        _driveUploadStatus.value = DriveUploadStatus.Error(message)
        emitMessage(message)
    }

    internal fun triggerInstantDriveImageUpload(savedImagePath: String): Job? {
        val prefsSnapshot = latestLocalPreferences
        if (!prefsSnapshot.driveLinked || !prefsSnapshot.driveAutoUploadEnabled) return null
        if (savedImagePath.isBlank()) return null

        val imageFile = File(savedImagePath)
        val fileName = imageFile.name
        return viewModelScope.launch(ioDispatcher) {
            _driveUploadStatus.value = DriveUploadStatus.Uploading(fileName)
            when (val authResult = driveImageUploader.authorize(appContext)) {
                is DriveAuthResult.Authorized -> {
                    val uploadResult = driveImageUploader.uploadCapturedImageOnly(
                        accessToken = authResult.accessToken,
                        imageFile = imageFile,
                        cachedFolderId = prefsSnapshot.driveFolderId,
                        onFolderResolved = { folderId ->
                            preferences.setDriveFolderId(folderId)
                        },
                    )
                    when (uploadResult) {
                        is DriveUploadResult.Success -> {
                            _driveUploadStatus.value = DriveUploadStatus.Success(
                                fileName = uploadResult.fileName,
                                fileId = uploadResult.fileId,
                                uploadedAtMs = System.currentTimeMillis(),
                            )
                            emitMessage("Image backed up to Google Drive.")
                        }
                        is DriveUploadResult.NeedsReauth -> {
                            _driveUploadStatus.value = DriveUploadStatus.NeedsReauth(uploadResult.message)
                            emitMessage(uploadResult.message)
                        }
                        is DriveUploadResult.Failed -> {
                            _driveUploadStatus.value = DriveUploadStatus.Error(uploadResult.message)
                            emitMessage("Drive upload failed: ${uploadResult.message}")
                        }
                    }
                }
                is DriveAuthResult.NeedsConsent -> {
                    val msg = "Google Drive permission needed — reconnect in Session settings."
                    _driveUploadStatus.value = DriveUploadStatus.NeedsReauth(msg)
                    emitMessage(msg)
                }
                is DriveAuthResult.Failed -> {
                    _driveUploadStatus.value = DriveUploadStatus.Error(authResult.message)
                    emitMessage("Drive upload failed: ${authResult.message}")
                }
            }
        }
    }

    fun emitMessage(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    fun runAppCheckTest() {
        if (_appCheckDiagState.value.status == CheckStatus.RUNNING) return
        viewModelScope.launch {
            _appCheckDiagState.value = _appCheckDiagState.value.copy(
                status = CheckStatus.RUNNING,
                summary = "Requesting attestation token from Firebase App Check…",
                errorDetail = null,
                hint = null,
            )
            val result = DiagnosticsHelper.testAppCheckToken()
            _appCheckDiagState.value = result
        }
    }

    fun runFirestorePingTest() {
        if (_firestoreDiagState.value.status == CheckStatus.RUNNING) return
        viewModelScope.launch {
            _firestoreDiagState.value = _firestoreDiagState.value.copy(
                status = CheckStatus.RUNNING,
                summary = "Pinging Firestore server (Source.SERVER)…",
                errorDetail = null,
            )
            val targetSession = _activeSessionId.value
            val ping = repository.pingSessionServer(targetSession)
            ping.onSuccess { (elapsedMs, exists) ->
                _firestoreDiagState.value = FirestoreDiagState(
                    status = CheckStatus.PASS,
                    summary = if (targetSession.isNotBlank()) {
                        "Server responded for session $targetSession (${elapsedMs} ms)."
                    } else {
                        "Server responded for user profile (${elapsedMs} ms)."
                    },
                    serverDocExists = exists,
                    latencyMs = elapsedMs,
                    errorDetail = null,
                )
            }.onFailure { err ->
                _firestoreDiagState.value = FirestoreDiagState(
                    status = CheckStatus.FAIL,
                    summary = "Firestore server ping failed.",
                    serverDocExists = null,
                    latencyMs = null,
                    errorDetail = (err.localizedMessage ?: err.javaClass.simpleName).take(360),
                )
            }
        }
    }

    fun runGeminiSampleTest() {
        if (_geminiDiagState.value.status == CheckStatus.RUNNING) return
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                DiagnosticsHelper.createSampleQuestionBitmap()
            }
            val cameraMetrics = withContext(Dispatchers.Default) {
                PaperImageProcessor.analyzeBitmap(bitmap)
            }
            val cameraCheck = SampleCameraCheckResult(
                paperFound = cameraMetrics.paperFound,
                sharpnessScore = cameraMetrics.sharpnessScore,
                edgeDensity = cameraMetrics.edgeDensity,
                visibilityScore = cameraMetrics.visibilityScore,
                dHashHex = cameraMetrics.dHashHex,
            )

            _geminiDiagState.value = GeminiDiagState(
                status = CheckStatus.RUNNING,
                summary = "Camera pipeline analyzed sample worksheet. Sending image to Gemini…",
                sampleBitmap = bitmap,
                sampleCameraResult = cameraCheck,
                aiResult = null,
                latencyMs = null,
                errorDetail = null,
                hint = null,
            )

            val startedNs = System.nanoTime()
            val solveResult = solver.solvePaperImage(
                bitmap = bitmap,
                preferredLanguage = PreferredLanguage.ENGLISH,
                onProgress = { msg ->
                    _geminiDiagState.value = _geminiDiagState.value.copy(summary = msg)
                }
            )
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)

            solveResult.onSuccess { solution ->
                val firstQ = solution.questions.firstOrNull()
                _geminiDiagState.value = GeminiDiagState(
                    status = CheckStatus.PASS,
                    summary = "Gemini solved the sample worksheet in ${elapsedMs} ms.",
                    sampleBitmap = bitmap,
                    sampleCameraResult = cameraCheck,
                    aiResult = SampleAiParsedResult(
                        title = solution.title,
                        subject = solution.subject,
                        language = solution.detectedLanguage.label,
                        questionCount = solution.questions.size,
                        firstQuestion = firstQ?.questionText.orEmpty().ifBlank { "No question text returned" },
                        firstAnswer = firstQ?.finalAnswer.orEmpty().ifBlank { "No final answer returned" },
                        stepCount = firstQ?.steps?.size ?: 0,
                        modelUsed = solution.modelUsed,
                    ),
                    latencyMs = elapsedMs,
                    errorDetail = null,
                    hint = null,
                )
            }.onFailure { err ->
                val rawMessage = err.localizedMessage ?: err.javaClass.simpleName
                _geminiDiagState.value = GeminiDiagState(
                    status = CheckStatus.FAIL,
                    summary = "AI processing failed after ${elapsedMs} ms.",
                    sampleBitmap = bitmap,
                    sampleCameraResult = cameraCheck,
                    aiResult = null,
                    latencyMs = elapsedMs,
                    errorDetail = rawMessage.take(400),
                    hint = DiagnosticsHelper.classifyAiError(rawMessage),
                )
            }
        }
    }

    fun runAllDiagnostics() {
        runAppCheckTest()
        runFirestorePingTest()
        runGeminiSampleTest()
    }

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
}
