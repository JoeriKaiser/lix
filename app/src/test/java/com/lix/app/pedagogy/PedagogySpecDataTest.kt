package com.lix.app.pedagogy

import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ScriptTier
import com.lix.app.fakes.testSkillItem
import com.lix.app.phonetics.AnnotatedSegment
import com.lix.app.phonetics.MandarinPhoneticsEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Data-driven specification tests backed by human-auditable JSON tables under src/test/resources/specs/.
 */
class PedagogySpecDataTest {
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class SandhiSpecCase(
        val id: String,
        val input: String,
        val expectedSurfacePinyin: String,
        val expectedSurfaceTones: List<Int>,
    )

    @Serializable
    private data class FsrsSpecCase(
        val id: String,
        val initialStage: String,
        val initialStreak: Int,
        val initialMedianOnsetMs: Int,
        val elapsedHours: Long,
        val passed: Boolean,
        val assisted: Boolean,
        val onsetMs: Int,
        val expectedStage: String,
        val expectedStreak: Int,
        val expectedScriptTier: String,
        val expectedMedianOnsetMs: Int? = null,
    )

    @Test
    fun `mandarin sandhi spec table matches bundled offline lexicon`() {
        val lexiconFile = File("src/main/assets/lexicon/mandarin_pinyin.tsv")
        assertTrue("Missing lexicon asset: ${lexiconFile.absolutePath}", lexiconFile.exists())
        val engine = lexiconFile.bufferedReader().use { MandarinPhoneticsEngine.fromReader(it) }

        val raw = javaClass.classLoader!!.getResourceAsStream("specs/mandarin_sandhi_specs.json")
            ?.bufferedReader()?.readText()
        assertNotNull("Missing specs/mandarin_sandhi_specs.json", raw)
        val cases = json.decodeFromString(ListSerializer(SandhiSpecCase.serializer()), raw!!)
        assertTrue(cases.isNotEmpty())

        for (spec in cases) {
            val run = engine.annotate(spec.input).filterIsInstance<AnnotatedSegment.MandarinRun>().single()
            assertEquals("[${spec.id}] surfacePinyin mismatch", spec.expectedSurfacePinyin, run.surfacePinyin)
            assertEquals(
                "[${spec.id}] surfaceTones mismatch",
                spec.expectedSurfaceTones,
                run.syllables.map { it.surfaceTone },
            )
        }
    }

    @Test
    fun `fsrs spoken grading spec table holds across all boundary cases`() {
        val raw = javaClass.classLoader!!.getResourceAsStream("specs/fsrs_grading_specs.json")
            ?.bufferedReader()?.readText()
        assertNotNull("Missing specs/fsrs_grading_specs.json", raw)
        val cases = json.decodeFromString(ListSerializer(FsrsSpecCase.serializer()), raw!!)
        assertTrue(cases.isNotEmpty())

        val baseReviewMs = 1_700_000_000_000L
        for (spec in cases) {
            val item = testSkillItem(
                id = "zh-CN:${spec.id}",
                targetScript = "咖啡",
                phonetic = "kā fēi",
                glossEn = "coffee",
                masteryStage = MasteryStage.valueOf(spec.initialStage),
                stabilityDays = if (spec.initialStage == "NEW") 0.0 else 1.0,
                lastReviewMs = baseReviewMs,
                coldRecallStreak = spec.initialStreak,
                medianOnsetMs = spec.initialMedianOnsetMs,
            )
            val grade = SpokenFsrsScheduler.inferGrade(
                passed = spec.passed,
                requiredHintOrPrompt = spec.assisted,
                onsetMs = spec.onsetMs,
            )
            val nowMs = baseReviewMs + (spec.elapsedHours * 3_600_000L)
            val updated = SpokenFsrsScheduler.scheduleReview(
                item = item,
                grade = grade,
                nowMs = nowMs,
                onsetMs = spec.onsetMs,
            )
            assertEquals("[${spec.id}] masteryStage mismatch", MasteryStage.valueOf(spec.expectedStage), updated.masteryStage)
            assertEquals("[${spec.id}] coldRecallStreak mismatch", spec.expectedStreak, updated.coldRecallStreak)
            assertEquals("[${spec.id}] scriptTier mismatch", ScriptTier.valueOf(spec.expectedScriptTier), updated.scriptTier)
            spec.expectedMedianOnsetMs?.let { expectedOnset ->
                assertEquals("[${spec.id}] medianOnsetMs mismatch", expectedOnset, updated.medianOnsetMs)
            }
        }
    }
}
