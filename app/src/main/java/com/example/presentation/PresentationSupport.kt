package com.example.presentation

import com.example.ai.VisualUncertaintyLevel
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ReasoningArtifact
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.SolutionBlock
import com.example.verification.CorrectionHistory
import com.example.verification.EvidenceReliability
import com.example.verification.VerificationReport

/**
 * Stateless helper converting existing Phase 3/4/7 structures into traceable, immutable
 * presentation metadata without altering source solution data or exposing private chain-of-thought.
 */
object PresentationSupport {

    fun stableBlockId(questionIndex: Int, blockIndex: Int, block: SolutionBlock): String =
        "q${questionIndex}_blk_${blockIndex}_${block.typeKey}"

    fun exactBlockText(block: SolutionBlock): String = when (block) {
        is SolutionBlock.Heading -> block.text
        is SolutionBlock.Paragraph -> block.text
        is SolutionBlock.ListBlock -> block.items.joinToString("\n")
        is SolutionBlock.Formula -> block.latex
        is SolutionBlock.Substitution -> buildString {
            if (block.law.isNotBlank()) append(block.law)
            if (block.substitution.isNotBlank()) {
                if (isNotEmpty()) append("\n")
                append(block.substitution)
            }
            if (block.result.isNotBlank()) {
                if (isNotEmpty()) append("\n= ")
                append(block.result)
                if (block.unit.isNotBlank()) append(" ").append(block.unit)
            }
        }
        is SolutionBlock.Code -> block.code
        is SolutionBlock.Table -> buildString {
            append(block.headers.joinToString(" | "))
            block.rows.forEach { row ->
                append("\n")
                append(row.joinToString(" | "))
            }
        }
        is SolutionBlock.Gantt -> block.segments.joinToString("\n") { "${it.label}: ${it.start}-${it.end}" }
        is SolutionBlock.Mcq -> buildString {
            if (block.question.isNotBlank()) append(block.question).append("\n")
            append(block.options.joinToString("\n") { "${it.label}) ${it.text}" })
            if (block.explanation.isNotBlank()) append("\n").append(block.explanation)
        }
        is SolutionBlock.Chart -> block.points.joinToString("\n") { "${it.label}: ${it.value}" }
        is SolutionBlock.Callout -> block.text
        is SolutionBlock.FallbackText -> block.text
    }

    fun buildVerificationSummary(
        report: VerificationReport?,
        correctionHistory: CorrectionHistory?,
        visualResult: com.example.ai.VisualUnderstandingResult?,
    ): PresentationVerificationSummary? {
        if (report == null && correctionHistory == null && visualResult == null) return null

        val effectiveReport = report ?: correctionHistory?.finalReport
        val visualSevere = (visualResult != null && (
            visualResult.overallUncertainty.severity >= VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING.severity ||
                !visualResult.canProceedWithReliableData
            )) || (effectiveReport?.missingDataFindings?.any { it.contains("visual", ignoreCase = true) || it.contains("unreadable", ignoreCase = true) } == true)

        val visualWarnings = buildList {
            if (visualResult != null) {
                addAll(visualResult.uncertaintyWarnings)
                if (!visualResult.imageAccuracyIndependentlyVerified && visualResult.overallUncertainty.severity >= VisualUncertaintyLevel.LOW_CONFIDENCE.severity) {
                    add("Original image accuracy is NOT independently verified.")
                }
            }
        }.distinct()

        val status = effectiveReport?.overallStatus
            ?: if (visualSevere) ConsolidatedVerificationStatus.INSUFFICIENT_DATA else ConsolidatedVerificationStatus.UNVERIFIED

        val statusLabel = when (status) {
            ConsolidatedVerificationStatus.VERIFIED -> "Verified"
            ConsolidatedVerificationStatus.PARTIALLY_VERIFIED -> "Partially Verified"
            ConsolidatedVerificationStatus.UNVERIFIED -> "Unverified"
            ConsolidatedVerificationStatus.INVALID -> "Invalid — Requires Review"
            ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> "Insufficient Data"
            ConsolidatedVerificationStatus.NOT_APPLICABLE -> "Not Applicable"
        }

        val stepStatuses = effectiveReport?.stepResults
            ?.associate { it.stepIndex to it.status }
            .orEmpty()

        val reliabilities = effectiveReport?.evidenceList?.map { it.reliability }.orEmpty()
        val highestReliability = when {
            EvidenceReliability.INDEPENDENT_DETERMINISTIC in reliabilities -> EvidenceReliability.INDEPENDENT_DETERMINISTIC
            EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY in reliabilities -> EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY
            EvidenceReliability.HEURISTIC_ASSESSMENT in reliabilities -> EvidenceReliability.HEURISTIC_ASSESSMENT
            EvidenceReliability.LLM_SELF_CHECK_NON_INDEPENDENT in reliabilities -> EvidenceReliability.LLM_SELF_CHECK_NON_INDEPENDENT
            EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE in reliabilities -> EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE
            else -> null
        }

        val isHeuristicOnly = highestReliability != null && !highestReliability.isIndependent
        val usedCompactFallback = effectiveReport?.evidenceList?.any {
            it.evidenceId == "ev_visual_compact_fallback"
        } == true || effectiveReport?.limitations?.any {
            it.contains("compact", ignoreCase = true) && it.contains("schema", ignoreCase = true)
        } == true
        val compactFallbackLimitation =
            "Compact compatibility schema fallback was used; structured blocks, visual extraction, and domain verification payloads were omitted."

        return PresentationVerificationSummary(
            overallStatus = status,
            canClaimIndependentlyVerified = effectiveReport?.canClaimIndependentlyVerified == true &&
                !visualSevere &&
                !usedCompactFallback,
            isVisualAccuracyIndependentlyVerified = false,
            statusLabel = statusLabel,
            statusExplanation = effectiveReport?.statusReason
                ?: if (visualSevere) {
                    "Visual extraction contains severe uncertainty or unreadable regions."
                } else if (usedCompactFallback) {
                    compactFallbackLimitation
                } else {
                    "No automated verification report attached."
                },
            verifiedScope = effectiveReport?.verifiedScope.orEmpty(),
            unverifiedScope = effectiveReport?.unverifiedScope.orEmpty(),
            invalidFindings = effectiveReport?.invalidFindings.orEmpty(),
            missingDataFindings = effectiveReport?.missingDataFindings.orEmpty(),
            limitations = buildList {
                addAll(effectiveReport?.limitations.orEmpty())
                if (usedCompactFallback) {
                    add(compactFallbackLimitation)
                }
                if (isHeuristicOnly) {
                    add("Heuristic or structural checks alone do not prove independent correctness.")
                }
            }.distinct(),
            stepStatuses = stepStatuses,
            hasSevereVisualUncertainty = visualSevere,
            visualUncertaintyWarnings = visualWarnings,
            correctionWasApplied = correctionHistory?.wasCorrected == true,
            correctionAttemptCount = correctionHistory?.totalCorrectionsAttempted ?: 0,
            correctionBudgetExhausted = correctionHistory?.budgetExhausted == true,
            correctionStoppedReason = correctionHistory?.stoppedReason.orEmpty(),
            highestReliability = highestReliability,
            isHeuristicOnly = isHeuristicOnly,
            compactSchemaFallbackUsed = usedCompactFallback,
        )
    }

