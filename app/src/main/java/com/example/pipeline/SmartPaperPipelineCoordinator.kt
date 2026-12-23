package com.example.pipeline

import android.graphics.Bitmap
import com.example.ai.PaperSolutionResult
import com.example.ai.QuestionExtractionArtifacts
import com.example.ai.VisualUnderstandingResult
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.OrchestrationResult
import com.example.orchestrator.ProblemInput
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.PresentationContext
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolRegistry
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock
import com.example.verification.CandidateSolution
import com.example.verification.VerificationContext
import com.example.verification.VerificationCoordinator
import com.example.verification.VerificationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.util.UUID

/**
 * Integrated Phase 9 Runtime Pipeline Coordinator connecting existing Phase 1-8 engines
 * into a single deterministic, non-duplicative execution workflow:
 *
 * Image Processing -> Solution Generation (single Gemini call) -> Question & Visual Understanding
 * -> Autonomous Orchestration (Problem Analysis, Decomposition, Domain Intelligence,
 *    Reasoning Planning, Tool Selection & Execution)
 * -> Universal Verification -> Bounded Self-Correction -> Adaptive Presentation -> Results Handoff
 *
 * Does NOT duplicate or reimplement any existing Phase 1-8 engine logic, never logs sensitive
 * content or private chain-of-thought, and propagates coroutine cancellation cleanly.
 */
