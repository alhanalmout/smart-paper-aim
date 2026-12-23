package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class PreferredLanguage(val code: String, val label: String) {
    AUTO("AUTO", "Auto"),
    ENGLISH("ENGLISH", "English"),
    ARABIC("ARABIC", "العربية");

    companion object {
        fun fromRaw(raw: String?): PreferredLanguage =
            entries.firstOrNull { it.name == raw || it.code == raw } ?: AUTO
    }
}

enum class CaptureSource(val label: String) {
    CAMERA_AUTO("Auto Scan"),
    CAMERA_MANUAL("Manual"),
    PHOTO_PICKER("Imported");

    companion object {
        fun fromRaw(raw: String?): CaptureSource =
            entries.firstOrNull { it.name == raw } ?: CAMERA_AUTO
    }
}

enum class PaperStatus(val label: String) {
    SOLVING("Solving"),
    SOLVED("Solved"),
    FAILED("Failed");

    companion object {
        fun fromRaw(raw: String?): PaperStatus =
            entries.firstOrNull { it.name == raw } ?: FAILED
    }
}

enum class DetectionPhase {
    STOPPED,
    SEARCHING,
    LOW_FOCUS,
    STABILIZING,
    DUPLICATE,
    READY_TO_CAPTURE,
    CAPTURING,
    COOLDOWN
}

@Keep
@IgnoreExtraProperties
data class UserSettings(
    @DocumentId val id: String = "",
    val userId: String = "",
    val deviceLabel: String = "",
    val activeSessionId: String = "",
    val preferredLanguage: String = PreferredLanguage.AUTO.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class StudySession(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val name: String = "",
    val joinPin: String = "",
    val lastJoinPin: String = "",
    val memberUids: List<String> = emptyList(),
    val paperCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class SolvedQuestion(
    val number: String = "",
    val questionText: String = "",
    val finalAnswer: String = "",
    val steps: List<String> = emptyList(),
    val confidenceNote: String = "",
    val questionType: String = "",
    val blocksJson: String = "",
    val academicDomain: String = "",
    val taskIntent: String = "",
    val verificationStatus: String = "",
    val verificationSummaryJson: String = "",
    val correctionSummaryJson: String = "",
    val visualUncertaintyLevel: String = "",
    val hasUnverifiedScope: Boolean = false,
    val presentationProfileId: String = "",
)

@Keep
@IgnoreExtraProperties
data class PaperCapture(
    @DocumentId val id: String = "",
    val sessionId: String = "",
    val authorUid: String = "",
    val deviceLabel: String = "",
    val memberUids: List<String> = emptyList(),
    val imageHash: String = "",
    val source: String = CaptureSource.CAMERA_AUTO.name,
    val status: String = PaperStatus.SOLVING.name,
    val subject: String = "",
    val language: String = PreferredLanguage.AUTO.name,
    val title: String = "",
    val sharpnessScore: Double = 0.0,
    val questions: List<SolvedQuestion> = emptyList(),
    val errorMessage: String? = null,
    val localImagePath: String? = null,
    val pipelineTraceSummary: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class DetectionSettings(
    val focusThreshold: Double = 85.0,
    val stabilityFramesRequired: Int = 5,
    val duplicateHammingThreshold: Int = 8,
    val maxMotionDiff: Float = 7.0f,
)

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class DetectionSnapshot(
    val phase: DetectionPhase = DetectionPhase.STOPPED,
    val paperFound: Boolean = false,
    val paperBounds: NormalizedRect? = null,
    val visibilityScore: Float = 0f,
    val sharpnessScore: Double = 0.0,
    val focusMet: Boolean = false,
    val motionDiff: Float = 0f,
    val stabilityProgress: Float = 0f,
    val currentHashHex: String = "",
    val closestHammingDistance: Int? = null,
    val statusMessage: String = "Monitor stopped",
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
