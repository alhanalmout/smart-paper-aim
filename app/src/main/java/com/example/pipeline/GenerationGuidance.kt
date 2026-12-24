package com.example.pipeline

import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.data.SolvedQuestion
import com.example.orchestrator.CapabilityStatus
import com.example.orchestrator.OrchestrationResult
import com.example.orchestrator.ProblemComplexity
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolProvenance
import org.json.JSONArray
import org.json.JSONObject

/**
 * Safe, non-sensitive summary of a single tool invocation evaluated at the trust boundary
 * between [com.example.tools.ToolExecutionManager] and Gemini guided generation.
 *
 * Explicitly separates:
 * - [executedActually]: whether the tool code actually ran.
 * - [executionCompletedSuccessfully]: whether it completed with [ToolExecutionStatus.SUCCESS]
 *   and [CapabilityStatus.SUCCEEDED] (excluding PARTIAL_SUCCESS, TIMEOUT, EXECUTION_ERROR, etc.).
 * - [outputSchemaValidated]: whether [com.example.tools.ToolExecutionManager] accepted the output
 *   under its declared outputContract and key numeric values are well-formed (finite, non-blank).
 * - [trustedForGenerationContext]: true strictly when ALL three above hold AND capability-level
 *   [validationStatus] is `"VERIFIED"`.
 *
 * Never fabricates outputs, never exposes untrusted [keyNumericValues], and never stores
 * private chain-of-thought.
 */
data class ExecutedToolOutputSummary(
    val toolId: String,
    val status: String,
    val summary: String,
    val keyNumericValues: Map<String, String> = emptyMap(),
    val executedActually: Boolean,
    val callId: String = "",
    val toolVersion: String = "",
    val attemptCount: Int = 0,
    val durationMs: Long = 0L,
    val executionCompletedSuccessfully: Boolean = false,
    val outputSchemaValidated: Boolean = false,
    val validationStatus: String = "UNVERIFIED",
    val trustedForGenerationContext: Boolean = false,
    val failureReason: String = "",
)

/**
 * Structured, domain-agnostic orchestration, domain intelligence, planning, and trust-filtered
 * tool context prepared for conditional reasoning-guided Gemini solution generation.
 */
