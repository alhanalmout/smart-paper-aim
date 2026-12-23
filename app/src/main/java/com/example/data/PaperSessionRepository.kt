package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

private val SESSION_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{4,32}$")
private val JOIN_PIN_REGEX = Regex("^[a-zA-Z0-9]{4,8}$")

interface SmartPaperRepository {
    fun observeUserSettings(userId: String): Flow<UserSettings?>
    suspend fun saveUserSettings(
        deviceLabel: String,
        activeSessionId: String,
        preferredLanguage: PreferredLanguage,
    ): Result<Unit>
    fun observeMemberSessions(userId: String): Flow<List<StudySession>>
    fun observeSessionPapers(sessionId: String, userId: String): Flow<List<PaperCapture>>
    suspend fun createSession(sessionId: String, name: String, joinPin: String): Result<String>
    suspend fun joinSessionWithPin(sessionId: String, joinPin: String): Result<String>
    suspend fun leaveSession(sessionId: String): Result<Unit>
    suspend fun createPaperCapture(
        sessionId: String,
        memberUids: List<String>,
        deviceLabel: String,
        imageHashHex: String,
        source: CaptureSource,
        language: PreferredLanguage,
        title: String,
        sharpnessScore: Double,
        localImagePath: String?,
    ): Result<String>
    suspend fun updatePaperSolved(
        sessionId: String,
        paperId: String,
        title: String,
        subject: String,
        language: PreferredLanguage,
        questions: List<SolvedQuestion>,
        pipelineTraceSummary: String = "",
    ): Result<Unit>
    suspend fun updatePaperFailed(
        sessionId: String,
        paperId: String,
        errorMessage: String,
    ): Result<Unit>
    suspend fun markPaperSolving(sessionId: String, paperId: String): Result<Unit>
    suspend fun syncPaperMembers(sessionId: String, memberUids: List<String>, paperId: String): Result<Unit>
    suspend fun deletePaper(sessionId: String, paperId: String): Result<Unit>
    suspend fun pingSessionServer(sessionId: String): Result<Pair<Long, Boolean>>
}

class PaperSessionRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) : SmartPaperRepository {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to sync sessions.")

    override fun observeUserSettings(userId: String): Flow<UserSettings?> = flow {
        val path = "users/$userId"
        emitAll(
            db.collection("users").document(userId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserSettings::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error -> handleStreamError(error, OperationType.GET, path, userId) }
        )
    }

    override suspend fun saveUserSettings(
        deviceLabel: String,
        activeSessionId: String,
        preferredLanguage: PreferredLanguage,
    ): Result<Unit> {
        var path = "users/unauthenticated"
        return try {
            val uid = requireUserId()
            val cleanLabel = deviceLabel.trim().take(40).ifBlank { "Android Device" }
            val cleanSession = activeSessionId.trim()
            require(SESSION_ID_REGEX.matches(cleanSession)) {
                "Session ID must be 4-32 letters, numbers, dashes, or underscores."
            }
            val docRef = db.collection("users").document(uid)
            path = docRef.path
            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "deviceLabel" to cleanLabel,
                        "activeSessionId" to cleanSession,
                        "preferredLanguage" to preferredLanguage.name,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "deviceLabel" to cleanLabel,
                        "activeSessionId" to cleanSession,
                        "preferredLanguage" to preferredLanguage.name,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override fun observeMemberSessions(userId: String): Flow<List<StudySession>> = flow {
        val path = "sessions"
        emitAll(
            db.collection("sessions")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        StudySession::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt?.seconds ?: 0L }
                }
                .catch { error -> handleStreamError(error, OperationType.LIST, path, userId) }
        )
    }