class SmartPaperPipelineCoordinator(
    private val solver: PaperSolverGateway,
    private val toolRegistry: ToolRegistry = DefaultToolRegistryFactory.createDefault(),
    private val toolExecutionManager: ToolExecutionManager = ToolExecutionManager(toolRegistry),
    private val orchestrator: AutonomousDecisionEngine = AutonomousDecisionEngine(
        toolRegistry = toolRegistry,
        toolExecutionManager = toolExecutionManager,
    ),
    private val verificationCoordinator: VerificationCoordinator = VerificationCoordinator(),
    private val presentationEngine: AdaptivePresentationEngine = AdaptivePresentationEngine(),
    private val verificationPolicy: VerificationPolicy = VerificationPolicy(),
    private val solutionParser: (SolvedQuestion) -> ParsedSolution = DEFAULT_PARSER,
) {

    suspend fun execute(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit = {},
        traceId: String = newTraceId(),
    ): Result<PaperPipelineResult> {
        val startedNs = System.nanoTime()
        val stageRecords = mutableListOf<PipelineStageRecord>()
        var geminiCallCount = 0

        // Stage 1: Single solution generation call (delegates image preprocessing to PaperImageProcessor)
        val solveStart = System.nanoTime()
        onProgress("Analyzing paper with Gemini…")
        val solveResult = try {
            currentCoroutineContext().ensureActive()
            geminiCallCount++
            solver.solvePaperImage(
                bitmap = bitmap,
                preferredLanguage = preferredLanguage,
                onProgress = onProgress,
            )
        } catch (e: CancellationException) {
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.SOLUTION_GENERATION,
                    status = PipelineStageStatus.CANCELLED,
                    durationMs = elapsedMs(solveStart),
                    reason = "Cancelled during solution generation.",
                )
            )
            throw e
        }

        val rawSolution = solveResult.getOrElse { error ->
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.SOLUTION_GENERATION,
                    status = PipelineStageStatus.FAILED,
                    durationMs = elapsedMs(solveStart),
                    reason = error.javaClass.simpleName,
                )
            )
            return Result.failure(error)
        }

        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.IMAGE_PROCESSING,
                status = if (rawSolution.imageQuality != null) {
                    PipelineStageStatus.EXECUTED
                } else {
                    PipelineStageStatus.SKIPPED
                },
                durationMs = 0L,
                reason = if (rawSolution.imageQuality != null) {
                    "prepared_inside_solver_gateway"
                } else {
                    "no_image_quality_metadata"
                },
            )
        )
        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.SOLUTION_GENERATION,
                status = PipelineStageStatus.EXECUTED,
                durationMs = elapsedMs(solveStart),
                reason = "Model=${rawSolution.modelUsed}; questions=${rawSolution.questions.size}",
            )
        )

        return try {
            val pipelineResult = processSolvedPaper(
                paperSolution = rawSolution,
                traceId = traceId,
                startedNs = startedNs,
                initialStages = stageRecords,
                geminiCallCount = geminiCallCount,
                onProgress = onProgress,
            )
            Result.success(pipelineResult)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Runs Phases 4-8 cleanly over an already-generated [PaperSolutionResult] without making
     * any additional Gemini calls. Exposed for retries and deterministic integration testing.
     */
    suspend fun processSolvedPaper(
        paperSolution: PaperSolutionResult,
        traceId: String = newTraceId(),
        startedNs: Long = System.nanoTime(),
        initialStages: List<PipelineStageRecord> = emptyList(),
        geminiCallCount: Int = 0,
        onProgress: (String) -> Unit = {},
    ): PaperPipelineResult {
        val stageRecords = initialStages.toMutableList()
        val toolIdsUsed = linkedSetOf<String>()
        val toolStatuses = linkedMapOf<String, String>()
        val domainEnginesUsed = linkedSetOf<String>()
        val primaryDomains = mutableListOf<String>()
        val verificationStatuses = mutableListOf<String>()
        val presentationProfileIds = mutableListOf<String>()
        var correctionAttemptedCount = 0
        var correctionAppliedCount = 0
        var fallbackUsedCount = 0
        var allIntegrityValid = true
        var parseCount = 0
        var failedStage: PipelineStage? = null
        var failureReasonSafe = ""

        val questionResults = mutableListOf<QuestionPipelineResult>()
        val enrichedQuestions = mutableListOf<SolvedQuestion>()

        for ((index, rawQuestion) in paperSolution.questions.withIndex()) {
            currentCoroutineContext().ensureActive()
            val artifacts = paperSolution.questionArtifacts.getOrNull(index)
            val visualResult: VisualUnderstandingResult? = artifacts?.visualValidation

            // Parse ONCE per question and reuse the exact same ParsedSolution across verification & presentation
            val initialParsed = solutionParser(rawQuestion)
            parseCount++

            // Stage: Question & Visual Understanding
            val vuStart = System.nanoTime()
            val problemInput = ProblemInput(
                questionNumber = rawQuestion.number.ifBlank { "Q${index + 1}" },
                problemText = rawQuestion.questionText,
                subjectHint = paperSolution.subject,
                questionTypeHint = rawQuestion.questionType,
                sourceQuestion = artifacts?.preAnnotationQuestion ?: rawQuestion,
                visualResult = visualResult,
                imageQuality = paperSolution.imageQuality,
                mathVerificationRawJson = artifacts?.mathVerificationRawJson.orEmpty(),
                programmingVerificationRawJson = artifacts?.programmingVerificationRawJson.orEmpty(),
                extraTables = visualResult?.tables.orEmpty(),
                codeSnippets = initialParsed.blocks
                    .filterIsInstance<SolutionBlock.Code>()
                    .map { it.code },
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.QUESTION_AND_VISUAL_UNDERSTANDING,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = elapsedMs(vuStart),
                    reason = if (visualResult != null) {
                        "uncertainty=${visualResult.overallUncertainty.key}"
                    } else {
                        "no_visual_metadata"
                    },
                )
            )

            currentCoroutineContext().ensureActive()
            onProgress("Analyzing & verifying ${problemInput.questionNumber}…")

            // Stages: Autonomous Orchestration, Problem Analysis/Decomposition, Domain Intelligence,
            // Reasoning Planning, Tool Selection & Execution (single orchestrate() call)
            val orchStart = System.nanoTime()
            val orchestrationResult: OrchestrationResult = orchestrator.orchestrate(problemInput)
            val orchMs = elapsedMs(orchStart)

            primaryDomains.add(orchestrationResult.understanding.primaryDomain.key)
            val executedDomainEngines = orchestrationResult.domainIntelligence?.engineResults
                ?.map { it.engineId }
                .orEmpty()
            domainEnginesUsed.addAll(executedDomainEngines)

            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.AUTONOMOUS_ORCHESTRATION,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = orchMs,
                    reason = "domain=${orchestrationResult.understanding.primaryDomain.key};intent=${orchestrationResult.understanding.taskIntent.key}",
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.PROBLEM_ANALYSIS_AND_DECOMPOSITION,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = 0L,
                    reason = "complexity=${orchestrationResult.analysis.complexity.name};subproblems=${orchestrationResult.decomposition.subproblems.size}",
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.DOMAIN_INTELLIGENCE,
                    status = if (executedDomainEngines.isNotEmpty()) PipelineStageStatus.EXECUTED else PipelineStageStatus.SKIPPED,
                    questionIndex = index,
                    durationMs = 0L,
                    reason = if (executedDomainEngines.isNotEmpty()) {
                        "engines=${executedDomainEngines.size};mixed=${orchestrationResult.domainIntelligence?.isMixedDomain == true}"
                    } else {
                        "no_specialized_engine_matched"
                    },
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.REASONING_PLANNING,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = 0L,
                    reason = "steps=${orchestrationResult.reasoningPlan.steps.size};direct=${orchestrationResult.reasoningPlan.isDirectPath}",
                )
            )

            val provList = orchestrationResult.toolProvenance
            val questionToolStatuses = linkedMapOf<String, String>()
            provList.forEach { prov ->
                toolIdsUsed.add(prov.toolId)
            }
            orchestrationResult.capabilityResults.values.forEach { capRes ->
                capRes.toolStatuses.forEach { (toolId, status) ->
                    toolIdsUsed.add(toolId)
                    toolStatuses[toolId] = status.key
                    questionToolStatuses[toolId] = status.key
                }
            }
            val questionToolsExecuted = provList.isNotEmpty() || questionToolStatuses.isNotEmpty()
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.TOOL_SELECTION_AND_EXECUTION,
                    status = if (questionToolsExecuted) {
                        PipelineStageStatus.EXECUTED
                    } else {
                        PipelineStageStatus.SKIPPED
                    },
                    questionIndex = index,
                    durationMs = 0L,
                    reason = "tools_recorded=${provList.size};status_count=${questionToolStatuses.size}",
                )
            )

            currentCoroutineContext().ensureActive()

            // Stage: Universal Verification & Bounded Self-Correction
            val verStart = System.nanoTime()
            val candidateBaseQuestion = artifacts?.preAnnotationQuestion ?: rawQuestion
            val candidateSolution = CandidateSolution(
                questionText = candidateBaseQuestion.questionText,
                steps = candidateBaseQuestion.steps,
                finalAnswer = candidateBaseQuestion.finalAnswer,
                methodologyUsed = orchestrationResult.analysis.applicableMethods.firstOrNull()?.methodName.orEmpty(),
                sourceQuestion = candidateBaseQuestion,
                codeSnippets = initialParsed.blocks
                    .filterIsInstance<SolutionBlock.Code>()
                    .map { it.code },
                tables = visualResult?.tables.orEmpty(),
                metadata = buildMap {
                    put("questionType", candidateBaseQuestion.questionType)
                    put("subject", paperSolution.subject)
                },
            )

            val verificationContext = VerificationContext(
                problemInput = problemInput,
                understanding = orchestrationResult.understanding,
                domainIntelligence = orchestrationResult.domainIntelligence ?: orchestrationResult.analysis.domainIntelligence,
                solution = candidateSolution,
                policy = verificationPolicy,
                toolRegistry = toolRegistry,
                toolExecutionManager = toolExecutionManager,
                visualResult = visualResult,
                imageQuality = paperSolution.imageQuality,
                mathVerificationJson = parseOptionalJsonObject(artifacts?.mathVerificationRawJson),
                programmingVerificationJson = parseOptionalJsonObject(artifacts?.programmingVerificationRawJson),
                visualExtractionJson = parseOptionalJsonObject(artifacts?.visualExtractionRawJson),
            )

            val correctionHistory = verificationCoordinator.verifyAndCorrect(verificationContext)
            val finalReport = correctionHistory.finalReport
            val verMs = elapsedMs(verStart)

            finalReport.toolProvenance.forEach { prov ->
                toolIdsUsed.add(prov.toolId)
            }
            verificationStatuses.add(finalReport.overallStatus.key)
            correctionAttemptedCount += correctionHistory.totalCorrectionsAttempted
            correctionAppliedCount += correctionHistory.totalCorrectionsApplied

            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.UNIVERSAL_VERIFICATION,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = verMs,
                    reason = "status=${finalReport.overallStatus.key};independent=${finalReport.canClaimIndependentlyVerified}",
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.BOUNDED_SELF_CORRECTION,
                    status = if (correctionHistory.totalCorrectionsAttempted > 0) {
                        PipelineStageStatus.EXECUTED
                    } else {
                        PipelineStageStatus.SKIPPED
                    },
                    questionIndex = index,
                    durationMs = 0L,
                    reason = "attempted=${correctionHistory.totalCorrectionsAttempted};applied=${correctionHistory.totalCorrectionsApplied};exhausted=${correctionHistory.budgetExhausted}",
                )
            )

            // Apply evidence-backed correction strictly when non-speculative correction was applied
            // and never erase verification warnings or fabricate VERIFIED status.
            val correctedAnswer = if (correctionHistory.wasCorrected &&
                correctionHistory.finalSolution.finalAnswer.isNotBlank() &&
                !rawQuestion.finalAnswer.startsWith("Unverified", ignoreCase = true)
            ) {
                correctionHistory.finalSolution.finalAnswer
            } else {
                rawQuestion.finalAnswer
            }
            val correctedSteps = if (correctionHistory.wasCorrected &&
                correctionHistory.finalSolution.steps.isNotEmpty()
            ) {
                correctionHistory.finalSolution.steps
            } else {
                rawQuestion.steps
            }

            val updatedBeforeMetadata = rawQuestion.copy(
                finalAnswer = correctedAnswer,
                steps = correctedSteps,
            )

            // Only re-parse if self-correction actually mutated steps/finalAnswer text; otherwise reuse exact initialParsed instance!
            val finalParsed = if (correctedAnswer != rawQuestion.finalAnswer || correctedSteps != rawQuestion.steps) {
                parseCount++
                solutionParser(updatedBeforeMetadata)
            } else {
                initialParsed
            }

            val enrichedQuestion = updatedBeforeMetadata.copy(
                academicDomain = orchestrationResult.understanding.primaryDomain.key,
                taskIntent = orchestrationResult.understanding.taskIntent.key,
                verificationStatus = finalReport.overallStatus.key,
                verificationSummaryJson = PipelineMetadataSerializer.encodeVerificationSummary(finalReport),
                correctionSummaryJson = PipelineMetadataSerializer.encodeCorrectionSummary(correctionHistory),
                visualUncertaintyLevel = visualResult?.overallUncertainty?.key
                    ?: orchestrationResult.understanding.visualUncertainty.key,
                hasUnverifiedScope = finalReport.unverifiedScope.isNotEmpty() ||
                    !finalReport.canClaimIndependentlyVerified ||
                    finalReport.overallStatus != ConsolidatedVerificationStatus.VERIFIED,
            )

            currentCoroutineContext().ensureActive()

            // Stage: Adaptive Presentation (receives exact same finalParsed instance — zero Gemini calls!)
            val presStart = System.nanoTime()
            val presentationContext = PresentationContext(
                question = enrichedQuestion,
                parsedSolution = finalParsed,
                academicDomainHint = orchestrationResult.understanding.primaryDomain,
                taskIntent = orchestrationResult.understanding.taskIntent,
                domainIntelligence = orchestrationResult.domainIntelligence,
                reasoningArtifact = orchestrationResult.reasoningArtifact,
                verificationReport = finalReport,
                correctionHistory = correctionHistory,
                visualResult = visualResult,
                questionIndex = index,
            )
            val presentationPlan = presentationEngine.present(presentationContext)
            presentationProfileIds.add(presentationPlan.profileId)
            if (!presentationPlan.integrityReport.isValid || presentationPlan.usedFallbackToClassic) {
                if (!presentationPlan.integrityReport.isValid) allIntegrityValid = false
                if (presentationPlan.usedFallbackToClassic) fallbackUsedCount++
            }
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.ADAPTIVE_PRESENTATION,
                    status = PipelineStageStatus.EXECUTED,
                    questionIndex = index,
                    durationMs = elapsedMs(presStart),
                    reason = "profile=${presentationPlan.profileId};fallback=${presentationPlan.usedFallbackToClassic};integrity=${presentationPlan.integrityReport.isValid}",
                )
            )

            val finalQuestionWithProfile = enrichedQuestion.copy(
                presentationProfileId = presentationPlan.profileId,
            )
            val finalPresentationContext = presentationContext.copy(question = finalQuestionWithProfile)

            enrichedQuestions.add(finalQuestionWithProfile)
            questionResults.add(
                QuestionPipelineResult(
                    questionIndex = index,
                    question = finalQuestionWithProfile,
                    parsedSolution = finalParsed,
                    orchestrationResult = orchestrationResult,
                    verificationReport = finalReport,
                    correctionHistory = correctionHistory,
                    presentationPlan = presentationPlan,
                    presentationContext = finalPresentationContext,
                    visualResult = visualResult,
                )
            )
        }

        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.RESULTS_HANDOFF,
                status = PipelineStageStatus.EXECUTED,
                durationMs = 0L,
                reason = "questions_ready=${enrichedQuestions.size}",
            )
        )

        val trace = PipelineTrace(
            traceId = traceId,
            stages = stageRecords,
            toolIdsUsed = toolIdsUsed.toList(),
            toolStatuses = toolStatuses.toMap(),
            domainEnginesUsed = domainEnginesUsed.toList(),
            primaryDomains = primaryDomains,
            verificationStatuses = verificationStatuses,
            correctionAttemptedCount = correctionAttemptedCount,
            correctionAppliedCount = correctionAppliedCount,
            presentationProfileIds = presentationProfileIds,
            presentationIntegrityAllValid = allIntegrityValid,
            fallbackUsedCount = fallbackUsedCount,
            failedStage = failedStage,
            failureReasonSafe = failureReasonSafe,
            geminiCallCount = geminiCallCount,
            parseCount = parseCount,
            totalDurationMs = elapsedMs(startedNs),
        )

        return PaperPipelineResult(
            paperSolution = paperSolution.copy(questions = enrichedQuestions),
            questionResults = questionResults,
            trace = trace,
        )
    }

    private fun parseOptionalJsonObject(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun elapsedMs(startedNs: Long): Long =
        ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)

    companion object {
        private val DEFAULT_PARSER: (SolvedQuestion) -> ParsedSolution = { question ->
            AdaptiveSolutionParser.parse(
                blocksJson = question.blocksJson,
                steps = question.steps,
                finalAnswer = question.finalAnswer,
                questionText = question.questionText,
                questionType = question.questionType,
            )
        }

        internal fun newTraceId(): String = "sp_${UUID.randomUUID().toString().take(8)}"
    }
}