data class QuestionGenerationGuidance(
    val questionIndex: Int,
    val questionNumber: String,
    val originalQuestionText: String,
    val primaryDomain: String,
    val secondaryDomains: List<String> = emptyList(),
    val taskIntent: String,
    val expectedAnswerFormat: String,
    val complexity: String,
    val isInformationSufficient: Boolean,
    val visualUncertaintyLevel: String,
    val visualUncertaintyWarnings: List<String> = emptyList(),
    val selectedMethodologies: List<String> = emptyList(),
    val applicableLawsOrFormulas: List<String> = emptyList(),
    val edgeCases: List<String> = emptyList(),
    val missingInformation: List<String> = emptyList(),
    val domainConflicts: List<String> = emptyList(),
    val reasoningStrategyName: String,
    val reasoningSteps: List<String> = emptyList(),
    val subproblems: List<String> = emptyList(),
    /** STRICTLY validated, trusted tool outputs ONLY (`trustedForGenerationContext == true`). */
    val executedTools: List<ExecutedToolOutputSummary> = emptyList(),
    /**
     * Failed, INVALID, timed-out, permission-denied, cancelled, resource-exceeded, partial,
     * schema-invalid, or unmatched tool records. Never carry numeric values as trusted evidence.
     */
    val failedOrUntrustedTools: List<ExecutedToolOutputSummary> = emptyList(),
    val unavailableTools: List<String> = emptyList(),
    val unresolvedLimitations: List<String> = emptyList(),
    val shouldTriggerGuidedGeneration: Boolean,
    val triggerReasons: List<String> = emptyList(),
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("questionNumber", questionNumber)
        put("questionText", originalQuestionText.take(MAX_QUESTION_CHARS))
        put("primaryDomain", primaryDomain)
        if (secondaryDomains.isNotEmpty()) put("secondaryDomains", JSONArray(secondaryDomains))
        put("taskIntent", taskIntent)
        put("expectedAnswerFormat", expectedAnswerFormat)
        put("complexity", complexity)
        put("informationSufficient", isInformationSufficient)
        put("visualUncertainty", visualUncertaintyLevel)
        if (visualUncertaintyWarnings.isNotEmpty()) {
            put("visualWarnings", JSONArray(visualUncertaintyWarnings.take(6)))
        }
        if (selectedMethodologies.isNotEmpty()) {
            put("methodologies", JSONArray(selectedMethodologies.take(5)))
        }
        if (applicableLawsOrFormulas.isNotEmpty()) {
            put("lawsOrFormulas", JSONArray(applicableLawsOrFormulas.take(6)))
        }
        if (edgeCases.isNotEmpty()) {
            put("edgeCases", JSONArray(edgeCases.take(5)))
        }
        if (missingInformation.isNotEmpty()) {
            put("missingInformation", JSONArray(missingInformation.take(6)))
        }
        if (domainConflicts.isNotEmpty()) {
            put("domainConflicts", JSONArray(domainConflicts.take(4)))
        }
        put("reasoningStrategy", reasoningStrategyName)
        if (reasoningSteps.isNotEmpty()) {
            put("reasoningSteps", JSONArray(reasoningSteps.take(8)))
        }
        if (subproblems.isNotEmpty()) {
            put("subproblems", JSONArray(subproblems.take(8)))
        }
        val trustedOnly = executedTools.filter { it.trustedForGenerationContext }
        if (trustedOnly.isNotEmpty()) {
            put(
                "verifiedToolOutputs",
                JSONArray(
                    trustedOnly.take(8).map { tool ->
                        JSONObject().apply {
                            put("toolId", tool.toolId)
                            if (tool.callId.isNotBlank()) put("callId", tool.callId)
                            if (tool.toolVersion.isNotBlank()) put("toolVersion", tool.toolVersion)
                            put("executionStatus", tool.status)
                            put("validationStatus", tool.validationStatus)
                            put("executedActually", tool.executedActually)
                            put("executionSucceeded", tool.executionCompletedSuccessfully)
                            put("schemaValidated", tool.outputSchemaValidated)
                            put("trustedAsEvidence", true)
                            put("attemptCount", tool.attemptCount)
                            put("durationMs", tool.durationMs)
                            put("summary", tool.summary.take(260))
                            if (tool.keyNumericValues.isNotEmpty()) {
                                val vals = JSONObject()
                                tool.keyNumericValues.entries.take(8).forEach { (k, v) ->
                                    vals.put(k, v.take(80))
                                }
                                put("keyValues", vals)
                            }
                        }
                    }
                )
            )
        }
        if (failedOrUntrustedTools.isNotEmpty()) {
            put(
                "failedOrUntrustedTools",
                JSONArray(
                    failedOrUntrustedTools.take(8).map { tool ->
                        JSONObject().apply {
                            put("toolId", tool.toolId)
                            if (tool.callId.isNotBlank()) put("callId", tool.callId)
                            put("executionStatus", tool.status)
                            put("validationStatus", tool.validationStatus)
                            put("executedActually", tool.executedActually)
                            put("executionSucceeded", tool.executionCompletedSuccessfully)
                            put("schemaValidated", tool.outputSchemaValidated)
                            put("trustedAsEvidence", false)
                            put("reason", tool.failureReason.ifBlank { tool.summary }.take(260))
                            // Intentionally omit keyValues so untrusted outputs never leak as evidence.
                        }
                    }
                )
            )
        }
        if (unavailableTools.isNotEmpty()) {
            put("unavailableTools", JSONArray(unavailableTools.take(6)))
        }
        if (unresolvedLimitations.isNotEmpty()) {
            put("limitations", JSONArray(unresolvedLimitations.take(8)))
        }
    }

    private companion object {
        const val MAX_QUESTION_CHARS = 1_200
    }
}

/**
 * Paper-level structured guidance bundle passed into [PaperSolverGateway.generateGuidedSolution]
 * strictly when conditional triggering confirms planning/domain/tool context adds value.
 */
