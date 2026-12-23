package com.example.orchestrator

import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.ToolAvailability
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolRegistry
import java.util.UUID

/**
 * Central general-purpose Phase 4 Decision Engine & AI Orchestrator.
 * Evaluates registered capabilities dynamically via [CapabilityRegistry] (never hardcoding
 * specific questions or closed-list routing), plans reasoning & verification strategies,
 * decomposes multi-part tasks, executes available capabilities respecting dependencies,
 * and surfaces honest limitations / bounded self-correction directives.
 */
class AutonomousDecisionEngine(
    private val capabilityRegistry: CapabilityRegistry = DefaultCapabilityRegistryFactory.createDefault(),
    private val understandingEngine: ProblemUnderstandingEngine = ProblemUnderstandingEngine(),
    private val analysisEngine: ProblemAnalysisEngine = ProblemAnalysisEngine(),
    private val decomposer: ProblemDecomposer = ProblemDecomposer(understandingEngine),
    private val reasoningPlanner: ReasoningPlanner = ReasoningPlanner(),
    private val verificationPlanner: VerificationPlanner = VerificationPlanner(),
    private val toolRegistry: ToolRegistry = DefaultToolRegistryFactory.createDefault(),
    private val toolExecutionManager: ToolExecutionManager = ToolExecutionManager(toolRegistry),
) {

    fun orchestrate(
        input: ProblemInput,
        priorCorrectionAttempts: Int = 0,
        injectedSubproblemResults: List<SubproblemResult>? = null,
    ): OrchestrationResult {
        val understanding = understandingEngine.understand(input)
        val analysis = analysisEngine.analyze(understanding)
        val decomposition = decomposer.decompose(understanding, analysis)

        // 1. Query every capability in the registry dynamically for applicability
        val allCapabilities = capabilityRegistry.all()
        val selectedEntries = mutableListOf<CapabilityDecisionEntry>()
        val unnecessaryEntries = mutableListOf<CapabilityDecisionEntry>()

        allCapabilities.forEach { cap ->
            val evaluation = cap.evaluateApplicability(understanding, analysis)
            if (evaluation == null || evaluation.necessity == CapabilityNecessity.UNNECESSARY) {
                unnecessaryEntries.add(
                    CapabilityDecisionEntry(
                        descriptor = cap.descriptor,
                        necessity = CapabilityNecessity.UNNECESSARY,
                        reason = evaluation?.reason ?: "Not required for ${understanding.primaryDomain.displayName} (${understanding.taskIntent.key}).",
                        dependencies = emptyList(),
                        expectedOutputs = emptyList(),
                        parallelGroup = -1,
                    )
                )
            } else {
                selectedEntries.add(
                    CapabilityDecisionEntry(
                        descriptor = cap.descriptor,
                        necessity = evaluation.necessity,
                        reason = evaluation.reason,
                        dependencies = evaluation.dependencies,
                        expectedOutputs = evaluation.expectedOutputs,
                        parallelGroup = 0,
                    )
                )
            }
        }

        // Fallback: if nothing was marked NECESSARY for a solvable task, keep direct reasoning active
        if (understanding.isInformationSufficient &&
            selectedEntries.none { it.necessity == CapabilityNecessity.NECESSARY }
        ) {
            val directIdx = unnecessaryEntries.indexOfFirst { it.descriptor.id == CapabilityIds.DIRECT_REASONING }
            if (directIdx >= 0) {
                val moved = unnecessaryEntries.removeAt(directIdx)
                selectedEntries.add(
                    moved.copy(
                        necessity = CapabilityNecessity.NECESSARY,
                        reason = "Fallback to direct general reasoning when no specialized capability applies.",
                        expectedOutputs = listOf("structured_reasoning_summary"),
                    )
                )
            }
        }

        // 2. Topological ordering & parallel group assignment
        val (orderedSelected, parallelGroups, dependencyGraph) = scheduleExecution(selectedEntries)
        val executionOrder = orderedSelected.map { it.descriptor.id }

        val verificationPlan = verificationPlanner.planVerification(
            understanding = understanding,
            selectedCapabilities = orderedSelected,
            domainIntelligence = analysis.domainIntelligence,
        )
        val reasoningPlan = reasoningPlanner.buildPlan(
            understanding = understanding,
            analysis = analysis,
            decomposition = decomposition,
            selectedCapabilities = orderedSelected,
        )

        val unresolvedInitial = buildList {
            addAll(understanding.missingOrAmbiguousInfo)
            orderedSelected
                .filter { it.descriptor.availability != CapabilityAvailability.AVAILABLE }
                .forEach {
                    add("Selected capability '${it.descriptor.displayName}' is ${it.descriptor.availability.name}.")
                }
            analysis.domainIntelligence?.conflicts?.forEach { conflict ->
                add("Domain conflict (${conflict.conflictId}): ${conflict.description}")
            }
            analysis.domainIntelligence?.aggregatedUnsupportedConditions?.forEach {
                add(it)
            }
            analysis.domainIntelligence?.allRecommendedTools
                ?.filter { it.expectedAvailability != ToolAvailability.AVAILABLE }
                ?.forEach { ref ->
                    add("Recommended tool '${ref.toolId}' is ${ref.expectedAvailability.name}: ${ref.rationale}")
                }
        }.distinct()

        val orchestrationPlan = OrchestrationPlan(
            selectedCapabilities = orderedSelected,
            unnecessaryCapabilities = unnecessaryEntries,
            executionOrder = executionOrder,
            dependencyGraph = dependencyGraph,
            parallelGroups = parallelGroups,
            verificationRequirements = verificationPlan,
            expectedOutputs = orderedSelected.flatMap { it.expectedOutputs }.distinct(),
            stopConditions = verificationPlan.stopConditions,
            unresolvedLimitations = unresolvedInitial,
            isDirectReasoningOnly = orderedSelected.size == 1 &&
                orderedSelected.single().descriptor.id == CapabilityIds.DIRECT_REASONING,
        )

        // 3. Execute planned capabilities in dependency order
        val capabilityResults = linkedMapOf<String, CapabilityExecutionResult>()
        orderedSelected.forEach { entry ->
            val cap = capabilityRegistry.get(entry.descriptor.id)
            val requestId = "req_${entry.descriptor.id}_${UUID.randomUUID().toString().take(6)}"
            val result = executeCapabilitySafely(
                cap = cap,
                entry = entry,
                requestId = requestId,
                understanding = understanding,
                analysis = analysis,
                priorResults = capabilityResults,
            )
            capabilityResults[entry.descriptor.id] = result
        }

        // 4. Evaluate subproblems & check for contradictions
        val subproblemResults = injectedSubproblemResults ?: synthesizeSubproblemResults(
            decomposition = decomposition,
            understanding = understanding,
            analysis = analysis,
            capabilityResults = capabilityResults,
        )
        val contradictions = decomposer.detectContradictions(subproblemResults)

        // 5. Consolidate honest VerificationOutcome & bounded correction directive
        val verificationOutcome = verificationPlanner.evaluateOutcome(
            understanding = understanding,
            plan = verificationPlan,
            capabilityResults = capabilityResults,
            contradictions = contradictions,
            priorCorrectionAttempts = priorCorrectionAttempts,
        )

        // 6. Build user-safe ReasoningArtifact & AdaptiveSolutionParser-compatible JSON blocks
        val artifact = reasoningPlanner.buildReasoningArtifact(
            understanding = understanding,
            analysis = analysis,
            reasoningPlan = reasoningPlan,
            capabilityResults = capabilityResults,
            verificationOutcome = verificationOutcome,
            contradictions = contradictions,
        )
        val blocksJson = reasoningPlanner.toAdaptiveBlocksJson(artifact)

        val allLimitations = (unresolvedInitial + artifact.limitations).distinct()
        val hasDomainConflicts = !analysis.domainIntelligence?.conflicts.isNullOrEmpty()
        val canPresentAsVerified = verificationOutcome.overallStatus == ConsolidatedVerificationStatus.VERIFIED &&
            !contradictions.hasContradictions &&
            !hasDomainConflicts &&
            understanding.isInformationSufficient
        val allProvenance = capabilityResults.values.flatMap { it.toolProvenance }

        return OrchestrationResult(
            understanding = understanding,
            analysis = analysis,
            decomposition = decomposition,
            reasoningPlan = reasoningPlan,
            orchestrationPlan = orchestrationPlan,
            capabilityResults = capabilityResults,
            subproblemResults = subproblemResults,
            contradictions = contradictions,
            verificationOutcome = verificationOutcome,
            reasoningArtifact = artifact,
            parsedCompatibleBlocksJson = blocksJson,
            canPresentAsVerified = canPresentAsVerified,
            unresolvedLimitations = allLimitations,
            toolProvenance = allProvenance,
            domainIntelligence = analysis.domainIntelligence,
        )
    }

    private fun executeCapabilitySafely(
        cap: OrchestrationCapability?,
        entry: CapabilityDecisionEntry,
        requestId: String,
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
        priorResults: Map<String, CapabilityExecutionResult>,
    ): CapabilityExecutionResult {
        if (cap == null) {
            return CapabilityExecutionResult(
                requestId = requestId,
                capabilityId = entry.descriptor.id,
                status = CapabilityStatus.NOT_AVAILABLE,
                summary = "Capability '${entry.descriptor.id}' is not registered.",
            )
        }

        // Honest availability gate before calling execute
        when (cap.descriptor.availability) {
            CapabilityAvailability.NOT_AVAILABLE -> {
                return CapabilityExecutionResult(
                    requestId = requestId,
                    capabilityId = cap.descriptor.id,
                    status = CapabilityStatus.NOT_AVAILABLE,
                    summary = "${cap.descriptor.displayName} is NOT_AVAILABLE in current runtime phase.",
                )
            }
            CapabilityAvailability.PLANNED -> {
                return CapabilityExecutionResult(
                    requestId = requestId,
                    capabilityId = cap.descriptor.id,
                    status = CapabilityStatus.PLANNED,
                    summary = "${cap.descriptor.displayName} is PLANNED for Phase 5 Tool Registry.",
                )
            }
            CapabilityAvailability.DISABLED -> {
                return CapabilityExecutionResult(
                    requestId = requestId,
                    capabilityId = cap.descriptor.id,
                    status = CapabilityStatus.SKIPPED,
                    summary = "${cap.descriptor.displayName} is disabled.",
                )
            }
            CapabilityAvailability.AVAILABLE -> Unit
        }

        // Check dependency completion (only block on AVAILABLE failed/timed-out dependencies)
        val failedDep = entry.dependencies.firstOrNull { depId ->
            val depRes = priorResults[depId]
            depRes != null && depRes.status in setOf(
                CapabilityStatus.FAILED,
                CapabilityStatus.TIMEOUT,
                CapabilityStatus.BLOCKED_DEPENDENCY,
            )
        }
        if (failedDep != null) {
            return CapabilityExecutionResult(
                requestId = requestId,
                capabilityId = cap.descriptor.id,
                status = CapabilityStatus.BLOCKED_DEPENDENCY,
                summary = "Blocked because dependency '$failedDep' did not succeed.",
                errorReason = "Failed upstream dependency: $failedDep",
            )
        }

        val startedNs = System.nanoTime()
        return try {
            val req = CapabilityRequest(
                requestId = requestId,
                capabilityId = cap.descriptor.id,
                operationName = "execute_${cap.descriptor.id}",
                understanding = understanding,
                analysis = analysis,
                expectedOutputs = entry.expectedOutputs,
                dependencies = entry.dependencies,
                toolRegistry = toolRegistry,
                toolExecutionManager = toolExecutionManager,
                toolExecutionContext = ToolExecutionContext(traceId = requestId),
            )
            val res = cap.execute(req)
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            res.copy(durationMs = elapsedMs)
        } catch (t: Throwable) {
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            CapabilityExecutionResult(
                requestId = requestId,
                capabilityId = cap.descriptor.id,
                status = CapabilityStatus.FAILED,
                summary = "${cap.descriptor.displayName} encountered an execution error.",
                errorReason = t.message ?: t.javaClass.simpleName,
                durationMs = elapsedMs,
            )
        }
    }

    private fun scheduleExecution(
        entries: List<CapabilityDecisionEntry>,
    ): Triple<List<CapabilityDecisionEntry>, List<List<String>>, Map<String, List<String>>> {
        val byId = entries.associateBy { it.descriptor.id }
        val activeIds = byId.keys
        val cleanedDeps = entries.associate { entry ->
            entry.descriptor.id to entry.dependencies.filter { it in activeIds && it != entry.descriptor.id }.distinct()
        }

        val remaining = byId.keys.toMutableSet()
        val levelById = linkedMapOf<String, Int>()
        val ordered = mutableListOf<CapabilityDecisionEntry>()
        val groups = mutableListOf<List<String>>()

        var currentGroup = 0
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { id ->
                cleanedDeps[id].orEmpty().all { dep -> dep !in remaining }
            }.sortedBy { byId[it]?.descriptor?.executionOrderHint ?: 50 }

            val batch = if (ready.isNotEmpty()) {
                ready
            } else {
                // Break any malformed custom cycle cleanly using executionOrderHint
                listOf(remaining.minBy { byId[it]?.descriptor?.executionOrderHint ?: 50 })
            }

            groups.add(batch)
            batch.forEach { id ->
                remaining.remove(id)
                levelById[id] = currentGroup
                val original = byId.getValue(id)
                ordered.add(
                    original.copy(
                        dependencies = cleanedDeps[id].orEmpty(),
                        parallelGroup = currentGroup,
                    )
                )
            }
            currentGroup++
        }

        return Triple(ordered, groups, cleanedDeps)
    }

    private fun synthesizeSubproblemResults(
        decomposition: DecompositionPlan,
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
        capabilityResults: Map<String, CapabilityExecutionResult>,
    ): List<SubproblemResult> {
        if (decomposition.subproblems.isEmpty()) return emptyList()
        return decomposition.subproblems.map { sub ->
            val mergedValues = linkedMapOf<String, String>()
            capabilityResults.values
                .filter { it.status == CapabilityStatus.SUCCEEDED }
                .forEach { mergedValues.putAll(it.keyNumericValues) }

            val invalidCap = capabilityResults.values.firstOrNull {
                it.outputs["validationStatus"] == "INVALID" || it.status == CapabilityStatus.FAILED
            }
            val status = when {
                !understanding.isInformationSufficient -> ConsolidatedVerificationStatus.INSUFFICIENT_DATA
                invalidCap != null -> ConsolidatedVerificationStatus.INVALID
                capabilityResults.values.any { it.status == CapabilityStatus.NOT_AVAILABLE || it.status == CapabilityStatus.PLANNED } ->
                    ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
                else -> ConsolidatedVerificationStatus.VERIFIED
            }
            SubproblemResult(
                subproblemId = sub.id,
                status = status,
                summaryOutput = "${sub.title}: prepared ${sub.expectedOutput} (${analysis.applicableMethods.firstOrNull()?.methodName ?: "domain reasoning"}).",
                keyValues = mergedValues,
                issues = invalidCap?.let { listOf(it.summary) } ?: emptyList(),
            )
        }
    }
}
