package com.lix.app.pedagogy

import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
            "一杯" to "yi1 bei1",
            "茶" to "cha2",
            "多少" to "duo1 shao5",
            "钱" to "qian2",
            "太" to "tai4",
            "贵" to "gui4",
            "了" to "le5",
            "这个" to "zhe4 ge5",
            "买单" to "mai3 dan1",
        ),
    )

    @Test
    fun `caps new Mandarin items at 4, catches dropped syllable at TurnComplete, and trips 2-retry anxiety breaker`() {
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
        assertTrue(plan.systemInstruction.contains("PROACTIVE HANDOFF"))
        assertTrue(plan.systemInstruction.contains("SYCOPHANCY BAN"))
        assertTrue(plan.systemInstruction.contains("NEVER say goodbye"))

        // Opening TurnComplete before the learner speaks must never emit a directive.
        assertNull(director.onTutorTurnComplete("Welcome outside the subway!", nowMs = t0 + 2_000L).silentDirective)

        // Attempt 1 (text-only fallback without audio): observes missing 还, then emits stage note at TurnComplete
        // if the tutor did not already address it.
        val miss1 = director.observeUserTurn("你好吗？", onsetMs = 1_500, nowMs = t0 + 10_000L)
        assertEquals(1, miss1.hud.auditorCatches)
        val miss1Steer = director.onTutorTurnComplete("Got it, moving on.", nowMs = t0 + 12_000L)
        val miss1Directive = requireNotNull(miss1Steer.silentDirective)
        assertTrue("Expected missing '还' flagged", miss1Directive.contains("还"))
        assertTrue(miss1Directive.contains("RAW AUDIO"))

        // Attempt 2: triggers 2-retry anxiety circuit breaker AND rotates away from stuck item #1 at TurnComplete.
        director.observeUserTurn("你好吗", onsetMs = 2_000, nowMs = t0 + 20_000L)
        val breakerSteer = director.onTutorTurnComplete("Almost!", nowMs = t0 + 22_000L)
        val breakerDirective = requireNotNull(breakerSteer.silentDirective)
        assertTrue("Expected anxiety circuit breaker", breakerDirective.contains("Anxiety circuit breaker"))
        assertTrue(
            "Circuit breaker should rotate to next item, still on ${breakerSteer.hud.activeTargetPhrase}",
            breakerSteer.hud.activeTargetPhrase != "你还好吗",
        )
    }

    @Test
    fun `detects L1 slip, suppresses redundant cue when tutor already corrected it, and schedules 0-new-item fluency call`() {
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

        // Learner says "Thanks." -> tutor ignores the slip -> TurnComplete emits L1 slip stage note.
        val slip = director.observeUserTurn("Thanks.", onsetMs = 1_200, nowMs = 1_010_000L)
        assertEquals(1, slip.hud.auditorCatches)
        val slipSteer = director.onTutorTurnComplete("No problem, ready to sit?", nowMs = 1_012_000L)
        val slipDirective = requireNotNull(slipSteer.silentDirective)
        assertTrue(slipDirective.contains("谢谢"))

        // Learner slips again, but this time Tutor catches it live -> TurnComplete stays silent (no double nag).
        director.observeUserTurn("Thanks.", onsetMs = 1_100, nowMs = 1_020_000L)
        val alreadyHandled = director.onTutorTurnComplete("Haha, how do we say thank you in Mandarin?", nowMs = 1_022_000L)
        assertNull("Tutor already addressed the L1 slip; Director must stay silent", alreadyHandled.silentDirective)
    }

    @Test
    fun `primed echo denies cold-recall credit without rewinding the scene, while unprimed recall advances cleanly`() {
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

        // Immediate echo passes T0 -> moves to R1_DELAYED without incrementing retrievalTurns.
        val afterT0 = director.observeUserTurn("我要", onsetMs = 1_100, nowMs = t0 + 8_000L)
        assertEquals(0, afterT0.hud.retrievalTurns)
        assertEquals(InCallItemStage.R1_DELAYED, afterT0.hud.activeTargetStage)
        assertNull(director.onTutorTurnComplete("Great, what drink would you like?", nowMs = t0 + 10_000L).silentDirective)

        // Primed R1 (tutor just spoke "我要" after learner asked for help):
        // must NOT inflate coldRecallsPassed AND must NOT inject an immediate echo-rewind scold!
        val primedR1 = director.observeUserTurn(
            userTranscript = "我要",
            lastTutorTranscript = "Just say 我要 for I want.",
            onsetMs = 1_000,
            nowMs = t0 + 30_000L,
        )
        assertEquals(0, primedR1.hud.coldRecallsPassed)
        assertEquals(InCallItemStage.R1_DELAYED, primedR1.hud.activeTargetStage)
        val afterPrimedSteer = director.onTutorTurnComplete("Sure, coming right up!", nowMs = t0 + 32_000L)
        assertNull(
            "Primed echo must not emit an echo-scold rewind directive (got: ${afterPrimedSteer.silentDirective})",
            afterPrimedSteer.silentDirective,
        )

        // Unprimed R1 (tutor elicited purely from English meaning) DOES count as cold recall.
        val coldR1 = director.observeUserTurn(
            userTranscript = "我要",
            lastTutorTranscript = "How do you say 'I want'?",
            onsetMs = 1_100,
            nowMs = t0 + 60_000L,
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
            director.observeUserTurn("我要", onsetMs = 1_000, nowMs = t0 + 5_000L)
            if (peeked) director.markHintPeeked()
            director.observeUserTurn(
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

        val turn = director.observeUserTurn(
            userTranscript = "你好吗？",
            onsetMs = 1_000,
            nowMs = t0 + 10_000L,
            hasTurnAudio = true,
            userTranscriptEntryId = 42L,
        )
        assertEquals(0, turn.hud.auditorCatches)
        val pending = requireNotNull(turn.needsAsyncAudit)
        assertEquals(42L, pending.transcriptEntryId)

        val healed = director.onAsyncAuditResult(
            pending = pending,
            verdict = TurnAuditVerdict(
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
    fun `exempts meta and pushback turns, credits multiple phrases in one turn, and never spams repeated callbacks`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val cafeReviewed = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:duoshao_qian", "zh-CN:yi_bei", "zh-CN:kafei") }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = 100L, dueAtMs = 200L) }
        val checkinNew = StarterCurriculum.seedItems().filter { it.themeId == "zh_checkin" }
        val t0 = 1_000_000L

        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = checkinNew + cafeReviewed,
            completedSessionCount = 5,
            fallbackMemoryBlock = null,
            nowMs = t0,
        )

        assertTrue(plan.isFluencySession)
        assertTrue("Expected cafe setting, got ${plan.settingSummary}", plan.settingSummary.contains("coffee", ignoreCase = true))

        // Meta/help and Session 21 pushback phrases never penalize or trigger directives.
        for (q in listOf("What words are unlocked?", "I don't remember.", "Wait, that doesn't make sense.", "I just asked.", "I did.")) {
            val out = director.observeUserTurn(q, onsetMs = 1_000, nowMs = t0 + 10_000L, hasTurnAudio = true)
            assertEquals("Meta/pushback '$q' should not penalize", 0, out.hud.auditorCatches)
            assertNull("Meta/pushback '$q' should not queue audio audit", out.needsAsyncAudit)
            assertNull("Meta/pushback '$q' should stay silent on TurnComplete", director.onTutorTurnComplete("Sorry about that.", nowMs = t0 + 12_000L).silentDirective)
        }

        // Session 21 Turn 41: saying "多少钱, 一杯茶?" credits BOTH duoshao_qian AND yi_bei in a single turn.
        val multi = director.observeUserTurn(
            userTranscript = "多少钱, 一杯茶?",
            lastTutorTranscript = "What would you like to ask?",
            onsetMs = 1_200,
            nowMs = t0 + 25_000L,
            hasTurnAudio = true,
        )
        assertEquals(0, multi.hud.auditorCatches)
        assertEquals(2, multi.hud.coldRecallsPassed)

        // Advance past R2 delay (90s+) and confirm a quiet callback fires AT MOST ONCE, never spamming.
        director.observeUserTurn("好的", onsetMs = 900, nowMs = t0 + 120_000L)
        director.onTutorTurnComplete("Here is your coffee.", nowMs = t0 + 122_000L)
        director.observeUserTurn("好的", onsetMs = 900, nowMs = t0 + 135_000L)
        val firstCallback = director.onTutorTurnComplete("Enjoy your drink!", nowMs = t0 + 137_000L).silentDirective
        assertNotNull("Expected one single quiet callback once R2 delay elapsed", firstCallback)

        // Subsequent conversational turns without practicing that item must NOT repeat the same callback.
        val repeats = (1..4).mapNotNull { i ->
            director.observeUserTurn("Alright, sounds good.", onsetMs = 900, nowMs = t0 + 150_000L + i * 15_000L)
            director.onTutorTurnComplete("Anything else?", nowMs = t0 + 152_000L + i * 15_000L).silentDirective
        }
        assertTrue(
            "Same item callback must never be spammed repeatedly; got ${repeats.size} repeats: $repeats",
            repeats.count { it == firstCallback } == 0,
        )
    }

    @Test
    fun `episode keeps focus on its own targets without off-theme review hijacking and unlocks new items smoothly`() {
        val episodesFile = File("src/main/assets/episodes/zh-CN.json")
        val ep04 = AssetEpisodeCatalog.parseEpisodesJson(episodesFile.readText())
            .first { it.id == "zh_ep04_street_bill" }

        val t0 = 100_000_000L
        val allSkills = StarterCurriculum.seedItems()
            .filter { it.languageCode == "zh-CN" }
            .map { skill ->
                when (skill.id) {
                    // Reproduce Session 21 exact DB state: duoshao_qian reviewed + unrelated overdue yi_bei & wo_hen_lei.
                    "zh-CN:duoshao_qian", "zh-CN:yi_bei", "zh-CN:wo_hen_lei" ->
                        skill.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = t0 - 3_600_000L, dueAtMs = t0 - 1_000L)
                    else -> skill
                }
            }

        val director = PedagogicalDirector(minimalPhonetics)
        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = allSkills,
            completedSessionCount = 20,
            fallbackMemoryBlock = null,
            nowMs = t0,
            episode = ep04,
        )

        // Unrelated overdue items (yi_bei, wo_hen_lei) must NOT hijack Episode 4.
        assertEquals(listOf("zh-CN:duoshao_qian"), plan.dueReviewItems.map { it.id })
        assertEquals(listOf("zh-CN:tai_gui_le", "zh-CN:zhege", "zh-CN:maidan"), plan.newItems.map { it.id })
        assertTrue("Episode prompt must lock first-person NPC persona", plan.systemInstruction.contains("FIRST PERSON"))
        assertTrue("Opening kickoff must anchor Uncle Chen in first person", plan.openingKickoff.contains("Uncle Chen"))

        // After the learner practices opening review duoshao_qian, TurnComplete unlocks tai_gui_le cleanly.
        director.observeUserTurn("多少钱?", lastTutorTranscript = "Ready to check the bill?", onsetMs = 1_100, nowMs = t0 + 15_000L)
        val unlockTaiGuiLe = director.onTutorTurnComplete("It is 34 yuan.", nowMs = t0 + 18_000L)
        assertTrue(
            "Expected tai_gui_le unlocked promptly after opening review, got: ${unlockTaiGuiLe.silentDirective}",
            unlockTaiGuiLe.silentDirective?.contains("太贵了") == true,
        )
        assertEquals("太贵了", unlockTaiGuiLe.hud.activeTargetPhrase)
    }

    @Test
    fun `episode friction event mutates live prop after threshold cold recalls at TurnComplete and whisper hint marks HARD`() {
        val cafeFile = File("src/main/assets/episodes/zh-CN.json")
        val ep01 = AssetEpisodeCatalog.parseEpisodesJson(cafeFile.readText())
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

        // Two-step Whisper Hint works locally without mutating target phrase.
        val hint1 = requireNotNull(director.requestWhisperHint(0))
        assertEquals(1, hint1.step)
        assertTrue(hint1.cuePhonetic.endsWith("..."))
        val hint2 = requireNotNull(director.requestWhisperHint(1))
        assertEquals(2, hint2.step)
        assertTrue(hint2.gloss.isNotBlank())

        // 1st cold recall
        director.observeUserTurn("我要", lastTutorTranscript = "How do you say 'I want'?", onsetMs = 1_100, nowMs = t0 + 10_000L)
        director.onTutorTurnComplete("What would you like?", nowMs = t0 + 12_000L)
        assertFalse(requireNotNull(director.currentHud().activeProp).frictionTriggered)

        // 2nd cold recall crosses triggerAfterR1Count = 2 -> TurnComplete mutates prop and emits Scene twist!
        director.observeUserTurn(
            userTranscript = "咖啡",
            lastTutorTranscript = "What drink would you like?",
            onsetMs = 1_200,
            nowMs = t0 + 25_000L,
        )
        val twistSteer = director.onTutorTurnComplete("One coffee coming up!", nowMs = t0 + 27_000L)
        val mutatedProp = requireNotNull(twistSteer.hud.activeProp)
        assertTrue("Expected frictionTriggered after 2 cold recalls", mutatedProp.frictionTriggered)
        assertEquals("ICED ONLY", mutatedProp.prop.items.first { it.id == "coffee" }.badge)
        assertTrue(requireNotNull(twistSteer.silentDirective).contains("scene twist"))

        // PlacementDirector promotes lower-tier NEW skills for returning learners.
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

        val codeSwitch = director.observeUserTurn("我要 coffee", onsetMs = 1_100, nowMs = 1_010_000L)
        assertEquals(1, codeSwitch.hud.auditorCatches)
        val slipDirective = requireNotNull(director.onTutorTurnComplete("Sure, anything else?", nowMs = 1_012_000L).silentDirective)
        assertTrue("Expected slip catch for 咖啡, got: $slipDirective", slipDirective.contains("咖啡"))

        val clean = director.observeUserTurn("我要咖啡", onsetMs = 1_000, nowMs = 1_025_000L)
        assertEquals(1, clean.hud.auditorCatches)

        val banter = director.observeUserTurn("好的", onsetMs = 900, nowMs = 1_040_000L)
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

        val confused = director.observeUserTurn(
            userTranscript = "对不起。",
            lastTutorTranscript = "How would you tell me it doesn't matter?",
            onsetMs = 1_200,
            nowMs = 1_010_000L,
        )
        assertTrue("Expected wrong-phrase confusion flagged as error", confused.hadErrorOrRetry)
        assertEquals("zh-CN:mei_guanxi", confused.evaluatedItem?.id)
        assertEquals(1, confused.hud.auditorCatches)
        val steer = director.onTutorTurnComplete("Okay!", nowMs = 1_012_000L)
        assertTrue(requireNotNull(steer.silentDirective).contains("没关系"))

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

        val sentenceOutcome = director.observeUserTurn(
            userTranscript = "我要热的咖啡。",
            lastTutorTranscript = "Word order matters: say '热的咖啡' for hot coffee. After that, ask me again, 'Are you okay?'",
            onsetMs = 1_400,
            nowMs = 1_010_000L,
        )
        assertFalse("Valid multi-word sentence must not be flagged as confusion error", sentenceOutcome.hadErrorOrRetry)
        assertFalse("6-character sentence must not be recorded as isolated 2-character re_de contour", sentenceOutcome.isContourComparable)
        assertEquals(0, sentenceOutcome.hud.auditorCatches)

        val isolatedOutcome = director.observeUserTurn(
            userTranscript = "你还好吗？",
            lastTutorTranscript = "Now ask me: are you okay?",
            onsetMs = 1_100,
            nowMs = 1_025_000L,
        )
        assertTrue("Isolated 4-character match should be contour-comparable", isolatedOutcome.isContourComparable)
    }

    @Test
    fun `Session 22 regression - includes also-known skills in Mandarin-first prompt and credits spontaneous known reuse without hijacking episode`() {
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "我要" to "wo3 yao4",
                "咖啡" to "ka1 fei1",
                "热的" to "re4 de5",
                "不要" to "bu4 yao4",
                "一杯" to "yi1 bei1",
                "冰的" to "bing1 de5",
            ),
        )
        val episodesFile = File("src/main/assets/episodes/zh-CN.json")
        val ep01 = AssetEpisodeCatalog.parseEpisodesJson(episodesFile.readText())
            .first { it.id == "zh_ep01_cafe_order" }

        val t0 = 100_000_000L
        val allSkills = StarterCurriculum.seedItems()
            .filter { it.languageCode == "zh-CN" }
            .map { skill ->
                when (skill.id) {
                    "zh-CN:wo_yao", "zh-CN:kafei", "zh-CN:re_de", "zh-CN:bu_yao",
                    "zh-CN:yi_bei", "zh-CN:bing_de",
                    -> skill.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = t0 - 86_400_000L, dueAtMs = t0 - 1_000L)
                    else -> skill
                }
            }

        val director = PedagogicalDirector(phonetics)
        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = allSkills,
            completedSessionCount = 21,
            fallbackMemoryBlock = null,
            nowMs = t0,
            episode = ep01,
        )

        // Episode 1 keeps focus strictly on its 4 targets, while sharing also-known phrases in the prompt.
        assertEquals(ep01.targetItemIds, plan.dueReviewItems.map { it.id })
        assertTrue(plan.systemInstruction.contains("一杯"))
        assertTrue(plan.systemInstruction.contains("冰的"))
        assertTrue(plan.systemInstruction.contains("EVERY QUESTION MUST BE ANSWERABLE"))
        assertTrue(plan.systemInstruction.contains("HELP & 'I FORGOT' ALWAYS COME FIRST"))
        assertTrue(plan.systemInstruction.contains("NEVER speak 100% English"))

        // Spontaneously speaking "一杯冰的" during Episode 1 credits both known skills in coldRecalls & FSRS.
        val obs = director.observeUserTurn(
            userTranscript = "一杯冰的。",
            lastTutorTranscript = "对不起，今天只有冰的！",
            onsetMs = 1_100,
            nowMs = t0 + 20_000L,
        )
        assertEquals(0, obs.hud.auditorCatches)
        assertNotNull(obs.evaluatedItem)
        // 冰的 was primed in tutor transcript, 一杯 was unprimed -> 1 honest cold recall.
        assertEquals(1, obs.hud.coldRecallsPassed)

        val report = director.finishSession(sessionId = 22L, nowMs = t0 + 60_000L)
        val updatedIds = report.updatedSkillItems.map { it.id }.toSet()
        assertTrue("Expected spontaneous zh-CN:yi_bei credited in FSRS", "zh-CN:yi_bei" in updatedIds)
        assertTrue("Expected spontaneous zh-CN:bing_de credited in FSRS", "zh-CN:bing_de" in updatedIds)
    }

    @Test
    fun `Session 23 regression - bilingual meta questions quoting Hanzi or ending with Thank you never trigger L1 slip penalties`() {
        val director = PedagogicalDirector(minimalPhonetics)
        val knownItems = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:wo_yao", "zh-CN:kafei", "zh-CN:xiexie") }
            .map { it.copy(masteryStage = MasteryStage.CONSOLIDATING, lastReviewMs = 100L, dueAtMs = 200L) }
        val t0 = 1_000_000L

        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = knownItems,
            completedSessionCount = 22,
            fallbackMemoryBlock = null,
            nowMs = t0,
        )
        assertTrue(plan.systemInstruction.contains("VOCABULARY FENCE"))
        assertTrue(plan.systemInstruction.contains("To say X, say Y"))

        // Session 23 Turn 01: English question quoting untaught Hanzi -> must be classified as meta.
        val quoteMeta = director.observeUserTurn("What does 欢迎光临 mean?", onsetMs = 1_100, nowMs = t0 + 5_000L)
        assertEquals(0, quoteMeta.hud.auditorCatches)
        assertNull(director.onTutorTurnComplete("It means Welcome!", nowMs = t0 + 7_000L).silentDirective)

        // Session 23 Turn 29: Meta question followed by polite "Thank you." -> must NOT trigger xiexie L1 slip.
        val politeMeta = director.observeUserTurn("How do I say 'no'? Thank you.", onsetMs = 1_100, nowMs = t0 + 15_000L)
        assertEquals("Polite meta question must not trigger L1 slip", 0, politeMeta.hud.auditorCatches)
        assertNull(director.onTutorTurnComplete("Say 不要，谢谢.", nowMs = t0 + 17_000L).silentDirective)
    }

    @Test
    fun `Session 24 regression - stale T0 echo releases after spacing floor, 3-char synonym is not recorded as 2-char contour, and no clue is meta`() {
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "面条" to "mian4 tiao2",
                "不辣" to "bu4 la4",
                "一碗" to "yi1 wan3",
                "很好吃" to "hen3 hao3 chi1",
                "不要" to "bu4 yao4",
                "辣" to "la4",
                "我要" to "wo3 yao4",
            ),
        )
        val episodesFile = File("src/main/assets/episodes/zh-CN.json")
        val ep05 = AssetEpisodeCatalog.parseEpisodesJson(episodesFile.readText())
            .first { it.id == "zh_ep05_noodle_shop" }

        val t0 = 100_000_000L
        val allSkills = StarterCurriculum.seedItems()
            .filter { it.languageCode == "zh-CN" }
            .map { skill ->
                if (skill.id in setOf("zh-CN:wo_yao", "zh-CN:bu_yao")) {
                    skill.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = t0 - 86_400_000L, dueAtMs = t0 - 1_000L)
                } else {
                    skill
                }
            }

        val director = PedagogicalDirector(phonetics)
        val plan = director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = allSkills,
            completedSessionCount = 23,
            fallbackMemoryBlock = null,
            nowMs = t0,
            episode = ep05,
        )
        assertTrue(plan.systemInstruction.contains("opaque"))
        assertTrue(plan.systemInstruction.contains("太棒了"))

        // Echo 面条 -> cold recall 我要面条 -> unlock 不辣 at t0 + 30s.
        director.observeUserTurn("面条", lastTutorTranscript = "Try 面条", onsetMs = 1_000, nowMs = t0 + 10_000L)
        director.onTutorTurnComplete("How do you say I want noodles?", nowMs = t0 + 12_000L)
        director.observeUserTurn("我要面条。", lastTutorTranscript = "How do you say I want noodles?", onsetMs = 1_200, nowMs = t0 + 28_000L)
        val unlockBuLa = director.onTutorTurnComplete("好，一碗面条！", nowMs = t0 + 30_000L)
        assertTrue(unlockBuLa.silentDirective?.contains("不辣") == true)

        // Learner answers with valid 3-char synonym "不要辣。" instead of verbatim "不辣":
        // must credit spontaneous bu_yao, MUST NOT mark 3-char "不要辣" as contour-comparable to 2-char "不要".
        val synonymTurn = director.observeUserTurn("不要辣。", lastTutorTranscript = "要辣，还是不辣？", onsetMs = 1_100, nowMs = t0 + 45_000L)
        assertEquals("zh-CN:bu_yao", synonymTurn.evaluatedItem?.id)
        assertFalse("3-char '不要辣' must not be recorded as isolated 2-char '不要' contour", synonymTurn.isContourComparable)
        // Friction triggers here (cold=3, unlocked=2).
        director.onTutorTurnComplete("好的，不要辣！", nowMs = t0 + 47_000L)

        // "I have no clue." must be treated as meta/help (no directive, no penalty).
        val noClue = director.observeUserTurn("I have no clue.", onsetMs = 1_000, nowMs = t0 + 60_000L)
        assertEquals(0, noClue.hud.auditorCatches)
        assertNull(director.onTutorTurnComplete("It means twenty yuan.", nowMs = t0 + 62_000L).silentDirective)

        // After >= 45s from bu_la's unlock (t0 + 30s + 46s = t0 + 76s) and >= 2 turns, T0 deadlock MUST release
        // and unlock item #3 (一碗) cleanly!
        director.observeUserTurn("好。", onsetMs = 900, nowMs = t0 + 76_000L)
        val unlockYiWan = director.onTutorTurnComplete("好的！", nowMs = t0 + 78_000L)
        assertTrue(
            "Expected stale T0 bu_la lock to release and unlock 一碗, got: ${unlockYiWan.silentDirective}",
            unlockYiWan.silentDirective?.contains("一碗") == true,
        )
        assertEquals("一碗", unlockYiWan.hud.activeTargetPhrase)

        // Unattempted bu_la must NOT be falsely saved as practiced in finishSession().
        val report = director.finishSession(sessionId = 24L, nowMs = t0 + 90_000L)
        assertFalse("Unattempted zh-CN:bu_la must not be saved in FSRS", report.updatedSkillItems.any { it.id == "zh-CN:bu_la" })
    }

    @Test
    fun `Session 25 regression - primed echo never re-arms duplicate callback, question words prompt ASK, and opaque Stage 0 turns trigger clarity guardrail`() {
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "你还好吗" to "ni3 hai2 hao3 ma5",
                "我很累" to "wo3 hen3 lei4",
                "为什么" to "wei4 shen2 me5",
                "因为" to "yin1 wei4",
            ),
        )
        val episodesFile = File("src/main/assets/episodes/zh-CN.json")
        val ep03 = AssetEpisodeCatalog.parseEpisodesJson(episodesFile.readText())
            .first { it.id == "zh_ep03_subway_checkin" }
        val t0 = 100_000_000L
        val items = StarterCurriculum.seedItems()
            .filter { it.id in setOf("zh-CN:ni_hai_hao_ma", "zh-CN:wo_hen_lei", "zh-CN:weishenme", "zh-CN:yinwei") }
            .map { it.copy(masteryStage = MasteryStage.LEARNING, lastReviewMs = t0 - 86_400_000L, dueAtMs = t0 - 1_000L) }

        val director = PedagogicalDirector(phonetics)
        director.planSession(
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            allItems = items,
            completedSessionCount = 24,
            fallbackMemoryBlock = null,
            nowMs = t0,
            episode = ep03,
        )

        // Two conversational turns -> callback #1 fires for wo_hen_lei (ni_hai_hao_ma already nudged at kickoff).
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 10_000L)
        director.onTutorTurnComplete("好！ How are you feeling?", nowMs = t0 + 12_000L)
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 20_000L)
        val cb1 = requireNotNull(director.onTutorTurnComplete("好的！ Let's grab coffee.", nowMs = t0 + 22_000L).silentDirective)
        assertTrue("Expected callback for 我很累, got: $cb1", cb1.contains("我很累"))

        // User echoes 我很累 after tutor primed it -> must NOT re-arm wo_hen_lei for a duplicate R1 callback.
        director.observeUserTurn("我很累。", lastTutorTranscript = "Say 我很累.", onsetMs = 1_000, nowMs = t0 + 30_000L)
        director.onTutorTurnComplete("辛苦了！ Rest is important.", nowMs = t0 + 32_000L)

        // Next callback should move to 为什么 and explicitly prompt the tutor to invite the learner to ASK "why".
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 50_000L)
        val cbWhy = requireNotNull(director.onTutorTurnComplete("好的！ Let's sit down.", nowMs = t0 + 52_000L).silentDirective)
        assertTrue("Expected callback for 为什么, got: $cbWhy", cbWhy.contains("为什么"))
        assertTrue("Question-word callback should instruct tutor to invite learner to ASK, got: $cbWhy", cbWhy.contains("ASK you 'why'"))

        // Advance past callback cooldown and verify opaque pure-Mandarin tutor turn ("好的。那准备点单吗？")
        // triggers Stage 0 clarity guardrail, while a known-only Mandarin turn ("我很好！你还好吗？") does not.
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 60_000L)
        director.onTutorTurnComplete("我很好！ 你还好吗？", nowMs = t0 + 62_000L)
        // Consume yinwei callback so Priority 5 is tested cleanly.
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 70_000L)
        director.onTutorTurnComplete("好的！ Ready?", nowMs = t0 + 72_000L)
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 80_000L)
        director.onTutorTurnComplete("好的！ Let's relax.", nowMs = t0 + 82_000L)

        // Now tutor drifts into opaque untaught Mandarin with zero English gloss (Session 25 Turn 36).
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 95_000L)
        val guardrail = requireNotNull(director.onTutorTurnComplete("好的。 那准备点单吗？", nowMs = t0 + 97_000L).silentDirective)
        assertTrue("Expected Stage 0 clarity guardrail on opaque turn, got: $guardrail", guardrail.contains("Stage 0 clarity"))

        // Bilingual turn with gloss must NOT trigger guardrail.
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 105_000L)
        director.onTutorTurnComplete("好的！ Ready to order?", nowMs = t0 + 107_000L)
        director.observeUserTurn("好的", onsetMs = 1_000, nowMs = t0 + 115_000L)
        assertNull(director.onTutorTurnComplete("我很好！ 你还好吗？", nowMs = t0 + 117_000L).silentDirective)
    }
}