data class GenerationGuidanceBundle(
    val questions: List<QuestionGenerationGuidance>,
    val shouldInvokeGuidedPass: Boolean,
    val triggerSummary: String,
) {
    /**
     * Compact, non-sensitive structured JSON representation of the orchestration,
     * domain intelligence, reasoning plan, and trust-filtered tool statuses.
     */
    fun toStructuredContextJson(maxChars: Int = MAX_CONTEXT_CHARS): String {
        val obj = JSONObject().apply {
            put("guidanceVersion", "1.1")
            put("triggers", triggerSummary)
            put(
                "questions",
                JSONArray(questions.map { it.toJsonObject() })
            )
        }
        val rendered = obj.toString()
        return if (rendered.length <= maxChars) rendered else rendered.take(maxChars)
    }

    /**
     * Prompt text supplied alongside the original preprocessed paper image to Gemini.
     * Contains only user-safe planning/domain/tool context — never private chain-of-thought.
     */
    fun toPromptInstruction(languageDirective: String): String = buildString {
        appendLine("Solve all readable questions on the attached paper image using the structured pre-generation analysis, domain intelligence, reasoning plan, and trust-filtered tool context below.")
        appendLine("RULES:")
        appendLine("- Rely on the original image and question text as primary evidence; never drop or fabricate table cells, units, constraints, or missing values.")
        appendLine("- Respect every visual warning, missing-information notice, and limitation; mark illegible symbols explicitly as [UNREADABLE].")
        appendLine("- ONLY `verifiedToolOutputs` entries (with `trustedAsEvidence: true`, `executedActually: true`, `executionSucceeded: true`, `schemaValidated: true`, and `validationStatus: \"VERIFIED\"`) may be relied on as verified deterministic tool results.")
        appendLine("- NEVER treat entries in `failedOrUntrustedTools` (`trustedAsEvidence: false`) as verified numerical or factual evidence; acknowledge those limitations honestly.")
        appendLine("- Do NOT claim that tools listed in `unavailableTools` executed, and do NOT claim arbitrary code execution.")
        appendLine("- Follow the selected domain methodologies and reasoning plan steps clearly while keeping final outputs complete and compilable for programming questions.")
        appendLine("STRUCTURED_GENERATION_CONTEXT_JSON:")
        appendLine(toStructuredContextJson())
        append(languageDirective)
    }

    companion object {
        const val MAX_CONTEXT_CHARS = 12_000
    }
}

/**
 * Pure deterministic builder converting Phase 3-6 orchestration results into a
 * [GenerationGuidanceBundle] with strict tool-output trust filtering and deciding
 * whether a conditional guided Gemini pass is warranted.
 */
object GenerationContextBuilder {

    private val MALFORMED_VALUE_TOKENS = setOf("nan", "infinity", "-infinity", "+infinity", "null")

