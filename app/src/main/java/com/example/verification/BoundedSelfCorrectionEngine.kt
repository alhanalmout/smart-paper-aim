package com.example.verification

import com.example.orchestrator.ConsolidatedVerificationStatus
import java.util.UUID

/**
 * Deterministic, evidence-triggered correction strategy that repairs verified arithmetic errors
 * ONLY when Layer C's Phase 5 NumericalComputationTool returned an exact independent value.
 * Never mutates the problem statement, given values, constraints, or stated units.
 */
class ArithmeticClaimCorrectionStrategy : CorrectionStrategy {

    override val strategyId = "strategy_arithmetic_tool_sync"

    override fun propose(
        context: VerificationContext,
        report: VerificationReport,
        attemptNumber: Int,
    ): CorrectionProposal? {
        // Never attempt speculative fixes if inputs are missing or visually unreliable
        if (!context.understanding.isInformationSufficient) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.INSUFFICIENT_DATA) return null

        val invalidNumericClaims = report.claimResults.filter { claimRes ->
            claimRes.status == ConsolidatedVerificationStatus.INVALID &&
                claimRes.independentlyVerified &&
                !claimRes.expectedValue.isNullOrBlank() &&
                !claimRes.actualValue.isNullOrBlank()
        }
        if (invalidNumericClaims.isEmpty()) return null

        val claimEvidenceById = report.evidenceList.associateBy { it.evidenceId }
        val stepTargets = SolutionTargetExtractor.extractSteps(context.solution)
        val extractedClaims = SolutionTargetExtractor.extractClaims(context.solution, stepTargets)
            .associateBy { it.claimId }

        val updatedSteps = context.solution.steps.toMutableList()
        var updatedFinalAnswer = context.solution.finalAnswer
        val changes = mutableListOf<CorrectionChange>()
        val triggerIds = mutableListOf<String>()

        invalidNumericClaims.forEach { invalid ->
            val evList = invalid.evidenceIds.mapNotNull { claimEvidenceById[it] }
                .filter { it.layer == VerificationLayer.NUMERICAL && it.independentlyVerified }
            if (evList.isEmpty()) return@forEach

            val expected = invalid.expectedValue!!
            val actual = invalid.actualValue!!
            val claim = extractedClaims[invalid.claimId]

            if (claim?.stepIndex != null && claim.stepIndex in updatedSteps.indices) {
                val before = updatedSteps[claim.stepIndex]
                val expr = claim.leftExpression
                val replaced = replaceClaimRhs(before, expr, actual, expected)
                if (replaced != before) {
                    updatedSteps[claim.stepIndex] = replaced
                    triggerIds.addAll(evList.map { it.evidenceId })
                    changes.add(
                        CorrectionChange(
                            component = "step_${claim.stepIndex}",
                            targetId = claim.claimId,
                            beforeValue = before,
                            afterValue = replaced,
                            reason = "Recomputed '${expr ?: claim.label}' via Phase 5 NumericalComputationTool: $expected (was $actual).",
                        )
                    )
                }
            } else if (claim?.isFinalAnswer == true) {
                val before = updatedFinalAnswer
                val replaced = replaceClaimRhs(before, claim.leftExpression, actual, expected)
                if (replaced != before) {
                    updatedFinalAnswer = replaced
                    triggerIds.addAll(evList.map { it.evidenceId })
                    changes.add(
                        CorrectionChange(
                            component = "final_answer",
                            targetId = claim.claimId,
                            beforeValue = before,
                            afterValue = replaced,
                            reason = "Recomputed final expression '${claim.leftExpression ?: claim.label}' via Phase 5 NumericalComputationTool: $expected (was $actual).",
                        )
                    )
                }
            }
        }

        if (changes.isEmpty()) return null

        val corrected = context.solution.copy(
            steps = updatedSteps,
            finalAnswer = updatedFinalAnswer,
        )
        return CorrectionProposal(
            proposalId = "prop_${attemptNumber}_${UUID.randomUUID().toString().take(8)}",
            attemptNumber = attemptNumber,
            triggerEvidenceIds = triggerIds.distinct(),
            reason = "Correcting ${changes.size} arithmetic discrepancy(ies) using independent deterministic tool evidence.",
            changes = changes,
            correctedSolution = corrected,
            requiresExternalInput = false,
            isSpeculative = false,
        )
    }

    private fun replaceClaimRhs(
        text: String,
        leftExpression: String?,
        oldRhs: String,
        newRhs: String,
    ): String {
        val trimmedOld = oldRhs.trim()
        val oldNum = trimmedOld.toDoubleOrNull()
        val oldPattern = if (oldNum != null && oldNum.isFinite() && oldNum % 1.0 == 0.0) {
            "(?:${Regex.escape(oldNum.toLong().toString())}(?:\\.0+)?|${Regex.escape(trimmedOld)})"
        } else {
            Regex.escape(trimmedOld)
        }
        if (!leftExpression.isNullOrBlank()) {
            val escapedExpr = Regex.escape(leftExpression.trim())
            val exprEqRegex = Regex("($escapedExpr\\s*=\\s*)$oldPattern(?![0-9.])")
            val match = exprEqRegex.find(text)
            if (match != null) {
                return text.replaceRange(match.range, "${match.groupValues[1]}$newRhs")
            }
        }
        val fallbackEqRegex = Regex("(=\\s*)$oldPattern(?![0-9.])")
        val fallbackMatch = fallbackEqRegex.find(text)
        return if (fallbackMatch != null) {
            text.replaceRange(fallbackMatch.range, "${fallbackMatch.groupValues[1]}$newRhs")
        } else {
            text
        }
    }
}

