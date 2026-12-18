package com.lix.app.pedagogy

import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.SkillItem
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

internal const val START_MS = 100_000_000L
internal val mandarin = StarterCurriculum.seedItems().filter { it.languageCode == TargetLanguage.MANDARIN.code }
private val episodes = AssetEpisodeCatalog.parseEpisodesJson(File("src/main/assets/episodes/zh-CN.json").readText())
private val phonetics = File("src/main/assets/lexicon/mandarin_pinyin.tsv").bufferedReader().use(MandarinPhoneticsEngine::fromReader)

internal fun episode(id: String) = episodes.single { it.id == id }
internal fun skill(phrase: String) = mandarin.single { it.targetScript == phrase }
internal fun SkillItem.reviewed(lastReview: Long = START_MS - 86_400_000L) = copy(
    masteryStage = MasteryStage.LEARNING,
    lastReviewMs = lastReview,
    dueAtMs = START_MS - 1_000L,
)

/** Times are offsets from kickoff. A silent note never enters the preceding tutor transcript. */
internal class DirectorCall(
    items: List<SkillItem>,
    episode: EpisodeDefinition? = null,
    completed: Int = 0,
    bridge: BridgeLanguage = BridgeLanguage.ENGLISH,
    language: TargetLanguage = TargetLanguage.MANDARIN,
    level: ProficiencyLevel = ProficiencyLevel.ZERO,
) {
    val events = mutableListOf<String>()
    val director = PedagogicalDirector(phonetics) { events.add(it) }
    val plan = director.planSession(language, bridge, level, items, completed, null, START_MS, episode)
    private var precedingTutor = ""
    private var entryId = 0L

    fun tutor(at: Long, text: String, canSteer: Boolean = true): TutorTurnSteeringOutcome {
        precedingTutor = text
        return director.onTutorTurnComplete(text, START_MS + at, canSteer = canSteer)
    }

    fun user(
        at: Long,
        text: String,
        onset: Int = 1_100,
        audio: Boolean = false,
        reliable: Boolean = true,
    ) = director.observeUserTurn(
        userTranscript = text,
        lastTutorTranscript = precedingTutor,
        onsetMs = onset,
        nowMs = START_MS + at,
        hasTurnAudio = audio,
        userTranscriptEntryId = ++entryId,
        tutorContextReliable = reliable,
    )

    fun confirmOmission(turn: UserTurnObservation, at: Long, heard: String): AsyncAuditObservation =
        director.onAsyncAuditResult(
            requireNotNull(turn.needsAsyncAudit),
            TurnAuditVerdict(passed = false, heardTranscript = heard, fromAudio = true),
            START_MS + at,
        )

    fun notes(kind: String) = events.filter { it.substringAfter("[steer] emit kind=", "").substringBefore(' ') == kind }
    fun finish(at: Long) = director.finishSession(sessionId = 1L, nowMs = START_MS + at)
}