    fun buildQuestionGuidance(
        questionIndex: Int,
        question: SolvedQuestion,
        orchestration: OrchestrationResult,
        visualResult: VisualUnderstandingResult?,
    ): QuestionGenerationGuidance {
        val understanding = orchestration.understanding
        val analysis = orchestration.analysis
        val domainIntel = orchestration.domainIntelligence ?: analysis.domainIntelligence

        val trustedTools = mutableListOf<ExecutedToolOutputSummary>()
        val untrustedTools = mutableListOf<ExecutedToolOutputSummary>()
        val unavailableTools = linkedSetOf<String>()
        val provByTool = orchestration.toolProvenance.groupBy { it.toolId }
        val coveredToolIds = mutableSetOf<String>()

        orchestration.capabilityResults.values.forEach { capRes ->
            capRes.toolStatuses.forEach { (toolId, toolStatus) ->
                coveredToolIds.add(toolId)
                val prov: ToolProvenance? = capRes.toolProvenance.firstOrNull { it.toolId == toolId }
                    ?: provByTool[toolId]?.firstOrNull()

                if (toolStatus == ToolExecutionStatus.TOOL_UNAVAILABLE) {
                    unavailableTools.add(toolId)
                    return@forEach
                }

                val executedActually = prov?.executedActually == true
                val rawValidationFlag = capRes.outputs["validationStatus"]?.trim()?.uppercase().orEmpty()
                val numericSanityOk = areNumericValuesWellFormed(capRes.keyNumericValues)
                val completedSuccessfully = toolStatus == ToolExecutionStatus.SUCCESS &&
                    capRes.status == CapabilityStatus.SUCCEEDED
                // ToolExecutionManager rejects outputContract/size violations as EXECUTION_ERROR or RESOURCE_LIMIT_EXCEEDED.
                val schemaValidated = completedSuccessfully && numericSanityOk && rawValidationFlag != "INVALID"
                val effectiveValidationStatus = when {
                    rawValidationFlag == "INVALID" -> "INVALID"
                    toolStatus == ToolExecutionStatus.PARTIAL_SUCCESS -> "PARTIAL"
                    toolStatus != ToolExecutionStatus.SUCCESS -> "FAILED"
                    !numericSanityOk -> "INVALID"
                    rawValidationFlag.isNotBlank() -> rawValidationFlag
                    else -> "UNVERIFIED"
                }
                val isTrusted = executedActually &&
                    completedSuccessfully &&
                    schemaValidated &&
                    effectiveValidationStatus == "VERIFIED"

                val failureReason = when {
                    isTrusted -> ""
                    !executedActually -> "Tool provenance did not confirm actual execution (status=${toolStatus.key})."
                    toolStatus == ToolExecutionStatus.PARTIAL_SUCCESS -> "Tool returned partial_success; incomplete output is not treated as verified evidence."
                    toolStatus != ToolExecutionStatus.SUCCESS -> capRes.errorReason?.takeIf { it.isNotBlank() }
                        ?: capRes.summary.ifBlank { "Tool failed with status ${toolStatus.key}." }
                    rawValidationFlag == "INVALID" -> "Capability validation marked tool output INVALID."
                    !numericSanityOk -> "Tool output contained malformed, blank, NaN, or infinite numeric values."
                    capRes.status != CapabilityStatus.SUCCEEDED -> "Capability status was ${capRes.status.name}, not SUCCEEDED."
                    else -> "Tool output validation status '$effectiveValidationStatus' is not VERIFIED."
                }

                val entry = ExecutedToolOutputSummary(
                    toolId = toolId,
                    status = toolStatus.key,
                    summary = if (isTrusted) capRes.summary else failureReason,
                    keyNumericValues = if (isTrusted) capRes.keyNumericValues else emptyMap(),
                    executedActually = executedActually,
                    callId = prov?.callId.orEmpty(),
                    toolVersion = prov?.toolVersion.orEmpty(),
                    attemptCount = prov?.attemptCount ?: 0,
                    durationMs = prov?.durationMs ?: 0L,
                    executionCompletedSuccessfully = completedSuccessfully,
                    outputSchemaValidated = schemaValidated,
                    validationStatus = effectiveValidationStatus,
                    trustedForGenerationContext = isTrusted,
                    failureReason = failureReason,
                )

                if (isTrusted) {
                    trustedTools.add(entry)
                } else {
                    untrustedTools.add(entry)
                }
            }
        }

        // Unmatched provenance records carry no verified ToolExecutionStatus -> NEVER fabricate SUCCESS.
        orchestration.toolProvenance
            .filter { it.toolId !in coveredToolIds }
            .forEach { prov ->
                untrustedTools.add(
                    ExecutedToolOutputSummary(
                        toolId = prov.toolId,
                        status = "unknown",
                        summary = "Unmatched tool provenance without confirmed execution/validation status.",
                        keyNumericValues = emptyMap(),
                        executedActually = prov.executedActually,
                        callId = prov.callId,
                        toolVersion = prov.toolVersion,
                        attemptCount = prov.attemptCount,
                        durationMs = prov.durationMs,
                        executionCompletedSuccessfully = false,
                        outputSchemaValidated = false,
                        validationStatus = "UNKNOWN",
                        trustedForGenerationContext = false,
                        failureReason = "Missing ToolExecutionStatus; provenance alone never proves valid output.",
                    )
                )
            }

        val dedupTrusted = trustedTools.distinctBy { "${it.toolId}:${it.callId}:${it.status}" }
        val dedupUntrusted = untrustedTools.distinctBy { "${it.toolId}:${it.callId}:${it.status}" }

        val selectedMethodologies = buildList {
            domainIntel?.engineResults
                ?.flatMap { it.candidateMethodologies }
                ?.filter { it.selected }
                ?.map { it.name }
                ?.let(::addAll)
            if (isEmpty()) {
                analysis.applicableMethods.take(3).map { it.methodName }.let(::addAll)
            }
        }.distinct()

        val applicableLaws = domainIntel?.engineResults
            ?.flatMap { it.applicableLawsOrFormulas }
            ?.distinct()
            .orEmpty()

        val edgeCases = domainIntel?.engineResults
            ?.flatMap { it.edgeCases }
            ?.distinct()
            .orEmpty()

        val missingInfo = buildList {
            addAll(understanding.missingOrAmbiguousInfo)
            domainIntel?.engineResults?.forEach { addAll(it.missingInformation) }
        }.distinct()

        val domainConflicts = domainIntel?.conflicts
            ?.map { "${it.conflictId}: ${it.description}" }
            .orEmpty()

        val reasoningSteps = orchestration.reasoningPlan.steps.map { step ->
            val checkpoint = step.verificationCheckpoint.takeIf { it.isNotBlank() }?.let { " [Check: $it]" }.orEmpty()
            "${step.stepOrder}. ${step.title} — ${step.purpose}$checkpoint"
        }

        val subproblems = orchestration.decomposition.subproblems.map { sub ->
            val deps = if (sub.dependsOn.isNotEmpty()) " (depends on ${sub.dependsOn.joinToString(",")})" else ""
            "${sub.id}: ${sub.title}$deps"
        }

        val uncertaintyLevel = visualResult?.overallUncertainty ?: understanding.visualUncertainty
        val visualWarnings = visualResult?.uncertaintyWarnings.orEmpty()

        // Preserve tool failure / unavailable disclosures visibly in unresolvedLimitations.
        val combinedLimitations = buildList {
            addAll(orchestration.unresolvedLimitations)
            dedupUntrusted.forEach { bad ->
                add("Tool '${bad.toolId}' result NOT used as evidence (status=${bad.status}, validation=${bad.validationStatus}): ${bad.failureReason.take(140)}")
            }
            unavailableTools.forEach { toolId ->
                add("Tool '$toolId' is unavailable and did NOT execute.")
            }
        }.distinct()

        val triggerReasons = evaluateTriggerReasons(
            isInformationSufficient = understanding.isInformationSufficient,
            trustedTools = dedupTrusted,
            domainConflicts = domainConflicts,
            wasDecomposed = orchestration.decomposition.wasDecomposed && orchestration.decomposition.subproblems.size >= 2,
            missingInfo = missingInfo,
            uncertaintyLevel = uncertaintyLevel,
            complexity = analysis.complexity,
            hasSpecializedDomainGuidance = domainIntel?.engineResults?.isNotEmpty() == true &&
                (selectedMethodologies.isNotEmpty() || applicableLaws.isNotEmpty()),
        )

        return QuestionGenerationGuidance(
            questionIndex = questionIndex,
            questionNumber = question.number.ifBlank { "Q${questionIndex + 1}" },
            originalQuestionText = question.questionText,
            primaryDomain = understanding.primaryDomain.key,
            secondaryDomains = understanding.secondaryDomains.map { it.key },
            taskIntent = understanding.taskIntent.key,
            expectedAnswerFormat = understanding.expectedAnswerFormat.name,
            complexity = analysis.complexity.name,
            isInformationSufficient = understanding.isInformationSufficient,
            visualUncertaintyLevel = uncertaintyLevel.key,
            visualUncertaintyWarnings = visualWarnings,
            selectedMethodologies = selectedMethodologies,
            applicableLawsOrFormulas = applicableLaws,
            edgeCases = edgeCases,
            missingInformation = missingInfo,
            domainConflicts = domainConflicts,
            reasoningStrategyName = orchestration.reasoningPlan.strategyName,
            reasoningSteps = reasoningSteps,
            subproblems = subproblems,
            executedTools = dedupTrusted,
            failedOrUntrustedTools = dedupUntrusted,
            unavailableTools = unavailableTools.toList(),
            unresolvedLimitations = combinedLimitations,
            shouldTriggerGuidedGeneration = triggerReasons.isNotEmpty(),
            triggerReasons = triggerReasons,
        )
    }

