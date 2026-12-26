package com.example.data

import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.UUID

const val LOCAL_STUDIO_USER_ID = "local_studio_user"
const val LOCAL_STUDIO_SESSION_ID = "LOCAL-STUDIO"

/**
 * In-memory [SmartPaperRepository] used when running the app in Local Mode without Google Sign-In.
 *
 * Makes zero Firestore or FirebaseAuth calls so real cloud sync remains strictly gated behind
 * Google Sign-In, while allowing full Monitor, Photo Picker, Gemini AI solving, Results,
 * History, and Diagnostics flows right inside AI Studio.
 */
class LocalSmartPaperRepository(
    private val localUserId: String = LOCAL_STUDIO_USER_ID,
) : SmartPaperRepository {

    private val settingsFlow = MutableStateFlow(
        UserSettings(
            id = localUserId,
            userId = localUserId,
            deviceLabel = "Studio Preview",
            activeSessionId = LOCAL_STUDIO_SESSION_ID,
            preferredLanguage = PreferredLanguage.AUTO.name,
            createdAt = Timestamp.now(),
            updatedAt = Timestamp.now(),
        )
    )

    private val sessionsFlow = MutableStateFlow(
        listOf(
            StudySession(
                id = LOCAL_STUDIO_SESSION_ID,
                ownerUid = localUserId,
                name = "Local Studio Session",
                joinPin = "LOCAL",
                lastJoinPin = "LOCAL",
                memberUids = listOf(localUserId),
                paperCount = 0L,
                createdAt = Timestamp.now(),
                updatedAt = Timestamp.now(),
            )
        )
    )

    private val papersFlow = MutableStateFlow<List<PaperCapture>>(emptyList())

    override fun observeUserSettings(userId: String): Flow<UserSettings?> = settingsFlow

    override suspend fun saveUserSettings(
        deviceLabel: String,
        activeSessionId: String,
        preferredLanguage: PreferredLanguage,
    ): Result<Unit> {
        val cleanLabel = deviceLabel.trim().take(40).ifBlank { "Studio Preview" }
        val cleanSession = activeSessionId.trim().ifBlank { LOCAL_STUDIO_SESSION_ID }
        settingsFlow.value = settingsFlow.value.copy(
            deviceLabel = cleanLabel,
            activeSessionId = cleanSession,
            preferredLanguage = preferredLanguage.name,
            updatedAt = Timestamp.now(),
        )
        return Result.success(Unit)
    }

    override fun observeMemberSessions(userId: String): Flow<List<StudySession>> = sessionsFlow

    override fun observeSessionPapers(sessionId: String, userId: String): Flow<List<PaperCapture>> =
        papersFlow.map { papers ->
            papers
                .filter { it.sessionId == sessionId }
                .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
        }

    override suspend fun createSession(
        sessionId: String,
        name: String,
        joinPin: String,
    ): Result<String> {
        val cleanId = sessionId.trim().ifBlank { return Result.failure(IllegalArgumentException("Session ID is required.")) }
        val cleanName = name.trim().ifBlank { "Local Session" }
        if (sessionsFlow.value.any { it.id == cleanId }) {
            return Result.failure(IllegalArgumentException("Session $cleanId already exists locally."))
        }
        val session = StudySession(
            id = cleanId,
            ownerUid = localUserId,
            name = cleanName,
            joinPin = joinPin.trim().ifBlank { "LOCAL" },
            lastJoinPin = joinPin.trim().ifBlank { "LOCAL" },
            memberUids = listOf(localUserId),
            paperCount = 0L,
            createdAt = Timestamp.now(),
            updatedAt = Timestamp.now(),
        )
        sessionsFlow.value = sessionsFlow.value + session
        return Result.success(cleanId)
    }

    override suspend fun joinSessionWithPin(sessionId: String, joinPin: String): Result<String> =
        Result.failure(
            IllegalStateException("Joining shared cloud sessions requires signing in with Google.")
        )

    override suspend fun leaveSession(sessionId: String): Result<Unit> {
        if (sessionId == LOCAL_STUDIO_SESSION_ID) {
            return Result.failure(
                IllegalStateException("The default local session stays active until you sign in with Google.")
            )
        }
        sessionsFlow.value = sessionsFlow.value.filterNot { it.id == sessionId }
        papersFlow.value = papersFlow.value.filterNot { it.sessionId == sessionId }
        return Result.success(Unit)
    }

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
        val paperId = "local_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val now = Timestamp.now()
        val paper = PaperCapture(
            id = paperId,
            sessionId = sessionId.ifBlank { LOCAL_STUDIO_SESSION_ID },
            authorUid = localUserId,
            deviceLabel = deviceLabel.ifBlank { "Studio Preview" },
            memberUids = listOf(localUserId),
            imageHash = imageHashHex.uppercase(),
            source = source.name,
            status = PaperStatus.SOLVING.name,
            language = language.name,
            title = title,
            sharpnessScore = sharpnessScore,
            localImagePath = localImagePath,
            createdAt = now,
            updatedAt = now,
        )
        papersFlow.value = listOf(paper) + papersFlow.value
        updateSessionPaperCount(paper.sessionId)
        return Result.success(paperId)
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
        papersFlow.value = papersFlow.value.map { paper ->
            if (paper.id == paperId && paper.sessionId == sessionId) {
                paper.copy(
                    status = PaperStatus.SOLVED.name,
                    title = title,
                    subject = subject,
                    language = language.name,
                    questions = questions,
                    pipelineTraceSummary = pipelineTraceSummary,
                    errorMessage = null,
                    updatedAt = Timestamp.now(),
                )
            } else {
                paper
            }
        }
        return Result.success(Unit)
    }

    override suspend fun updatePaperFailed(
        sessionId: String,
        paperId: String,
        errorMessage: String,
    ): Result<Unit> {
        papersFlow.value = papersFlow.value.map { paper ->
            if (paper.id == paperId && paper.sessionId == sessionId) {
                paper.copy(
                    status = PaperStatus.FAILED.name,
                    errorMessage = errorMessage,
                    updatedAt = Timestamp.now(),
                )
            } else {
                paper
            }
        }
        return Result.success(Unit)
    }

    override suspend fun markPaperSolving(sessionId: String, paperId: String): Result<Unit> {
        papersFlow.value = papersFlow.value.map { paper ->
            if (paper.id == paperId && paper.sessionId == sessionId) {
                paper.copy(
                    status = PaperStatus.SOLVING.name,
                    errorMessage = null,
                    updatedAt = Timestamp.now(),
                )
            } else {
                paper
            }
        }
        return Result.success(Unit)
    }

    override suspend fun syncPaperMembers(
        sessionId: String,
        memberUids: List<String>,
        paperId: String,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun deletePaper(sessionId: String, paperId: String): Result<Unit> {
        papersFlow.value = papersFlow.value.filterNot { it.id == paperId && it.sessionId == sessionId }
        updateSessionPaperCount(sessionId)
        return Result.success(Unit)
    }

    override suspend fun pingSessionServer(sessionId: String): Result<Pair<Long, Boolean>> =
        Result.failure(
            IllegalStateException("Cloud sync is disabled in Local Mode. Sign in with Google to ping Firestore.")
        )

    private fun updateSessionPaperCount(sessionId: String) {
        val count = papersFlow.value.count { it.sessionId == sessionId }.toLong()
        sessionsFlow.value = sessionsFlow.value.map { session ->
            if (session.id == sessionId) session.copy(paperCount = count, updatedAt = Timestamp.now())
            else session
        }
    }
}