class PedagogicalDirectorTest {
    @Test
    fun `opening confirms only the first of four new items and two failed retries cannot bypass spacing`() {
        val call = DirectorCall(mandarin.filter { it.themeId == "zh_checkin" } + skill("面条").copy(themeId = "zh_checkin"))
        assertEquals(4, call.plan.newItems.size)
        assertEquals(0, call.director.currentHud().introTurns)
        assertTrue(call.plan.systemInstruction.contains(call.plan.newItems.first().targetScript))
        call.plan.newItems.drop(1).forEach { withheld ->
            assertFalse(call.plan.systemInstruction.contains(withheld.targetScript))
        }
        val opening = call.tutor(2_000, "Try 你还好吗, are you okay?")
        assertNull(opening.silentDirective)
        assertEquals(1, opening.hud.introTurns)
        assertEquals(InCallItemStage.T0_MOTOR_ECHO, opening.hud.activeTargetStage)

        val miss = call.user(6_000, "你好吗？", audio = true)
        assertTrue(miss.isOmission)
        assertFalse(miss.isContourComparable)
        assertEquals(0, miss.hud.auditorCatches)
        assertEquals(1, call.confirmOmission(miss, 7_000, "你好吗").hud.auditorCatches)
        assertNotNull(call.tutor(8_000, "Let's keep going.").silentDirective)
        assertEquals(1, call.notes("omission").size)
        call.user(10_000, "好")
        call.tutor(12_000, "Try 你还好吗 again.")
        call.confirmOmission(call.user(15_000, "你好吗", audio = true), 16_000, "你好吗")
        call.tutor(17_000, "One last try: 你还好吗.")
        assertTrue(call.notes("circuit_breaker").isEmpty())
        call.confirmOmission(call.user(20_000, "你好吗", audio = true), 21_000, "你好吗")
        val pivot = call.tutor(22_000, "We'll take a break.")
        assertNotNull(pivot.silentDirective)
        assertEquals(1, call.notes("circuit_breaker").size)
        assertTrue(call.notes("unlock").isEmpty())
        assertEquals(1, pivot.hud.introTurns)
        assertEquals(0, pivot.hud.retrievalTurns)
        assertEquals(0, pivot.hud.coldRecallsPassed)

        call.user(24_000, "好")
        assertNull(call.tutor(26_000, "Let's keep walking.").silentDirective)
        assertTrue(call.notes("callback").isEmpty())
        call.user(30_000, "好")
        assertEquals(0, call.director.currentHud().retrievalTurns)
        assertEquals(1, call.notes("circuit_breaker").size)
        call.tutor(46_999, "Where to next?")
        assertTrue(call.notes("unlock").isEmpty())
        call.user(47_000, "好")
        val unlock = call.tutor(47_001, "We can walk on.")
        assertEquals(1, call.notes("unlock").size)
        assertEquals(1, unlock.hud.introTurns)
    }

    @Test
    fun `fluency call corrects a slip once and stays quiet when the tutor already addressed it`() {
        val items = mandarin.filter { it.themeId == "zh_politeness" }
            .map { it.reviewed().copy(masteryStage = MasteryStage.CONSOLIDATING) }
        val call = DirectorCall(items, completed = 5, level = ProficiencyLevel.BEGINNER)
        assertTrue(call.plan.isFluencySession)
        assertTrue(call.plan.newItems.isEmpty())
        assertTrue(call.plan.dueReviewItems.isNotEmpty())
        call.tutor(2_000, "Here you go.")
        val slip = call.user(10_000, "Thanks.")
        assertEquals("谢谢", slip.evaluatedItem?.targetScript)
        assertEquals(1, slip.hud.auditorCatches)
        assertNotNull(call.tutor(12_000, "Ready to sit?").silentDirective)
        call.user(20_000, "Thanks.")
        assertNull(call.tutor(22_000, "How do we say thank you in Mandarin?").silentDirective)
        assertEquals(1, call.notes("l1_slip").size)
        assertEquals("谢谢", call.finish(25_000).updatedSkillItems.single().targetScript)
    }

    @Test
    fun `addressing a slip stays quiet on that turn without suppressing a later callback`() {
        val items = mandarin.filter { it.themeId == "zh_politeness" }
            .map { it.reviewed().copy(masteryStage = MasteryStage.CONSOLIDATING) }
        val call = DirectorCall(items, completed = 5, level = ProficiencyLevel.BEGINNER)
        call.tutor(2_000, "Here you go.")
        call.user(10_000, "Thanks.")
        assertNotNull(call.tutor(12_000, "Ready to sit?").silentDirective)
        call.user(20_000, "Thanks.")
        assertNull(call.tutor(22_000, "How do we say thank you in Mandarin?").silentDirective)
        call.user(26_000, "谢谢")
        val next = call.tutor(28_000, "不客气。")
        assertNotNull(next.silentDirective)
        assertEquals(1, call.notes("callback").size)
    }

