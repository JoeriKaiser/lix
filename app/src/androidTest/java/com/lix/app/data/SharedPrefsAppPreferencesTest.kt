package com.lix.app.data

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsAppPreferencesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefsName = "lix_prefs_test_isolated"

    @After
    fun tearDown() {
        context.deleteSharedPreferences(prefsName)
    }

    @Test
    fun proficiencyLevelsAndVoicesStayScopedPerLanguage() {
        val prefs = SharedPrefsAppPreferences(context, prefsName)

        prefs.setLanguageCode(TargetLanguage.MANDARIN.code)
        prefs.setLevelId(ProficiencyLevel.ELEMENTARY.id)
        // Saving the default voice for Mandarin must not pin Mandarin's voice onto other languages.
        prefs.setVoiceName(TargetLanguage.MANDARIN.defaultVoiceName)

        prefs.setLanguageCode(TargetLanguage.SPANISH.code)
        assertEquals(ProficiencyLevel.ZERO.id, prefs.getLevelId())
        assertEquals(TargetLanguage.SPANISH.defaultVoiceName, prefs.getVoiceName())

        prefs.setLevelId(ProficiencyLevel.CONVERSATIONAL.id)
        prefs.setVoiceName("Fenrir")

        prefs.setLanguageCode(TargetLanguage.JAPANESE.code)
        assertEquals(ProficiencyLevel.ZERO.id, prefs.getLevelId())
        assertEquals(TargetLanguage.JAPANESE.defaultVoiceName, prefs.getVoiceName())

        prefs.setLanguageCode(TargetLanguage.MANDARIN.code)
        assertEquals(ProficiencyLevel.ELEMENTARY.id, prefs.getLevelId())
        assertEquals(TargetLanguage.MANDARIN.defaultVoiceName, prefs.getVoiceName())

        prefs.setLanguageCode(TargetLanguage.SPANISH.code)
        assertEquals(ProficiencyLevel.CONVERSATIONAL.id, prefs.getLevelId())
        assertEquals("Fenrir", prefs.getVoiceName())
    }

    @Test
    fun legacyGlobalLevelMigratesOnlyToActiveLanguage() {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit(commit = true) {
            putString("target_language", TargetLanguage.MANDARIN.code)
            putString("proficiency_level", ProficiencyLevel.BEGINNER.id)
            putString("gemini_voice_name", TargetLanguage.MANDARIN.defaultVoiceName)
        }

        val prefs = SharedPrefsAppPreferences(context, prefsName)
        assertEquals(ProficiencyLevel.BEGINNER.id, prefs.getLevelId())
        assertEquals(TargetLanguage.MANDARIN.defaultVoiceName, prefs.getVoiceName())

        prefs.setLanguageCode(TargetLanguage.SPANISH.code)
        assertEquals(ProficiencyLevel.ZERO.id, prefs.getLevelId())
        assertEquals(TargetLanguage.SPANISH.defaultVoiceName, prefs.getVoiceName())
    }
}
