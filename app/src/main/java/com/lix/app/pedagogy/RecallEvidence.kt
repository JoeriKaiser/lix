package com.lix.app.pedagogy

import com.lix.app.domain.model.FsrsGrade
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SkillItem

/** Evidence is captured at speech time. A blind audit supplies only the missing verdict. */
internal data class RecallAttempt(
    val skill: SkillItem,
    val turn: Int,
    val timeMs: Long,
    val onsetMs: Int,
    val contextReliable: Boolean,
    val stage: InCallItemStage?, // null for vocabulary outside the plan
    val eligible: Boolean,
    val assisted: Boolean,
    val spontaneous: Boolean,
    val beforeExposure: Boolean,
)

internal enum class RecallError { OMISSION, L1_SLIP, CONFUSION }

internal class SkillEvidence(val skill: SkillItem) {
    var exposed = false
    var hadSlip = false
        private set
    private var firstTestTurn: Int? = null
    private var firstErrorTurn: Int? = null
    var latestSuccessTurn = 0
        private set
    private var selected: RecallAttempt? = null
    private var selectedPassed = false

    val gradedAttempt: RecallAttempt? get() = selected
    val repaired: Boolean get() = latestSuccessTurn > (firstErrorTurn ?: Int.MAX_VALUE)
    val grade: FsrsGrade?
        get() {
            val attempt = selected ?: return null
            // Later practice can repair a failure, but cannot recreate an unexposed first test.
            val firstTry = skill.masteryStage == MasteryStage.NEW ||
                (attempt.turn == firstTestTurn && attempt.beforeExposure)
            return SpokenFsrsScheduler.inferGrade(
                passed = selectedPassed,
                requiredHintOrPrompt = !firstTry || attempt.assisted || !attempt.eligible || !attempt.contextReliable,
                onsetMs = attempt.onsetMs,
                spontaneousUnprimed = firstTry && attempt.spontaneous,
            )
        }

    /** Reserve the first test even if its audit never resolves. Don't grade the reservation. */
    fun reserve(attempt: RecallAttempt) {
        if (attempt.beforeExposure && attempt.contextReliable && !attempt.assisted && attempt.eligible &&
            attempt.turn < (firstTestTurn ?: Int.MAX_VALUE)
        ) firstTestTurn = attempt.turn
    }

    fun record(attempt: RecallAttempt, error: RecallError?) {
        reserve(attempt)
        if (error == null) {
            latestSuccessTurn = maxOf(attempt.turn, latestSuccessTurn)
        } else {
            if (error == RecallError.L1_SLIP) hadSlip = true
            firstErrorTurn = minOf(attempt.turn, firstErrorTurn ?: Int.MAX_VALUE)
        }
        val prior = selected
        val replace = when {
            prior == null -> true
            // A late error may explain a later repair but cannot replace that success.
            error != null && selectedPassed && attempt.turn < prior.turn -> false
            skill.masteryStage == MasteryStage.NEW -> {
                // Motor practice is a fallback, never a substitute for a later delayed attempt,
                // and a later assisted echo cannot erase an independent delayed pass.
                val priorIndependentPass = prior.eligible && !prior.assisted && selectedPassed
                when {
                    prior.eligible != attempt.eligible -> attempt.eligible
                    priorIndependentPass && attempt.assisted -> false
                    else -> attempt.turn > prior.turn
                }
            }
            // An unexposed first test can qualify; later successes can only earn practice credit.
            prior.turn == firstTestTurn && selectedPassed -> false
            attempt.turn == firstTestTurn && error == null -> true
            selectedPassed && error != null -> false
            !selectedPassed && error == null -> true
            else -> attempt.turn > prior.turn
        }
        if (replace) {
            selected = attempt
            selectedPassed = error == null
        }
    }
}

/** Item and turn counts deliberately have different keys, including on an asynchronous correction. */
internal class RecallEvidence(private val log: (String) -> Unit) {
    val skills = linkedMapOf<String, SkillEvidence>()
    private val retrieved = mutableSetOf<Int>()
    private val assisted = mutableSetOf<Int>()
    private val independent = mutableSetOf<String>()
    private val r1 = mutableSetOf<String>()
    private val outside = mutableSetOf<String>()
    private val cold = mutableSetOf<String>()
    var catches = 0
        private set

    val retrievalTurns get() = retrieved.size
    val assistedTurns get() = assisted.size
    val independentCount get() = independent.size
    val r1Count get() = r1.size
    val outsideCount get() = outside.size
    val coldCount get() = cold.size

    fun history(skill: SkillItem): SkillEvidence = skills.getOrPut(skill.id) { SkillEvidence(skill) }

    fun record(attempt: RecallAttempt, error: RecallError? = null) {
        val id = attempt.skill.id
        val result = when {
            error != null -> {
                catches++
                error.name.lowercase()
            }
            attempt.assisted -> {
                assisted.add(attempt.turn)
                "assisted"
            }
            !attempt.eligible -> {
                logAttempt(attempt, "early")
                return
            }
            !attempt.contextReliable -> "unverified_context"
            attempt.stage == null -> {
                outside.add(id)
                "outside"
            }
            else -> {
                retrieved.add(attempt.turn)
                independent.add(id)
                if (attempt.stage == InCallItemStage.R1_DELAYED) r1.add(id)
                "independent"
            }
        }
        val history = history(attempt.skill)
        history.record(attempt, error)
        val grade = history.grade
        if (grade != null && SpokenFsrsScheduler.isColdWin(grade)) cold.add(id) else cold.remove(id)
        logAttempt(attempt, result)
    }

    fun logAttempt(attempt: RecallAttempt, result: String) {
        val timing = when {
            attempt.onsetMs <= 0 -> "unknown"
            attempt.onsetMs > 3_000 -> "slow"
            else -> "known"
        }
        log(
            "[observe] turn=${attempt.turn} item=${attempt.skill.id} stage=${attempt.stage ?: "outside"} " +
                "result=$result onsetMs=${attempt.onsetMs} timing=$timing clock=server",
        )
    }
}