    @Test
    fun `motor echo and primed repetition leave R1 open for an independent answer without rewinding the scene`() {
        val call = DirectorCall(listOf(skill("我要")))
        call.tutor(2_000, "我要 means I want.")
        val motor = call.user(8_000, "我要")
        assertEquals(0, motor.hud.retrievalTurns)
        assertEquals(InCallItemStage.R1_DELAYED, motor.hud.activeTargetStage)
        call.tutor(10_000, "What would you like?")
        call.user(21_000, "How do I say I want?")
        call.tutor(24_000, "Just say 我要 for I want.")
        val primed = call.user(30_000, "我要")
        assertEquals(0, primed.hud.coldRecallsPassed)
        assertEquals(InCallItemStage.R1_DELAYED, primed.hud.activeTargetStage)
        call.tutor(32_000, "How do you say I want?")
        assertTrue(call.notes("omission").isEmpty())
        val independent = call.user(36_000, "我要")
        assertEquals(1, independent.hud.coldRecallsPassed)
        assertEquals(1, independent.hud.retrievalTurns)
        assertEquals(2, call.finish(40_000).scorecard.assistedTurns)
    }

    @Test
    fun `peek shortens stability for the affected delayed attempt`() {
        fun recall(peeked: Boolean): Double {
            val call = DirectorCall(listOf(skill("我要")))
            call.tutor(2_000, "我要 means I want.")
            call.user(5_000, "我要")
            call.tutor(8_000, "Good, the counter is open.")
            call.user(15_000, "好")
            call.tutor(25_000, "How do you say I want?")
            if (peeked) call.director.markHintPeeked()
            val response = call.user(30_000, "我要")
            assertEquals(if (peeked) 0 else 1, response.hud.retrievalTurns)
            return call.finish(60_000).updatedSkillItems.single().stabilityDays
        }
        assertTrue(recall(peeked = true) < recall(peeked = false))
    }

    @Test
    fun `blind audio can heal a misheard motor echo but cannot make it a retrieval`() {
        val call = DirectorCall(listOf(skill("你还好吗")))
        call.tutor(2_000, "Try 你还好吗.")
        val turn = call.user(10_000, "你好吗？", audio = true)
        assertEquals(0, turn.hud.auditorCatches)
        val pending = requireNotNull(turn.needsAsyncAudit)
        assertEquals(1L, pending.transcriptEntryId)
        val healed = call.director.onAsyncAuditResult(
            pending,
            TurnAuditVerdict(passed = false, heardTranscript = "你还好吗", fromAudio = true),
            START_MS + 11_000,
        )
        assertEquals("你还好吗", healed.healedUserTranscript)
        assertEquals(0, healed.hud.auditorCatches)
        assertEquals(InCallItemStage.R1_DELAYED, healed.hud.activeTargetStage)
        assertEquals(0, healed.hud.retrievalTurns)
        assertEquals(1, call.finish(12_000).scorecard.assistedTurns)
    }

    @Test
    fun `Session 21 pushback stays ungraded and multiple eligible chunks count as one retrieval turn`() {
        val cafe = listOf("多少钱", "一杯", "咖啡").map { skill(it).reviewed() }
        val call = DirectorCall(mandarin.filter { it.themeId == "zh_checkin" } + cafe, completed = 5)
        assertTrue(call.plan.isFluencySession)
        assertEquals("Beijing Cafe Counter", call.plan.themeTitle)
        call.tutor(1_000, "Ready?")
        val questions = listOf("What words are unlocked?", "I don't remember.", "Wait, that doesn't make sense.", "I just asked.", "I did.")
        questions.forEachIndexed { index, question ->
            val at = 3_000L + index * 4_000L
            val out = call.user(at, question, audio = true)
            assertEquals(question, 0, out.hud.auditorCatches)
            assertNull(question, out.needsAsyncAudit)
            assertNull(question, call.tutor(at + 2_000, "What would you like to ask?").silentDirective)
        }
        val multi = call.user(25_000, "多少钱, 一杯茶?", audio = true)
        assertEquals(0, multi.hud.auditorCatches)
        assertEquals(2, multi.hud.coldRecallsPassed)
        assertEquals(1, multi.hud.retrievalTurns)
        assertEquals(2, call.finish(27_000).scorecard.independentTargetCount)
    }

