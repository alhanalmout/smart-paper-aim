package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FinishReason
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseStoppedException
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
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "GeminiPaperSolver"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_OUTPUT_TOKENS = 8192

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val SCHEMA_ERROR_PHRASES = listOf(
    "responseschema",
    "response_schema",
    "invalid schema",
    "schema depth",
    "nesting depth",
)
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

private val ALLOWED_BLOCK_TYPES = listOf(
    "heading",
    "paragraph",
    "list",
    "formula",
    "substitution",
    "code",
    "table",
    "gantt",
    "mcq",
    "chart",
    "callout",
)

private val BLOCKED_FINISH_REASONS = setOf(
    FinishReason.SAFETY,
    FinishReason.RECITATION,
    FinishReason.BLOCKLIST,
    FinishReason.PROHIBITED_CONTENT,
    FinishReason.SPII,
    FinishReason.IMAGE_SAFETY,
    FinishReason.IMAGE_PROHIBITED_CONTENT,
    FinishReason.IMAGE_RECITATION,
)

data class PaperSolutionResult(
    val title: String,
    val subject: String,
    val detectedLanguage: PreferredLanguage,
    val questions: List<SolvedQuestion>,
    val modelUsed: String,
)

internal enum class SolverAttemptMode(val modelName: String) {
    PRIMARY_ADAPTIVE(PRIMARY_MODEL),
    FALLBACK_MODEL_ADAPTIVE(FALLBACK_MODEL),
    PRIMARY_BASIC_SCHEMA(PRIMARY_MODEL),
}

internal data class SolverStreamOutcome(
    val text: String,
    val finishReason: FinishReason?,
    val modelUsed: String,
    val stoppedByException: Boolean = false,
)

internal sealed interface StopAction {
    data object RetryWithBasicSchema : StopAction
    data class Fail(val message: String) : StopAction
}

