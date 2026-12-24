package com.example.pipeline

import android.graphics.Bitmap
import com.example.ai.PaperSolutionResult
import com.example.ai.VisualUnderstandingResult
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.OrchestrationResult
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationPlan
import com.example.ui.solution.ParsedSolution
import com.example.verification.CorrectionHistory
import com.example.verification.VerificationReport
import org.json.JSONArray
import org.json.JSONObject

/**
 * Clean solver gateway decoupling the runtime pipeline from concrete Firebase/Gemini networking
 * so deterministic end-to-end tests can inject fake solvers without live Gemini calls.
 */
interface PaperSolverGateway {
    suspend fun solvePaperImage(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit = {},
    ): Result<PaperSolutionResult>

    /**
     * Optional conditional reasoning-guided generation pass.
     * Receives the original image plus structured Phase 4-6 planning, domain intelligence,
     * and verified tool outputs. Returns null when the gateway does not implement a guided pass.
     */
    suspend fun generateGuidedSolution(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        guidance: GenerationGuidanceBundle,
        onProgress: (String) -> Unit = {},
    ): Result<PaperSolutionResult>? = null
}

/**
 * Ordered stages of the integrated Smart Paper AI runtime workflow.
 */
enum class PipelineStage(val key: String) {
    IMAGE_PROCESSING("image_processing"),
    INITIAL_EXTRACTION("initial_extraction"),
    QUESTION_AND_VISUAL_UNDERSTANDING("question_and_visual_understanding"),
    AUTONOMOUS_ORCHESTRATION("autonomous_orchestration"),
    PROBLEM_ANALYSIS_AND_DECOMPOSITION("problem_analysis_and_decomposition"),
    DOMAIN_INTELLIGENCE("domain_intelligence"),
    REASONING_PLANNING("reasoning_planning"),
    TOOL_SELECTION_AND_EXECUTION("tool_selection_and_execution"),
    GUIDED_SOLUTION_GENERATION("guided_solution_generation"),
    SOLUTION_GENERATION("solution_generation"),
    UNIVERSAL_VERIFICATION("universal_verification"),
    BOUNDED_SELF_CORRECTION("bounded_self_correction"),
    ADAPTIVE_PRESENTATION("adaptive_presentation"),
    RESULTS_HANDOFF("results_handoff"),
    HISTORY_PERSISTENCE("history_persistence"),
}

enum class PipelineStageStatus(val key: String) {
    EXECUTED("executed"),
    SKIPPED("skipped"),
    UNAVAILABLE("unavailable"),
    FAILED("failed"),
    CANCELLED("cancelled"),
}

/**
 * Non-sensitive record describing execution of one pipeline stage.
 * Never stores raw user text, images, API keys, auth tokens, or private chain-of-thought.
 */
data class PipelineStageRecord(
    val stage: PipelineStage,
    val status: PipelineStageStatus,
    val questionIndex: Int? = null,
    val durationMs: Long = 0L,
    val reason: String = "",
)

/**
 * Safe, structured diagnostic trace summarizing a single pipeline run.
 */