    override fun observeSessionPapers(sessionId: String, userId: String): Flow<List<PaperCapture>> = flow {
        if (!SESSION_ID_REGEX.matches(sessionId)) {
            emit(emptyList())
            return@flow
        }
        val path = "sessions/$sessionId/papers"
        emitAll(
            db.collection("sessions").document(sessionId)
                .collection("papers")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PaperCapture::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt?.seconds ?: Long.MAX_VALUE }
                }
                .catch { error -> handleStreamError(error, OperationType.LIST, path, userId) }
        )
    }

    override suspend fun createSession(
        sessionId: String,
        name: String,
        joinPin: String,
    ): Result<String> {
        val cleanId = sessionId.trim().uppercase()
        var path = "sessions/$cleanId"
        return try {
            val uid = requireUserId()
            require(SESSION_ID_REGEX.matches(cleanId)) {
                "Session ID must be 4-32 characters (letters, digits, '-' or '_')."
            }
            val cleanName = name.trim().take(60).ifBlank { "Study Session" }
            val cleanPin = joinPin.trim().uppercase()
            require(JOIN_PIN_REGEX.matches(cleanPin)) {
                "Join PIN must be 4-8 letters or digits."
            }
            val docRef = db.collection("sessions").document(cleanId)
            path = docRef.path
            val payload = mapOf(
                "ownerUid" to uid,
                "name" to cleanName,
                "joinPin" to cleanPin,
                "memberUids" to listOf(uid),
                "paperCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            docRef.set(payload).await()
            Result.success(cleanId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    /**
     * Joins an existing shared session using its Session ID + PIN.
     * If the signed-in account is already a member (e.g., same Google account on a second device),
     * it succeeds immediately without modifying memberUids.
     */
    override suspend fun joinSessionWithPin(sessionId: String, joinPin: String): Result<String> {
        val cleanId = sessionId.trim().uppercase()
        var path = "sessions/$cleanId"
        return try {
            val uid = requireUserId()
            require(SESSION_ID_REGEX.matches(cleanId)) {
                "Session ID must be 4-32 characters (letters, digits, '-' or '_')."
            }
            val docRef = db.collection("sessions").document(cleanId)
            path = docRef.path

            // First check if caller is already a member (works for same-account second device).
            val alreadyMember = try {
                val snap = docRef.get().await()
                snap.exists()
            } catch (_: Exception) {
                false
            }
            if (alreadyMember) {
                return Result.success(cleanId)
            }

            val cleanPin = joinPin.trim().uppercase()
            require(JOIN_PIN_REGEX.matches(cleanPin)) {
                "Enter the 4-8 character Join PIN to connect a second account."
            }

            docRef.update(
                mapOf(
                    "memberUids" to FieldValue.arrayUnion(uid),
                    "lastJoinPin" to cleanPin,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(cleanId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(
                IllegalStateException("Could not join session $cleanId. Verify the Session ID and Join PIN.")
            )
        }
    }

    override suspend fun leaveSession(sessionId: String): Result<Unit> {
        var path = "sessions/$sessionId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "memberUids" to FieldValue.arrayRemove(uid),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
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
        var path = "sessions/$sessionId/papers"
        return try {
            val uid = requireUserId()
            require(SESSION_ID_REGEX.matches(sessionId)) { "Invalid session ID." }
            val cleanHash = imageHashHex.trim().uppercase().ifBlank { "0000000000000000" }.take(32)
            val safeMembers = (memberUids + uid).distinct().take(10)

            val sessionRef = db.collection("sessions").document(sessionId)
            val paperRef = sessionRef.collection("papers").document()
            path = paperRef.path

            val payload = buildMap<String, Any> {
                put("sessionId", sessionId)
                put("authorUid", uid)
                put("deviceLabel", deviceLabel.trim().take(40).ifBlank { "Android Device" })
                put("memberUids", safeMembers)
                put("imageHash", cleanHash)
                put("source", source.name)
                put("status", PaperStatus.SOLVING.name)
                put("subject", "Analyzing")
                put("language", language.name)
                put("title", title.trim().take(120).ifBlank { "Analyzing paper…" })
                put("sharpnessScore", sharpnessScore.coerceAtLeast(0.0))
                put("questions", emptyList<Map<String, Any>>())
                if (!localImagePath.isNullOrBlank()) {
                    put("localImagePath", localImagePath.take(260))
                }
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
            }

            paperRef.set(payload).await()
            // Increment session paper counter best-effort without failing capture if raced.
            try {
                sessionRef.update(
                    mapOf(
                        "paperCount" to FieldValue.increment(1L),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } catch (counterErr: Exception) {
                if (counterErr is CancellationException) throw counterErr
                handleFirestoreError(counterErr, OperationType.UPDATE, sessionRef.path)
            }
            Result.success(paperRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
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
        var path = "sessions/$sessionId/papers/$paperId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
                .collection("papers").document(paperId)
            path = docRef.path

            val safeTitle = title.trim().take(120).ifBlank { "Solved Paper" }
            val safeSubject = subject.trim().take(60)
            val safeTraceSummary = pipelineTraceSummary.trim().take(1200)
            val metadata = DocumentMetadataSnapshot.conservativeForUpdate(
                sessionId = sessionId,
                title = safeTitle,
                subject = safeSubject,
                language = language.name,
                authorUid = uid,
            ).copy(pipelineTraceSummary = safeTraceSummary)
            val boundedQuestions = questions.take(30)
            val prepared = FirestoreDocumentBudget.prepareSolvedPayload(
                metadata = metadata,
                questions = boundedQuestions,
            )
            if (prepared.exceedsHardLimit) {
                return Result.failure(
                    IllegalStateException(
                        "Solution is too large for a single Firestore document without truncating content."
                    )
                )
            }

            fun buildUpdateMap(items: List<SolvedQuestion>): Map<String, Any> {
                val questionMaps = items.map { q ->
                    buildMap<String, Any> {
                        put("number", q.number)
                        put("questionText", q.questionText)
                        put("finalAnswer", q.finalAnswer)
                        put("steps", q.steps)
                        put("confidenceNote", q.confidenceNote)
                        if (q.questionType.isNotBlank()) {
                            put("questionType", q.questionType)
                        }
                        if (q.blocksJson.isNotBlank()) {
                            put("blocksJson", q.blocksJson)
                        }
                        if (q.academicDomain.isNotBlank()) {
                            put("academicDomain", q.academicDomain.take(64))
                        }
                        if (q.taskIntent.isNotBlank()) {
                            put("taskIntent", q.taskIntent.take(64))
                        }
                        if (q.verificationStatus.isNotBlank()) {
                            put("verificationStatus", q.verificationStatus.take(40))
                        }
                        if (q.verificationSummaryJson.isNotBlank()) {
                            put("verificationSummaryJson", q.verificationSummaryJson.take(800))
                        }
                        if (q.correctionSummaryJson.isNotBlank()) {
                            put("correctionSummaryJson", q.correctionSummaryJson.take(800))
                        }
                        if (q.visualUncertaintyLevel.isNotBlank()) {
                            put("visualUncertaintyLevel", q.visualUncertaintyLevel.take(40))
                        }
                        if (q.hasUnverifiedScope) {
                            put("hasUnverifiedScope", true)
                        }
                        if (q.presentationProfileId.isNotBlank()) {
                            put("presentationProfileId", q.presentationProfileId.take(80))
                        }
                    }
                }
                return buildMap {
                    put("status", PaperStatus.SOLVED.name)
                    put("title", safeTitle)
                    put("subject", safeSubject)
                    put("language", language.name)
                    put("questions", questionMaps)
                    if (safeTraceSummary.isNotBlank()) {
                        put("pipelineTraceSummary", safeTraceSummary)
                    }
                    put("errorMessage", FieldValue.delete())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
            }

            try {
                docRef.update(buildUpdateMap(prepared.questions)).await()
            } catch (writeErr: Exception) {
                if (writeErr is CancellationException) throw writeErr
                if (!FirestoreDocumentBudget.isDocumentSizeExceededError(writeErr)) {
                    throw writeErr
                }
                val fallback = FirestoreDocumentBudget.dropAllBlocksJsonLosslessly(
                    metadata = metadata,
                    questions = prepared.questions,
                )
                if (fallback.exceedsHardLimit) {
                    throw IllegalStateException(
                        "Solution exceeds Firestore 1 MiB limit even after removing structured blocks.",
                        writeErr
                    )
                }
                docRef.update(buildUpdateMap(fallback.questions)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updatePaperFailed(
        sessionId: String,
        paperId: String,
        errorMessage: String,
    ): Result<Unit> {
        var path = "sessions/$sessionId/papers/$paperId"
        return try {
            requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
                .collection("papers").document(paperId)
            path = docRef.path

            docRef.update(
                mapOf(
                    "status" to PaperStatus.FAILED.name,
                    "title" to "Solve Failed — Tap Retry",
                    "errorMessage" to errorMessage.take(500),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun markPaperSolving(
        sessionId: String,
        paperId: String,
    ): Result<Unit> {
        var path = "sessions/$sessionId/papers/$paperId"
        return try {
            requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
                .collection("papers").document(paperId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "status" to PaperStatus.SOLVING.name,
                    "title" to "Retrying AI solve…",
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    /**
     * Propagates updated parent session memberUids onto existing papers so newly joined
     * accounts immediately receive past papers in the shared session.
     */
    override suspend fun syncPaperMembers(sessionId: String, memberUids: List<String>, paperId: String): Result<Unit> {
        var path = "sessions/$sessionId/papers/$paperId"
        return try {
            requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
                .collection("papers").document(paperId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "memberUids" to memberUids.distinct().take(10),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun deletePaper(sessionId: String, paperId: String): Result<Unit> {
        var path = "sessions/$sessionId/papers/$paperId"
        return try {
            requireUserId()
            val docRef = db.collection("sessions").document(sessionId)
                .collection("papers").document(paperId)
            path = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    /**
     * Read-only server round-trip probe used by the on-device Debug Diagnostics screen.
     * Bypasses local cache via Source.SERVER to verify live Firestore connectivity and rules.
     */
    override suspend fun pingSessionServer(sessionId: String): Result<Pair<Long, Boolean>> {
        val targetPath = if (SESSION_ID_REGEX.matches(sessionId)) {
            "sessions/$sessionId"
        } else {
            "users/${auth.currentUser?.uid.orEmpty()}"
        }
        return try {
            val uid = requireUserId()
            val docRef = if (SESSION_ID_REGEX.matches(sessionId)) {
                db.collection("sessions").document(sessionId)
            } else {
                db.collection("users").document(uid)
            }
            val startedNs = System.nanoTime()
            val snapshot = docRef.get(Source.SERVER).await()
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            Result.success(elapsedMs to snapshot.exists())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, targetPath)
            Result.failure(e)
        }
    }

    private suspend fun handleStreamError(
        error: Throwable,
        operationType: OperationType,
        path: String,
        expectedUid: String,
    ): Nothing {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == expectedUid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
        throw error
    }
}
