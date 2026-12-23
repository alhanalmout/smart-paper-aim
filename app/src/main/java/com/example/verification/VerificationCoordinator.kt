package com.example.verification

import com.example.domains.DefaultDomainEngineRegistryFactory
import com.example.domains.DomainIntelligenceCoordinator
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.OrchestrationResult
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ProblemUnderstandingEngine

/**
 * Coordinates end-to-end Phase 7 verification and bounded self-correction.
 * Always preserves the original solution and original verification report,
 * records every correction attempt and diff, re-verifies after each change,
 * and stops strictly once verified, non-correctable, or budget exhausted.
 */
class VerificationCoordinator(
    private val engine: UniversalVerificationEngine = UniversalVerificationEngine(),
    private val correctionEngine: BoundedSelfCorrectionEngine = BoundedSelfCorrectionEngine(),
    private val understandingEngine: ProblemUnderstandingEngine = ProblemUnderstandingEngine(),
    private val domainCoordinator: DomainIntelligenceCoordinator = DefaultDomainEngineRegistryFactory.createCoordinator(),
) {

    fun verifyAndCorrect(context: VerificationContext): CorrectionHistory {
        val originalSolution = context.solution
        val originalReport = engine.verify(context.copy(attemptNumber = 0, isCorrectedPass = false))

        val attempts = mutableListOf<CorrectionAttemptRecord>()
        var currentContext = context.copy(attemptNumber = 0, isCorrectedPass = false)
        var currentReport = originalReport
        var budgetExhausted = false
        var stoppedReason: String

        while (true) {
            if (currentReport.overallStatus == ConsolidatedVerificationStatus.VERIFIED) {
                stoppedReason = "Solution verified within policy scope."
                break
            }
            if (currentReport.overallStatus == ConsolidatedVerificationStatus.INSUFFICIENT_DATA) {
                stoppedReason = "Stopped: insufficient or unreadable data cannot be speculatively corrected."
                break
            }
            if (currentReport.overallStatus == ConsolidatedVerificationStatus.NOT_APPLICABLE) {
                stoppedReason = "Stopped: no verification layer applied."
                break
            }
            if (attempts.size >= context.policy.maxCorrectionAttempts) {
                budgetExhausted = currentReport.recommendedCorrectionTrigger
                stoppedReason = if (context.policy.maxCorrectionAttempts == 0) {
                    "Stopped: self-correction disabled (maxCorrectionAttempts = 0)."
                } else {
                    "Stopped: bounded correction budget exhausted (${attempts.size}/${context.policy.maxCorrectionAttempts})."
                }
                break
            }

            val nextAttempt = attempts.size + 1
            val proposal = correctionEngine.proposeCorrection(
                context = currentContext,
                report = currentReport,
                attemptNumber = nextAttempt,
            )

            if (proposal == null) {
                stoppedReason = "Stopped: no safe, non-speculative, evidence-backed correction proposal available."
                break
            }

            val correctedContext = currentContext.copy(
                solution = proposal.correctedSolution,
                attemptNumber = nextAttempt,
                isCorrectedPass = true,
            )
            val afterReport = engine.verify(correctedContext)
            val summary = "Attempt $nextAttempt (${proposal.changes.size} change(s)): ${currentReport.overallStatus.key} -> ${afterReport.overallStatus.key}"

            attempts.add(
                CorrectionAttemptRecord(
                    attemptNumber = nextAttempt,
                    proposal = proposal,
                    beforeReport = currentReport,
                    afterReport = afterReport,
                    applied = true,
                    outcomeSummary = summary,
                )
            )

            val madeProgress = afterReport.overallStatus != currentReport.overallStatus ||
                afterReport.invalidFindings.size < currentReport.invalidFindings.size

            currentContext = correctedContext
            currentReport = afterReport

            if (!madeProgress) {
                stoppedReason = "Stopped after attempt $nextAttempt: correction did not reduce invalid findings."
                break
            }
        }

        return CorrectionHistory(
            originalSolution = originalSolution,
            originalReport = originalReport,
            attempts = attempts,
            finalSolution = currentContext.solution,
            finalReport = currentReport,
            stoppedReason = stoppedReason,
            budgetExhausted = budgetExhausted,
        )
    }

    /**
     * Convenience bridge allowing Phase 4 [OrchestrationResult] callers to verify a candidate
     * solution without altering existing Phase 4-6 runtime flows.
     */
    fun verifyFromOrchestration(
        result: OrchestrationResult,
        solution: CandidateSolution,
        policy: VerificationPolicy = VerificationPolicy(),
        toolRegistry: com.example.tools.ToolRegistry = com.example.tools.DefaultToolRegistryFactory.createDefault(),
    ): CorrectionHistory {
        val input = ProblemInput(
            questionNumber = result.understanding.questionNumber,
            problemText = result.understanding.originalStatement,
            sourceQuestion = result.understanding.sourceQuestion,
            visualResult = result.understanding.visualResult,
            imageQuality = result.understanding.imageQuality,
            mathVerificationRawJson = result.understanding.mathVerificationRawJson,
            programmingVerificationRawJson = result.understanding.programmingVerificationRawJson,
        )
        return verifyAndCorrect(
            VerificationContext(
                problemInput = input,
                understanding = result.understanding,
                domainIntelligence = result.domainIntelligence ?: result.analysis.domainIntelligence,
                solution = solution,
                policy = policy,
                toolRegistry = toolRegistry,
                mathVerificationJson = result.understanding.mathVerificationRawJson
                    .takeIf { it.isNotBlank() }?.let { runCatching { org.json.JSONObject(it) }.getOrNull() },
                programmingVerificationJson = result.understanding.programmingVerificationRawJson
                    .takeIf { it.isNotBlank() }?.let { runCatching { org.json.JSONObject(it) }.getOrNull() },
            )
        )
    }

    /**
     * Convenience builder constructing a [VerificationContext] straight from raw [ProblemInput]
     * and [CandidateSolution] using existing Phase 4 & 6 engines.
     */
    fun buildContext(
        problemInput: ProblemInput,
        solution: CandidateSolution,
        policy: VerificationPolicy = VerificationPolicy(),
        toolRegistry: com.example.tools.ToolRegistry = com.example.tools.DefaultToolRegistryFactory.createDefault(),
        toolExecutionManager: com.example.tools.ToolExecutionManager? = null,
        mathVerificationJson: org.json.JSONObject? = null,
        programmingVerificationJson: org.json.JSONObject? = null,
        visualExtractionJson: org.json.JSONObject? = null,
    ): VerificationContext {
        val understanding = understandingEngine.understand(problemInput)
        val domainIntel = domainCoordinator.analyze(understanding)
        return VerificationContext(
            problemInput = problemInput,
            understanding = understanding,
            domainIntelligence = domainIntel,
            solution = solution,
            policy = policy,
            toolRegistry = toolRegistry,
            toolExecutionManager = toolExecutionManager,
            mathVerificationJson = mathVerificationJson,
            programmingVerificationJson = programmingVerificationJson,
            visualExtractionJson = visualExtractionJson,
        )
    }
}