data class PipelineTrace(
    val traceId: String,
    val stages: List<PipelineStageRecord>,
    val toolIdsUsed: List<String> = emptyList(),
    val toolStatuses: Map<String, String> = emptyMap(),
    val domainEnginesUsed: List<String> = emptyList(),
    val primaryDomains: List<String> = emptyList(),
    val verificationStatuses: List<String> = emptyList(),
    val correctionAttemptedCount: Int = 0,
    val correctionAppliedCount: Int = 0,
    val presentationProfileIds: List<String> = emptyList(),
    val presentationIntegrityAllValid: Boolean = true,
    val fallbackUsedCount: Int = 0,
    val modelFailoverCount: Int = 0,
    val finalModelUsed: String = "none",
    val failedStage: PipelineStage? = null,
    val failureReasonSafe: String = "",
    val geminiCallCount: Int = 0,
    val parseCount: Int = 0,
    val guidedPassExecuted: Boolean = false,
    val guidedPassTriggerReason: String = "",
    val compactSchemaFallbackUsed: Boolean = false,
    val totalDurationMs: Long = 0L,
) {
    fun countStageExecutions(stage: PipelineStage, questionIndex: Int? = null): Int =
        stages.count {
            it.stage == stage &&
                it.status == PipelineStageStatus.EXECUTED &&
                (questionIndex == null || it.questionIndex == questionIndex)
        }

    fun hasStage(stage: PipelineStage): Boolean = stages.any { it.stage == stage }

    /**
     * Produces a strictly compact, non-sensitive JSON summary suitable for Firestore persistence
     * and diagnostics display without duplicating solution text, images, or private reasoning.
     */
    fun toSafeSummaryJson(maxBytes: Int = 1_200): String {
        val safeModel = sanitizeModelForSummary(finalModelUsed)
        val safeFailureToken = failureReasonSafe.trim().takeIf {
            SAFE_SUMMARY_TOKEN_REGEX.matches(it)
        }.orEmpty()
        val obj = JSONObject().apply {
            put("traceId", traceId.take(24))
            put("stages", JSONArray(stages.map { "${it.stage.key}:${it.status.key}" }.distinct()))
            put("tools", JSONArray(toolIdsUsed.distinct().take(12)))
            put("engines", JSONArray(domainEnginesUsed.distinct().take(12)))
            put("domains", JSONArray(primaryDomains.distinct().take(8)))
            put("verStatuses", JSONArray(verificationStatuses.take(16)))
            put("corrAttempted", correctionAttemptedCount)
            put("corrApplied", correctionAppliedCount)
            put("profiles", JSONArray(presentationProfileIds.distinct().take(8)))
            put("integrityOk", presentationIntegrityAllValid)
            put("fallbacks", fallbackUsedCount)
            put("modelFailovers", modelFailoverCount.coerceAtLeast(0))
            if (compactSchemaFallbackUsed) put("compactFallback", true)
            if (safeModel != "none") put("finalModel", safeModel)
            if (failedStage != null) put("failedStage", failedStage.key)
            if (safeFailureToken.isNotEmpty()) put("failureReason", safeFailureToken)
            put("geminiCalls", geminiCallCount)
            put("parses", parseCount)
            put("guidedPass", guidedPassExecuted)
            if (guidedPassTriggerReason.isNotBlank()) put("guidedTrigger", guidedPassTriggerReason.take(80))
            put("durationMs", totalDurationMs)
        }
        val compact = obj.toString()
        if (compact.toByteArray(Charsets.UTF_8).size <= maxBytes) return compact
        return JSONObject().apply {
            put("traceId", traceId.take(16))
            put("verStatuses", JSONArray(verificationStatuses.take(8)))
            put("corrApplied", correctionAppliedCount)
            put("integrityOk", presentationIntegrityAllValid)
            put("modelFailovers", modelFailoverCount.coerceAtLeast(0))
            if (safeModel != "none") put("finalModel", safeModel)
            if (failedStage != null) put("failedStage", failedStage.key)
            if (safeFailureToken.isNotEmpty()) put("failureReason", safeFailureToken)
            put("geminiCalls", geminiCallCount)
            put("durationMs", totalDurationMs)
        }.toString()
    }

    private companion object {
        val SAFE_SUMMARY_TOKEN_REGEX = Regex("^[A-Za-z0-9_]{1,40}$")

        fun sanitizeModelForSummary(raw: String): String = when (raw.trim()) {
            "gemini-4-hydrogen" -> "gemini-4-hydrogen"
            "gemini-3.5-flash-lite" -> "gemini-3.5-flash-lite"
            "none", "" -> "none"
            else -> "unknown_model"
        }
    }
}

/**
 * Full in-memory pipeline output for one question within a solved paper.
 */
data class QuestionPipelineResult(
    val questionIndex: Int,
    val question: SolvedQuestion,
    val parsedSolution: ParsedSolution,
    val orchestrationResult: OrchestrationResult,
    val verificationReport: VerificationReport,
    val correctionHistory: CorrectionHistory,
    val presentationPlan: PresentationPlan,
    val presentationContext: PresentationContext,
    val visualResult: VisualUnderstandingResult? = null,
)

/**
 * Aggregated runtime result emitted by [SmartPaperPipelineCoordinator].
 */
data class PaperPipelineResult(
    val paperSolution: PaperSolutionResult,
    val questionResults: List<QuestionPipelineResult>,
    val trace: PipelineTrace,
)
