package com.example.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.PipelineTrace
import com.example.tools.ToolIds
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

enum class CheckStatus(val label: String) {
    IDLE("Not Tested"),
    RUNNING("Testing…"),
    PASS("Connected"),
    FAIL("Error")
}

data class AppCheckDiagState(
    val status: CheckStatus = CheckStatus.IDLE,
    val summary: String = "Tap Test App Check to verify attestation without exposing the JWT.",
    val expiresInMinutes: Long? = null,
    val errorDetail: String? = null,
    val hint: String? = null,
    val latencyMs: Long? = null,
)

data class FirestoreDiagState(
    val status: CheckStatus = CheckStatus.IDLE,
    val summary: String = "Tap Test Server Ping to confirm live cloud reachability.",
    val serverDocExists: Boolean? = null,
    val latencyMs: Long? = null,
    val errorDetail: String? = null,
)

data class SampleCameraCheckResult(
    val paperFound: Boolean,
    val sharpnessScore: Double,
    val edgeDensity: Float,
    val visibilityScore: Float,
    val dHashHex: String,
)

data class SampleAiParsedResult(
    val title: String,
    val subject: String,
    val language: String,
    val questionCount: Int,
    val firstQuestion: String,
    val firstAnswer: String,
    val stepCount: Int,
    val modelUsed: String,
)

data class GeminiDiagState(
    val status: CheckStatus = CheckStatus.IDLE,
    val summary: String = "Tap Test Sample Question Image to run both camera analysis and Gemini solving.",
    val sampleBitmap: Bitmap? = null,
    val sampleCameraResult: SampleCameraCheckResult? = null,
    val aiResult: SampleAiParsedResult? = null,
    val latencyMs: Long? = null,
    val errorDetail: String? = null,
    val hint: String? = null,
)

data class LastSolveTimingSummary(
    val hasSolve: Boolean = false,
    val traceId: String = "omitted",
    val overallStatus: String = "NO_SOLVE_YET",
    val totalDurationMs: Long? = null,
    val initialSolveMs: Long? = null,
    val initialSolveStatus: String = "NOT_RECORDED",
    val guidedGenerationMs: Long? = null,
    val guidedGenerationStatus: String = "NOT_RECORDED",
    val guidedTriggerReason: String = "none",
    val persistenceMs: Long? = null,
    val persistenceStatus: String = "NOT_RECORDED",
    val failedStage: String = "none",
    val failureCategory: String = "none",
    val geminiCallCount: Int = 0,
    val fallbackUsedCount: Int = 0,
    val modelFailoverCount: Int = 0,
    val finalModelUsed: String = "none",
    val primaryDomains: List<String> = emptyList(),
    val toolIdsUsed: List<String> = emptyList(),
    val verificationStatuses: List<String> = emptyList(),
    val correctionAttemptedCount: Int = 0,
    val correctionAppliedCount: Int = 0,
    val presentationIntegrityAllValid: Boolean = true,
)

object DiagnosticsHelper {

    const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
    const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
    const val INITIAL_SOLVE_STAGE_LABEL = "Initial Solve Stage (includes image preparation)"

    private val TRACE_ID_REGEX = Regex("^sp_[0-9a-f]{8}$")
    private val ALLOWED_DOMAIN_KEYS: Set<String> = AcademicDomain.entries.map { it.key }.toSet()
    private val ALLOWED_TOOL_IDS: Set<String> = setOf(
        ToolIds.NUMERICAL_COMPUTATION,
        ToolIds.SYMBOLIC_MATHEMATICS,
        ToolIds.EXTERNAL_RETRIEVAL,
        ToolIds.CODE_EXECUTION,
    )
    private val ALLOWED_VERIFICATION_STATUSES: Set<String> =
        ConsolidatedVerificationStatus.entries.map { it.key }.toSet()
    private val ALLOWED_GUIDED_TRIGGERS: Set<String> = setOf(
        "executed_tool_output",
        "domain_conflict",
        "decomposed_problem",
        "missing_or_uncertain_data",
        "domain_guided_complex",
        "direct_single_pass_sufficient",
    )
    private val ALLOWED_MODEL_NAMES: Set<String> = setOf(
        PRIMARY_MODEL_NAME,
        FALLBACK_MODEL_NAME,
        "none",
    )
    private val ALLOWED_STAGE_KEYS: Set<String> = PipelineStage.entries.map { it.key }.toSet()
    private val FAILURE_CATEGORY_MAP: Map<String, String> = mapOf(
        "timeout" to "timeout",
        "TimeoutCancellationException" to "timeout",
        "CancellationException" to "cancelled",
        "cancelled" to "cancelled",
        "quota_exceeded" to "quota_exceeded",
        "QuotaExceededException" to "quota_exceeded",
        "request_timeout" to "request_timeout",
        "RequestTimeoutException" to "request_timeout",
        "auth_or_app_check" to "auth_or_app_check",
        "schema_rejected" to "schema_rejected",
        "response_blocked" to "response_blocked",
        "response_stopped" to "response_stopped",
        "ResponseStoppedException" to "response_stopped",
        "empty_response" to "empty_response",
        "invalid_response" to "invalid_response",
        "invalid_bitmap" to "invalid_bitmap",
        "server_error" to "server_error",
        "ServerException" to "server_error",
        "FirebaseFirestoreException" to "firestore_error",
        "network_error" to "network_error",
        "IOException" to "network_error",
        "UnknownHostException" to "network_error",
        "SocketTimeoutException" to "network_error",
        "IllegalStateException" to "illegal_state",
        "IllegalArgumentException" to "illegal_argument",
        "persistence_error" to "persistence_error",
        "GuidedGenerationError" to "guided_generation_error",
        "unexpected_error" to "unexpected_error",
    )

