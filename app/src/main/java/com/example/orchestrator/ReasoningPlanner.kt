package com.example.orchestrator

import org.json.JSONArray
import org.json.JSONObject

class ReasoningPlanner {

    fun buildPlan(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
        decomposition: DecompositionPlan,
        selectedCapabilities: List<CapabilityDecisionEntry>,
    ): ReasoningPlan {
        if (!understanding.isInformationSufficient) {
            return ReasoningPlan(
                strategyName = "Insufficient-Data Halting Plan",
                isDirectPath = true,
                adaptationReason = "Critical visual or textual inputs are missing/unreadable; halt solving instead of guessing.",
                steps = listOf(
                    ReasoningStepPlan(
                        stepOrder = 1,
                        title = "Document Missing Inputs",
                        purpose = "Surface missing, cropped, or [UNREADABLE] constraints explicitly.",
                        expectedArtifact = "missing_information_report",
                        requiredCapabilities = listOf(CapabilityIds.IMAGE_UNDERSTANDING),
                        verificationCheckpoint = "Confirm no fabricated assumptions were introduced.",
                    ),
                    ReasoningStepPlan(
                        stepOrder = 2,
                        title = "Return Honest Limitation Summary",
                        purpose = "Guide user to retake or supply missing parameters.",
                        expectedArtifact = "insufficient_information_notice",
                    ),
                ),
            )
        }

        val activeCapIds = selectedCapabilities
            .filter { it.necessity == CapabilityNecessity.NECESSARY }
            .map { it.descriptor.id }

        // Direct concise path for simple conceptual/theoretical questions
        if (analysis.canSolveDirectly &&
            analysis.complexity == ProblemComplexity.DIRECT &&
            understanding.taskIntent == TaskIntent.CONCEPTUAL_EXPLANATION
        ) {
            return ReasoningPlan(
                strategyName = "Direct Conceptual Reasoning Plan",
                isDirectPath = true,
                adaptationReason = "Simple conceptual question requires clear explanation without invoking heavy calculation or validator tools.",
                steps = listOf(
                    ReasoningStepPlan(
                        stepOrder = 1,
                        title = "Interpret Conceptual Scope",
                        purpose = "Identify key concepts, definitions, or comparisons asked.",
                        expectedArtifact = "problem_interpretation",
                        requiredCapabilities = listOf(CapabilityIds.DIRECT_REASONING),
                    ),
                    ReasoningStepPlan(
                        stepOrder = 2,
                        title = "Synthesize Structured Explanation",
                        purpose = "Explain core principles and relationships concisely.",
                        expectedArtifact = "conceptual_answer",
                        requiredCapabilities = activeCapIds.ifEmpty { listOf(CapabilityIds.DIRECT_REASONING) },
                        verificationCheckpoint = "Ensure explanation directly answers every asked point without fabricating data.",
                    ),
                ),
            )
        }

        // Decomposed multi-subproblem adaptive plan
        if (decomposition.wasDecomposed && decomposition.subproblems.size >= 2) {
            val steps = buildList {
                var order = 1
                if (understanding.artifacts.hasTables || understanding.visualResult != null) {
                    add(
                        ReasoningStepPlan(
                            stepOrder = order++,
                            title = "Audit Visual & Tabular Inputs",
                            purpose = "Preserve row/column structure and flag any uncertain/unreadable cells.",
                            expectedArtifact = "verified_visual_context",
                            requiredCapabilities = listOf(CapabilityIds.TABLE_ANALYSIS, CapabilityIds.IMAGE_UNDERSTANDING).filter { it in activeCapIds },
                            verificationCheckpoint = "Confirm no empty or [UNREADABLE] entries were dropped.",
                        )
                    )
                }
                decomposition.subproblems.forEach { sub ->
                    val capsForSub = activeCapIds.filter { id ->
                        isCapabilityRelevantForSubproblem(id, sub)
                    }.ifEmpty { listOf(CapabilityIds.DIRECT_REASONING) }
                    add(
                        ReasoningStepPlan(
                            stepOrder = order++,
                            title = "Solve ${sub.title}",
                            purpose = "Resolve subproblem `${sub.id}` (${sub.intent.key}) respecting dependencies ${sub.dependsOn}.",
                            expectedArtifact = sub.expectedOutput,
                            requiredCapabilities = capsForSub,
                            verificationCheckpoint = sub.verificationCriteria.joinToString("; "),
                        )
                    )
                }
                add(
                    ReasoningStepPlan(
                        stepOrder = order,
                        title = "Reconcile & Verify Combined Result",
                        purpose = "Check for contradictions across subproblem results and synthesize final presentation.",
                        expectedArtifact = "reconciled_final_solution",
                        requiredCapabilities = activeCapIds,
                        verificationCheckpoint = "No cross-subproblem contradictions or unverified claims.",
                    )
                )
            }
            return ReasoningPlan(
                strategyName = "Decomposed Multi-Stage Plan (${decomposition.subproblems.size} subproblems)",
                isDirectPath = false,
                adaptationReason = decomposition.reason,
                steps = steps,
            )
        }

        // Domain-adaptive single-question multi-stage plans (enriched by Phase 6 domain blueprints when available)
        val primaryDomainResult = analysis.domainIntelligence?.engineResults?.firstOrNull()
        val selectedMethodology = analysis.domainIntelligence?.allCandidateMethodologies
            ?.filter { it.selected }
            ?.maxByOrNull { it.suitabilityScore }
        val domainBlueprints = primaryDomainResult?.stepBlueprints.orEmpty().sortedBy { it.order }

        val steps = buildList {
            var order = 1
            if (domainBlueprints.isNotEmpty()) {
                domainBlueprints.forEach { bp ->
                    add(
                        ReasoningStepPlan(
                            stepOrder = order++,
                            title = bp.title,
                            purpose = bp.description,
                            expectedArtifact = bp.expectedOutput,
                            requiredCapabilities = activeCapIds.filter {
                                it != CapabilityIds.LP_VALIDATION && it != CapabilityIds.MATHEMATICAL_VERIFICATION
                            }.ifEmpty { listOf(CapabilityIds.DIRECT_REASONING) },
                        )
                    )
                }
            } else {
                add(
                    ReasoningStepPlan(
                        stepOrder = order++,
                        title = "Structure Given Data & Constraints",
                        purpose = "Extract known variables (${understanding.knownData.size}), constraints (${understanding.constraints.size}), units, and unknowns.",
                        expectedArtifact = "structured_problem_state",
                        requiredCapabilities = listOfNotNull(
                            CapabilityIds.TABLE_ANALYSIS.takeIf { it in activeCapIds },
                            CapabilityIds.DIRECT_REASONING.takeIf { it in activeCapIds },
                        ),
                    )
                )
                add(
                    ReasoningStepPlan(
                        stepOrder = order++,
                        title = selectedMethodology?.name
                            ?: analysis.applicableMethods.firstOrNull()?.methodName
                            ?: "Apply Primary Domain Method",
                        purpose = selectedMethodology?.description
                            ?: analysis.applicableRelationships.firstOrNull()
                            ?: "Apply domain reasoning cleanly.",
                        expectedArtifact = understanding.expectedAnswerFormat.key,
                        requiredCapabilities = activeCapIds.filter {
                            it != CapabilityIds.LP_VALIDATION && it != CapabilityIds.MATHEMATICAL_VERIFICATION
                        }.ifEmpty { listOf(CapabilityIds.DIRECT_REASONING) },
                    )
                )
            }
            if (understanding.requiredVerificationLevel != VerificationLevel.LIGHT_CONSISTENCY) {
                add(
                    ReasoningStepPlan(
                        stepOrder = order,
                        title = "Execute Verification Checkpoint",
                        purpose = selectedMethodology?.verificationStrategy?.takeIf { it.isNotBlank() }
                            ?: analysis.verificationStrategySummary,
                        expectedArtifact = "verification_evidence",
                        requiredCapabilities = activeCapIds.filter {
                            it in setOf(
                                CapabilityIds.LP_VALIDATION,
                                CapabilityIds.MATHEMATICAL_VERIFICATION,
                                CapabilityIds.PROGRAMMING_ANALYSIS,
                                CapabilityIds.NUMERICAL_COMPUTATION,
                                CapabilityIds.TABLE_ANALYSIS,
                                CapabilityIds.IMAGE_UNDERSTANDING,
                                CapabilityIds.CODE_EXECUTION,
                            )
                        },
                        verificationCheckpoint = analysis.verificationStrategySummary,
                    )
                )
            }
        }

        val strategyTitle = if (selectedMethodology != null) {
            "Adaptive ${understanding.primaryDomain.displayName} Plan — ${selectedMethodology.name}"
        } else {
            "Adaptive ${understanding.primaryDomain.displayName} Plan"
        }

        return ReasoningPlan(
            strategyName = strategyTitle,
            isDirectPath = activeCapIds == listOf(CapabilityIds.DIRECT_REASONING),
            adaptationReason = selectedMethodology?.decisionReason?.takeIf { it.isNotBlank() }
                ?: analysis.applicableMethods.firstOrNull()?.rationale
                ?: "Selected dynamically for ${understanding.primaryDomain.displayName} (${understanding.taskIntent.key}).",
            steps = steps,
        )
    }

