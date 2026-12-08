package com.lix.app.pedagogy

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PedagogicalDirectorTest {

    private val minimalPhonetics = MandarinPhoneticsEngine(
        mapOf(
            "你" to "ni3",
            "还" to "hai2",
            "好" to "hao3",
            "吗" to "ma5",
            "谢谢" to "xie4 xie5",
            "我要" to "wo3 yao4",
            "咖啡" to "ka1 fei1",
        ),
    )

    @Test
    fun `caps new Mandarin items at 4, catches dropped syllable, and trips 2-retry anxiety breaker`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val checkinItems = StarterCurriculum.seedItems().filter { it.themeId == "zh_checkin" }
        val t0 = 1_000_000L

        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = checkinItems,
            completedSessionCount = 0,
            fallbackMemoryBlock = null,
            nowMs = t0,
        )

        assertEquals(4, plan.newItems.size)
        assertEquals("你还好吗", director.currentHud().activeTargetPhrase)

        // Items #2-#4 must stay strictly withheld from the initial system prompt until unlocked.
        assertTrue(plan.systemInstruction.contains(plan.newItems[0].targetScript))
        plan.newItems.drop(1).forEach { withheld ->
            assertFalse(
                "Withheld item ${withheld.targetScript} should not leak into initial systemInstruction",
                plan.systemInstruction.contains(withheld.targetScript),
            )
        }

        // Attempt 1 (text-only fallback without audio): flags missing 还 with forward-looking audio check
        val miss1 = director.onUserTurnFinalized("你好吗？", onsetMs = 1_500, nowMs = t0 + 10_000L)
        val miss1Directive = requireNotNull(miss1.silentDirective)
        assertTrue("Expected missing '还' flagged", miss1Directive.contains("还"))
        assertTrue(miss1Directive.contains("Trust the RAW AUDIO"))
        assertTrue(plan.systemInstruction.contains("PROACTIVE HANDOFF"))
        assertTrue(plan.systemInstruction.contains("SYCOPHANCY BAN"))
        assertTrue(plan.systemInstruction.contains("NEVER say goodbye"))
        assertEquals(1, miss1.hud.auditorCatches)

        // Attempt 2: triggers 2-retry anxiety circuit breaker AND rotates away from stuck item #1
        // even before the 45s cooldown elapses so the tutor never loops on the same phrase.
        val miss2 = director.onUserTurnFinalized("你好吗", onsetMs = 2_000, nowMs = t0 + 20_000L)
        val breakerDirective = requireNotNull(miss2.silentDirective)
        assertTrue("Expected anxiety circuit breaker", breakerDirective.contains("Anxiety circuit breaker"))
        assertTrue(
            "Circuit breaker should rotate to next item, still on ${miss2.hud.activeTargetPhrase}",
            miss2.hud.activeTargetPhrase != "你还好吗",
        )
        assertFalse(
            "Circuit breaker must not loop back to eliciting the stuck item",
            breakerDirective.contains("elicit 'are you doing alright?'"),
        )
    }

    @Test
    fun `detects L1 slip on known item and schedules 0-new-item fluency call on 5th session`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val knownItems = StarterCurriculum.seedItems()
            .filter { it.themeId == "zh_politeness" }
            .map { it.copy(masteryStage = MasteryStage.CONSOLIDATING, lastReviewMs = 100L, dueAtMs = 200L) }

        val fluencyPlan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.BEGINNER,
            allItems = knownItems,
            completedSessionCount = 5,
            fallbackMemoryBlock = null,
            nowMs = 1_000_000L,
        )

        assertTrue(fluencyPlan.isFluencySession)
        assertEquals(0, fluencyPlan.newItems.size)
        assertTrue(fluencyPlan.dueReviewItems.isNotEmpty())

        // Learner says "Thanks." in English after knowing 谢谢 -> forward-looking L1 slip cue
        val slip = director.onUserTurnFinalized("Thanks.", onsetMs = 1_200, nowMs = 1_010_000L)
        val slipDirective = requireNotNull(slip.silentDirective)
        assertTrue(slipDirective.contains("谢谢"))
        assertTrue(slipDirective.contains("Next beat:"))
        assertEquals(1, slip.hud.auditorCatches)
    }

    @Test
    fun `T0 motor echo does not count as retrieval and unlocks R1 after delay`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val items = StarterCurriculum.seedItems().filter { it.themeId == "zh_cafe" }
        val t0 = 1_000_000L

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = items,
            completedSessionCount = 0,
            fallbackMemoryBlock = null,
            nowMs = t0,
        )

        assertEquals(InCallItemStage.T0_MOTOR_ECHO, director.currentHud().activeTargetStage)
        assertEquals(0, director.currentHud().retrievalTurns)

        // Immediate echo passes T0 -> moves to R1_DELAYED without incrementing retrievalTurns
        val afterT0 = director.onUserTurnFinalized("我要", onsetMs = 1_100, nowMs = t0 + 8_000L)
        assertEquals(0, afterT0.hud.retrievalTurns)
        assertEquals(InCallItemStage.R1_DELAYED, afterT0.hud.activeTargetStage)

        // Primed R1 (tutor just spoke "我要" in the previous turn) must NOT count as cold recall
        val primedR1 = director.onUserTurnFinalized(
            userTranscript = "我要",
            lastTutorTranscript = "Try saying 我要 again!",
            onsetMs = 1_000,
            nowMs = t0 + 30_000L,
        )
        assertEquals(0, primedR1.hud.coldRecallsPassed)
        assertEquals(InCallItemStage.R1_DELAYED, primedR1.hud.activeTargetStage)
        assertTrue(requireNotNull(primedR1.silentDirective).contains("counted as an echo"))

        // Unprimed R1 (tutor elicited purely from English meaning) DOES count as cold recall
        val coldR1 = director.onUserTurnFinalized(
            userTranscript = "我要",
            lastTutorTranscript = "How do you say 'I want'?",
            onsetMs = 1_100,
            nowMs = t0 + 55_000L,
        )
        assertEquals(1, coldR1.hud.coldRecallsPassed)
        assertEquals(1, coldR1.hud.retrievalTurns)
    }

    @Test
    fun `peeking transcript downgrades FSRS stability compared to unassisted cold recall`() {
        val items = StarterCurriculum.seedItems().filter { it.themeId == "zh_cafe" }
        val t0 = 1_000_000L

        fun runRecall(peeked: Boolean): Double {
            val director = PedagogicalDirector(minimalPhonetics)
            director.planSession(
                language = TargetLanguage.MANDARIN,
                bridgeLanguage = BridgeLanguage.ENGLISH,
                level = ProficiencyLevel.ZERO,
                allItems = items,
                completedSessionCount = 0,
                fallbackMemoryBlock = null,
                nowMs = t0,
            )
            director.onUserTurnFinalized("我要", onsetMs = 1_000, nowMs = t0 + 5_000L)
            if (peeked) director.markHintPeeked()
            director.onUserTurnFinalized(
                userTranscript = "我要",
                lastTutorTranscript = "How do you say 'I want'?",
                onsetMs = 1_100,
                nowMs = t0 + 30_000L,
            )
            val report = director.finishSession(sessionId = 1L, nowMs = t0 + 60_000L)
            return report.updatedSkillItems.first { it.targetScript == "我要" }.stabilityDays
        }

        val unpeekedStability = runRecall(peeked = false)
        val peekedStability = runRecall(peeked = true)
        assertTrue(
            "Peeking should yield shorter FSRS stability ($peekedStability) than unassisted cold recall ($unpeekedStability)",
            peekedStability < unpeekedStability,
        )
    }

    @Test
    fun `blind raw audio audit heals ASR false negative without penalizing learner`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val checkinItems = StarterCurriculum.seedItems().filter { it.themeId == "zh_checkin" }
        val t0 = 1_000_000L

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = checkinItems,
            completedSessionCount = 0,
            fallbackMemoryBlock = null,
            nowMs = t0,
        )

        // Streaming ASR drops 还 ("你好吗?"), but raw turn audio was captured -> queues blind audit
        // without injecting a stale reactive scold after ACTIVITY_END.
        val turn = director.onUserTurnFinalized(
            userTranscript = "你好吗？",
            onsetMs = 1_000,
            nowMs = t0 + 10_000L,
            hasTurnAudio = true,
            userTranscriptEntryId = 42L,
        )
        assertNull(turn.silentDirective)
        assertEquals(0, turn.hud.auditorCatches)
        val pending = requireNotNull(turn.needsAsyncAudit)
        assertEquals(42L, pending.transcriptEntryId)

        // Blind audio auditor hears all 4 syllables cleanly -> heals transcript and advances T0 -> R1.
        val healed = director.onAsyncAuditResult(
            pending = pending,
            verdict = com.lix.app.domain.port.TurnAuditVerdict(
                passed = false,
                heardTranscript = "你还好吗",
                fromAudio = true,
            ),
            nowMs = t0 + 11_000L,
        )
        assertEquals("你还好吗", healed.healedUserTranscript)
        assertEquals(0, healed.hud.auditorCatches)
        assertEquals(InCallItemStage.R1_DELAYED, healed.hud.activeTargetStage)
    }

    @Test
    fun `exempts meta questions from penalties, credits any practiced phrase spoken, and aligns fluency theme`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val cafeReviewed = StarterCurriculum.seedItems()
            .filter { it.themeId == "zh_cafe" }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = 100L, dueAtMs = 200L) }
        val checkinNew = StarterCurriculum.seedItems().filter { it.themeId == "zh_checkin" }

        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = checkinNew + cafeReviewed,
            completedSessionCount = 5,
            fallbackMemoryBlock = null,
            nowMs = 1_000_000L,
        )

        // Fluency session with cafe reviews must pick the Cafe setting, not the Subway check-in setting.
        assertTrue(plan.isFluencySession)
        assertTrue("Expected cafe setting, got ${plan.settingSummary}", plan.settingSummary.contains("coffee", ignoreCase = true))

        // Meta/help questions never increment auditorCatches or trigger audio audits.
        for (q in listOf("What words are unlocked?", "I don't remember.", "No idea.", "What do you mean by that?")) {
            val out = director.onUserTurnFinalized(q, onsetMs = 1_000, nowMs = 1_010_000L, hasTurnAudio = true)
            assertEquals("Meta question '$q' should not penalize", 0, out.hud.auditorCatches)
            assertNull("Meta question '$q' should not queue audio audit", out.needsAsyncAudit)
            assertNull("Meta question '$q' should not inject scold", out.silentDirective)
        }

        // Active item is 我要, learner validly answers tutor with 咖啡是热的 -> credits 咖啡/热的 with 0 misses!
        val validAlt = director.onUserTurnFinalized(
            userTranscript = "咖啡是热的。",
            lastTutorTranscript = "Do you want it hot or iced?",
            onsetMs = 1_200,
            nowMs = 1_020_000L,
            hasTurnAudio = true,
        )
        assertEquals(0, validAlt.hud.auditorCatches)
        assertEquals(1, validAlt.hud.coldRecallsPassed)
        assertNull(validAlt.needsAsyncAudit)
    }

    @Test
    fun `episode friction event mutates live prop after threshold cold recalls and whisper hint marks HARD`() {
        val cafeFile = java.io.File("src/main/assets/episodes/zh-CN.json")
        val ep01 = com.lix.app.data.AssetEpisodeCatalog.parseEpisodesJson(cafeFile.readText())
            .first { it.id == "zh_ep01_cafe_order" }

        val director = PedagogicalDirector(minimalPhonetics)
        val cafeSkills = StarterCurriculum.seedItems()
            .filter { it.id in ep01.targetItemIds }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = 100L, dueAtMs = 200L) }
        val t0 = 100_000_000L

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = cafeSkills,
            completedSessionCount = 2,
            fallbackMemoryBlock = null,
            nowMs = t0,
            episode = ep01,
        )

        val initialProp = requireNotNull(director.currentHud().activeProp)
        assertFalse(initialProp.frictionTriggered)
        assertEquals("HOT / ICED", initialProp.prop.items.first { it.id == "coffee" }.badge)

        // Two-step Whisper Hint works locally without mutating target phrase
        val hint1 = requireNotNull(director.requestWhisperHint(0))
        assertEquals(1, hint1.step)
        assertTrue(hint1.cuePhonetic.endsWith("..."))
        val hint2 = requireNotNull(director.requestWhisperHint(1))
        assertEquals(2, hint2.step)
        assertTrue(hint2.gloss.isNotBlank())

        // 1st cold recall
        director.onUserTurnFinalized("我要", lastTutorTranscript = "How do you say 'I want'?", onsetMs = 1_100, nowMs = t0 + 10_000L)
        assertFalse(requireNotNull(director.currentHud().activeProp).frictionTriggered)

        // 2nd cold recall crosses triggerAfterR1Count = 2 -> mutates coffee prop to ICED ONLY and emits Scene twist!
        val secondRecall = director.onUserTurnFinalized(
            userTranscript = "咖啡",
            lastTutorTranscript = "What drink would you like?",
            onsetMs = 1_200,
            nowMs = t0 + 25_000L,
        )
        val mutatedProp = requireNotNull(secondRecall.hud.activeProp)
        assertTrue("Expected frictionTriggered after 2 cold recalls", mutatedProp.frictionTriggered)
        assertEquals("ICED ONLY", mutatedProp.prop.items.first { it.id == "coffee" }.badge)
        assertTrue(requireNotNull(secondRecall.silentDirective).contains("Scene twist:"))

        // PlacementDirector promotes lower-tier NEW skills for returning learners
        val allMandarin = StarterCurriculum.seedItems().filter { it.languageCode == "zh-CN" }
        assertEquals(0, PlacementDirector.promoteSkillsForLevel(allMandarin, ProficiencyLevel.ZERO, t0).size)
        val beginnerPromoted = PlacementDirector.promoteSkillsForLevel(allMandarin, ProficiencyLevel.BEGINNER, t0)
        assertEquals(8, beginnerPromoted.size)
        assertTrue(beginnerPromoted.all { it.masteryStage == MasteryStage.CONSOLIDATING })
    }

    @Test
    fun `detects code-switched L1 slip when Hanzi and English appear in the same utterance`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val cafeAndPoliteness = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:wo_yao", "zh-CN:kafei", "zh-CN:xiexie") }
            .map { it.copy(masteryStage = MasteryStage.CONSOLIDATING, lastReviewMs = 100L, dueAtMs = 200L) }

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.BEGINNER,
            allItems = cafeAndPoliteness,
            completedSessionCount = 2,
            fallbackMemoryBlock = null,
            nowMs = 1_000_000L,
        )

        // Learner mixes Mandarin 我要 with English "coffee" -> must still catch the L1 slip for 咖啡.
        val codeSwitch = director.onUserTurnFinalized("我要 coffee", onsetMs = 1_100, nowMs = 1_010_000L)
        val slipDirective = requireNotNull(codeSwitch.silentDirective)
        assertTrue("Expected slip catch for 咖啡, got: $slipDirective", slipDirective.contains("咖啡"))
        assertEquals(1, codeSwitch.hud.auditorCatches)

        // Saying the full Mandarin target phrase must NOT false-trigger an L1 slip.
        val clean = director.onUserTurnFinalized("我要咖啡", onsetMs = 1_000, nowMs = 1_025_000L)
        assertEquals(1, clean.hud.auditorCatches)

        // Unrelated conversational banter must NOT be tagged as an evaluated recording of active.skill.
        val banter = director.onUserTurnFinalized("好的", onsetMs = 900, nowMs = 1_040_000L)
        assertNull("Unrelated banter should not overwrite active target clip", banter.evaluatedItem)
    }

    @Test
    fun `skips unattempted review items in finishSession and catches wrong-phrase confusion when tutor explicitly elicited active target`() {
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "对不起" to "dui4 bu5 qi3",
                "没关系" to "mei2 guan1 xi5",
                "不客气" to "bu4 ke4 qi5",
            ),
        )
        val director = PedagogicalDirector(phonetics)
        val politenessItems = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:mei_guanxi", "zh-CN:duibuqi", "zh-CN:bu_keqi") }
            .sortedBy { if (it.id == "zh-CN:mei_guanxi") 0 else 1 }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = 100L, dueAtMs = 200L) }

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = politenessItems,
            completedSessionCount = 5,
            fallbackMemoryBlock = null,
            nowMs = 1_000_000L,
        )

        // Active target is 没关系 ("it doesn't matter"). Learner confuses it with 对不起 ("sorry").
        val confused = director.onUserTurnFinalized(
            userTranscript = "对不起。",
            lastTutorTranscript = "How would you tell me it doesn't matter?",
            onsetMs = 1_200,
            nowMs = 1_010_000L,
        )
        assertTrue("Expected wrong-phrase confusion flagged as error", confused.hadErrorOrRetry)
        assertEquals("zh-CN:mei_guanxi", confused.evaluatedItem?.id)
        assertEquals(1, confused.hud.auditorCatches)
        assertTrue(requireNotNull(confused.silentDirective).contains("没关系"))

        // Unattempted review item zh-CN:bu_keqi must NOT be credited in finishSession().
        val report = director.finishSession(sessionId = 99L, nowMs = 1_060_000L)
        val updatedIds = report.updatedSkillItems.map { it.id }.toSet()
        assertTrue("Expected attempted zh-CN:mei_guanxi to update", "zh-CN:mei_guanxi" in updatedIds)
        assertFalse("Unattempted zh-CN:bu_keqi must not be updated in FSRS", "zh-CN:bu_keqi" in updatedIds)
    }

    @Test
    fun `multi-word sentence matching tutor cue is not flagged as wrong-phrase confusion and is excluded from isolated contour comparison`() {
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "你" to "ni3",
                "还" to "hai2",
                "好" to "hao3",
                "吗" to "ma5",
                "我要" to "wo3 yao4",
                "热的" to "re4 de5",
                "咖啡" to "ka1 fei1",
            ),
        )
        val director = PedagogicalDirector(phonetics)
        val items = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:ni_hai_hao_ma", "zh-CN:re_de", "zh-CN:kafei") }
            .sortedBy { if (it.id == "zh-CN:ni_hai_hao_ma") 0 else 1 }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = 100L, dueAtMs = 200L) }

        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = items,
            completedSessionCount = 5,
            fallbackMemoryBlock = null,
            nowMs = 1_000_000L,
        )

        // Session 19 Turn 16-17: active is 你还好吗, tutor asked to say 热的咖啡 first, user says 我要热的咖啡.
        val sentenceOutcome = director.onUserTurnFinalized(
            userTranscript = "我要热的咖啡。",
            lastTutorTranscript = "Word order matters: say '热的咖啡' for hot coffee. After that, ask me again, 'Are you okay?'",
            onsetMs = 1_400,
            nowMs = 1_010_000L,
        )
        assertFalse("Valid multi-word sentence must not be flagged as confusion error", sentenceOutcome.hadErrorOrRetry)
        assertFalse("6-character sentence must not be recorded as isolated 2-character re_de contour", sentenceOutcome.isContourComparable)
        assertEquals(0, sentenceOutcome.hud.auditorCatches)

        // Isolated target phrase 你还好吗 IS contour-comparable.
        val isolatedOutcome = director.onUserTurnFinalized(
            userTranscript = "你还好吗？",
            lastTutorTranscript = "Now ask me: are you okay?",
            onsetMs = 1_100,
            nowMs = 1_025_000L,
        )
        assertTrue("Isolated 4-character match should be contour-comparable", isolatedOutcome.isContourComparable)
    }
}
