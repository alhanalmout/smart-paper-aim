package com.example.verification

import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.TaskIntent
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolProvenance
import com.example.tools.ToolTypedValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * Layer A — Structural Verification: question-intent alignment, completeness,
 * missing requested components, missing derivations, and absent conclusions.
 * Carefully distinguishes incomplete solutions from incorrect solutions.
 */
object StructuralVerificationLayer {

    fun verify(
        context: VerificationContext,
        stepTargets: List<SolutionStepTarget>,
    ): LayerVerificationOutcome {
        val u = context.understanding
        val sol = context.solution
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()
        val limitations = mutableListOf<String>()

        if (!u.isInformationSufficient) {
            val ev = VerificationEvidence(
                evidenceId = "ev_struct_missing_input",
                layer = VerificationLayer.STRUCTURAL,
                targetId = "problem_input",
                whatWasChecked = "Input sufficiency before structural audit",
                verificationMethod = "structural_input_gate",
                expectedConditions = "Problem statement and essential inputs are present and legible.",
                actualResult = "INSUFFICIENT_DATA",
                supportingDetail = u.missingOrAmbiguousInfo.joinToString("; ").ifBlank { "Critical problem input missing." },
                provenance = "ProblemUnderstandingEngine",
                limitations = listOf("Cannot assess solution completeness reliably without complete question inputs."),
                reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                status = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                severity = VerificationSeverity.CRITICAL,
            )
            return LayerVerificationOutcome(
                layer = VerificationLayer.STRUCTURAL,
                status = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                summary = ev.supportingDetail,
                evidence = listOf(ev),
                issues = listOf(ev.supportingDetail),
                independentlyVerified = true,
            )
        }

        // 1. Conclusion / final answer presence
        val hasConclusion = sol.finalAnswer.isNotBlank() || sol.codeSnippets.isNotEmpty()
        if (!hasConclusion) {
            issues.add("Solution is missing a final answer or concluding output.")
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_struct_conclusion",
                    layer = VerificationLayer.STRUCTURAL,
                    targetId = "final_answer",
                    whatWasChecked = "Presence of final answer or requested deliverable",
                    verificationMethod = "structural_completeness_check",
                    expectedConditions = "Non-empty final answer/conclusion (or code deliverable).",
                    actualResult = "Missing conclusion",
                    supportingDetail = "Incomplete solution: no final answer was provided.",
                    provenance = "StructuralVerificationLayer",
                    reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                    severity = VerificationSeverity.WARNING,
                )
            )
        } else {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_struct_conclusion",
                    layer = VerificationLayer.STRUCTURAL,
                    targetId = "final_answer",
                    whatWasChecked = "Presence of final answer or requested deliverable",
                    verificationMethod = "structural_completeness_check",
                    expectedConditions = "Non-empty final answer/conclusion.",
                    actualResult = "Present",
                    supportingDetail = "Solution provides a concluding output.",
                    provenance = "StructuralVerificationLayer",
                    reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                    status = ConsolidatedVerificationStatus.VERIFIED,
                )
            )
        }

        // 2. Derivation steps presence for non-trivial intents
        val expectsSteps = u.taskIntent in setOf(
            TaskIntent.CALCULATION,
            TaskIntent.PROOF_OR_DERIVATION,
            TaskIntent.DATA_ANALYSIS,
            TaskIntent.MULTI_STEP_INTERDISCIPLINARY,
            TaskIntent.OUTPUT_TRACING,
        )
        if (expectsSteps && stepTargets.isEmpty()) {
            issues.add("Missing intermediate derivation/reasoning steps for ${u.taskIntent.key} problem.")
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_struct_steps_missing",
                    layer = VerificationLayer.STRUCTURAL,
                    targetId = "solution_steps",
                    whatWasChecked = "Presence of derivation steps for ${u.taskIntent.key}",
                    verificationMethod = "structural_completeness_check",
                    expectedConditions = "At least one intermediate reasoning/calculation step.",
                    actualResult = "0 steps present",
                    supportingDetail = "Solution is incomplete (missing derivation steps); incomplete is distinct from incorrect.",
                    provenance = "StructuralVerificationLayer",
                    reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                    status = ConsolidatedVerificationStatus.PARTIALLY_VERIFIED,
                    severity = VerificationSeverity.WARNING,
                )
            )
        }

        // 3. Question-intent alignment
        val lowerAns = (sol.finalAnswer + "\n" + sol.steps.joinToString("\n")).lowercase(Locale.ROOT)
        val asksCode = u.taskIntent == TaskIntent.PROGRAMMING_IMPLEMENTATION ||
            u.taskIntent == TaskIntent.PROGRAMMING_DEBUGGING
        val hasCode = sol.codeSnippets.isNotEmpty() ||
            Regex("\\b(?:class\\s+\\w+|def\\s+\\w+|fun\\s+\\w+|public\\s+static\\s+void\\s+main|int\\s+main\\s*\\(|#include)\\b")
                .containsMatchIn(sol.finalAnswer + "\n" + sol.steps.joinToString("\n"))

        if (asksCode && !hasCode) {
            issues.add("Question-intent mismatch: programming code was requested, but solution provides prose only without code.")
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_struct_intent_code_missing",
                    layer = VerificationLayer.STRUCTURAL,
                    targetId = "intent_alignment",
                    whatWasChecked = "Question-intent alignment (code requested vs delivered)",
                    verificationMethod = "intent_deliverable_check",
                    expectedConditions = "Source code deliverable matching ${u.taskIntent.key}.",
                    actualResult = "No code block or source syntax detected",
                    supportingDetail = "Solution fails to deliver the requested code artifact.",
                    provenance = "StructuralVerificationLayer",
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        val asksNumeric = u.taskIntent == TaskIntent.CALCULATION &&
            u.primaryDomain in setOf(
                AcademicDomain.MATHEMATICS,
                AcademicDomain.PHYSICS,
                AcademicDomain.ELECTRONICS,
                AcademicDomain.STATISTICS,
                AcademicDomain.PROBABILITY,
                AcademicDomain.LINEAR_PROGRAMMING,
                AcademicDomain.COMPUTER_NETWORKS,
            )
        val hasNumberInFinal = Regex("-?\\d+(?:\\.\\d+)?").containsMatchIn(sol.finalAnswer)
        if (asksNumeric && sol.finalAnswer.isNotBlank() && !hasNumberInFinal &&
            !Regex("\\b(?:infeasible|unbounded|undefined|impossible|no\\s+solution|cannot)\\b").containsMatchIn(lowerAns)
        ) {
            issues.add("Question-intent mismatch: calculation was requested, but final answer contains no numeric value or infeasibility verdict.")
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_struct_intent_numeric_missing",
                    layer = VerificationLayer.STRUCTURAL,
                    targetId = "intent_alignment",
                    whatWasChecked = "Question-intent alignment (numeric calculation vs final answer)",
                    verificationMethod = "intent_deliverable_check",
                    expectedConditions = "Numeric value (or explicit infeasible/unbounded/impossible determination).",
                    actualResult = "Non-numeric final answer: '${sol.finalAnswer.take(80)}'",
                    supportingDetail = "Final answer does not match the calculation intent.",
                    provenance = "StructuralVerificationLayer",
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        // 4. Unit presence check when problem specifies physical/network units
        val unitCheckDomains = setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS, AcademicDomain.COMPUTER_NETWORKS)
        val expectsUnits = u.primaryDomain in unitCheckDomains && u.unitsAndDimensions.isNotEmpty()
        if (expectsUnits && sol.finalAnswer.isNotBlank() && hasNumberInFinal) {
            val hasUnitInFinal = Regex("\\d+(?:\\.\\d+)?\\s*(mm|cm|km|m/s|km/h|m|mg|kg|g|ms|µs|us|ns|min|hours|hr|h|s|mA|µA|uA|A|mV|kV|V|kOhm|MOhm|ohms|ohm|kΩ|Ω|mL|L|Mbps|Gbps|kbps|bps|MB|GB|KB|bytes|byte|bits|bit|J|N|W|Hz|%)\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(sol.finalAnswer)
            if (!hasUnitInFinal) {
                issues.add("Final answer is missing explicit physical/data units.")
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_struct_missing_units",
                        layer = VerificationLayer.STRUCTURAL,
                        targetId = "final_answer_units",
                        whatWasChecked = "Presence of units in quantitative ${u.primaryDomain.displayName} final answer",
                        verificationMethod = "unit_presence_check",
                        expectedConditions = "Numeric final answer carries explicit units (input units: ${u.unitsAndDimensions.joinToString(", ")}).",
                        actualResult = "No recognized unit attached to final answer '${sol.finalAnswer.take(80)}'",
                        supportingDetail = "Ambiguous or missing unit prevents unambiguous interpretation.",
                        provenance = "StructuralVerificationLayer",
                        reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                        status = ConsolidatedVerificationStatus.UNVERIFIED,
                        severity = VerificationSeverity.WARNING,
                    )
                )
            }
        }

        limitations.add("Structural checks verify completeness and intent alignment only; they do not prove mathematical or semantic correctness.")
        val status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
        return LayerVerificationOutcome(
            layer = VerificationLayer.STRUCTURAL,
            status = status,
            summary = if (issues.isEmpty()) "Structural completeness and intent alignment passed." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            limitations = limitations,
            independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.VERIFIED },
        )
    }
}