    fun buildReasoningArtifact(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
        reasoningPlan: ReasoningPlan,
        capabilityResults: Map<String, CapabilityExecutionResult>,
        verificationOutcome: VerificationOutcome,
        contradictions: ContradictionReport,
    ): ReasoningArtifact {
        val givenItems = buildList {
            understanding.knownData.forEach { fact ->
                val unitSuffix = if (fact.unit.isNotBlank()) " ${fact.unit}" else ""
                add("${fact.name} = ${fact.value}$unitSuffix")
            }
            understanding.constraints.forEach { add("Constraint: $it") }
            if (understanding.artifacts.hasTables) {
                add("Tables attached: ${understanding.artifacts.tables.size}")
            }
            if (understanding.artifacts.codeSnippets.isNotEmpty()) {
                add("Code snippets attached: ${understanding.artifacts.codeSnippets.size}")
            }
        }

        val intermediateFindings = buildList {
            capabilityResults.values.forEach { res ->
                when (res.status) {
                    CapabilityStatus.SUCCEEDED ->
                        add("[${res.capabilityId}] ${res.summary}")
                    CapabilityStatus.NOT_AVAILABLE, CapabilityStatus.PLANNED ->
                        add("[${res.capabilityId}: ${res.status.name}] ${res.summary}")
                    CapabilityStatus.FAILED, CapabilityStatus.TIMEOUT, CapabilityStatus.BLOCKED_DEPENDENCY ->
                        add("[${res.capabilityId}: ${res.status.name}] ${res.errorReason ?: res.summary}")
                    CapabilityStatus.SKIPPED -> Unit
                }
            }
        }

        val verificationEvidence = buildList {
            add("Status: ${verificationOutcome.overallStatus.key}")
            addAll(verificationOutcome.verifiedClaims)
            verificationOutcome.unverifiedClaims.forEach { add("Unverified: $it") }
            verificationOutcome.invalidFindings.forEach { add("Invalid: $it") }
        }

        val limitations = buildList {
            addAll(understanding.missingOrAmbiguousInfo)
            if (contradictions.hasContradictions) {
                addAll(contradictions.descriptions)
            }
            capabilityResults.values
                .filter { it.status == CapabilityStatus.NOT_AVAILABLE || it.status == CapabilityStatus.PLANNED }
                .forEach { add("${it.capabilityId} is ${it.status.name}: not executed.") }
        }.distinct()

        val conclusion = when (verificationOutcome.overallStatus) {
            ConsolidatedVerificationStatus.INSUFFICIENT_DATA ->
                "Cannot complete reliable solving: missing or unreadable inputs detected."
            ConsolidatedVerificationStatus.INVALID ->
                "Validation flagged conflicting or invalid findings requiring correction (${verificationOutcome.invalidFindings.firstOrNull().orEmpty()})."
            ConsolidatedVerificationStatus.UNVERIFIED ->
                "Execution plan ready/attempted; independent verification could not be completed with currently available tools."
            ConsolidatedVerificationStatus.PARTIALLY_VERIFIED ->
                "Partially verified: ${verificationOutcome.summaryMessage}"
            ConsolidatedVerificationStatus.VERIFIED ->
                verificationOutcome.summaryMessage
            ConsolidatedVerificationStatus.NOT_APPLICABLE ->
                "No verification check applied to this input."
        }

        return ReasoningArtifact(
            problemInterpretation = analysis.whatToSolve,
            givenInformation = givenItems,
            selectedMethod = reasoningPlan.strategyName,
            solutionSteps = reasoningPlan.steps.map { "${it.stepOrder}. ${it.title}: ${it.purpose}" },
            intermediateResults = intermediateFindings,
            verificationEvidence = verificationEvidence,
            finalConclusion = conclusion,
            limitations = limitations,
        )
    }

