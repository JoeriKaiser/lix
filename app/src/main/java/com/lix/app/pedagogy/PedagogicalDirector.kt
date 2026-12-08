package com.lix.app.pedagogy

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.LivePropState
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.SkillUpdateSummary
import com.lix.app.domain.model.TaperingStage
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.WhisperHint
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.phonetics.MandarinPhoneticsEngine

data class PlannedSession(
    val episodeId: String? = null,
    val language: TargetLanguage,
    val bridgeLanguage: BridgeLanguage,
    val level: ProficiencyLevel,
    val themeTitle: String,
    val settingSummary: String,
    val isFluencySession: Boolean,
    val taperingStage: TaperingStage,
    val completedSessionCount: Int = 0,
    val dueReviewItems: List<SkillItem>,
    val newItems: List<SkillItem>,
    val systemInstruction: String,
    val openingKickoff: String,
)

data class DirectorTurnOutcome(
    val silentDirective: String? = null,
    val needsAsyncAudit: PendingAsyncAudit? = null,
    val healedUserTranscript: String? = null,
    val evaluatedItem: SkillItem? = null,
    val hadErrorOrRetry: Boolean = false,
    val isContourComparable: Boolean = false,
    val hud: DirectorHudSnapshot,
)

data class PendingAsyncAudit(
    val itemId: String,
    val expectedPhrase: String,
    val expectedPhonetic: String,
    val learnerTranscript: String,
    val lastTutorTranscript: String,
    val onsetMs: Int,
    val transcriptEntryId: Long? = null,
    val fallbackMissingElement: String = "",
)

data class FinishedDirectorReport(
    val updatedSkillItems: List<SkillItem>,
    val skillUpdates: List<SkillUpdateSummary>,
    val scorecard: SessionScorecard,
    val coldRecallsPassed: Int,
    val crossSessionColdWins: Int,
    val repairedErrors: Int,
)

/**
 * Deterministic Kotlin Pedagogical Director FSM governing:
 * - Strict progressive item reveal (only item #1 in initial prompt; items #2-#4 withheld until unlocked)
 * - Honest primed-vs-unprimed cold recall verification (tutor-spoiled echoes never count as cold recall)
 * - Peek hint tracking for FSRS-5 grading
 * - Stage 0 comprehensible-input lock and natural in-character tangent handling
 * - Prompt-first corrective feedback with 2-retry anxiety circuit breaker
 */
