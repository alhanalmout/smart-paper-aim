package com.example.orchestrator

import com.example.domains.AggregatedDomainIntelligence
import com.example.tools.ToolIds

class VerificationPlanner {

    fun planVerification(
        understanding: ProblemUnderstanding,
        selectedCapabilities: List<CapabilityDecisionEntry>,
        domainIntelligence: AggregatedDomainIntelligence? = null,
    ): VerificationPlan {
        val checks = mutableListOf<VerificationCheckItem>()
        val selectedIds = selectedCapabilities
            .filter { it.necessity != CapabilityNecessity.UNNECESSARY }
            .map { it.descriptor.id }
            .toSet()

        if (!understanding.isInformationSufficient) {
            return VerificationPlan(
                level = VerificationLevel.BLOCKED_UNVERIFIABLE,
                checks = listOf(
                    VerificationCheckItem(
                        checkId = "chk_missing_data",
                        capabilityId = CapabilityIds.IMAGE_UNDERSTANDING,
                        title = "Missing Information Gate",
                        required = true,
                        reason = "Input contains missing critical parameters or unreadable content.",
                        avoidsFalseAccuracyClaim = "Blocks claiming a complete or verified solution when required inputs are absent.",
                    )
                ),
                maxCorrectionAttempts = 0,
                stopConditions = listOf("Stop immediately when required inputs are unreadable or missing."),
            )
        }

        // Strict relevance scoping: never plan LP validation for unrelated topics, and never
        // plan programming validation for pure non-programming theory questions.
        if (CapabilityIds.LP_VALIDATION in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_lp_validator",
                    capabilityId = CapabilityIds.LP_VALIDATION,
                    title = "Linear Programming Constraints & Optimality Check",
                    required = true,
                    reason = "LP problem requires independent checking of all constraints, non-negativity, Simplex steps, and objective optimality via LinearProgrammingValidator.",
                    avoidsFalseAccuracyClaim = "Rejects infeasible vertices or unverified optimal claims.",
                )
            )
        }

        if (CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_prog_validator",
                    capabilityId = CapabilityIds.PROGRAMMING_ANALYSIS,
                    title = "Programming Structural & Language Audit",
                    required = understanding.taskIntent != TaskIntent.CONCEPTUAL_EXPLANATION,
                    reason = "Programming task requires checking requested language, classes, methods, and completeness via ProgrammingSolutionValidator.",
                    avoidsFalseAccuracyClaim = "Distinguishes static structural check from compiled/runtime execution.",
                )
            )
        }

        if (CapabilityIds.CODE_EXECUTION in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_code_exec",
                    capabilityId = CapabilityIds.CODE_EXECUTION,
                    title = "Sandbox Execution Verification",
                    required = false,
                    reason = "Debugging fix benefits from real compiler/runtime verification when an isolated sandbox is available.",
                    avoidsFalseAccuracyClaim = "Never claims execution succeeded if sandbox capability returns NOT_AVAILABLE.",
                )
            )
        }

        if (CapabilityIds.NUMERICAL_COMPUTATION in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_numerical",
                    capabilityId = CapabilityIds.NUMERICAL_COMPUTATION,
                    title = "Arithmetic & Formula Numerical Verification",
                    required = understanding.taskIntent == TaskIntent.CALCULATION,
                    reason = "Cross-check arithmetic evaluation deterministically.",
                    avoidsFalseAccuracyClaim = "Prevents arithmetic mistakes in multi-step calculations.",
                )
            )
        }

        if (CapabilityIds.TABLE_ANALYSIS in selectedIds || CapabilityIds.IMAGE_UNDERSTANDING in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_visual_consistency",
                    capabilityId = CapabilityIds.TABLE_ANALYSIS,
                    title = "Visual & Table Structural Consistency Audit",
                    required = understanding.artifacts.hasTables || understanding.visualResult != null,
                    reason = "Validate table row/column alignment and preserve [UNREADABLE] or uncertainty flags via VisualUnderstandingValidator.",
                    avoidsFalseAccuracyClaim = "Explicitly preserves that structural consistency does NOT prove pixel-level image accuracy.",
                )
            )
        }

        if (CapabilityIds.EXTERNAL_RETRIEVAL in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_external_retrieval",
                    capabilityId = CapabilityIds.EXTERNAL_RETRIEVAL,
                    title = "External Live Information Verification",
                    required = true,
                    reason = "Prompt relies on external/current information that cannot be verified closed-book.",
                    avoidsFalseAccuracyClaim = "Blocks VERIFIED status when external retrieval capability is NOT_AVAILABLE.",
                )
            )
        }

        if (CapabilityIds.SYMBOLIC_MATHEMATICS in selectedIds) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_symbolic_math",
                    capabilityId = CapabilityIds.SYMBOLIC_MATHEMATICS,
                    title = "Symbolic CAS Verification",
                    required = false,
                    reason = "Symbolic computation benefit check.",
                    avoidsFalseAccuracyClaim = "Reports symbolic CAS as PLANNED rather than verified.",
                )
            )
        }

        domainIntelligence?.allVerificationRequirements?.forEach { req ->
            val mappedCapabilityId = mapValidatorOrToolToCapabilityId(req.requiredCapabilityOrValidator)
            val alreadyPresent = checks.any { it.checkId == req.checkId }
            if (!alreadyPresent) {
                checks.add(
                    VerificationCheckItem(
                        checkId = req.checkId,
                        capabilityId = mappedCapabilityId,
                        title = req.title,
                        required = req.mandatory,
                        reason = req.rationale,
                        avoidsFalseAccuracyClaim = req.avoidsFalseClaim,
                    )
                )
            }
        }

        if (checks.isEmpty()) {
            checks.add(
                VerificationCheckItem(
                    checkId = "chk_logical_coherence",
                    capabilityId = CapabilityIds.DIRECT_REASONING,
                    title = "Logical & Prompt Alignment Check",
                    required = true,
                    reason = "Direct reasoning output checked for conceptual coherence without invoking unnecessary validators.",
                    avoidsFalseAccuracyClaim = "Avoids invoking LP/Programming/Execution checks on simple theoretical prompts.",
                )
            )
        }

        val maxCorrections = when (understanding.requiredVerificationLevel) {
            VerificationLevel.BLOCKED_UNVERIFIABLE -> 0
            VerificationLevel.MATHEMATICAL_CONSTRAINT_CHECK,
            VerificationLevel.PROGRAMMING_STRUCTURAL_AND_TRACE_CHECK,
            VerificationLevel.MULTI_SUBPROBLEM_CONSISTENCY -> 2
            else -> 1
        }

        return VerificationPlan(
            level = understanding.requiredVerificationLevel,
            checks = checks,
            maxCorrectionAttempts = maxCorrections,
            stopConditions = listOf(
                "Stop immediately if required input data is insufficient or unreadable.",
                "Stop if self-correction attempts reach maxCorrectionAttempts ($maxCorrections).",
                "Stop and report INVALID if cross-subproblem contradictions cannot be resolved.",
            ),
        )
    }

    /**
     * Consolidates verification results into honest [ConsolidatedVerificationStatus] and computes
     * a bounded [CorrectionDirective] without weak/false verification claims.
     */
    fun evaluateOutcome(
        understanding: ProblemUnderstanding,
        plan: VerificationPlan,
        capabilityResults: Map<String, CapabilityExecutionResult>,
        contradictions: ContradictionReport,
        priorCorrectionAttempts: Int = 0,
    ): VerificationOutcome {
        if (!understanding.isInformationSufficient) {
            return VerificationOutcome(
                overallStatus = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                checkResults = capabilityResults,
                verifiedClaims = emptyList(),
                unverifiedClaims = understanding.missingOrAmbiguousInfo,
                invalidFindings = emptyList(),
                correctionDirective = CorrectionDirective(
                    shouldAttemptCorrection = false,
                    currentAttempt = priorCorrectionAttempts,
                    maxAttempts = plan.maxCorrectionAttempts,
                    reason = "Insufficient information cannot be corrected by retrying without user input.",
                ),
                summaryMessage = "Insufficient information: ${understanding.missingOrAmbiguousInfo.joinToString("; ")}",
            )
        }

        val verifiedClaims = mutableListOf<String>()
        val unverifiedClaims = mutableListOf<String>()
        val invalidFindings = mutableListOf<String>()

        if (contradictions.hasContradictions) {
            invalidFindings.addAll(contradictions.descriptions)
        }

        plan.checks.forEach { check ->
            val res = capabilityResults[check.capabilityId]
            if (res == null) {
                unverifiedClaims.add("${check.title}: check not executed.")
            } else {
                when (res.status) {
                    CapabilityStatus.SUCCEEDED -> {
                        val validationFlag = res.outputs["validationStatus"]
                        when (validationFlag) {
                            "INVALID" -> invalidFindings.add("${check.title}: ${res.summary}")
                            "UNVERIFIED", "UNVERIFIED_INSUFFICIENT_DATA", "NEEDS_REVIEW", "VERIFIED_WITH_UNCERTAINTY" ->
                                unverifiedClaims.add("${check.title}: ${res.summary}")
                            else -> {
                                // Enforce: structural consistency never proves independent visual accuracy
                                if (res.outputs["imageAccuracyIndependentlyVerified"] == "false") {
                                    verifiedClaims.add("${check.title} (structural consistency only): ${res.summary}")
                                    unverifiedClaims.add("Raw image visual accuracy is not independently verified.")
                                } else {
                                    verifiedClaims.add("${check.title}: ${res.summary}")
                                }
                            }
                        }
                    }
                    CapabilityStatus.NOT_AVAILABLE, CapabilityStatus.PLANNED -> {
                        unverifiedClaims.add("${check.title}: capability '${check.capabilityId}' is ${res.status.name} and did not run.")
                    }
                    CapabilityStatus.FAILED, CapabilityStatus.TIMEOUT, CapabilityStatus.BLOCKED_DEPENDENCY -> {
                        if (check.required) {
                            invalidFindings.add("${check.title} failed: ${res.errorReason ?: res.summary}")
                        } else {
                            unverifiedClaims.add("${check.title} did not complete: ${res.errorReason ?: res.summary}")
                        }
                    }
                    CapabilityStatus.SKIPPED -> {
                        if (check.required) {
                            unverifiedClaims.add("${check.title} was skipped.")
                        }
                    }
                }
            }
        }

        // Ensure any executed capability outside explicit plan checks that returned NOT_AVAILABLE/PLANNED/FAILED is also surfaced honestly.
        capabilityResults.forEach { (capId, res) ->
            val alreadyChecked = plan.checks.any { it.capabilityId == capId }
            if (!alreadyChecked && (res.status == CapabilityStatus.NOT_AVAILABLE || res.status == CapabilityStatus.PLANNED)) {
                unverifiedClaims.add("Capability '$capId' is ${res.status.name} and did not run.")
            } else if (!alreadyChecked && res.status == CapabilityStatus.FAILED) {
                invalidFindings.add("Capability '$capId' failed: ${res.errorReason ?: res.summary}")
            }
        }

        val status = when {
            invalidFindings.isNotEmpty() -> ConsolidatedVerificationStatus.INVALID
            verifiedClaims.isEmpty() -> ConsolidatedVerificationStatus.UNVERIFIED
            unverifiedClaims.isNotEmpty() || understanding.visualUncertainty.severity > 0 ->
                ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
            else -> ConsolidatedVerificationStatus.VERIFIED
        }

        val canRetry = (status == ConsolidatedVerificationStatus.INVALID) &&
            priorCorrectionAttempts < plan.maxCorrectionAttempts

        val directive = when {
            status != ConsolidatedVerificationStatus.INVALID -> CorrectionDirective(
                shouldAttemptCorrection = false,
                currentAttempt = priorCorrectionAttempts,
                maxAttempts = plan.maxCorrectionAttempts,
                reason = "No invalidation detected requiring correction.",
            )
            canRetry -> CorrectionDirective(
                shouldAttemptCorrection = true,
                currentAttempt = priorCorrectionAttempts + 1,
                maxAttempts = plan.maxCorrectionAttempts,
                reason = "Invalid finding detected within bounded correction budget.",
                correctiveFocus = invalidFindings,
            )
            else -> CorrectionDirective(
                shouldAttemptCorrection = false,
                currentAttempt = priorCorrectionAttempts,
                maxAttempts = plan.maxCorrectionAttempts,
                reason = "Bounded self-correction budget exhausted (${priorCorrectionAttempts}/${plan.maxCorrectionAttempts}); stopping with explicit failure.",
                correctiveFocus = invalidFindings,
            )
        }

        val summary = when (status) {
            ConsolidatedVerificationStatus.INVALID ->
                "Verification failed: ${invalidFindings.joinToString(" ")}"
            ConsolidatedVerificationStatus.UNVERIFIED ->
                "No required check could independently verify the output (${unverifiedClaims.joinToString(" ")})."
            ConsolidatedVerificationStatus.PARTIALLY_VERIFIED ->
                "Verified selected structural/computational checks, with unverified aspects: ${unverifiedClaims.joinToString(" ")}"
            ConsolidatedVerificationStatus.VERIFIED ->
                verifiedClaims.joinToString(" ")
            ConsolidatedVerificationStatus.INSUFFICIENT_DATA ->
                "Insufficient data to verify."
            ConsolidatedVerificationStatus.NOT_APPLICABLE ->
                "No verification check applied."
        }

        return VerificationOutcome(
            overallStatus = status,
            checkResults = capabilityResults,
            verifiedClaims = verifiedClaims,
            unverifiedClaims = unverifiedClaims,
            invalidFindings = invalidFindings,
            correctionDirective = directive,
            summaryMessage = summary,
        )
    }

    private fun mapValidatorOrToolToCapabilityId(id: String): String = when (id) {
        ToolIds.NUMERICAL_COMPUTATION -> CapabilityIds.NUMERICAL_COMPUTATION
        ToolIds.SYMBOLIC_MATHEMATICS -> CapabilityIds.SYMBOLIC_MATHEMATICS
        ToolIds.CODE_EXECUTION -> CapabilityIds.CODE_EXECUTION
        ToolIds.EXTERNAL_RETRIEVAL -> CapabilityIds.EXTERNAL_RETRIEVAL
        else -> id
    }
}
