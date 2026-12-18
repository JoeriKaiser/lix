package com.lix.app.pedagogy

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.TurnAuditVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Session29DirectorTest {
    @Test
    fun `Session 29 credits one subway retrieval and two outside skills without unlocking rain`() {
        val subway = episode("zh_ep03_subway_checkin")
        val call = DirectorCall(
            mandarin.filter { it.id in subway.targetItemIds || it.targetScript in setOf("我要", "一杯", "咖啡") }
                .map { it.reviewed() },
            subway,
            completed = 28,
        )
        assertEquals(4, call.plan.dueReviewItems.size)
        assertTrue(call.plan.newItems.isEmpty())
        val opening = call.tutor(3_000, "地铁站见！ Ask if I am okay.")
        assertEquals(0, opening.hud.retrievalTurns)
        assertEquals(0, opening.hud.introTurns)
        // Controlled offsets reproduce the transcript pattern; the original attempts had no verified onset.
        assertEquals(1, call.user(8_000, "你还好吗？", onset = 0).hud.retrievalTurns)
        call.tutor(13_000, "我很累。 It means I'm very tired.")
        assertEquals(1, call.user(19_000, "我很累。", onset = 0).hud.retrievalTurns)
        call.tutor(25_000, "为什么 means why.")
        assertEquals(1, call.user(31_000, "为什么？", onset = 0).hud.retrievalTurns)
        call.tutor(40_000, "There is 咖啡, which means coffee.")
        assertEquals(1, call.user(49_000, "我要一杯咖啡。", onset = 0).hud.retrievalTurns)
        val prop = requireNotNull(call.tutor(58_000, "Here's your order.").hud.activeProp)
        assertFalse(prop.frictionTriggered)
        assertEquals("MEETING", prop.prop.items.single { it.id == "exit_a" }.badge)
        assertEquals(0, call.user(68_000, "What does 因为 mean?", onset = 0).hud.auditorCatches)
        call.tutor(74_000, "因为 means because.")

        val report = call.finish(127_200)
        assertEquals(1, report.scorecard.retrievalTurns)
        assertEquals(1, report.scorecard.independentTargetCount)
        assertEquals(2, report.scorecard.outsidePlanReuseCount)
        assertEquals(3, report.scorecard.assistedTurns)
        assertEquals(4, report.scorecard.plannedTargetCount)
        assertEquals(0, report.scorecard.introTurns)
        assertNull(report.scorecard.retrievalToIntroRatio)
        assertEquals(0, report.coldRecallsPassed)
        assertEquals(0, report.crossSessionColdWins)
        assertFalse(report.episodeCompleted)
        assertTrue(call.notes("friction").isEmpty())
        assertEquals(setOf("你还好吗", "我很累", "为什么", "我要", "一杯", "咖啡"), report.updatedSkillItems.map { it.targetScript }.toSet())
    }

    @Test
    fun `a fast supplied answer cannot turn a later independent response into a first test win`() {
        for (onset in listOf(900, 3_001)) {
            val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
            call.tutor(2_000, "Say 你还好吗 to ask if I am okay.")
            assertEquals(0, call.user(3_000, "你还好吗", onset = 250).hud.retrievalTurns)
            call.tutor(7_000, "Now ask me: are you okay?")
            val originalTest = call.user(11_000, "你还好吗", onset = onset)
            assertEquals(1, originalTest.hud.retrievalTurns)
            assertEquals(0, originalTest.hud.coldRecallsPassed)
            val report = call.finish(12_000)
            assertEquals(1, report.scorecard.assistedTurns)
            assertEquals(0, report.crossSessionColdWins)
            assertEquals(onset, report.updatedSkillItems.single().medianOnsetMs)
        }
    }

    @Test
    fun `review first test cannot be upgraded by a faster later recombination`() {
        val call = DirectorCall(listOf("你还好吗", "我很累").map { skill(it).reviewed() }, completed = 0)
        call.tutor(2_000, "Ask me: are you okay?")
        call.user(7_000, "你还好吗", onset = 3_001)
        call.tutor(91_000, "Ask again and tell me how you feel.")
        val later = call.user(93_000, "你还好吗？我很累。", onset = 800)
        assertEquals(2, later.hud.retrievalTurns)
        val report = call.finish(95_000)
        assertFalse(report.skillUpdates.single { it.targetScript == "你还好吗" }.wasCrossSessionColdWin)
        assertTrue(report.skillUpdates.single { it.targetScript == "我很累" }.wasCrossSessionColdWin)
        assertEquals(1, report.crossSessionColdWins)
    }

    @Test
    fun `timing boundary is inclusive and review age is measured at speech rather than hang-up`() {
        val phrase = "你还好吗"
        val at = 5_000L
        val gap = 16L * 3_600_000L
        for ((onset, ageAtSpeech, expected) in listOf(
            Triple(0, gap, 0),
            Triple(3_000, gap - 1, 0),
            Triple(3_000, gap, 1),
            Triple(3_001, gap, 0),
        )) {
            val call = DirectorCall(listOf(skill(phrase).reviewed(START_MS + at - ageAtSpeech)))
            call.tutor(1_000, "Ask me: are you okay?")
            assertEquals(1, call.user(at, phrase, onset = onset).hud.retrievalTurns)
            assertEquals("onset=$onset age=$ageAtSpeech", expected, call.finish(at + 10_000).crossSessionColdWins)
        }
    }

    @Test
    fun `late blind failure counts once and cannot overwrite a later success or send a stale correction`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(2_000, "Ask me: are you okay?")
        val pending = requireNotNull(call.user(5_000, "你好吗", audio = true).needsAsyncAudit)
        call.tutor(7_000, "Ask me again: are you okay?")
        val success = call.user(9_000, "你还好吗")
        assertEquals(1, success.hud.retrievalTurns)
        val verdict = TurnAuditVerdict(passed = false, heardTranscript = "你好吗", fromAudio = true)
        assertEquals(1, call.director.onAsyncAuditResult(pending, verdict, START_MS + 10_000).hud.auditorCatches)
        assertEquals(1, call.director.onAsyncAuditResult(pending, verdict, START_MS + 10_500).hud.auditorCatches)
        call.tutor(12_000, "Let's wait for the next train.")
        assertTrue(call.notes("omission").isEmpty())
        val report = call.finish(15_000)
        assertEquals(1, report.scorecard.retrievalTurns)
        assertEquals(1, report.repairedErrors)
        assertEquals(0, report.crossSessionColdWins)
        assertEquals(1_100, report.updatedSkillItems.single().medianOnsetMs)
    }

    @Test
    fun `late blind success is graded at the original time and only once`() {
        val phrase = "你还好吗"
        val at = 5_000L
        val lastReview = START_MS + at - (16L * 3_600_000L - 1)
        val call = DirectorCall(listOf(skill(phrase).reviewed(lastReview)))
        call.tutor(2_000, "Ask me: are you okay?")
        val attempt = requireNotNull(call.user(at, "你好吗", onset = 3_000, audio = true).needsAsyncAudit)
        val verdict = TurnAuditVerdict(passed = true, heardTranscript = phrase, fromAudio = true)
        val first = call.director.onAsyncAuditResult(attempt, verdict, START_MS + 10_000)
        assertEquals(phrase, first.healedUserTranscript)
        assertEquals(1, first.hud.retrievalTurns)
        assertEquals(1, first.hud.coldRecallsPassed)
        val repeated = call.director.onAsyncAuditResult(attempt, verdict, START_MS + 11_000)
        assertEquals(1, repeated.hud.retrievalTurns)
        val report = call.finish(12_000)
        assertEquals(START_MS + at, report.updatedSkillItems.single().lastReviewMs)
        assertEquals(0, report.crossSessionColdWins)
    }

    @Test
    fun `empty clip and audit still pending at hang-up are not passes or errors`() {
        for (emptyClip in listOf(false, true)) {
            val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
            call.tutor(2_000, "Ask me: are you okay?")
            val pending = requireNotNull(call.user(5_000, "你好吗", audio = true).needsAsyncAudit)
            if (emptyClip) {
                val outcome = call.director.onAsyncAuditResult(
                    pending,
                    TurnAuditVerdict(passed = true, fromAudio = true),
                    START_MS + 6_000,
                )
                assertNull(outcome.healedUserTranscript)
                assertFalse(outcome.hadErrorOrRetry)
            }
            val report = call.finish(10_000)
            assertTrue(report.updatedSkillItems.isEmpty())
            assertEquals(0, report.scorecard.auditorCatches)
            assertEquals(0, report.scorecard.retrievalTurns)
            assertEquals(0, report.crossSessionColdWins)
        }
    }

    @Test
    fun `reused Director ignores the old verdict and accepts a new transcript with the same entry ID`() {
        val phrase = "你还好吗"
        val prompt = "Ask me: are you okay?"
        val items = listOf(skill(phrase).reviewed())
        val first = DirectorCall(items)
        first.tutor(2_000, prompt)
        val pending = requireNotNull(first.user(5_000, "你好吗", audio = true).needsAsyncAudit)
        val frozen = first.finish(6_000)
        val director = first.director
        val secondStart = START_MS + 30_000
        director.planSession(first.plan.language, first.plan.bridgeLanguage, first.plan.level, items, 0, null, secondStart)
        director.onTutorTurnComplete(prompt, secondStart + 2_000)

        val stale = director.onAsyncAuditResult(
            pending,
            TurnAuditVerdict(passed = true, heardTranscript = phrase, fromAudio = true),
            secondStart + 3_000,
        )
        assertNull(stale.healedUserTranscript)
        assertEquals(0, stale.hud.retrievalTurns)
        val entry = requireNotNull(pending.transcriptEntryId)
        val fresh = director.observeUserTurn(phrase, prompt, 1_100, secondStart + 5_000, userTranscriptEntryId = entry)
        assertEquals(1, fresh.hud.retrievalTurns)
        director.onTutorTurnComplete(prompt, secondStart + 7_000)
        // The same entry cannot consume the new opportunity, even if a duplicate arrives with different text.
        val duplicate = director.observeUserTurn("你好吗", prompt, 1_100, secondStart + 9_000, true, entry)
        assertNull(duplicate.needsAsyncAudit)
        val next = director.observeUserTurn("你好吗", prompt, 1_100, secondStart + 10_000, true, entry + 1)
        assertNotNull(next.needsAsyncAudit)
        assertEquals(1, director.finishSession(2, secondStart + 11_000).scorecard.retrievalTurns)
        assertEquals(0, frozen.scorecard.retrievalTurns)
        assertTrue(frozen.updatedSkillItems.isEmpty())
    }

    @Test
    fun `unreliable preceding tutor context cannot verify independence or confirm an omission`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(2_000, "Ask me: are you okay?", canSteer = false)
        val partial = call.user(4_000, "你好吗", audio = true, reliable = false)
        assertNull(partial.needsAsyncAudit)
        assertEquals(0, partial.hud.auditorCatches)
        val unreliablyPreceded = call.user(8_000, "你还好吗", reliable = false)
        assertEquals(0, unreliablyPreceded.hud.coldRecallsPassed)
        assertEquals(0, call.finish(9_000).crossSessionColdWins)
    }

    @Test
    fun `an active transcript omission with no clip is available for replay but is not a confirmed error`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(2_000, "Ask me: are you okay?")
        val partial = call.user(5_000, "你好吗")
        assertTrue(partial.isOmission)
        assertFalse(partial.hadErrorOrRetry)
        assertFalse(partial.isContourComparable)
        assertNull(partial.needsAsyncAudit)
        assertEquals(0, partial.hud.auditorCatches)
        call.tutor(7_000, "The train is here.")
        assertTrue(call.notes("omission").isEmpty())
        assertTrue(call.finish(8_000).updatedSkillItems.isEmpty())
    }

    @Test
    fun `a confirmed omission takes precedence over a simultaneous known language slip`() {
        val call = DirectorCall(listOf("你还好吗", "咖啡").map { skill(it).reviewed() })
        call.tutor(2_000, "Ask me: are you okay?")
        val attempt = call.user(5_000, "你好吗, coffee", audio = true)
        assertEquals(0, attempt.hud.auditorCatches)
        val verdict = call.confirmOmission(attempt, 6_000, "你好吗, coffee")
        assertEquals(1, verdict.hud.auditorCatches)
        call.tutor(8_000, "We're here now.")
        assertTrue(call.notes("omission").single().contains("item=zh-CN:ni_hai_hao_ma"))
        assertTrue(call.notes("l1_slip").isEmpty())
        assertEquals("你还好吗", call.finish(10_000).updatedSkillItems.single().targetScript)
    }

    @Test
    fun `hinted review later earns practice without regaining first test credit`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(2_000, "Ask me: are you okay?")
        call.director.markHintPeeked()
        assertEquals(0, call.user(5_000, "你还好吗").hud.retrievalTurns)
        call.tutor(7_000, "Ask me again: are you okay?")
        assertEquals(1, call.user(10_000, "你还好吗").hud.retrievalTurns)
        val report = call.finish(12_000)
        assertEquals(1, report.scorecard.assistedTurns)
        assertEquals(0, report.crossSessionColdWins)
    }

    @Test
    fun `an ignored review cue creates neither an opportunity nor a retry`() {
        val call = DirectorCall(listOf("你还好吗", "我很累").map { skill(it).reviewed() })
        call.tutor(2_000, "Ask me: are you okay?")
        call.user(5_000, "好")
        call.tutor(7_000, "Are you okay? Ask me that.")
        call.user(9_000, "好")
        call.tutor(11_000, "Are you okay? Ask me that.")
        assertTrue(call.notes("callback").single().contains("item=zh-CN:wo_hen_lei"))
        val before = call.user(13_000, "我累", audio = true)
        assertNull(before.needsAsyncAudit)
        call.tutor(15_000, "My train is here.")
        val after = call.user(17_000, "我累", audio = true)
        assertNull(after.needsAsyncAudit)
        assertEquals(0, after.hud.auditorCatches)
        call.tutor(19_000, "We can walk home.")
        assertEquals(1, call.notes("callback").size)
    }

    @Test
    fun `recombined R2 and closing R3 require actual learner productions at eligible times`() {
        val noodles = episode("zh_ep05_noodle_shop")
        val call = DirectorCall(listOf(skill("面条"), skill("我要").reviewed()), noodles)
        call.tutor(5_000, "面条 means noodles.")
        call.user(8_000, "面条")
        call.tutor(10_000, "Here is the menu.")
        call.user(15_000, "好")
        call.tutor(22_000, "How do you say noodles?")
        assertEquals(0, call.user(24_999, "面条").hud.retrievalTurns)
        call.tutor(26_000, "How do you say noodles?")
        val r1 = call.user(28_000, "面条")
        assertEquals(1, r1.hud.retrievalTurns)
        assertEquals(InCallItemStage.R2_RECOMBINED, r1.hud.activeTargetStage)

        call.tutor(94_000, "Name the noodles in your order.")
        val isolated = call.user(96_000, "面条")
        assertEquals(1, isolated.hud.retrievalTurns)
        assertEquals(InCallItemStage.R2_RECOMBINED, isolated.hud.activeTargetStage)
        call.tutor(98_000, "Order the noodles in a short sentence.")
        val combined = call.user(100_000, "我要面条")
        assertEquals(2, combined.hud.retrievalTurns)
        assertEquals(InCallItemStage.R3_COLD_EXIT, combined.hud.activeTargetStage)

        call.tutor(237_000, "Before we leave, can you say noodles?")
        val early = call.user(239_999, "面条")
        assertEquals(2, early.hud.retrievalTurns)
        assertEquals(InCallItemStage.R3_COLD_EXIT, early.hud.activeTargetStage)
        call.tutor(240_000, "Before we leave, can you say noodles?")
        val closing = call.user(242_000, "面条")
        assertEquals(3, closing.hud.retrievalTurns)
        assertEquals(InCallItemStage.CLEARED, closing.hud.activeTargetStage)
        val report = call.finish(245_000)
        assertEquals(1, report.scorecard.independentTargetCount)
        assertEquals(1, report.scorecard.outsidePlanReuseCount)
        assertFalse(report.episodeCompleted)
    }

    @Test
    fun `low floor guidance waits for three exchanges and does not repeat on every turn`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(1_000, "Ask me: are you okay?")
        for (exchange in 1..6) {
            val at = 5_000L * exchange
            call.director.recordSpeechDuration(isUser = true, durationMs = 1_000)
            call.director.recordSpeechDuration(isUser = false, durationMs = 4_000)
            call.user(at, "好")
            call.tutor(at + 1_000, "Ask me: are you okay?")
            assertEquals(exchange / 3, call.notes("floor").size)
        }
        val report = call.finish(32_000)
        assertEquals(6_000L, report.learnerSpeechMs)
        assertEquals(0.2f, requireNotNull(report.scorecard.userFloorShare), 0.0001f)
        assertNull(DirectorCall(listOf(skill("你还好吗").reviewed())).finish(8_000).scorecard.userFloorShare)
    }

    @Test
    fun `floor guidance folds into a due callback instead of sending a second note`() {
        val call = DirectorCall(listOf("你还好吗", "我很累").map { skill(it).reviewed() })
        call.tutor(1_000, "Ask me: are you okay?")
        for (exchange in 1..3) {
            val at = 5_000L * exchange
            call.director.recordSpeechDuration(isUser = true, durationMs = 1_000)
            call.director.recordSpeechDuration(isUser = false, durationMs = 4_000)
            call.user(at, "好")
            val reply = if (exchange == 2) "我很累 means I am very tired." else "Ask me: are you okay?"
            call.tutor(at + 1_000, reply)
        }
        val callback = call.notes("callback").single()
        assertTrue(callback.contains("item=zh-CN:wo_hen_lei"))
        assertTrue(callback.contains("floor=true exchange=3"))
        assertTrue(call.notes("floor").isEmpty())
    }

    @Test
    fun `low floor guidance does not demand a longer reply to a help request`() {
        val call = DirectorCall(listOf(skill("你还好吗").reviewed()))
        call.tutor(1_000, "Ask me: are you okay?")
        for (exchange in 1..3) {
            val at = 5_000L * exchange
            call.director.recordSpeechDuration(isUser = true, durationMs = 1_000)
            call.director.recordSpeechDuration(isUser = false, durationMs = 4_000)
            call.user(at, if (exchange < 3) "好" else "What does 你还好吗 mean?")
            call.tutor(at + 1_000, if (exchange < 3) "Ask me: are you okay?" else "It means are you okay.")
        }
        assertTrue(call.notes("floor").isEmpty())
        call.user(20_000, "好")
        call.tutor(21_000, "Ask me: are you okay?")
        assertEquals(1, call.notes("floor").size)
    }

    @Test
    fun `French clarification takes precedence over practice and repeated drift is not sent twice`() {
        val subway = episode("zh_ep03_subway_checkin")
        val call = DirectorCall(mandarin.filter { it.id in subway.targetItemIds }.map { it.reviewed() }, subway, bridge = BridgeLanguage.FRENCH)
        val opening = call.tutor(2_000, "地铁站见！ Super, alors ?", canSteer = false)
        assertNull(opening.silentDirective)
        assertTrue(call.events.any { it.startsWith("[coverage]") && it.contains("gloss=false") })
        val help = call.user(5_000, "Que veut dire 地铁站 ?", audio = true)
        assertNull(help.needsAsyncAudit)
        assertEquals(0, help.hud.auditorCatches)
        assertNotNull(call.tutor(8_000, "地铁站见！ Très bien.").silentDirective)
        assertNull(call.tutor(9_000, "地铁站见！ Très bien.").silentDirective)
        assertNull(call.tutor(12_000, "地铁站 veut dire station de métro.").silentDirective)
        val covered = call.tutor(15_000, "好的。你还好吗？")
        assertNull(covered.silentDirective)
        assertTrue(call.events.last { it.startsWith("[coverage]") }.contains("covered=6 total=6 unknown=0"))
        assertEquals(0, call.finish(18_000).scorecard.introTurns)
    }

    @Test
    fun `subway opening repairs unexplained Mandarin even before a learner turn`() {
        val subway = episode("zh_ep03_subway_checkin")
        val call = DirectorCall(mandarin.filter { it.id in subway.targetItemIds }.map { it.reviewed() }, subway)
        val opening = call.tutor(2_000, "地铁站见！ Ready now?")
        assertNotNull(opening.silentDirective)
        assertEquals(1, call.notes("stage0_guardrail").size)
        assertEquals(0, opening.hud.retrievalTurns)
        assertFalse(requireNotNull(opening.hud.activeProp).frictionTriggered)
        call.user(6_000, "What does 地铁站 mean?")
        assertNull(call.tutor(8_000, "地铁站 means subway station.").silentDirective)
        assertTrue(call.events.last { it.startsWith("[coverage]") }.contains("gloss=true"))
        assertEquals(0, call.finish(9_000).scorecard.introTurns)
    }

    @Test
    fun `two distinct R1 successes unlock one twist but a response after the twist is needed to complete`() {
        val cafe = episode("zh_ep01_cafe_order")
        for (responded in listOf(false, true)) {
            val call = DirectorCall(mandarin.filter { it.id in cafe.targetItemIds }.map { it.reviewed() }, cafe)
            call.tutor(2_000, "What would you like?")
            call.user(5_000, "我要")
            call.tutor(7_000, "What would you like?")
            call.user(10_000, "我要")
            val before = requireNotNull(call.tutor(12_000, "What are you ordering?").hud.activeProp)
            assertFalse(before.frictionTriggered)
            assertEquals("HOT / ICED", before.prop.items.single { it.id == "coffee" }.badge)
            call.user(15_000, "咖啡")
            val twist = call.tutor(17_000, "Let me check.")
            assertNotNull(twist.silentDirective)
            val after = requireNotNull(twist.hud.activeProp)
            assertTrue(after.frictionTriggered)
            assertEquals("ICED ONLY", after.prop.items.single { it.id == "coffee" }.badge)
            call.user(19_000, "好")
            call.tutor(21_000, "Only iced coffee left! Would you like that?")
            if (responded) {
                val response = call.user(24_000, "不要")
                assertEquals(0, response.hud.auditorCatches)
                call.tutor(27_000, "Okay, no problem.")
            }
            val report = call.finish(28_000)
            assertEquals(1, call.notes("friction").size)
            assertEquals(responded, report.episodeCompleted)
        }
    }

    @Test
    fun `Japanese and Spanish do not run the Mandarin comprehension guardrail`() {
        for (language in listOf(TargetLanguage.JAPANESE, TargetLanguage.SPANISH)) {
            val call = DirectorCall(StarterCurriculum.seedItems().filter { it.languageCode == language.code }, language = language)
            assertNull(call.tutor(2_000, "地铁站见！").silentDirective)
            assertFalse(call.events.any { it.startsWith("[coverage]") })
        }
    }

    @Test
    fun `Stage 0 guardrail re-engages after two exchanges of persistent drift`() {
        val cafe = episode("zh_ep01_cafe_order")
        val call = DirectorCall(mandarin.filter { it.id in cafe.targetItemIds }.map { it.reviewed() }, cafe)
        assertNotNull(call.tutor(2_000, "要冷的还是热的？").silentDirective)
        assertEquals(1, call.notes("stage0_guardrail").size)

        call.user(6_000, "热的")
        assertNull(call.tutor(9_000, "要一杯咖啡吗？").silentDirective)
        assertEquals(1, call.notes("stage0_guardrail").size)

        call.user(12_000, "好")
        assertNotNull(call.tutor(15_000, "来，你的热咖啡。想加牛奶吗？").silentDirective)
        assertEquals(2, call.notes("stage0_guardrail").size)
    }

    @Test
    fun `interrupted tutor turn still confirms an already-spoken introduction`() {
        val cafe = episode("zh_ep01_cafe_order")
        val call = DirectorCall(mandarin.filter { it.id in cafe.targetItemIds }, cafe)
        val outcome = call.director.onTutorTurnComplete(
            tutorTranscript = "",
            nowMs = START_MS + 4_000,
            canSteer = false,
            interruptedTranscript = "To say \"I want,\" use 我要. Hear that rhythm: 我要.",
        )
        assertEquals(1, outcome.hud.introTurns)
        assertEquals(InCallItemStage.T0_MOTOR_ECHO, outcome.hud.activeTargetStage)
        val echo = call.user(6_000, "我要")
        assertEquals(InCallItemStage.R1_DELAYED, echo.hud.activeTargetStage)
    }

    @Test
    fun `Whisper Hint step 1 reveals only the first syllable for spaceless words and skips inverted Spanish punctuation`() {
        val cafeCall = DirectorCall(listOf(skill("咖啡").reviewed()))
        val mandarinStep1 = requireNotNull(cafeCall.director.previewWhisperHint(0))
        assertEquals("kā ...", mandarinStep1.cuePhonetic)
        assertEquals("咖", mandarinStep1.cueHanzi)

        val spanishSkill = StarterCurriculum.seedItems().single { it.id == "es-ES:cuanto_es" }
        val spanishCall = DirectorCall(listOf(spanishSkill.reviewed()), language = TargetLanguage.SPANISH)
        val spanishStep1 = requireNotNull(spanishCall.director.previewWhisperHint(0))
        assertEquals("Cuánto ...", spanishStep1.cuePhonetic)
        assertEquals("C", spanishStep1.cueHanzi)
    }

    @Test
    fun `later assisted echo does not erase a NEW item R1 cold win`() {
        val noodles = episode("zh_ep05_noodle_shop")
        val call = DirectorCall(listOf(skill("面条")), noodles)
        call.tutor(5_000, "面条 means noodles.")
        call.user(8_000, "面条")
        call.tutor(10_000, "Here is the menu.")
        call.user(15_000, "好")
        call.tutor(26_000, "How do you say noodles?")
        val r1 = call.user(28_000, "面条", onset = 1_200)
        assertEquals(1, r1.hud.coldRecallsPassed)

        // Tutor later supplies 面条 again and learner echoes it; R1 cold win must stand.
        call.tutor(96_000, "Here is your 面条.")
        call.user(98_000, "面条", onset = 800)
        val report = call.finish(105_000)
        assertEquals(1, report.coldRecallsPassed)
    }
}