class PedagogicalDirector(
    phonetics: MandarinPhoneticsEngine,
) {
    private val matcher = TargetTurnMatcher(phonetics)
    private data class TrackedItem(
        val skill: SkillItem,
        val isReview: Boolean,
        var stage: InCallItemStage = InCallItemStage.PENDING,
        var introducedAtMs: Long = 0L,
        var lastPracticedAtMs: Long = 0L,
        var turnsSinceLastPractice: Int = 0,
        var retriesOnCurrentAttempt: Int = 0,
        var hadFailure: Boolean = false,
        var requiredPrompt: Boolean = false,
        var hadL1Slip: Boolean = false,
        var bestOnsetMs: Int = 0,
        var coldRecallPassedInCall: Boolean = false,
        var attemptedInCall: Boolean = false,
    )

    private var activeLanguage: TargetLanguage = TargetLanguage.MANDARIN
    private var activeBridge: BridgeLanguage = BridgeLanguage.ENGLISH
    private var activeEpisode: EpisodeDefinition? = null
    private var liveProp: LivePropState? = null
    private var themeTitle: String = ""
    private var isFluencySession: Boolean = false
    private var taperingStage: TaperingStage = TaperingStage.STAGE_0_ZERO_BASE
    private var newItemBudget: Int = 4

    private val trackedItems = mutableListOf<TrackedItem>()
    private var allKnownItems: List<SkillItem> = emptyList()
    private var activeItemId: String? = null

    private var lastNewIntroAtMs: Long = 0L
    private var introTurns: Int = 0
    private var retrievalTurns: Int = 0
    private var auditorCatches: Int = 0
    private var repairedErrors: Int = 0
    private var coldRecallsPassed: Int = 0
    private var asyncAuditsUsed: Int = 0
    private var userSpeechMs: Long = 0L
    private var tutorSpeechMs: Long = 0L
    private val onsetSamplesMs = mutableListOf<Int>()

    fun planSession(
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        level: ProficiencyLevel,
        allItems: List<SkillItem>,
        completedSessionCount: Int,
        fallbackMemoryBlock: String?,
        nowMs: Long,
        episode: EpisodeDefinition? = null,
    ): PlannedSession {
        resetCounters()
        activeLanguage = language
        activeBridge = bridgeLanguage
        allKnownItems = allItems
        activeEpisode = episode
        liveProp = episode?.let { LivePropState(prop = it.prop) }

        val graduatedCount = allItems.count { it.masteryStage == MasteryStage.GRADUATED }
        taperingStage = TaperingStage.forGraduatedCount(graduatedCount)

        val nonNewItems = allItems.filter { it.masteryStage != MasteryStage.NEW }
        val fluencyDue = episode == null && completedSessionCount > 0 && completedSessionCount % 5 == 0 && nonNewItems.size >= 3
        isFluencySession = fluencyDue

        val maxNewBudget = if (language == TargetLanguage.SPANISH) 5 else 4
        newItemBudget = if (fluencyDue) 0 else maxNewBudget

        val itemsById = allItems.associateBy { it.id }
        val episodeTargetSkills = episode?.targetItemIds?.mapNotNull { itemsById[it] }.orEmpty()

        val dueReviews = nonNewItems
            .filter { it.dueAtMs in 1L..nowMs && episodeTargetSkills.none { ep -> ep.id == it.id } }
            .sortedBy { it.stabilityDays }
            .take(if (fluencyDue) 6 else 2)

        val fallbackFluencyReviews = if (fluencyDue && dueReviews.size < 4) {
            nonNewItems.filterNot { item -> dueReviews.any { it.id == item.id } }
                .sortedBy { it.lastReviewMs }
                .take(6 - dueReviews.size)
        } else {
            emptyList()
        }

        val episodeReviewTargets = episodeTargetSkills.filter { it.masteryStage != MasteryStage.NEW }
        val selectedReviews = (episodeReviewTargets + dueReviews + fallbackFluencyReviews).distinctBy { it.id }

        val languageThemes = StarterCurriculum.THEMES.filter { it.languageCode == language.code }
        val chosenTheme = if (episode != null) {
            null
        } else if (fluencyDue && selectedReviews.isNotEmpty()) {
            val dominantThemeId = selectedReviews
                .groupingBy { it.themeId }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key
            languageThemes.firstOrNull { it.id == dominantThemeId } ?: languageThemes.firstOrNull()
        } else {
            languageThemes.firstOrNull { theme ->
                allItems.any { it.themeId == theme.id && it.masteryStage == MasteryStage.NEW }
            } ?: languageThemes.firstOrNull()
        }

        themeTitle = episode?.title ?: chosenTheme?.title ?: "${language.displayName} Immersion"
        val settingSummary = episode?.settingSummary ?: chosenTheme?.settingSummary
            ?: "An everyday spoken conversation in ${language.displayName}."

        val selectedNew = if (fluencyDue) {
            emptyList()
        } else if (episode != null) {
            episodeTargetSkills
                .filter { it.masteryStage == MasteryStage.NEW && it.spokenDurationMs <= MAX_NEW_ITEM_SPOKEN_MS }
                .take(maxNewBudget)
        } else {
            val themeCandidates = allItems.filter {
                it.masteryStage == MasteryStage.NEW &&
                    it.spokenDurationMs <= MAX_NEW_ITEM_SPOKEN_MS &&
                    (chosenTheme == null || it.themeId == chosenTheme.id)
            }
            val pool = if (themeCandidates.isNotEmpty()) {
                themeCandidates
            } else {
                allItems.filter { it.masteryStage == MasteryStage.NEW && it.spokenDurationMs <= MAX_NEW_ITEM_SPOKEN_MS }
            }
            pool.take(maxNewBudget)
        }

        selectedReviews.forEach { item ->
            trackedItems.add(
                TrackedItem(
                    skill = item,
                    isReview = true,
                    stage = InCallItemStage.R1_DELAYED,
                    introducedAtMs = nowMs - 120_000L,
                    lastPracticedAtMs = item.lastReviewMs,
                ),
            )
        }
        selectedNew.forEach { item ->
            trackedItems.add(TrackedItem(skill = item, isReview = false, stage = InCallItemStage.PENDING))
        }

        // Prime ONLY the very first item; all remaining new items stay strictly withheld from the
        // Voice Actor until [DIRECTOR] unlocks them after the spacing floor and R1 recall.
        val firstTarget = trackedItems.firstOrNull()
        val initialNewRevealed = mutableListOf<SkillItem>()
        if (firstTarget != null) {
            activeItemId = firstTarget.skill.id
            if (!firstTarget.isReview) {
                firstTarget.stage = InCallItemStage.T0_MOTOR_ECHO
                firstTarget.introducedAtMs = nowMs
                firstTarget.lastPracticedAtMs = nowMs
                lastNewIntroAtMs = nowMs
                introTurns = 1
                initialNewRevealed.add(firstTarget.skill)
            } else {
                retrievalTurns = 1
            }
        }

        val systemInstruction = DirectorPromptBuilder.buildActorSystemInstruction(
            language = language,
            bridge = bridgeLanguage,
            themeTitle = themeTitle,
            settingSummary = settingSummary,
            tapering = taperingStage,
            isFluency = fluencyDue,
            reviews = selectedReviews,
            initiallyUnlockedNew = initialNewRevealed,
            fallbackMemoryBlock = fallbackMemoryBlock,
            episode = episode,
        )

        val openingKickoff = DirectorPromptBuilder.buildOpeningKickoff(
            themeTitle = themeTitle,
            language = language,
            bridge = bridgeLanguage,
            firstSkill = firstTarget?.skill,
            isReview = firstTarget?.isReview == true,
            settingSummary = settingSummary,
            isFluency = fluencyDue,
        )

        return PlannedSession(
            episodeId = episode?.id,
            language = language,
            bridgeLanguage = bridgeLanguage,
            level = level,
            themeTitle = themeTitle,
            settingSummary = settingSummary,
            isFluencySession = fluencyDue,
            taperingStage = taperingStage,
            completedSessionCount = completedSessionCount,
            dueReviewItems = selectedReviews,
            newItems = selectedNew,
            systemInstruction = systemInstruction,
            openingKickoff = openingKickoff,
        )
    }

    fun recordSpeechDuration(isUser: Boolean, durationMs: Long) {
        if (durationMs <= 0L) return
        if (isUser) userSpeechMs += durationMs else tutorSpeechMs += durationMs
    }

    /** Marks that the learner tapped Peek on the active target so FSRS grades recall as HARD, not GOOD. */
    fun markHintPeeked() {
        val active = trackedItems.firstOrNull { it.skill.id == activeItemId } ?: return
        if (active.stage != InCallItemStage.T0_MOTOR_ECHO && active.stage != InCallItemStage.PENDING) {
            active.requiredPrompt = true
        }
    }

    /**
     * Generates a local, zero-latency two-step Whisper Hint for the active target without interrupting
     * Gemini Live, and marks the active item as hint-assisted so FSRS-5 grades it HARD.
     */
    fun requestWhisperHint(currentStep: Int): WhisperHint? {
        val active = trackedItems.firstOrNull { it.skill.id == activeItemId } ?: return null
        if (active.stage != InCallItemStage.T0_MOTOR_ECHO && active.stage != InCallItemStage.PENDING) {
            active.requiredPrompt = true
        }
        val skill = active.skill
        return if (currentStep <= 0) {
            val firstPhonetic = skill.sandhiPhonetic.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
            val firstHanzi = skill.targetScript.take(1)
            WhisperHint(
                itemId = skill.id,
                step = 1,
                cuePhonetic = "$firstPhonetic ...",
                cueHanzi = firstHanzi,
                gloss = skill.glossFor(activeBridge),
                orthographyNote = "",
            )
        } else {
            WhisperHint(
                itemId = skill.id,
                step = 2,
                cuePhonetic = skill.sandhiPhonetic,
                cueHanzi = skill.targetScript,
                gloss = skill.glossFor(activeBridge),
                orthographyNote = skill.orthographyNote,
            )
        }
    }

    fun currentHud(): DirectorHudSnapshot {
        val active = trackedItems.firstOrNull { it.skill.id == activeItemId }
        val introducedNew = trackedItems.count { !it.isReview && it.stage != InCallItemStage.PENDING }
        return DirectorHudSnapshot(
            episodeId = activeEpisode?.id,
            themeTitle = themeTitle,
            isFluencySession = isFluencySession,
            taperingStage = taperingStage,
            introducedNewCount = introducedNew,
            newItemBudget = newItemBudget,
            dueReviewCount = trackedItems.count { it.isReview },
            activeTargetPhrase = active?.skill?.targetScript.orEmpty(),
            activeTargetPhonetic = active?.skill?.sandhiPhonetic.orEmpty(),
            activeTargetGloss = active?.skill?.glossFor(activeBridge).orEmpty(),
            activeTargetStage = active?.stage ?: InCallItemStage.PENDING,
            retrievalTurns = retrievalTurns,
            introTurns = introTurns,
            auditorCatches = auditorCatches,
            coldRecallsPassed = coldRecallsPassed,
            activeProp = liveProp,
        )
    }

    fun onUserTurnFinalized(
        userTranscript: String,
        lastTutorTranscript: String = "",
        onsetMs: Int,
        nowMs: Long,
        hasTurnAudio: Boolean = false,
        userTranscriptEntryId: Long? = null,
    ): DirectorTurnOutcome {
        if (onsetMs > 0) onsetSamplesMs.add(onsetMs)
        trackedItems.forEach { it.turnsSinceLastPractice += 1 }

        val active = trackedItems.firstOrNull { it.skill.id == activeItemId }
            ?: return DirectorTurnOutcome(hud = currentHud())

        val cleanedTranscript = userTranscript.trim()
        if (cleanedTranscript.isEmpty()) {
            return DirectorTurnOutcome(hud = currentHud())
        }

        // 0. Never grade bridge-language meta/help questions ("What words...", "I don't remember")
        // as pronunciation failures or waste an audio audit on them.
        if (matcher.isMetaOrHelpTurn(cleanedTranscript, activeLanguage)) {
            return DirectorTurnOutcome(hud = currentHud())
        }

        // 1. Check for L1 slip on ANY already-introduced or known item (including code-switched turns).
        val practicedItems = trackedItems.filter { it.stage != InCallItemStage.PENDING }.map { it.skill } +
            allKnownItems.filter { it.masteryStage != MasteryStage.NEW }
        val slippedItem = matcher.detectKnownL1Slip(cleanedTranscript, practicedItems, activeLanguage, activeBridge)
        if (slippedItem != null) {
            auditorCatches += 1
            active.attemptedInCall = true
            active.hadL1Slip = true
            active.requiredPrompt = true
            trackedItems.firstOrNull { it.skill.id == slippedItem.id }?.let {
                it.attemptedInCall = true
                it.hadL1Slip = true
                it.requiredPrompt = true
            }
            val directive = "Next beat: learner used ${activeBridge.displayName} for '${slippedItem.glossFor(activeBridge)}' (${slippedItem.targetScript} / ${slippedItem.sandhiPhonetic}). If you have not already elicited it, invite them playfully to say it in ${activeLanguage.displayName} without saying the answer first, and end with a clear question."
            return DirectorTurnOutcome(
                silentDirective = directive,
                evaluatedItem = slippedItem,
                hadErrorOrRetry = true,
                hud = currentHud(),
            )
        }

        // 2. Deterministic Tier 1 match against active target
        val matchResult = matcher.evaluateTargetMatch(cleanedTranscript, active.skill, activeLanguage)
        val wasPrimedByTutor = lastTutorTranscript.isNotBlank() &&
            matcher.matchesTarget(lastTutorTranscript, active.skill, activeLanguage)

        return when (matchResult) {
            Tier1Match.Exact -> {
                val directive = advanceAfterSuccess(active, wasPrimedByTutor, onsetMs, nowMs)
                DirectorTurnOutcome(
                    silentDirective = directive,
                    evaluatedItem = active.skill,
                    hadErrorOrRetry = false,
                    isContourComparable = matcher.isIsolatedPhraseMatch(cleanedTranscript, active.skill, activeLanguage),
                    hud = currentHud(),
                )
            }

            is Tier1Match.PartialOmission -> {
                if (hasTurnAudio && asyncAuditsUsed < MAX_TIER2_AUDITS_PER_SESSION) {
                    // Queue blind raw-audio verification for FSRS accuracy and green bubble healing.
                    // Do not inject a reactive scold after ACTIVITY_END (it would land 1 turn late).
                    asyncAuditsUsed += 1
                    DirectorTurnOutcome(
                        needsAsyncAudit = PendingAsyncAudit(
                            itemId = active.skill.id,
                            expectedPhrase = active.skill.targetScript,
                            expectedPhonetic = active.skill.sandhiPhonetic,
                            learnerTranscript = cleanedTranscript,
                            lastTutorTranscript = lastTutorTranscript,
                            onsetMs = onsetMs,
                            transcriptEntryId = userTranscriptEntryId,
                            fallbackMissingElement = matchResult.missingPart,
                        ),
                        evaluatedItem = active.skill,
                        hadErrorOrRetry = false,
                        isContourComparable = matcher.isIsolatedPhraseMatch(cleanedTranscript, active.skill, activeLanguage),
                        hud = currentHud(),
                    )
                } else {
                    auditorCatches += 1
                    val directive = handleTargetFailure(
                        item = active,
                        missingElement = matchResult.missingPart,
                        nowMs = nowMs,
                        audioConfirmed = false,
                    )
                    DirectorTurnOutcome(
                        silentDirective = directive,
                        evaluatedItem = active.skill,
                        hadErrorOrRetry = true,
                        isContourComparable = matcher.isIsolatedPhraseMatch(cleanedTranscript, active.skill, activeLanguage),
                        hud = currentHud(),
                    )
                }
            }

            Tier1Match.Ambiguous -> {
                // If the learner validly produced ANY other unlocked/review phrase (e.g. answering
                // the tutor's question with 我要热的咖啡 while activeItemId pointed at 你还好吗), credit it
                // cleanly instead of scolding them. Only treat an isolated single-phrase substitution
                // as a wrong-phrase confusion when the tutor explicitly elicited active.skill.
                val otherMatched = trackedItems.firstOrNull {
                    it.skill.id != active.skill.id &&
                        it.stage != InCallItemStage.PENDING &&
                        matcher.matchesTarget(cleanedTranscript, it.skill, activeLanguage)
                }
                if (otherMatched != null) {
                    val activeGloss = active.skill.glossFor(activeBridge)
                    val otherGloss = otherMatched.skill.glossFor(activeBridge)
                    val isIsolatedOther = matcher.isIsolatedPhraseMatch(cleanedTranscript, otherMatched.skill, activeLanguage)
                    val tutorMentionedOther = lastTutorTranscript.contains(otherGloss, ignoreCase = true) ||
                        lastTutorTranscript.contains(otherMatched.skill.targetScript, ignoreCase = true)
                    val tutorExplicitlyElicitedActive = isIsolatedOther &&
                        active.stage != InCallItemStage.T0_MOTOR_ECHO &&
                        activeGloss.length >= 4 &&
                        lastTutorTranscript.contains(activeGloss, ignoreCase = true) &&
                        !tutorMentionedOther

                    if (tutorExplicitlyElicitedActive) {
                        auditorCatches += 1
                        val directive = handleTargetFailure(
                            item = active,
                            missingElement = "said ${otherMatched.skill.targetScript} ($otherGloss) instead of ${active.skill.targetScript} ($activeGloss)",
                            nowMs = nowMs,
                            audioConfirmed = false,
                        )
                        DirectorTurnOutcome(
                            silentDirective = directive,
                            evaluatedItem = active.skill,
                            hadErrorOrRetry = true,
                            isContourComparable = false,
                            hud = currentHud(),
                        )
                    } else {
                        val primedOther = lastTutorTranscript.isNotBlank() &&
                            matcher.matchesTarget(lastTutorTranscript, otherMatched.skill, activeLanguage)
                        val directive = advanceAfterSuccess(otherMatched, primedOther, onsetMs, nowMs)
                        DirectorTurnOutcome(
                            silentDirective = directive,
                            evaluatedItem = otherMatched.skill,
                            hadErrorOrRetry = false,
                            isContourComparable = isIsolatedOther,
                            hud = currentHud(),
                        )
                    }
                } else {
                    // Valid creative or conversational turn: advance forward pacing without scolding
                    // and do not label unrelated banter as a recording of active.skill.
                    val directive = selectNextPacingDirective(nowMs)
                    DirectorTurnOutcome(
                        silentDirective = directive,
                        evaluatedItem = null,
                        hadErrorOrRetry = false,
                        hud = currentHud(),
                    )
                }
            }
        }
    }

    fun onAsyncAuditResult(
        pending: PendingAsyncAudit,
        verdict: TurnAuditVerdict,
        nowMs: Long,
    ): DirectorTurnOutcome {
        val item = trackedItems.firstOrNull { it.skill.id == pending.itemId }
            ?: return DirectorTurnOutcome(hud = currentHud())

        val wasPrimedByTutor = pending.lastTutorTranscript.isNotBlank() &&
            matcher.matchesTarget(pending.lastTutorTranscript, item.skill, activeLanguage)

        if (verdict.fromAudio) {
            val heard = verdict.heardTranscript.trim()
            if (heard.isEmpty()) {
                return DirectorTurnOutcome(hud = currentHud())
            }
            return when (val audioMatch = matcher.evaluateTargetMatch(heard, item.skill, activeLanguage)) {
                Tier1Match.Exact -> {
                    val directive = advanceAfterSuccess(item, wasPrimedByTutor, pending.onsetMs, nowMs)
                    DirectorTurnOutcome(
                        silentDirective = directive,
                        healedUserTranscript = heard,
                        hud = currentHud(),
                    )
                }

                is Tier1Match.PartialOmission -> {
                    auditorCatches += 1
                    val directive = handleTargetFailure(
                        item = item,
                        missingElement = audioMatch.missingPart,
                        nowMs = nowMs,
                        audioConfirmed = true,
                    )
                    DirectorTurnOutcome(
                        silentDirective = directive,
                        evaluatedItem = item.skill,
                        hadErrorOrRetry = true,
                        hud = currentHud(),
                    )
                }

                Tier1Match.Ambiguous -> {
                    auditorCatches += 1
                    val directive = handleTargetFailure(
                        item = item,
                        missingElement = pending.fallbackMissingElement.ifBlank { verdict.missingElement },
                        nowMs = nowMs,
                        audioConfirmed = true,
                    )
                    DirectorTurnOutcome(
                        silentDirective = directive,
                        evaluatedItem = item.skill,
                        hadErrorOrRetry = true,
                        hud = currentHud(),
                    )
                }
            }
        }

        val directive = if (verdict.passed) {
            advanceAfterSuccess(item, wasPrimedByTutor, pending.onsetMs, nowMs)
        } else {
            auditorCatches += 1
            handleTargetFailure(
                item = item,
                missingElement = verdict.missingElement.ifBlank { verdict.correctionHint },
                nowMs = nowMs,
                audioConfirmed = false,
            )
        }
        return DirectorTurnOutcome(
            silentDirective = directive,
            evaluatedItem = item.skill,
            hadErrorOrRetry = !verdict.passed,
            hud = currentHud(),
        )
    }

    fun finishSession(sessionId: Long, nowMs: Long): FinishedDirectorReport {
        val updated = mutableListOf<SkillItem>()
        val summaries = mutableListOf<SkillUpdateSummary>()
        var crossSessionWins = 0

        for (tracked in trackedItems) {
            if (tracked.stage == InCallItemStage.PENDING || !tracked.attemptedInCall) continue
            val passed = !tracked.hadFailure || tracked.coldRecallPassedInCall
            val grade = SpokenFsrsScheduler.inferGrade(
                passed = passed,
                requiredHintOrPrompt = tracked.requiredPrompt || !tracked.coldRecallPassedInCall,
                onsetMs = tracked.bestOnsetMs,
                spontaneousUnprimed = tracked.stage == InCallItemStage.CLEARED &&
                    !tracked.requiredPrompt &&
                    tracked.coldRecallPassedInCall &&
                    tracked.bestOnsetMs in 1..2_000,
            )
            val nextSkill = SpokenFsrsScheduler.scheduleReview(
                item = tracked.skill,
                grade = grade,
                nowMs = nowMs,
                onsetMs = tracked.bestOnsetMs,
                l1SlipOccurred = tracked.hadL1Slip,
            )
            val isCrossSessionColdWin = tracked.isReview &&
                tracked.coldRecallPassedInCall &&
                tracked.skill.lastReviewMs > 0L &&
                (nowMs - tracked.skill.lastReviewMs) >= CROSS_SESSION_MIN_GAP_MS
            if (isCrossSessionColdWin) crossSessionWins += 1
            updated.add(nextSkill)
            summaries.add(
                SkillUpdateSummary(
                    targetScript = nextSkill.targetScript,
                    sandhiPhonetic = nextSkill.sandhiPhonetic,
                    gloss = nextSkill.glossFor(activeBridge),
                    previousStage = tracked.skill.masteryStage,
                    newStage = nextSkill.masteryStage,
                    stabilityDays = nextSkill.stabilityDays,
                    wasCrossSessionColdWin = isCrossSessionColdWin,
                ),
            )
        }

        val totalSpeech = (userSpeechMs + tutorSpeechMs).coerceAtLeast(1L)
        val floorShare = (userSpeechMs.toFloat() / totalSpeech.toFloat()).coerceIn(0f, 1f)
        val avgOnset = if (onsetSamplesMs.isEmpty()) 0 else onsetSamplesMs.average().toInt()
        val introducedNew = trackedItems.count { !it.isReview && it.stage != InCallItemStage.PENDING }

        val scorecard = SessionScorecard(
            sessionId = sessionId,
            newItemsCount = introducedNew,
            maxNewItemsBudget = newItemBudget,
            retrievalTurns = retrievalTurns,
            introTurns = introTurns,
            userFloorShare = floorShare,
            auditorCatches = auditorCatches,
            coldRecallsPassed = coldRecallsPassed,
            avgOnsetMs = avgOnset,
        )

        return FinishedDirectorReport(
            updatedSkillItems = updated,
            skillUpdates = summaries,
            scorecard = scorecard,
            coldRecallsPassed = coldRecallsPassed,
            crossSessionColdWins = crossSessionWins,
            repairedErrors = repairedErrors,
        )
    }

    private fun advanceAfterSuccess(
        item: TrackedItem,
        wasPrimedByTutor: Boolean,
        onsetMs: Int,
        nowMs: Long,
    ): String {
        item.attemptedInCall = true
        if (item.retriesOnCurrentAttempt > 0) {
            repairedErrors += 1
        }
        item.retriesOnCurrentAttempt = 0
        item.lastPracticedAtMs = nowMs
        item.turnsSinceLastPractice = 0
        if (onsetMs > 0 && (item.bestOnsetMs == 0 || onsetMs < item.bestOnsetMs)) {
            item.bestOnsetMs = onsetMs
        }

        when (item.stage) {
            InCallItemStage.T0_MOTOR_ECHO -> {
                // T0 echo confirms articulation only; never counts as cold recall.
                item.stage = InCallItemStage.R1_DELAYED
            }

            InCallItemStage.R1_DELAYED,
            InCallItemStage.R2_RECOMBINED,
            InCallItemStage.R3_COLD_EXIT,
            -> {
                if (wasPrimedByTutor) {
                    // Tutor spoiled the retrieval by saying the target words in the previous turn.
                    // Do not inflate coldRecallsPassed; steer the tutor to elicit cold next time.
                    return "Note: you spoke '${item.skill.targetScript}' in your previous prompt, so that counted as an echo, not a cold recall. On your next turn, keep '${item.skill.targetScript}' unspoken and elicit '${item.skill.glossFor(activeBridge)}' purely from meaning in ${activeBridge.displayName}."
                }
                retrievalTurns += 1
                coldRecallsPassed += 1
                item.coldRecallPassedInCall = true
                item.stage = when (item.stage) {
                    InCallItemStage.R1_DELAYED -> InCallItemStage.R2_RECOMBINED
                    InCallItemStage.R2_RECOMBINED -> InCallItemStage.R3_COLD_EXIT
                    else -> InCallItemStage.CLEARED
                }
            }

            else -> Unit
        }

        val frictionCue = maybeTriggerEpisodeFriction()
        val nextDirective = selectNextPacingDirective(nowMs)
        return if (frictionCue != null) {
            "Scene twist: $frictionCue Then continue: $nextDirective"
        } else {
            nextDirective
        }
    }

    private fun maybeTriggerEpisodeFriction(): String? {
        val episode = activeEpisode ?: return null
        val friction = episode.frictionEvent ?: return null
        val currentProp = liveProp ?: return null
        if (currentProp.frictionTriggered) return null
        if (coldRecallsPassed < friction.triggerAfterR1Count) return null

        val mutation = friction.propMutation
        val mutatedItems = if (mutation != null) {
            currentProp.prop.items.map { item ->
                if (item.id == mutation.itemId) {
                    item.copy(
                        badge = mutation.badge.ifBlank { item.badge },
                        available = mutation.available,
                        detail = mutation.detailOverride ?: item.detail,
                    )
                } else {
                    item
                }
            }
        } else {
            currentProp.prop.items
        }
        liveProp = LivePropState(
            prop = currentProp.prop.copy(items = mutatedItems),
            frictionTriggered = true,
            frictionBanner = friction.bannerText,
        )
        return friction.verbalCue
    }

    private fun handleTargetFailure(
        item: TrackedItem,
        missingElement: String,
        nowMs: Long,
        audioConfirmed: Boolean = false,
    ): String {
        item.attemptedInCall = true
        item.retriesOnCurrentAttempt += 1
        item.hadFailure = true
        item.requiredPrompt = true

        if (item.retriesOnCurrentAttempt >= MAX_RETRIES_BEFORE_RECAST) {
            item.retriesOnCurrentAttempt = 0
            item.lastPracticedAtMs = nowMs
            item.turnsSinceLastPractice = 0
            if (item.stage == InCallItemStage.T0_MOTOR_ECHO) {
                item.stage = InCallItemStage.R1_DELAYED
            }
            val nextMove = selectNextPacingDirective(
                nowMs = nowMs,
                excludeItemId = item.skill.id,
                bypassIntroCooldown = true,
            )
            return "Anxiety circuit breaker: learner struggled twice on ${item.skill.targetScript} (${item.skill.sandhiPhonetic}). Do NOT drill it again right now. Give a warm, brief recast supplying the phrase once, then move the scene forward: $nextMove"
        }

        val detail = if (missingElement.isNotBlank()) "missing/off part: '$missingElement'" else "incomplete phrase"
        return if (audioConfirmed) {
            "Next beat: audio check showed the learner missed part of ${item.skill.targetScript} (${item.skill.sandhiPhonetic}; $detail). On your next turn, give one brief friendly cue for that missing sound in ${activeBridge.displayName} and invite one relaxed retry."
        } else {
            "Next beat: ASR check on ${item.skill.targetScript} (${item.skill.sandhiPhonetic}; $detail). Trust the RAW AUDIO you heard first; if they genuinely dropped it, invite one relaxed retry for that missing sound in ${activeBridge.displayName} and end with a question."
        }
    }

    private fun selectNextPacingDirective(
        nowMs: Long,
        excludeItemId: String? = null,
        bypassIntroCooldown: Boolean = false,
    ): String {
        val stage0Guard = if (taperingStage == TaperingStage.STAGE_0_ZERO_BASE) {
            " Keep narration and questions in ${activeBridge.displayName}, using only practiced ${activeLanguage.displayName} words."
        } else {
            ""
        }
        val handoffGuard = " Always end with a short in-scene question or next story beat."

        // Priority 1: Due R1 delayed retrieval (>= 20s and >= 1 intervening turn)
        val dueR1 = trackedItems.firstOrNull {
            it.skill.id != excludeItemId &&
                it.stage == InCallItemStage.R1_DELAYED &&
                it.turnsSinceLastPractice >= 1 &&
                (nowMs - it.lastPracticedAtMs) >= R1_MIN_DELAY_MS
        }
        if (dueR1 != null) {
            activeItemId = dueR1.skill.id
            return "Next beat: keep the '$themeTitle' scene moving and ask a short in-scene question that invites the learner to recall '${dueR1.skill.glossFor(activeBridge)}' from memory without saying '${dueR1.skill.targetScript}' first.$stage0Guard$handoffGuard"
        }

        // Priority 2: Due R2 recombined retrieval (>= 90s)
        val dueR2 = trackedItems.firstOrNull {
            it.skill.id != excludeItemId &&
                it.stage == InCallItemStage.R2_RECOMBINED &&
                it.turnsSinceLastPractice >= 1 &&
                (nowMs - it.lastPracticedAtMs) >= R2_MIN_DELAY_MS
        }
        if (dueR2 != null) {
            activeItemId = dueR2.skill.id
            val partner = trackedItems.firstOrNull { it.skill.id != dueR2.skill.id && it.stage != InCallItemStage.PENDING }
            val comboHint = partner?.let { " combined with '${it.skill.glossFor(activeBridge)}'" }.orEmpty()
            return "Next beat: advance the '$themeTitle' scene and invite the learner to express '${dueR2.skill.glossFor(activeBridge)}'$comboHint from memory without saying '${dueR2.skill.targetScript}' first.$stage0Guard$handoffGuard"
        }

        // Priority 3: Unlock NEXT withheld item after 45s spacing floor (or 25s if the previous item
        // already cleared R1 cold recall, or immediately when rotating off a stuck item).
        val nextNew = trackedItems.firstOrNull {
            it.skill.id != excludeItemId && !it.isReview && it.stage == InCallItemStage.PENDING
        }
        val previousItemClearedR1 = trackedItems.any {
            !it.isReview && it.coldRecallPassedInCall && it.stage != InCallItemStage.T0_MOTOR_ECHO
        }
        val effectiveSpacingMs = if (previousItemClearedR1) FAST_TRACK_INTRO_SPACING_MS else MIN_NEW_INTRO_SPACING_MS
        val introCooldownElapsed = bypassIntroCooldown ||
            lastNewIntroAtMs == 0L ||
            (nowMs - lastNewIntroAtMs) >= effectiveSpacingMs
        if (nextNew != null && introCooldownElapsed) {
            activeItemId = nextNew.skill.id
            nextNew.stage = InCallItemStage.T0_MOTOR_ECHO
            nextNew.introducedAtMs = nowMs
            nextNew.lastPracticedAtMs = nowMs
            nextNew.turnsSinceLastPractice = 0
            lastNewIntroAtMs = nowMs
            introTurns += 1
            return "Next beat: introduce ONLY '${nextNew.skill.targetScript}' (${nextNew.skill.sandhiPhonetic} = ${nextNew.skill.glossFor(activeBridge)}) naturally inside '$themeTitle'. Pronounce it cleanly once and ask the learner to try it.$stage0Guard$handoffGuard"
        }

        // Priority 4: Cold exit roleplay (R3) or natural scene progression with practiced phrases
        val exitCandidate = trackedItems.firstOrNull {
            it.skill.id != excludeItemId && it.stage == InCallItemStage.R3_COLD_EXIT
        } ?: trackedItems.firstOrNull {
            it.skill.id != excludeItemId && it.stage != InCallItemStage.PENDING && it.stage != InCallItemStage.CLEARED
        }
        if (exitCandidate != null) {
            activeItemId = exitCandidate.skill.id
            return "Next beat (no new vocabulary yet): move the '$themeTitle' scene forward naturally (e.g. next step after the order) and ask a short question that gives the learner a chance to say '${exitCandidate.skill.glossFor(activeBridge)}' from memory without saying '${exitCandidate.skill.targetScript}' first.$stage0Guard$handoffGuard"
        }

        if (excludeItemId != null) {
            return "Next beat: keep the '$themeTitle' conversation warm and moving forward with a fresh in-scene question without drilling that phrase again right now.$stage0Guard$handoffGuard"
        }

        return "Next beat: all planned phrases practiced! Advance the '$themeTitle' story naturally (for example serving the drink, grabbing a seat, or asking about their day) while recycling practiced phrases.$stage0Guard$handoffGuard"
    }

    private fun resetCounters() {
        trackedItems.clear()
        activeEpisode = null
        liveProp = null
        activeItemId = null
        lastNewIntroAtMs = 0L
        introTurns = 0
        retrievalTurns = 0
        auditorCatches = 0
        repairedErrors = 0
        coldRecallsPassed = 0
        asyncAuditsUsed = 0
        userSpeechMs = 0L
        tutorSpeechMs = 0L
        onsetSamplesMs.clear()
    }

    companion object {
        private const val MAX_NEW_ITEM_SPOKEN_MS = 2_000
        private const val MIN_NEW_INTRO_SPACING_MS = 45_000L
        private const val FAST_TRACK_INTRO_SPACING_MS = 25_000L
        private const val R1_MIN_DELAY_MS = 20_000L
        private const val R2_MIN_DELAY_MS = 90_000L
        private const val CROSS_SESSION_MIN_GAP_MS = 16L * 3_600_000L
        private const val MAX_RETRIES_BEFORE_RECAST = 2
        private const val MAX_TIER2_AUDITS_PER_SESSION = 8
    }
}
