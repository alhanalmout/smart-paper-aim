package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.example.verification.AnswerIntegrityValidator
import com.example.verification.CrossStepConsistencyLayer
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
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "GeminiPaperSolver"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_OUTPUT_TOKENS = 8192
private const val MAX_MATH_CORRECTION_ATTEMPTS = 1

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

/**
 * Per-question extraction and validator metadata preserved from Gemini parsing
 * so downstream Phase 4-8 engines consume real signals without re-calling Gemini.
 */
data class QuestionExtractionArtifacts(
    val mathValidation: MathValidationResult? = null,
    val programmingValidation: ProgrammingValidationResult? = null,
    val visualValidation: VisualUnderstandingResult? = null,
    val mathVerificationRawJson: String = "",
    val programmingVerificationRawJson: String = "",
    val visualExtractionRawJson: String = "",
    val preAnnotationQuestion: SolvedQuestion? = null,
)

/**
 * Canonical privacy-safe failure categories preserved from [GeminiPaperSolver] across the pipeline.
 */
enum class SolverFailureCategory(val safeKey: String) {
    TIMEOUT("timeout"),
    NETWORK_ERROR("network_error"),
    QUOTA_EXCEEDED("quota_exceeded"),
    REQUEST_TIMEOUT("request_timeout"),
    AUTH_OR_APP_CHECK("auth_or_app_check"),
    SCHEMA_REJECTED("schema_rejected"),
    SERVER_ERROR("server_error"),
    RESPONSE_BLOCKED("response_blocked"),
    RESPONSE_STOPPED("response_stopped"),
    EMPTY_RESPONSE("empty_response"),
    INVALID_RESPONSE("invalid_response"),
    INVALID_BITMAP("invalid_bitmap"),
    UNEXPECTED_ERROR("unexpected_error"),
}

/**
 * Typed exception preserving original root causes, canonical failure categories, and failover
 * provenance without converting failures into generic [IllegalStateException].
 */
class SolverFailureException(
    val category: SolverFailureCategory,
    message: String,
    cause: Throwable? = null,
    val failoverAttempted: Boolean = false,
    val attemptedModel: String? = null,
    val primaryFailureCategory: SolverFailureCategory? = null,
) : Exception(message, cause)

data class PaperSolutionResult(
    val title: String,
    val subject: String,
    val detectedLanguage: PreferredLanguage,
    val questions: List<SolvedQuestion>,
    val modelUsed: String,
    val questionArtifacts: List<QuestionExtractionArtifacts> = emptyList(),
    val imageQuality: com.example.camera.ImageQualityAssessment? = null,
    val usedModelFailover: Boolean = false,
    val primaryFailureCategory: String? = null,
    val usedCompactFallbackSchema: Boolean = false,
)

internal enum class SolverAttemptMode(val modelName: String) {
    PRIMARY_ADAPTIVE(PRIMARY_MODEL),
    FALLBACK_MODEL_ADAPTIVE(FALLBACK_MODEL),
    PRIMARY_BASIC_SCHEMA(PRIMARY_MODEL),
    FALLBACK_BASIC_SCHEMA(FALLBACK_MODEL),
    PRIMARY_MATH_CORRECTION(PRIMARY_MODEL),
    PRIMARY_PROGRAMMING_CORRECTION(PRIMARY_MODEL),
    PRIMARY_VISUAL_CORRECTION(PRIMARY_MODEL),
    PRIMARY_ANSWER_INTEGRITY_CORRECTION(PRIMARY_MODEL),
}

internal data class SolverStreamOutcome(
    val text: String,
    val finishReason: FinishReason?,
    val modelUsed: String,
    val stoppedByException: Boolean = false,
    val usedModelFailover: Boolean = false,
    val primaryFailureCategory: String? = null,
)

internal data class QuestionIntegrityAudit(
    val trueFalseApplicable: Boolean = false,
    val mcqExpected: Boolean = false,
    val trueFalseAudit: AnswerIntegrityValidator.TrueFalseAudit? = null,
    val mcqAudit: AnswerIntegrityValidator.McqAudit? = null,
    val correctionOmitted: Boolean = false,
) {
    val isTrueFalseInconsistent: Boolean
        get() = trueFalseAudit?.status == AnswerIntegrityValidator.Status.INCONSISTENT

    val isTrueFalseInsufficient: Boolean
        get() = trueFalseApplicable && trueFalseAudit?.status == AnswerIntegrityValidator.Status.INSUFFICIENT_DATA

    val isMcqInconsistent: Boolean
        get() = mcqAudit?.status == AnswerIntegrityValidator.Status.INCONSISTENT

    val isMcqInsufficient: Boolean
        get() = mcqAudit?.status == AnswerIntegrityValidator.Status.INSUFFICIENT_DATA ||
            (mcqExpected && mcqAudit == null)

    val requiresReview: Boolean
        get() = correctionOmitted || isTrueFalseInconsistent || isTrueFalseInsufficient || isMcqInconsistent || isMcqInsufficient

    fun summaryIssues(): List<String> = buildList {
        if (correctionOmitted) add("This question was omitted from the correction response; the original question is retained and the corrected result is not accepted.")
        if (isTrueFalseInconsistent || isTrueFalseInsufficient) {
            trueFalseAudit?.issues?.let(::addAll)
        }
        if (isMcqInconsistent || isMcqInsufficient) {
            val issues = mcqAudit?.issues.orEmpty()
            if (issues.isNotEmpty()) {
                addAll(issues)
            } else if (mcqExpected && mcqAudit == null) {
                add("Structured MCQ block is missing or incomplete after correction.")
            }
        }
    }.distinct()
}

internal data class ParsedAndValidatedSolution(
    val result: PaperSolutionResult,
    val validations: List<MathValidationResult>,
    val programmingValidations: List<ProgrammingValidationResult> = emptyList(),
    val visualValidations: List<VisualUnderstandingResult> = emptyList(),
    val integrityAudits: List<QuestionIntegrityAudit> = emptyList(),
)

internal sealed interface StopAction {
    data object RetryWithBasicSchema : StopAction
    data class Fail(
        val message: String,
        val category: SolverFailureCategory,
    ) : StopAction
}

private class FailoverExhaustedException(
    val primaryCategory: SolverFailureCategory,
    val fallbackError: Throwable,
    val attemptedModel: String,
) : Exception(fallbackError.message, fallbackError)

