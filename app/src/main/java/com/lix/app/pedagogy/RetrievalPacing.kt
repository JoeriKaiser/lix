package com.lix.app.pedagogy

import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SkillItem

/** A scheduled introduction stays PENDING until the tutor actually says the phrase. */
internal class RetrievalTarget(val skill: SkillItem, startMs: Long) {
    val isReview = skill.masteryStage != MasteryStage.NEW
    var stage = if (isReview) InCallItemStage.R1_DELAYED else InCallItemStage.PENDING
    var anchorMs = startMs
    var introExchange = 0
    var introAttempts = 0
    var retryAfterExchange = -1
    var callbackCount = 0
    var lastCallbackStage: InCallItemStage? = null
    var missedStage: InCallItemStage? = null
    var lastPracticeTurn = 0
    var lastExposedExchange = -1
    var releasedAtExchange = -1
    var missedAttempts = 0
    var resumeAfterExchange = 0

    fun advance(attempt: RecallAttempt) {
        // A late audit must not consume the next stage or move an item backwards.
        if (stage != attempt.stage) return
        if (stage == InCallItemStage.T0_MOTOR_ECHO) {
            stage = InCallItemStage.R1_DELAYED
        } else if (attempt.eligible && attempt.contextReliable && !attempt.assisted) {
            stage = when (stage) {
                InCallItemStage.R1_DELAYED -> InCallItemStage.R2_RECOMBINED
                InCallItemStage.R2_RECOMBINED -> InCallItemStage.R3_COLD_EXIT
                InCallItemStage.R3_COLD_EXIT -> InCallItemStage.CLEARED
                else -> stage
            }
        }
    }
}

internal class RetrievalPacing(
    private val startMs: Long,
    private val log: (String) -> Unit,
) {
    val targets = linkedMapOf<String, RetrievalTarget>()
    var exchanges = 0
        private set
    var introCount = 0
        private set
    private var scheduledIntros = 0
    private var unconfirmedIntros = 0
    private var lastIntroMs: Long? = null
    private var lastCallbackExchange = 0
    var pendingIntroduction: RetrievalTarget? = null
        private set
    private var introDeferredAt = -1

    fun add(skill: SkillItem) {
        targets[skill.id] = RetrievalTarget(skill, startMs)
    }

    fun completeExchange() {
        exchanges++
    }

    fun nextIntroduction(nowMs: Long): RetrievalTarget? {
        if (pendingIntroduction != null || introDeferredAt == exchanges ||
            targets.values.any { it.stage == InCallItemStage.T0_MOTOR_ECHO }
        ) return null
        val previous = lastIntroMs
        if (previous != null && nowMs - previous < INTRO_SPACING_MS) return null
        if (previous == null && nowMs - startMs < INTRO_SPACING_MS &&
            targets.values.any { it.isReview } && targets.values.none { it.isReview && it.lastPracticeTurn > 0 }
        ) return null
        val next = targets.values.firstOrNull { it.stage == InCallItemStage.PENDING && it.introAttempts < 2 }
        return next?.takeIf { exchanges > it.retryAfterExchange }
    }

    /** The kickoff and all subsequent unlocks share this single eligibility path. */
    fun scheduleIntroduction(nowMs: Long): RetrievalTarget? {
        val target = nextIntroduction(nowMs) ?: return null
        target.introAttempts++
        scheduledIntros++
        pendingIntroduction = target
        log("[intro] scheduled item=${target.skill.id} attempt=${target.introAttempts}")
        return target
    }

    fun observeIntroduction(exposed: Boolean, nowMs: Long): RetrievalTarget? {
        val target = pendingIntroduction ?: return null
        pendingIntroduction = null
        if (!exposed) {
            target.retryAfterExchange = exchanges
            if (target.introAttempts == 2) introDeferredAt = exchanges
            unconfirmedIntros++
            log("[intro] unconfirmed item=${target.skill.id} attempt=${target.introAttempts} deferred=${target.introAttempts == 2}")
            return null
        }
        lastIntroMs = nowMs
        target.anchorMs = nowMs
        target.introExchange = exchanges
        target.stage = InCallItemStage.T0_MOTOR_ECHO
        introCount++
        log("[intro] observed item=${target.skill.id} attempt=${target.introAttempts}")
        return target
    }

    fun logSummary() {
        val unconfirmed = unconfirmedIntros + if (pendingIntroduction == null) 0 else 1
        log("[intro] totals scheduled=$scheduledIntros observed=$introCount unconfirmed=$unconfirmed")
    }

    private fun dueAt(target: RetrievalTarget): Long = when (target.stage) {
        InCallItemStage.R1_DELAYED -> if (target.isReview) startMs else target.anchorMs + 20_000L
        InCallItemStage.R2_RECOMBINED -> target.anchorMs + 90_000L
        InCallItemStage.R3_COLD_EXIT -> startMs + 240_000L
        else -> Long.MAX_VALUE
    }

    private fun deadline(target: RetrievalTarget): Long = when (target.stage) {
        InCallItemStage.T0_MOTOR_ECHO, InCallItemStage.R1_DELAYED -> target.anchorMs + 35_000L
        InCallItemStage.R2_RECOMBINED -> target.anchorMs + 150_000L
        InCallItemStage.R3_COLD_EXIT -> startMs + 300_000L
        else -> Long.MAX_VALUE
    }

    fun eligible(target: RetrievalTarget, nowMs: Long, combined: Boolean, closing: Boolean = false): Boolean {
        if (nowMs < dueAt(target)) return false
        return when (target.stage) {
            InCallItemStage.R1_DELAYED -> target.isReview || exchanges > target.introExchange
            InCallItemStage.R2_RECOMBINED -> combined
            InCallItemStage.R3_COLD_EXIT -> closing
            else -> false
        }
    }

    fun checkWindows(nowMs: Long, allowRelease: Boolean = false) {
        for (target in targets.values) {
            if (allowRelease && target.stage == InCallItemStage.T0_MOTOR_ECHO &&
                exchanges - target.introExchange >= 2 && nowMs - target.anchorMs >= INTRO_SPACING_MS
            ) {
                // A synonym can leave T0 unanswered. Release the lock without awarding a retrieval.
                target.stage = InCallItemStage.R1_DELAYED
                target.releasedAtExchange = exchanges
                log("[pace] release_t0 item=${target.skill.id}")
            }
            val window = if (target.stage == InCallItemStage.T0_MOTOR_ECHO) InCallItemStage.R1_DELAYED else target.stage
            if (nowMs > deadline(target) && target.missedStage != window) {
                target.missedStage = window
                log("[pace] missed item=${target.skill.id} stage=$window")
            }
        }
    }

    fun callback(nowMs: Long, opportunityId: String?, hasCompanion: Boolean): RetrievalTarget? {
        if (exchanges - lastCallbackExchange < 2) return null
        var best: RetrievalTarget? = null
        for (target in targets.values) {
            if (target.skill.id == opportunityId || target.lastExposedExchange == exchanges ||
                target.releasedAtExchange == exchanges || target.lastCallbackStage == target.stage ||
                exchanges < target.resumeAfterExchange ||
                target.callbackCount >= 2 || !eligible(target, nowMs, hasCompanion, closing = true)
            ) continue
            if (best == null || deadline(target) < deadline(best)) best = target
        }
        return best
    }

    fun markCallback(target: RetrievalTarget) {
        lastCallbackExchange = exchanges
        target.callbackCount++
        target.lastCallbackStage = target.stage
    }

    companion object {
        private const val INTRO_SPACING_MS = 45_000L
    }
}
