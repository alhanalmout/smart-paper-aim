package com.example.camera

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class OfflinePendingCapture(
    val token: Long,
    val analyzerToken: Long? = null,
)

/**
 * Thread-safe capture state coordinator for [OfflineMonitorScreen] using monotonic generation tokens,
 * atomic pending capture tracking, timeout watchdogs, and balanced cleanup when bitmap analysis
 * or local JPEG saving fails.
 */
class OfflineCaptureCoordinator(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val captureTimeoutMs: Long = PaperAnalyzer.DEFAULT_PENDING_TIMEOUT_MS,
    private val analyzeBitmapFn: (Bitmap) -> FrameAnalysisMetrics = { PaperImageProcessor.analyzeBitmap(it) },
    private val saveCaptureFn: (Context, Bitmap, String) -> String? = { ctx, bmp, key ->
        PaperImageProcessor.saveCaptureJpeg(ctx, bmp, key)
    },
) {
    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private val activeCapture = AtomicReference<OfflinePendingCapture?>(null)
    private val watchdogs = mutableMapOf<Long, Job>()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _knownHashes = MutableStateFlow<Set<String>>(emptySet())
    val knownHashes: StateFlow<Set<String>> = _knownHashes.asStateFlow()

    private val _localCaptureCount = MutableStateFlow(0)
    val localCaptureCount: StateFlow<Int> = _localCaptureCount.asStateFlow()

    private val _lastLocalStatus = MutableStateFlow("Ready for local paper detection.")
    val lastLocalStatus: StateFlow<String> = _lastLocalStatus.asStateFlow()

    fun isMonitoringActive(): Boolean = _isMonitoring.value

    fun setMonitoring(active: Boolean) {
        _isMonitoring.value = active
    }

    fun isCaptureBusy(): Boolean = activeCapture.get() != null

    fun currentCaptureToken(): Long? = activeCapture.get()?.token

    fun currentKnownHashes(): Set<String> = _knownHashes.value

    fun updateStatus(message: String) {
        _lastLocalStatus.value = message
    }

    fun beginCapture(
        analyzerToken: Long? = null,
        onTimeout: (Long) -> Unit = {},
    ): Long? {
        val token: Long
        synchronized(stateLock) {
            if (activeCapture.get() != null) return null
            token = generation.incrementAndGet()
            activeCapture.set(OfflinePendingCapture(token = token, analyzerToken = analyzerToken))
            _isCapturing.value = true
        }
        val watchdog = scope.launch {
            delay(captureTimeoutMs)
            if (expireCaptureIfTokenMatches(token)) {
                _lastLocalStatus.value = "Capture timed out — ready to try again."
                onTimeout(token)
            }
        }
        synchronized(stateLock) {
            if (activeCapture.get()?.token == token) {
                watchdogs[token] = watchdog
            } else {
                watchdog.cancel()
            }
        }
        return token
    }

    fun completeWithBitmap(
        token: Long,
        bitmap: Bitmap,
        snapshotHashHex: String?,
        sourceLabel: String,
        onAnalyzerComplete: () -> Unit = {},
    ): Job? {
        if (activeCapture.get()?.token != token) {
            return null
        }
        return scope.launch {
            try {
                if (activeCapture.get()?.token != token) {
                    return@launch
                }
                if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                    _lastLocalStatus.value = "Captured image is invalid or recycled."
                    return@launch
                }
                val resolvedHash = if (!snapshotHashHex.isNullOrBlank()) {
                    snapshotHashHex
                } else {
                    withContext(defaultDispatcher) {
                        analyzeBitmapFn(bitmap).dHashHex
                    }
                }
                val fileKey = "local_${System.currentTimeMillis()}"
                val savedPath = withContext(ioDispatcher) {
                    saveCaptureFn(appContext, bitmap, fileKey)
                }
                if (savedPath != null) {
                    if (resolvedHash.isNotBlank()) {
                        _knownHashes.value = _knownHashes.value + resolvedHash.uppercase()
                    }
                    _localCaptureCount.value += 1
                    _lastLocalStatus.value =
                        "$sourceLabel saved locally (hash ${resolvedHash.take(6).ifBlank { "—" }}). Cloud AI & sync disabled."
                } else {
                    _lastLocalStatus.value = "Could not save local capture image."
                }
            } catch (e: CancellationException) {
                _lastLocalStatus.value = "Local capture cancelled."
                throw e
            } catch (e: Exception) {
                _lastLocalStatus.value = e.localizedMessage ?: "Failed to analyze captured image."
            } finally {
                if (releaseCaptureToken(token)) {
                    onAnalyzerComplete()
                }
            }
        }
    }

    fun failCapture(
        token: Long,
        errorMessage: String,
        onAnalyzerComplete: () -> Unit = {},
    ): Boolean {
        val released = releaseCaptureToken(token)
        if (released) {
            _lastLocalStatus.value = errorMessage
            onAnalyzerComplete()
        }
        return released
    }

    fun onAnalyzerTimeout(analyzerToken: Long): Boolean {
        val current = activeCapture.get() ?: return false
        if (current.analyzerToken != analyzerToken) return false
        val released = releaseCaptureToken(current.token)
        if (released) {
            _lastLocalStatus.value = "Capture timed out — ready to try again."
        }
        return released
    }

    private fun expireCaptureIfTokenMatches(token: Long): Boolean = releaseCaptureToken(token)

    private fun releaseCaptureToken(token: Long): Boolean {
        synchronized(stateLock) {
            val current = activeCapture.get() ?: return false
            if (current.token != token) return false
            activeCapture.set(null)
            _isCapturing.value = false
            watchdogs.remove(token)?.cancel()
            return true
        }
    }
}
