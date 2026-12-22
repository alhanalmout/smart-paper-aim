package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiPaperSolver"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_OUTPUT_TOKENS = 8192

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class PaperSolutionResult(
    val title: String,
    val subject: String,
    val detectedLanguage: PreferredLanguage,
    val questions: List<SolvedQuestion>,
    val modelUsed: String,
)

class GeminiPaperSolver {

    private val solutionSchema: Schema = Schema.obj(
        properties = mapOf(
            "summaryTitle" to Schema.string(
                description = "Short 3-7 word title describing the worksheet or main problem"
            ),
            "subject" to Schema.enumeration(
                values = listOf(
                    "Mathematics",
                    "Physics",
                    "Programming",
                    "Multiple Choice",
                    "Chemistry",
                    "Biology",
                    "General Academic"
                ),
                description = "Primary academic subject of the paper"
            ),
            "detectedLanguage" to Schema.enumeration(
                values = listOf("ENGLISH", "ARABIC", "MIXED"),
                description = "Language used in the paper and answers"
            ),
            "questions" to Schema.array(
                description = "All clearly visible academic questions found on the page, solved step-by-step",
                items = Schema.obj(
                    properties = mapOf(
                        "questionNumber" to Schema.string(
                            description = "Question label such as Q1, 2a, or س1"
                        ),
                        "questionText" to Schema.string(
                            description = "Accurate transcription of the recognized question"
                        ),
                        "finalAnswer" to Schema.string(
                            description = "Clear, concise final answer (include chosen option letter for MCQs or units for physics)"
                        ),
                        "steps" to Schema.array(
                            items = Schema.string(),
                            description = "Clear numbered logical derivation steps explaining how to arrive at the final answer"
                        ),
                        "confidenceNote" to Schema.string(
                            description = "Brief note if any part of the image was partially unclear or blank if crystal clear"
                        )
                    )
                )
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are Smart Paper AI, an expert academic tutor specializing in mathematics, physics,
            programming, chemistry, biology, multiple-choice questions, and general coursework.
            Carefully examine the photographed worksheet image and solve every clearly readable question.
            Rules:
            - Be precise with algebra, calculus, equations, units, signs, and code logic.
            - For multiple-choice questions, state the correct option letter AND text, and explain why.
            - Provide clear, structured step-by-step derivations suitable for a student studying.
            - Support both Arabic and English natively. If the page is in Arabic (or if requested ARABIC),
              write explanations and final answers clearly in Arabic while keeping standard math symbols
              or code accurate. If the page is in English (or requested ENGLISH), write in English.
            - If the image contains no readable academic question, return one entry in `questions`
              explaining what is visible and asking the user to position the paper more clearly.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = solutionSchema
        maxOutputTokens = MAX_OUTPUT_TOKENS
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    suspend fun solvePaperImage(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit = {},
    ): Result<PaperSolutionResult> {
        val languageDirective = when (preferredLanguage) {
            PreferredLanguage.AUTO -> "Respond in the same language as the worksheet (Arabic or English)."
            PreferredLanguage.ENGLISH -> "Write the summaryTitle, question explanations, steps, and final answers in English."
            PreferredLanguage.ARABIC -> "اكتب العنوان والشرح والخطوات والإجابة النهائية باللغة العربية الواضحة مع الحفاظ على الرموز الرياضية أو الأكواد البرمجية بدقة."
        }

        val prompt = content {
            image(bitmap)
            text("Transcribe and solve all questions visible on this paper. $languageDirective")
        }

        var usedModel = PRIMARY_MODEL
        return try {
            onProgress("Analyzing paper with Gemini…")
            val jsonText = try {
                withTimeout(PRIMARY_TIMEOUT_MS) {
                    collectStreamText(primaryModel, prompt) { chars ->
                        onProgress("Solving… ($chars chars)")
                    }
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; switching to fallback", e)
                usedModel = FALLBACK_MODEL
                onProgress("Retrying with fast model…")
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    collectStreamText(fallbackModel, prompt) { chars ->
                        onProgress("Solving (fast)… ($chars chars)")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientFailure(e)) {
                    throw e
                }
                Log.w(TAG, "Primary model hit transient error; switching to fallback", e)
                usedModel = FALLBACK_MODEL
                onProgress("Retrying with fast model…")
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    collectStreamText(fallbackModel, prompt) { chars ->
                        onProgress("Solving (fast)… ($chars chars)")
                    }
                }
            }

            if (jsonText.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty response."))
            }

            Result.success(parseSolutionJson(jsonText, usedModel))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini solving timed out after fallback attempt", e)
            Result.failure(IllegalStateException("Solving timed out. Check your connection and tap Retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini solving failed", e)
            Result.failure(
                IllegalStateException(
                    e.localizedMessage?.take(300)
                        ?: "AI solving failed. Check your network and try again."
                )
            )
        }
    }

    private suspend fun collectStreamText(
        model: GenerativeModel,
        prompt: com.google.firebase.ai.type.Content,
        onCharsUpdated: (Int) -> Unit,
    ): String {
        val buffer = StringBuilder()
        var lastReported = 0
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
                if (buffer.length - lastReported >= 120) {
                    lastReported = buffer.length
                    onCharsUpdated(lastReported)
                }
            }
        }
        return buffer.toString()
    }

    private fun parseSolutionJson(rawJson: String, modelUsed: String): PaperSolutionResult {
        val json = JSONObject(rawJson)
        val title = json.optString("summaryTitle", "Captured Paper")
            .trim()
            .ifBlank { "Captured Paper" }
            .take(120)
        val subject = json.optString("subject", "General Academic")
            .trim()
            .ifBlank { "General Academic" }
            .take(60)
        val langRaw = json.optString("detectedLanguage", "ENGLISH").trim().uppercase()
        val detectedLanguage = when (langRaw) {
            "ARABIC" -> PreferredLanguage.ARABIC
            "ENGLISH" -> PreferredLanguage.ENGLISH
            else -> PreferredLanguage.AUTO
        }

        val questionsArray = json.optJSONArray("questions")
        val questions = buildList {
            if (questionsArray != null) {
                val maxItems = minOf(questionsArray.length(), 30)
                for (i in 0 until maxItems) {
                    val obj = questionsArray.optJSONObject(i) ?: continue
                    val stepsArray = obj.optJSONArray("steps")
                    val steps = buildList {
                        if (stepsArray != null) {
                            for (j in 0 until minOf(stepsArray.length(), 25)) {
                                val step = stepsArray.optString(j).trim()
                                if (step.isNotEmpty()) add(step)
                            }
                        }
                    }
                    add(
                        SolvedQuestion(
                            number = obj.optString("questionNumber", "Q${i + 1}").trim()
                                .ifBlank { "Q${i + 1}" },
                            questionText = obj.optString("questionText", "").trim(),
                            finalAnswer = obj.optString("finalAnswer", "").trim(),
                            steps = steps,
                            confidenceNote = obj.optString("confidenceNote", "").trim(),
                        )
                    )
                }
            }
        }

        return PaperSolutionResult(
            title = title,
            subject = subject,
            detectedLanguage = detectedLanguage,
            questions = questions,
            modelUsed = modelUsed
        )
    }
}
