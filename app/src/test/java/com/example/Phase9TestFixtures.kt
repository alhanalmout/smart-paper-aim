package com.example

import android.graphics.Bitmap
import com.example.ai.ExtractedTableSpec
import com.example.ai.PaperSolutionResult
import com.example.ai.QuestionExtractionArtifacts
import com.example.ai.VisualContentKind
import com.example.ai.VisualElementSpec
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualValidationStatus
import com.example.camera.ImageQualityAssessment
import com.example.camera.VisualInputQualityLevel
import com.example.data.CaptureSource
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.PreferredLanguage
import com.example.data.SmartPaperRepository
import com.example.data.SolvedQuestion
import com.example.data.StudySession
import com.example.data.UserSettings
import com.example.pipeline.PaperSolverGateway
import com.example.tools.RegisteredTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolCategory
import com.example.tools.ToolDescriptor
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionResult
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolFieldSpec
import com.example.tools.ToolFieldType
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolPermission
import com.example.tools.ToolProvenance
import com.example.tools.ToolSchema
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic in-memory test doubles and builders for Phase 9 End-to-End Integration Testing.
 * Makes zero live Gemini or Firestore network calls.
 */
internal class FakePaperSolverGateway(
    private val handler: suspend (Bitmap, PreferredLanguage, (String) -> Unit) -> Result<PaperSolutionResult>,
) : PaperSolverGateway {
    val callCount = AtomicInteger(0)

    override suspend fun solvePaperImage(
        bitmap: Bitmap,
        preferredLanguage: PreferredLanguage,
        onProgress: (String) -> Unit,
    ): Result<PaperSolutionResult> {
        callCount.incrementAndGet()
        return handler(bitmap, preferredLanguage, onProgress)
    }
}

internal class FakeSmartPaperRepository(
    private val userId: String = "test_uid_1",
) : SmartPaperRepository {
    val sessionsFlow = MutableStateFlow(
        listOf(
            StudySession(
                id = "TEST-1001",
                ownerUid = userId,
                name = "Test Session",
                joinPin = "1234",
                memberUids = listOf(userId),
            )
        )
    )
    val papersFlow = MutableStateFlow<List<PaperCapture>>(emptyList())
    val settingsFlow = MutableStateFlow<UserSettings?>(null)

    var failNextUpdateSolved: Throwable? = null
    var updateSolvedCount = AtomicInteger(0)
    var updateFailedCount = AtomicInteger(0)
    var lastSavedTraceSummary: String = ""
    var lastSavedQuestions: List<SolvedQuestion> = emptyList()
    var lastFailedMessage: String? = null
    private val idCounter = AtomicInteger(1)

    override fun observeUserSettings(userId: String): Flow<UserSettings?> = settingsFlow

    override suspend fun saveUserSettings(
        deviceLabel: String,
        activeSessionId: String,
        preferredLanguage: PreferredLanguage,
    ): Result<Unit> = Result.success(Unit)

    override fun observeMemberSessions(userId: String): Flow<List<StudySession>> = sessionsFlow

    override fun observeSessionPapers(sessionId: String, userId: String): Flow<List<PaperCapture>> =
        papersFlow.map { list -> list.filter { it.sessionId == sessionId } }

    override suspend fun createSession(sessionId: String, name: String, joinPin: String): Result<String> {
        sessionsFlow.value = sessionsFlow.value + StudySession(
            id = sessionId,
            ownerUid = userId,
            name = name,
            joinPin = joinPin,
            memberUids = listOf(userId),
        )
        return Result.success(sessionId)
    }

    override suspend fun joinSessionWithPin(sessionId: String, joinPin: String): Result<String> =
        Result.success(sessionId)

    override suspend fun leaveSession(sessionId: String): Result<Unit> = Result.success(Unit)

    override suspend fun createPaperCapture(
        sessionId: String,
        memberUids: List<String>,
        deviceLabel: String,
        imageHashHex: String,
        source: CaptureSource,
        language: PreferredLanguage,
        title: String,
        sharpnessScore: Double,
        localImagePath: String?,
    ): Result<String> {
        val id = "paper_${idCounter.getAndIncrement()}"
        papersFlow.value = listOf(
            PaperCapture(
                id = id,
                sessionId = sessionId,
                authorUid = userId,
                deviceLabel = deviceLabel,
                memberUids = memberUids,
                imageHash = imageHashHex,
                source = source.name,
                status = PaperStatus.SOLVING.name,
                subject = "Analyzing",
                language = language.name,
                title = title,
                sharpnessScore = sharpnessScore,
                localImagePath = localImagePath,
            )
        ) + papersFlow.value
        return Result.success(id)
    }

    override suspend fun updatePaperSolved(
        sessionId: String,
        paperId: String,
        title: String,
        subject: String,
        language: PreferredLanguage,
        questions: List<SolvedQuestion>,
        pipelineTraceSummary: String,
    ): Result<Unit> {
        failNextUpdateSolved?.let { err ->
            failNextUpdateSolved = null
            return Result.failure(err)
        }
        updateSolvedCount.incrementAndGet()
        lastSavedTraceSummary = pipelineTraceSummary
        lastSavedQuestions = questions
        papersFlow.value = papersFlow.value.map { p ->
            if (p.id == paperId) {
                p.copy(
                    status = PaperStatus.SOLVED.name,
                    title = title,
                    subject = subject,
                    language = language.name,
                    questions = questions,
                    pipelineTraceSummary = pipelineTraceSummary,
                    errorMessage = null,
                )
            } else p
        }
        return Result.success(Unit)
    }

    override suspend fun updatePaperFailed(
        sessionId: String,
        paperId: String,
        errorMessage: String,
    ): Result<Unit> {
        updateFailedCount.incrementAndGet()
        lastFailedMessage = errorMessage
        papersFlow.value = papersFlow.value.map { p ->
            if (p.id == paperId) {
                p.copy(status = PaperStatus.FAILED.name, errorMessage = errorMessage)
            } else p
        }
        return Result.success(Unit)
    }

    override suspend fun markPaperSolving(sessionId: String, paperId: String): Result<Unit> {
        papersFlow.value = papersFlow.value.map { p ->
            if (p.id == paperId) p.copy(status = PaperStatus.SOLVING.name) else p
        }
        return Result.success(Unit)
    }

    override suspend fun syncPaperMembers(sessionId: String, memberUids: List<String>, paperId: String): Result<Unit> =
        Result.success(Unit)

    override suspend fun deletePaper(sessionId: String, paperId: String): Result<Unit> {
        papersFlow.value = papersFlow.value.filterNot { it.id == paperId }
        return Result.success(Unit)
    }

    override suspend fun pingSessionServer(sessionId: String): Result<Pair<Long, Boolean>> =
        Result.success(12L to true)
}