    @Test
    fun `episode review excludes off-theme due items and a silent unlock is not a presentation`() {
        val bill = episode("zh_ep04_street_bill")
        val items = mandarin.map {
            if (it.targetScript in setOf("多少钱", "一杯", "我很累")) it.reviewed(START_MS - 3_600_000L) else it
        }
        val call = DirectorCall(items, bill, completed = 20)
        assertEquals(listOf("多少钱"), call.plan.dueReviewItems.map { it.targetScript })
        assertEquals(listOf("太贵了", "这个", "买单"), call.plan.newItems.map { it.targetScript })
        call.tutor(5_000, "Ready to check the bill?")
        call.user(15_000, "多少钱?")
        val cue = call.tutor(18_000, "It is 34 yuan.")
        assertNotNull(cue.silentDirective)
        assertEquals(0, cue.hud.introTurns)
        assertFalse(cue.hud.activeTargetPhrase == "太贵了")
        call.user(21_000, "好")
        val heard = call.tutor(24_000, "太贵了 means too expensive.")
        assertEquals("太贵了", heard.hud.activeTargetPhrase)
        assertEquals(1, heard.hud.introTurns)
    }

    @Test
    fun `Whisper Hint is local to one skill and preserves credit for other targets`() {
        val cafe = episode("zh_ep01_cafe_order")
        val call = DirectorCall(mandarin.filter { it.id in cafe.targetItemIds }.map { it.reviewed() }, cafe)
        call.tutor(2_000, "How do you say I want?")
        val first = requireNotNull(call.director.requestWhisperHint(0))
        val full = requireNotNull(call.director.requestWhisperHint(1))
        assertEquals("我", first.cueHanzi)
        assertTrue(first.cuePhonetic.endsWith("..."))
        assertEquals("我要", full.cueHanzi)
        assertEquals(first.itemId, full.itemId)
        assertTrue(full.gloss.isNotBlank())
        val mixed = call.user(10_000, "我要咖啡")
        assertEquals(1, mixed.hud.coldRecallsPassed)
        assertFalse(requireNotNull(call.tutor(12_000, "How would you like it?").hud.activeProp).frictionTriggered)
        call.user(19_000, "热的")
        call.tutor(21_000, "Let me check.")
        val report = call.finish(22_000)
        assertEquals(2, report.scorecard.independentTargetCount)
        assertEquals(1, report.scorecard.assistedTurns)
        assertFalse(report.skillUpdates.single { it.targetScript == "我要" }.wasCrossSessionColdWin)
        assertTrue(report.skillUpdates.single { it.targetScript == "咖啡" }.wasCrossSessionColdWin)
    }

    @Test
    fun `placement promotes the introductory themes only for a returning beginner`() {
        assertTrue(PlacementDirector.promoteSkillsForLevel(mandarin, ProficiencyLevel.ZERO, START_MS).isEmpty())
        val promoted = PlacementDirector.promoteSkillsForLevel(mandarin, ProficiencyLevel.BEGINNER, START_MS)
        assertEquals(8, promoted.size)
        assertTrue(promoted.all { it.masteryStage == MasteryStage.CONSOLIDATING })
    }

    @Test
    fun `code switching penalizes only the slipped word and preserves the spoken frame`() {
        val call = DirectorCall(listOf("我要", "咖啡", "谢谢").map { skill(it).reviewed() }, level = ProficiencyLevel.BEGINNER)
        call.tutor(2_000, "What would you like?")
        val mixed = call.user(10_000, "我要 coffee")
        assertEquals(1, mixed.hud.auditorCatches)
        assertEquals(1, mixed.hud.retrievalTurns)
        assertNotNull(call.tutor(12_000, "Anything else?").silentDirective)
        assertTrue(call.notes("l1_slip").single().contains("item=zh-CN:kafei"))
        val clean = call.user(25_000, "我要咖啡")
        assertEquals(1, clean.hud.auditorCatches)
        call.tutor(27_000, "Here you go.")
        assertNull(call.user(40_000, "好的").evaluatedItem)
        val report = call.finish(42_000)
        val updates = report.updatedSkillItems.associateBy { it.targetScript }
        assertEquals(0, updates.getValue("我要").l1SlipCount)
        assertEquals(1, updates.getValue("咖啡").l1SlipCount)
        assertEquals(1, updates.getValue("我要").coldRecallStreak)
        assertEquals(0, updates.getValue("咖啡").coldRecallStreak)
    }

