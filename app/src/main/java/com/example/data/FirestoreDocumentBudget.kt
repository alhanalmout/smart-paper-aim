package com.example.data

import com.example.ui.solution.AdaptiveSolutionParser
import com.google.firebase.firestore.FirebaseFirestoreException
import org.json.JSONArray
import org.json.JSONObject

data class DocumentMetadataSnapshot(
    val sessionId: String = "",
    val authorUid: String = "",
    val deviceLabel: String = "",
    val memberUids: List<String> = emptyList(),
    val imageHash: String = "",
    val source: String = "",
    val status: String = PaperStatus.SOLVED.name,
    val subject: String = "",
    val language: String = "",
    val title: String = "",
    val localImagePath: String = "",
    val errorMessage: String = "",
    val pipelineTraceSummary: String = "",
) {
    companion object {
        /**
         * Conservative upper-bound metadata estimate used when updating an existing paper
         * without incurring an extra Firestore read round-trip.
         */
        fun conservativeForUpdate(
            sessionId: String,
            title: String,
            subject: String,
            language: String,
            authorUid: String = "",
        ): DocumentMetadataSnapshot = DocumentMetadataSnapshot(
            sessionId = sessionId,
            authorUid = authorUid.ifBlank { "U".repeat(128) },
            deviceLabel = "D".repeat(40),
            memberUids = List(10) { "M".repeat(128) },
            imageHash = "0".repeat(32),
            source = CaptureSource.CAMERA_AUTO.name,
            status = PaperStatus.SOLVED.name,
            subject = subject,
            language = language,
            title = title,
            localImagePath = "P".repeat(260),
        )
    }
}

data class PreparedPaperPayload(
    val questions: List<SolvedQuestion>,
    val estimatedDocumentBytes: Int,
    val droppedBlocksCount: Int,
    val exceedsHardLimit: Boolean,
)

/**
 * Estimates full Firestore document size in UTF-8 bytes and progressively drops `blocksJson`
 * (never truncating JSON or solution text) starting from the largest question after folding
 * all structured block content losslessly into `steps`.
 */
object FirestoreDocumentBudget {

    const val HARD_LIMIT_BYTES = 1_048_576
    const val SAFE_DOCUMENT_BYTES = 750_000

    private const val DOC_BASE_OVERHEAD_BYTES = 256
    private const val FIELD_OVERHEAD_BYTES = 16
    private const val TIMESTAMP_FIELD_BYTES = 8
    private const val NUMBER_FIELD_BYTES = 8
    private const val MAP_ELEMENT_OVERHEAD_BYTES = 32
    private const val STRING_NULL_OVERHEAD_BYTES = 1

    private val SIZE_ERROR_PHRASES = listOf(
        "exceeds the maximum size",
        "maximum size allowed",
        "exceeds maximum size",
        "1048576",
        "document is too large",
    )

