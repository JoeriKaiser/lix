package com.lix.app.pedagogy

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MandarinTutorCoverageTest {
    private val coverage = MandarinTutorCoverage(
        MandarinPhoneticsEngine(mapOf("好吃" to "hao3 chi1", "下雨" to "xia4 yu3", "点单" to "dian3 dan1")),
    )
    private val english = BridgeLanguage.ENGLISH
    private val french = BridgeLanguage.FRENCH
    private val tired = StarterCurriculum.seedItems().single {
        it.languageCode == TargetLanguage.MANDARIN.code && it.targetScript == "我很累"
    }

    @Test
    fun `whole backchannels count but fragments inside unfamiliar Mandarin do not`() {
        val result = coverage.evaluate("好。好吃！好 吧。好的！", emptyList(), english)

        assertEquals(7, result.total)
        assertEquals(3, result.covered)
        assertEquals(3, result.unknown)
        assertTrue(result.needsRepair)
    }

    @Test
    fun `match the full practiced chunk before segmenting gaps without granting its characters separately`() {
        val pronoun = tired.copy(id = "zh-CN:wo", targetScript = "我")
        val result = coverage.evaluate("我很累下雨。累。", listOf(pronoun, tired), english)

        assertEquals(6, result.total)
        assertEquals(3, result.covered)
        assertEquals(2, result.unknown)
        assertTrue(result.needsRepair)
        assertFalse(coverage.evaluate("好！我很累。", listOf(tired), english).needsRepair)
    }

    @Test
    fun `unrelated bridge words do not gloss the rain cue`() {
        for (text in listOf("下雨。Cold evening.", "下雨, let's sit inside!", "下雨。It means rain.")) {
            val result = coverage.evaluate(text, emptyList(), english)

            assertEquals(1, result.unknown)
            assertFalse(text, result.gloss)
            assertTrue(text, result.needsRepair)
        }
    }

    @Test
    fun `direct links in the selected bridge can explain a phrase but cannot rescue a different clause`() {
        val mixed = coverage.evaluate("下雨 means it's raining. 点单, shall we sit?", emptyList(), english)

        assertEquals(0, mixed.covered)
        assertEquals(2, mixed.unknown)
        assertTrue(mixed.gloss)
        assertTrue(mixed.needsRepair)

        for (text in listOf("«下雨», ça veut dire qu'il pleut.", "Pour dire 'il pleut', on dit 下雨.")) {
            val explained = coverage.evaluate(text, emptyList(), french)

            assertEquals(1, explained.unknown)
            assertTrue(text, explained.gloss)
            assertFalse(text, explained.needsRepair)
            assertTrue(text, coverage.evaluate(text, emptyList(), english).needsRepair)
        }

        val session34Gloss = coverage.evaluate("To say \"I want,\" use 下雨.", emptyList(), english)
        assertTrue(session34Gloss.gloss)
        assertFalse(session34Gloss.needsRepair)

        val frenchUseGloss = coverage.evaluate("Pour dire 'il pleut', utilisez 下雨.", emptyList(), french)
        assertTrue(frenchUseGloss.gloss)
        assertFalse(frenchUseGloss.needsRepair)
    }
}