    @Test
    fun `wrong isolated phrase after explicit elicitation is corrected and unattempted reviews are untouched`() {
        val call = DirectorCall(listOf("没关系", "对不起", "不客气").map { skill(it).reviewed() }, completed = 5)
        call.tutor(2_000, "How would you tell me it doesn't matter?")
        val confused = call.user(10_000, "对不起。")
        assertTrue(confused.hadErrorOrRetry)
        assertEquals("没关系", confused.evaluatedItem?.targetScript)
        assertEquals(1, confused.hud.auditorCatches)
        assertNotNull(call.tutor(12_000, "Okay!").silentDirective)
        val updates = call.finish(60_000).updatedSkillItems
        assertTrue(updates.any { it.targetScript == "没关系" })
        assertFalse(updates.any { it.targetScript == "不客气" })
    }

    @Test
    fun `multi-word answer is neither isolated contour evidence nor a wrong-phrase confusion`() {
        val call = DirectorCall(listOf("你还好吗", "热的", "咖啡").map { skill(it).reviewed() }, completed = 5)
        call.tutor(3_000, "Say 热的咖啡 for hot coffee. After that ask me again, 'Are you okay?'")
        val sentence = call.user(10_000, "我要热的咖啡。")
        assertFalse(sentence.hadErrorOrRetry)
        assertFalse(sentence.isContourComparable)
        assertEquals(0, sentence.hud.auditorCatches)
        call.tutor(20_000, "Now ask me: are you okay?")
        assertTrue(call.user(25_000, "你还好吗？").isContourComparable)
    }

    @Test
    fun `Session 22 known reuse updates two skills but only the unprimed one earns independent credit`() {
        val cafe = episode("zh_ep01_cafe_order")
        val items = mandarin.map {
            if (it.id in cafe.targetItemIds || it.targetScript in setOf("一杯", "冰的")) it.reviewed() else it
        }
        val call = DirectorCall(items, cafe, completed = 21)
        assertEquals(cafe.targetItemIds, call.plan.dueReviewItems.map { it.id })
        assertTrue(call.plan.systemInstruction.contains("一杯"))
        assertTrue(call.plan.systemInstruction.contains("冰的"))
        call.tutor(15_000, "对不起，今天只有冰的！")
        val reuse = call.user(20_000, "一杯冰的。")
        assertEquals(0, reuse.hud.auditorCatches)
        assertNotNull(reuse.evaluatedItem)
        assertEquals(1, reuse.hud.coldRecallsPassed)
        assertEquals(0, reuse.hud.retrievalTurns)
        val report = call.finish(60_000)
        assertEquals(1, report.scorecard.outsidePlanReuseCount)
        assertEquals(setOf("一杯", "冰的"), report.updatedSkillItems.map { it.targetScript }.toSet())
    }

    @Test
    fun `Session 23 bilingual help with quoted Hanzi and polite closing is not a slip`() {
        val call = DirectorCall(listOf("我要", "咖啡", "谢谢").map { skill(it).reviewed() }, completed = 22)
        call.tutor(2_000, "Ready?")
        val quote = call.user(5_000, "What does 欢迎光临 mean?", audio = true)
        assertNull(quote.needsAsyncAudit)
        assertNull(call.tutor(7_000, "It means Welcome!").silentDirective)
        val polite = call.user(15_000, "How do I say 'no'? Thank you.", audio = true)
        assertEquals(0, polite.hud.auditorCatches)
        assertNull(call.tutor(17_000, "No means 不要.").silentDirective)
        assertTrue(call.finish(18_000).updatedSkillItems.isEmpty())
    }

