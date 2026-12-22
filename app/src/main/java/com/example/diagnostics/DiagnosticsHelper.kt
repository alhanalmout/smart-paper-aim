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

object DiagnosticsHelper {

    const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
    const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"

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
}