/**
 * Layer B — Methodology Verification: inspects Phase 6 domain intelligence recommendations,
 * prerequisites, inappropriate methods, mixed-domain dependencies, and conflicting assumptions.
 */
object MethodologyVerificationLayer {

    fun verify(context: VerificationContext): LayerVerificationOutcome {
        val intel = context.domainIntelligence
        val sol = context.solution
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()
        val limitations = mutableListOf<String>()

        if (intel == null || intel.engineResults.isEmpty()) {
            limitations.add("No Phase 6 domain intelligence engine matched; methodology check skipped.")
            return LayerVerificationOutcome(
                layer = VerificationLayer.METHODOLOGY,
                status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                summary = "No applicable domain methodology metadata available.",
                limitations = limitations,
                executed = false,
            )
        }

        // 1. Conflicting assumptions across domains
        intel.conflicts.forEach { conflict ->
            issues.add("Mixed-domain assumption conflict (${conflict.conflictId}): ${conflict.description}")
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_method_conflict_${conflict.conflictId}",
                    layer = VerificationLayer.METHODOLOGY,
                    targetId = conflict.conflictId,
                    whatWasChecked = "Cross-domain assumption consistency",
                    verificationMethod = "phase6_conflict_detection",
                    expectedConditions = "Compatible assumptions across active domain engines.",
                    actualResult = conflict.description,
                    supportingDetail = conflict.description,
                    provenance = "DomainIntelligenceCoordinator (${conflict.engineIds.joinToString(",")})",
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        // 2. Check explicit methodology suitability against domain intelligence
        val statedMethod = sol.methodologyUsed.lowercase(Locale.ROOT)
        val orMeta = intel.engineResults.firstOrNull { it.domain in setOf(AcademicDomain.OPERATIONS_RESEARCH, AcademicDomain.INTEGER_PROGRAMMING, AcademicDomain.LINEAR_PROGRAMMING) }?.domainSpecificMetadata
        if (statedMethod.isNotBlank() && orMeta != null) {
            val modelClass = orMeta["modelClass"]
            val usedLinearSimplex = "simplex" in statedMethod || "graphical" in statedMethod || "linear lp" in statedMethod
            if (modelClass == "NONLINEAR" && usedLinearSimplex) {
                issues.add("Unsupported methodology: '$statedMethod' applied to a NONLINEAR optimization model.")
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_method_nonlinear_simplex",
                        layer = VerificationLayer.METHODOLOGY,
                        targetId = "methodology",
                        whatWasChecked = "Suitability of stated methodology for $modelClass model",
                        verificationMethod = "domain_methodology_prerequisite_check",
                        expectedConditions = "Nonlinear optimization requires KKT/calculus/nonlinear methods, not linear Simplex.",
                        actualResult = "Stated method: ${sol.methodologyUsed}",
                        supportingDetail = "Linear Simplex vertex theorem is invalid for nonlinear objective/constraints.",
                        provenance = "OperationsResearchIntelligenceEngine",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
            if (modelClass in setOf("ILP", "MILP") && usedLinearSimplex && "branch" !in statedMethod && "cutting" !in statedMethod && "relaxation" !in statedMethod) {
                issues.add("Unsupported methodology: continuous Simplex/graphical method alone does not enforce $modelClass integrality.")
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_method_ilp_simplex",
                        layer = VerificationLayer.METHODOLOGY,
                        targetId = "methodology",
                        whatWasChecked = "Integrality prerequisite for $modelClass methodology",
                        verificationMethod = "domain_methodology_prerequisite_check",
                        expectedConditions = "Branch-and-bound, cutting planes, or explicit integrality enforcement.",
                        actualResult = "Stated method: ${sol.methodologyUsed}",
                        supportingDetail = "Continuous LP optimum can violate integer variable constraints.",
                        provenance = "OperationsResearchIntelligenceEngine",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        // 3. Check missing prerequisites reported by domain engines
        if (intel.aggregatedMissingInfo.isNotEmpty()) {
            intel.aggregatedMissingInfo.forEachIndexed { idx, missing ->
                issues.add("Missing methodology prerequisite: $missing")
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_method_missing_prereq_$idx",
                        layer = VerificationLayer.METHODOLOGY,
                        targetId = "prerequisites",
                        whatWasChecked = "Domain methodology prerequisite availability",
                        verificationMethod = "phase6_missing_info_check",
                        expectedConditions = "All required model parameters and preconditions stated.",
                        actualResult = missing,
                        supportingDetail = missing,
                        provenance = "Phase 6 DomainIntelligenceCoordinator",
                        reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                        status = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                        severity = VerificationSeverity.WARNING,
                    )
                )
            }
        }

        // 4. Positive alignment evidence when stated method matches a selected Phase 6 recommendation
        val selectedMethods = intel.allCandidateMethodologies.filter { it.selected }
        if (statedMethod.isNotBlank() && selectedMethods.any { m ->
                m.methodId.equals(statedMethod, true) ||
                    statedMethod.contains(m.name.lowercase(Locale.ROOT).take(12)) ||
                    m.name.lowercase(Locale.ROOT).contains(statedMethod)
            }
        ) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_method_aligned",
                    layer = VerificationLayer.METHODOLOGY,
                    targetId = "methodology",
                    whatWasChecked = "Alignment with Phase 6 recommended methodology",
                    verificationMethod = "phase6_methodology_alignment",
                    expectedConditions = "Methodology matches selected domain recommendation.",
                    actualResult = sol.methodologyUsed,
                    supportingDetail = "Stated methodology aligns with domain intelligence guidance.",
                    provenance = "Phase 6 DomainIntelligenceCoordinator",
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.VERIFIED,
                )
            )
        } else if (evidence.isEmpty()) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_method_reviewed",
                    layer = VerificationLayer.METHODOLOGY,
                    targetId = "methodology",
                    whatWasChecked = "Phase 6 domain methodology & assumption review",
                    verificationMethod = "phase6_methodology_alignment",
                    expectedConditions = "No conflicting assumptions or invalid method flags.",
                    actualResult = "Reviewed (${selectedMethods.size} recommended methodologies; ${intel.dependencies.size} mixed-domain dependencies).",
                    supportingDetail = "Heuristic review found no obvious methodology conflicts.",
                    provenance = "Phase 6 DomainIntelligenceCoordinator",
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }

        // 5. Unsupported conditions
        intel.aggregatedUnsupportedConditions.forEachIndexed { idx, cond ->
            limitations.add(cond)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_method_unsupported_$idx",
                    layer = VerificationLayer.METHODOLOGY,
                    targetId = "capability_limit",
                    whatWasChecked = "Tool/method runtime availability",
                    verificationMethod = "phase6_availability_check",
                    expectedConditions = "Required backend tool/solver available.",
                    actualResult = cond,
                    supportingDetail = cond,
                    provenance = "Phase 6 DomainIntelligenceCoordinator",
                    reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                    severity = VerificationSeverity.WARNING,
                )
            )
        }

        val status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
        return LayerVerificationOutcome(
            layer = VerificationLayer.METHODOLOGY,
            status = status,
            summary = if (issues.isEmpty()) "Methodology and assumptions reviewed with no conflicts." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            limitations = limitations,
            independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.VERIFIED },
        )
    }
}