    /**
     * Emits AdaptiveSolutionParser-compatible JSON blocks without touching ResultsScreen or Renderers.
     */
    fun toAdaptiveBlocksJson(artifact: ReasoningArtifact): String {
        val arr = JSONArray()
        arr.put(
            JSONObject().apply {
                put("type", "heading")
                put("level", 2)
                put("text", artifact.selectedMethod)
            }
        )
        arr.put(
            JSONObject().apply {
                put("type", "paragraph")
                put("text", artifact.problemInterpretation)
            }
        )
        if (artifact.solutionSteps.isNotEmpty()) {
            arr.put(
                JSONObject().apply {
                    put("type", "list")
                    put("title", "Reasoning Plan")
                    put("ordered", true)
                    put("items", JSONArray(artifact.solutionSteps))
                }
            )
        }
        if (artifact.verificationEvidence.isNotEmpty()) {
            arr.put(
                JSONObject().apply {
                    put("type", "list")
                    put("title", "Verification Evidence")
                    put("ordered", false)
                    put("items", JSONArray(artifact.verificationEvidence))
                }
            )
        }
        if (artifact.limitations.isNotEmpty()) {
            arr.put(
                JSONObject().apply {
                    put("type", "callout")
                    put("variant", "warning")
                    put("title", "Limitations & Unverified Capabilities")
                    put("text", artifact.limitations.joinToString(" "))
                }
            )
        }
        arr.put(
            JSONObject().apply {
                put("type", "callout")
                put("variant", if (artifact.limitations.isEmpty()) "key_result" else "info")
                put("title", "Orchestration Conclusion")
                put("text", artifact.finalConclusion)
            }
        )
        return arr.toString()
    }