internal class SlowTimeoutTestTool : RegisteredTool {
    override val descriptor = ToolDescriptor(
        id = "tool_slow_timeout_test",
        name = "Slow Test Tool",
        description = "Sleeps past timeout for Phase 9 timeout test.",
        category = ToolCategory.CUSTOM,
        version = "1.0.0",
        availability = ToolAvailability.AVAILABLE,
        inputSchema = ToolSchema(
            fields = listOf(ToolFieldSpec("payload", ToolFieldType.STRING, required = true)),
        ),
        outputContract = ToolSchema(fields = emptyList(), allowAdditionalFields = true),
        requirements = com.example.tools.ToolExecutionRequirements(
            timeoutMs = 60L,
            maxRetries = 0,
            requiredPermissions = setOf(ToolPermission.PURE_COMPUTATION),
        ),
    )

    override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
        Thread.sleep(400L)
        return ToolExecutionResult(
            callId = request.callId,
            toolId = descriptor.id,
            status = ToolExecutionStatus.SUCCESS,
            summary = "Should have timed out",
            provenance = ToolProvenance(
                callId = request.callId,
                toolId = descriptor.id,
                toolVersion = descriptor.version,
                category = descriptor.category,
                executedActually = true,
                attemptCount = 1,
                durationMs = 400L,
                traceId = context.traceId,
            ),
        )
    }
}

internal object Phase9Fixtures {

    fun tinyBitmap(): Bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

