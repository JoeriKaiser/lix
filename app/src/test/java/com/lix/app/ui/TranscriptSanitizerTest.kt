package com.lix.app.ui

import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptSanitizerTest {
    private val phonetics = MandarinPhoneticsEngine(emptyMap())

    @Test
    fun stripsQuotesWrappingHanziRuns() {
        assertEquals(
            "Say 咖啡 or 冰的!",
            sanitizeMandarinDisplayText("Say \"咖啡\" or “冰的”!", phonetics),
        )
    }

    @Test
    fun stripsRedundantToneMarkedAndNumberedPinyinAfterHanzi() {
        assertEquals(
            "Try 咖啡 or 我要 or 西安.",
            sanitizeMandarinDisplayText("Try 咖啡 (kāfēi) or 我要 (wo3 yao4) or 西安 (Xī'ān).", phonetics),
        )
    }

    @Test
    fun preservesEnglishAndAccentedFrenchGlossesInParentheses() {
        assertEquals(
            "Say 咖啡 (coffee) or 咖啡 (café) or 冰的 (glacé) or 对不起 (désolé).",
            sanitizeMandarinDisplayText(
                "Say 咖啡 (coffee) or 咖啡 (café) or 冰的 (glacé) or 对不起 (désolé).",
                phonetics,
            ),
        )
    }

    @Test
    fun preservesCombinedPinyinAndGlossParentheticals() {
        assertEquals(
            "Say 咖啡 (kāfēi, coffee).",
            sanitizeMandarinDisplayText("Say 咖啡 (kāfēi, coffee).", phonetics),
        )
    }
}
