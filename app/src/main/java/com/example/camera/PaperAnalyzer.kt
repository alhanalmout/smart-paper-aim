package com.example.camera

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.data.DetectionPhase
import com.example.data.DetectionSettings
import com.example.data.DetectionSnapshot
import java.util.concurrent.atomic.AtomicBoolean

class PaperAnalyzer(
    private val settingsProvider: () -> DetectionSettings,
    private val knownHashesProvider: () -> Set<String>,
    private val isMonitoringProvider: () -> Boolean,
    private val isBusyCapturingProvider: () -> Boolean,
    private val onStatusUpdate: (DetectionSnapshot) -> Unit,
    private val onAutoCaptureTriggered: (DetectionSnapshot) -> Unit,
) : ImageAnalysis.Analyzer {

    private var lastAnalyzedAtMs = 0L
    private var lastCaptureTriggeredAtMs = 0L
    private var previousSignature: IntArray? = null
    private var previousBounds: com.example.data.NormalizedRect? = null
    private var stableFrames = 0
    private var lastReportedHash = ""
    private val capturePendingFlag = AtomicBoolean(false)

    fun resetCycle() {
        stableFrames = 0
        previousSignature = null
        previousBounds = null
        capturePendingFlag.set(false)
    }

    fun notifyCaptureFinished() {
        lastCaptureTriggeredAtMs = SystemClock.elapsedRealtime()
        stableFrames = 0
        capturePendingFlag.set(false)
    }

    override fun analyze(imageProxy: ImageProxy) {
        try {
            if (!isMonitoringProvider()) {
                resetCycle()
                return
            }

            val now = SystemClock.elapsedRealtime()
            // Throttle to ~4.5 fps for cool thermals and smooth performance on Galaxy A11 / Tab A7.
            if (now - lastAnalyzedAtMs < FRAME_INTERVAL_MS) {
                return
            }
            lastAnalyzedAtMs = now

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

            if (isBusyCapturingProvider() || capturePendingFlag.get()) {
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

            if (stableFrames >= required && capturePendingFlag.compareAndSet(false, true)) {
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
                onAutoCaptureTriggered(snapshot)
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
    }
}
