package com.example.camera

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.data.DetectionPhase
import com.example.data.DetectionSettings
import com.example.data.DetectionSnapshot
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class PendingCaptureState(
    val activeToken: Long = 0L,
    val startedAtMs: Long = 0L,
) {
    val isPending: Boolean get() = activeToken > 0L
}

class PaperAnalyzer(
    private val settingsProvider: () -> DetectionSettings,
    private val knownHashesProvider: () -> Set<String>,
    private val isMonitoringProvider: () -> Boolean,
    private val isBusyCapturingProvider: () -> Boolean,
    private val onStatusUpdate: (DetectionSnapshot) -> Unit,
    private val onAutoCaptureTriggered: (DetectionSnapshot) -> Unit = {},
    private val onAutoCaptureTriggeredWithToken: ((DetectionSnapshot, Long) -> Unit)? = null,
    private val onPendingCaptureTimedOut: ((Long) -> Unit)? = null,
    private val pendingTimeoutMs: Long = DEFAULT_PENDING_TIMEOUT_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) : ImageAnalysis.Analyzer {

    @Volatile
    private var lastAnalyzedAtMs = -FRAME_INTERVAL_MS
    @Volatile
    private var lastCaptureTriggeredAtMs = 0L
    private var previousSignature: IntArray? = null
    private var previousBounds: com.example.data.NormalizedRect? = null
    private var stableFrames = 0
    private var lastReportedHash = ""

    private val captureGeneration = AtomicLong(0L)
    private val pendingState = AtomicReference(PendingCaptureState())

    fun isCapturePending(): Boolean = pendingState.get().isPending

    fun currentPendingCaptureToken(): Long? = pendingState.get().activeToken.takeIf { it > 0L }

    /**
     * Atomically claims a monotonic pending capture token if no capture is currently pending
     * (or after expiring a timed-out pending capture). Returns null if a valid capture is in progress.
     */
    fun tryBeginCapture(): Long? = tryBeginCaptureAt(clockMs())

    private fun tryBeginCaptureAt(nowMs: Long): Long? {
        while (true) {
            val current = pendingState.get()
            if (current.isPending) {
                if (current.startedAtMs > 0L && nowMs - current.startedAtMs > pendingTimeoutMs) {
                    if (pendingState.compareAndSet(current, PendingCaptureState())) {
                        stableFrames = 0
                        Log.w("PaperAnalyzer", "Pending capture token=${current.activeToken} timed out; releasing state.")
                        notifyTimeoutSafe(current.activeToken)
                    }
                    continue
                }
                return null
            }
            val nextToken = captureGeneration.incrementAndGet()
            val next = PendingCaptureState(activeToken = nextToken, startedAtMs = nowMs)
            if (pendingState.compareAndSet(current, next)) {
                return nextToken
            }
        }
    }

    /**
     * Releases the pending capture ONLY if [token] matches the currently active pending capture.
     * Returns false when called with a stale, already-completed, or timed-out token.
     */
    fun completeCapture(token: Long): Boolean {
        if (token <= 0L) return false
        while (true) {
            val current = pendingState.get()
            if (current.activeToken != token) {
                return false
            }
            if (pendingState.compareAndSet(current, PendingCaptureState())) {
                lastCaptureTriggeredAtMs = clockMs()
                stableFrames = 0
                return true
            }
        }
    }

    fun expirePendingCaptureIfTimedOut(nowMs: Long = clockMs()): Long? {
        val current = pendingState.get()
        if (!current.isPending || current.startedAtMs <= 0L) return null
        if (nowMs - current.startedAtMs <= pendingTimeoutMs) return null
        return if (pendingState.compareAndSet(current, PendingCaptureState())) {
            stableFrames = 0
            Log.w("PaperAnalyzer", "Capture pending token=${current.activeToken} timed out after ${pendingTimeoutMs}ms; resetting capture state.")
            notifyTimeoutSafe(current.activeToken)
            current.activeToken
        } else {
            null
        }
    }

    private fun notifyTimeoutSafe(timedOutToken: Long) {
        try {
            onPendingCaptureTimedOut?.invoke(timedOutToken)
        } catch (e: Exception) {
            Log.w("PaperAnalyzer", "Timeout callback failed for token=$timedOutToken", e)
        }
    }

    fun resetCycle() {
        stableFrames = 0
        previousSignature = null
        previousBounds = null
        pendingState.set(PendingCaptureState())
    }

    fun notifyCaptureFinished(token: Long): Boolean = completeCapture(token)

    fun notifyCaptureFinished() {
        currentPendingCaptureToken()?.let { completeCapture(it) }
    }

    override fun analyze(imageProxy: ImageProxy) {
        try {
            if (!isMonitoringProvider()) {
                resetCycle()
                return
            }

            val now = clockMs()
            // Throttle to ~4.5 fps for cool thermals and smooth performance on Galaxy A11 / Tab A7.
            if (now - lastAnalyzedAtMs < FRAME_INTERVAL_MS) {
                return
            }
            lastAnalyzedAtMs = now

            expirePendingCaptureIfTimedOut(now)

            val settings = settingsProvider()
            val metrics = PaperImageProcessor.analyzeYPlane(imageProxy)
            val prevSig = previousSignature
            val motionDiff = if (prevSig != null) {
                PaperImageProcessor.computeMeanAbsoluteDiff(prevSig, metrics.motionSignature)
            } else {
                99f
            }
            val boundsShift = PaperImageProcessor.boundsShiftDistance(previousBounds, metrics.bounds)

            previousSignature = metrics.motionSignature
            previousBounds = metrics.bounds
            lastReportedHash = metrics.dHashHex

            val knownHashes = knownHashesProvider()
            val minDistance = PaperImageProcessor.minHammingDistanceToKnown(metrics.dHashHex, knownHashes)
            val isDuplicate = minDistance != null && minDistance <= settings.duplicateHammingThreshold
            val focusMet = metrics.sharpnessScore >= settings.focusThreshold

            if (isBusyCapturingProvider() || isCapturePending()) {
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.CAPTURING,
                        paperFound = metrics.paperFound,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = focusMet,
                        motionDiff = motionDiff,
                        stabilityProgress = 1f,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = "Capturing clear paper…"
                    )
                )
                return
            }

            val cooldownRemaining = COOLDOWN_MS - (now - lastCaptureTriggeredAtMs)
            if (cooldownRemaining > 0 && lastCaptureTriggeredAtMs > 0L) {
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.COOLDOWN,
                        paperFound = metrics.paperFound,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = focusMet,
                        motionDiff = motionDiff,
                        stabilityProgress = 0f,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = "Ready for next sheet…"
                    )
                )
                return
            }

            if (!metrics.paperFound) {
                stableFrames = 0
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.SEARCHING,
                        paperFound = false,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = focusMet,
                        motionDiff = motionDiff,
                        stabilityProgress = 0f,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = "Searching for a paper sheet…"
                    )
                )
                return
            }

            if (isDuplicate) {
                stableFrames = 0
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.DUPLICATE,
                        paperFound = true,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = focusMet,
                        motionDiff = motionDiff,
                        stabilityProgress = 0f,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = "Duplicate paper skipped (d=$minDistance)"
                    )
                )
                return
            }

            if (!focusMet) {
                stableFrames = 0
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.LOW_FOCUS,
                        paperFound = true,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = false,
                        motionDiff = motionDiff,
                        stabilityProgress = 0f,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = "Hold steady or tap focus (${metrics.sharpnessScore.toInt()})"
                    )
                )
                return
            }

            val isStable = motionDiff <= settings.maxMotionDiff && boundsShift <= MAX_BOUNDS_SHIFT
            if (isStable) {
                stableFrames++
            } else {
                stableFrames = (stableFrames - 1).coerceAtLeast(0)
            }

            val required = settings.stabilityFramesRequired.coerceAtLeast(2)
            val progress = (stableFrames.toFloat() / required).coerceIn(0f, 1f)

            val capturedToken = if (stableFrames >= required) tryBeginCaptureAt(now) else null
            if (capturedToken != null) {
                val snapshot = DetectionSnapshot(
                    phase = DetectionPhase.READY_TO_CAPTURE,
                    paperFound = true,
                    paperBounds = metrics.bounds,
                    visibilityScore = metrics.visibilityScore,
                    sharpnessScore = metrics.sharpnessScore,
                    focusMet = true,
                    motionDiff = motionDiff,
                    stabilityProgress = 1f,
                    currentHashHex = metrics.dHashHex,
                    closestHammingDistance = minDistance,
                    statusMessage = "Locked! Capturing…"
                )
                onStatusUpdate(snapshot)
                val tokenHandler = onAutoCaptureTriggeredWithToken
                if (tokenHandler != null) {
                    tokenHandler.invoke(snapshot, capturedToken)
                } else {
                    onAutoCaptureTriggered(snapshot)
                }
            } else {
                val statusMsg = if (isStable) {
                    "New paper locked ($stableFrames/$required)"
                } else {
                    "Hold still to capture…"
                }
                onStatusUpdate(
                    DetectionSnapshot(
                        phase = DetectionPhase.STABILIZING,
                        paperFound = true,
                        paperBounds = metrics.bounds,
                        visibilityScore = metrics.visibilityScore,
                        sharpnessScore = metrics.sharpnessScore,
                        focusMet = true,
                        motionDiff = motionDiff,
                        stabilityProgress = progress,
                        currentHashHex = metrics.dHashHex,
                        closestHammingDistance = minDistance,
                        statusMessage = statusMsg
                    )
                )
            }
        } finally {
            imageProxy.close()
        }
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 220L
        private const val COOLDOWN_MS = 2200L
        private const val MAX_BOUNDS_SHIFT = 0.08f
        const val DEFAULT_PENDING_TIMEOUT_MS = 10_000L
    }
}