    private fun isCapabilityRelevantForSubproblem(
        capabilityId: String,
        sub: SubproblemNode,
    ): Boolean = when (capabilityId) {
        CapabilityIds.LP_VALIDATION -> sub.domain == AcademicDomain.LINEAR_PROGRAMMING || sub.domain == AcademicDomain.OPERATIONS_RESEARCH
        CapabilityIds.PROGRAMMING_ANALYSIS,
        CapabilityIds.CODE_EXECUTION ->
            sub.domain in setOf(AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON, AcademicDomain.DATA_STRUCTURES_ALGORITHMS) ||
                sub.intent in setOf(TaskIntent.PROGRAMMING_IMPLEMENTATION, TaskIntent.PROGRAMMING_DEBUGGING, TaskIntent.OUTPUT_TRACING)
        CapabilityIds.PHYSICS_ANALYSIS -> sub.domain == AcademicDomain.PHYSICS
        CapabilityIds.ELECTRONICS_ANALYSIS -> sub.domain == AcademicDomain.ELECTRONICS
        CapabilityIds.STATISTICS_ANALYSIS -> sub.domain == AcademicDomain.STATISTICS || sub.domain == AcademicDomain.PROBABILITY
        CapabilityIds.NETWORKING_ANALYSIS -> sub.domain == AcademicDomain.COMPUTER_NETWORKS
        else -> true
    }
}