class GeminiPaperSolver internal constructor(
    private val customAttemptRunner: (suspend (SolverAttemptMode, Content, (String) -> Unit) -> SolverStreamOutcome)?,
) {
    constructor() : this(customAttemptRunner = null)

    private val basicQuestionSchema: Schema = Schema.obj(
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
            ),
        )
    )

    internal val basicSolutionSchema: Schema = Schema.obj(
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
                    "General Academic",
                ),
                description = "Primary academic subject of the paper"
            ),
            "detectedLanguage" to Schema.enumeration(
                values = listOf("ENGLISH", "ARABIC", "MIXED"),
                description = "Language used in the paper and answers"
            ),
            "questions" to Schema.array(
                description = "All clearly visible academic questions found on the page, solved step-by-step",
                items = basicQuestionSchema,
            ),
        )
    )

    private val adaptiveBlockSchema: Schema = Schema.obj(
        properties = mapOf(
            "type" to Schema.enumeration(
                values = ALLOWED_BLOCK_TYPES,
                description = "Block kind matched to the content"
            ),
            "level" to Schema.integer(description = "Heading level 1-3 for heading blocks"),
            "title" to Schema.string(description = "Optional block title"),
            "text" to Schema.string(description = "Text for heading, paragraph, or callout"),
            "ordered" to Schema.boolean(description = "True for numbered list"),
            "items" to Schema.array(items = Schema.string(), description = "List entries"),
            "latex" to Schema.string(description = "Pure LaTeX expression without $$ delimiters"),
            "label" to Schema.string(description = "Short label for formula block"),
            "displayMode" to Schema.boolean(description = "Display math mode"),
            "law" to Schema.string(description = "Formula or physical/networking law"),
            "substitution" to Schema.string(description = "Numeric substitution step"),
            "result" to Schema.string(description = "Computed numeric result"),
            "unit" to Schema.string(description = "Measurement unit such as m/s, ms, N, Mbps"),
            "note" to Schema.string(description = "Brief note"),
            "language" to Schema.string(description = "Programming language for code block"),
            "code" to Schema.string(description = "Clean source code without markdown fences"),
            "headers" to Schema.array(items = Schema.string(), description = "Table column headers"),
            "rows" to Schema.array(
                description = "Table rows represented as objects with a cells string array",
                items = Schema.obj(
                    properties = mapOf(
                        "cells" to Schema.array(items = Schema.string())
                    )
                )
            ),
            "segments" to Schema.array(
                description = "Gantt timeline intervals strictly when concrete start and end times exist",
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(),
                        "start" to Schema.double(),
                        "end" to Schema.double(),
                        "note" to Schema.string(),
                    ),
                    optionalProperties = listOf("note"),
                )
            ),
            "question" to Schema.string(description = "MCQ prompt"),
            "options" to Schema.array(
                description = "MCQ options",
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(),
                        "text" to Schema.string(),
                        "isCorrect" to Schema.boolean(),
                    ),
                    optionalProperties = listOf("isCorrect"),
                )
            ),
            "explanation" to Schema.string(description = "MCQ reasoning"),
            "chartType" to Schema.enumeration(
                values = listOf("bar", "line"),
                description = "Chart style when concrete data series exist"
            ),
            "points" to Schema.array(
                description = "Chart data points",
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(),
                        "value" to Schema.double(),
                    )
                )
            ),
            "xLabel" to Schema.string(description = "Chart X axis label"),
            "yLabel" to Schema.string(description = "Chart Y axis label"),
            "variant" to Schema.enumeration(
                values = listOf("info", "tip", "warning", "key_result"),
                description = "Callout style"
            ),
        ),
        optionalProperties = listOf(
            "level", "title", "text", "ordered", "items",
            "latex", "label", "displayMode",
            "law", "substitution", "result", "unit", "note",
            "language", "code",
            "headers", "rows",
            "segments",
            "question", "options", "explanation",
            "chartType", "points", "xLabel", "yLabel",
            "variant",
        )
    )

    internal val adaptiveSolutionSchema: Schema = Schema.obj(
        properties = mapOf(
            "summaryTitle" to Schema.string(
                description = "Short 3-7 word title describing the worksheet or main problem"
            ),
            "subject" to Schema.enumeration(
                values = listOf(
                    "Mathematics",
                    "Physics",
                    "Programming",
                    "CPU Scheduling",
                    "Networking",
                    "Multiple Choice",
                    "Chemistry",
                    "Biology",
                    "General Academic",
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
                        ),
                        "questionType" to Schema.enumeration(
                            values = listOf(
                                "mathematics",
                                "physics",
                                "programming",
                                "cpu_scheduling",
                                "networking",
                                "multiple_choice",
                                "theory",
                                "general",
                            ),
                            description = "Optional domain classification for adaptive rendering"
                        ),
                        "blocks" to Schema.array(
                            items = adaptiveBlockSchema,
                            description = "Optional adaptive structured solution blocks chosen dynamically per question"
                        ),
                    ),
                    optionalProperties = listOf("questionType", "blocks"),
                )
            ),
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are Smart Paper AI, an expert academic tutor specializing in mathematics, physics,
            programming, CPU scheduling, networking, chemistry, biology, multiple-choice questions,
            and general coursework.
            Carefully examine the photographed worksheet image and solve every clearly readable question.
            Rules:
            - Always populate `questionNumber`, `questionText`, `finalAnswer`, `steps`, and `confidenceNote`
              accurately for every question.
            - Optionally populate `questionType` and `blocks` by dynamically choosing ONLY the block
              types that genuinely match each question's content (you may combine multiple block types
              in one answer):
              * CPU Scheduling: use `gantt` (ONLY when concrete start/end intervals exist) and `table`
                for metrics (waiting/turnaround times), plus `paragraph` or `list`.
              * Mathematics: use `formula` with clean LaTeX (`\frac`, `\sqrt`, `\int`, `\begin{pmatrix}...\end{pmatrix}`,
                without `$$`) and logical derivation blocks.
              * Physics / Networking: use `substitution` (`law`, `substitution`, `result`, `unit`) and `formula`.
              * Programming: use `code` (`language`, `code` without backtick fences) and `paragraph`/`list` explanation.
              * Multiple Choice: use `mcq` (`options` with `isCorrect: true` on the chosen answer) and `explanation`.
              * Theoretical questions: use `heading`, `paragraph`, `list`, and `callout`.
            - STRICT RULE: Never fabricate `gantt` segments, `chart` points, `table` rows, or `formula`
              blocks when the question does not contain real values or need them. Never force a fixed
              template onto every question.
            - Support both Arabic and English natively. If the page is in Arabic (or if requested ARABIC),
              write explanations, headings, and final answers clearly in Arabic while keeping LaTeX math,
              units, and source code accurate.
            - If the image contains no readable academic question, return one entry in `questions`
              explaining what is visible and asking the user to position the paper more clearly.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel, schema: Schema) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = schema
        maxOutputTokens = MAX_OUTPUT_TOKENS
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryAdaptiveModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW, adaptiveSolutionSchema),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackAdaptiveModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL, adaptiveSolutionSchema),
            systemInstruction = systemPrompt
        )
    }

    private val primaryBasicModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW, basicSolutionSchema),
            systemInstruction = systemPrompt
        )
    }

    private fun modelFor(mode: SolverAttemptMode): GenerativeModel = when (mode) {
        SolverAttemptMode.PRIMARY_ADAPTIVE -> primaryAdaptiveModel
        SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE -> fallbackAdaptiveModel
        SolverAttemptMode.PRIMARY_BASIC_SCHEMA -> primaryBasicModel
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

        val adaptivePrompt = content {
            image(bitmap)
            text("Transcribe and solve all questions visible on this paper. $languageDirective")
        }

        val basicRetryPrompt = content {
            image(bitmap)
            text(
                "Transcribe and solve all questions visible on this paper using concise `finalAnswer` " +
                    "and `steps` only (omit `blocks`). $languageDirective"
            )
        }

        return try {
            onProgress("Analyzing paper with Gemini…")
            val primaryOutcome = executeAdaptiveWithModelFailover(adaptivePrompt, onProgress)

            val stopReasonAction = evaluateStopReason(
                finishReason = primaryOutcome.finishReason,
                stoppedByException = primaryOutcome.stoppedByException,
            )
            if (stopReasonAction != null) {
                return handleBasicSchemaRecovery(
                    action = stopReasonAction,
                    basicPrompt = basicRetryPrompt,
                    onProgress = onProgress,
                )
            }

            if (primaryOutcome.text.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty response."))
            }

            val parsed = try {
                parseSolutionJson(primaryOutcome.text, primaryOutcome.modelUsed)
            } catch (parseErr: Exception) {
                Log.w(TAG, "Primary structured JSON parse failed; attempting basic schema fallback", parseErr)
                return retryWithBasicSchema(
                    basicPrompt = basicRetryPrompt,
                    reasonLabel = "Structured response was incomplete; retrying compact format…",
                    onProgress = onProgress,
                )
            }

            Result.success(parsed)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini solving timed out after fallback attempt", e)
            Result.failure(IllegalStateException("Solving timed out. Check your connection and tap Retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isSchemaRejectionFailure(e)) {
                Log.w(TAG, "Adaptive schema rejected by server; retrying once with basicSolutionSchema", e)
                return retryWithBasicSchema(
                    basicPrompt = basicRetryPrompt,
                    reasonLabel = "Switching to compatibility schema…",
                    onProgress = onProgress,
                )
            }
            Log.e(TAG, "Gemini solving failed", e)
            Result.failure(
                IllegalStateException(
                    e.localizedMessage?.take(300)
                        ?: "AI solving failed. Check your network and try again."
                )
            )
        }
    }

    private suspend fun executeAdaptiveWithModelFailover(
        prompt: Content,
        onProgress: (String) -> Unit,
    ): SolverStreamOutcome {
        return try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                runAttempt(SolverAttemptMode.PRIMARY_ADAPTIVE, prompt) { chars ->
                    onProgress("Solving… ($chars chars)")
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; switching to fallback", e)
            onProgress("Retrying with fast model…")
            withTimeout(FALLBACK_TIMEOUT_MS) {
                runAttempt(SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE, prompt) { chars ->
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
            onProgress("Retrying with fast model…")
            withTimeout(FALLBACK_TIMEOUT_MS) {
                runAttempt(SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE, prompt) { chars ->
                    onProgress("Solving (fast)… ($chars chars)")
                }
            }
        }
    }

    private suspend fun handleBasicSchemaRecovery(
        action: StopAction,
        basicPrompt: Content,
        onProgress: (String) -> Unit,
    ): Result<PaperSolutionResult> = when (action) {
        is StopAction.RetryWithBasicSchema -> retryWithBasicSchema(
            basicPrompt = basicPrompt,
            reasonLabel = "Response hit token limit; retrying compact format…",
            onProgress = onProgress,
        )
        is StopAction.Fail -> Result.failure(IllegalStateException(action.message))
    }

    private suspend fun retryWithBasicSchema(
        basicPrompt: Content,
        reasonLabel: String,
        onProgress: (String) -> Unit,
    ): Result<PaperSolutionResult> {
        return try {
            onProgress(reasonLabel)
            val outcome = withTimeout(FALLBACK_TIMEOUT_MS) {
                runAttempt(SolverAttemptMode.PRIMARY_BASIC_SCHEMA, basicPrompt) { chars ->
                    onProgress("Solving compact… ($chars chars)")
                }
            }
            val stopAction = evaluateStopReason(
                finishReason = outcome.finishReason,
                stoppedByException = outcome.stoppedByException,
            )
            if (stopAction != null) {
                val msg = when (stopAction) {
                    is StopAction.RetryWithBasicSchema ->
                        "Response exceeded the maximum token limit (MAX_TOKENS). Try capturing fewer questions at once."
                    is StopAction.Fail -> stopAction.message
                }
                return Result.failure(IllegalStateException(msg))
            }
            if (outcome.text.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty response."))
            }
            Result.success(parseSolutionJson(outcome.text, outcome.modelUsed))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Basic schema retry timed out", e)
            Result.failure(IllegalStateException("Solving timed out. Check your connection and tap Retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Basic schema retry failed", e)
            Result.failure(
                IllegalStateException(
                    e.localizedMessage?.take(300)
                        ?: "AI solving failed. Check your network and try again."
                )
            )
        }
    }

    private suspend fun runAttempt(
        mode: SolverAttemptMode,
        prompt: Content,
        onCharsUpdated: (Int) -> Unit,
    ): SolverStreamOutcome {
        customAttemptRunner?.let { runner ->
            return runner(mode, prompt) { _ -> }
        }
        return collectStreamOutcome(modelFor(mode), mode.modelName, prompt, onCharsUpdated)
    }

    private suspend fun collectStreamOutcome(
        model: GenerativeModel,
        modelName: String,
        prompt: Content,
        onCharsUpdated: (Int) -> Unit,
    ): SolverStreamOutcome {
        val buffer = StringBuilder()
        var lastReported = 0
        var lastFinishReason: FinishReason? = null
        return try {
            model.generateContentStream(prompt).collect { chunk ->
                chunk.candidates.firstOrNull()?.finishReason?.let { reason ->
                    lastFinishReason = reason
                }
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    if (buffer.length - lastReported >= 120) {
                        lastReported = buffer.length
                        onCharsUpdated(lastReported)
                    }
                }
            }
            SolverStreamOutcome(
                text = buffer.toString(),
                finishReason = lastFinishReason,
                modelUsed = modelName,
                stoppedByException = false,
            )
        } catch (e: ResponseStoppedException) {
            val stopReason = extractFinishReason(e) ?: lastFinishReason
            Log.w(TAG, "Stream stopped with ResponseStoppedException (reason=${stopReason?.name})", e)
            SolverStreamOutcome(
                text = buffer.toString(),
                finishReason = stopReason,
                modelUsed = modelName,
                stoppedByException = true,
            )
        }
    }

    internal companion object {

        internal fun isTransientFailure(e: Exception): Boolean {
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

        internal fun isSchemaRejectionFailure(e: Exception): Boolean {
            if (e !is ServerException) return false
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || "401" in message || "403" in message) {
                return false
            }
            return SCHEMA_ERROR_PHRASES.any { phrase -> phrase in message }
        }

        internal fun extractFinishReason(e: ResponseStoppedException): FinishReason? =
            e.response.candidates.firstOrNull()?.finishReason

        /**
         * Returns null when generation completed normally (`FinishReason.STOP` or `null` without exception),
         * or a [StopAction] when generation stopped prematurely or due to policy.
         */
        internal fun evaluateStopReason(
            finishReason: FinishReason?,
            stoppedByException: Boolean = false,
        ): StopAction? {
            if (!stoppedByException && (finishReason == null || finishReason == FinishReason.STOP)) {
                return null
            }
            return classifyStoppedException(finishReason)
        }

        internal fun classifyStoppedException(finishReason: FinishReason?): StopAction {
            return when {
                finishReason == FinishReason.MAX_TOKENS -> StopAction.RetryWithBasicSchema
                finishReason in BLOCKED_FINISH_REASONS -> StopAction.Fail(
                    "Generation was blocked (${finishReason?.name ?: "POLICY"}) and cannot be retried."
                )
                else -> StopAction.Fail(
                    "Generation stopped before completion (${finishReason?.name ?: "UNKNOWN"})."
                )
            }
        }

        /**
         * Parses Gemini JSON output into [PaperSolutionResult] with per-question and per-block
         * fault isolation. Outer JSON must be valid and non-truncated; invalid individual blocks
         * never break sibling blocks, `finalAnswer`, or `steps`.
         */
        internal fun parseSolutionJson(rawJson: String, modelUsed: String): PaperSolutionResult {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                throw IllegalArgumentException("Incomplete or truncated JSON response.")
            }

            val json = JSONObject(trimmed)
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
                ?: throw IllegalArgumentException("Missing `questions` array in Gemini JSON response.")

            val questions = buildList {
                val maxItems = minOf(questionsArray.length(), 30)
                for (i in 0 until maxItems) {
                    val obj = questionsArray.optJSONObject(i) ?: continue
                    val stepsArray = obj.optJSONArray("steps")
                    val steps = buildList {
                        if (stepsArray != null) {
                            for (j in 0 until minOf(stepsArray.length(), 25)) {
                                val step = stepsArray.optString(j).trim()
                                if (step.isNotEmpty() && step != "null") add(step)
                            }
                        }
                    }

                    val questionTypeRaw = obj.optString("questionType", "").trim()
                    val normalizedQuestionType = if (questionTypeRaw.isNotEmpty() && questionTypeRaw != "null") {
                        QuestionDomain.fromRaw(questionTypeRaw).key
                    } else {
                        ""
                    }

                    val sanitizedBlocksJson = sanitizeQuestionBlocks(obj.opt("blocks"))

                    add(
                        SolvedQuestion(
                            number = obj.optString("questionNumber", "Q${i + 1}").trim()
                                .ifBlank { "Q${i + 1}" },
                            questionText = obj.optString("questionText", "").trim(),
                            finalAnswer = obj.optString("finalAnswer", "").trim(),
                            steps = steps,
                            confidenceNote = obj.optString("confidenceNote", "").trim(),
                            questionType = normalizedQuestionType,
                            blocksJson = sanitizedBlocksJson,
                        )
                    )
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

        /**
         * Validates each block element independently using [AdaptiveSolutionParser] without ever
         * fabricating Gantt or Chart entries, preserving valid sibling blocks if one block is broken.
         */
        internal fun sanitizeQuestionBlocks(rawBlocks: Any?): String {
            val array = rawBlocks as? JSONArray ?: return ""
            val sanitized = JSONArray()
            val limit = minOf(array.length(), 80)

            for (i in 0 until limit) {
                val element = array.opt(i) ?: continue
                try {
                    when (element) {
                        is JSONObject -> {
                            val singleArr = JSONArray().put(element)
                            val parsed = AdaptiveSolutionParser.parse(blocksJson = singleArr.toString())
                            if (parsed.blocks.isNotEmpty()) {
                                val block = parsed.blocks.first()
                                // Keep original structured object when it parsed directly without fallback;
                                // convert degraded/unknown objects to clean fallback block JSON.
                                if (block is com.example.ui.solution.SolutionBlock.FallbackText) {
                                    sanitized.put(
                                        JSONObject().apply {
                                            put("type", "fallback")
                                            if (block.title.isNotBlank()) put("title", block.title)
                                            put("text", block.text)
                                        }
                                    )
                                } else {
                                    sanitized.put(element)
                                }
                            }
                        }
                        is String -> {
                            val text = element.trim()
                            if (text.isNotEmpty() && !AdaptiveSolutionParser.isLikelyRawJson(text)) {
                                sanitized.put(
                                    JSONObject().apply {
                                        put("type", "paragraph")
                                        put("text", text)
                                    }
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Isolated malformed block at index $i", e)
                }
            }

            return if (sanitized.length() > 0) sanitized.toString() else ""
        }
    }
}