    fun buildVerificationElements(summary: PresentationVerificationSummary): List<PresentationElement> {
        val items = mutableListOf<PresentationElement>()
        items.add(
            PresentationElement(
                elementId = "meta_ver_badge",
                kind = PresentationElementKind.VERIFICATION_BADGE,
                label = summary.statusLabel,
                exactText = summary.statusExplanation,
                verificationStatus = summary.overallStatus,
                isVerified = summary.overallStatus == ConsolidatedVerificationStatus.VERIFIED && summary.canClaimIndependentlyVerified,
                warnings = if (summary.isHeuristicOnly) listOf("Heuristic/structural check only — not independent proof.") else emptyList(),
            )
        )
        if (summary.hasSevereVisualUncertainty || summary.visualUncertaintyWarnings.isNotEmpty()) {
            summary.visualUncertaintyWarnings.forEachIndexed { idx, warn ->
                items.add(
                    PresentationElement(
                        elementId = "meta_visual_warn_$idx",
                        kind = PresentationElementKind.VISUAL_UNCERTAINTY_WARNING,
                        label = "Visual Uncertainty",
                        exactText = warn,
                        verificationStatus = if (summary.hasSevereVisualUncertainty) ConsolidatedVerificationStatus.INSUFFICIENT_DATA else null,
                        warnings = listOf(warn),
                    )
                )
            }
        }
        summary.invalidFindings.forEachIndexed { idx, msg ->
            items.add(
                PresentationElement(
                    elementId = "meta_ver_invalid_$idx",
                    kind = PresentationElementKind.VERIFICATION_FINDING,
                    label = "Invalid Finding",
                    exactText = msg,
                    verificationStatus = ConsolidatedVerificationStatus.INVALID,
                    isVerified = false,
                )
            )
        }
        summary.missingDataFindings.forEachIndexed { idx, msg ->
            items.add(
                PresentationElement(
                    elementId = "meta_ver_missing_$idx",
                    kind = PresentationElementKind.VERIFICATION_FINDING,
                    label = "Missing / Unreadable Data",
                    exactText = msg,
                    verificationStatus = ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                    isVerified = false,
                )
            )
        }
        summary.verifiedScope.forEachIndexed { idx, scope ->
            items.add(
                PresentationElement(
                    elementId = "meta_ver_ok_$idx",
                    kind = PresentationElementKind.VERIFICATION_FINDING,
                    label = "Verified Scope",
                    exactText = scope,
                    verificationStatus = ConsolidatedVerificationStatus.VERIFIED,
                    isVerified = true,
                )
            )
        }
        summary.unverifiedScope.forEachIndexed { idx, scope ->
            items.add(
                PresentationElement(
                    elementId = "meta_ver_unv_$idx",
                    kind = PresentationElementKind.VERIFICATION_FINDING,
                    label = "Unverified Scope",
                    exactText = scope,
                    verificationStatus = ConsolidatedVerificationStatus.UNVERIFIED,
                    isVerified = false,
                )
            )
        }
        summary.limitations.forEachIndexed { idx, limit ->
            items.add(
                PresentationElement(
                    elementId = "meta_ver_limit_$idx",
                    kind = PresentationElementKind.VERIFICATION_FINDING,
                    label = "Limitation",
                    exactText = limit,
                    verificationStatus = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }
        return items
    }

    fun buildCorrectionHistoryElements(history: CorrectionHistory): List<PresentationElement> = buildList {
        add(
            PresentationElement(
                elementId = "meta_corr_summary",
                kind = PresentationElementKind.CORRECTION_RECORD,
                label = "Correction Summary",
                exactText = "Original status: ${history.originalReport.overallStatus.key} -> Final status: ${history.finalReport.overallStatus.key} " +
                    "(${history.totalCorrectionsApplied} applied / ${history.totalCorrectionsAttempted} attempted). ${history.stoppedReason}",
                verificationStatus = history.finalReport.overallStatus,
                metadata = mapOf(
                    "originalStatus" to history.originalReport.overallStatus.key,
                    "finalStatus" to history.finalReport.overallStatus.key,
                    "originalFinalAnswer" to history.originalSolution.finalAnswer,
                    "finalSolutionAnswer" to history.finalSolution.finalAnswer,
                    "budgetExhausted" to history.budgetExhausted.toString(),
                ),
            )
        )
        history.attempts.forEach { attempt ->
            val changesText = attempt.proposal.changes.joinToString("\n") { ch ->
                "${ch.component}: '${ch.beforeValue}' -> '${ch.afterValue}' (${ch.reason})"
            }
            add(
                PresentationElement(
                    elementId = "meta_corr_attempt_${attempt.attemptNumber}",
                    kind = PresentationElementKind.CORRECTION_RECORD,
                    label = "Attempt #${attempt.attemptNumber}",
                    exactText = "${attempt.outcomeSummary}\n$changesText",
                    verificationStatus = attempt.afterReport.overallStatus,
                    metadata = mapOf(
                        "applied" to attempt.applied.toString(),
                        "triggerEvidenceIds" to attempt.proposal.triggerEvidenceIds.joinToString(","),
                    ),
                )
            )
        }
    }

    /**
     * Converts approved user-facing Phase 4 [ReasoningArtifact] entries only.
     * Deliberately excludes any internal scratchpad or private chain-of-thought.
     */
    fun buildReasoningElements(artifact: ReasoningArtifact): List<PresentationElement> = buildList {
        if (artifact.selectedMethod.isNotBlank()) {
            add(
                PresentationElement(
                    elementId = "meta_reason_method",
                    kind = PresentationElementKind.REASONING_NOTE,
                    label = "Selected Method",
                    exactText = artifact.selectedMethod,
                    direction = BlockDirection.LTR,
                )
            )
        }
        artifact.givenInformation.forEachIndexed { idx, info ->
            if (info.isNotBlank()) {
                add(
                    PresentationElement(
                        elementId = "meta_reason_given_$idx",
                        kind = PresentationElementKind.REASONING_NOTE,
                        label = "Given",
                        exactText = info,
                    )
                )
            }
        }
        artifact.intermediateResults.forEachIndexed { idx, note ->
            if (note.isNotBlank()) {
                add(
                    PresentationElement(
                        elementId = "meta_reason_inter_$idx",
                        kind = PresentationElementKind.REASONING_NOTE,
                        label = "Intermediate Finding",
                        exactText = note,
                    )
                )
            }
        }
        artifact.limitations.forEachIndexed { idx, limit ->
            if (limit.isNotBlank()) {
                add(
                    PresentationElement(
                        elementId = "meta_reason_limit_$idx",
                        kind = PresentationElementKind.ASSUMPTION_NOTE,
                        label = "Reasoning Limitation",
                        exactText = limit,
                    )
                )
            }
        }
    }

    /**
     * Deterministic topological ordering for sections with upstream [PresentationSection.dependsOnSectionIds].
     * Falls back cleanly to declared [PresentationSection.order] if any cycle is encountered.
     */
    fun orderSectionsWithDependencies(sections: List<PresentationSection>): List<PresentationSection> {
        if (sections.size <= 1) return sections
        val byId = sections.associateBy { it.sectionId }
        val sortedBase = sections.sortedWith(compareBy<PresentationSection> { it.order }.thenBy { it.sectionId })
        val visited = linkedSetOf<String>()
        val visiting = mutableSetOf<String>()
        val result = mutableListOf<PresentationSection>()

        fun visit(section: PresentationSection) {
            if (section.sectionId in visited) return
            if (section.sectionId in visiting) return // Cycle guard
            visiting.add(section.sectionId)
            section.dependsOnSectionIds
                .mapNotNull { byId[it] }
                .sortedBy { it.order }
                .forEach(::visit)
            visiting.remove(section.sectionId)
            if (visited.add(section.sectionId)) {
                result.add(section)
            }
        }

        sortedBase.forEach(::visit)
        return result
    }

    fun domainLabel(domain: AcademicDomain): String = domain.displayName
}
