package com.example.verification

import com.example.orchestrator.ConsolidatedVerificationStatus
import java.util.UUID

/**
 * Domain-agnostic Universal Verification Engine executing the full layered pipeline:
 * - Layer A: Structural completeness & question-intent alignment
 * - Layer B: Phase 6 Methodology suitability, prerequisites, and conflict detection
 * - Visual & Table Reliability: Phase 3 uncertainty integration (never claims pixel-level proof)
 * - Layer C: Numerical recomputation via Phase 5 ToolRegistry & ToolExecutionManager
 * - Layer D: Pluggable domain-specific verifier adapters via [DomainVerifierRegistry]
 * - Layer E: Cross-step consistency & contradiction checks
 * - Layer F: Evidence, provenance, reliability, and conservative status aggregation
 */
class UniversalVerificationEngine(
    private val verifierRegistry: DomainVerifierRegistry = DefaultDomainVerifierRegistryFactory.createDefault(),
) {

    fun verify(context: VerificationContext): VerificationReport {
        val originalSnapshot = context.solution
        val stepTargets = SolutionTargetExtractor.extractSteps(originalSnapshot)
        val claims = SolutionTargetExtractor.extractClaims(originalSnapshot, stepTargets)

        val layerOutcomes = mutableListOf<LayerVerificationOutcome>()
        val allEvidence = mutableListOf<VerificationEvidence>()
        val allClaimResults = mutableListOf<ClaimVerificationResult>()
        val allToolProvenance = mutableListOf<com.example.tools.ToolProvenance>()
        val allLimitations = mutableListOf<String>()

        // Layer A — Structural Verification
        val structuralOutcome = StructuralVerificationLayer.verify(context, stepTargets)
        layerOutcomes.add(structuralOutcome)
        allEvidence.addAll(structuralOutcome.evidence)
        allLimitations.addAll(structuralOutcome.limitations)

        // Visual & Table Reliability (Phase 3 uncertainty gate)
        val (visualOutcome, isImageIndependentlyVerified) = VisualReliabilityLayer.verify(context)
        layerOutcomes.add(visualOutcome)
        allEvidence.addAll(visualOutcome.evidence)
        allLimitations.addAll(visualOutcome.limitations)

        // Layer B — Methodology Verification (Phase 6)
        val methodologyOutcome = MethodologyVerificationLayer.verify(context)
        layerOutcomes.add(methodologyOutcome)
        allEvidence.addAll(methodologyOutcome.evidence)
        allLimitations.addAll(methodologyOutcome.limitations)

        // Layer C — Numerical Verification (Phase 5 ToolRegistry/ExecutionManager)
        val (numericalOutcome, numClaims) = NumericalVerificationLayer.verify(context, claims)
        layerOutcomes.add(numericalOutcome)
        allEvidence.addAll(numericalOutcome.evidence)
        allClaimResults.addAll(numClaims)
        allLimitations.addAll(numericalOutcome.limitations)
        numericalOutcome.evidence.mapNotNullTo(allToolProvenance) { it.toolProvenance }

        // Layer D — Pluggable Domain-Specific Verification
        val domainEvidence = mutableListOf<VerificationEvidence>()
        val domainIssues = mutableListOf<String>()
        val domainLimitations = mutableListOf<String>()
        var domainExecuted = false
        var domainAnyIndependent = false

        if (context.policy.enableDomainVerifiers) {
            verifierRegistry.all()
                .filter { it.isApplicable(context) }
                .forEach { verifier ->
                    domainExecuted = true
                    val res = verifier.verify(context)
                    domainEvidence.addAll(res.evidence)
                    domainIssues.addAll(res.issues)
                    domainLimitations.addAll(res.limitations)
                    allToolProvenance.addAll(res.toolProvenance)
                    if (res.independentlyVerified) domainAnyIndependent = true
                }
        }

        val domainOutcome = if (!domainExecuted) {
            LayerVerificationOutcome(
                layer = VerificationLayer.DOMAIN_SPECIFIC,
                status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                summary = "No pluggable domain verifier matched this problem.",
                executed = false,
            )
        } else {
            val domStatus = VerificationStatusAggregator.aggregateMinor(domainEvidence.map { it.status })
            LayerVerificationOutcome(
                layer = VerificationLayer.DOMAIN_SPECIFIC,
                status = domStatus,
                summary = if (domainIssues.isEmpty()) {
                    "Executed applicable domain verifier(s): $domStatus."
                } else {
                    domainIssues.joinToString(" ")
                },
                evidence = domainEvidence,
                issues = domainIssues,
                limitations = domainLimitations,
                executed = true,
                independentlyVerified = domainAnyIndependent,
            )
        }
        layerOutcomes.add(domainOutcome)
        allEvidence.addAll(domainEvidence)
        allLimitations.addAll(domainLimitations)

        // Layer E — Cross-Step Consistency
        val crossStepOutcome = if (context.policy.enableCrossStepCheck) {
            CrossStepConsistencyLayer.verify(context, stepTargets, allClaimResults)
        } else {
            LayerVerificationOutcome(
                layer = VerificationLayer.CROSS_STEP_CONSISTENCY,
                status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                summary = "Cross-step check disabled by policy.",
                executed = false,
            )
        }
        layerOutcomes.add(crossStepOutcome)
        allEvidence.addAll(crossStepOutcome.evidence)
        allLimitations.addAll(crossStepOutcome.limitations)

        // Build per-step verification results
        val stepResults = stepTargets.map { target ->
            val stepClaims = allClaimResults.filter { cr ->
                claims.firstOrNull { it.claimId == cr.claimId }?.stepIndex == target.stepIndex
            }
            val stepIssues = buildList {
                stepClaims.filter { it.status == ConsolidatedVerificationStatus.INVALID }.forEach { add(it.summary) }
                crossStepOutcome.evidence
                    .filter { it.status == ConsolidatedVerificationStatus.INVALID && it.supportingDetail.contains("Step ${target.stepIndex + 1}") }
                    .forEach { add(it.supportingDetail) }
            }.distinct()
            val stepStatuses = stepClaims.map { it.status } +
                if (stepIssues.isNotEmpty()) listOf(ConsolidatedVerificationStatus.INVALID) else emptyList()
            val stepStatus = if (stepStatuses.isEmpty()) {
                ConsolidatedVerificationStatus.UNVERIFIED
            } else {
                VerificationStatusAggregator.aggregateMinor(stepStatuses)
            }
            StepVerificationResult(
                stepIndex = target.stepIndex,
                stepText = target.rawText,
                status = stepStatus,
                completenessOk = target.rawText.isNotBlank(),
                issues = stepIssues,
                evidenceIds = stepClaims.flatMap { it.evidenceIds }.distinct(),
                claimResults = stepClaims,
                isCritical = true,
            )
        }

        // Layer F — Evidence & Reliability Summary + Conservative Aggregation
        val (overallStatus, statusReason) = VerificationStatusAggregator.aggregate(
            layerOutcomes = layerOutcomes,
            claimResults = allClaimResults,
            evidenceList = allEvidence,
            policy = context.policy,
        )

        val verifiedScope = allEvidence
            .filter { it.status == ConsolidatedVerificationStatus.VERIFIED && it.independentlyVerified }
            .map { "${it.whatWasChecked} (${it.verificationMethod})" }
            .distinct()
        val unverifiedScope = allEvidence
            .filter { it.status == ConsolidatedVerificationStatus.UNVERIFIED || it.status == ConsolidatedVerificationStatus.PARTIALLY_VERIFIED || !it.independentlyVerified && it.status == ConsolidatedVerificationStatus.VERIFIED }
            .map { "${it.whatWasChecked} [${it.reliability.key}]" }
            .distinct()
        val invalidFindings = allEvidence
            .filter { it.status == ConsolidatedVerificationStatus.INVALID }
            .map { it.supportingDetail.ifBlank { it.whatWasChecked } }
            .distinct()
        val missingDataFindings = allEvidence
            .filter { it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA }
            .map { it.supportingDetail.ifBlank { it.whatWasChecked } }
            .distinct()

        val hasIndependentInvalid = allEvidence.any {
            it.status == ConsolidatedVerificationStatus.INVALID && it.independentlyVerified
        }
        val severeVisual = visualOutcome.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA
        val recommendCorrection = overallStatus == ConsolidatedVerificationStatus.INVALID &&
            hasIndependentInvalid &&
            !severeVisual &&
            context.understanding.isInformationSufficient

        val summaryOutcome = LayerVerificationOutcome(
            layer = VerificationLayer.EVIDENCE_SUMMARY,
            status = overallStatus,
            summary = statusReason,
            issues = invalidFindings,
            limitations = allLimitations.distinct(),
            executed = true,
            independentlyVerified = verifiedScope.isNotEmpty() && overallStatus == ConsolidatedVerificationStatus.VERIFIED,
        )
        layerOutcomes.add(summaryOutcome)

        val isComplete = structuralOutcome.issues.none {
            it.contains("missing", ignoreCase = true) || it.contains("mismatch", ignoreCase = true)
        } && missingDataFindings.isEmpty()

        return VerificationReport(
            reportId = "vrep_${context.attemptNumber}_${UUID.randomUUID().toString().take(8)}",
            attemptNumber = context.attemptNumber,
            overallStatus = overallStatus,
            isComplete = isComplete,
            canClaimIndependentlyVerified = overallStatus == ConsolidatedVerificationStatus.VERIFIED &&
                verifiedScope.isNotEmpty() &&
                !isImageIndependentlyVerified.not().and(visualOutcome.executed),
            isVisualAccuracyIndependentlyVerified = isImageIndependentlyVerified,
            layerOutcomes = layerOutcomes,
            stepResults = stepResults,
            claimResults = allClaimResults,
            evidenceList = allEvidence,
            toolProvenance = allToolProvenance.distinctBy { it.callId },
            verifiedScope = verifiedScope,
            unverifiedScope = unverifiedScope,
            invalidFindings = invalidFindings,
            missingDataFindings = missingDataFindings,
            limitations = allLimitations.distinct(),
            recommendedCorrectionTrigger = recommendCorrection,
            originalSolutionSnapshot = originalSnapshot,
            statusReason = statusReason,
        )
    }
}
