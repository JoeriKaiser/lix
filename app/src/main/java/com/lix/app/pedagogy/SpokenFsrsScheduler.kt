package com.lix.app.pedagogy

import com.lix.app.domain.model.FsrsGrade
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SkillItem
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Spoken FSRS-5 DSR (Difficulty, Stability, Retrievability) scheduler adapted for active spoken recall.
 *
 * Key adaptations from flashcard FSRS (Ye, Su, & Cao 2022; Laufer & Goldstein 2004):
 * - Lower initial stability (S0) for active spoken recall so Day 0 items schedule first cross-session
 *   verification at 16-24 hours.
 * - Higher initial difficulty (D0 = 5.5) for non-cognate tonal/pitch languages (Mandarin/Japanese)
 *   vs Spanish (D0 = 4.5).
 * - Strict 2 cross-session unassisted cold spoken recalls (>=16h apart, <=3.0s onset) to reach GRADUATED.
 * - Desired Retention = 0.88 for fluid conversational recall without review avalanches.
 */
object SpokenFsrsScheduler {
    private const val DESIRED_RETENTION = 0.88
    private const val MS_PER_HOUR = 3_600_000L
    private const val MS_PER_DAY = 86_400_000L
    private const val CROSS_SESSION_MIN_GAP_MS = 16L * MS_PER_HOUR

    fun inferGrade(
        passed: Boolean,
        requiredHintOrPrompt: Boolean,
        onsetMs: Int,
        spontaneousUnprimed: Boolean = false,
    ): FsrsGrade = when {
        !passed -> FsrsGrade.AGAIN
        requiredHintOrPrompt -> FsrsGrade.HARD
        else -> unassistedGrade(onsetMs, spontaneousUnprimed)
    }

    private fun unassistedGrade(onsetMs: Int, spontaneousUnprimed: Boolean): FsrsGrade = when {
        onsetMs !in 1..3_000 -> FsrsGrade.HARD
        spontaneousUnprimed && onsetMs <= 2_000 -> FsrsGrade.EASY
        else -> FsrsGrade.GOOD
    }

    fun isColdWin(grade: FsrsGrade): Boolean = grade == FsrsGrade.GOOD || grade == FsrsGrade.EASY

    /** [nowMs] is the time of the graded attempt, not the end of the call. */
    fun isCrossSession(item: SkillItem, nowMs: Long): Boolean =
        item.lastReviewMs > 0L && nowMs - item.lastReviewMs >= CROSS_SESSION_MIN_GAP_MS

