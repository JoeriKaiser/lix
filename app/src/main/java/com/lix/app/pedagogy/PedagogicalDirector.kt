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

/**
 * Result of deterministically observing and grading a finalized user turn.
 * Deliberately carries no [silentDirective] field: steering cues must only be emitted in-phase on
 * [PedagogicalDirector.onTutorTurnComplete] between turns, never mid-generation on VoiceActivity(false).
 */
data class UserTurnObservation(
    val needsAsyncAudit: PendingAsyncAudit? = null,
    val evaluatedItem: SkillItem? = null,
    val hadErrorOrRetry: Boolean = false,
    val isContourComparable: Boolean = false,
    val hud: DirectorHudSnapshot,
)

/**
 * Result of applying a blind Tier 2 audio/text audit verdict to FSRS state and transcript healing.
 */
data class AsyncAuditObservation(
    val healedUserTranscript: String? = null,
    val evaluatedItem: SkillItem? = null,
    val hadErrorOrRetry: Boolean = false,
    val hud: DirectorHudSnapshot,
)

/**
 * Result of in-phase macro pacing after a tutor turn finishes ([TransportEvent.TurnComplete]).
 * [silentDirective] is null on most turns; silence is the default unless a real state transition occurred.
 */
data class TutorTurnSteeringOutcome(
    val silentDirective: String? = null,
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
 * Deterministic Kotlin Pedagogical Director ("Quiet Stage Manager") governing:
 * - Strict progressive item reveal (only item #1 in initial prompt; items #2-#4 withheld until unlocked)
 * - Clean separation between user-turn observation/FSRS grading ([observeUserTurn]) and sparse,
 *   in-phase macro steering between turns ([onTutorTurnComplete]) so `[DIRECTOR]` cues never suffer
 *   1-turn wire phase lag or nag across conversational turns
 * - Honest primed-vs-unprimed cold recall verification without rewinding the live conversation
 * - Episode focus (episodes stay on their own target cast instead of being hijacked by off-theme reviews)
 * - Prompt-first corrective feedback with 2-retry anxiety circuit breaker
 */
class PedagogicalDirector(
    phonetics: MandarinPhoneticsEngine,
    private val onTelemetry: (String) -> Unit = {},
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
        var nudgesSinceLastPractice: Int = 0,
        var callbacksEmittedInCall: Int = 0,
        var lastNudgedAtMs: Long = 0L,
    )

    private enum class PendingFeedbackReason {
        L1_SLIP,
        OMISSION,
        CIRCUIT_BREAKER,
    }

    private data class PendingFeedback(
        val itemId: String,
        val targetScript: String,
        val sandhiPhonetic: String,
        val gloss: String,
        val reason: PendingFeedbackReason,
        val detail: String,
        val audioConfirmed: Boolean,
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
    private val spontaneousKnownCredited = linkedMapOf<String, TrackedItem>()
    private var allKnownItems: List<SkillItem> = emptyList()
    private var activeItemId: String? = null

    private var sessionPlannedAtMs: Long = 0L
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

    private var pendingSteeringAfterUserTurn: Boolean = false
    private var lastUserTurnWasMetaOrPushback: Boolean = false
    private var turnsSinceLastSteer: Int = 2
    private var pendingFeedback: PendingFeedback? = null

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
        sessionPlannedAtMs = nowMs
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

        val languageThemes = StarterCurriculum.THEMES.filter { it.languageCode == language.code }
        val chosenTheme = if (episode != null) {
            null
        } else if (fluencyDue && nonNewItems.isNotEmpty()) {
            val dueForTheme = nonNewItems.filter { it.dueAtMs in 1L..nowMs }.ifEmpty { nonNewItems }
            val dominantThemeId = dueForTheme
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

        // Episode calls stay focused on their own target cast so unrelated overdue reviews
        // (e.g. "I am very tired" inside "Night Market Bill") never hijack the scene or starve new unlocks.
        val selectedReviews = if (episode != null) {
            episodeTargetSkills.filter { it.masteryStage != MasteryStage.NEW }.distinctBy { it.id }
        } else {
            val dueAll = nonNewItems
                .filter { it.dueAtMs in 1L..nowMs }
                .sortedWith(
                    compareBy<SkillItem> { if (chosenTheme != null && it.themeId == chosenTheme.id) 0 else 1 }
                        .thenBy { it.stabilityDays },
                )
                .take(if (fluencyDue) 6 else 2)

            val fallbackFluencyReviews = if (fluencyDue && dueAll.size < 4) {
                nonNewItems.filterNot { item -> dueAll.any { it.id == item.id } }
                    .sortedBy { it.lastReviewMs }
                    .take(6 - dueAll.size)
            } else {
                emptyList()
            }
            (dueAll + fallbackFluencyReviews).distinctBy { it.id }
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
        // Voice Actor until [DIRECTOR] unlocks them in-phase at TurnComplete.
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
                // Opening kickoff already elicits the first review target; avoid double-nudging it immediately.
                firstTarget.nudgesSinceLastPractice = 1
                firstTarget.lastNudgedAtMs = nowMs
                retrievalTurns = 1
            }
        }

        val alsoKnownSkills = nonNewItems
            .filter { item ->
                selectedReviews.none { it.id == item.id } && selectedNew.none { it.id == item.id }
            }
            .sortedByDescending { it.lastReviewMs }
            .take(MAX_ALSO_KNOWN_PROMPT_ITEMS)

        val systemInstruction = DirectorPromptBuilder.buildActorSystemInstruction(
            language = language,
            bridge = bridgeLanguage,
            themeTitle = themeTitle,
            settingSummary = settingSummary,
            tapering = taperingStage,
            isFluency = fluencyDue,
            reviews = selectedReviews,
            initiallyUnlockedNew = initialNewRevealed,
            alsoKnownSkills = alsoKnownSkills,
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
            npcName = episode?.npcName,
        )

        onTelemetry(
            "[plan] episode=${episode?.id ?: "free"} fluency=$fluencyDue reviews=${selectedReviews.map { it.id }} new=${selectedNew.map { it.id }}",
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

    /**
     * Phase 1 (Observation & FSRS Grading): called on finalized user speech.
     * Credits all matching unlocked items in the utterance, logs onset latency, updates FSRS state,
     * and queues optional Tier 2 blind audio audits or deferred corrective feedback.
     * Never emits a `[DIRECTOR]` directive directly; steering happens in-phase on [onTutorTurnComplete].
     */
    fun observeUserTurn(
        userTranscript: String,
        lastTutorTranscript: String = "",
        onsetMs: Int,
        nowMs: Long,
        hasTurnAudio: Boolean = false,
        userTranscriptEntryId: Long? = null,
    ): UserTurnObservation {
        if (onsetMs > 0) onsetSamplesMs.add(onsetMs)
        trackedItems.forEach { it.turnsSinceLastPractice += 1 }
        pendingSteeringAfterUserTurn = true
        lastUserTurnWasMetaOrPushback = false
        pendingFeedback = null

        val active = trackedItems.firstOrNull { it.skill.id == activeItemId }
            ?: return UserTurnObservation(hud = currentHud())

        val cleanedTranscript = userTranscript.trim()
        if (cleanedTranscript.isEmpty()) {
            return UserTurnObservation(hud = currentHud())
        }

        // 0. Never grade bridge-language meta/help questions or pushback as failures or nudge on top of them.
        if (matcher.isMetaOrHelpTurn(cleanedTranscript, activeLanguage)) {
            lastUserTurnWasMetaOrPushback = true
            onTelemetry("[observe] meta_or_pushback active=${active.skill.id}")
            return UserTurnObservation(hud = currentHud())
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
            pendingFeedback = PendingFeedback(
                itemId = slippedItem.id,
                targetScript = slippedItem.targetScript,
                sandhiPhonetic = slippedItem.sandhiPhonetic,
                gloss = slippedItem.glossFor(activeBridge),
                reason = PendingFeedbackReason.L1_SLIP,
                detail = slippedItem.glossFor(activeBridge),
                audioConfirmed = false,
            )
            onTelemetry("[observe] l1_slip item=${slippedItem.id} active=${active.skill.id}")
            return UserTurnObservation(
                evaluatedItem = slippedItem,
                hadErrorOrRetry = true,
                isContourComparable = false,
                hud = currentHud(),
            )
        }

        // 2. Deterministic Tier 1 match against active target (plus multi-item credit if learner combined phrases).
        val matchResult = matcher.evaluateTargetMatch(cleanedTranscript, active.skill, activeLanguage)
        val wasPrimedByTutor = lastTutorTranscript.isNotBlank() &&
            matcher.matchesTarget(lastTutorTranscript, active.skill, activeLanguage)

        return when (matchResult) {
            Tier1Match.Exact -> {
                recordSuccess(active, wasPrimedByTutor, onsetMs, nowMs)
                // Also credit any other unlocked items spoken cleanly in the same utterance (e.g. "多少钱, 一杯茶?").
                trackedItems
                    .filter { it.skill.id != active.skill.id && it.stage != InCallItemStage.PENDING }
                    .forEach { other ->
                        if (matcher.evaluateTargetMatch(cleanedTranscript, other.skill, activeLanguage) == Tier1Match.Exact) {
                            val primedOther = lastTutorTranscript.isNotBlank() &&
                                matcher.matchesTarget(lastTutorTranscript, other.skill, activeLanguage)
                            recordSuccess(other, primedOther, onsetMs, nowMs)
                        }
                    }
                creditSpontaneousKnownReuse(cleanedTranscript, lastTutorTranscript, onsetMs, nowMs)
                UserTurnObservation(
                    evaluatedItem = active.skill,
                    hadErrorOrRetry = false,
                    isContourComparable = matcher.isIsolatedPhraseMatch(cleanedTranscript, active.skill, activeLanguage),
                    hud = currentHud(),
                )
            }

            is Tier1Match.PartialOmission -> {
                if (hasTurnAudio && asyncAuditsUsed < MAX_TIER2_AUDITS_PER_SESSION) {
                    asyncAuditsUsed += 1
                    onTelemetry("[observe] partial_queue_audit item=${active.skill.id} missing=${matchResult.missingPart}")
                    UserTurnObservation(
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
                        isContourComparable = matcher.isIsolatedPhraseMatch(
                            transcript = cleanedTranscript,
                            target = active.skill,
                            language = activeLanguage,
                            allowDroppedSyllable = true,
                        ),
                        hud = currentHud(),
                    )
                } else {
                    auditorCatches += 1
                    recordFailure(
                        item = active,
                        missingElement = matchResult.missingPart,
                        nowMs = nowMs,
                        audioConfirmed = false,
                    )
                    UserTurnObservation(
                        evaluatedItem = active.skill,
                        hadErrorOrRetry = true,
                        isContourComparable = matcher.isIsolatedPhraseMatch(
                            transcript = cleanedTranscript,
                            target = active.skill,
                            language = activeLanguage,
                            allowDroppedSyllable = true,
                        ),
                        hud = currentHud(),
                    )
                }
            }

            Tier1Match.Ambiguous -> {
                val otherMatches = trackedItems.filter {
                    it.skill.id != active.skill.id &&
                        it.stage != InCallItemStage.PENDING &&
                        matcher.matchesTarget(cleanedTranscript, it.skill, activeLanguage)
                }
                if (otherMatches.isNotEmpty()) {
                    if (otherMatches.size == 1) {
                        val otherMatched = otherMatches.first()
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
                            recordFailure(
                                item = active,
                                missingElement = "said ${otherMatched.skill.targetScript} ($otherGloss) instead of ${active.skill.targetScript} ($activeGloss)",
                                nowMs = nowMs,
                                audioConfirmed = false,
                            )
                            return UserTurnObservation(
                                evaluatedItem = active.skill,
                                hadErrorOrRetry = true,
                                isContourComparable = false,
                                hud = currentHud(),
                            )
                        }
                    }

                    otherMatches.forEach { matched ->
                        val primedOther = lastTutorTranscript.isNotBlank() &&
                            matcher.matchesTarget(lastTutorTranscript, matched.skill, activeLanguage)
                        recordSuccess(matched, primedOther, onsetMs, nowMs)
                    }
                    creditSpontaneousKnownReuse(cleanedTranscript, lastTutorTranscript, onsetMs, nowMs)
                    val primary = otherMatches.first()
                    val isSingleIsolated = otherMatches.size == 1 &&
                        matcher.isIsolatedPhraseMatch(cleanedTranscript, primary.skill, activeLanguage)
                    UserTurnObservation(
                        evaluatedItem = primary.skill,
                        hadErrorOrRetry = false,
                        isContourComparable = isSingleIsolated,
                        hud = currentHud(),
                    )
                } else {
                    val spontaneousMatches = creditSpontaneousKnownReuse(
                        cleanedTranscript = cleanedTranscript,
                        lastTutorTranscript = lastTutorTranscript,
                        onsetMs = onsetMs,
                        nowMs = nowMs,
                    )
                    if (spontaneousMatches.isNotEmpty()) {
                        val primary = spontaneousMatches.first()
                        val isSingleIsolated = spontaneousMatches.size == 1 &&
                            matcher.isIsolatedPhraseMatch(cleanedTranscript, primary, activeLanguage)
                        UserTurnObservation(
                            evaluatedItem = primary,
                            hadErrorOrRetry = false,
                            isContourComparable = isSingleIsolated,
                            hud = currentHud(),
                        )
                    } else {
                        onTelemetry("[observe] conversational active=${active.skill.id}")
                        UserTurnObservation(
                            evaluatedItem = null,
                            hadErrorOrRetry = false,
                            hud = currentHud(),
                        )
                    }
                }
            }
        }
    }

    fun onAsyncAuditResult(
        pending: PendingAsyncAudit,
        verdict: TurnAuditVerdict,
        nowMs: Long,
    ): AsyncAuditObservation {
        val item = trackedItems.firstOrNull { it.skill.id == pending.itemId }
            ?: return AsyncAuditObservation(hud = currentHud())

        val wasPrimedByTutor = pending.lastTutorTranscript.isNotBlank() &&
            matcher.matchesTarget(pending.lastTutorTranscript, item.skill, activeLanguage)

        if (verdict.fromAudio) {
            val heard = verdict.heardTranscript.trim()
            if (heard.isEmpty()) {
                return AsyncAuditObservation(hud = currentHud())
            }
            return when (val audioMatch = matcher.evaluateTargetMatch(heard, item.skill, activeLanguage)) {
                Tier1Match.Exact -> {
                    recordSuccess(item, wasPrimedByTutor, pending.onsetMs, nowMs)
                    onTelemetry("[audit] healed item=${item.skill.id}")
                    AsyncAuditObservation(
                        healedUserTranscript = heard,
                        evaluatedItem = item.skill,
                        hadErrorOrRetry = false,
                        hud = currentHud(),
                    )
                }

                is Tier1Match.PartialOmission -> {
                    auditorCatches += 1
                    recordFailure(
                        item = item,
                        missingElement = audioMatch.missingPart,
                        nowMs = nowMs,
                        audioConfirmed = true,
                    )
                    AsyncAuditObservation(
                        evaluatedItem = item.skill,
                        hadErrorOrRetry = true,
                        hud = currentHud(),
                    )
                }

                Tier1Match.Ambiguous -> {
                    auditorCatches += 1
                    recordFailure(
                        item = item,
                        missingElement = pending.fallbackMissingElement.ifBlank { verdict.missingElement },
                        nowMs = nowMs,
                        audioConfirmed = true,
                    )
                    AsyncAuditObservation(
                        evaluatedItem = item.skill,
                        hadErrorOrRetry = true,
                        hud = currentHud(),
                    )
                }
            }
        }

        if (verdict.passed) {
            recordSuccess(item, wasPrimedByTutor, pending.onsetMs, nowMs)
        } else {
            auditorCatches += 1
            recordFailure(
                item = item,
                missingElement = verdict.missingElement.ifBlank { verdict.correctionHint },
                nowMs = nowMs,
                audioConfirmed = false,
            )
        }
        return AsyncAuditObservation(
            evaluatedItem = item.skill,
            hadErrorOrRetry = !verdict.passed,
            hud = currentHud(),
        )
    }

    /**
     * Phase 2 (In-Phase Macro Steering): called on [TransportEvent.TurnComplete] after the tutor
     * finishes speaking and while the WebSocket is idle before the learner's next turn completes.
     *
     * Silence (`null`) is the default. Emits a soft, scene-subordinate stage note only on genuine
     * state transitions: unaddressed corrective feedback, circuit-breaker rotation, episode friction
     * twist, next withheld new-item unlock, or a single capped callback for a genuinely quiet item.
     */
    fun onTutorTurnComplete(
        tutorTranscript: String,
        nowMs: Long,
    ): TutorTurnSteeringOutcome {
        turnsSinceLastSteer += 1

        if (!pendingSteeringAfterUserTurn) {
            onTelemetry("[steer] skip reason=no_user_turn")
            return TutorTurnSteeringOutcome(silentDirective = null, hud = currentHud())
        }
        pendingSteeringAfterUserTurn = false

        if (lastUserTurnWasMetaOrPushback) {
            onTelemetry("[steer] skip reason=meta_or_pushback")
            return TutorTurnSteeringOutcome(silentDirective = null, hud = currentHud())
        }

        val stage0Guard = if (taperingStage == TaperingStage.STAGE_0_ZERO_BASE) {
            " Open with a short natural ${activeLanguage.displayName} reaction using known words, and make sure your closing question is answerable in ${activeLanguage.displayName}."
        } else {
            ""
        }

        // Priority 1: Circuit breaker or unaddressed corrective feedback.
        val feedback = pendingFeedback
        pendingFeedback = null
        if (feedback != null) {
            if (feedback.reason == PendingFeedbackReason.CIRCUIT_BREAKER) {
                val nextPrompt = rotateAfterCircuitBreaker(feedback.itemId, nowMs, stage0Guard)
                turnsSinceLastSteer = 0
                onTelemetry("[steer] emit kind=circuit_breaker from=${feedback.itemId} to=$activeItemId")
                return TutorTurnSteeringOutcome(
                    silentDirective = "Anxiety circuit breaker: learner struggled twice on ${feedback.targetScript} (${feedback.sandhiPhonetic}). Do NOT drill it again right now; respond naturally and move forward. $nextPrompt",
                    hud = currentHud(),
                )
            }

            val tutorAlreadyAddressed = tutorTranscript.isNotBlank() && (
                tutorTranscript.contains(feedback.targetScript, ignoreCase = true) ||
                    (feedback.gloss.length >= 4 && tutorTranscript.contains(feedback.gloss, ignoreCase = true))
                )
            if (tutorAlreadyAddressed) {
                onTelemetry("[steer] skip reason=tutor_addressed_${feedback.reason.name.lowercase()} item=${feedback.itemId}")
                return TutorTurnSteeringOutcome(silentDirective = null, hud = currentHud())
            }

            turnsSinceLastSteer = 0
            val directive = when (feedback.reason) {
                PendingFeedbackReason.L1_SLIP ->
                    "Stage note (L1 slip): respond naturally to the learner first. When it fits in the next beat, playfully invite them to say '${feedback.gloss}' (${feedback.targetScript} / ${feedback.sandhiPhonetic}) in ${activeLanguage.displayName} without saying the answer first.$stage0Guard"

                PendingFeedbackReason.OMISSION -> {
                    val detail = if (feedback.detail.isNotBlank()) "missing/off part: '${feedback.detail}'" else "incomplete phrase"
                    if (feedback.audioConfirmed) {
                        "Stage note (missed sound): respond naturally first. When it fits in the next beat, give one brief friendly cue in ${activeBridge.displayName} for ${feedback.targetScript} (${feedback.sandhiPhonetic}; $detail) and invite one relaxed retry.$stage0Guard"
                    } else {
                        "Stage note (ASR check): trust the RAW AUDIO you heard first; if the learner genuinely dropped part of ${feedback.targetScript} (${feedback.sandhiPhonetic}; $detail), invite one relaxed retry in ${activeBridge.displayName} when natural.$stage0Guard"
                    }
                }

                PendingFeedbackReason.CIRCUIT_BREAKER -> null
            }
            onTelemetry("[steer] emit kind=${feedback.reason.name.lowercase()} item=${feedback.itemId}")
            return TutorTurnSteeringOutcome(silentDirective = directive, hud = currentHud())
        }

        // Priority 2: Episode friction twist (fires once, only after target items are unlocked).
        val frictionCue = maybeTriggerEpisodeFriction()
        if (frictionCue != null) {
            turnsSinceLastSteer = 0
            onTelemetry("[steer] emit kind=friction episode=${activeEpisode?.id}")
            return TutorTurnSteeringOutcome(
                silentDirective = "Stage note (scene twist): Respond naturally to what the learner just said first, then weave in this natural twist: $frictionCue$stage0Guard",
                hud = currentHud(),
            )
        }

        // Priority 3: Unlock NEXT withheld new item once spacing floor elapses (never starved by review loops
        // or deadlocked by a T0_MOTOR_ECHO item that the learner answered with a valid synonym like 不要辣 for 不辣).
        releaseStaleT0EchoLocks(nowMs)
        val hasItemAwaitingInitialEcho = trackedItems.any { it.stage == InCallItemStage.T0_MOTOR_ECHO }
        val nextNew = trackedItems.firstOrNull { !it.isReview && it.stage == InCallItemStage.PENDING }
        if (nextNew != null && !hasItemAwaitingInitialEcho && canUnlockNextNew(nowMs)) {
            activeItemId = nextNew.skill.id
            nextNew.stage = InCallItemStage.T0_MOTOR_ECHO
            nextNew.introducedAtMs = nowMs
            nextNew.lastPracticedAtMs = nowMs
            nextNew.turnsSinceLastPractice = 0
            nextNew.nudgesSinceLastPractice = 0
            lastNewIntroAtMs = nowMs
            introTurns += 1
            turnsSinceLastSteer = 0
            onTelemetry("[steer] emit kind=unlock item=${nextNew.skill.id} intro=$introTurns")
            return TutorTurnSteeringOutcome(
                silentDirective = "Stage note (new phrase): Respond naturally to the learner first; never repeat an already-answered question. When it fits the conversation, introduce ONLY '${nextNew.skill.targetScript}' (${nextNew.skill.sandhiPhonetic} = ${nextNew.skill.glossFor(activeBridge)}) naturally in character, pronounce it clearly once, and let the learner try it.$stage0Guard",
                hud = currentHud(),
            )
        }

        // Priority 4: Sparse, single-shot cold-recall callback for a genuinely quiet item (never spammed).
        if (turnsSinceLastSteer >= MIN_TURNS_BETWEEN_CALLBACKS) {
            val quietCandidate = selectQuietCallbackCandidate(tutorTranscript, nowMs)
            if (quietCandidate != null) {
                activeItemId = quietCandidate.skill.id
                quietCandidate.nudgesSinceLastPractice += 1
                quietCandidate.callbacksEmittedInCall += 1
                quietCandidate.lastNudgedAtMs = nowMs
                turnsSinceLastSteer = 0
                onTelemetry("[steer] emit kind=callback item=${quietCandidate.skill.id} stage=${quietCandidate.stage}")
                val gloss = quietCandidate.skill.glossFor(activeBridge)
                val elicitationClause = if (isQuestionWordSkill(quietCandidate.skill)) {
                    "make a brief surprising remark or invite the learner to ASK you '$gloss' from memory without saying '${quietCandidate.skill.targetScript}' first"
                } else {
                    "create a natural moment for them to say '$gloss' from memory without saying '${quietCandidate.skill.targetScript}' first"
                }
                return TutorTurnSteeringOutcome(
                    silentDirective = "Stage note (natural recall): Respond naturally to the learner first; never repeat a question they already answered. When it fits the conversation, $elicitationClause.$stage0Guard",
                    hud = currentHud(),
                )
            }
        }

        // Priority 5: Deterministic Stage 0 drift guardrail when tutor sends an opaque pure-L2 turn
        // with untaught vocabulary and zero bridge-language gloss (prevents late-call monolingual drift).
        if (taperingStage == TaperingStage.STAGE_0_ZERO_BASE &&
            turnsSinceLastSteer >= MIN_TURNS_BETWEEN_CALLBACKS &&
            isOpaqueStage0TutorTurn(tutorTranscript)
        ) {
            turnsSinceLastSteer = 0
            onTelemetry("[steer] emit kind=stage0_guardrail")
            return TutorTurnSteeringOutcome(
                silentDirective = "Stage note (Stage 0 clarity): Keep the conversation easy to follow - respond naturally first, pair any new ${activeLanguage.displayName} words with a short ${activeBridge.displayName} gloss, and do not reset already-completed steps.$stage0Guard",
                hud = currentHud(),
            )
        }

        onTelemetry("[steer] skip reason=none_due")
        return TutorTurnSteeringOutcome(silentDirective = null, hud = currentHud())
    }

    fun finishSession(sessionId: Long, nowMs: Long): FinishedDirectorReport {
        val updated = mutableListOf<SkillItem>()
        val summaries = mutableListOf<SkillUpdateSummary>()
        var crossSessionWins = 0

        for (tracked in trackedItems + spontaneousKnownCredited.values) {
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

    private fun creditSpontaneousKnownReuse(
        cleanedTranscript: String,
        lastTutorTranscript: String,
        onsetMs: Int,
        nowMs: Long,
    ): List<SkillItem> {
        val trackedIds = trackedItems.mapTo(HashSet()) { it.skill.id }
        val matchedKnown = allKnownItems.filter { skill ->
            skill.masteryStage != MasteryStage.NEW &&
                skill.id !in trackedIds &&
                matcher.matchesTarget(cleanedTranscript, skill, activeLanguage)
        }
        if (matchedKnown.isEmpty()) return emptyList()

        for (skill in matchedKnown) {
            val tracked = spontaneousKnownCredited.getOrPut(skill.id) {
                TrackedItem(
                    skill = skill,
                    isReview = true,
                    stage = InCallItemStage.R1_DELAYED,
                    introducedAtMs = nowMs - 120_000L,
                    lastPracticedAtMs = skill.lastReviewMs,
                )
            }
            val primed = lastTutorTranscript.isNotBlank() &&
                matcher.matchesTarget(lastTutorTranscript, skill, activeLanguage)
            recordSuccess(tracked, primed, onsetMs, nowMs)
            onTelemetry("[observe] spontaneous item=${skill.id} primed=$primed cold=$coldRecallsPassed")
        }
        return matchedKnown
    }

    private fun recordSuccess(
        item: TrackedItem,
        wasPrimedByTutor: Boolean,
        onsetMs: Int,
        nowMs: Long,
    ) {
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
                item.nudgesSinceLastPractice = 0
            }

            InCallItemStage.R1_DELAYED,
            InCallItemStage.R2_RECOMBINED,
            InCallItemStage.R3_COLD_EXIT,
            -> {
                if (wasPrimedByTutor) {
                    // Honest FSRS grading without scolding or rewinding the conversation:
                    // deny cold-recall credit and mark hint-assisted. Deliberately keep
                    // nudgesSinceLastPractice intact so a primed echo never re-arms callback loops.
                    item.requiredPrompt = true
                } else {
                    retrievalTurns += 1
                    coldRecallsPassed += 1
                    item.coldRecallPassedInCall = true
                    item.nudgesSinceLastPractice = 0
                    item.stage = when (item.stage) {
                        InCallItemStage.R1_DELAYED -> InCallItemStage.R2_RECOMBINED
                        InCallItemStage.R2_RECOMBINED -> InCallItemStage.R3_COLD_EXIT
                        else -> InCallItemStage.CLEARED
                    }
                }
            }

            else -> Unit
        }
        onTelemetry(
            "[observe] match item=${item.skill.id} primed=$wasPrimedByTutor stage=${item.stage} cold=$coldRecallsPassed",
        )
    }

    private fun recordFailure(
        item: TrackedItem,
        missingElement: String,
        nowMs: Long,
        audioConfirmed: Boolean,
    ) {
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
            pendingFeedback = PendingFeedback(
                itemId = item.skill.id,
                targetScript = item.skill.targetScript,
                sandhiPhonetic = item.skill.sandhiPhonetic,
                gloss = item.skill.glossFor(activeBridge),
                reason = PendingFeedbackReason.CIRCUIT_BREAKER,
                detail = missingElement,
                audioConfirmed = audioConfirmed,
            )
            onTelemetry("[observe] circuit_breaker item=${item.skill.id}")
        } else {
            pendingFeedback = PendingFeedback(
                itemId = item.skill.id,
                targetScript = item.skill.targetScript,
                sandhiPhonetic = item.skill.sandhiPhonetic,
                gloss = item.skill.glossFor(activeBridge),
                reason = PendingFeedbackReason.OMISSION,
                detail = missingElement,
                audioConfirmed = audioConfirmed,
            )
            onTelemetry("[observe] failure item=${item.skill.id} missing=$missingElement audio=$audioConfirmed")
        }
    }

    private fun rotateAfterCircuitBreaker(
        excludedItemId: String,
        nowMs: Long,
        stage0Guard: String,
    ): String {
        val nextNew = trackedItems.firstOrNull {
            it.skill.id != excludedItemId && !it.isReview && it.stage == InCallItemStage.PENDING
        }
        if (nextNew != null) {
            activeItemId = nextNew.skill.id
            nextNew.stage = InCallItemStage.T0_MOTOR_ECHO
            nextNew.introducedAtMs = nowMs
            nextNew.lastPracticedAtMs = nowMs
            nextNew.turnsSinceLastPractice = 0
            lastNewIntroAtMs = nowMs
            introTurns += 1
            return "When natural, introduce ONLY '${nextNew.skill.targetScript}' (${nextNew.skill.sandhiPhonetic} = ${nextNew.skill.glossFor(activeBridge)}) cleanly once and let the learner try it.$stage0Guard"
        }

        val other = trackedItems.firstOrNull {
            it.skill.id != excludedItemId && it.stage != InCallItemStage.PENDING && it.stage != InCallItemStage.CLEARED
        }
        if (other != null) {
            activeItemId = other.skill.id
            other.nudgesSinceLastPractice += 1
            other.lastNudgedAtMs = nowMs
            return "When natural, pivot to '${other.skill.glossFor(activeBridge)}' without saying '${other.skill.targetScript}' first.$stage0Guard"
        }
        return "Keep the conversation warm and moving forward without drilling that phrase again.$stage0Guard"
    }

    /**
     * Liveness guard: if a newly introduced T0 item was not echoed verbatim after the spacing floor
     * and at least [T0_RELEASE_MIN_TURNS] turns (e.g. learner replied with a valid synonym such as
     * "不要辣" for "不辣"), release it to R1_DELAYED so later episode items never deadlock.
     */
    private fun releaseStaleT0EchoLocks(nowMs: Long) {
        for (item in trackedItems) {
            if (item.stage == InCallItemStage.T0_MOTOR_ECHO &&
                item.turnsSinceLastPractice >= T0_RELEASE_MIN_TURNS &&
                (nowMs - item.introducedAtMs) >= MIN_NEW_INTRO_SPACING_MS
            ) {
                item.stage = InCallItemStage.R1_DELAYED
                onTelemetry("[steer] release_t0 item=${item.skill.id}")
            }
        }
    }

    private fun canUnlockNextNew(nowMs: Long): Boolean {
        if (lastNewIntroAtMs == 0L) {
            val openingReviewPracticed = trackedItems.any { it.isReview && it.attemptedInCall }
            return openingReviewPracticed || (nowMs - sessionPlannedAtMs) >= FAST_TRACK_INTRO_SPACING_MS
        }
        val previousItemClearedR1 = trackedItems.any {
            !it.isReview && it.coldRecallPassedInCall && it.stage != InCallItemStage.T0_MOTOR_ECHO
        }
        val effectiveSpacingMs = if (previousItemClearedR1) FAST_TRACK_INTRO_SPACING_MS else MIN_NEW_INTRO_SPACING_MS
        return (nowMs - lastNewIntroAtMs) >= effectiveSpacingMs
    }

    private fun selectQuietCallbackCandidate(
        tutorTranscript: String,
        nowMs: Long,
    ): TrackedItem? {
        val dueR1 = trackedItems.firstOrNull { item ->
            item.stage == InCallItemStage.R1_DELAYED &&
                item.nudgesSinceLastPractice == 0 &&
                item.callbacksEmittedInCall < MAX_CALLBACKS_PER_ITEM_PER_CALL &&
                item.turnsSinceLastPractice >= MIN_TURNS_BEFORE_CALLBACK &&
                (nowMs - item.lastPracticedAtMs) >= R1_MIN_DELAY_MS &&
                !tutorAlreadyPromptedItem(tutorTranscript, item)
        }
        if (dueR1 != null) return dueR1

        return trackedItems.firstOrNull { item ->
            (item.stage == InCallItemStage.R2_RECOMBINED || item.stage == InCallItemStage.R3_COLD_EXIT) &&
                item.nudgesSinceLastPractice == 0 &&
                item.callbacksEmittedInCall < MAX_CALLBACKS_PER_ITEM_PER_CALL &&
                item.turnsSinceLastPractice >= MIN_TURNS_BEFORE_CALLBACK &&
                (nowMs - item.lastPracticedAtMs) >= R2_MIN_DELAY_MS &&
                !tutorAlreadyPromptedItem(tutorTranscript, item)
        }
    }

    private fun isQuestionWordSkill(skill: SkillItem): Boolean {
        val glossEn = skill.glossEn.lowercase().trim()
        if (QUESTION_GLOSS_PREFIXES.any { glossEn == it || glossEn.startsWith("$it ") }) {
            return true
        }
        return skill.targetScript.any { it in QUESTION_HANZI }
    }

    /**
     * Detects Stage 0 monolingual drift where the tutor emits a pure-L2 turn containing untaught
     * characters and zero bridge-language gloss (e.g. "好的。那准备点单吗？" after 3+ minutes).
     */
    private fun isOpaqueStage0TutorTurn(tutorTranscript: String): Boolean {
        if (tutorTranscript.isBlank() || activeLanguage != TargetLanguage.MANDARIN) return false
        val latinWords = LATIN_WORD_REGEX.findAll(tutorTranscript).count()
        if (latinWords >= 2) return false

        val tutorHanzi = tutorTranscript.filter { it in '\u4E00'..'\u9FFF' }
        if (tutorHanzi.length < 4) return false

        val knownHanzi = HashSet<Char>(64)
        STAGE0_BACKCHANNEL_HANZI.forEach { knownHanzi.add(it) }
        trackedItems.filter { it.stage != InCallItemStage.PENDING }.forEach { tracked ->
            tracked.skill.targetScript.filter { it in '\u4E00'..'\u9FFF' }.forEach { knownHanzi.add(it) }
        }
        allKnownItems.filter { it.masteryStage != MasteryStage.NEW }.forEach { skill ->
            skill.targetScript.filter { it in '\u4E00'..'\u9FFF' }.forEach { knownHanzi.add(it) }
        }
        val untaughtCount = tutorHanzi.count { it !in knownHanzi }
        return untaughtCount >= MIN_UNTAUGHT_HANZI_FOR_GUARDRAIL
    }

    private fun tutorAlreadyPromptedItem(tutorTranscript: String, item: TrackedItem): Boolean {
        if (tutorTranscript.isBlank()) return false
        val gloss = item.skill.glossFor(activeBridge)
        return (gloss.length >= 4 && tutorTranscript.contains(gloss, ignoreCase = true)) ||
            tutorTranscript.contains(item.skill.targetScript, ignoreCase = true)
    }

    private fun maybeTriggerEpisodeFriction(): String? {
        val episode = activeEpisode ?: return null
        val friction = episode.frictionEvent ?: return null
        val currentProp = liveProp ?: return null
        if (currentProp.frictionTriggered) return null
        if (coldRecallsPassed < friction.triggerAfterR1Count) return null

        val unlockedCount = trackedItems.count { it.stage != InCallItemStage.PENDING }
        val minUnlockedForTwist = minOf(2, trackedItems.size)
        if (unlockedCount < minUnlockedForTwist) return null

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

    private fun resetCounters() {
        trackedItems.clear()
        spontaneousKnownCredited.clear()
        activeEpisode = null
        liveProp = null
        activeItemId = null
        sessionPlannedAtMs = 0L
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
        pendingSteeringAfterUserTurn = false
        lastUserTurnWasMetaOrPushback = false
        turnsSinceLastSteer = MIN_TURNS_BETWEEN_CALLBACKS
        pendingFeedback = null
    }

    companion object {
        private const val MAX_NEW_ITEM_SPOKEN_MS = 2_000
        private const val MIN_NEW_INTRO_SPACING_MS = 45_000L
        private const val FAST_TRACK_INTRO_SPACING_MS = 25_000L
        private const val R1_MIN_DELAY_MS = 25_000L
        private const val R2_MIN_DELAY_MS = 90_000L
        private const val MIN_TURNS_BEFORE_CALLBACK = 2
        private const val MIN_TURNS_BETWEEN_CALLBACKS = 2
        private const val MAX_CALLBACKS_PER_ITEM_PER_CALL = 2
        private const val T0_RELEASE_MIN_TURNS = 2
        private const val MIN_UNTAUGHT_HANZI_FOR_GUARDRAIL = 2
        private const val CROSS_SESSION_MIN_GAP_MS = 16L * 3_600_000L
        private const val MAX_RETRIES_BEFORE_RECAST = 2
        private const val MAX_TIER2_AUDITS_PER_SESSION = 8
        private const val MAX_ALSO_KNOWN_PROMPT_ITEMS = 20
        private val LATIN_WORD_REGEX = Regex("[a-zA-Z\\u00C0-\\u024F']+")
        private val QUESTION_GLOSS_PREFIXES = listOf("why", "how", "where", "what", "are you")
        private val QUESTION_HANZI = setOf('吗', '哪', '么')
        private const val STAGE0_BACKCHANNEL_HANZI = "好的对是没问题吧吗呢了这那一二三四五六七八九十块元茶请给有很我你"
    }
}