    fun buildBundle(questions: List<QuestionGenerationGuidance>): GenerationGuidanceBundle {
        val allTriggers = questions.flatMap { it.triggerReasons }.distinct()
        val shouldInvoke = questions.any { it.shouldTriggerGuidedGeneration }
        val summary = if (shouldInvoke) allTriggers.joinToString(",") else "direct_single_pass_sufficient"
        return GenerationGuidanceBundle(
            questions = questions,
            shouldInvokeGuidedPass = shouldInvoke,
            triggerSummary = summary,
        )
    }

    private fun areNumericValuesWellFormed(values: Map<String, String>): Boolean =
        values.values.all { raw ->
            val trimmed = raw.trim()
            trimmed.isNotEmpty() && trimmed.lowercase() !in MALFORMED_VALUE_TOKENS
        }

    private fun evaluateTriggerReasons(
        isInformationSufficient: Boolean,
        trustedTools: List<ExecutedToolOutputSummary>,
        domainConflicts: List<String>,
        wasDecomposed: Boolean,
        missingInfo: List<String>,
        uncertaintyLevel: VisualUncertaintyLevel,
        complexity: ProblemComplexity,
        hasSpecializedDomainGuidance: Boolean,
    ): List<String> {
        // Never waste a second Gemini call on unreadable or critically incomplete input.
        if (!isInformationSufficient) return emptyList()

        return buildList {
            if (trustedTools.isNotEmpty()) {
                add("executed_tool_output")
            }
            if (domainConflicts.isNotEmpty()) {
                add("domain_conflict")
            }
            if (wasDecomposed) {
                add("decomposed_problem")
            }
            if (missingInfo.isNotEmpty() || uncertaintyLevel in setOf(
                    VisualUncertaintyLevel.LOW_CONFIDENCE,
                    VisualUncertaintyLevel.CROPPED_INCOMPLETE,
                    VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING,
                )
            ) {
                add("missing_or_uncertain_data")
            }
            if (complexity != ProblemComplexity.DIRECT && hasSpecializedDomainGuidance) {
                add("domain_guided_complex")
            }
        }
    }
}
