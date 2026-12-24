package com.example

import android.graphics.Bitmap
import com.example.ai.GeminiPaperSolver
import com.example.camera.PaperImageProcessor
import com.example.data.PreferredLanguage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BitmapSafetyAndCaptureRecoveryTest {

    @Test
    fun recycledBitmap_handledGracefullyWithoutCrash() = runTest {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.recycle()
        assertTrue(bitmap.isRecycled)

        // 1. PaperImageProcessor should catch/reject recycled bitmap cleanly
        var thrown = false
        try {
            PaperImageProcessor.analyzeBitmap(bitmap)
        } catch (e: IllegalStateException) {
            thrown = true
            assertTrue(e.message?.contains("recycled", ignoreCase = true) == true)
        }
        assertTrue(thrown)

        // 2. GeminiPaperSolver.solvePaperImage should return typed INVALID_BITMAP failure on recycled bitmap
        val solver = GeminiPaperSolver()
        val result = solver.solvePaperImage(bitmap, PreferredLanguage.ENGLISH) {}
        assertTrue(result.isFailure)
        val solverErr = result.exceptionOrNull() as? com.example.ai.SolverFailureException
        assertTrue(solverErr != null)
        assertTrue(solverErr?.category == com.example.ai.SolverFailureCategory.INVALID_BITMAP)
        assertTrue(solverErr?.message?.contains("recycled", ignoreCase = true) == true)
    }

    @Test
    fun paperAnalyzer_resetsCapturePendingFlagOnTimeout() {
        var nowMs = 1_000L
        val timedOutTokens = mutableListOf<Long>()
        val analyzer = com.example.camera.PaperAnalyzer(
            settingsProvider = { com.example.data.DetectionSettings() },
            knownHashesProvider = { emptySet() },
            isMonitoringProvider = { true },
            isBusyCapturingProvider = { false },
            onStatusUpdate = {},
            onAutoCaptureTriggered = {},
            onPendingCaptureTimedOut = { timedOutTokens.add(it) },
            pendingTimeoutMs = 10_000L,
            clockMs = { nowMs },
        )

        val token1 = analyzer.tryBeginCapture()
        assertTrue(token1 != null && token1 > 0L)
        assertTrue(analyzer.isCapturePending())

        // Advancing beyond 10s expires token1 cleanly
        nowMs += 10_001L
        val expiredToken = analyzer.expirePendingCaptureIfTimedOut()
        assertTrue(expiredToken == token1)
        assertFalse(analyzer.isCapturePending())
        assertTrue(timedOutTokens == listOf(token1!!))

        // New capture starts with higher monotonic token, and resetCycle clears it
        val token2 = analyzer.tryBeginCapture()
        assertTrue(token2 != null && token2 > token1)
        assertTrue(analyzer.isCapturePending())

        analyzer.resetCycle()
        assertFalse(analyzer.isCapturePending())
        assertFalse(analyzer.completeCapture(token2!!))
    }
}
