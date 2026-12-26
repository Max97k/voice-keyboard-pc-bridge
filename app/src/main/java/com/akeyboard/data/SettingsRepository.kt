// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class UserSettings(
    val selectedModelId: String = SettingsRepository.DEFAULT_MODEL_ID,
    val languageCodes: List<String> = SettingsRepository.DEFAULT_LANGUAGE_CODES,
    val smartModeEnabled: Boolean = true,
    val disclosureAccepted: Boolean = false,
    val lastRemoteDeviceAddress: String? = null,
    val lastRemoteDeviceName: String? = null,
    val remotePreferBuiltInMic: Boolean = true,
    val tapToTalkEnabled: Boolean = false,
    val pendingRemoteText: String = "",
    val floatingBubbleOnRight: Boolean = true,
    val floatingBubbleYFraction: Float = SettingsRepository.DEFAULT_BUBBLE_Y_FRACTION,
    val pcGuideDismissed: Boolean = false
)

class SettingsRepository(private val dataStore: DataStore<Preferences>) {

    val settings: Flow<UserSettings> = dataStore.data.map { prefs ->
        val rawLang = prefs[KEY_LANGUAGE_CODES]
        val langs = when {
            rawLang == null -> DEFAULT_LANGUAGE_CODES
            rawLang.isBlank() -> emptyList()
            else -> rawLang.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        UserSettings(
            selectedModelId = prefs[KEY_SELECTED_MODEL] ?: DEFAULT_MODEL_ID,
            languageCodes = langs,
            smartModeEnabled = prefs[KEY_SMART_MODE] ?: true,
            disclosureAccepted = prefs[KEY_DISCLOSURE_ACCEPTED] ?: false,
            lastRemoteDeviceAddress = prefs[KEY_LAST_REMOTE_ADDRESS],
            lastRemoteDeviceName = prefs[KEY_LAST_REMOTE_NAME],
            remotePreferBuiltInMic = prefs[KEY_REMOTE_PREFER_BUILT_IN_MIC] ?: true,
            tapToTalkEnabled = prefs[KEY_TAP_TO_TALK] ?: false,
            pendingRemoteText = prefs[KEY_PENDING_REMOTE_TEXT].orEmpty(),
            floatingBubbleOnRight = prefs[KEY_FLOATING_BUBBLE_ON_RIGHT] ?: true,
            floatingBubbleYFraction = (prefs[KEY_FLOATING_BUBBLE_Y_FRACTION] ?: DEFAULT_BUBBLE_Y_FRACTION)
                .coerceIn(0f, 1f),
            pcGuideDismissed = prefs[KEY_PC_GUIDE_DISMISSED] ?: false
        )
    }

    suspend fun setSelectedModelId(modelId: String) {
        dataStore.edit { it[KEY_SELECTED_MODEL] = modelId.removePrefix("models/") }
    }

    suspend fun setLanguageCodes(codes: List<String>) {
        dataStore.edit { it[KEY_LANGUAGE_CODES] = codes.joinToString(",") }
    }

    suspend fun setSmartModeEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_SMART_MODE] = enabled }
    }

    suspend fun setDisclosureAccepted(accepted: Boolean) {
        dataStore.edit { it[KEY_DISCLOSURE_ACCEPTED] = accepted }
    }

    suspend fun setLastRemoteDevice(address: String?, name: String?) {
        dataStore.edit { prefs ->
            if (address == null) {
                prefs.remove(KEY_LAST_REMOTE_ADDRESS)
            } else {
                prefs[KEY_LAST_REMOTE_ADDRESS] = address
            }
            if (name == null) {
                prefs.remove(KEY_LAST_REMOTE_NAME)
            } else {
                prefs[KEY_LAST_REMOTE_NAME] = name
            }
        }
    }

    suspend fun setRemotePreferBuiltInMic(preferBuiltIn: Boolean) {
        dataStore.edit { it[KEY_REMOTE_PREFER_BUILT_IN_MIC] = preferBuiltIn }
    }

    suspend fun setTapToTalkEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_TAP_TO_TALK] = enabled }
    }

    suspend fun setPendingRemoteText(text: String) {
        dataStore.edit { prefs ->
            val trimmed = if (text.length > MAX_PERSISTED_PENDING_CHARS) {
                text.take(MAX_PERSISTED_PENDING_CHARS)
            } else {
                text
            }
            if (trimmed.isEmpty()) {
                prefs.remove(KEY_PENDING_REMOTE_TEXT)
            } else {
                prefs[KEY_PENDING_REMOTE_TEXT] = trimmed
            }
        }
    }

    suspend fun setFloatingBubblePosition(onRight: Boolean, yFraction: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_FLOATING_BUBBLE_ON_RIGHT] = onRight
            prefs[KEY_FLOATING_BUBBLE_Y_FRACTION] = yFraction.coerceIn(0f, 1f)
        }
    }

    suspend fun setPcGuideDismissed(dismissed: Boolean) {
        dataStore.edit { it[KEY_PC_GUIDE_DISMISSED] = dismissed }
    }

    companion object {
        const val DEFAULT_MODEL_ID = "gemini-3.5-transcribe-live"
        const val DEFAULT_BUBBLE_Y_FRACTION = 0.35f
        const val MAX_PERSISTED_PENDING_CHARS = 32_768
        val DEFAULT_LANGUAGE_CODES = listOf("zh-TW")

        private val KEY_SELECTED_MODEL = stringPreferencesKey("selected_model_id")
        private val KEY_LANGUAGE_CODES = stringPreferencesKey("transcription_language_codes")
        private val KEY_SMART_MODE = booleanPreferencesKey("smart_transcription_enabled")
        private val KEY_DISCLOSURE_ACCEPTED = booleanPreferencesKey("disclosure_accepted")
        private val KEY_LAST_REMOTE_ADDRESS = stringPreferencesKey("last_remote_device_address")
        private val KEY_LAST_REMOTE_NAME = stringPreferencesKey("last_remote_device_name")
        private val KEY_REMOTE_PREFER_BUILT_IN_MIC = booleanPreferencesKey("remote_prefer_built_in_mic")
        private val KEY_TAP_TO_TALK = booleanPreferencesKey("tap_to_talk_enabled")
        private val KEY_PENDING_REMOTE_TEXT = stringPreferencesKey("pending_remote_text")
        private val KEY_FLOATING_BUBBLE_ON_RIGHT = booleanPreferencesKey("floating_bubble_on_right")
        private val KEY_FLOATING_BUBBLE_Y_FRACTION = floatPreferencesKey("floating_bubble_y_fraction")
        private val KEY_PC_GUIDE_DISMISSED = booleanPreferencesKey("pc_guide_dismissed")
    }
}
