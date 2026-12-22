package com.example.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.smartPaperDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "smart_paper_prefs"
)

data class LocalAppPreferences(
    val deviceLabel: String,
    val activeSessionId: String,
    val preferredLanguage: PreferredLanguage,
    val detectionSettings: DetectionSettings,
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val DEVICE_LABEL = stringPreferencesKey("device_label")
        val ACTIVE_SESSION_ID = stringPreferencesKey("active_session_id")
        val PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        val FOCUS_THRESHOLD = doublePreferencesKey("focus_threshold")
        val STABILITY_FRAMES = intPreferencesKey("stability_frames")
        val DUPLICATE_HAMMING = intPreferencesKey("duplicate_hamming")
    }

    private val defaultDeviceLabel: String = buildString {
        val model = Build.MODEL.orEmpty().trim()
        append(if (model.isNotBlank()) model else "Android Device")
    }.take(40)

    val preferencesFlow: Flow<LocalAppPreferences> = context.smartPaperDataStore.data.map { prefs ->
        LocalAppPreferences(
            deviceLabel = prefs[Keys.DEVICE_LABEL]?.takeIf { it.isNotBlank() } ?: defaultDeviceLabel,
            activeSessionId = prefs[Keys.ACTIVE_SESSION_ID].orEmpty(),
            preferredLanguage = PreferredLanguage.fromRaw(prefs[Keys.PREFERRED_LANGUAGE]),
            detectionSettings = DetectionSettings(
                focusThreshold = prefs[Keys.FOCUS_THRESHOLD] ?: 85.0,
                stabilityFramesRequired = (prefs[Keys.STABILITY_FRAMES] ?: 5).coerceIn(2, 12),
                duplicateHammingThreshold = (prefs[Keys.DUPLICATE_HAMMING] ?: 8).coerceIn(2, 18),
            )
        )
    }

    suspend fun setDeviceLabel(label: String) {
        val clean = label.trim().take(40)
        if (clean.isEmpty()) return
        context.smartPaperDataStore.edit { it[Keys.DEVICE_LABEL] = clean }
    }

    suspend fun setActiveSessionId(sessionId: String) {
        context.smartPaperDataStore.edit { it[Keys.ACTIVE_SESSION_ID] = sessionId.trim() }
    }

    suspend fun setPreferredLanguage(language: PreferredLanguage) {
        context.smartPaperDataStore.edit { it[Keys.PREFERRED_LANGUAGE] = language.name }
    }

    suspend fun updateDetectionSettings(settings: DetectionSettings) {
        context.smartPaperDataStore.edit {
            it[Keys.FOCUS_THRESHOLD] = settings.focusThreshold.coerceIn(25.0, 260.0)
            it[Keys.STABILITY_FRAMES] = settings.stabilityFramesRequired.coerceIn(2, 12)
            it[Keys.DUPLICATE_HAMMING] = settings.duplicateHammingThreshold.coerceIn(2, 18)
        }
    }
}
