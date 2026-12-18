package com.lix.app.pedagogy

import com.lix.app.domain.model.FsrsGrade
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SkillItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenFsrsSchedulerTest {

    private val hourMs = 3_600_000L
    private val t0 = 86_400_000L
    private val newItem = SkillItem(
        id = "zh-CN:wo_yao",
        languageCode = "zh-CN",
        targetScript = "我要",
        phonetic = "wǒ yào",
        sandhiPhonetic = "wǒ yào",
        glossEn = "I want",
        glossFr = "Je veux",
        partOfSpeech = PartOfSpeech.FRAME,
        themeId = "zh_cafe",
        spokenDurationMs = 750,
        difficulty = SpokenFsrsScheduler.defaultDifficulty("zh-CN"),
    )

    @Test
    fun `requires two cross-session cold recalls to graduate and adapts script tier progressively`() {
        assertFalse(SpokenFsrsScheduler.isCrossSession(newItem, t0))
        var item = SpokenFsrsScheduler.scheduleReview(newItem, FsrsGrade.GOOD, nowMs = t0, onsetMs = 1_500)
        assertEquals(0, item.coldRecallStreak)
        assertEquals(MasteryStage.LEARNING, item.masteryStage)
        assertEquals(ScriptTier.AUDIO_FIRST, item.scriptTier)
        assertTrue(item.dueAtMs - t0 in (16 * hourMs)..(24 * hourMs))

        val t1 = t0 + 16 * hourMs
        assertFalse(SpokenFsrsScheduler.isCrossSession(item, t1 - 1))
        val early = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.GOOD, nowMs = t1 - 1, onsetMs = 1)
        assertEquals(0, early.coldRecallStreak)
        assertEquals(MasteryStage.LEARNING, early.masteryStage)

        assertTrue(SpokenFsrsScheduler.isCrossSession(item, t1))
        item = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.GOOD, nowMs = t1, onsetMs = 3_000)
        assertEquals(t1, item.lastReviewMs)
        assertEquals(MasteryStage.CONSOLIDATING, item.masteryStage)
        assertEquals(1, item.coldRecallStreak)
        assertEquals(ScriptTier.DELAYED_PHONETIC, item.scriptTier)

        val t2 = t1 + 16 * hourMs
        item = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.EASY, nowMs = t2, onsetMs = 2_000)
        assertEquals(MasteryStage.GRADUATED, item.masteryStage)
        assertEquals(2, item.coldRecallStreak)
        assertEquals(ScriptTier.RUBY, item.scriptTier)
    }

    @Test
    fun `only known onsets through three seconds qualify and easy requires spontaneous reuse within two`() {
        fun grade(onsetMs: Int, spontaneous: Boolean = false) = SpokenFsrsScheduler.inferGrade(
            passed = true,
            requiredHintOrPrompt = false,
            onsetMs = onsetMs,
            spontaneousUnprimed = spontaneous,
        )

        assertEquals(FsrsGrade.HARD, grade(-1))
        assertEquals(FsrsGrade.HARD, grade(0, spontaneous = true))
        assertEquals(FsrsGrade.GOOD, grade(1))
        assertEquals(FsrsGrade.EASY, grade(2_000, spontaneous = true))
        assertEquals(FsrsGrade.GOOD, grade(2_001, spontaneous = true))
        assertEquals(FsrsGrade.GOOD, grade(3_000))
        assertEquals(FsrsGrade.HARD, grade(3_001, spontaneous = true))
    }

    @Test
    fun `failure and help override spontaneous reuse in a cross-session review`() {
        val item = SpokenFsrsScheduler.scheduleReview(newItem, FsrsGrade.GOOD, t0, onsetMs = 1_000)
        val attemptMs = t0 + 16 * hourMs
        fun grade(passed: Boolean, hinted: Boolean) = SpokenFsrsScheduler.inferGrade(
            passed = passed,
            requiredHintOrPrompt = hinted,
            onsetMs = 1_200,
            spontaneousUnprimed = true,
        )

        val failed = grade(passed = false, hinted = true)
        val assisted = grade(passed = true, hinted = true)
        val independent = grade(passed = true, hinted = false)
        assertEquals(FsrsGrade.AGAIN, failed)
        assertEquals(FsrsGrade.HARD, assisted)
        assertEquals(FsrsGrade.EASY, independent)
        assertFalse(SpokenFsrsScheduler.isColdWin(failed))
        assertFalse(SpokenFsrsScheduler.isColdWin(assisted))
        assertTrue(SpokenFsrsScheduler.isColdWin(independent))
        val practice = SpokenFsrsScheduler.scheduleReview(item, assisted, attemptMs, onsetMs = 1_200)
        val win = SpokenFsrsScheduler.scheduleReview(item, independent, attemptMs, onsetMs = 1_200)
        assertEquals(0, practice.coldRecallStreak)
        assertEquals(1, win.coldRecallStreak)
        assertFalse(SpokenFsrsScheduler.isCrossSession(practice, attemptMs + 16 * hourMs - 1))
    }

    @Test
    fun `an optimistic supplied grade cannot graduate a slow or untimed review`() {
        val learning = SpokenFsrsScheduler.scheduleReview(newItem, FsrsGrade.GOOD, t0, onsetMs = 1_000)
        val firstWin = SpokenFsrsScheduler.scheduleReview(learning, FsrsGrade.GOOD, t0 + 16 * hourMs, onsetMs = 1_000)
        val attemptMs = firstWin.lastReviewMs + 16 * hourMs
        for (onsetMs in listOf(0, 3_001)) {
            val practice = SpokenFsrsScheduler.scheduleReview(firstWin, FsrsGrade.HARD, attemptMs, onsetMs)
            assertEquals(MasteryStage.CONSOLIDATING, practice.masteryStage)
            assertEquals(1, practice.coldRecallStreak)
            assertEquals(practice, SpokenFsrsScheduler.scheduleReview(firstWin, FsrsGrade.GOOD, attemptMs, onsetMs))
            assertEquals(practice, SpokenFsrsScheduler.scheduleReview(firstWin, FsrsGrade.EASY, attemptMs, onsetMs))
        }
    }

    @Test
    fun `AGAIN review does not overwrite medianOnsetMs`() {
        val learning = SpokenFsrsScheduler.scheduleReview(newItem, FsrsGrade.GOOD, t0, onsetMs = 1_600)
        assertEquals(1_600, learning.medianOnsetMs)
        val lapsed = SpokenFsrsScheduler.scheduleReview(
            item = learning,
            grade = FsrsGrade.AGAIN,
            nowMs = t0 + 24 * hourMs,
            onsetMs = 400,
            l1SlipOccurred = true,
        )
        assertEquals(1_600, lapsed.medianOnsetMs)
        assertEquals(1, lapsed.l1SlipCount)
    }
}