    fun estimateDocumentBytes(
        metadata: DocumentMetadataSnapshot,
        questions: List<SolvedQuestion>,
    ): Int {
        var total = DOC_BASE_OVERHEAD_BYTES
        total += stringFieldBytes("sessionId", metadata.sessionId)
        total += stringFieldBytes("authorUid", metadata.authorUid)
        total += stringFieldBytes("deviceLabel", metadata.deviceLabel)
        total += stringFieldBytes("imageHash", metadata.imageHash)
        total += stringFieldBytes("source", metadata.source)
        total += stringFieldBytes("status", metadata.status)
        total += stringFieldBytes("subject", metadata.subject)
        total += stringFieldBytes("language", metadata.language)
        total += stringFieldBytes("title", metadata.title)
        if (metadata.localImagePath.isNotEmpty()) {
            total += stringFieldBytes("localImagePath", metadata.localImagePath)
        }
        if (metadata.errorMessage.isNotEmpty()) {
            total += stringFieldBytes("errorMessage", metadata.errorMessage)
        }
        if (metadata.pipelineTraceSummary.isNotEmpty()) {
            total += stringFieldBytes("pipelineTraceSummary", metadata.pipelineTraceSummary)
        }
        // memberUids array
        total += utf8Bytes("memberUids") + FIELD_OVERHEAD_BYTES
        metadata.memberUids.forEach { uid ->
            total += utf8Bytes(uid) + STRING_NULL_OVERHEAD_BYTES + 4
        }
        // sharpnessScore + createdAt + updatedAt
        total += utf8Bytes("sharpnessScore") + NUMBER_FIELD_BYTES + FIELD_OVERHEAD_BYTES
        total += utf8Bytes("createdAt") + TIMESTAMP_FIELD_BYTES + FIELD_OVERHEAD_BYTES
        total += utf8Bytes("updatedAt") + TIMESTAMP_FIELD_BYTES + FIELD_OVERHEAD_BYTES

        // questions array
        total += utf8Bytes("questions") + FIELD_OVERHEAD_BYTES
        questions.forEach { q ->
            total += estimateQuestionBytes(q)
        }
        return total
    }

    fun prepareSolvedPayload(
        metadata: DocumentMetadataSnapshot,
        questions: List<SolvedQuestion>,
        safeLimitBytes: Int = SAFE_DOCUMENT_BYTES,
        hardLimitBytes: Int = HARD_LIMIT_BYTES,
    ): PreparedPaperPayload {
        // Pass 1: minify valid JSON whitespace without modifying or truncating any content.
        val working = questions.map { q ->
            val compact = if (q.blocksJson.isNotBlank()) minifyJsonSafely(q.blocksJson) else ""
            if (compact != q.blocksJson) q.copy(blocksJson = compact) else q
        }.toMutableList()

        var droppedCount = 0
        var estimated = estimateDocumentBytes(metadata, working)

        // Pass 2: progressively drop blocksJson from the largest question while folding
        // all block content into steps so zero solution text is ever lost.
        while (estimated > safeLimitBytes) {
            val largestIdx = working.indices
                .filter { working[it].blocksJson.isNotBlank() }
                .maxByOrNull { utf8Bytes(working[it].blocksJson) }
                ?: break

            working[largestIdx] = foldBlocksIntoStepsAndClearJson(working[largestIdx])
            droppedCount++
            estimated = estimateDocumentBytes(metadata, working)
        }

        return PreparedPaperPayload(
            questions = working.toList(),
            estimatedDocumentBytes = estimated,
            droppedBlocksCount = droppedCount,
            exceedsHardLimit = estimated > hardLimitBytes,
        )
    }

    /**
     * Used exclusively after Firestore rejects a write specifically with INVALID_ARGUMENT
     * for exceeding the maximum document size.
     */
    fun dropAllBlocksJsonLosslessly(
        metadata: DocumentMetadataSnapshot,
        questions: List<SolvedQuestion>,
        hardLimitBytes: Int = HARD_LIMIT_BYTES,
    ): PreparedPaperPayload {
        var droppedCount = 0
        val folded = questions.map { q ->
            if (q.blocksJson.isNotBlank()) {
                droppedCount++
                foldBlocksIntoStepsAndClearJson(q)
            } else {
                q
            }
        }
        val estimated = estimateDocumentBytes(metadata, folded)
        return PreparedPaperPayload(
            questions = folded,
            estimatedDocumentBytes = estimated,
            droppedBlocksCount = droppedCount,
            exceedsHardLimit = estimated > hardLimitBytes,
        )
    }

    /**
     * Returns true ONLY when the failure is a Firestore INVALID_ARGUMENT error explicitly
     * reporting that the document exceeds the maximum allowed size (1 MiB).
     * Never matches network errors, permission errors, cancellation, or unrelated invalid args.
     */
    fun isDocumentSizeExceededError(error: Throwable?): Boolean {
        if (error == null) return false
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull() ?: return false
        if (firestoreError.code != FirebaseFirestoreException.Code.INVALID_ARGUMENT) {
            return false
        }
        val msg = firestoreError.message.orEmpty().lowercase()
        return SIZE_ERROR_PHRASES.any { phrase -> phrase in msg }
    }

