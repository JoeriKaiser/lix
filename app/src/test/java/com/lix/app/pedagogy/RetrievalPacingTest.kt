package com.lix.app.pedagogy

import com.lix.app.domain.model.InCallItemStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalPacingTest {
    @Test
    fun `next introduction is eligible at 45000 ms after the heard presentation not the silent cue`() {
        val first = skill("面条")
        val second = skill("不辣")
        val pacing = RetrievalPacing(START_MS) {}
        pacing.add(first)
        pacing.add(second)
        assertEquals(first.id, pacing.scheduleIntroduction(START_MS)?.skill?.id)
        assertEquals(first.id, pacing.observeIntroduction(exposed = true, START_MS + 5_000)?.skill?.id)
        val echo = pacing.targets.getValue(first.id)
        echo.advance(
            RecallAttempt(
                first, 1, START_MS + 8_000, 900,
                contextReliable = true,
                stage = echo.stage,
                eligible = false,
                assisted = true,
                spontaneous = false,
                beforeExposure = false,
            ),
        )

        assertNull(pacing.scheduleIntroduction(START_MS + 49_999))
        assertEquals(second.id, pacing.scheduleIntroduction(START_MS + 50_000)?.skill?.id)
        assertEquals(1, pacing.introCount)
        assertNull(pacing.scheduleIntroduction(START_MS + 100_000))
        assertEquals(second.id, pacing.observeIntroduction(exposed = true, START_MS + 100_000)?.skill?.id)
        assertEquals(2, pacing.introCount)
    }

    @Test
    fun `ignored introduction is retried once on a later exchange then the next item can be offered`() {
        val first = skill("面条")
        val next = skill("不辣")
        val events = mutableListOf<String>()
        val pacing = RetrievalPacing(START_MS) { events.add(it) }
        pacing.add(first)
        pacing.add(next)
        assertEquals(first.id, pacing.scheduleIntroduction(START_MS)?.skill?.id)
        assertNull(pacing.observeIntroduction(exposed = false, START_MS + 2_000))
        assertNull(pacing.scheduleIntroduction(START_MS + 3_000))
        pacing.completeExchange()
        assertEquals(first.id, pacing.scheduleIntroduction(START_MS + 5_000)?.skill?.id)
        assertNull(pacing.observeIntroduction(exposed = false, START_MS + 8_000))
        pacing.completeExchange()
        assertEquals(next.id, pacing.scheduleIntroduction(START_MS + 11_000)?.skill?.id)
        assertEquals(0, pacing.introCount)
        assertEquals(InCallItemStage.PENDING, pacing.targets.getValue(first.id).stage)
        pacing.logSummary()
        assertTrue(events.any { it == "[intro] totals scheduled=3 observed=0 unconfirmed=3" })
    }

    @Test
    fun `R1 needs an intervening exchange R2 needs a combination and R3 belongs to the closing scene`() {
        val item = skill("面条")
        val events = mutableListOf<String>()
        val pacing = RetrievalPacing(START_MS) { events.add(it) }
        pacing.add(item)
        pacing.scheduleIntroduction(START_MS)
        val target = requireNotNull(pacing.observeIntroduction(exposed = true, START_MS + 5_000))

        var turn = 0

        fun recall(offset: Long, combined: Boolean, assisted: Boolean = false, closing: Boolean = false) {
            val now = START_MS + offset
            target.advance(
                RecallAttempt(
                    item, ++turn, now, 900,
                    contextReliable = true,
                    stage = target.stage,
                    eligible = pacing.eligible(target, now, combined, closing),
                    assisted = assisted,
                    spontaneous = false,
                    beforeExposure = false,
                ),
            )
        }

        recall(8_000, combined = false, assisted = true)
        assertEquals(InCallItemStage.R1_DELAYED, target.stage)
        recall(25_000, combined = false)
        assertEquals(InCallItemStage.R1_DELAYED, target.stage)
        pacing.completeExchange()
        pacing.checkWindows(START_MS + 40_001)
        pacing.checkWindows(START_MS + 41_000)
        assertEquals(1, events.count { it.startsWith("[pace] missed") && it.endsWith("stage=R1_DELAYED") })
        recall(43_000, combined = false)
        assertEquals(InCallItemStage.R2_RECOMBINED, target.stage)
        recall(94_999, combined = true)
        recall(95_000, combined = false)
        assertEquals(InCallItemStage.R2_RECOMBINED, target.stage)
        recall(95_000, combined = true)
        assertEquals(InCallItemStage.R3_COLD_EXIT, target.stage)
        assertFalse(pacing.eligible(target, START_MS + 239_999, combined = true, closing = true))
        assertFalse(pacing.eligible(target, START_MS + 240_000, combined = false, closing = false))
        assertTrue(pacing.eligible(target, START_MS + 240_000, combined = false, closing = true))
        recall(240_000, combined = false, closing = true)
        assertEquals(InCallItemStage.CLEARED, target.stage)
    }
}