/**
 * Layer C — Numerical Verification: recomputes eligible arithmetic, matrix, linear-system,
 * and statistical claims via Phase 5 [ToolRegistry] and [ToolExecutionManager].
 * Never fabricates successful execution on unavailable/timed-out/invalid-output tools.
 */
object NumericalVerificationLayer {

    fun verify(
        context: VerificationContext,
        claims: List<SolutionClaim>,
    ): Pair<LayerVerificationOutcome, List<ClaimVerificationResult>> {
        val evidence = mutableListOf<VerificationEvidence>()
        val claimResults = mutableListOf<ClaimVerificationResult>()
        val issues = mutableListOf<String>()
        val limitations = mutableListOf<String>()
        val provenances = mutableListOf<ToolProvenance>()

        val ownsManager = context.toolExecutionManager == null
        val manager = context.toolExecutionManager ?: ToolExecutionManager(context.toolRegistry)

        try {
            val numericClaims = claims.filter { !it.leftExpression.isNullOrBlank() && it.claimedNumeric != null }
            val structuredPayloads = context.solution.structuredToolPayloads

            if (numericClaims.isEmpty() && structuredPayloads.isEmpty()) {
                return LayerVerificationOutcome(
                    layer = VerificationLayer.NUMERICAL,
                    status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                    summary = "No deterministic arithmetic or structured numerical payload found to recompute.",
                    executed = false,
                ) to emptyList()
            }

            // 1. Verify expression equality claims via ToolExecutionManager
            numericClaims.forEach { claim ->
                val expr = claim.leftExpression!!
                val claimed = claim.claimedNumeric!!
                val request = ToolInvocationRequest(
                    callId = "ver_num_${claim.claimId}",
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    inputs = mapOf(
                        "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_EVALUATE_EXPRESSION),
                        "expression" to ToolTypedValue.StringVal(expr),
                    ),
                    timeoutOverrideMs = context.policy.toolTimeoutOverrideMs,
                )
                val toolResult = manager.execute(request, context.toolExecutionContext)
                provenances.add(toolResult.provenance)

                when (toolResult.status) {
                    ToolExecutionStatus.SUCCESS -> {
                        val computed = (toolResult.outputs["numeric_result"] as? ToolTypedValue.NumberVal)?.value
                        val formatted = (toolResult.outputs["formatted_result"] as? ToolTypedValue.StringVal)?.value
                        if (computed == null || !computed.isFinite()) {
                            val evId = "ev_num_invalid_out_${claim.claimId}"
                            val msg = "Tool output validation anomaly: missing finite numeric_result for '$expr'."
                            issues.add(msg)
                            evidence.add(
                                VerificationEvidence(
                                    evidenceId = evId,
                                    layer = VerificationLayer.NUMERICAL,
                                    targetId = claim.claimId,
                                    whatWasChecked = "Recompute '$expr' vs claimed '$claimed'",
                                    verificationMethod = ToolIds.NUMERICAL_COMPUTATION,
                                    inputs = mapOf("expression" to expr, "claimed" to claimed.toString()),
                                    expectedConditions = "Finite numeric_result conforming to outputContract.",
                                    actualResult = "Missing or non-finite numeric_result",
                                    supportingDetail = msg,
                                    provenance = "${toolResult.toolId}@${toolResult.provenance.toolVersion}",
                                    reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                                    severity = VerificationSeverity.WARNING,
                                    toolProvenance = toolResult.provenance,
                                )
                            )
                            claimResults.add(
                                ClaimVerificationResult(
                                    claimId = claim.claimId,
                                    label = claim.label,
                                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                                    severity = VerificationSeverity.WARNING,
                                    evidenceIds = listOf(evId),
                                    summary = msg,
                                    actualValue = claimed.toString(),
                                    independentlyVerified = false,
                                    isCritical = claim.isCritical,
                                )
                            )
                        } else {
                            val matches = UnitConversionHelper.valuesMatchWithinTolerance(
                                expected = computed,
                                actual = claimed,
                                absTol = context.policy.numericTolerance,
                                relTol = context.policy.relativeTolerance,
                            )
                            val evId = "ev_num_${claim.claimId}"
                            val detail = if (matches) {
                                "Verified: $expr = ${formatted ?: computed} (matches claimed $claimed)."
                            } else {
                                "Arithmetic error: $expr evaluates to ${formatted ?: computed}, not claimed $claimed."
                            }
                            if (!matches) issues.add(detail)
                            evidence.add(
                                VerificationEvidence(
                                    evidenceId = evId,
                                    layer = VerificationLayer.NUMERICAL,
                                    targetId = claim.claimId,
                                    whatWasChecked = "Deterministic evaluation of '$expr'",
                                    verificationMethod = ToolIds.NUMERICAL_COMPUTATION,
                                    inputs = mapOf("expression" to expr, "claimed" to claimed.toString()),
                                    expectedConditions = "Computed result within tol (abs=${context.policy.numericTolerance}, rel=${context.policy.relativeTolerance}).",
                                    actualResult = formatted ?: computed.toString(),
                                    supportingDetail = detail,
                                    provenance = "${toolResult.toolId}@${toolResult.provenance.toolVersion}",
                                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                                    status = if (matches) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID,
                                    severity = if (matches) VerificationSeverity.INFO else VerificationSeverity.CRITICAL,
                                    toolProvenance = toolResult.provenance,
                                )
                            )
                            claimResults.add(
                                ClaimVerificationResult(
                                    claimId = claim.claimId,
                                    label = claim.label,
                                    status = if (matches) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID,
                                    severity = if (matches) VerificationSeverity.INFO else VerificationSeverity.CRITICAL,
                                    evidenceIds = listOf(evId),
                                    summary = detail,
                                    expectedValue = formatted ?: computed.toString(),
                                    actualValue = claimed.toString(),
                                    independentlyVerified = true,
                                    isCritical = claim.isCritical,
                                )
                            )
                        }
                    }
                    ToolExecutionStatus.TIMEOUT,
                    ToolExecutionStatus.TOOL_UNAVAILABLE,
                    ToolExecutionStatus.PERMISSION_DENIED,
                    ToolExecutionStatus.CANCELLED,
                    ToolExecutionStatus.EXECUTION_ERROR,
                    ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                    ToolExecutionStatus.INVALID_INPUT,
                    ToolExecutionStatus.PARTIAL_SUCCESS,
                    -> {
                        val evId = "ev_num_unavail_${claim.claimId}"
                        val msg = "Tool '${toolResult.toolId}' ended with ${toolResult.status.name}: ${toolResult.errorMessage ?: toolResult.summary}"
                        limitations.add(msg)
                        evidence.add(
                            VerificationEvidence(
                                evidenceId = evId,
                                layer = VerificationLayer.NUMERICAL,
                                targetId = claim.claimId,
                                whatWasChecked = "Deterministic evaluation of '$expr'",
                                verificationMethod = ToolIds.NUMERICAL_COMPUTATION,
                                inputs = mapOf("expression" to expr),
                                expectedConditions = "Tool completes successfully with validated output.",
                                actualResult = toolResult.status.name,
                                supportingDetail = msg,
                                provenance = "${toolResult.toolId}@${toolResult.provenance.toolVersion}",
                                limitations = listOf(msg),
                                reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                                status = ConsolidatedVerificationStatus.UNVERIFIED,
                                severity = VerificationSeverity.WARNING,
                                toolProvenance = toolResult.provenance,
                            )
                        )
                        claimResults.add(
                            ClaimVerificationResult(
                                claimId = claim.claimId,
                                label = claim.label,
                                status = ConsolidatedVerificationStatus.UNVERIFIED,
                                severity = VerificationSeverity.WARNING,
                                evidenceIds = listOf(evId),
                                summary = msg,
                                actualValue = claimed.toString(),
                                independentlyVerified = false,
                                isCritical = claim.isCritical,
                            )
                        )
                    }
                }
            }

            // 2. Verify optional structured statistical payload if supplied
            structuredPayloads["descriptive_stats"]?.let { jsonStr ->
                verifyDescriptiveStatsPayload(jsonStr, manager, context, evidence, claimResults, issues, limitations, provenances)
            }

            // 3. Verify optional structured linear system payload (Ax = b) if supplied
            structuredPayloads["linear_system"]?.let { jsonStr ->
                verifyLinearSystemPayload(jsonStr, manager, context, evidence, claimResults, issues, limitations, provenances)
            }

            val overall = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
            return LayerVerificationOutcome(
                layer = VerificationLayer.NUMERICAL,
                status = overall,
                summary = if (issues.isEmpty()) "Numerical checks completed ($overall)." else issues.joinToString(" "),
                evidence = evidence,
                issues = issues,
                limitations = limitations,
                independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.VERIFIED },
            ) to claimResults
        } finally {
            if (ownsManager) manager.shutdown()
        }
    }

    private fun verifyDescriptiveStatsPayload(
        jsonStr: String,
        manager: ToolExecutionManager,
        context: VerificationContext,
        evidence: MutableList<VerificationEvidence>,
        claimResults: MutableList<ClaimVerificationResult>,
        issues: MutableList<String>,
        limitations: MutableList<String>,
        provenances: MutableList<ToolProvenance>,
    ) {
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return
        val numsArr = obj.optJSONArray("numbers") ?: return
        val nums = List(numsArr.length()) { numsArr.optDouble(it) }.filter { it.isFinite() }
        if (nums.isEmpty()) return
        val claimedMean = if (obj.has("claimedMean")) obj.optDouble("claimedMean") else null

        val res = manager.execute(
            ToolInvocationRequest(
                callId = "ver_stats_payload",
                toolId = ToolIds.NUMERICAL_COMPUTATION,
                inputs = mapOf(
                    "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_DESCRIPTIVE_STATS),
                    "numbers" to ToolTypedValue.NumberListVal(nums),
                ),
                timeoutOverrideMs = context.policy.toolTimeoutOverrideMs,
            ),
            context.toolExecutionContext,
        )
        provenances.add(res.provenance)
        if (res.status == ToolExecutionStatus.SUCCESS && claimedMean != null && claimedMean.isFinite()) {
            val details = (res.outputs["details"] as? ToolTypedValue.ObjectVal)?.fields
            val actualMean = (details?.get("mean") as? ToolTypedValue.NumberVal)?.value
                ?: (res.outputs["numeric_result"] as? ToolTypedValue.NumberVal)?.value
            if (actualMean != null) {
                val ok = UnitConversionHelper.valuesMatchWithinTolerance(actualMean, claimedMean, context.policy.numericTolerance, context.policy.relativeTolerance)
                val evId = "ev_num_stats_mean"
                val msg = if (ok) "Verified sample mean = $actualMean." else "Mean mismatch: computed $actualMean vs claimed $claimedMean."
                if (!ok) issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = evId,
                        layer = VerificationLayer.NUMERICAL,
                        targetId = "stats_mean",
                        whatWasChecked = "Descriptive statistics mean check",
                        verificationMethod = "${ToolIds.NUMERICAL_COMPUTATION}:${NumericalComputationTool.OP_DESCRIPTIVE_STATS}",
                        inputs = mapOf("count" to nums.size.toString(), "claimedMean" to claimedMean.toString()),
                        expectedConditions = "Mean matches recomputed value.",
                        actualResult = actualMean.toString(),
                        supportingDetail = msg,
                        provenance = "${res.toolId}@${res.provenance.toolVersion}",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = if (ok) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID,
                        severity = if (ok) VerificationSeverity.INFO else VerificationSeverity.CRITICAL,
                        toolProvenance = res.provenance,
                    )
                )
                claimResults.add(
                    ClaimVerificationResult("stats_mean", "Sample Mean", if (ok) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID, if (ok) VerificationSeverity.INFO else VerificationSeverity.CRITICAL, listOf(evId), msg, actualMean.toString(), claimedMean.toString(), true, true)
                )
            }
        } else if (res.status != ToolExecutionStatus.SUCCESS) {
            val msg = "Descriptive stats tool unavailable/failed (${res.status.name})."
            limitations.add(msg)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_num_stats_unavail",
                    layer = VerificationLayer.NUMERICAL,
                    targetId = "stats_mean",
                    whatWasChecked = "Descriptive statistics mean check",
                    verificationMethod = ToolIds.NUMERICAL_COMPUTATION,
                    actualResult = res.status.name,
                    supportingDetail = msg,
                    provenance = res.toolId,
                    reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                    severity = VerificationSeverity.WARNING,
                    toolProvenance = res.provenance,
                )
            )
        }
    }

    private fun verifyLinearSystemPayload(
        jsonStr: String,
        manager: ToolExecutionManager,
        context: VerificationContext,
        evidence: MutableList<VerificationEvidence>,
        claimResults: MutableList<ClaimVerificationResult>,
        issues: MutableList<String>,
        limitations: MutableList<String>,
        provenances: MutableList<ToolProvenance>,
    ) {
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return
        val aArr = obj.optJSONArray("matrixA") ?: return
        val bArr = obj.optJSONArray("vectorB") ?: return
        val matrixA = List(aArr.length()) { r ->
            val row: JSONArray = aArr.getJSONArray(r)
            List(row.length()) { c -> row.optDouble(c) }
        }
        val vectorB = List(bArr.length()) { bArr.optDouble(it) }
        val claimedX = obj.optJSONArray("claimedX")?.let { arr -> List(arr.length()) { arr.optDouble(it) } } ?: return

        val res = manager.execute(
            ToolInvocationRequest(
                callId = "ver_linsys_payload",
                toolId = ToolIds.NUMERICAL_COMPUTATION,
                inputs = mapOf(
                    "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_SOLVE_LINEAR_SYSTEM),
                    "matrix_a" to ToolTypedValue.MatrixVal(matrixA),
                    "vector_b" to ToolTypedValue.NumberListVal(vectorB),
                ),
                timeoutOverrideMs = context.policy.toolTimeoutOverrideMs,
            ),
            context.toolExecutionContext,
        )
        provenances.add(res.provenance)
        if (res.status == ToolExecutionStatus.SUCCESS) {
            val solVec = (res.outputs["vector_result"] as? ToolTypedValue.NumberListVal)?.values
            if (solVec != null && solVec.size == claimedX.size) {
                val allMatch = solVec.indices.all { idx ->
                    UnitConversionHelper.valuesMatchWithinTolerance(solVec[idx], claimedX[idx], context.policy.numericTolerance, context.policy.relativeTolerance)
                }
                val evId = "ev_num_linsys"
                val msg = if (allMatch) "Verified linear system solution $solVec." else "Linear system mismatch: computed $solVec vs claimed $claimedX."
                if (!allMatch) issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = evId,
                        layer = VerificationLayer.NUMERICAL,
                        targetId = "linear_system_solution",
                        whatWasChecked = "Gaussian elimination Ax = b verification",
                        verificationMethod = "${ToolIds.NUMERICAL_COMPUTATION}:${NumericalComputationTool.OP_SOLVE_LINEAR_SYSTEM}",
                        inputs = mapOf("claimedX" to claimedX.toString()),
                        actualResult = solVec.toString(),
                        supportingDetail = msg,
                        provenance = "${res.toolId}@${res.provenance.toolVersion}",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = if (allMatch) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID,
                        severity = if (allMatch) VerificationSeverity.INFO else VerificationSeverity.CRITICAL,
                        toolProvenance = res.provenance,
                    )
                )
                claimResults.add(
                    ClaimVerificationResult("linear_system_solution", "Linear System Solution", if (allMatch) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID, if (allMatch) VerificationSeverity.INFO else VerificationSeverity.CRITICAL, listOf(evId), msg, solVec.toString(), claimedX.toString(), true, true)
                )
            }
        } else {
            val msg = "Linear system solver failed/unavailable (${res.status.name})."
            limitations.add(msg)
        }
    }
}