    @Test
    fun `Session 24 stale echo releases after confirmed spacing and three-character synonym is not an isolated contour`() {
        val noodles = episode("zh_ep05_noodle_shop")
        val items = mandarin.map { if (it.targetScript in setOf("我要", "不要")) it.reviewed() else it }
        val call = DirectorCall(items, noodles, completed = 23)
        call.tutor(3_000, "Try 面条, noodles.")
        call.user(10_000, "面条")
        call.tutor(12_000, "The noodles are ready.")
        call.user(15_000, "好。")
        call.tutor(23_000, "How do you say I want noodles?")
        call.user(28_000, "我要面条。")
        call.tutor(30_000, "好！")
        assertTrue(call.notes("unlock").isEmpty())
        call.user(46_000, "好")
        assertNotNull(call.tutor(48_000, "How spicy?").silentDirective)
        assertTrue(call.notes("unlock").single().contains("item=zh-CN:bu_la"))
        call.user(50_000, "好")
        val second = call.tutor(53_000, "不辣 means not spicy.")
        assertEquals(2, second.hud.introTurns)
        val synonym = call.user(58_000, "不要辣。")
        assertEquals("zh-CN:bu_yao", synonym.evaluatedItem?.id)
        assertFalse(synonym.isContourComparable)
        assertFalse(requireNotNull(call.tutor(60_000, "好的！").hud.activeProp).frictionTriggered)
        val help = call.user(65_000, "I have no clue.")
        assertEquals(0, help.hud.auditorCatches)
        assertNull(call.tutor(67_000, "It means not spicy.").silentDirective)

        // The noodles R2 callback may be due before the next unlock. It cannot deadlock the scene.
        for (at in listOf(98_000L, 105_000L, 112_000L, 119_000L)) {
            call.user(at - 2_000, "好。")
            call.tutor(at, "好的！")
            if (call.notes("unlock").any { it.contains("item=zh-CN:yi_wan") }) break
        }
        assertTrue(call.notes("unlock").any { it.contains("item=zh-CN:yi_wan") })
        call.user(122_000, "好")
        val third = call.tutor(124_000, "一碗 means one bowl.")
        assertEquals("一碗", third.hud.activeTargetPhrase)
        assertEquals(3, third.hud.introTurns)
        val report = call.finish(125_000)
        assertEquals(1, report.scorecard.independentTargetCount)
        assertFalse(report.updatedSkillItems.any { it.targetScript == "不辣" })
    }

    @Test
    fun `Session 25 callback applies to the next tutor reply and an echo cannot rearm it before the why question`() {
        val subway = episode("zh_ep03_subway_checkin")
        val call = DirectorCall(mandarin.filter { it.id in subway.targetItemIds }.map { it.reviewed() }, subway, completed = 24)
        call.tutor(2_000, "Ask me if I am okay.")
        call.user(10_000, "好的")
        call.tutor(12_000, "好！ How are you feeling?")
        call.user(20_000, "好的")
        val cue = call.tutor(22_000, "好的！ Let's sit down.")
        assertNotNull(cue.silentDirective)
        assertTrue(call.notes("callback").single().contains("item=zh-CN:wo_hen_lei"))
        assertEquals("你还好吗", cue.hud.activeTargetPhrase)
        val beforeCue = call.user(25_000, "我累", audio = true)
        assertNull(beforeCue.needsAsyncAudit)
        assertEquals(0, beforeCue.hud.auditorCatches)
        val answer = call.tutor(27_000, "Say 我很累.")
        assertEquals("我很累", answer.hud.activeTargetPhrase)
        val echo = call.user(30_000, "我很累。")
        assertEquals(0, echo.hud.retrievalTurns)
        call.tutor(32_000, "好！ Rest is important.")
        call.user(50_000, "好的")
        call.tutor(52_000, "好的！ Let's sit down.")
        val callbacks = call.notes("callback")
        assertEquals(1, callbacks.count { it.contains("item=zh-CN:wo_hen_lei") })
        assertTrue(callbacks.any { it.contains("item=zh-CN:weishenme") && it.contains("role=ask") })
        call.user(55_000, "好")
        call.tutor(57_000, "I ran home. Ask me why!")
        assertEquals(1, call.user(61_000, "为什么？").hud.retrievalTurns)
        val opaque = call.tutor(63_000, "好的。那准备点单吗？")
        assertNotNull(opaque.silentDirective)
        assertEquals(1, call.notes("stage0_guardrail").size)
        call.user(70_000, "好的")
        call.tutor(72_000, "好的！ Ready to order?")
        call.user(80_000, "好的")
        call.tutor(82_000, "我很累！你还好吗？")
        assertEquals(1, call.notes("stage0_guardrail").size)
        assertEquals(1, call.notes("callback").count { it.contains("item=zh-CN:wo_hen_lei") })
    }
}
