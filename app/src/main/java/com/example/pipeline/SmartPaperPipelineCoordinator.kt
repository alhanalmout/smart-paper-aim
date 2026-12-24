package com.example.pipeline

import android.graphics.Bitmap
import com.example.ai.PaperSolutionResult
import com.example.ai.QuestionExtractionArtifacts
import com.example.ai.SolverFailureCategory
import com.example.ai.SolverFailureException
import com.example.ai.VisualUnderstandingResult
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.diagnostics.DiagnosticsHelper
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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Integrated Phase 9 Runtime Pipeline Coordinator implementing the true reasoning-to-generation
 * workflow using existing Phase 1-8 engines with zero duplication:
 *
 * Image Processing -> Initial Extraction & Draft (Gemini pass 1)
 * -> Question & Visual Understanding -> Autonomous Orchestration
 *    (Problem Analysis, Decomposition, Domain Intelligence, Reasoning Planning,
 *     Plan-Selected Tool Execution)
 * -> Conditional Guided Generation (Gemini pass 2 ONLY when warranted by tool outputs,
 *    decomposition, conflicts, missing/uncertain data, or complex domain guidance)
 * -> Parsing -> Universal Verification -> Bounded Self-Correction
 * -> Conditional Re-Parsing -> Re-Verification -> Adaptive Presentation -> Results Handoff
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

    private data class PreGenerationEntry(
        val index: Int,
        val rawQuestion: SolvedQuestion,
        val artifacts: QuestionExtractionArtifacts?,
        val visualResult: VisualUnderstandingResult?,
        val initialParsed: ParsedSolution,
        val problemInput: ProblemInput,
        val orchestrationResult: OrchestrationResult,
        val guidance: QuestionGenerationGuidance,
    )

    suspend fun execute(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit = {},
        traceId: String = newTraceId(),
        onTerminalTrace: ((PipelineTrace) -> Unit)? = null,
    ): Result<PaperPipelineResult> {
        val startedNs = System.nanoTime()
        val stageRecords = mutableListOf<PipelineStageRecord>()
        var geminiCallCount = 0

        // Stage 1: Initial extraction & draft solve (delegates preprocessing to PaperImageProcessor)
        val extractStart = System.nanoTime()
        onProgress("Analyzing paper with Gemini…")
        val solveResult = try {
            currentCoroutineContext().ensureActive()
            geminiCallCount++
            solver.solvePaperImage(
                bitmap = bitmap,
                preferredLanguage = preferredLanguage,
                onProgress = onProgress,
            )
        } catch (e: TimeoutCancellationException) {
            appendTerminalIfAbsent(
                stageRecords,
                PipelineStageRecord(
                    stage = PipelineStage.INITIAL_EXTRACTION,
                    status = PipelineStageStatus.FAILED,
                    durationMs = elapsedMs(extractStart),
                    reason = SolverFailureCategory.TIMEOUT.safeKey,
                )
            )
            emitTerminalTraceSafe(
                onTerminalTrace,
                PipelineTrace(
                    traceId = traceId,
                    stages = stageRecords.toList(),
                    failedStage = PipelineStage.INITIAL_EXTRACTION,
                    failureReasonSafe = SolverFailureCategory.TIMEOUT.safeKey,
                    finalModelUsed = "none",
                    geminiCallCount = geminiCallCount,
                    totalDurationMs = elapsedMs(startedNs),
                )
            )
            return Result.failure(
                SolverFailureException(
                    category = SolverFailureCategory.TIMEOUT,
                    message = "Solving timed out. Check your connection and try again.",
                    cause = e,
                )
            )
        } catch (e: CancellationException) {
            appendTerminalIfAbsent(
                stageRecords,
                PipelineStageRecord(
                    stage = PipelineStage.INITIAL_EXTRACTION,
                    status = PipelineStageStatus.CANCELLED,
                    durationMs = elapsedMs(extractStart),
                    reason = "cancelled",
                )
            )
            emitTerminalTraceSafe(
                onTerminalTrace,
                PipelineTrace(
                    traceId = traceId,
                    stages = stageRecords.toList(),
                    failedStage = PipelineStage.INITIAL_EXTRACTION,
                    failureReasonSafe = "cancelled",
                    finalModelUsed = "none",
                    geminiCallCount = geminiCallCount,
                    totalDurationMs = elapsedMs(startedNs),
                )
            )
            throw e
        }

        val initialSolution = solveResult.getOrElse { error ->
            if (error is CancellationException && error !is TimeoutCancellationException) {
                appendTerminalIfAbsent(
                    stageRecords,
                    PipelineStageRecord(
                        stage = PipelineStage.INITIAL_EXTRACTION,
                        status = PipelineStageStatus.CANCELLED,
                        durationMs = elapsedMs(extractStart),
                        reason = "cancelled",
                    )
                )
                emitTerminalTraceSafe(
                    onTerminalTrace,
                    PipelineTrace(
                        traceId = traceId,
                        stages = stageRecords.toList(),
                        failedStage = PipelineStage.INITIAL_EXTRACTION,
                        failureReasonSafe = "cancelled",
                        finalModelUsed = "none",
                        geminiCallCount = geminiCallCount,
                        totalDurationMs = elapsedMs(startedNs),
                    )
                )
                throw error
            }
            val safeErrorCode = extractSafeFailureCode(error)
            val initFailovers = if (error is SolverFailureException && error.failoverAttempted) 1 else 0
            appendTerminalIfAbsent(
                stageRecords,
                PipelineStageRecord(
                    stage = PipelineStage.INITIAL_EXTRACTION,
                    status = PipelineStageStatus.FAILED,
                    durationMs = elapsedMs(extractStart),
                    reason = if (initFailovers > 0) "$safeErrorCode;modelFailover=$initFailovers" else safeErrorCode,
                )
            )
            emitTerminalTraceSafe(
                onTerminalTrace,
                PipelineTrace(
                    traceId = traceId,
                    stages = stageRecords.toList(),
                    modelFailoverCount = initFailovers,
                    finalModelUsed = "none",
                    failedStage = PipelineStage.INITIAL_EXTRACTION,
                    failureReasonSafe = safeErrorCode,
                    geminiCallCount = geminiCallCount,
                    totalDurationMs = elapsedMs(startedNs),
                )
            )
            return Result.failure(error)
        }

        val initialFailoverCount = if (initialSolution.usedModelFailover) 1 else 0
        val sanitizedInitialModel = DiagnosticsHelper.sanitizeModelName(initialSolution.modelUsed)

        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.IMAGE_PROCESSING,
                status = if (initialSolution.imageQuality != null) {
                    PipelineStageStatus.EXECUTED
                } else {
                    PipelineStageStatus.SKIPPED
                },
                durationMs = 0L,
                reason = if (initialSolution.imageQuality != null) {
                    "prepared_inside_solver_gateway"
                } else {
                    "no_image_quality_metadata"
                },
            )
        )
        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.INITIAL_EXTRACTION,
                status = PipelineStageStatus.EXECUTED,
                durationMs = elapsedMs(extractStart),
                reason = "Model=$sanitizedInitialModel;failover=${initialSolution.usedModelFailover};questions=${initialSolution.questions.size}" +
                    if (initialSolution.usedCompactFallbackSchema) ";compactFallback=true" else "",
            )
        )

        return try {
            val result = runStages(
                paperSolution = initialSolution,
                guidedBitmap = bitmap,
                preferredLanguage = preferredLanguage,
                traceId = traceId,
                startedNs = startedNs,
                initialStages = stageRecords,
                initialGeminiCallCount = geminiCallCount,
                initialModelFailoverCount = initialFailoverCount,
                onProgress = onProgress,
                onTerminalTrace = onTerminalTrace,
            )
            Result.success(result)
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
    ): PaperPipelineResult = runStages(
        paperSolution = paperSolution,
        guidedBitmap = null,
        preferredLanguage = null,
        traceId = traceId,
        startedNs = startedNs,
        initialStages = initialStages,
        initialGeminiCallCount = geminiCallCount,
        onProgress = onProgress,
    )

    private suspend fun runStages(
        paperSolution: PaperSolutionResult,
        guidedBitmap: Bitmap?,
        preferredLanguage: PreferredLanguage?,
        traceId: String,
        startedNs: Long,
        initialStages: List<PipelineStageRecord>,
        initialGeminiCallCount: Int,
        initialModelFailoverCount: Int = if (paperSolution.usedModelFailover) 1 else 0,
        onProgress: (String) -> Unit,
        onTerminalTrace: ((PipelineTrace) -> Unit)? = null,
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
        var modelFailoverCount = initialModelFailoverCount
        var allIntegrityValid = true
        var parseCount = 0
        var geminiCallCount = initialGeminiCallCount
        var guidedPassExecuted = false
        var guidedPassTriggerReason = ""
        var compactSchemaFallbackUsed = paperSolution.usedCompactFallbackSchema
        var failedStage: PipelineStage? = null
        var failureReasonSafe = ""

        // Strictly invocation-local tracking for accurate terminal failure/cancellation traces.
        var activeStage: PipelineStage? = null
        var activeStageStartNs: Long? = null
        var activeQuestionIndex: Int? = null

        fun buildPartialTerminalTrace(
            terminalStatus: PipelineStageStatus,
            reasonSafe: String,
        ): PipelineTrace {
            val stageForRecord = activeStage
            if (stageForRecord != null) {
                val dur = activeStageStartNs?.let { elapsedMs(it) } ?: -1L
                appendTerminalIfAbsent(
                    stageRecords,
                    PipelineStageRecord(
                        stage = stageForRecord,
                        status = terminalStatus,
                        questionIndex = activeQuestionIndex,
                        durationMs = if (dur >= 0L) dur else 0L,
                        reason = reasonSafe,
                    )
                )
            }
            return PipelineTrace(
                traceId = traceId,
                stages = stageRecords.toList(),
                toolIdsUsed = toolIdsUsed.toList(),
                toolStatuses = toolStatuses.toMap(),
                domainEnginesUsed = domainEnginesUsed.toList(),
                primaryDomains = primaryDomains.toList(),
                verificationStatuses = verificationStatuses.toList(),
                correctionAttemptedCount = correctionAttemptedCount,
                correctionAppliedCount = correctionAppliedCount,
                presentationProfileIds = presentationProfileIds.toList(),
                presentationIntegrityAllValid = allIntegrityValid,
                fallbackUsedCount = fallbackUsedCount,
                modelFailoverCount = modelFailoverCount,
                finalModelUsed = "none",
                failedStage = stageForRecord,
                failureReasonSafe = reasonSafe,
                geminiCallCount = geminiCallCount,
                parseCount = parseCount,
                guidedPassExecuted = guidedPassExecuted,
                guidedPassTriggerReason = guidedPassTriggerReason,
                compactSchemaFallbackUsed = compactSchemaFallbackUsed,
                totalDurationMs = elapsedMs(startedNs),
            )
        }

        try {
        // Phase A: Per-question Understanding, Orchestration, Domain Intelligence, Planning & Plan-Selected Tools
        val preGenEntries = mutableListOf<PreGenerationEntry>()
        for ((index, rawQuestion) in paperSolution.questions.withIndex()) {
            activeQuestionIndex = index
            activeStage = PipelineStage.QUESTION_AND_VISUAL_UNDERSTANDING
            activeStageStartNs = System.nanoTime()
            currentCoroutineContext().ensureActive()
            val artifacts = paperSolution.questionArtifacts.getOrNull(index)
            val visualResult: VisualUnderstandingResult? = artifacts?.visualValidation

            val initialParsed = solutionParser(rawQuestion)
            parseCount++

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
                    reason = buildString {
                        append(
                            if (visualResult != null) {
                                "uncertainty=${visualResult.overallUncertainty.key}"
                            } else {
                                "no_visual_metadata"
                            }
                        )
                        if (paperSolution.usedCompactFallbackSchema) {
                            append(";compact_schema_fallback")
                        }
                    },
                )
            )

            currentCoroutineContext().ensureActive()
            onProgress("Planning & analyzing ${problemInput.questionNumber}…")

            val orchStart = System.nanoTime()
            activeStage = PipelineStage.AUTONOMOUS_ORCHESTRATION
            activeStageStartNs = orchStart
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

            val guidance = GenerationContextBuilder.buildQuestionGuidance(
                questionIndex = index,
                question = rawQuestion,
                orchestration = orchestrationResult,
                visualResult = visualResult,
            )
            preGenEntries.add(
                PreGenerationEntry(
                    index = index,
                    rawQuestion = rawQuestion,
                    artifacts = artifacts,
                    visualResult = visualResult,
                    initialParsed = initialParsed,
                    problemInput = problemInput,
                    orchestrationResult = orchestrationResult,
                    guidance = guidance,
                )
            )
        }

        // Phase B: Conditional Reasoning-Guided Gemini Solution Generation (max 1 call per paper)
        val guidanceBundle = GenerationContextBuilder.buildBundle(preGenEntries.map { it.guidance })
        guidedPassTriggerReason = guidanceBundle.triggerSummary
        var activePaperSolution = paperSolution
        var guidedSolutionByNumber: Map<String, Pair<SolvedQuestion, QuestionExtractionArtifacts?>> = emptyMap()
        var guidedSolutionList: List<Pair<SolvedQuestion, QuestionExtractionArtifacts?>> = emptyList()

        if (guidedBitmap == null || preferredLanguage == null) {
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                    status = PipelineStageStatus.SKIPPED,
                    durationMs = 0L,
                    reason = "no_bitmap_for_guided_pass",
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.SOLUTION_GENERATION,
                    status = PipelineStageStatus.EXECUTED,
                    durationMs = 0L,
                    reason = "source=provided_solution",
                )
            )
        } else if (!guidanceBundle.shouldInvokeGuidedPass) {
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                    status = PipelineStageStatus.SKIPPED,
                    durationMs = 0L,
                    reason = guidanceBundle.triggerSummary,
                )
            )
            stageRecords.add(
                PipelineStageRecord(
                    stage = PipelineStage.SOLUTION_GENERATION,
                    status = PipelineStageStatus.EXECUTED,
                    durationMs = 0L,
                    reason = "source=initial_extraction",
                )
            )
        } else {
            val guidedStart = System.nanoTime()
            activeQuestionIndex = null
            activeStage = PipelineStage.GUIDED_SOLUTION_GENERATION
            activeStageStartNs = guidedStart
            onProgress("Generating reasoning-guided solution…")
            val maybeGuidedResult = try {
                currentCoroutineContext().ensureActive()
                solver.generateGuidedSolution(
                    bitmap = guidedBitmap,
                    preferredLanguage = preferredLanguage,
                    guidance = guidanceBundle,
                    onProgress = onProgress,
                )
            } catch (e: CancellationException) {
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                        status = PipelineStageStatus.CANCELLED,
                        durationMs = elapsedMs(guidedStart),
                        reason = "Cancelled during guided generation.",
                    )
                )
                throw e
            }

            if (maybeGuidedResult == null) {
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                        status = PipelineStageStatus.UNAVAILABLE,
                        durationMs = elapsedMs(guidedStart),
                        reason = "solver_gateway_no_guided_pass",
                    )
                )
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.SOLUTION_GENERATION,
                        status = PipelineStageStatus.EXECUTED,
                        durationMs = 0L,
                        reason = "source=initial_extraction",
                    )
                )
            } else if (maybeGuidedResult.isSuccess) {
                val guidedPaper = maybeGuidedResult.getOrThrow()
                geminiCallCount++
                if (guidedPaper.usedModelFailover) {
                    modelFailoverCount++
                }
                guidedPassExecuted = true
                activePaperSolution = guidedPaper.copy(
                    imageQuality = guidedPaper.imageQuality ?: paperSolution.imageQuality,
                )
                compactSchemaFallbackUsed = activePaperSolution.usedCompactFallbackSchema
                val pairs = guidedPaper.questions.mapIndexed { idx, q ->
                    q to guidedPaper.questionArtifacts.getOrNull(idx)
                }
                guidedSolutionList = pairs
                guidedSolutionByNumber = pairs.associateBy { (q, _) ->
                    normalizeQuestionNumber(q.number)
                }
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                        status = PipelineStageStatus.EXECUTED,
                        durationMs = elapsedMs(guidedStart),
                        reason = "model=${DiagnosticsHelper.sanitizeModelName(guidedPaper.modelUsed)};failover=${guidedPaper.usedModelFailover};triggers=${guidanceBundle.triggerSummary};questions=${guidedPaper.questions.size}",
                    )
                )
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.SOLUTION_GENERATION,
                        status = PipelineStageStatus.EXECUTED,
                        durationMs = 0L,
                        reason = "source=guided;model=${DiagnosticsHelper.sanitizeModelName(guidedPaper.modelUsed)}",
                    )
                )
            } else {
                val error = maybeGuidedResult.exceptionOrNull()
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                if (error is SolverFailureException && error.failoverAttempted) {
                    modelFailoverCount++
                }
                val errCode = extractSafeFailureCode(error, defaultCode = "GuidedGenerationError")
                failedStage = PipelineStage.GUIDED_SOLUTION_GENERATION
                failureReasonSafe = errCode
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.GUIDED_SOLUTION_GENERATION,
                        status = PipelineStageStatus.FAILED,
                        durationMs = elapsedMs(guidedStart),
                        reason = errCode,
                    )
                )
                // Preserve initial extracted draft honestly without claiming guided success
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.SOLUTION_GENERATION,
                        status = PipelineStageStatus.EXECUTED,
                        durationMs = 0L,
                        reason = "source=initial_extraction_fallback",
                    )
                )
            }
        }

        // Phase C: Verification -> Bounded Self-Correction -> Conditional Re-Parsing -> Adaptive Presentation
        val questionResults = mutableListOf<QuestionPipelineResult>()
        val enrichedQuestions = mutableListOf<SolvedQuestion>()

        for (entry in preGenEntries) {
            currentCoroutineContext().ensureActive()
            val index = entry.index
            val normalizedNum = normalizeQuestionNumber(entry.rawQuestion.number)
            val matchedGuided: Pair<SolvedQuestion, QuestionExtractionArtifacts?>? = when {
                !guidedPassExecuted -> null
                normalizedNum.isNotBlank() && guidedSolutionByNumber.containsKey(normalizedNum) ->
                    guidedSolutionByNumber[normalizedNum]
                guidedSolutionList.size == preGenEntries.size ->
                    guidedSolutionList.getOrNull(index)
                else -> null
            }

            val effectiveQuestion = matchedGuided?.first ?: entry.rawQuestion
            val effectiveArtifacts = matchedGuided?.second ?: entry.artifacts
            val effectiveVisual = effectiveArtifacts?.visualValidation ?: entry.visualResult
            val effectiveParsed = if (matchedGuided != null) {
                parseCount++
                solutionParser(effectiveQuestion)
            } else {
                entry.initialParsed
            }
            val questionUsedCompactFallback = if (matchedGuided != null) {
                activePaperSolution.usedCompactFallbackSchema
            } else {
                paperSolution.usedCompactFallbackSchema
            }
            if (questionUsedCompactFallback) {
                compactSchemaFallbackUsed = true
            }

            // Deterministically re-orchestrate (0 Gemini calls) if Guided Generation changed
            // recognized question content, blocks/code, or visual/verification artifacts.
            val baseInitialQuestion = entry.artifacts?.preAnnotationQuestion ?: entry.rawQuestion
            val baseGuidedQuestion = effectiveArtifacts?.preAnnotationQuestion ?: effectiveQuestion
            val initialCodeSnippets = entry.initialParsed.blocks
                .filterIsInstance<SolutionBlock.Code>()
                .map { it.code }
            val effectiveCodeSnippets = effectiveParsed.blocks
                .filterIsInstance<SolutionBlock.Code>()
                .map { it.code }
            val shouldReOrchestrate = matchedGuided != null && (
                baseGuidedQuestion.questionText != baseInitialQuestion.questionText ||
                    baseGuidedQuestion.questionType != baseInitialQuestion.questionType ||
                    baseGuidedQuestion.blocksJson != baseInitialQuestion.blocksJson ||
                    effectiveCodeSnippets != initialCodeSnippets ||
                    effectiveArtifacts?.visualExtractionRawJson != entry.artifacts?.visualExtractionRawJson ||
                    effectiveArtifacts?.mathVerificationRawJson != entry.artifacts?.mathVerificationRawJson ||
                    effectiveArtifacts?.programmingVerificationRawJson != entry.artifacts?.programmingVerificationRawJson ||
                    effectiveVisual?.overallUncertainty != entry.visualResult?.overallUncertainty ||
                    effectiveVisual?.elements != entry.visualResult?.elements ||
                    effectiveVisual?.tables != entry.visualResult?.tables ||
                    effectiveVisual?.canProceedWithReliableData != entry.visualResult?.canProceedWithReliableData
                )

            val effectiveProblemInput: ProblemInput
            val effectiveOrchestration: OrchestrationResult
            if (shouldReOrchestrate) {
                val reOrchStart = System.nanoTime()
                activeQuestionIndex = index
                activeStage = PipelineStage.AUTONOMOUS_ORCHESTRATION
                activeStageStartNs = reOrchStart
                val updatedInput = ProblemInput(
                    questionNumber = effectiveQuestion.number.ifBlank { entry.problemInput.questionNumber },
                    problemText = baseGuidedQuestion.questionText,
                    subjectHint = activePaperSolution.subject,
                    questionTypeHint = baseGuidedQuestion.questionType,
                    sourceQuestion = baseGuidedQuestion,
                    visualResult = effectiveVisual,
                    imageQuality = activePaperSolution.imageQuality ?: entry.problemInput.imageQuality,
                    mathVerificationRawJson = effectiveArtifacts?.mathVerificationRawJson.orEmpty(),
                    programmingVerificationRawJson = effectiveArtifacts?.programmingVerificationRawJson.orEmpty(),
                    extraTables = effectiveVisual?.tables.orEmpty(),
                    codeSnippets = effectiveCodeSnippets,
                )
                val updatedOrchestration = orchestrator.orchestrate(updatedInput)
                val reOrchMs = elapsedMs(reOrchStart)
                if (index in primaryDomains.indices) {
                    primaryDomains[index] = updatedOrchestration.understanding.primaryDomain.key
                }
                updatedOrchestration.domainIntelligence?.engineResults?.forEach { eng ->
                    domainEnginesUsed.add(eng.engineId)
                }
                updatedOrchestration.toolProvenance.forEach { prov ->
                    toolIdsUsed.add(prov.toolId)
                }
                updatedOrchestration.capabilityResults.values.forEach { capRes ->
                    capRes.toolStatuses.forEach { (toolId, status) ->
                        toolIdsUsed.add(toolId)
                        toolStatuses[toolId] = status.key
                    }
                }
                stageRecords.add(
                    PipelineStageRecord(
                        stage = PipelineStage.AUTONOMOUS_ORCHESTRATION,
                        status = PipelineStageStatus.EXECUTED,
                        questionIndex = index,
                        durationMs = reOrchMs,
                        reason = "reorchestrated_after_guided;domain=${updatedOrchestration.understanding.primaryDomain.key};intent=${updatedOrchestration.understanding.taskIntent.key}",
                    )
                )
                effectiveProblemInput = updatedInput
                effectiveOrchestration = updatedOrchestration
            } else {
                effectiveProblemInput = entry.problemInput
                effectiveOrchestration = entry.orchestrationResult
            }

            val verStart = System.nanoTime()
            activeQuestionIndex = index
            activeStage = PipelineStage.UNIVERSAL_VERIFICATION
            activeStageStartNs = verStart
            val candidateBaseQuestion = effectiveArtifacts?.preAnnotationQuestion ?: effectiveQuestion
            val questionMetadata = buildMap {
                put("questionType", candidateBaseQuestion.questionType)
                put("subject", activePaperSolution.subject)
                put("solutionSource", if (matchedGuided != null) "guided" else "initial_extraction")
                if (questionUsedCompactFallback) {
                    put("compactSchemaFallback", "true")
                }
            }
            val candidateSolution = CandidateSolution(
                questionText = candidateBaseQuestion.questionText,
                steps = candidateBaseQuestion.steps,
                finalAnswer = candidateBaseQuestion.finalAnswer,
                methodologyUsed = effectiveOrchestration.analysis.applicableMethods.firstOrNull()?.methodName.orEmpty(),
                sourceQuestion = candidateBaseQuestion,
                codeSnippets = effectiveCodeSnippets,
                tables = effectiveVisual?.tables.orEmpty(),
                metadata = questionMetadata,
            )

            val verificationContext = VerificationContext(
                problemInput = effectiveProblemInput,
                understanding = effectiveOrchestration.understanding,
                domainIntelligence = effectiveOrchestration.domainIntelligence
                    ?: effectiveOrchestration.analysis.domainIntelligence,
                solution = candidateSolution,
                policy = verificationPolicy,
                toolRegistry = toolRegistry,
                toolExecutionManager = toolExecutionManager,
                visualResult = effectiveVisual,
                imageQuality = activePaperSolution.imageQuality,
                mathVerificationJson = parseOptionalJsonObject(effectiveArtifacts?.mathVerificationRawJson),
                programmingVerificationJson = parseOptionalJsonObject(effectiveArtifacts?.programmingVerificationRawJson),
                visualExtractionJson = parseOptionalJsonObject(effectiveArtifacts?.visualExtractionRawJson),
                metadata = if (questionUsedCompactFallback) mapOf("compactSchemaFallback" to "true") else emptyMap(),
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

            val correctedAnswer = if (correctionHistory.wasCorrected &&
                correctionHistory.finalSolution.finalAnswer.isNotBlank() &&
                !effectiveQuestion.finalAnswer.startsWith("Unverified", ignoreCase = true)
            ) {
                correctionHistory.finalSolution.finalAnswer
            } else {
                effectiveQuestion.finalAnswer
            }
            val correctedSteps = if (correctionHistory.wasCorrected &&
                correctionHistory.finalSolution.steps.isNotEmpty()
            ) {
                correctionHistory.finalSolution.steps
            } else {
                effectiveQuestion.steps
            }

            val updatedBeforeMetadata = effectiveQuestion.copy(
                finalAnswer = correctedAnswer,
                steps = correctedSteps,
            )

            val finalParsed = if (correctedAnswer != effectiveQuestion.finalAnswer || correctedSteps != effectiveQuestion.steps) {
                parseCount++
                solutionParser(updatedBeforeMetadata)
            } else {
                effectiveParsed
            }

            val enrichedQuestion = updatedBeforeMetadata.copy(
                academicDomain = effectiveOrchestration.understanding.primaryDomain.key,
                taskIntent = effectiveOrchestration.understanding.taskIntent.key,
                verificationStatus = finalReport.overallStatus.key,
                verificationSummaryJson = PipelineMetadataSerializer.encodeVerificationSummary(finalReport),
                correctionSummaryJson = PipelineMetadataSerializer.encodeCorrectionSummary(correctionHistory),
                visualUncertaintyLevel = effectiveVisual?.overallUncertainty?.key
                    ?: effectiveOrchestration.understanding.visualUncertainty.key,
                hasUnverifiedScope = finalReport.unverifiedScope.isNotEmpty() ||
                    !finalReport.canClaimIndependentlyVerified ||
                    finalReport.overallStatus != ConsolidatedVerificationStatus.VERIFIED,
            )

            currentCoroutineContext().ensureActive()

            val presStart = System.nanoTime()
            activeQuestionIndex = index
            activeStage = PipelineStage.ADAPTIVE_PRESENTATION
            activeStageStartNs = presStart
            val presentationContext = PresentationContext(
                question = enrichedQuestion,
                parsedSolution = finalParsed,
                academicDomainHint = effectiveOrchestration.understanding.primaryDomain,
                taskIntent = effectiveOrchestration.understanding.taskIntent,
                domainIntelligence = effectiveOrchestration.domainIntelligence,
                reasoningArtifact = effectiveOrchestration.reasoningArtifact,
                verificationReport = finalReport,
                correctionHistory = correctionHistory,
                visualResult = effectiveVisual,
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
                    orchestrationResult = effectiveOrchestration,
                    verificationReport = finalReport,
                    correctionHistory = correctionHistory,
                    presentationPlan = presentationPlan,
                    presentationContext = finalPresentationContext,
                    visualResult = effectiveVisual,
                )
            )
        }

        activeQuestionIndex = null
        activeStage = PipelineStage.RESULTS_HANDOFF
        activeStageStartNs = System.nanoTime()
        stageRecords.add(
            PipelineStageRecord(
                stage = PipelineStage.RESULTS_HANDOFF,
                status = PipelineStageStatus.EXECUTED,
                durationMs = 0L,
                reason = "questions_ready=${enrichedQuestions.size}",
            )
        )

        val finalWinningModel = DiagnosticsHelper.sanitizeModelName(activePaperSolution.modelUsed)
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
            modelFailoverCount = modelFailoverCount,
            finalModelUsed = finalWinningModel,
            failedStage = failedStage,
            failureReasonSafe = failureReasonSafe,
            geminiCallCount = geminiCallCount,
            parseCount = parseCount,
            guidedPassExecuted = guidedPassExecuted,
            guidedPassTriggerReason = guidedPassTriggerReason,
            compactSchemaFallbackUsed = compactSchemaFallbackUsed,
            totalDurationMs = elapsedMs(startedNs),
        )

        return PaperPipelineResult(
            paperSolution = activePaperSolution.copy(questions = enrichedQuestions),
            questionResults = questionResults,
            trace = trace,
        )
        } catch (e: TimeoutCancellationException) {
            emitTerminalTraceSafe(
                onTerminalTrace,
                buildPartialTerminalTrace(PipelineStageStatus.FAILED, SolverFailureCategory.TIMEOUT.safeKey)
            )
            throw e
        } catch (e: CancellationException) {
            emitTerminalTraceSafe(
                onTerminalTrace,
                buildPartialTerminalTrace(PipelineStageStatus.CANCELLED, "cancelled")
            )
            throw e
        } catch (e: Exception) {
            emitTerminalTraceSafe(
                onTerminalTrace,
                buildPartialTerminalTrace(PipelineStageStatus.FAILED, extractSafeFailureCode(e))
            )
            throw e
        }
    }

    private fun extractSafeFailureCode(
        error: Throwable?,
        defaultCode: String = "unexpected_error",
    ): String {
        if (error == null) return defaultCode
        if (error is SolverFailureException) return error.category.safeKey
        val simpleName = error.javaClass.simpleName
        if (simpleName.isNotBlank() &&
            simpleName != "IllegalStateException" &&
            simpleName != "Exception" &&
            simpleName != "RuntimeException"
        ) {
            return simpleName
        }
        val cause = error.cause
        if (cause != null && cause !== error) {
            if (cause is SolverFailureException) return cause.category.safeKey
            val causeName = cause.javaClass.simpleName
            if (causeName.isNotBlank() &&
                causeName != "IllegalStateException" &&
                causeName != "Exception" &&
                causeName != "RuntimeException"
            ) {
                return causeName
            }
        }
        return if (simpleName == "IllegalStateException") "IllegalStateException" else defaultCode
    }

    private fun appendTerminalIfAbsent(
        records: MutableList<PipelineStageRecord>,
        record: PipelineStageRecord,
    ) {
        val alreadyHasTerminal = records.any { existing ->
            existing.stage == record.stage &&
                existing.questionIndex == record.questionIndex &&
                (existing.status == PipelineStageStatus.FAILED || existing.status == PipelineStageStatus.CANCELLED)
        }
        if (!alreadyHasTerminal) {
            records.add(record)
        }
    }

    private fun emitTerminalTraceSafe(
        callback: ((PipelineTrace) -> Unit)?,
        trace: PipelineTrace,
    ) {
        if (callback == null) return
        try {
            callback(trace)
        } catch (_: Exception) {
            // Diagnostics callback must never mask the original pipeline failure or cancellation.
        }
    }

    private fun normalizeQuestionNumber(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "")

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