    internal fun foldBlocksIntoStepsAndClearJson(question: SolvedQuestion): SolvedQuestion {
        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = question.blocksJson,
            steps = question.steps,
            finalAnswer = question.finalAnswer,
            questionText = question.questionText,
            questionType = question.questionType,
        )
        val blockEntries = AdaptiveSolutionParser.toReadableSteps(parsed.blocks)
        val existingNormalized = question.steps.map(::normalizeForDedup).toMutableSet()
        val mergedSteps = question.steps.toMutableList()
        blockEntries.forEach { entry ->
            val norm = normalizeForDedup(entry)
            if (norm.isNotEmpty() && existingNormalized.add(norm)) {
                mergedSteps.add(entry)
            }
        }
        return question.copy(
            steps = mergedSteps,
            blocksJson = "",
        )
    }

    internal fun minifyJsonSafely(rawJson: String): String {
        val trimmed = rawJson.trim()
        return try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed).toString()
                trimmed.startsWith("{") -> JSONObject(trimmed).toString()
                else -> trimmed
            }
        } catch (_: Exception) {
            trimmed
        }
    }

    private fun estimateQuestionBytes(q: SolvedQuestion): Int {
        var size = MAP_ELEMENT_OVERHEAD_BYTES
        size += stringFieldBytes("number", q.number)
        size += stringFieldBytes("questionText", q.questionText)
        size += stringFieldBytes("finalAnswer", q.finalAnswer)
        size += stringFieldBytes("confidenceNote", q.confidenceNote)
        if (q.questionType.isNotEmpty()) {
            size += stringFieldBytes("questionType", q.questionType)
        }
        if (q.blocksJson.isNotEmpty()) {
            size += stringFieldBytes("blocksJson", q.blocksJson)
        }
        if (q.academicDomain.isNotEmpty()) {
            size += stringFieldBytes("academicDomain", q.academicDomain)
        }
        if (q.taskIntent.isNotEmpty()) {
            size += stringFieldBytes("taskIntent", q.taskIntent)
        }
        if (q.verificationStatus.isNotEmpty()) {
            size += stringFieldBytes("verificationStatus", q.verificationStatus)
        }
        if (q.verificationSummaryJson.isNotEmpty()) {
            size += stringFieldBytes("verificationSummaryJson", q.verificationSummaryJson)
        }
        if (q.correctionSummaryJson.isNotEmpty()) {
            size += stringFieldBytes("correctionSummaryJson", q.correctionSummaryJson)
        }
        if (q.visualUncertaintyLevel.isNotEmpty()) {
            size += stringFieldBytes("visualUncertaintyLevel", q.visualUncertaintyLevel)
        }
        if (q.hasUnverifiedScope) {
            size += utf8Bytes("hasUnverifiedScope") + FIELD_OVERHEAD_BYTES + 1
        }
        if (q.presentationProfileId.isNotEmpty()) {
            size += stringFieldBytes("presentationProfileId", q.presentationProfileId)
        }
        size += utf8Bytes("steps") + FIELD_OVERHEAD_BYTES
        q.steps.forEach { step ->
            size += utf8Bytes(step) + STRING_NULL_OVERHEAD_BYTES + 4
        }
        return size
    }

    private fun stringFieldBytes(key: String, value: String): Int =
        utf8Bytes(key) + utf8Bytes(value) + FIELD_OVERHEAD_BYTES + STRING_NULL_OVERHEAD_BYTES

    private fun utf8Bytes(value: String): Int =
        value.toByteArray(Charsets.UTF_8).size

    private fun normalizeForDedup(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()
}