/**
 * Deterministic unit-conversion sync strategy triggered only when CrossStepConsistencyLayer
 * identifies an exact SI/data-rate unit-prefix conversion mismatch between two stated values.
 */
class UnitConversionSyncCorrectionStrategy : CorrectionStrategy {

    override val strategyId = "strategy_unit_conversion_sync"

    override fun propose(
        context: VerificationContext,
        report: VerificationReport,
        attemptNumber: Int,
    ): CorrectionProposal? {
        if (!context.understanding.isInformationSufficient) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.INSUFFICIENT_DATA) return null

        val unitEvs = report.evidenceList.filter {
            it.evidenceId.startsWith("ev_xstep_unit_conv_") &&
                it.status == ConsolidatedVerificationStatus.INVALID &&
                it.independentlyVerified
        }
        if (unitEvs.isEmpty()) return null

        val updatedSteps = context.solution.steps.toMutableList()
        val changes = mutableListOf<CorrectionChange>()
        val triggerIds = mutableListOf<String>()

        unitEvs.forEach { ev ->
            val fromSpec = ev.inputs["from"]?.trim() ?: return@forEach
            val toActual = ev.inputs["to"]?.trim() ?: return@forEach
            val fromParts = fromSpec.split(Regex("\\s+"))
            val toParts = toActual.split(Regex("\\s+"))
            if (fromParts.size < 2 || toParts.size < 2) return@forEach

            val fromVal = fromParts[0].toDoubleOrNull() ?: return@forEach
            val fromUnit = fromParts[1]
            val toValStr = toParts[0]
            val toUnit = toParts[1]
            val converted = UnitConversionHelper.convert(fromVal, fromUnit, toUnit) ?: return@forEach
            val formatted = if (converted % 1.0 == 0.0) converted.toLong().toString() else converted.toString()

            val varName = ev.targetId
            val toValNum = toValStr.toDoubleOrNull()
            val toValPattern = if (toValNum != null && toValNum.isFinite() && toValNum % 1.0 == 0.0) {
                "(?:${Regex.escape(toValNum.toLong().toString())}(?:\\.0+)?|${Regex.escape(toValStr)})"
            } else {
                Regex.escape(toValStr)
            }
            val targetRegex = Regex("\\b${Regex.escape(varName)}\\s*=\\s*$toValPattern\\s*${Regex.escape(toUnit)}\\b", RegexOption.IGNORE_CASE)
            val stepIdx = updatedSteps.indexOfFirst { targetRegex.containsMatchIn(it) }
            if (stepIdx >= 0) {
                val before = updatedSteps[stepIdx]
                val after = targetRegex.replaceFirst(before, "$varName = $formatted $toUnit")
                if (after != before) {
                    updatedSteps[stepIdx] = after
                    triggerIds.add(ev.evidenceId)
                    changes.add(
                        CorrectionChange(
                            component = "step_$stepIdx",
                            targetId = varName,
                            beforeValue = before,
                            afterValue = after,
                            reason = "Normalized unit conversion for '$varName': $fromVal $fromUnit = $formatted $toUnit (was $toValStr $toUnit).",
                        )
                    )
                }
            }
        }

        if (changes.isEmpty()) return null
        return CorrectionProposal(
            proposalId = "prop_unit_${attemptNumber}_${UUID.randomUUID().toString().take(8)}",
            attemptNumber = attemptNumber,
            triggerEvidenceIds = triggerIds.distinct(),
            reason = "Normalized ${changes.size} unit conversion mismatch(es) using exact SI/data-rate factors.",
            changes = changes,
            correctedSolution = context.solution.copy(steps = updatedSteps),
            requiresExternalInput = false,
            isSpeculative = false,
        )
    }
}

/**
 * Evaluates registered [CorrectionStrategy] instances under strict non-speculative policy.
 */
class BoundedSelfCorrectionEngine(
    private val strategies: List<CorrectionStrategy> = listOf(
        ArithmeticClaimCorrectionStrategy(),
        UnitConversionSyncCorrectionStrategy(),
    ),
) {
    fun proposeCorrection(
        context: VerificationContext,
        report: VerificationReport,
        attemptNumber: Int,
    ): CorrectionProposal? {
        // Hard safety gates: never speculate on insufficient, ambiguous, or purely unverified solutions
        if (attemptNumber > context.policy.maxCorrectionAttempts) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.VERIFIED) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.INSUFFICIENT_DATA) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.UNVERIFIED) return null
        if (report.overallStatus == ConsolidatedVerificationStatus.NOT_APPLICABLE) return null
        if (!context.understanding.isInformationSufficient) return null
        if (report.evidenceList.none { it.status == ConsolidatedVerificationStatus.INVALID && it.independentlyVerified }) {
            return null
        }

        // Visual unreliability blocks speculative modification
        val severeVisual = report.layerOutcomes.any {
            it.layer == VerificationLayer.VISUAL_RELIABILITY &&
                it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA
        }
        if (severeVisual) return null

        strategies.forEach { strategy ->
            val proposal = strategy.propose(context, report, attemptNumber)
            if (proposal != null && proposal.changes.isNotEmpty()) {
                if (proposal.isSpeculative && !context.policy.allowSpeculativeCorrection) {
                    return@forEach
                }
                return proposal
            }
        }
        return null
    }
}