    fun scheduleReview(
        item: SkillItem,
        grade: FsrsGrade,
        nowMs: Long,
        onsetMs: Int = 0,
        l1SlipOccurred: Boolean = false,
    ): SkillItem {
        val crossSession = isCrossSession(item, nowMs)
        // Apply the timing cap to the whole schedule, even for a caller-supplied grade.
        val reviewGrade = if (isColdWin(grade)) unassistedGrade(onsetMs, grade == FsrsGrade.EASY) else grade

        val initialD = defaultDifficulty(item.languageCode)
        val prevD = if (item.lastReviewMs == 0L) initialD else item.difficulty
        val prevS = if (item.lastReviewMs == 0L) 0.0 else item.stabilityDays

        // Update Difficulty (bounded 1.0..10.0)
        val deltaD = when (reviewGrade) {
            FsrsGrade.AGAIN -> 1.15
            FsrsGrade.HARD -> 0.45
            FsrsGrade.GOOD -> -0.15
            FsrsGrade.EASY -> -0.55
        }
        val nextD = (prevD + deltaD + (0.05 * (initialD - prevD))).coerceIn(1.0, 10.0)

        // Update Stability (days)
        val nextS = when {
            prevS <= 0.0 -> initialStabilityDays(reviewGrade)
            reviewGrade == FsrsGrade.AGAIN -> max(0.4, prevS * 0.35)
            !crossSession -> {
                // FSRS-5 short-term same-day stability adjustment
                val shortFactor = when (reviewGrade) {
                    FsrsGrade.HARD -> 0.85
                    FsrsGrade.GOOD -> 1.05
                    FsrsGrade.EASY -> 1.25
                    FsrsGrade.AGAIN -> 0.5
                }
                max(0.5, prevS * shortFactor)
            }
            else -> {
                val elapsedDays = (nowMs - item.lastReviewMs).toDouble() / MS_PER_DAY
                val retrievability = retrievability(elapsedDays, prevS)
                val difficultyFactor = (11.0 - nextD).coerceAtLeast(1.0)
                val gradeMultiplier = when (reviewGrade) {
                    FsrsGrade.HARD -> 0.75
                    FsrsGrade.GOOD -> 1.0
                    FsrsGrade.EASY -> 1.35
                    FsrsGrade.AGAIN -> 0.35
                }
                val gain = 1.0 + (0.28 * difficultyFactor * prevS.pow(-0.18) * (exp(1.0 - retrievability) - 1.0) * gradeMultiplier)
                (prevS * max(1.15, gain)).coerceAtMost(365.0)
            }
        }

        // Update MasteryStage & cold recall streak
        val nextStreak: Int
        val nextStage: MasteryStage
        if (reviewGrade == FsrsGrade.AGAIN) {
            nextStreak = 0
            nextStage = if (item.masteryStage == MasteryStage.NEW) MasteryStage.LEARNING else MasteryStage.CONSOLIDATING
        } else if (crossSession && isColdWin(reviewGrade)) {
            nextStreak = item.coldRecallStreak + 1
            nextStage = if (nextStreak >= 2) MasteryStage.GRADUATED else MasteryStage.CONSOLIDATING
        } else {
            nextStreak = item.coldRecallStreak
            nextStage = when (item.masteryStage) {
                MasteryStage.NEW -> MasteryStage.LEARNING
                else -> item.masteryStage
            }
        }

        val intervalDays = computeIntervalDays(nextS, nextStage, reviewGrade)
        val dueAtMs = nowMs + (intervalDays * MS_PER_DAY).toLong()

        val nextMedianOnset = when {
            reviewGrade == FsrsGrade.AGAIN || onsetMs <= 0 -> item.medianOnsetMs
            item.medianOnsetMs <= 0 -> onsetMs
            else -> ((item.medianOnsetMs * 0.65) + (onsetMs * 0.35)).toInt()
        }

        val nextScriptTier = computeScriptTier(nextStage, nextStreak)

        return item.copy(
            masteryStage = nextStage,
            scriptTier = nextScriptTier,
            stabilityDays = nextS,
            difficulty = nextD,
            lastReviewMs = nowMs,
            dueAtMs = dueAtMs,
            coldRecallStreak = nextStreak,
            l1SlipCount = item.l1SlipCount + if (l1SlipOccurred) 1 else 0,
            medianOnsetMs = nextMedianOnset,
        )
    }

    fun retrievability(elapsedDays: Double, stabilityDays: Double): Double {
        if (stabilityDays <= 0.0) return 0.0
        val factor = 19.0 / 81.0
        return (1.0 + factor * (elapsedDays / stabilityDays)).pow(-0.5).coerceIn(0.0, 1.0)
    }

    private fun initialStabilityDays(grade: FsrsGrade): Double = when (grade) {
        FsrsGrade.AGAIN -> 0.5
        FsrsGrade.HARD -> 0.75
        FsrsGrade.GOOD -> 0.9
        FsrsGrade.EASY -> 1.5
    }

    private fun computeIntervalDays(stability: Double, stage: MasteryStage, grade: FsrsGrade): Double {
        if (grade == FsrsGrade.AGAIN) return 0.5
        if (stage == MasteryStage.LEARNING) {
            // Day 0 graduated items always verify at 16-24 hours first
            return 0.75
        }
        // Standard FSRS interval formula targeting Desired Retention
        val factor = 19.0 / 81.0
        val raw = (stability / factor) * (DESIRED_RETENTION.pow(-2.0) - 1.0)
        return raw.coerceIn(0.75, 180.0)
    }

    private fun computeScriptTier(stage: MasteryStage, coldStreak: Int): ScriptTier = when {
        stage == MasteryStage.GRADUATED && coldStreak >= 3 -> ScriptTier.TARGET_ONLY
        stage == MasteryStage.GRADUATED || coldStreak >= 2 -> ScriptTier.RUBY
        stage == MasteryStage.CONSOLIDATING || coldStreak >= 1 -> ScriptTier.DELAYED_PHONETIC
        else -> ScriptTier.AUDIO_FIRST
    }

    fun defaultDifficulty(languageCode: String): Double = when (languageCode) {
        "es-ES" -> 4.5
        else -> 5.5
    }
}