/**
 * Layer E — Cross-Step Consistency: tracks variable values, units, and assumptions across steps,
 * ensures final answer follows from intermediate steps, and catches contradictory claims
 * (including wrong intermediate steps paired with a right-looking final answer).
 */
object CrossStepConsistencyLayer {

    fun verify(
        context: VerificationContext,
        stepTargets: List<SolutionStepTarget>,
        claimResults: List<ClaimVerificationResult>,
    ): LayerVerificationOutcome {
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()

        // 1. Wrong intermediate calculation even if final answer looks correct
        val wrongIntermediateClaims = claimResults.filter {
            it.status == ConsolidatedVerificationStatus.INVALID && it.label.startsWith("Step ")
        }
        if (wrongIntermediateClaims.isNotEmpty()) {
            val detail = "Intermediate step error(s) detected: ${wrongIntermediateClaims.joinToString("; ") { it.label }}. Correct-looking final answer does not excuse an invalid step."
            issues.add(detail)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_xstep_invalid_intermediate",
                    layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                    targetId = "intermediate_steps",
                    whatWasChecked = "Validity of intermediate steps relative to final answer",
                    verificationMethod = "cross_step_claim_audit",
                    expectedConditions = "All intermediate calculation steps must be valid.",
                    actualResult = "${wrongIntermediateClaims.size} invalid intermediate step(s)",
                    supportingDetail = detail,
                    provenance = "CrossStepConsistencyLayer",
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        // 2. Variable reassignment contradiction across steps & final answer
        val seenAssignments = linkedMapOf<String, Triple<Double, String, Int>>() // var -> (val, unit, stepIdx)
        stepTargets.forEach { step ->
            step.variableAssignments.forEach { (varName, pair) ->
                val (newVal, newUnit) = pair
                val prev = seenAssignments[varName]
                if (prev != null) {
                    val (oldVal, oldUnit, oldStep) = prev
                    val sameUnitFamily = oldUnit.isBlank() || newUnit.isBlank() ||
                        UnitConversionHelper.lookup(oldUnit)?.family == UnitConversionHelper.lookup(newUnit)?.family
                    if (sameUnitFamily && oldUnit.equals(newUnit, ignoreCase = true)) {
                        if (!UnitConversionHelper.valuesMatchWithinTolerance(oldVal, newVal, context.policy.numericTolerance, context.policy.relativeTolerance)) {
                            val msg = "Cross-step contradiction: '$varName' is $oldVal$oldUnit in Step ${oldStep + 1} but $newVal$newUnit in Step ${step.stepIndex + 1}."
                            issues.add(msg)
                            evidence.add(
                                VerificationEvidence(
                                    evidenceId = "ev_xstep_var_conflict_${varName}_${step.stepIndex}",
                                    layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                                    targetId = varName,
                                    whatWasChecked = "Variable '$varName' consistency across steps",
                                    verificationMethod = "cross_step_variable_tracking",
                                    inputs = mapOf("step_${oldStep + 1}" to "$oldVal$oldUnit", "step_${step.stepIndex + 1}" to "$newVal$newUnit"),
                                    expectedConditions = "Consistent value unless explicitly redefined.",
                                    actualResult = "Conflict ($oldVal vs $newVal)",
                                    supportingDetail = msg,
                                    provenance = "CrossStepConsistencyLayer",
                                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                                    status = ConsolidatedVerificationStatus.INVALID,
                                    severity = VerificationSeverity.CRITICAL,
                                )
                            )
                        }
                    } else if (oldUnit.isNotBlank() && newUnit.isNotBlank() &&
                        UnitConversionHelper.lookup(oldUnit)?.family == UnitConversionHelper.lookup(newUnit)?.family
                    ) {
                        val convertedOld = UnitConversionHelper.convert(oldVal, oldUnit, newUnit)
                        if (convertedOld != null && !UnitConversionHelper.valuesMatchWithinTolerance(convertedOld, newVal, 1e-4, 1e-3)) {
                            val msg = "Unit conversion mismatch for '$varName': $oldVal $oldUnit equals $convertedOld $newUnit, not $newVal $newUnit."
                            issues.add(msg)
                            evidence.add(
                                VerificationEvidence(
                                    evidenceId = "ev_xstep_unit_conv_${varName}_${step.stepIndex}",
                                    layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                                    targetId = varName,
                                    whatWasChecked = "Unit conversion consistency for '$varName'",
                                    verificationMethod = "si_unit_conversion_check",
                                    inputs = mapOf("from" to "$oldVal $oldUnit", "to" to "$newVal $newUnit"),
                                    expectedConditions = "$oldVal $oldUnit = $convertedOld $newUnit",
                                    actualResult = "$newVal $newUnit",
                                    supportingDetail = msg,
                                    provenance = "UnitConversionHelper",
                                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                                    status = ConsolidatedVerificationStatus.INVALID,
                                    severity = VerificationSeverity.CRITICAL,
                                )
                            )
                        }
                    } else if (oldUnit.isNotBlank() && newUnit.isNotBlank()) {
                        val msg = "Dimensional mismatch for '$varName': unit '$oldUnit' vs '$newUnit' belong to different physical families."
                        issues.add(msg)
                        evidence.add(
                            VerificationEvidence(
                                evidenceId = "ev_xstep_dim_mismatch_${varName}_${step.stepIndex}",
                                layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                                targetId = varName,
                                whatWasChecked = "Dimensional family consistency for '$varName'",
                                verificationMethod = "dimensional_family_check",
                                actualResult = "$oldUnit vs $newUnit",
                                supportingDetail = msg,
                                provenance = "UnitConversionHelper",
                                reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                                status = ConsolidatedVerificationStatus.INVALID,
                                severity = VerificationSeverity.CRITICAL,
                            )
                        )
                    }
                }
                seenAssignments[varName] = Triple(newVal, newUnit, step.stepIndex)
            }
        }

        // 3. Final answer variable consistency against last step assignment
        val finalVars = Regex("\\b([a-zA-Z][a-zA-Z0-9_]{0,8})\\s*=\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)")
            .findAll(context.solution.finalAnswer)
        finalVars.forEach { m ->
            val v = m.groupValues[1].lowercase(Locale.ROOT)
            val fv = m.groupValues[2].toDoubleOrNull() ?: return@forEach
            val prev = seenAssignments[v]
            if (prev != null && !UnitConversionHelper.valuesMatchWithinTolerance(prev.first, fv, context.policy.numericTolerance, context.policy.relativeTolerance)) {
                val msg = "Final answer contradicts Step ${prev.third + 1}: '$v' = $fv in final answer vs ${prev.first} in Step ${prev.third + 1}."
                issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_xstep_final_contradiction_$v",
                        layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                        targetId = "final_answer:$v",
                        whatWasChecked = "Final answer consistency with preceding steps for '$v'",
                        verificationMethod = "cross_step_final_comparison",
                        inputs = mapOf("step_${prev.third + 1}" to prev.first.toString(), "final_answer" to fv.toString()),
                        actualResult = "Mismatch ($fv vs ${prev.first})",
                        supportingDetail = msg,
                        provenance = "CrossStepConsistencyLayer",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        // 4. Contradictory explicit assumption declarations inside solution text
        val assumptionText = context.solution.assumptions.joinToString(" | ").lowercase(Locale.ROOT)
        val contradictionPairs = listOf(
            ("assume sample" to "assume population") to "Both sample (n-1) and population (N) assumptions asserted simultaneously.",
            ("continuous" to "integer only") to "Both continuous and integer-only variable assumptions asserted simultaneously.",
            ("ideal diode" to "0.7") to "Ideal diode (0 V drop) conflicts with silicon diode drop (0.7 V) assumption.",
            ("lossless" to "friction") to "Lossless assumption conflicts with non-zero friction assumption.",
        )
        contradictionPairs.forEachIndexed { idx, (pair, message) ->
            if (pair.first in assumptionText && pair.second in assumptionText) {
                issues.add(message)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_xstep_assumption_conflict_$idx",
                        layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                        targetId = "assumptions",
                        whatWasChecked = "Internal assumption consistency",
                        verificationMethod = "assumption_contradiction_scan",
                        actualResult = message,
                        supportingDetail = message,
                        provenance = "CrossStepConsistencyLayer",
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        // 5. True/False list consistency between steps and final answer
        val tfAudit = detectTrueFalseDiscrepancies(context.solution.steps, context.solution.finalAnswer)
        if (tfAudit != null && !tfAudit.isConsistent) {
            issues.add(tfAudit.summaryMessage)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_xstep_tf_contradiction",
                    layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                    targetId = "final_answer:true_false",
                    whatWasChecked = "True/False verdict consistency between step-by-step items and final answer summary",
                    verificationMethod = "true_false_list_cross_check",
                    inputs = mapOf(
                        "contradicting_true_claimed_false" to tfAudit.contradictingTrueClaimedFalse.joinToString(", "),
                        "contradicting_false_claimed_true" to tfAudit.contradictingFalseClaimedTrue.joinToString(", "),
                        "missing_false_items" to tfAudit.missingFalseItems.joinToString(", "),
                    ),
                    expectedConditions = tfAudit.expectedFalseSummary,
                    actualResult = context.solution.finalAnswer,
                    supportingDetail = tfAudit.summaryMessage,
                    provenance = "CrossStepConsistencyLayer",
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        if (evidence.isEmpty()) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_xstep_ok",
                    layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                    targetId = "solution_flow",
                    whatWasChecked = "Cross-step variable, unit, assumption, and final-answer consistency",
                    verificationMethod = "cross_step_consistency_scan",
                    actualResult = "No internal contradictions detected",
                    supportingDetail = "No conflicting variable values, unit conversions, or contradictory assumptions found across ${stepTargets.size} step(s).",
                    provenance = "CrossStepConsistencyLayer",
                    limitations = listOf("Absence of detected contradictions does not independently prove semantic correctness."),
                    reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }

        val status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
        return LayerVerificationOutcome(
            layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
            status = status,
            summary = if (issues.isEmpty()) "No cross-step contradictions detected." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.VERIFIED },
        )
    }

    data class TrueFalseAudit(
        val isConsistent: Boolean,
        val contradictingTrueClaimedFalse: List<Int>,
        val contradictingFalseClaimedTrue: List<Int>,
        val missingFalseItems: List<Int>,
        val expectedFalseSummary: String,
        val summaryMessage: String,
    )

    private val LEADING_ITEM_NUMBER_REGEX = Regex("^\\s*(?:Q\\s*)?\\(?(\\d{1,3})\\)?[.):\\-\\s]")
    private val ARROW_VERDICT_REGEX = Regex(
        "(?:->|→|←)\\s*\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?=$|[\\s.,;()\\[\\]*—–:\\-])",
        RegexOption.IGNORE_CASE,
    )
    private val SEP_VERDICT_REGEX = Regex(
        "(?::|—|–)\\s*\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?=$|[\\s.,;()\\[\\]*—–:\\-])",
        RegexOption.IGNORE_CASE,
    )
    private val LEADING_VERDICT_REGEX = Regex(
        "^\\s*(?:(?:Q\\s*)?\\(?\\d{1,3}\\)?[.):\\-\\s]+)?\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?=$|[\\s.,;()\\[\\]*—–:\\-])",
        RegexOption.IGNORE_CASE,
    )
    private val FINAL_ANSWER_TF_CLAUSE_REGEX = Regex(
        "(?:^|[\\s,;|(\\[])(?:ال)?(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?:\\s*(?:for|في|لـ|items?|are|statements?)?\\s*[:\\-]\\s*|\\s+(?:for|في)\\s+)(\\d+(?:\\s*-\\s*\\d+)?(?:\\s*(?:,|and|و)\\s*\\d+(?:\\s*-\\s*\\d+)?)*)(?=\\s*(?:$|[.;|)\\]\\n]|(?:,|and|و)?\\s*(?:ال)?(?:true|false|صح|صحيح|صواب|خطأ|خاطئ)(?:\\s*[:\\-]|\\s+(?:for|في)\\b)))",
        RegexOption.IGNORE_CASE,
    )
    private val RANGE_OR_SINGLE_NUM_REGEX = Regex("(\\d+)(?:\\s*-\\s*(\\d+))?")

    private fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0' + (ch - '\u0660')))
                in '\u06F0'..'\u06F9' -> sb.append(('0' + (ch - '\u06F0')))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun parseVerdictToken(token: String): Boolean? = when (token.lowercase(Locale.ROOT)) {
        "true", "صح", "صحيح", "صواب" -> true
        "false", "خطأ", "خاطئ" -> false
        else -> null
    }

    private fun isArabicText(text: String): Boolean =
        text.any { it in '\u0600'..'\u06FF' }

    fun detectTrueFalseDiscrepancies(
        steps: List<String>,
        finalAnswer: String,
    ): TrueFalseAudit? {
        if (steps.size < 2 || finalAnswer.isBlank()) return null

        val stepVerdicts = linkedMapOf<Int, Boolean>()
        steps.forEachIndexed { idx, rawStep ->
            val step = normalizeDigits(rawStep.trim())
            val arrowMatch = ARROW_VERDICT_REGEX.find(step)
            val sepMatch = if (arrowMatch == null) SEP_VERDICT_REGEX.find(step) else null
            val leadMatch = if (arrowMatch == null && sepMatch == null) LEADING_VERDICT_REGEX.find(step) else null
            val verdictToken = (arrowMatch ?: sepMatch ?: leadMatch)?.groupValues?.getOrNull(1) ?: return@forEachIndexed
            val verdict = parseVerdictToken(verdictToken) ?: return@forEachIndexed

            val explicitNum = LEADING_ITEM_NUMBER_REGEX.find(step)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val itemNum = if (explicitNum != null && explicitNum in 1..200) explicitNum else idx + 1
            stepVerdicts[itemNum] = verdict
        }

        if (stepVerdicts.size < 2) return null

        val normalizedFinal = normalizeDigits(finalAnswer)
            .replace('،', ',')
            .replace('؛', ';')
            .replace('–', '-')
            .replace('—', '-')

        val claimedFalse = linkedSetOf<Int>()
        val claimedTrue = linkedSetOf<Int>()
        var hasFalseClaim = false
        var hasTrueClaim = false

        FINAL_ANSWER_TF_CLAUSE_REGEX.findAll(normalizedFinal).forEach { match ->
            val verdict = parseVerdictToken(match.groupValues[1]) ?: return@forEach
            val numsSegment = match.groupValues[2]
            val parsedNums = mutableListOf<Int>()
            RANGE_OR_SINGLE_NUM_REGEX.findAll(numsSegment).forEach { nm ->
                val start = nm.groupValues[1].toIntOrNull() ?: return@forEach
                val end = nm.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.toIntOrNull()
                if (end != null && end >= start && end - start <= 100) {
                    for (n in start..end) {
                        if (n > 0) parsedNums.add(n)
                    }
                } else if (start > 0) {
                    parsedNums.add(start)
                }
            }
            if (parsedNums.isNotEmpty()) {
                if (verdict) {
                    hasTrueClaim = true
                    claimedTrue.addAll(parsedNums)
                } else {
                    hasFalseClaim = true
                    claimedFalse.addAll(parsedNums)
                }
            }
        }

        if (!hasFalseClaim && !hasTrueClaim) return null

        val contradictingTrueClaimedFalse = claimedFalse.filter { stepVerdicts[it] == true }.sorted()
        val contradictingFalseClaimedTrue = claimedTrue.filter { stepVerdicts[it] == false }.sorted()
        val expectedFalse = stepVerdicts.filterValues { !it }.keys.sorted()
        val missingFalseItems = if (hasFalseClaim) expectedFalse.filter { it !in claimedFalse } else emptyList()

        val arabicMode = isArabicText(finalAnswer) || steps.any { isArabicText(it) }
        val expectedSummary = if (expectedFalse.isEmpty()) {
            if (arabicMode) "جميع العبارات صحيحة." else "All statements are True."
        } else {
            if (arabicMode) "خطأ: ${expectedFalse.joinToString("، ")}" else "False for ${expectedFalse.joinToString(", ")}."
        }

        val isConsistent = contradictingTrueClaimedFalse.isEmpty() &&
            contradictingFalseClaimedTrue.isEmpty() &&
            missingFalseItems.isEmpty()

        val details = mutableListOf<String>()
        if (contradictingTrueClaimedFalse.isNotEmpty()) {
            details.add("Step(s) ${contradictingTrueClaimedFalse.joinToString(", ")} marked True in derivation but listed as False in final answer.")
        }
        if (contradictingFalseClaimedTrue.isNotEmpty()) {
            details.add("Step(s) ${contradictingFalseClaimedTrue.joinToString(", ")} marked False in derivation but listed as True in final answer.")
        }
        if (missingFalseItems.isNotEmpty()) {
            details.add("False step(s) ${missingFalseItems.joinToString(", ")} omitted from final answer summary.")
        }
        val summaryMessage = if (isConsistent) {
            "True/False final answer matches step-by-step verdicts."
        } else {
            "True/False mismatch: ${details.joinToString(" ")} Expected: $expectedSummary"
        }

        return TrueFalseAudit(
            isConsistent = isConsistent,
            contradictingTrueClaimedFalse = contradictingTrueClaimedFalse,
            contradictingFalseClaimedTrue = contradictingFalseClaimedTrue,
            missingFalseItems = missingFalseItems,
            expectedFalseSummary = expectedSummary,
            summaryMessage = summaryMessage,
        )
    }
}

/**
 * Visual & Table Reliability Layer: integrates Phase 3 uncertainty without ever claiming
 * independent pixel-level image accuracy from internal consistency alone.
 */
object VisualReliabilityLayer {

    internal const val COMPACT_FALLBACK_LIMITATION =
        "Compact compatibility schema fallback was used; structured blocks, visual extraction, and domain verification payloads were omitted."

    fun verify(context: VerificationContext): Pair<LayerVerificationOutcome, Boolean> {
        val usedCompactFallback = context.metadata["compactSchemaFallback"] == "true" ||
            context.solution.metadata["compactSchemaFallback"] == "true"

        val visual = context.visualResult
            ?: if (context.visualExtractionJson != null || context.solution.tables.isNotEmpty() || context.imageQuality != null) {
                VisualUnderstandingValidator.validateQuestion(
                    question = context.solution.toSolvedQuestion(context.problemInput.questionNumber),
                    visualExtractionJson = context.visualExtractionJson,
                    imageQuality = context.imageQuality,
                )
            } else null

        if (visual == null && !usedCompactFallback) {
            return LayerVerificationOutcome(
                layer = VerificationLayer.VISUAL_RELIABILITY,
                status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                summary = "No visual or table extraction artifacts attached.",
                executed = false,
            ) to false
        }

        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()
        val limitations = mutableListOf(
            "Internal structural consistency between visual extraction and solution blocks does NOT prove pixel-level image accuracy."
        )

        if (usedCompactFallback) {
            issues.add(COMPACT_FALLBACK_LIMITATION)
            limitations.add(COMPACT_FALLBACK_LIMITATION)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_visual_compact_fallback",
                    layer = VerificationLayer.VISUAL_RELIABILITY,
                    targetId = "schema_provenance",
                    whatWasChecked = "Structured visual extraction provenance",
                    verificationMethod = "schema_fallback_provenance",
                    actualResult = "compact_schema_fallback",
                    supportingDetail = COMPACT_FALLBACK_LIMITATION,
                    provenance = "GeminiPaperSolver",
                    limitations = listOf(COMPACT_FALLBACK_LIMITATION),
                    reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                    severity = VerificationSeverity.WARNING,
                )
            )
        }

        if (visual != null) {
            val hasMissingCells = visual.tables.any { it.unreadableCellsPresent || it.unreadableCoordinates.isNotEmpty() || it.hasCroppedBorder || it.emptyCellCount > 0 }
            val isSevereUncertainty = visual.overallUncertainty.severity >= VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING.severity ||
                !visual.canProceedWithReliableData

            if (isSevereUncertainty) {
                val detail = "Visual extraction reliability compromised (${visual.overallUncertainty.key}): ${visual.uncertaintyWarnings.joinToString("; ").ifBlank { visual.summaryMessage }}"
                issues.add(detail)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_visual_unreliable",
                        layer = VerificationLayer.VISUAL_RELIABILITY,
                        targetId = "visual_extraction",
                        whatWasChecked = "Phase 3 visual certainty and readability",
                        verificationMethod = "VisualUnderstandingValidator",
                        actualResult = visual.overallUncertainty.key,
                        supportingDetail = detail,
                        provenance = "VisualUnderstandingValidator",
                        limitations = limitations.toList(),
                        reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                        status = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            } else if (hasMissingCells) {
                val detail = "Table contains missing, empty, cropped, or [UNREADABLE] cells; completeness cannot be verified."
                issues.add(detail)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_visual_table_incomplete",
                        layer = VerificationLayer.VISUAL_RELIABILITY,
                        targetId = "table_cells",
                        whatWasChecked = "Extracted table cell completeness",
                        verificationMethod = "VisualUnderstandingValidator",
                        actualResult = "Incomplete/uncertain cells detected",
                        supportingDetail = detail,
                        provenance = "VisualUnderstandingValidator",
                        limitations = limitations.toList(),
                        reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                        status = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            } else if (visual.status == VisualValidationStatus.REQUIRES_CORRECTION) {
                val detail = "Visual structural consistency check flagged issues: ${visual.structuralIssues.joinToString("; ")}"
                issues.add(detail)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_visual_structural_mismatch",
                        layer = VerificationLayer.VISUAL_RELIABILITY,
                        targetId = "visual_structure",
                        whatWasChecked = "Structural consistency between visual extraction and solution blocks",
                        verificationMethod = "VisualUnderstandingValidator",
                        actualResult = visual.status.name,
                        supportingDetail = detail,
                        provenance = "VisualUnderstandingValidator",
                        limitations = limitations.toList(),
                        reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.WARNING,
                    )
                )
            } else if (!usedCompactFallback) {
                val hasWarnings = visual.uncertaintyWarnings.isNotEmpty()
                val uncertain = visual.overallUncertainty.severity > 0 || hasWarnings || context.policy.blockVerificationOnVisualUncertainty
                val detail = if (hasWarnings) {
                    "Visual structure reviewed with warning(s): ${visual.uncertaintyWarnings.joinToString("; ")}"
                } else {
                    "Structural consistency passed, but original image accuracy is NOT independently verified."
                }
                if (hasWarnings) {
                    limitations.addAll(visual.uncertaintyWarnings)
                }
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_visual_structural_only",
                        layer = VerificationLayer.VISUAL_RELIABILITY,
                        targetId = "visual_structure",
                        whatWasChecked = "Visual/table/element structural consistency only",
                        verificationMethod = "VisualUnderstandingValidator",
                        actualResult = "${visual.status.name} (imageAccuracyIndependentlyVerified=false)",
                        supportingDetail = detail,
                        provenance = "VisualUnderstandingValidator",
                        limitations = limitations.toList(),
                        reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
                        status = if (uncertain && (visual.overallUncertainty.severity > 0 || hasWarnings)) {
                            ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
                        } else {
                            ConsolidatedVerificationStatus.UNVERIFIED
                        },
                    )
                )
            }
        }

        val status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
        // Explicitly never report imageAccuracyIndependentlyVerified as true
        return LayerVerificationOutcome(
            layer = VerificationLayer.VISUAL_RELIABILITY,
            status = status,
            summary = if (issues.isEmpty()) "Visual structure reviewed (not independently image-verified)." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            limitations = limitations.distinct(),
            independentlyVerified = false,
        ) to false
    }
}
