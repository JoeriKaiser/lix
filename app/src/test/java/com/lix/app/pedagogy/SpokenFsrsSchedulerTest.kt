package com.lix.app.pedagogy

import com.lix.app.domain.model.FsrsGrade
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SkillItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenFsrsSchedulerTest {

    @Test
    fun `requires two cross-session cold recalls to graduate and adapts script tier progressively`() {
        val hourMs = 3_600_000L
        val dayMs = 86_400_000L
        var item = SkillItem(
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

        // Day 0 completion -> LEARNING, due in 18h (0.75 days)
        val t0 = 1_000_000L
        item = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.GOOD, nowMs = t0, onsetMs = 1_500)
        assertEquals(MasteryStage.LEARNING, item.masteryStage)
        assertEquals(ScriptTier.AUDIO_FIRST, item.scriptTier)
        assertTrue(item.dueAtMs - t0 in (16 * hourMs)..(24 * hourMs))

        // Day 1 cold recall (20h later) -> CONSOLIDATING, streak 1, DELAYED_PHONETIC
        val t1 = t0 + 20 * hourMs
        item = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.GOOD, nowMs = t1, onsetMs = 1_800)
        assertEquals(MasteryStage.CONSOLIDATING, item.masteryStage)
        assertEquals(1, item.coldRecallStreak)
        assertEquals(ScriptTier.DELAYED_PHONETIC, item.scriptTier)

        // Day 3 cold recall -> GRADUATED, streak 2, RUBY
        val t2 = t1 + 2 * dayMs
        item = SpokenFsrsScheduler.scheduleReview(item, FsrsGrade.GOOD, nowMs = t2, onsetMs = 1_400)
        assertEquals(MasteryStage.GRADUATED, item.masteryStage)
        assertEquals(2, item.coldRecallStreak)
        assertEquals(ScriptTier.RUBY, item.scriptTier)
    }

    @Test
    fun `inferGrade penalizes hesitation over 3s as HARD and unassisted fast recall as GOOD`() {
        assertEquals(FsrsGrade.AGAIN, SpokenFsrsScheduler.inferGrade(passed = false, requiredHintOrPrompt = false, onsetMs = 1_000))
        assertEquals(FsrsGrade.HARD, SpokenFsrsScheduler.inferGrade(passed = true, requiredHintOrPrompt = false, onsetMs = 3_400))
        assertEquals(FsrsGrade.HARD, SpokenFsrsScheduler.inferGrade(passed = true, requiredHintOrPrompt = true, onsetMs = 1_200))
        assertEquals(FsrsGrade.GOOD, SpokenFsrsScheduler.inferGrade(passed = true, requiredHintOrPrompt = false, onsetMs = 2_100))
        assertEquals(FsrsGrade.EASY, SpokenFsrsScheduler.inferGrade(passed = true, requiredHintOrPrompt = false, onsetMs = 1_500, spontaneousUnprimed = true))
    }
}
