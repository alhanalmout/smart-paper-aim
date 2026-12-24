package com.example

import com.example.diagnostics.DiagnosticsHelper
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageRecord
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.PipelineTrace
import com.example.tools.ToolIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsHelperTest {

    @Test
    fun classifyAiError_detectsAppCheck403() {
        val hint = DiagnosticsHelper.classifyAiError("HTTP 403: App Check token invalid")
        assertTrue(hint.contains("App Check", ignoreCase = true))
        assertTrue(hint.contains("Manage debug tokens", ignoreCase = true))
    }

    @Test
    fun classifyAiError_detectsQuota429() {
        val hint = DiagnosticsHelper.classifyAiError("RESOURCE_EXHAUSTED: 429 quota exceeded")
        assertTrue(hint.contains("quota", ignoreCase = true) || hint.contains("429"))
    }

    @Test
    fun classifyAiError_detectsTimeout() {
        val hint = DiagnosticsHelper.classifyAiError("Request timed out after 35000ms")
        assertTrue(hint.contains("timed out", ignoreCase = true))
    }

    @Test
    fun classifyAiError_detectsNetworkOffline() {
        val hint = DiagnosticsHelper.classifyAiError("Unable to resolve host firebasevertexai.googleapis.com")
        assertTrue(hint.contains("internet", ignoreCase = true))
    }

    @Test
    fun classifyAppCheckError_detectsAttestationFailure() {
        val hint = DiagnosticsHelper.classifyAppCheckError("403 attestation failed")
        assertTrue(hint.contains("Manage debug tokens", ignoreCase = true))
    }

    @Test
    fun classifyAppCheckError_detectsOffline() {
        val hint = DiagnosticsHelper.classifyAppCheckError("UnknownHostException: offline")
        assertTrue(hint.contains("internet", ignoreCase = true))
    }

    @Test
    fun buildLastSolveSummary_nullTraceReturnsNoSolve() {
        val summary = DiagnosticsHelper.buildLastSolveSummary(null)
        assertFalse(summary.hasSolve)
        assertEquals("NO_SOLVE_YET", summary.overallStatus)
        assertNull(summary.totalDurationMs)
        assertNull(summary.initialSolveMs)
        assertNull(summary.guidedGenerationMs)
        assertNull(summary.persistenceMs)
        assertEquals("Not recorded", DiagnosticsHelper.formatDurationMs(null))
        assertEquals("0 ms", DiagnosticsHelper.formatDurationMs(0L))
    }

    @Test
    fun buildLastSolveSummary_distinguishesMissingFromZeroMsAndConfirmedOnlyOnExecuted() {
        val traceWithoutPersist = PipelineTrace(
            traceId = "sp_a1b2c3d4",
            stages = listOf(
                PipelineStageRecord(PipelineStage.INITIAL_EXTRACTION, PipelineStageStatus.EXECUTED, durationMs = 0L),
                PipelineStageRecord(PipelineStage.GUIDED_SOLUTION_GENERATION, PipelineStageStatus.SKIPPED, durationMs = 0L),
                PipelineStageRecord(PipelineStage.RESULTS_HANDOFF, PipelineStageStatus.EXECUTED, durationMs = 0L),
            ),
            guidedPassTriggerReason = "direct_single_pass_sufficient",
            totalDurationMs = 0L,
        )
        val unconfirmed = DiagnosticsHelper.buildLastSolveSummary(traceWithoutPersist)
        assertTrue(unconfirmed.hasSolve)
        assertEquals(0L, unconfirmed.initialSolveMs)
        assertEquals("0 ms", DiagnosticsHelper.formatDurationMs(unconfirmed.initialSolveMs))
        assertNull(unconfirmed.guidedGenerationMs)
        assertNull(unconfirmed.persistenceMs)
        assertEquals("Not recorded", unconfirmed.persistenceStatus)
        assertEquals("COMPLETED_UNCONFIRMED_SAVE", unconfirmed.overallStatus)

        val tracePersistExecuted = traceWithoutPersist.copy(
            stages = traceWithoutPersist.stages + PipelineStageRecord(
                PipelineStage.HISTORY_PERSISTENCE,
                PipelineStageStatus.EXECUTED,
                durationMs = 42L,
            )
        )
        val confirmed = DiagnosticsHelper.buildLastSolveSummary(tracePersistExecuted)
        assertEquals("Confirmed", confirmed.persistenceStatus)
        assertEquals("SUCCEEDED", confirmed.overallStatus)

        val tracePersistFailed = traceWithoutPersist.copy(
            stages = traceWithoutPersist.stages + PipelineStageRecord(
                PipelineStage.HISTORY_PERSISTENCE,
                PipelineStageStatus.FAILED,
                durationMs = 17L,
            ),
            failedStage = PipelineStage.HISTORY_PERSISTENCE,
            failureReasonSafe = "persistence_error",
        )
        val syncFailed = DiagnosticsHelper.buildLastSolveSummary(tracePersistFailed)
        assertEquals("Failed", syncFailed.persistenceStatus)
        assertEquals("SYNC_FAILED", syncFailed.overallStatus)
        assertEquals("history_persistence", syncFailed.failedStage)
    }

    @Test
    fun buildLastSolveSummary_handlesUnavailableFailedAndCancelledAndExactLabel() {
        val cancelledTrace = PipelineTrace(
            traceId = "sp_deadbeef",
            stages = listOf(
                PipelineStageRecord(PipelineStage.INITIAL_EXTRACTION, PipelineStageStatus.CANCELLED, durationMs = 50L),
                PipelineStageRecord(PipelineStage.GUIDED_SOLUTION_GENERATION, PipelineStageStatus.UNAVAILABLE, durationMs = -1L),
            ),
            failedStage = PipelineStage.INITIAL_EXTRACTION,
            failureReasonSafe = "CancellationException",
            totalDurationMs = 55L,
        )
        val summary = DiagnosticsHelper.buildLastSolveSummary(cancelledTrace)
        assertEquals("CANCELLED", summary.overallStatus)
        assertEquals("UNAVAILABLE", summary.guidedGenerationStatus)
        assertNull(summary.guidedGenerationMs)
        assertEquals("cancelled", summary.failureCategory)
        assertEquals("initial_extraction", summary.failedStage)

        val report = DiagnosticsHelper.formatDiagnosticTimingReport(
            summary = summary,
            appVersionName = "1.0.0",
            appVersionCode = 1,
            androidApiLevel = 31,
        )
        assertTrue(report.contains("Initial Solve Stage (includes image preparation)"))
        assertFalse(report.contains("Gemini network latency", ignoreCase = true))
        assertTrue(report.contains("excludes Sample Worksheet Test"))
        assertTrue(report.contains("Guided Generation: Unavailable"))
    }

    @Test
    fun formatDiagnosticTimingReport_blocksMaliciousInputsAcrossAllAllowlistedFields() {
        val maliciousTrace = PipelineTrace(
            traceId = "user@example.com-uid12345",
            stages = listOf(
                PipelineStageRecord(PipelineStage.INITIAL_EXTRACTION, PipelineStageStatus.EXECUTED, durationMs = 123L),
            ),
            modelFailoverCount = 1,
            finalModelUsed = "gemini-3.5-flash-lite;bob@corp.com/AIza",
            primaryDomains = listOf("mathematics", "SECRET_EMAIL=alice@secret.org", "Solve 2x+5=17"),
            toolIdsUsed = listOf(ToolIds.NUMERICAL_COMPUTATION, "AIzaSyFAKEKEY1234567890"),
            verificationStatuses = listOf("verified", "eyJhbGciOiJIUzI1NiJ9.payload.sig"),
            guidedPassTriggerReason = "executed_tool_output,/data/user/0/com.example/files/captures/img.jpg",
            failedStage = null,
            failureReasonSafe = "Exception: Bearer tok_secret for bob@corp.com at https://evil.test",
            totalDurationMs = 200L,
        )
        val summary = DiagnosticsHelper.buildLastSolveSummary(maliciousTrace)
        val report = DiagnosticsHelper.formatDiagnosticTimingReport(
            summary = summary,
            appVersionName = "1.0;bob@corp.com/AIza",
            appVersionCode = 2,
            androidApiLevel = 36,
        )

        assertEquals("omitted", summary.traceId)
        assertEquals("unknown_stage", summary.failedStage)
        assertEquals("unexpected_error", summary.failureCategory)
        assertEquals("unknown_model", summary.finalModelUsed)
        assertEquals(1, summary.modelFailoverCount)
        assertTrue(summary.primaryDomains.contains("mathematics"))
        assertTrue(summary.primaryDomains.contains("unknown_domain"))
        assertTrue(summary.toolIdsUsed.contains(ToolIds.NUMERICAL_COMPUTATION))
        assertTrue(summary.toolIdsUsed.contains("unknown_tool"))
        assertTrue(summary.verificationStatuses.contains("verified"))
        assertTrue(summary.verificationStatuses.contains("unknown_status"))

        val forbidden = listOf(
            "alice@secret.org",
            "bob@corp.com",
            "user@example.com",
            "uid12345",
            "Solve 2x+5=17",
            "AIzaSyFAKEKEY",
            "eyJhbGciOi",
            "/data/user/0/",
            "Bearer tok_secret",
            "https://evil.test",
        )
        for (secret in forbidden) {
            assertFalse("Report leaked forbidden token: $secret\n$report", report.contains(secret))
        }
    }

    @Test
    fun buildLastSolveSummary_preservesAllowedModelNamesAndSeparatesFailoversFromPresentationFallbacks() {
        val trace = PipelineTrace(
            traceId = "sp_cafe1234",
            stages = listOf(
                PipelineStageRecord(PipelineStage.INITIAL_EXTRACTION, PipelineStageStatus.EXECUTED, durationMs = 240L),
                PipelineStageRecord(PipelineStage.GUIDED_SOLUTION_GENERATION, PipelineStageStatus.SKIPPED, durationMs = 0L),
                PipelineStageRecord(PipelineStage.RESULTS_HANDOFF, PipelineStageStatus.EXECUTED, durationMs = 5L),
                PipelineStageRecord(PipelineStage.HISTORY_PERSISTENCE, PipelineStageStatus.EXECUTED, durationMs = 30L),
            ),
            fallbackUsedCount = 2,
            modelFailoverCount = 1,
            finalModelUsed = DiagnosticsHelper.FALLBACK_MODEL_NAME,
            geminiCallCount = 1,
            guidedPassTriggerReason = "direct_single_pass_sufficient",
            totalDurationMs = 310L,
        )
        val summary = DiagnosticsHelper.buildLastSolveSummary(trace)
        assertEquals(2, summary.fallbackUsedCount)
        assertEquals(1, summary.modelFailoverCount)
        assertEquals(DiagnosticsHelper.FALLBACK_MODEL_NAME, summary.finalModelUsed)

        val report = DiagnosticsHelper.formatDiagnosticTimingReport(summary, "1.2.3", 5, 31)
        assertTrue(report.contains("Presentation Fallbacks: 2"))
        assertTrue(report.contains("Model Failovers: 1"))
        assertTrue(report.contains("Final Model: ${DiagnosticsHelper.FALLBACK_MODEL_NAME}"))
    }
}