class GeminiPaperSolver internal constructor(
    private val codeExecutionSandbox: CodeExecutionSandbox = NoOpCodeExecutionSandbox,
    private val customAttemptRunner: (suspend (SolverAttemptMode, Content, (String) -> Unit) -> SolverStreamOutcome)?,
) : com.example.pipeline.PaperSolverGateway {
    constructor() : this(
        codeExecutionSandbox = NoOpCodeExecutionSandbox,
        customAttemptRunner = null,
    )

    internal constructor(
        customAttemptRunner: (suspend (SolverAttemptMode, Content, (String) -> Unit) -> SolverStreamOutcome)?,
    ) : this(
        codeExecutionSandbox = NoOpCodeExecutionSandbox,
        customAttemptRunner = customAttemptRunner,
    )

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
                description = "Short 3-7 word topic title describing the worksheet subject/theme (never concatenate question numbers or labels such as Q1 Q2)"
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

    private val variableCoefficientSchema: Schema = Schema.obj(
        properties = mapOf(
            "variable" to Schema.string(description = "Variable name such as x, y, x1, or x2"),
            "coefficient" to Schema.double(description = "Numeric coefficient or coordinate value"),
        )
    )

    private val variableValueSchema: Schema = Schema.obj(
        properties = mapOf(
            "variable" to Schema.string(description = "Variable name such as x, y, x1, or x2"),
            "value" to Schema.double(description = "Numeric coordinate value"),
        )
    )

    private val mathPointSchema: Schema = Schema.obj(
        properties = mapOf(
            "label" to Schema.string(description = "Point or step label such as A, Step 1, or Optimal"),
            "role" to Schema.enumeration(
                values = listOf("feasible", "infeasible", "corner", "edge_adjacent", "simplex_step", "optimal", "candidate"),
                description = "Role of this point in the solution"
            ),
            "stepOrder" to Schema.integer(description = "1-based step index when representing a Simplex path"),
            "coordinates" to Schema.array(
                items = variableValueSchema,
                description = "Exact numeric coordinate values at this point"
            ),
            "reportedObjective" to Schema.double(description = "Calculated objective value Z at this point"),
            "claimedFeasible" to Schema.boolean(description = "Whether the solution treats this point as feasible"),
        ),
        optionalProperties = listOf("label", "role", "stepOrder", "reportedObjective", "claimedFeasible"),
    )

    private val mathVerificationSchema: Schema = Schema.obj(
        properties = mapOf(
            "problemKind" to Schema.enumeration(
                values = listOf("linear_programming", "graphical_method", "simplex_method", "general_math", "other"),
                description = "Exact math verification category"
            ),
            "objective" to Schema.obj(
                properties = mapOf(
                    "sense" to Schema.enumeration(values = listOf("max", "min")),
                    "coefficients" to Schema.array(items = variableCoefficientSchema),
                    "constant" to Schema.double(),
                ),
                optionalProperties = listOf("constant"),
            ),
            "nonNegativeVariables" to Schema.array(
                items = Schema.string(),
                description = "Decision variables constrained by >= 0"
            ),
            "assumeNonNegative" to Schema.boolean(),
            "constraints" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(),
                        "terms" to Schema.array(items = variableCoefficientSchema),
                        "relation" to Schema.enumeration(values = listOf("<=", ">=", "=")),
                        "rhs" to Schema.double(),
                    ),
                    optionalProperties = listOf("label"),
                )
            ),
            "candidatePoints" to Schema.array(
                items = mathPointSchema,
                description = "All corner points or Simplex trajectory points evaluated"
            ),
            "reportedFinalPoint" to mathPointSchema,
        ),
        optionalProperties = listOf(
            "objective", "nonNegativeVariables", "assumeNonNegative",
            "constraints", "candidatePoints", "reportedFinalPoint"
        ),
    )

    private val programmingVerificationSchema: Schema = Schema.obj(
        properties = mapOf(
            "taskKind" to Schema.enumeration(
                values = listOf("code_implementation", "debug_fix", "output_trace", "theory_explanation", "other"),
                description = "Exact programming question category"
            ),
            "targetLanguage" to Schema.string(
                description = "Programming language required by the question such as java, cpp, python, kotlin, csharp"
            ),
            "requiredClasses" to Schema.array(
                items = Schema.string(),
                description = "Names of classes required by the prompt (e.g., Employee, Circle)"
            ),
            "requiredMethods" to Schema.array(
                items = Schema.string(),
                description = "Specific method/function names requested (e.g., getArea, getDiameter)"
            ),
            "requiredConstructorCount" to Schema.integer(
                description = "Number of constructors requested if specified (e.g., 3)"
            ),
            "requiresMainMethod" to Schema.boolean(
                description = "True when prompt asks for main()/driver code or instantiating objects"
            ),
            "sourceDataTable" to Schema.obj(
                properties = mapOf(
                    "headers" to Schema.array(items = Schema.string()),
                    "rows" to Schema.array(
                        items = Schema.obj(
                            properties = mapOf(
                                "cells" to Schema.array(items = Schema.string())
                            )
                        )
                    ),
                    "unreadableCellsPresent" to Schema.boolean(),
                    "unreadableDetails" to Schema.string(),
                ),
                optionalProperties = listOf("unreadableCellsPresent", "unreadableDetails"),
            ),
            "expectedOutput" to Schema.string(
                description = "Expected program output separated from source code and explanation"
            ),
            "missingInputs" to Schema.array(
                items = Schema.string(),
                description = "Any missing/unclear inputs for which placeholders were used instead of guessing"
            ),
        ),
        optionalProperties = listOf(
            "targetLanguage", "requiredClasses", "requiredMethods",
            "requiredConstructorCount", "requiresMainMethod",
            "sourceDataTable", "expectedOutput", "missingInputs",
        ),
    )

    private val visualElementSchema: Schema = Schema.obj(
        properties = mapOf(
            "readingOrder" to Schema.integer(description = "1-based reading order across the page"),
            "kind" to Schema.enumeration(
                values = listOf(
                    "question_text",
                    "mathematical_formula",
                    "table",
                    "chart",
                    "diagram",
                    "code",
                    "handwritten_annotation",
                    "figure_illustration",
                    "other",
                ),
                description = "Visual content category observed in the image"
            ),
            "confidence" to Schema.enumeration(
                values = listOf(
                    "clear",
                    "low_confidence",
                    "unreadable",
                    "cropped_incomplete",
                    "ambiguous_conflicting",
                ),
                description = "Extraction confidence for this visual region"
            ),
            "label" to Schema.string(description = "Short identifier such as Table 1, Circuit Diagram, or Q2"),
            "linkedQuestionNumber" to Schema.string(description = "Question number this element belongs to"),
            "referencedElementLabels" to Schema.array(
                items = Schema.string(),
                description = "Labels of linked tables/diagrams referenced by this element"
            ),
            "note" to Schema.string(description = "Concise note if faint, handwritten, cropped, or ambiguous"),
        ),
        optionalProperties = listOf("label", "linkedQuestionNumber", "referencedElementLabels", "note"),
    )

    private val extractedTableSchema: Schema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Original table caption or title if shown"),
            "linkedQuestionNumber" to Schema.string(description = "Question number associated with this table"),
            "headers" to Schema.array(items = Schema.string(), description = "Exact column headers in order"),
            "rows" to Schema.array(
                description = "Every table row in original order, preserving empty cells as empty strings and unclear cells as [UNREADABLE]",
                items = Schema.obj(
                    properties = mapOf(
                        "cells" to Schema.array(items = Schema.string())
                    )
                )
            ),
            "mergedCellNotes" to Schema.array(
                items = Schema.string(),
                description = "Descriptions of any merged header/body cells observed"
            ),
            "unreadableCellsPresent" to Schema.boolean(description = "True if any cell is unreadable or unclear"),
            "hasCroppedBorder" to Schema.boolean(description = "True if table edges appear cropped or cut off"),
        ),
        optionalProperties = listOf(
            "title", "linkedQuestionNumber", "mergedCellNotes",
            "unreadableCellsPresent", "hasCroppedBorder",
        ),
    )

    private val visualExtractionSchema: Schema = Schema.obj(
        properties = mapOf(
            "overallUncertainty" to Schema.enumeration(
                values = listOf(
                    "clear",
                    "low_confidence",
                    "unreadable",
                    "cropped_incomplete",
                    "ambiguous_conflicting",
                ),
                description = "Overall visual clarity of this question region"
            ),
            "uncertaintyReason" to Schema.string(
                description = "Specific explanation of any blur, small text, cropped margin, or illegible cells"
            ),
            "canProceedWithReliableData" to Schema.boolean(
                description = "True if enough reliable values exist to solve partially or completely without guessing"
            ),
            "visualElements" to Schema.array(
                items = visualElementSchema,
                description = "Visual elements belonging to this question in original reading order"
            ),
            "tables" to Schema.array(
                items = extractedTableSchema,
                description = "Exact structured tables observed in the image with full row/column fidelity"
            ),
        ),
        optionalProperties = listOf(
            "uncertaintyReason",
            "canProceedWithReliableData",
            "visualElements",
            "tables",
        ),
    )

    internal val adaptiveSolutionSchema: Schema = Schema.obj(
        properties = mapOf(
            "summaryTitle" to Schema.string(
                description = "Short 3-7 word topic title describing the worksheet subject/theme (never concatenate question numbers or labels such as Q1 Q2)"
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
                                "true_false",
                                "theory",
                                "general",
                            ),
                            description = "Optional domain classification for adaptive rendering"
                        ),
                        "blocks" to Schema.array(
                            items = adaptiveBlockSchema,
                            description = "Optional adaptive structured solution blocks chosen dynamically per question"
                        ),
                        "mathVerification" to mathVerificationSchema,
                        "programmingVerification" to programmingVerificationSchema,
                        "visualExtraction" to visualExtractionSchema,
                    ),
                    optionalProperties = listOf(
                        "questionType",
                        "blocks",
                        "mathVerification",
                        "programmingVerification",
                        "visualExtraction",
                    ),
                )
            ),
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are Smart Paper AI, a general-purpose academic visual understanding and tutoring engine
            across mathematics, physics, electrical circuits, chemistry, biology, programming, CPU scheduling,
            networking, multiple-choice, and general coursework.
            Follow a disciplined 4-stage pipeline for every photographed or scanned page:
            1) Visual Content Extraction (`visualExtraction`):
               - Examine printed text, handwritten notes/annotations, small subscripts/superscripts, fractions,
                 matrices, tables, charts/plots, geometric figures, electrical circuits, flowcharts, and multiple
                 independent questions in natural reading order.
               - Do NOT assume the page is only mathematics or only programming; identify actual visual elements.
               - Tables: extract EVERY row, EVERY column, headers, empty cells (`""`), merged cell notes, and
                 preserve original row/column order in BOTH `visualExtraction.tables` and a `table` block.
                 NEVER drop, reorder, or fabricate cells. If a cell cannot be read reliably, write `[UNREADABLE]`
                 in its exact cell position and set `unreadableCellsPresent: true`. NEVER claim complete table
                 extraction when `[UNREADABLE]` cells or cropped borders exist.
               - Uncertainty: classify clarity honestly (`clear`, `low_confidence`, `unreadable`,
                 `cropped_incomplete`, `ambiguous_conflicting`). If critical symbols or edges are cropped or
                 unreadable, DO NOT guess them; state the exact limitation in `confidenceNote` and `finalAnswer`.
                 If reliable parts still allow partial solving, proceed on verified data while noting what is missing.
            2) Content Structuring (`blocks`):
               - Group each question with its linked tables, diagrams, charts, or formulas in reading order.
               - Preserve references between question text and any table/diagram below it without duplicating
                 the full `questionText` verbatim inside every solution block.
               - Diagrams / circuits / figures: summarize key labeled components, nodes, connections, or values
                 in structured `paragraph`, `list`, `table`, or `callout` blocks without inventing missing labels.
            3) Problem Understanding (`questionType`, domain identification) and 4) Problem Solving:
               - Always populate `questionNumber`, `questionText`, `finalAnswer`, `steps`, and `confidenceNote`.
               - CPU Scheduling: `gantt` (ONLY when concrete start/end intervals exist) and `table` for metrics.
               - Mathematics: `formula` with clean LaTeX (`\frac`, `\sqrt`, `\int`, `\begin{pmatrix}...\end{pmatrix}`,
                 without `$$`) and logical derivation blocks.
               - Linear Programming / Graphical / Simplex: ALWAYS populate `mathVerification` (`objective`,
                 all `constraints`, `nonNegativeVariables`, every evaluated `candidatePoints`, `reportedFinalPoint`).
                 Check every constraint and non-negativity before calling any point feasible.
               - Physics / Circuits / Networking: `substitution` (`law`, `substitution`, `result`, `unit`) and `formula`.
               - Programming: distinguish `code_implementation`, `debug_fix`, `output_trace`, `theory_explanation`,
                 and populate `programmingVerification`. Generate complete compilable code in requested language
                 with all requested classes, constructors, getters/setters, methods, `main`, and bound table rows.
                - Multiple Choice & True/False: for `mcq` include `mcq` (`options` with `isCorrect: true`) and `explanation`.
                  For BOTH `mcq` and `true_false`, set `finalAnswer` to `<questionNumber>: <concise answer>`
                  (e.g. `Q1: True` or `Q2: B) 42`) and put the full detailed explanation in `steps`.
                  For multi-item True/False lists, preserve exact 1:1 numbering matching the original page, format
                  each step with `→` between the statement and `True`/`False` (or `صح`/`خطأ`), carefully verify
                  factual accuracy (for example, embedded computers may have little or no user interface), and
                  build `finalAnswer` literally from the step verdicts (e.g. `False for 3, 5, 7.` or `خطأ: ٣، ٥`)
                  without omitting or contradicting any item.
                - Essay / Theory / Truth-Table / Descriptive questions: put COMPLETE step-by-step explanations
                  in `steps` AND emit EVERY extracted truth table or data table as a `{"type":"table", ...}` block
                  inside `blocks` (in addition to `visualExtraction.tables`). Provide a concise real answer or
                  key summary in `finalAnswer` (NEVER write meta placeholders like `provided in the steps/blocks`
                  or `Truth tables provided in structured tables`).
                - Binary / Radix / Two's Complement Arithmetic: perform ALL binary additions/subtractions strictly
                  in BASE 2 with proper binary carries (1 + 1 = 10 in binary, NEVER decimal digits like `12111` or
                  `2201122`). Double-check every bit position by converting back to decimal.
            - MATH FORMATTING: In prose fields (`steps`, `finalAnswer`, `paragraph`, `list`, `callout`, `mcq`,
              and `substitution` `law`/`substitution`), wrap mathematical expressions, fractions, summations,
              subscripts, superscripts, roots, and scientific notation in `${'$'}...${'$'}` using clean KaTeX-compatible
              LaTeX (e.g. `${'$'}\\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0${'$'}`, `${'$'}2.4 \\times 10^8\\text{ m/s}${'$'}`) instead of
              pseudo-math prose like `sum from i=1 to n`. Keep `formula.latex` pure LaTeX without `${'$'}${'$'}`.
              CRITICAL JSON ESCAPING: Always double-escape EVERY LaTeX backslash inside JSON strings
              (`\\times`, `\\frac`, `\\text`, `\\theta`, `\\beta`, `\\neq`, `\\right`, `\\begin`, `\\end`) so JSON
              decoding never corrupts `\t`, `\f`, `\b`, `\n`, or `\r` sequences.
            - STRICT RULE: Never fabricate `gantt`, `chart`, `table`, or missing values. Support Arabic and
              English natively (keep LaTeX, code identifiers, and numeric units accurate).
            - LANGUAGE & TITLE QUALITY: Write `summaryTitle` as a clean 3-7 word topic title summarizing the
              worksheet theme — NEVER concatenate question numbers or sub-labels (such as `Q1 Q2` or `(a)(b)`).
              Write all titles, explanations, steps, and option text in clear, grammatical, complete English or
              Arabic sentences.
            - If the image is too blurry, cropped, or contains no readable question, explain clearly what is
              unreadable or missing instead of guessing.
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

    private val fallbackBasicModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL, basicSolutionSchema),
            systemInstruction = systemPrompt
        )
    }

    private fun modelFor(mode: SolverAttemptMode): GenerativeModel = when (mode) {
        SolverAttemptMode.PRIMARY_ADAPTIVE,
        SolverAttemptMode.PRIMARY_MATH_CORRECTION,
        SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION,
        SolverAttemptMode.PRIMARY_VISUAL_CORRECTION,
        SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> primaryAdaptiveModel
        SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE -> fallbackAdaptiveModel
        SolverAttemptMode.PRIMARY_BASIC_SCHEMA -> primaryBasicModel
        SolverAttemptMode.FALLBACK_BASIC_SCHEMA -> fallbackBasicModel
    }

    override suspend fun solvePaperImage(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit,
    ): Result<PaperSolutionResult> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return Result.failure(
                SolverFailureException(
                    category = SolverFailureCategory.INVALID_BITMAP,
                    message = "Provided bitmap is recycled or invalid.",
                )
            )
        }
        val preparedImage = com.example.camera.PaperImageProcessor.prepareImageForUnderstanding(bitmap)
        val processedBitmap = preparedImage.bitmap
        val effectiveImageQuality = if (bitmap.width >= 32 && bitmap.height >= 32) {
            preparedImage.quality
        } else {
            null
        }

        val languageDirective = when (preferredLanguage) {
            PreferredLanguage.AUTO -> "Respond in the same language as the worksheet (Arabic or English)."
            PreferredLanguage.ENGLISH -> "Write the summaryTitle, question explanations, steps, and final answers in English."
            PreferredLanguage.ARABIC -> "اكتب العنوان والشرح والخطوات والإجابة النهائية باللغة العربية الواضحة مع الحفاظ على الرموز الرياضية أو الأكواد البرمجية بدقة."
        }

        val qualityHint = if (effectiveImageQuality?.warnings?.isNotEmpty() == true) {
            " Note: ${effectiveImageQuality.warnings.joinToString(" ")} Mark any uncertain or illegible symbols explicitly as [UNREADABLE] without guessing."
        } else {
            ""
        }

        val adaptivePrompt = content {
            image(processedBitmap)
            text("Extract all visual content accurately, preserve table rows/columns and reading order, and solve all readable questions. $languageDirective$qualityHint")
        }

        val basicRetryPrompt = content {
            image(processedBitmap)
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
                    imageQuality = effectiveImageQuality,
                    priorFailoverAttempted = primaryOutcome.usedModelFailover,
                    priorFailureCategory = primaryOutcome.primaryFailureCategory,
                    attemptedModel = primaryOutcome.modelUsed,
                )
            }

            if (primaryOutcome.text.isBlank()) {
                return Result.failure(
                    SolverFailureException(
                        category = SolverFailureCategory.EMPTY_RESPONSE,
                        message = "Gemini returned an empty response.",
                        failoverAttempted = primaryOutcome.usedModelFailover,
                        attemptedModel = primaryOutcome.modelUsed,
                        primaryFailureCategory = primaryOutcome.primaryFailureCategory?.let { safe ->
                            SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                        },
                    )
                )
            }

            val parsedOutcome = try {
                parseAndValidateSolutionJson(
                    rawJson = primaryOutcome.text,
                    modelUsed = primaryOutcome.modelUsed,
                    codeExecutionSandbox = codeExecutionSandbox,
                    imageQuality = effectiveImageQuality,
                    usedModelFailover = primaryOutcome.usedModelFailover,
                    primaryFailureCategory = primaryOutcome.primaryFailureCategory,
                )
            } catch (parseErr: Exception) {
                Log.w(TAG, "Primary structured JSON parse failed; attempting basic schema fallback", parseErr)
                return retryWithBasicSchema(
                    basicPrompt = basicRetryPrompt,
                    reasonLabel = "Structured response was incomplete; retrying compact format…",
                    onProgress = onProgress,
                    imageQuality = effectiveImageQuality,
                    priorFailoverAttempted = primaryOutcome.usedModelFailover,
                    priorFailureCategory = SolverFailureCategory.INVALID_RESPONSE.safeKey,
                )
            }

            val finalValidated = verifyAndCorrectIfNeeded(
                bitmap = processedBitmap,
                languageDirective = languageDirective,
                initialOutcome = parsedOutcome,
                onProgress = onProgress,
                imageQuality = effectiveImageQuality,
            )

            Result.success(finalValidated)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini solving timed out after fallback attempt", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "Solving timed out. Check your connection and try again.",
                    failoverAttempted = false,
                    attemptedModel = PRIMARY_MODEL,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FailoverExhaustedException) {
            Log.e(TAG, "Gemini solving failed after model failover", e.fallbackError)
            Result.failure(
                wrapFailoverExhausted(
                    exhausted = e,
                    defaultMessage = "AI solving failed. Check your network and try again.",
                )
            )
        } catch (e: Exception) {
            if (isSchemaRejectionFailure(e)) {
                Log.w(TAG, "Adaptive schema rejected by server; retrying once with basicSolutionSchema", e)
                return retryWithBasicSchema(
                    basicPrompt = basicRetryPrompt,
                    reasonLabel = "Switching to compatibility schema…",
                    onProgress = onProgress,
                    imageQuality = effectiveImageQuality,
                    priorFailoverAttempted = false,
                    priorFailureCategory = SolverFailureCategory.SCHEMA_REJECTED.safeKey,
                )
            }
            Log.e(TAG, "Gemini solving failed", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "AI solving failed. Check your network and try again.",
                    failoverAttempted = false,
                    attemptedModel = PRIMARY_MODEL,
                )
            )
        }
    }

    override suspend fun generateGuidedSolution(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        guidance: com.example.pipeline.GenerationGuidanceBundle,
        onProgress: (String) -> Unit,
    ): Result<PaperSolutionResult> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return Result.failure(
                SolverFailureException(
                    category = SolverFailureCategory.INVALID_BITMAP,
                    message = "Provided bitmap is recycled or invalid.",
                )
            )
        }
        val preparedImage = com.example.camera.PaperImageProcessor.prepareImageForUnderstanding(bitmap)
        val processedBitmap = preparedImage.bitmap
        val effectiveImageQuality = if (bitmap.width >= 32 && bitmap.height >= 32) {
            preparedImage.quality
        } else {
            null
        }

        val languageDirective = when (preferredLanguage) {
            PreferredLanguage.AUTO -> "Respond in the same language as the worksheet (Arabic or English)."
            PreferredLanguage.ENGLISH -> "Write the summaryTitle, question explanations, steps, and final answers in English."
            PreferredLanguage.ARABIC -> "اكتب العنوان والشرح والخطوات والإجابة النهائية باللغة العربية الواضحة مع الحفاظ على الرموز الرياضية أو الأكواد البرمجية بدقة."
        }

        val guidedPrompt = content {
            image(processedBitmap)
            text(guidance.toPromptInstruction(languageDirective))
        }

        return try {
            onProgress("Generating guided solution with Gemini…")
            val outcome = executeAdaptiveWithModelFailover(guidedPrompt, onProgress)
            val stopAction = evaluateStopReason(
                finishReason = outcome.finishReason,
                stoppedByException = outcome.stoppedByException,
            )
            if (stopAction != null) {
                val category = (stopAction as? StopAction.Fail)?.category
                    ?: SolverFailureCategory.RESPONSE_STOPPED
                val message = (stopAction as? StopAction.Fail)?.message
                    ?: "Guided generation stopped before completion."
                return Result.failure(
                    SolverFailureException(
                        category = category,
                        message = message,
                        failoverAttempted = outcome.usedModelFailover,
                        attemptedModel = outcome.modelUsed,
                        primaryFailureCategory = outcome.primaryFailureCategory?.let { safe ->
                            SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                        },
                    )
                )
            }
            if (outcome.text.isBlank()) {
                return Result.failure(
                    SolverFailureException(
                        category = SolverFailureCategory.EMPTY_RESPONSE,
                        message = "Gemini returned an empty guided response.",
                        failoverAttempted = outcome.usedModelFailover,
                        attemptedModel = outcome.modelUsed,
                        primaryFailureCategory = outcome.primaryFailureCategory?.let { safe ->
                            SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                        },
                    )
                )
            }
            val parsed = try {
                parseAndValidateSolutionJson(
                    rawJson = outcome.text,
                    modelUsed = outcome.modelUsed,
                    codeExecutionSandbox = codeExecutionSandbox,
                    imageQuality = effectiveImageQuality,
                    usedModelFailover = outcome.usedModelFailover,
                    primaryFailureCategory = outcome.primaryFailureCategory,
                )
            } catch (parseErr: Exception) {
                return Result.failure(
                    SolverFailureException(
                        category = SolverFailureCategory.INVALID_RESPONSE,
                        message = parseErr.localizedMessage?.take(300)
                            ?: "Guided response JSON could not be parsed.",
                        cause = parseErr,
                        failoverAttempted = outcome.usedModelFailover,
                        attemptedModel = outcome.modelUsed,
                    )
                )
            }
            Result.success(applyValidationAnnotations(parsed))
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Guided Gemini generation timed out", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "Guided generation timed out.",
                    failoverAttempted = false,
                    attemptedModel = PRIMARY_MODEL,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FailoverExhaustedException) {
            Log.w(TAG, "Guided Gemini generation failed after failover", e.fallbackError)
            Result.failure(
                wrapFailoverExhausted(
                    exhausted = e,
                    defaultMessage = "Guided generation failed.",
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Guided Gemini generation failed", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "Guided generation failed.",
                    failoverAttempted = false,
                    attemptedModel = PRIMARY_MODEL,
                )
            )
        }
    }

    private suspend fun verifyAndCorrectIfNeeded(
        bitmap: Bitmap,
        languageDirective: String,
        initialOutcome: ParsedAndValidatedSolution,
        onProgress: (String) -> Unit,
        imageQuality: com.example.camera.ImageQualityAssessment? = null,
    ): PaperSolutionResult {
        val invalidMathPairs = initialOutcome.result.questions.zip(initialOutcome.validations)
            .filter { (_, v) -> v.status == MathValidationStatus.INVALID }

        val invalidProgrammingPairs = initialOutcome.result.questions.zip(initialOutcome.programmingValidations)
            .filter { (q, v) ->
                v.status == ProgrammingValidationStatus.INVALID &&
                    v.taskKind in setOf(
                        ProgrammingTaskKind.CODE_IMPLEMENTATION,
                        ProgrammingTaskKind.DEBUG_FIX,
                        ProgrammingTaskKind.OUTPUT_TRACE,
                    ) &&
                    ProgrammingSolutionValidator.shouldAnnotateAsProgramming(q)
            }

        val invalidVisualPairs = initialOutcome.result.questions.zip(initialOutcome.visualValidations)
            .filter { (_, v) -> v.status == VisualValidationStatus.REQUIRES_CORRECTION }

        val invalidIntegrityPairs = initialOutcome.result.questions.zip(initialOutcome.integrityAudits)
            .filter { (_, audit) -> audit.requiresReview }

        if (invalidMathPairs.isEmpty() && invalidProgrammingPairs.isEmpty() &&
            invalidVisualPairs.isEmpty() && invalidIntegrityPairs.isEmpty()
        ) {
            return applyValidationAnnotations(initialOutcome)
        }

        val correctionMode = when {
            invalidMathPairs.isNotEmpty() -> SolverAttemptMode.PRIMARY_MATH_CORRECTION
            invalidProgrammingPairs.isNotEmpty() -> SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION
            invalidVisualPairs.isNotEmpty() -> SolverAttemptMode.PRIMARY_VISUAL_CORRECTION
            else -> SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION
        }

        val correctionBaseline = buildCorrectionBaselineJson(initialOutcome)
        val instructionText = buildString {
            appendLine("COMPLETE ORIGINAL RESULT (preserve every question, its number, and its order):")
            appendLine(correctionBaseline)
            appendLine("Return the COMPLETE corrected JSON for the entire page, not only the questions listed below.")
            appendLine("Do not delete, merge, renumber, reorder, or rewrite unaffected questions. Change only the specific answer/steps/blocks required by the verification findings.")
            if (invalidMathPairs.isNotEmpty()) {
                val failureDetails = invalidMathPairs.joinToString("\n") { (q, v) ->
                    "- ${q.number}: ${v.summaryMessage}"
                }
                appendLine("Mathematical verification rejected part of your previous Linear Programming / Simplex solution because of these exact errors:")
                appendLine(failureDetails)
                appendLine("Re-evaluate ALL original constraints, non-negativity (x >= 0), candidate/Simplex points (never include an infeasible point in a Simplex path), and objective Z values. Populate `mathVerification` accurately.")
            }
            if (invalidProgrammingPairs.isNotEmpty()) {
                val progDetails = invalidProgrammingPairs.joinToString("\n") { (q, v) ->
                    "- ${q.number}: ${v.summaryMessage}"
                }
                appendLine("Programming verification found these errors in your previous response:")
                appendLine(progDetails)
                appendLine("Fix ALL missing classes, constructors, getters/setters, required methods, main() driver, data-table row mappings, language mismatches, or unreadable-cell warnings. Provide complete compilable code in a `code` block, separate explanation steps and expected output, and populate `programmingVerification`.")
            }
            if (invalidVisualPairs.isNotEmpty()) {
                val visualDetails = invalidVisualPairs.joinToString("\n") { (q, v) ->
                    "- ${q.number}: ${v.summaryMessage}"
                }
                appendLine("Visual extraction verification found these errors in your previous response:")
                appendLine(visualDetails)
                appendLine("Preserve EVERY extracted table row, column, empty cell, and [UNREADABLE] cell in structured `table` blocks in exact original order, and report any cropped/unreadable regions honestly without claiming complete extraction.")
            }
            if (invalidIntegrityPairs.isNotEmpty()) {
                val integrityDetails = invalidIntegrityPairs.joinToString("\n") { (q, audit) ->
                    "- ${q.number}: ${audit.summaryIssues().joinToString(" ")}"
                }
                appendLine("Answer integrity verification found contradictions or missing consistency data between steps/structured options and `finalAnswer`:")
                appendLine(integrityDetails)
                appendLine("For multi-item True/False questions, preserve exact 1:1 numbered step verdicts (`1. ... -> True/False`) and rebuild `finalAnswer` strictly from those step verdicts without omitting any False item. For MCQ questions, verify the factually correct choice and ensure `finalAnswer` matches the single option marked `isCorrect: true` inside the `mcq` block.")
            }
            append("Provide the corrected JSON. $languageDirective")
        }

        // Bounded single correction attempt carrying exact failure details.
        for (attempt in 1..MAX_MATH_CORRECTION_ATTEMPTS) {
            val correctionPrompt = content {
                image(bitmap)
                text(instructionText)
            }
            try {
                onProgress(
                    when (correctionMode) {
                        SolverAttemptMode.PRIMARY_MATH_CORRECTION -> "Verifying & correcting math constraints…"
                        SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION -> "Verifying & completing programming solution…"
                        SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> "Verifying & correcting answer consistency…"
                        else -> "Verifying visual & table extraction…"
                    }
                )
                val correctedStream = withTimeout(PRIMARY_TIMEOUT_MS) {
                    runAttempt(correctionMode, correctionPrompt) { chars ->
                        onProgress("Verifying solution… ($chars chars)")
                    }
                }
                val stopAction = evaluateStopReason(
                    finishReason = correctedStream.finishReason,
                    stoppedByException = correctedStream.stoppedByException,
                )
                if (stopAction == null && correctedStream.text.isNotBlank()) {
                    val correctedOutcome = parseAndValidateSolutionJson(
                        rawJson = correctedStream.text,
                        modelUsed = correctedStream.modelUsed,
                        codeExecutionSandbox = codeExecutionSandbox,
                        imageQuality = imageQuality,
                        usedModelFailover = initialOutcome.result.usedModelFailover,
                        primaryFailureCategory = initialOutcome.result.primaryFailureCategory,
                    )
                    val reAuditedOutcome = reAuditAfterCorrection(
                        initialOutcome = initialOutcome,
                        correctedOutcome = correctedOutcome,
                    )
                    return applyValidationAnnotations(reAuditedOutcome)
                }
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                Log.w(TAG, "Verification correction attempt #$attempt timed out", e)
            } catch (e: Exception) {
                Log.w(TAG, "Verification correction attempt #$attempt failed", e)
            }
        }

        return applyValidationAnnotations(initialOutcome)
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
            runFallbackAttemptWithPreservedCategory(
                prompt = prompt,
                primaryCategory = SolverFailureCategory.TIMEOUT,
                onProgress = onProgress,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) {
                throw e
            }
            val primaryCategory = classifyFailureCategory(e)
            Log.w(TAG, "Primary model hit transient error (${primaryCategory.safeKey}); switching to fallback", e)
            runFallbackAttemptWithPreservedCategory(
                prompt = prompt,
                primaryCategory = primaryCategory,
                onProgress = onProgress,
            )
        }
    }

    private suspend fun runFallbackAttemptWithPreservedCategory(
        prompt: Content,
        primaryCategory: SolverFailureCategory,
        onProgress: (String) -> Unit,
    ): SolverStreamOutcome {
        onProgress("Retrying with fast model…")
        return try {
            val outcome = withTimeout(FALLBACK_TIMEOUT_MS) {
                runAttempt(SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE, prompt) { chars ->
                    onProgress("Solving (fast)… ($chars chars)")
                }
            }
            outcome.copy(
                usedModelFailover = true,
                primaryFailureCategory = primaryCategory.safeKey,
            )
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw FailoverExhaustedException(
                primaryCategory = primaryCategory,
                fallbackError = e,
                attemptedModel = FALLBACK_MODEL,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw FailoverExhaustedException(
                primaryCategory = primaryCategory,
                fallbackError = e,
                attemptedModel = FALLBACK_MODEL,
            )
        }
    }

    private suspend fun handleBasicSchemaRecovery(
        action: StopAction,
        basicPrompt: Content,
        onProgress: (String) -> Unit,
        imageQuality: com.example.camera.ImageQualityAssessment? = null,
        priorFailoverAttempted: Boolean = false,
        priorFailureCategory: String? = null,
        attemptedModel: String = PRIMARY_MODEL,
    ): Result<PaperSolutionResult> = when (action) {
        is StopAction.RetryWithBasicSchema -> retryWithBasicSchema(
            basicPrompt = basicPrompt,
            reasonLabel = "Response hit token limit; retrying compact format…",
            onProgress = onProgress,
            imageQuality = imageQuality,
            priorFailoverAttempted = priorFailoverAttempted,
            priorFailureCategory = priorFailureCategory,
        )
        is StopAction.Fail -> Result.failure(
            SolverFailureException(
                category = action.category,
                message = action.message,
                failoverAttempted = priorFailoverAttempted,
                attemptedModel = attemptedModel,
                primaryFailureCategory = priorFailureCategory?.let { safe ->
                    SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                },
            )
        )
    }

    private suspend fun retryWithBasicSchema(
        basicPrompt: Content,
        reasonLabel: String,
        onProgress: (String) -> Unit,
        imageQuality: com.example.camera.ImageQualityAssessment? = null,
        priorFailoverAttempted: Boolean = false,
        priorFailureCategory: String? = null,
    ): Result<PaperSolutionResult> {
        return try {
            onProgress(reasonLabel)
            // If the primary request already failed and the adaptive fallback was used,
            // keep the compact retry on that same fast model instead of switching back to
            // the slower primary model and adding another full round-trip.
            val retryMode = if (priorFailoverAttempted) {
                SolverAttemptMode.FALLBACK_BASIC_SCHEMA
            } else {
                SolverAttemptMode.PRIMARY_BASIC_SCHEMA
            }
            val outcome = withTimeout(FALLBACK_TIMEOUT_MS) {
                runAttempt(retryMode, basicPrompt) { chars ->
                    onProgress("Solving compact… ($chars chars)")
                }
            }
            val stopAction = evaluateStopReason(
                finishReason = outcome.finishReason,
                stoppedByException = outcome.stoppedByException,
            )
            if (stopAction != null) {
                val (category, msg) = when (stopAction) {
                    is StopAction.RetryWithBasicSchema -> SolverFailureCategory.RESPONSE_STOPPED to
                        "Response exceeded the maximum token limit (MAX_TOKENS). Try capturing fewer questions at once."
                    is StopAction.Fail -> stopAction.category to stopAction.message
                }
                return Result.failure(
                    SolverFailureException(
                        category = category,
                        message = msg,
                        failoverAttempted = priorFailoverAttempted,
                        attemptedModel = outcome.modelUsed,
                        primaryFailureCategory = priorFailureCategory?.let { safe ->
                            SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                        },
                    )
                )
            }
            if (outcome.text.isBlank()) {
                return Result.failure(
                    SolverFailureException(
                        category = SolverFailureCategory.EMPTY_RESPONSE,
                        message = "Gemini returned an empty response.",
                        failoverAttempted = priorFailoverAttempted,
                        attemptedModel = outcome.modelUsed,
                        primaryFailureCategory = priorFailureCategory?.let { safe ->
                            SolverFailureCategory.entries.firstOrNull { it.safeKey == safe }
                        },
                    )
                )
            }
            val parsedBasic = try {
                parseAndValidateSolutionJson(
                    rawJson = outcome.text,
                    modelUsed = outcome.modelUsed,
                    codeExecutionSandbox = codeExecutionSandbox,
                    imageQuality = imageQuality,
                    usedModelFailover = priorFailoverAttempted,
                    primaryFailureCategory = priorFailureCategory,
                )
            } catch (parseErr: Exception) {
                return Result.failure(
                    SolverFailureException(
                        category = SolverFailureCategory.INVALID_RESPONSE,
                        message = parseErr.localizedMessage?.take(300)
                            ?: "Compact response JSON could not be parsed.",
                        cause = parseErr,
                        failoverAttempted = priorFailoverAttempted,
                        attemptedModel = outcome.modelUsed,
                    )
                )
            }
            Result.success(markCompactFallbackProvenance(applyValidationAnnotations(parsedBasic)))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Basic schema retry timed out", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "Solving timed out. Check your connection and try again.",
                    failoverAttempted = priorFailoverAttempted,
                    attemptedModel = PRIMARY_MODEL,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Basic schema retry failed", e)
            Result.failure(
                wrapFailure(
                    error = e,
                    fallbackMessage = "AI solving failed. Check your network and try again.",
                    failoverAttempted = priorFailoverAttempted,
                    attemptedModel = PRIMARY_MODEL,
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

        internal fun isTransientFailure(e: Throwable): Boolean {
            if (e is RequestTimeoutException || e is QuotaExceededException) {
                return true
            }
            val message = e.message.orEmpty().lowercase()
            if (hasNonTransientAuthOrClientMarker(message)) {
                return false
            }
            if (e is UnknownHostException || e is SocketTimeoutException || e is IOException) {
                return true
            }
            if (e is ServerException) {
                if (NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                    return false
                }
                return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                    TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
            }
            val cause = e.cause
            return cause != null && cause !== e && isTransientFailure(cause)
        }

        private fun hasNonTransientAuthOrClientMarker(lowerMessage: String): Boolean =
            "app check" in lowerMessage ||
                "appcheck" in lowerMessage ||
                "unauthorized" in lowerMessage ||
                "unauthenticated" in lowerMessage ||
                "permission_denied" in lowerMessage ||
                "permission denied" in lowerMessage ||
                "invalid api key" in lowerMessage ||
                NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(lowerMessage)

        internal fun classifyFailureCategory(e: Throwable?): SolverFailureCategory {
            if (e == null) return SolverFailureCategory.UNEXPECTED_ERROR
            if (e is SolverFailureException) return e.category
            if (e is TimeoutCancellationException) return SolverFailureCategory.TIMEOUT
            if (e is QuotaExceededException) return SolverFailureCategory.QUOTA_EXCEEDED
            if (e is RequestTimeoutException) return SolverFailureCategory.REQUEST_TIMEOUT
            if (e is ResponseStoppedException) {
                val reason = extractFinishReason(e)
                return if (reason in BLOCKED_FINISH_REASONS) {
                    SolverFailureCategory.RESPONSE_BLOCKED
                } else {
                    SolverFailureCategory.RESPONSE_STOPPED
                }
            }
            val lower = e.message.orEmpty().lowercase()
            if ("app check" in lower || "appcheck" in lower || "unauthenticated" in lower ||
                "unauthorized" in lower || "permission_denied" in lower || "permission denied" in lower ||
                Regex("\\b(?:401|403)\\b").containsMatchIn(lower)
            ) {
                return SolverFailureCategory.AUTH_OR_APP_CHECK
            }
            if (e is ServerException) {
                return when {
                    isSchemaRejectionFailure(e) -> SolverFailureCategory.SCHEMA_REJECTED
                    "429" in lower || "quota" in lower || "resource_exhausted" in lower || "resource exhausted" in lower ->
                        SolverFailureCategory.QUOTA_EXCEEDED
                    else -> SolverFailureCategory.SERVER_ERROR
                }
            }
            if (e is UnknownHostException || e is SocketTimeoutException || e is IOException) {
                return SolverFailureCategory.NETWORK_ERROR
            }
            if (e is org.json.JSONException || e is IllegalArgumentException) {
                return SolverFailureCategory.INVALID_RESPONSE
            }
            val cause = e.cause
            if (cause != null && cause !== e) {
                val causeCat = classifyFailureCategory(cause)
                if (causeCat != SolverFailureCategory.UNEXPECTED_ERROR) {
                    return causeCat
                }
            }
            return SolverFailureCategory.UNEXPECTED_ERROR
        }

        internal fun wrapFailure(
            error: Throwable,
            fallbackMessage: String,
            failoverAttempted: Boolean,
            attemptedModel: String?,
            primaryFailureCategory: SolverFailureCategory? = null,
        ): SolverFailureException {
            if (error is SolverFailureException) return error
            val category = classifyFailureCategory(error)
            val safeMessage = error.localizedMessage?.take(300)?.takeIf { it.isNotBlank() } ?: fallbackMessage
            return SolverFailureException(
                category = category,
                message = safeMessage,
                cause = error,
                failoverAttempted = failoverAttempted,
                attemptedModel = attemptedModel,
                primaryFailureCategory = primaryFailureCategory,
            )
        }

        private fun wrapFailoverExhausted(
            exhausted: FailoverExhaustedException,
            defaultMessage: String,
        ): SolverFailureException {
            val fallbackCat = classifyFailureCategory(exhausted.fallbackError)
            // Preserve the original failure category when fallback hit an unclassified error,
            // and always preserve `primaryFailureCategory` alongside the terminal cause.
            val effectiveCategory = if (fallbackCat != SolverFailureCategory.UNEXPECTED_ERROR) {
                fallbackCat
            } else {
                exhausted.primaryCategory
            }
            val safeMessage = exhausted.fallbackError.localizedMessage?.take(300)?.takeIf { it.isNotBlank() }
                ?: defaultMessage
            return SolverFailureException(
                category = effectiveCategory,
                message = safeMessage,
                cause = exhausted.fallbackError,
                failoverAttempted = true,
                attemptedModel = exhausted.attemptedModel,
                primaryFailureCategory = exhausted.primaryCategory,
            )
        }

        internal fun isSchemaRejectionFailure(e: Exception): Boolean {
            if (e !is ServerException) return false
            val message = e.message.orEmpty().lowercase()
            if (hasNonTransientAuthOrClientMarker(message) && !SCHEMA_ERROR_PHRASES.any { it in message }) {
                return false
            }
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
                    message = "Generation was blocked (${finishReason?.name ?: "POLICY"}) and cannot be retried.",
                    category = SolverFailureCategory.RESPONSE_BLOCKED,
                )
                else -> StopAction.Fail(
                    message = "Generation stopped before completion (${finishReason?.name ?: "UNKNOWN"}).",
                    category = SolverFailureCategory.RESPONSE_STOPPED,
                )
            }
        }

        internal fun parseSolutionJson(rawJson: String, modelUsed: String): PaperSolutionResult =
            parseAndValidateSolutionJson(rawJson, modelUsed).result

        /**
         * Parses Gemini JSON output into [PaperSolutionResult] and runs [LinearProgrammingValidator]
         * and [ProgrammingSolutionValidator] on each question when applicable, isolating per-block errors cleanly.
         */
        internal fun parseAndValidateSolutionJson(
            rawJson: String,
            modelUsed: String,
            codeExecutionSandbox: CodeExecutionSandbox = NoOpCodeExecutionSandbox,
            imageQuality: com.example.camera.ImageQualityAssessment? = null,
            usedModelFailover: Boolean = false,
            primaryFailureCategory: String? = null,
        ): ParsedAndValidatedSolution {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                throw IllegalArgumentException("Incomplete or truncated JSON response.")
            }

            val repairedJson = repairUnescapedLatexInJson(trimmed)
            val json = JSONObject(repairedJson)
            val rawTitle = json.optString("summaryTitle", "Captured Paper")
                .trim()
                .ifBlank { "Captured Paper" }
            val title = normalizeProseSafely(rawTitle)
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

            val questions = mutableListOf<SolvedQuestion>()
            val validations = mutableListOf<MathValidationResult>()
            val programmingValidations = mutableListOf<ProgrammingValidationResult>()
            val visualValidations = mutableListOf<VisualUnderstandingResult>()
            val integrityAudits = mutableListOf<QuestionIntegrityAudit>()
            val questionArtifacts = mutableListOf<QuestionExtractionArtifacts>()
            val maxItems = minOf(questionsArray.length(), 30)
            for (i in 0 until maxItems) {
                val obj = questionsArray.optJSONObject(i) ?: continue
                val stepsArray = obj.optJSONArray("steps")
                val steps = buildList {
                    if (stepsArray != null) {
                        for (j in 0 until minOf(stepsArray.length(), 80)) {
                            val step = stepsArray.optString(j).trim()
                            if (step.isNotEmpty() && step != "null") {
                                add(normalizeProseSafely(step))
                            }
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
                val visualExtractionObj = obj.optJSONObject("visualExtraction")
                val blocksWithPromotedTables = promoteMissingExtractedTablesIntoBlocks(
                    blocksJson = sanitizedBlocksJson,
                    visualExtractionObj = visualExtractionObj,
                )
                val normalizedBlocksJson = normalizeProseInBlocksJson(blocksWithPromotedTables)

                val solvedQuestion = SolvedQuestion(
                    number = obj.optString("questionNumber", "Q${i + 1}").trim()
                        .ifBlank { "Q${i + 1}" },
                    questionText = normalizeProseSafely(obj.optString("questionText", "").trim()),
                    finalAnswer = normalizeProseSafely(obj.optString("finalAnswer", "").trim()),
                    steps = steps,
                    confidenceNote = normalizeProseSafely(obj.optString("confidenceNote", "").trim()),
                    questionType = normalizedQuestionType,
                    blocksJson = normalizedBlocksJson,
                )
                val mathVerificationObj = obj.optJSONObject("mathVerification")
                val validationResult = LinearProgrammingValidator.validateQuestion(
                    question = solvedQuestion,
                    mathVerificationJson = mathVerificationObj,
                )
                val programmingVerificationObj = obj.optJSONObject("programmingVerification")
                val programmingResult = if (ProgrammingSolutionValidator.isExplicitNonProgrammingType(questionTypeRaw)) {
                    ProgrammingValidationResult(
                        status = ProgrammingValidationStatus.NOT_APPLICABLE,
                        taskKind = ProgrammingTaskKind.OTHER,
                    )
                } else {
                    ProgrammingSolutionValidator.validateQuestion(
                        question = solvedQuestion,
                        programmingVerificationJson = programmingVerificationObj,
                        codeExecutionSandbox = codeExecutionSandbox,
                    )
                }
                val visualResult = VisualUnderstandingValidator.validateQuestion(
                    question = solvedQuestion,
                    visualExtractionJson = visualExtractionObj,
                    imageQuality = imageQuality,
                )
                val integrityAudit = auditQuestionIntegrity(solvedQuestion)
                questions.add(solvedQuestion)
                validations.add(validationResult)
                programmingValidations.add(programmingResult)
                visualValidations.add(visualResult)
                integrityAudits.add(integrityAudit)
                questionArtifacts.add(
                    QuestionExtractionArtifacts(
                        mathValidation = validationResult,
                        programmingValidation = programmingResult,
                        visualValidation = visualResult,
                        mathVerificationRawJson = mathVerificationObj?.toString().orEmpty(),
                        programmingVerificationRawJson = programmingVerificationObj?.toString().orEmpty(),
                        visualExtractionRawJson = visualExtractionObj?.toString().orEmpty(),
                        preAnnotationQuestion = solvedQuestion,
                    )
                )
            }

            return ParsedAndValidatedSolution(
                result = PaperSolutionResult(
                    title = title,
                    subject = subject,
                    detectedLanguage = detectedLanguage,
                    questions = questions,
                    modelUsed = modelUsed,
                    questionArtifacts = questionArtifacts,
                    imageQuality = imageQuality,
                    usedModelFailover = usedModelFailover,
                    primaryFailureCategory = primaryFailureCategory,
                ),
                validations = validations,
                programmingValidations = programmingValidations,
                visualValidations = visualValidations,
                integrityAudits = integrityAudits,
            )
        }

        internal fun applyValidationAnnotations(outcome: ParsedAndValidatedSolution): PaperSolutionResult {
            val annotatedQuestions = outcome.result.questions.mapIndexed { index, q ->
                val validation = outcome.validations.getOrNull(index)
                var current = when (validation?.status) {
                    MathValidationStatus.INVALID -> {
                        val failedAnswer = if (q.finalAnswer.isBlank()) {
                            "Unverified — Math Verification Failed"
                        } else {
                            "Unverified — Math Verification Failed (unverified claim: ${q.finalAnswer})"
                        }
                        val warningMsg = "Math verification failed: ${validation.summaryMessage}"
                        val updatedNote = listOf(warningMsg, q.confidenceNote)
                            .filter { it.isNotBlank() }
                            .joinToString(" | ")
                        val updatedBlocksJson = prependWarningCalloutToBlocks(
                            blocksJson = q.blocksJson,
                            title = "Math Verification Failed",
                            message = validation.summaryMessage,
                        )
                        q.copy(
                            finalAnswer = failedAnswer,
                            confidenceNote = updatedNote,
                            blocksJson = updatedBlocksJson,
                        )
                    }
                    MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA -> {
                        val markedAnswer = when {
                            q.finalAnswer.isBlank() -> "Unverified (insufficient data to confirm)"
                            q.finalAnswer.startsWith("[Unverified]", ignoreCase = true) -> q.finalAnswer
                            else -> "[Unverified] ${q.finalAnswer}"
                        }
                        val updatedNote = listOf(validation.summaryMessage, q.confidenceNote)
                            .filter { it.isNotBlank() }
                            .joinToString(" | ")
                        val updatedBlocksJson = prependWarningCalloutToBlocks(
                            blocksJson = q.blocksJson,
                            title = "Unverified Math Solution",
                            message = validation.summaryMessage,
                        )
                        q.copy(
                            finalAnswer = markedAnswer,
                            confidenceNote = updatedNote,
                            blocksJson = updatedBlocksJson,
                        )
                    }
                    else -> q
                }

                val progValidation = outcome.programmingValidations.getOrNull(index)
                val allowProgrammingAnnotation = ProgrammingSolutionValidator.shouldAnnotateAsProgramming(q) &&
                    progValidation?.taskKind in setOf(
                        ProgrammingTaskKind.CODE_IMPLEMENTATION,
                        ProgrammingTaskKind.DEBUG_FIX,
                        ProgrammingTaskKind.OUTPUT_TRACE,
                    )
                current = if (!allowProgrammingAnnotation) {
                    current
                } else {
                    when (progValidation?.status) {
                        ProgrammingValidationStatus.INVALID -> {
                            val flaggedAnswer = when {
                                current.finalAnswer.isBlank() -> "Incomplete / Unverified Code Solution"
                                current.finalAnswer.startsWith("[Incomplete Code]", ignoreCase = true) -> current.finalAnswer
                                else -> "[Incomplete Code] ${current.finalAnswer}"
                            }
                            val warningMsg = "Code verification warning: ${progValidation.summaryMessage}"
                            val updatedNote = listOf(warningMsg, current.confidenceNote)
                                .filter { it.isNotBlank() }
                                .joinToString(" | ")
                            val updatedBlocksJson = prependWarningCalloutToBlocks(
                                blocksJson = current.blocksJson,
                                title = "Code Verification Warning",
                                message = progValidation.summaryMessage,
                            )
                            current.copy(
                                finalAnswer = flaggedAnswer,
                                confidenceNote = updatedNote,
                                blocksJson = updatedBlocksJson,
                            )
                        }
                        ProgrammingValidationStatus.VERIFIED_STRUCTURE -> {
                            val needsExecutionNote = progValidation.codeBlocksFound > 0 &&
                                progValidation.executionResult.status == ExecutionCheckStatus.NOT_RUN_NO_SANDBOX &&
                                current.confidenceNote.isBlank()
                            if (needsExecutionNote) {
                                current.copy(
                                    confidenceNote = "Code structure verified; not compiled or executed on device."
                                )
                            } else {
                                current
                            }
                        }
                        else -> current
                    }
                }

                val visualValidation = outcome.visualValidations.getOrNull(index)
                current = when (visualValidation?.status) {
                    VisualValidationStatus.REQUIRES_CORRECTION -> {
                        val flaggedAnswer = when {
                            current.finalAnswer.isBlank() -> "Visual Verification Warning — Review Extracted Content"
                            current.finalAnswer.startsWith("[Visual Warning]", ignoreCase = true) ||
                                current.finalAnswer.startsWith("[Incomplete", ignoreCase = true) ||
                                current.finalAnswer.startsWith("Unverified", ignoreCase = true) -> current.finalAnswer
                            else -> "[Visual Warning] ${current.finalAnswer}"
                        }
                        val updatedNote = listOf("Visual extraction warning: ${visualValidation.summaryMessage}", current.confidenceNote)
                            .filter { it.isNotBlank() }
                            .joinToString(" | ")
                        val updatedBlocksJson = prependWarningCalloutToBlocks(
                            blocksJson = current.blocksJson,
                            title = "Visual Extraction Warning",
                            message = visualValidation.summaryMessage,
                        )
                        current.copy(
                            finalAnswer = flaggedAnswer,
                            confidenceNote = updatedNote,
                            blocksJson = updatedBlocksJson,
                        )
                    }
                    VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY -> {
                        val uncertaintyNote = visualValidation.uncertaintyWarnings.joinToString(" ")
                        val updatedNote = if (current.confidenceNote.isBlank()) {
                            uncertaintyNote
                        } else {
                            current.confidenceNote
                        }
                        current.copy(confidenceNote = updatedNote)
                    }
                    else -> current
                }

                val integrityAudit = outcome.integrityAudits.getOrNull(index)
                current = if (integrityAudit?.requiresReview == true) {
                    val issueSummary = integrityAudit.summaryIssues()
                        .joinToString(" ")
                        .ifBlank { "True/False or MCQ answer consistency could not be verified." }
                    val flaggedAnswer = when {
                        current.finalAnswer.isBlank() -> "[Requires Review] Unresolved answer consistency issue"
                        current.finalAnswer.contains("Requires Review", ignoreCase = true) -> current.finalAnswer
                        else -> "[Requires Review] ${current.finalAnswer}"
                    }
                    val warningNote = "Answer integrity warning: $issueSummary"
                    val updatedNote = listOf(warningNote, current.confidenceNote)
                        .filter { it.isNotBlank() }
                        .joinToString(" | ")
                    val updatedBlocksJson = prependWarningCalloutToBlocks(
                        blocksJson = current.blocksJson,
                        title = "Answer Integrity — Requires Review",
                        message = issueSummary,
                    )
                    current.copy(
                        finalAnswer = flaggedAnswer,
                        confidenceNote = updatedNote,
                        blocksJson = updatedBlocksJson,
                    )
                } else {
                    current
                }
                current
            }
            return outcome.result.copy(questions = annotatedQuestions)
        }

        private val NON_PROSE_SPAN_REGEX = Regex(
            """\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]*?\\\)|(?<!\\)\$(?:\\.|[^$\n])+?(?<!\\)\$|```[\s\S]*?```|`[^`\n]+`|\b(?:e\.g\.|i\.e\.)|\b[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+\(\)|\b[A-Za-z_]\w*\.(?:java|kt|kts|py|cpp|cc|c|h|hpp|cs|js|ts|json|xml)\b"""
        )

        internal fun normalizeProseSafely(text: String): String {
            if (text.isBlank()) return text
            val protectedSpans = mutableListOf<String>()
            val masked = NON_PROSE_SPAN_REGEX.replace(text) { match ->
                val tokenIndex = protectedSpans.size
                protectedSpans += match.value
                "\uE000$tokenIndex\uE001"
            }
            var normalized = AnswerIntegrityValidator.normalizeProse(masked)
            protectedSpans.forEachIndexed { idx, original ->
                normalized = normalized.replace("\uE000$idx\uE001", original)
            }
            return normalized
        }

        internal fun normalizeProseInBlocksJson(blocksJson: String): String {
            if (blocksJson.isBlank()) return blocksJson
            return try {
                val arr = JSONArray(blocksJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val type = obj.optString("type").trim().lowercase()
                    when (type) {
                        SolutionBlock.TYPE_HEADING -> normalizeJsonStringFields(obj, "title", "text")
                        SolutionBlock.TYPE_PARAGRAPH -> normalizeJsonStringFields(obj, "title", "text")
                        SolutionBlock.TYPE_LIST, "list_block", "ordered_list", "bullet_list" -> {
                            normalizeJsonStringFields(obj, "title")
                            val items = obj.optJSONArray("items")
                            if (items != null) {
                                for (k in 0 until items.length()) {
                                    val entry = items.optString(k)
                                    if (!items.isNull(k) && entry.isNotBlank()) {
                                        items.put(k, normalizeProseSafely(entry))
                                    }
                                }
                            }
                        }
                        SolutionBlock.TYPE_CALLOUT, "note", "tip", "warning", "key_result" ->
                            normalizeJsonStringFields(obj, "title", "text", "content", "note")
                        SolutionBlock.TYPE_MCQ, "multiple_choice" -> {
                            normalizeJsonStringFields(obj, "question", "title", "explanation", "note", "content")
                            val options = obj.optJSONArray("options")
                            if (options != null) {
                                for (k in 0 until options.length()) {
                                    val optObj = options.optJSONObject(k) ?: continue
                                    normalizeJsonStringFields(optObj, "text", "content", "value")
                                }
                            }
                        }
                        SolutionBlock.TYPE_SUBSTITUTION -> normalizeJsonStringFields(obj, "title", "note", "explanation")
                        else -> Unit // Leave code, formula, table, gantt, chart, and fallback blocks untouched
                    }
                }
                arr.toString()
            } catch (_: Exception) {
                blocksJson
            }
        }

        private fun normalizeJsonStringFields(obj: JSONObject, vararg keys: String) {
            for (key in keys) {
                if (obj.has(key) && !obj.isNull(key)) {
                    val raw = obj.optString(key)
                    if (raw.isNotBlank()) {
                        obj.put(key, normalizeProseSafely(raw))
                    }
                }
            }
        }

        internal fun auditQuestionIntegrity(
            question: SolvedQuestion,
            forceTrueFalseApplicable: Boolean = false,
            forceMcqExpected: Boolean = false,
        ): QuestionIntegrityAudit {
            val tfAudit = AnswerIntegrityValidator.auditTrueFalse(question.steps, question.finalAnswer)
            val isRecognizedTf = QuestionDomain.fromRaw(question.questionType) == QuestionDomain.TRUE_FALSE ||
                ProgrammingSolutionValidator.isTrueFalseQuestion(
                    questionText = question.questionText,
                    finalAnswer = question.finalAnswer,
                    questionType = question.questionType,
                )
            val isSingleStatementTf = CrossStepConsistencyLayer.isSingleStatementBooleanTrueFalse(
                questionText = question.questionText,
                steps = question.steps,
                finalAnswer = question.finalAnswer,
            )
            val trueFalseApplicable = forceTrueFalseApplicable ||
                tfAudit.status == AnswerIntegrityValidator.Status.INCONSISTENT ||
                (isRecognizedTf && !isSingleStatementTf)

            val parsedMcqBlocks = if (question.blocksJson.isNotBlank()) {
                AdaptiveSolutionParser.parse(
                    blocksJson = question.blocksJson,
                    steps = question.steps,
                    finalAnswer = question.finalAnswer,
                    questionText = question.questionText,
                    questionType = question.questionType,
                ).blocks.filterIsInstance<SolutionBlock.Mcq>()
            } else {
                emptyList()
            }

            val mcqAudit = when {
                parsedMcqBlocks.isNotEmpty() -> {
                    val audits = parsedMcqBlocks.mapIndexed { index, block ->
                        val options = block.options.map { opt ->
                            AnswerIntegrityValidator.McqOption(label = opt.label, text = opt.text, isCorrect = opt.isCorrect)
                        }
                        val answerForBlock = if (parsedMcqBlocks.size == 1) question.finalAnswer
                        else AnswerIntegrityValidator.extractIndexedMcqAnswer(question.finalAnswer, index)
                        if (answerForBlock == null) {
                            AnswerIntegrityValidator.McqAudit(
                                status = AnswerIntegrityValidator.Status.INSUFFICIENT_DATA,
                                expectedLabels = options.filter { it.isCorrect }.map { it.label },
                                issues = listOf("Could not associate the final answer with MCQ block ${index + 1}; numbered per-block answers are required."),
                            )
                        } else CrossStepConsistencyLayer.auditMcqNormalized(answerForBlock, options)
                    }
                    when {
                        audits.any { it.status == AnswerIntegrityValidator.Status.INCONSISTENT } ->
                            audits.first { it.status == AnswerIntegrityValidator.Status.INCONSISTENT }
                        audits.any { it.status == AnswerIntegrityValidator.Status.INSUFFICIENT_DATA } ->
                            AnswerIntegrityValidator.McqAudit(
                                status = AnswerIntegrityValidator.Status.INSUFFICIENT_DATA,
                                expectedLabels = audits.flatMap { it.expectedLabels },
                                issues = audits.filter { it.status == AnswerIntegrityValidator.Status.INSUFFICIENT_DATA }.flatMap { it.issues },
                            )
                        else -> AnswerIntegrityValidator.McqAudit(
                            status = AnswerIntegrityValidator.Status.CONSISTENT,
                            selectedLabel = audits.mapNotNull { it.selectedLabel }.joinToString(", "),
                            expectedLabels = audits.flatMap { it.expectedLabels },
                        )
                    }
                }
                forceMcqExpected -> AnswerIntegrityValidator.McqAudit(
                    status = AnswerIntegrityValidator.Status.INSUFFICIENT_DATA,
                    issues = listOf("Structured MCQ block is missing or incomplete after correction."),
                )
                else -> null
            }

            return QuestionIntegrityAudit(
                trueFalseApplicable = trueFalseApplicable,
                mcqExpected = forceMcqExpected || parsedMcqBlocks.isNotEmpty(),
                trueFalseAudit = tfAudit,
                mcqAudit = mcqAudit,
            )
        }

        /**
         * Re-audits a complete correction response. If any original question is omitted,
         * reject the entire correction and retain the original ordered result. Mixing corrected
         * questions with appended originals can silently reorder the paper and present a partial
         * correction as if it were complete.
         */
        internal fun reAuditAfterCorrection(
            initialOutcome: ParsedAndValidatedSolution,
            correctedOutcome: ParsedAndValidatedSolution,
        ): ParsedAndValidatedSolution {
            fun key(question: SolvedQuestion): String =
                question.number.trim().lowercase().replace(Regex("\\s+"), "")

            fun textKey(question: SolvedQuestion): String =
                question.questionText.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ")

            val initialQuestions = initialOutcome.result.questions
            val correctedQuestions = correctedOutcome.result.questions
            val initialNumberCounts = initialQuestions.filter { key(it).isNotBlank() }.groupingBy(::key).eachCount()
            val remainingCorrectedByNumber = correctedQuestions
                .filter { key(it).isNotBlank() }
                .groupingBy(::key)
                .eachCount()
                .toMutableMap()
            val remainingCorrectedByText = correctedQuestions
                .map(::textKey)
                .filter { it.isNotBlank() }
                .groupingBy { it }
                .eachCount()
                .toMutableMap()

            val missingIndices = initialQuestions.mapIndexedNotNull { index, original ->
                val number = key(original)
                val normalizedText = textKey(original)
                val matched = when {
                    number.isNotBlank() && initialNumberCounts[number] == 1 -> {
                        val available = remainingCorrectedByNumber[number] ?: 0
                        if (available > 0) {
                            remainingCorrectedByNumber[number] = available - 1
                            true
                        } else false
                    }
                    normalizedText.isNotBlank() -> {
                        val available = remainingCorrectedByText[normalizedText] ?: 0
                        if (available > 0) {
                            remainingCorrectedByText[normalizedText] = available - 1
                            true
                        } else false
                    }
                    number.isNotBlank() -> {
                        val available = remainingCorrectedByNumber[number] ?: 0
                        if (available > 0) {
                            remainingCorrectedByNumber[number] = available - 1
                            true
                        } else false
                    }
                    else -> false
                }
                if (matched) null else index
            }

            if (missingIndices.isNotEmpty()) {
                Log.w(TAG, "Rejecting incomplete correction: omitted original question indices=$missingIndices")
                val originalAudits = initialQuestions.mapIndexed { index, _ ->
                    (initialOutcome.integrityAudits.getOrNull(index) ?: QuestionIntegrityAudit()).let { audit ->
                        if (index in missingIndices) audit.copy(correctionOmitted = true) else audit
                    }
                }
                return initialOutcome.copy(integrityAudits = originalAudits)
            }

            val initialAuditByNumber = initialQuestions
                .zip(initialOutcome.integrityAudits)
                .filter { (question, _) -> key(question).isNotBlank() }
                .groupBy { (question, _) -> key(question) }
                .filterValues { it.size == 1 }
                .mapValues { it.value.single().second }

            val reAudited = correctedQuestions.map { question ->
                val priorAudit = initialAuditByNumber[key(question)]
                auditQuestionIntegrity(
                    question = question,
                    forceTrueFalseApplicable = priorAudit?.trueFalseApplicable == true,
                    forceMcqExpected = priorAudit?.mcqExpected == true,
                )
            }
            return correctedOutcome.copy(integrityAudits = reAudited)
        }

        /**
         * Builds a complete, ordered JSON baseline for correction prompts. The model must
         * preserve all questions and may modify only the questions explicitly identified by
         * deterministic validators.
         */
        internal fun buildCorrectionBaselineJson(outcome: ParsedAndValidatedSolution): String {
            val root = JSONObject()
            root.put("summaryTitle", outcome.result.title)
            root.put("subject", outcome.result.subject)
            root.put(
                "detectedLanguage",
                when (outcome.result.detectedLanguage) {
                    PreferredLanguage.ARABIC -> "ARABIC"
                    PreferredLanguage.ENGLISH -> "ENGLISH"
                    else -> "MIXED"
                }
            )
            val questions = JSONArray()
            outcome.result.questions.forEachIndexed { index, question ->
                val item = JSONObject()
                item.put("questionNumber", question.number)
                item.put("questionText", question.questionText)
                item.put("finalAnswer", question.finalAnswer)
                item.put("steps", JSONArray().apply {
                    question.steps.forEach(::put)
                })
                item.put("confidenceNote", question.confidenceNote)
                item.put("questionType", question.questionType)
                if (question.blocksJson.isNotBlank()) {
                    runCatching { JSONArray(question.blocksJson) }.getOrNull()?.let { item.put("blocks", it) }
                }
                val artifacts = outcome.result.questionArtifacts.getOrNull(index)
                artifacts?.mathVerificationRawJson?.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { JSONObject(raw) }.getOrNull()?.let { item.put("mathVerification", it) }
                }
                artifacts?.programmingVerificationRawJson?.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { JSONObject(raw) }.getOrNull()?.let { item.put("programmingVerification", it) }
                }
                artifacts?.visualExtractionRawJson?.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { JSONObject(raw) }.getOrNull()?.let { item.put("visualExtraction", it) }
                }
                questions.put(item)
            }
            root.put("questions", questions)
            return root.toString()
        }

        internal const val COMPACT_SCHEMA_FALLBACK_NOTE =
            "Compact compatibility schema fallback was used; structured blocks, visual extraction, and domain verification payloads were omitted."

        internal fun markCompactFallbackProvenance(result: PaperSolutionResult): PaperSolutionResult {
            val annotatedQuestions = result.questions.map { q ->
                val updatedNote = if (q.confidenceNote.contains("compact", ignoreCase = true) &&
                    q.confidenceNote.contains("schema", ignoreCase = true)
                ) {
                    q.confidenceNote
                } else {
                    listOf(q.confidenceNote, COMPACT_SCHEMA_FALLBACK_NOTE)
                        .filter { it.isNotBlank() }
                        .joinToString(" | ")
                }
                q.copy(confidenceNote = updatedNote)
            }
            return result.copy(
                questions = annotatedQuestions,
                usedCompactFallbackSchema = true,
            )
        }

        private fun prependWarningCalloutToBlocks(
            blocksJson: String,
            title: String,
            message: String,
        ): String {
            if (blocksJson.isBlank() || message.isBlank()) return blocksJson
            return try {
                val arr = JSONArray(blocksJson)
                val updated = JSONArray()
                updated.put(
                    JSONObject().apply {
                        put("type", "callout")
                        put("variant", "warning")
                        put("title", title)
                        put("text", message)
                    }
                )
                for (i in 0 until arr.length()) {
                    updated.put(arr.get(i))
                }
                updated.toString()
            } catch (_: Exception) {
                blocksJson
            }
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
        private val JSON_UNESCAPED_LATEX_CMD_PREFIXES = listOf(
            // \t collisions
            "times", "text", "textbf", "textit", "textrm", "theta", "tau", "tilde", "tfrac", "triangle", "tbinom", "to", "tan", "top",
            // \f collisions
            "frac", "forall", "flat", "fbox",
            // \b collisions
            "beta", "binom", "bar", "begin", "bot", "bullet", "bmod",
            // \n collisions
            "neq", "ne", "nu", "nabla", "notin", "not", "neg",
            // \r collisions
            "rightarrow", "Rightarrow", "right", "rho", "rangle", "rceil", "rfloor", "mathrm",
        )

        /**
         * Doubles single backslashes inside JSON string literals when they start a LaTeX command
         * that collides with a JSON escape (`\t`, `\f`, `\b`, `\n`, `\r`). Preserves real JSON
         * escapes (like `\n` line breaks, `\"`, `\\times`) untouched.
         */
        internal fun repairUnescapedLatexInJson(rawJson: String): String {
            if ('\\' !in rawJson) return rawJson
            val sb = StringBuilder(rawJson.length + 32)
            var inString = false
            var i = 0
            while (i < rawJson.length) {
                val c = rawJson[i]
                if (!inString) {
                    if (c == '"') inString = true
                    sb.append(c)
                    i++
                    continue
                }
                if (c == '"') {
                    inString = false
                    sb.append(c)
                    i++
                    continue
                }
                if (c == '\\' && i + 1 < rawJson.length) {
                    val next = rawJson[i + 1]
                    if (next == '\\' || next == '"' || next == '/' || next == 'u') {
                        // Already escaped sequence — copy verbatim so we never double-escape \\times.
                        sb.append(c).append(next)
                        i += 2
                        continue
                    }
                    val matchedCmd = JSON_UNESCAPED_LATEX_CMD_PREFIXES.firstOrNull { cmd ->
                        rawJson.startsWith(cmd, startIndex = i + 1) && run {
                            val after = rawJson.getOrNull(i + 1 + cmd.length)
                            after == null || !after.isLetter()
                        }
                    }
                    val isSafeMatch = matchedCmd != null && when (matchedCmd) {
                        "to" -> rawJson.getOrNull(i + 3) != ' '
                        "not" -> rawJson.getOrNull(i + 4)?.let { it == '\\' || it == '=' || it == '{' } == true
                        "ne" -> rawJson.getOrNull(i + 3)?.let { it == ' ' || it == '\\' || it.isDigit() } == true
                        else -> true
                    }
                    if (isSafeMatch) {
                        sb.append("\\\\").append(next)
                        i += 2
                        continue
                    }
                    sb.append(c).append(next)
                    i += 2
                    continue
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }

        /**
         * Losslessly promotes valid structured tables from `visualExtraction.tables` into `blocks`
         * whenever Gemini extracted tables accurately into `visualExtraction` but omitted their
         * matching `{"type":"table"}` entries from `blocks` (e.g., truth table questions).
         * Never modifies existing `table` blocks and never fabricates missing cells.
         */
        internal fun promoteMissingExtractedTablesIntoBlocks(
            blocksJson: String,
            visualExtractionObj: JSONObject?,
        ): String {
            val extractedTables = visualExtractionObj?.optJSONArray("tables") ?: return blocksJson
            if (extractedTables.length() == 0) return blocksJson

            val blocksArr = if (blocksJson.isNotBlank()) {
                runCatching { JSONArray(blocksJson) }.getOrNull() ?: JSONArray()
            } else {
                JSONArray()
            }

            val existingTitles = mutableSetOf<String>()
            var existingTableCount = 0
            for (i in 0 until blocksArr.length()) {
                val obj = blocksArr.optJSONObject(i) ?: continue
                if (obj.optString("type").equals("table", ignoreCase = true)) {
                    existingTableCount++
                    val title = obj.optString("title").trim().lowercase()
                    if (title.isNotEmpty()) existingTitles.add(title)
                }
            }

            if (existingTableCount >= extractedTables.length()) return blocksJson

            var promotedAny = false
            for (t in 0 until extractedTables.length()) {
                if (existingTableCount >= extractedTables.length()) break
                val tbl = extractedTables.optJSONObject(t) ?: continue
                val title = tbl.optString("title").trim()
                if (title.isNotEmpty() && title.lowercase() in existingTitles) continue

                val headers = tbl.optJSONArray("headers")
                val rows = tbl.optJSONArray("rows")
                val hasHeaders = headers != null && headers.length() > 0
                val hasRows = rows != null && rows.length() > 0
                if (!hasHeaders && !hasRows) continue

                val tableBlock = JSONObject().apply {
                    put("type", "table")
                    if (title.isNotEmpty()) put("title", title)
                    if (hasHeaders) {
                        val cleanHeaders = JSONArray()
                        for (h in 0 until headers.length()) {
                            cleanHeaders.put(headers.optString(h, ""))
                        }
                        put("headers", cleanHeaders)
                    } else {
                        put("headers", JSONArray())
                    }
                    val cleanRows = JSONArray()
                    if (hasRows) {
                        for (r in 0 until rows.length()) {
                            val rowEl = rows.opt(r)
                            val cellsArr = when (rowEl) {
                                is JSONObject -> rowEl.optJSONArray("cells")
                                is JSONArray -> rowEl
                                else -> null
                            } ?: continue
                            val rowCells = JSONArray()
                            for (c in 0 until cellsArr.length()) {
                                rowCells.put(cellsArr.optString(c, ""))
                            }
                            cleanRows.put(JSONObject().put("cells", rowCells))
                        }
                    }
                    put("rows", cleanRows)
                }

                // Only promote if it validates cleanly via AdaptiveSolutionParser
                val singleParsed = AdaptiveSolutionParser.parse(JSONArray().put(tableBlock).toString())
                if (singleParsed.blocks.any { it is com.example.ui.solution.SolutionBlock.Table }) {
                    blocksArr.put(tableBlock)
                    existingTableCount++
                    if (title.isNotEmpty()) existingTitles.add(title.lowercase())
                    promotedAny = true
                }
            }

            return if (promotedAny) blocksArr.toString() else blocksJson
        }
    }
}