    /**
     * Reads the app's public APK signing certificate SHA-1 fingerprint (colon-delimited hex).
     * Safe to display for verifying Firebase Console SHA-1 registration on-device.
     */
    fun getAppSigningSha1(context: Context): String {
        return try {
            val pm = context.packageManager
            val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo ?: return "Unavailable"
                val signers = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
                signers?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES
                )
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return "Unavailable"

            val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
            digest.joinToString(":") { byte -> "%02X".format(byte) }
        } catch (e: Exception) {
            "Unavailable (${e.javaClass.simpleName})"
        }
    }

    /**
     * Checks only whether `default_web_client_id` exists and is non-blank,
     * without returning or displaying its value.
     */
    fun isDefaultWebClientIdConfigured(context: Context): Boolean {
        return try {
            val resId = context.resources.getIdentifier(
                "default_web_client_id",
                "string",
                context.packageName
            )
            resId != 0 && context.getString(resId).isNotBlank()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Generates a crisp, high-contrast academic worksheet bitmap on a darker desk border
     * so PaperImageProcessor.analyzeBitmap() detects it as a valid paper document and
     * GeminiPaperSolver can solve real printed questions without needing a second sheet.
     */
    fun createSampleQuestionBitmap(): Bitmap {
        val width = 1024
        val height = 768
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Darker desk background for realistic paper-boundary contrast.
        canvas.drawColor(Color.rgb(34, 44, 58))

        val pageRect = RectF(96f, 64f, width - 96f, height - 64f)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 0, 0, 0)
        }
        canvas.drawRoundRect(
            RectF(pageRect.left + 8f, pageRect.top + 10f, pageRect.right + 8f, pageRect.bottom + 10f),
            12f,
            12f,
            shadowPaint
        )

        val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(252, 252, 250)
        }
        canvas.drawRoundRect(pageRect, 10f, 10f, paperPaint)

        // Header divider line.
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(185, 198, 214)
            strokeWidth = 3f
        }
        canvas.drawLine(144f, 158f, width - 144f, 158f, rulePaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 28, 46)
            textSize = 36f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 118, 110)
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val qHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 40, 66)
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 24, 30)
            textSize = 38f
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(71, 85, 105)
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        canvas.drawText("Smart Paper AI — Diagnostic Worksheet", 144f, 128f, titlePaint)
        canvas.drawText("MATH TEST", width - 275f, 128f, tagPaint)

        canvas.drawText("Q1. Solve the linear equation for x:", 144f, 248f, qHeaderPaint)
        canvas.drawText("2x + 5 = 17", 190f, 320f, bodyPaint)

        // Subtle separator
        canvas.drawLine(144f, 392f, width - 144f, 392f, rulePaint)

        canvas.drawText("Q2. Evaluate the expression:", 144f, 474f, qHeaderPaint)
        canvas.drawText("3² + 4² = ?", 190f, 546f, bodyPaint)

        canvas.drawText("Show clear step-by-step work for both problems.", 144f, 646f, notePaint)

        return bitmap
    }

    /**
     * Verifies that Firebase App Check can fetch an attestation token.
     * NEVER returns or logs the signed JWT token string itself.
     */
    suspend fun testAppCheckToken(): AppCheckDiagState {
        val started = SystemClock.elapsedRealtime()
        return try {
            val tokenResult = FirebaseAppCheck.getInstance().getAppCheckToken(false).await()
            val latency = SystemClock.elapsedRealtime() - started
            val remainingMs = (tokenResult.expireTimeMillis - System.currentTimeMillis()).coerceAtLeast(0L)
            val remainingMin = remainingMs / 60_000L
            AppCheckDiagState(
                status = CheckStatus.PASS,
                summary = "Valid attestation token received (JWT hidden).",
                expiresInMinutes = remainingMin,
                errorDetail = null,
                hint = null,
                latencyMs = latency,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = SystemClock.elapsedRealtime() - started
            val rawMessage = e.localizedMessage ?: e.javaClass.simpleName
            AppCheckDiagState(
                status = CheckStatus.FAIL,
                summary = "App Check attestation failed.",
                errorDetail = rawMessage.take(360),
                hint = classifyAppCheckError(rawMessage),
                latencyMs = latency,
            )
        }
    }

    fun classifyAppCheckError(message: String?): String {
        val lower = message.orEmpty().lowercase()
        return when {
            "403" in lower || "attestation failed" in lower || "invalid token" in lower || "not allowed" in lower ->
                "Copy the debug token above and add it in Firebase Console → App Check → Apps → Manage debug tokens, wait 1 minute, then retry."
            "too many" in lower || "429" in lower || "throttl" in lower ->
                "App Check rate limit hit. Wait a few minutes before retrying."
            "network" in lower || "unable to resolve" in lower || "unknownhost" in lower || "offline" in lower ->
                "No internet connection detected. Check Wi-Fi or mobile data."
            "timeout" in lower || "deadline" in lower ->
                "Request timed out while contacting Firebase App Check."
            else ->
                "Verify the App Check debug token is registered in Firebase Console and this device has internet access."
        }
    }

    fun classifyAiError(message: String?): String {
        val lower = message.orEmpty().lowercase()
        return when {
            "app check" in lower || "403" in lower || "permission_denied" in lower || "permission denied" in lower ->
                "Blocked by App Check or IAM permissions (HTTP 403). Register this device's App Check debug token in Firebase Console → App Check → Apps → Manage debug tokens."
            "429" in lower || "quota" in lower || "resource_exhausted" in lower || "resource exhausted" in lower || "rate limit" in lower ->
                "Gemini quota or rate limit reached (HTTP 429). Wait briefly or check Firebase AI Logic quota in Firebase Console."
            "timeout" in lower || "timed out" in lower || "deadline" in lower ->
                "Gemini request timed out. Check network speed and try again."
            "unable to resolve" in lower || "unknownhost" in lower || "network" in lower || "offline" in lower || "failed to connect" in lower ->
                "Device cannot reach Firebase servers. Verify internet connectivity."
            "401" in lower || "unauthenticated" in lower ->
                "Authentication error (HTTP 401). Sign out and sign back in with Google."
            "json" in lower || "empty response" in lower ->
                "Gemini responded but output could not be parsed as expected JSON."
            else ->
                "Check App Check token registration, Firebase AI Logic enablement, and internet connectivity."
        }
    }

    fun sanitizeTraceId(raw: String?): String {
        val candidate = raw?.trim().orEmpty()
        return if (TRACE_ID_REGEX.matches(candidate)) candidate else "omitted"
    }

    fun sanitizeDomains(raw: List<String>): List<String> =
        raw.map { item ->
            val norm = item.trim().lowercase()
            if (norm in ALLOWED_DOMAIN_KEYS) norm else "unknown_domain"
        }.distinct()

    fun sanitizeToolIds(raw: List<String>): List<String> =
        raw.map { item ->
            val norm = item.trim()
            if (norm in ALLOWED_TOOL_IDS) norm else "unknown_tool"
        }.distinct()

    fun sanitizeVerificationStatuses(raw: List<String>): List<String> =
        raw.map { item ->
            val norm = item.trim().lowercase()
            if (norm in ALLOWED_VERIFICATION_STATUSES) norm else "unknown_status"
        }.distinct()

    fun sanitizeGuidedTriggerReason(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        return trimmed.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { token -> if (token in ALLOWED_GUIDED_TRIGGERS) token else "unknown_trigger" }
            .distinct()
            .joinToString(",")
            .ifBlank { "none" }
    }

    fun sanitizeFailureCategory(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        return FAILURE_CATEGORY_MAP[trimmed] ?: "unexpected_error"
    }

    fun sanitizeFailedStage(stage: PipelineStage?, overallStatus: String): String {
        if (stage == null) {
            return if (overallStatus == "SUCCEEDED" || overallStatus == "NO_SOLVE_YET") {
                "none"
            } else {
                "unknown_stage"
            }
        }
        return if (stage.key in ALLOWED_STAGE_KEYS) stage.key else "unknown_stage"
    }

    fun sanitizeModelName(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        return if (trimmed in ALLOWED_MODEL_NAMES) trimmed else "unknown_model"
    }

    fun formatDurationMs(durationMs: Long?): String =
        if (durationMs != null && durationMs >= 0L) "$durationMs ms" else "Not recorded"

    /**
     * Converts an optional [PipelineTrace] into a strict, privacy-safe summary where
     * missing stage measurements remain `null` (never conflated with `0 ms`) and
     * persistence is marked `"Confirmed"` strictly on `HISTORY_PERSISTENCE: EXECUTED`.
     */
    fun buildLastSolveSummary(trace: PipelineTrace?): LastSolveTimingSummary {
        if (trace == null) return LastSolveTimingSummary()

        val initialRecord = trace.stages.lastOrNull { it.stage == PipelineStage.INITIAL_EXTRACTION }
        val guidedRecord = trace.stages.lastOrNull { it.stage == PipelineStage.GUIDED_SOLUTION_GENERATION }
        val persistRecord = trace.stages.lastOrNull { it.stage == PipelineStage.HISTORY_PERSISTENCE }

        val hasAnyCancellation = trace.stages.any { it.status == PipelineStageStatus.CANCELLED } ||
            trace.failureReasonSafe == "cancelled"
        val persistFailed = persistRecord?.status == PipelineStageStatus.FAILED
        val resultsReady = trace.stages.any {
            it.stage == PipelineStage.RESULTS_HANDOFF && it.status == PipelineStageStatus.EXECUTED
        }

        val overallStatus = when {
            hasAnyCancellation -> "CANCELLED"
            persistFailed && resultsReady -> "SYNC_FAILED"
            trace.failedStage != null && !resultsReady -> "FAILED"
            trace.stages.any { it.status == PipelineStageStatus.FAILED } && !resultsReady -> "FAILED"
            persistRecord?.status == PipelineStageStatus.EXECUTED && resultsReady -> "SUCCEEDED"
            resultsReady && persistRecord == null -> "COMPLETED_UNCONFIRMED_SAVE"
            else -> "FAILED"
        }

        val persistenceStatus = when (persistRecord?.status) {
            PipelineStageStatus.EXECUTED -> "Confirmed"
            PipelineStageStatus.FAILED -> "Failed"
            PipelineStageStatus.CANCELLED -> "Cancelled"
            PipelineStageStatus.SKIPPED -> "Skipped"
            PipelineStageStatus.UNAVAILABLE -> "Unavailable"
            null -> "Not recorded"
        }

        val initialStatus = when (initialRecord?.status) {
            PipelineStageStatus.EXECUTED -> "EXECUTED"
            PipelineStageStatus.FAILED -> "FAILED"
            PipelineStageStatus.CANCELLED -> "CANCELLED"
            PipelineStageStatus.SKIPPED -> "SKIPPED"
            PipelineStageStatus.UNAVAILABLE -> "UNAVAILABLE"
            null -> "NOT_RECORDED"
        }

        val guidedStatus = when (guidedRecord?.status) {
            PipelineStageStatus.EXECUTED -> "EXECUTED"
            PipelineStageStatus.FAILED -> "FAILED"
            PipelineStageStatus.CANCELLED -> "CANCELLED"
            PipelineStageStatus.SKIPPED -> "SKIPPED"
            PipelineStageStatus.UNAVAILABLE -> "UNAVAILABLE"
            null -> "NOT_RECORDED"
        }

        val safeTotalMs = trace.totalDurationMs.takeIf { it >= 0L }
        val safeInitialMs = initialRecord?.durationMs?.takeIf {
            it >= 0L && initialRecord.status != PipelineStageStatus.SKIPPED
        }
        val safeGuidedMs = guidedRecord?.durationMs?.takeIf {
            it >= 0L && guidedRecord.status != PipelineStageStatus.SKIPPED && guidedRecord.status != PipelineStageStatus.UNAVAILABLE
        }
        val safePersistMs = persistRecord?.durationMs?.takeIf { it >= 0L }

        val safeFailureCategory = if (overallStatus == "SUCCEEDED") {
            "none"
        } else {
            val rawCat = trace.failureReasonSafe.ifBlank {
                if (hasAnyCancellation) "cancelled" else ""
            }
            sanitizeFailureCategory(rawCat)
        }

        return LastSolveTimingSummary(
            hasSolve = true,
            traceId = sanitizeTraceId(trace.traceId),
            overallStatus = overallStatus,
            totalDurationMs = safeTotalMs,
            initialSolveMs = safeInitialMs,
            initialSolveStatus = initialStatus,
            guidedGenerationMs = safeGuidedMs,
            guidedGenerationStatus = guidedStatus,
            guidedTriggerReason = sanitizeGuidedTriggerReason(trace.guidedPassTriggerReason),
            persistenceMs = safePersistMs,
            persistenceStatus = persistenceStatus,
            failedStage = sanitizeFailedStage(trace.failedStage, overallStatus),
            failureCategory = safeFailureCategory,
            geminiCallCount = trace.geminiCallCount.coerceAtLeast(0),
            fallbackUsedCount = trace.fallbackUsedCount.coerceAtLeast(0),
            modelFailoverCount = trace.modelFailoverCount.coerceAtLeast(0),
            finalModelUsed = sanitizeModelName(trace.finalModelUsed),
            primaryDomains = sanitizeDomains(trace.primaryDomains),
            toolIdsUsed = sanitizeToolIds(trace.toolIdsUsed),
            verificationStatuses = sanitizeVerificationStatuses(trace.verificationStatuses),
            correctionAttemptedCount = trace.correctionAttemptedCount.coerceAtLeast(0),
            correctionAppliedCount = trace.correctionAppliedCount.coerceAtLeast(0),
            presentationIntegrityAllValid = trace.presentationIntegrityAllValid,
        )
    }

    /**
     * Formats a strictly allowlisted, privacy-safe plain-text timing report.
     * Contains zero user IDs, emails, tokens, API keys, question text, image paths, or raw errors.
     */
    fun formatDiagnosticTimingReport(
        summary: LastSolveTimingSummary,
        appVersionName: String,
        appVersionCode: Int,
        androidApiLevel: Int,
    ): String {
        val safeVersion = appVersionName.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
            .take(24)
            .ifBlank { "unknown" }
        val guidedLine = when (summary.guidedGenerationStatus) {
            "SKIPPED" -> "Skipped (${summary.guidedTriggerReason})"
            "UNAVAILABLE" -> "Unavailable"
            "NOT_RECORDED" -> "Not recorded"
            else -> "${formatDurationMs(summary.guidedGenerationMs)} (${summary.guidedGenerationStatus}; trigger=${summary.guidedTriggerReason})"
        }
        val persistLine = when (summary.persistenceStatus) {
            "Confirmed" -> "${formatDurationMs(summary.persistenceMs)} (Confirmed)"
            "Not recorded" -> "Not recorded"
            else -> "${formatDurationMs(summary.persistenceMs)} (${summary.persistenceStatus})"
        }
        return buildString {
            appendLine("Smart Paper AI — Last Solve Timing Report")
            appendLine("Scope: Latest capture/import solve (excludes Sample Worksheet Test)")
            appendLine("App: v$safeVersion ($appVersionCode) | Android API: $androidApiLevel")
            appendLine("Trace ID: ${summary.traceId}")
            appendLine("Overall Status: ${summary.overallStatus}")
            appendLine("Total Pipeline Duration: ${formatDurationMs(summary.totalDurationMs)}")
            appendLine("$INITIAL_SOLVE_STAGE_LABEL: ${formatDurationMs(summary.initialSolveMs)} (${summary.initialSolveStatus})")
            appendLine("Guided Generation: $guidedLine")
            appendLine("Firestore Save: $persistLine")
            appendLine("Failed Stage: ${summary.failedStage}")
            appendLine("Failure Category: ${summary.failureCategory}")
            appendLine("Gemini Calls: ${summary.geminiCallCount} | Presentation Fallbacks: ${summary.fallbackUsedCount} | Model Failovers: ${summary.modelFailoverCount}")
            appendLine("Final Model: ${sanitizeModelName(summary.finalModelUsed)}")
            appendLine("Domains: ${summary.primaryDomains.ifEmpty { listOf("none") }.joinToString(",")}")
            appendLine("Tools: ${summary.toolIdsUsed.ifEmpty { listOf("none") }.joinToString(",")}")
            appendLine("Verification: ${summary.verificationStatuses.ifEmpty { listOf("none") }.joinToString(",")}")
            appendLine("Corrections: attempted=${summary.correctionAttemptedCount}, applied=${summary.correctionAppliedCount}")
            append("Presentation Integrity OK: ${summary.presentationIntegrityAllValid}")
        }
    }
}
