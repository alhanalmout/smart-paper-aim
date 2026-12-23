package com.example.pipeline

import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.TaskIntent
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationVerificationSummary
import com.example.ui.solution.ParsedSolution
import com.example.verification.CorrectionHistory
import com.example.verification.VerificationReport
import org.json.JSONObject

/**
 * Compact, backward-compatible serializer for optional Phase 4/7/8 metadata stored inside
 * [SolvedQuestion] under strict [com.example.data.FirestoreDocumentBudget] limits.
 * Never persists raw images, API keys, auth tokens, or private chain-of-thought.
 */
object PipelineMetadataSerializer {

    private const val MAX_SUMMARY_JSON_BYTES = 700

    fun encodeVerificationSummary(report: VerificationReport): String {
        val obj = JSONObject().apply {
            put("status", report.overallStatus.key)
            put("independent", report.canClaimIndependentlyVerified)
            put("visualVerified", report.isVisualAccuracyIndependentlyVerified)
            put("invalidCount", report.invalidFindings.size)
            put("missingCount", report.missingDataFindings.size)
            put("unverifiedCount", report.unverifiedScope.size)
            put("reason", report.statusReason.take(180))
            if (report.invalidFindings.isNotEmpty()) {
                put("firstInvalid", report.invalidFindings.first().take(140))
            }
            if (report.missingDataFindings.isNotEmpty()) {
                put("firstMissing", report.missingDataFindings.first().take(140))
            }
        }
        val raw = obj.toString()
        if (raw.toByteArray(Charsets.UTF_8).size <= MAX_SUMMARY_JSON_BYTES) return raw
        return JSONObject().apply {
            put("status", report.overallStatus.key)
            put("independent", report.canClaimIndependentlyVerified)
            put("visualVerified", report.isVisualAccuracyIndependentlyVerified)
            put("invalidCount", report.invalidFindings.size)
            put("missingCount", report.missingDataFindings.size)
        }.toString()
    }

    fun encodeCorrectionSummary(history: CorrectionHistory): String {
        val obj = JSONObject().apply {
            put("wasCorrected", history.wasCorrected)
            put("attempted", history.totalCorrectionsAttempted)
            put("applied", history.totalCorrectionsApplied)
            put("budgetExhausted", history.budgetExhausted)
            put("stoppedReason", history.stoppedReason.take(160))
        }
        val raw = obj.toString()
        if (raw.toByteArray(Charsets.UTF_8).size <= MAX_SUMMARY_JSON_BYTES) return raw
        return JSONObject().apply {
            put("wasCorrected", history.wasCorrected)
            put("attempted", history.totalCorrectionsAttempted)
            put("applied", history.totalCorrectionsApplied)
            put("budgetExhausted", history.budgetExhausted)
        }.toString()
    }

    /**
     * Reconstructs an honest read-only [PresentationVerificationSummary] from persisted optional
     * metadata when the in-memory [VerificationReport] is unavailable (e.g., after app restart).
     * Never promotes an unverified or legacy record to VERIFIED.
     */
    fun decodePersistedVerificationSummary(question: SolvedQuestion): PresentationVerificationSummary? {
        val rawStatus = question.verificationStatus.trim()
        val jsonObj = question.verificationSummaryJson
            .takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }

        val statusKey = jsonObj?.optString("status").orEmpty().ifBlank { rawStatus }
        if (statusKey.isBlank()) return null

        val status = ConsolidatedVerificationStatus.entries.firstOrNull { it.key == statusKey }
            ?: ConsolidatedVerificationStatus.UNVERIFIED
        val independent = jsonObj?.optBoolean("independent", false) ?: false
        val visualVerified = jsonObj?.optBoolean("visualVerified", false) ?: false
        val reason = jsonObj?.optString("reason").orEmpty()
        val firstInvalid = jsonObj?.optString("firstInvalid").orEmpty()
        val firstMissing = jsonObj?.optString("firstMissing").orEmpty()

        val corrObj = question.correctionSummaryJson
            .takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }

        val label = when (status) {
            ConsolidatedVerificationStatus.VERIFIED ->
                if (independent) "Verified (Saved)" else "Unverified"
            ConsolidatedVerificationStatus.PARTIALLY_VERIFIED -> "Partially Verified (Saved)"
            ConsolidatedVerificationStatus.INVALID -> "Invalid (Saved)"
            ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> "Insufficient Data (Saved)"
            ConsolidatedVerificationStatus.NOT_APPLICABLE -> "Not Applicable"
            ConsolidatedVerificationStatus.UNVERIFIED -> "Unverified (Saved)"
        }

        val severeVisual = question.visualUncertaintyLevel in setOf(
            "unreadable",
            "cropped_incomplete",
            "ambiguous_conflicting",
        )

        return PresentationVerificationSummary(
            overallStatus = if (status == ConsolidatedVerificationStatus.VERIFIED && !independent) {
                ConsolidatedVerificationStatus.UNVERIFIED
            } else {
                status
            },
            canClaimIndependentlyVerified = independent && status == ConsolidatedVerificationStatus.VERIFIED,
            isVisualAccuracyIndependentlyVerified = visualVerified,
            statusLabel = label,
            statusExplanation = reason.ifBlank { "Restored from saved verification metadata." },
            invalidFindings = listOfNotNull(firstInvalid.takeIf { it.isNotBlank() }),
            missingDataFindings = listOfNotNull(firstMissing.takeIf { it.isNotBlank() }),
            hasSevereVisualUncertainty = severeVisual,
            correctionWasApplied = corrObj?.optBoolean("wasCorrected", false) ?: false,
            correctionAttemptCount = corrObj?.optInt("attempted", 0) ?: 0,
            correctionBudgetExhausted = corrObj?.optBoolean("budgetExhausted", false) ?: false,
            correctionStoppedReason = corrObj?.optString("stoppedReason").orEmpty(),
        )
    }

    /**
     * Reconstructs a lightweight [PresentationContext] for reloaded or legacy saved papers
     * without re-running Gemini or heavy orchestration engines.
     */
    fun buildPersistedPresentationContext(
        question: SolvedQuestion,
        parsedSolution: ParsedSolution,
        questionIndex: Int,
    ): PresentationContext {
        val domainHint = AcademicDomain.fromKey(question.academicDomain)
        val intentHint = TaskIntent.entries.firstOrNull { it.key == question.taskIntent }
        return PresentationContext(
            question = question,
            parsedSolution = parsedSolution,
            academicDomainHint = domainHint,
            taskIntent = intentHint,
            questionIndex = questionIndex,
            metadata = buildMap {
                if (question.verificationStatus.isNotBlank()) {
                    put("persistedVerificationStatus", question.verificationStatus)
                }
                if (question.visualUncertaintyLevel.isNotBlank()) {
                    put("persistedVisualUncertainty", question.visualUncertaintyLevel)
                }
                if (question.hasUnverifiedScope) {
                    put("persistedHasUnverifiedScope", "true")
                }
                if (question.presentationProfileId.isNotBlank()) {
                    put("persistedPresentationProfileId", question.presentationProfileId)
                }
            },
        )
    }
}