    fun paperOf(
        subject: String,
        questionText: String,
        finalAnswer: String,
        steps: List<String>,
        questionType: String = "",
        blocksJson: String = "",
        title: String = "$subject Worksheet",
        mathVerificationJson: String = "",
        programmingVerificationJson: String = "",
        visualResult: VisualUnderstandingResult? = null,
        imageQuality: ImageQualityAssessment? = null,
        number: String = "Q1",
    ): PaperSolutionResult {
        val question = SolvedQuestion(
            number = number,
            questionText = questionText,
            finalAnswer = finalAnswer,
            steps = steps,
            questionType = questionType,
            blocksJson = blocksJson,
        )
        return PaperSolutionResult(
            title = title,
            subject = subject,
            detectedLanguage = PreferredLanguage.ENGLISH,
            questions = listOf(question),
            modelUsed = "fake-deterministic-solver",
            questionArtifacts = listOf(
                QuestionExtractionArtifacts(
                    mathVerificationRawJson = mathVerificationJson,
                    programmingVerificationRawJson = programmingVerificationJson,
                    visualValidation = visualResult,
                    preAnnotationQuestion = question,
                )
            ),
            imageQuality = imageQuality,
        )
    }

    fun validLpJson(): String = JSONObject().apply {
        put("problemKind", "linear_programming")
        put(
            "objective",
            JSONObject().apply {
                put("sense", "max")
                put(
                    "coefficients",
                    JSONArray().apply {
                        put(JSONObject().put("variable", "x").put("coefficient", 3.0))
                        put(JSONObject().put("variable", "y").put("coefficient", 2.0))
                    }
                )
            }
        )
        put("nonNegativeVariables", JSONArray(listOf("x", "y")))
        put("assumeNonNegative", true)
        put(
            "constraints",
            JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("label", "C1")
                        put(
                            "terms",
                            JSONArray().apply {
                                put(JSONObject().put("variable", "x").put("coefficient", 1.0))
                                put(JSONObject().put("variable", "y").put("coefficient", 1.0))
                            }
                        )
                        put("relation", "<=")
                        put("rhs", 4.0)
                    }
                )
                put(
                    JSONObject().apply {
                        put("label", "C2")
                        put(
                            "terms",
                            JSONArray().apply {
                                put(JSONObject().put("variable", "x").put("coefficient", 1.0))
                            }
                        )
                        put("relation", "<=")
                        put("rhs", 3.0)
                    }
                )
            }
        )
        put(
            "candidatePoints",
            JSONArray().apply {
                put(pointJson("A", "corner", 0.0, 0.0, 0.0))
                put(pointJson("B", "corner", 3.0, 0.0, 9.0))
                put(pointJson("C", "optimal", 3.0, 1.0, 11.0))
                put(pointJson("D", "corner", 0.0, 4.0, 8.0))
            }
        )
        put("reportedFinalPoint", pointJson("C", "optimal", 3.0, 1.0, 11.0))
    }.toString()

    private fun pointJson(label: String, role: String, x: Double, y: Double, z: Double): JSONObject =
        JSONObject().apply {
            put("label", label)
            put("role", role)
            put(
                "coordinates",
                JSONArray().apply {
                    put(JSONObject().put("variable", "x").put("value", x))
                    put(JSONObject().put("variable", "y").put("value", y))
                }
            )
            put("reportedObjective", z)
            put("claimedFeasible", true)
        }

    fun tableWithMissingCellsVisual(): VisualUnderstandingResult = VisualUnderstandingResult(
        status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
        overallUncertainty = VisualUncertaintyLevel.LOW_CONFIDENCE,
        elements = listOf(
            VisualElementSpec(
                readingOrder = 1,
                kind = VisualContentKind.TABLE,
                confidence = VisualUncertaintyLevel.LOW_CONFIDENCE,
                label = "Table 1",
                note = "One cell is unreadable and one cell is empty.",
            )
        ),
        tables = listOf(
            ExtractedTableSpec(
                title = "Table 1",
                headers = listOf("Process", "Arrival", "Burst"),
                rows = listOf(
                    listOf("P1", "0", "5"),
                    listOf("P2", "", "[UNREADABLE]"),
                ),
                unreadableCellsPresent = true,
                hasCroppedBorder = false,
            )
        ),
        canProceedWithReliableData = true,
        structuralConsistencyVerified = true,
        imageAccuracyIndependentlyVerified = false,
        uncertaintyWarnings = listOf("Cell (1,2) is marked [UNREADABLE]."),
        summaryMessage = "Internal table structure consistent; unreadable cell present.",
    )

    fun lowQualityAssessment(): ImageQualityAssessment = ImageQualityAssessment(
        width = 120,
        height = 90,
        sharpnessScore = 8.0,
        contrastSpread = 6,
        edgeDensity = 0.004f,
        qualityLevel = VisualInputQualityLevel.LOW_QUALITY,
        isUnreadableLikely = true,
        warnings = listOf("Image appears heavily blurred or lacks readable text/line contrast."),
    )
}
