package com.lix.app.data

import android.content.Context
import androidx.core.content.edit
import com.lix.app.BuildConfig
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.transport.gemini.GeminiLiveConfig

class SharedPrefsAppPreferences(
    context: Context,
    prefsName: String = PREFS_NAME,
) : AppPreferencesPort {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    init {
        migrateLegacyPerLanguageKeys()
    }

    private fun migrateLegacyPerLanguageKeys() {
        val activeLang = getLanguageCode()
        val levelMigrated = prefs.getBoolean(KEY_LEVEL_MIGRATED, false)
        val voiceMigrated = prefs.getBoolean(KEY_VOICE_MIGRATED, false)
        if (levelMigrated && voiceMigrated) return

        prefs.edit {
            if (!levelMigrated) {
                val legacyLevel = prefs.getString(KEY_LEVEL_ID, null)?.trim().orEmpty()
                val scopedLevelKey = levelKeyFor(activeLang)
                if (legacyLevel.isNotEmpty() && !prefs.contains(scopedLevelKey)) {
                    putString(scopedLevelKey, legacyLevel)
                }
                putBoolean(KEY_LEVEL_MIGRATED, true)
            }
            if (!voiceMigrated) {
                val legacyVoice = prefs.getString(KEY_VOICE_NAME, null)?.trim().orEmpty()
                val scopedVoiceKey = voiceKeyFor(activeLang)
                val defaultVoice = TargetLanguage.fromCode(activeLang).defaultVoiceName
                if (legacyVoice.isNotEmpty() && legacyVoice != defaultVoice && !prefs.contains(scopedVoiceKey)) {
                    putString(scopedVoiceKey, legacyVoice)
                }
                putBoolean(KEY_VOICE_MIGRATED, true)
            }
        }
    }

    override fun getApiKey(): String {
        val saved = prefs.getString(KEY_API_KEY, null)?.trim().orEmpty()
        return saved.ifEmpty { BuildConfig.GEMINI_API_KEY.trim() }
    }

    override fun setApiKey(key: String) {
        prefs.edit { putString(KEY_API_KEY, key.trim()) }
    }

    override fun getModelId(): String =
        prefs.getString(KEY_MODEL_ID, null)?.trim().orEmpty().ifEmpty {
            GeminiLiveConfig.DEFAULT_MODEL_ID
        }

    override fun setModelId(modelId: String) {
        val cleaned = modelId.trim()
        prefs.edit {
            if (cleaned.isEmpty()) {
                remove(KEY_MODEL_ID)
            } else {
                putString(KEY_MODEL_ID, cleaned)
            }
        }
    }

    override fun getVoiceName(): String {
        val langCode = getLanguageCode()
        return prefs.getString(voiceKeyFor(langCode), null)?.trim().orEmpty().ifEmpty {
            TargetLanguage.fromCode(langCode).defaultVoiceName
        }
    }

    override fun setVoiceName(voiceName: String) {
        val langCode = getLanguageCode()
        val cleaned = voiceName.trim()
        val defaultVoice = TargetLanguage.fromCode(langCode).defaultVoiceName
        prefs.edit {
            if (cleaned.isEmpty() || cleaned == defaultVoice) {
                remove(voiceKeyFor(langCode))
            } else {
                putString(voiceKeyFor(langCode), cleaned)
            }
            putBoolean(KEY_VOICE_MIGRATED, true)
        }
    }

    override fun getLanguageCode(): String =
        prefs.getString(KEY_LANGUAGE_CODE, TargetLanguage.MANDARIN.code) ?: TargetLanguage.MANDARIN.code

    override fun setLanguageCode(code: String) {
        prefs.edit { putString(KEY_LANGUAGE_CODE, code) }
    }

    override fun getBridgeLanguageCode(): String =
        prefs.getString(KEY_BRIDGE_LANGUAGE_CODE, BridgeLanguage.ENGLISH.code) ?: BridgeLanguage.ENGLISH.code

    override fun setBridgeLanguageCode(code: String) {
        prefs.edit { putString(KEY_BRIDGE_LANGUAGE_CODE, code) }
    }

    override fun getLevelId(): String =
        prefs.getString(levelKeyFor(getLanguageCode()), ProficiencyLevel.ZERO.id) ?: ProficiencyLevel.ZERO.id

    override fun setLevelId(levelId: String) {
        prefs.edit {
            putString(levelKeyFor(getLanguageCode()), levelId)
            putBoolean(KEY_LEVEL_MIGRATED, true)
        }
    }

    override fun isSpeakerphoneEnabled(): Boolean =
        prefs.getBoolean(KEY_SPEAKERPHONE, true)

    override fun setSpeakerphoneEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SPEAKERPHONE, enabled) }
    }

    override fun isSilenceGateEnabled(): Boolean =
        prefs.getBoolean(KEY_SILENCE_GATE, true)

    override fun setSilenceGateEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SILENCE_GATE, enabled) }
    }

    companion object {
        private const val PREFS_NAME = "lix_prefs"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL_ID = "gemini_model_id"
        private const val KEY_VOICE_NAME = "gemini_voice_name"
        private const val KEY_LANGUAGE_CODE = "target_language"
        private const val KEY_BRIDGE_LANGUAGE_CODE = "bridge_language"
        private const val KEY_LEVEL_ID = "proficiency_level"
        private const val KEY_LEVEL_MIGRATED = "proficiency_level_per_language_v1"
        private const val KEY_VOICE_MIGRATED = "gemini_voice_name_per_language_v1"
        private const val KEY_SPEAKERPHONE = "speakerphone_enabled"
        private const val KEY_SILENCE_GATE = "silence_gate_enabled"

        private fun levelKeyFor(languageCode: String): String = "${KEY_LEVEL_ID}_$languageCode"
        private fun voiceKeyFor(languageCode: String): String = "${KEY_VOICE_NAME}_$languageCode"
    }
}
