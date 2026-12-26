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

    internal fun truncateAtWordBoundary(text: String, maxChars: Int): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        val slice = trimmed.take(maxChars - 1)
        val lastSpace = slice.lastIndexOf(' ')
        val clean = if (lastSpace > maxChars / 2) slice.substring(0, lastSpace) else slice
        return clean.trimEnd(',', ';', ':', ' ') + "…"
    }

    fun encodeVerificationSummary(report: VerificationReport): String {
        val compactFallback = report.evidenceList.any { it.evidenceId == "ev_visual_compact_fallback" } ||
            report.limitations.any { it.contains("compact", ignoreCase = true) && it.contains("schema", ignoreCase = true) }
        val obj = JSONObject().apply {
            put("status", report.overallStatus.key)
            put("independent", report.canClaimIndependentlyVerified && !compactFallback)
            put("visualVerified", report.isVisualAccuracyIndependentlyVerified)
            put("invalidCount", report.invalidFindings.size)
            put("missingCount", report.missingDataFindings.size)
            put("unverifiedCount", report.unverifiedScope.size)
            if (compactFallback) put("compactFallback", true)
            put("reason", truncateAtWordBoundary(report.statusReason, 220))
            if (report.invalidFindings.isNotEmpty()) {
                put("firstInvalid", truncateAtWordBoundary(report.invalidFindings.first(), 240))
            }
            if (report.missingDataFindings.isNotEmpty()) {
                put("firstMissing", truncateAtWordBoundary(report.missingDataFindings.first(), 240))
            }
        }
        val raw = obj.toString()
        if (raw.toByteArray(Charsets.UTF_8).size <= MAX_SUMMARY_JSON_BYTES) return raw
        val trimmedFallback = JSONObject().apply {
            put("status", report.overallStatus.key)
            put("independent", report.canClaimIndependentlyVerified && !compactFallback)
            put("visualVerified", report.isVisualAccuracyIndependentlyVerified)
            put("invalidCount", report.invalidFindings.size)
            put("missingCount", report.missingDataFindings.size)
            if (compactFallback) put("compactFallback", true)
            if (report.invalidFindings.isNotEmpty()) {
                put("firstInvalid", truncateAtWordBoundary(report.invalidFindings.first(), 200))
            } else if (report.missingDataFindings.isNotEmpty()) {
                put("firstMissing", truncateAtWordBoundary(report.missingDataFindings.first(), 200))
            } else if (report.statusReason.isNotBlank()) {
                put("reason", truncateAtWordBoundary(report.statusReason, 200))
            }
        }.toString()
        if (trimmedFallback.toByteArray(Charsets.UTF_8).size <= MAX_SUMMARY_JSON_BYTES) return trimmedFallback
        return JSONObject().apply {
            put("status", report.overallStatus.key)
            put("independent", report.canClaimIndependentlyVerified && !compactFallback)
            put("visualVerified", report.isVisualAccuracyIndependentlyVerified)
            put("invalidCount", report.invalidFindings.size)
            put("missingCount", report.missingDataFindings.size)
            if (compactFallback) put("compactFallback", true)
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
        val compactFallback = jsonObj?.optBoolean("compactFallback", false) ?: false
        val firstInvalid = jsonObj?.optString("firstInvalid").orEmpty()
        val firstMissing = jsonObj?.optString("firstMissing").orEmpty()
        val compactFallbackLimitation =
            "Compact compatibility schema fallback was used; structured blocks, visual extraction, and domain verification payloads were omitted."

        val corrObj = question.correctionSummaryJson
            .takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }

        val effectiveStatus = if (status == ConsolidatedVerificationStatus.VERIFIED && (!independent || compactFallback)) {
            ConsolidatedVerificationStatus.UNVERIFIED
        } else {
            status
        }

        val label = when (effectiveStatus) {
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
            overallStatus = effectiveStatus,
            canClaimIndependentlyVerified = independent && !compactFallback && effectiveStatus == ConsolidatedVerificationStatus.VERIFIED,
            isVisualAccuracyIndependentlyVerified = visualVerified,
            statusLabel = label,
            statusExplanation = reason.ifBlank {
                if (compactFallback) compactFallbackLimitation else "Restored from saved verification metadata."
            },
            invalidFindings = listOfNotNull(firstInvalid.takeIf { it.isNotBlank() }),
            missingDataFindings = listOfNotNull(firstMissing.takeIf { it.isNotBlank() }),
            limitations = if (compactFallback) listOf(compactFallbackLimitation) else emptyList(),
            hasSevereVisualUncertainty = severeVisual,
            correctionWasApplied = corrObj?.optBoolean("wasCorrected", false) ?: false,
            correctionAttemptCount = corrObj?.optInt("attempted", 0) ?: 0,
            correctionBudgetExhausted = corrObj?.optBoolean("budgetExhausted", false) ?: false,
            correctionStoppedReason = corrObj?.optString("stoppedReason").orEmpty(),
            compactSchemaFallbackUsed = compactFallback,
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
