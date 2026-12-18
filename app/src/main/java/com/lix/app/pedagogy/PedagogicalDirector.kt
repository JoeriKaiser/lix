package com.lix.app.pedagogy

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.FrictionEvent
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
import java.text.Normalizer
import java.util.IdentityHashMap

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

/** Observation never sends a steering note. Only a completed tutor turn can do that. */
data class UserTurnObservation(
    val needsAsyncAudit: PendingAsyncAudit? = null,
    val evaluatedItem: SkillItem? = null,
    val hadErrorOrRetry: Boolean = false,
    val isContourComparable: Boolean = false,
    val hud: DirectorHudSnapshot,
    val isOmission: Boolean = false,
)

data class AsyncAuditObservation(
    val healedUserTranscript: String? = null,
    val evaluatedItem: SkillItem? = null,
    val hadErrorOrRetry: Boolean = false,
    val hud: DirectorHudSnapshot,
)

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
    val episodeCompleted: Boolean,
    val learnerSpeechMs: Long,
)

/** Call-local teaching, observation and assessment. The controller serializes these events. */
class PedagogicalDirector(
    private val phonetics: MandarinPhoneticsEngine,
    private val onTelemetry: (String) -> Unit = {},
) {
    private val matcher = TargetTurnMatcher(phonetics)
    private val coverage = MandarinTutorCoverage(phonetics)

    private data class Intent(val id: String, val guided: Boolean = false, val opening: Boolean = false)
    private data class Opportunity(val intent: Intent, val supplied: Boolean, val elicited: Boolean)
    private data class Feedback(val attempt: RecallAttempt, val error: RecallError, val breaker: Boolean)
    private data class AuditAttempt(val expected: RecallAttempt, val fallbackSlip: RecallAttempt?, val otherMatches: List<SkillItem>)

    private var activeLanguage = TargetLanguage.MANDARIN
    private var activeBridge = BridgeLanguage.ENGLISH
    private var activeEpisode: EpisodeDefinition? = null
    private var liveProp: LivePropState? = null
    private var themeTitle = ""
    private var isFluencySession = false
    private var taperingStage = TaperingStage.STAGE_0_ZERO_BASE
    private var newItemBudget = 4
    private val practiceVocabulary = mutableListOf<SkillItem>()
    private var pacing = RetrievalPacing(0L, onTelemetry)
    private var evidence = RecallEvidence(onTelemetry)

    private var activeItemId: String? = null
    private var pendingIntent: Intent? = null
    private var opportunity: Opportunity? = null
    private var completedTutorText = ""
    private var tutorExposures: Set<String> = emptySet()
    private val nextAttemptHints = mutableSetOf<String>()
    private val seenEntries = mutableSetOf<Long>()
    private val pendingAudits = IdentityHashMap<PendingAsyncAudit, AuditAttempt>()
    private var asyncAuditsUsed = 0
    private var turn = 0
    private var sawUserTurn = false
    private var userAskedForHelp = false
    private var reasonHelp = false
    private var clarityLastSteeredExchange = Int.MIN_VALUE
    private var pendingFeedback: Feedback? = null
    private var twistPresented = false
    private var twistResponse = false
    private var userSpeechMs = 0L
    private var tutorSpeechMs = 0L
    private var onsetTotalMs = 0L
    private var knownOnsets = 0
    private var lastFloorGuidanceExchange = 0
    private var finished: FinishedDirectorReport? = null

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
        reset(nowMs)
        activeLanguage = language
        activeBridge = bridgeLanguage
        activeEpisode = episode
        liveProp = episode?.let { LivePropState(prop = it.prop) }
        val languageItems = allItems.filter { it.languageCode == language.code }
        val nonNewItems = languageItems.filter { it.masteryStage != MasteryStage.NEW }
        practiceVocabulary.addAll(nonNewItems)
        taperingStage = TaperingStage.forGraduatedCount(nonNewItems.count { it.masteryStage == MasteryStage.GRADUATED })
        val fluencyDue = episode == null && completedSessionCount > 0 && completedSessionCount % 5 == 0 && nonNewItems.size >= 3
        isFluencySession = fluencyDue
        val maxNewBudget = if (language == TargetLanguage.SPANISH) 5 else 4
        newItemBudget = if (fluencyDue) 0 else maxNewBudget

        val itemsById = languageItems.associateBy { it.id }
        val episodeTargets = episode?.targetItemIds?.distinct()?.mapNotNull(itemsById::get).orEmpty()
        val languageThemes = StarterCurriculum.THEMES.filter { it.languageCode == language.code }
        val chosenTheme = if (episode != null) {
            null
        } else if (fluencyDue) {
            val dueForTheme = nonNewItems.filter { it.dueAtMs in 1L..nowMs }.ifEmpty { nonNewItems }
            val dominantThemeId = dueForTheme.groupingBy { it.themeId }.eachCount().maxByOrNull { it.value }?.key
            languageThemes.firstOrNull { it.id == dominantThemeId } ?: languageThemes.firstOrNull()
        } else {
            languageThemes.firstOrNull { theme ->
                languageItems.any { it.themeId == theme.id && it.masteryStage == MasteryStage.NEW }
            } ?: languageThemes.firstOrNull()
        }

        val selectedReviews = if (episode != null) {
            episodeTargets.filter { it.masteryStage != MasteryStage.NEW }
        } else {
            val due = nonNewItems.filter { it.dueAtMs in 1L..nowMs }
                .sortedWith(compareBy<SkillItem> { if (it.themeId == chosenTheme?.id) 0 else 1 }.thenBy { it.stabilityDays })
                .take(if (fluencyDue) 6 else 2)
            if (fluencyDue && due.size < 4) {
                due + nonNewItems.filterNot { it in due }.sortedBy { it.lastReviewMs }.take(6 - due.size)
            } else {
                due
            }
        }
        val selectedNew = if (fluencyDue) {
            emptyList()
        } else {
            val candidates = (if (episode != null) episodeTargets else languageItems).filter {
                it.masteryStage == MasteryStage.NEW && it.spokenDurationMs <= MAX_NEW_ITEM_SPOKEN_MS
            }
            candidates.filter { chosenTheme == null || it.themeId == chosenTheme.id }.ifEmpty { candidates }.take(maxNewBudget)
        }
        selectedReviews.forEach(pacing::add)
        selectedNew.forEach(pacing::add)
        val firstTarget = pacing.targets.values.firstOrNull()
        val initialNew = if (firstTarget?.isReview == false) pacing.scheduleIntroduction(nowMs)?.skill else null
        if (firstTarget != null) {
            activeItemId = firstTarget.skill.id
            if (firstTarget.isReview) {
                pendingIntent = Intent(firstTarget.skill.id, opening = true)
            }
        }

        themeTitle = episode?.title ?: chosenTheme?.title ?: "${language.displayName} Immersion"
        val settingSummary = episode?.settingSummary ?: chosenTheme?.settingSummary
            ?: "An everyday spoken conversation in ${language.displayName}."
        val alsoKnownSkills = nonNewItems.filterNot { it.id in pacing.targets }
            .sortedByDescending { it.lastReviewMs }.take(MAX_ALSO_KNOWN_PROMPT_ITEMS)
        val systemInstruction = DirectorPromptBuilder.buildActorSystemInstruction(
            language = language,
            bridge = bridgeLanguage,
            themeTitle = themeTitle,
            settingSummary = settingSummary,
            tapering = taperingStage,
            isFluency = fluencyDue,
            reviews = selectedReviews,
            initiallyUnlockedNew = listOfNotNull(initialNew),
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
        onTelemetry("[plan] episode=${episode?.id ?: "free"} fluency=$fluencyDue reviews=${selectedReviews.map { it.id }} new=${selectedNew.map { it.id }}")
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
        if (durationMs <= 0L || finished != null) return
        if (isUser) userSpeechMs += durationMs else tutorSpeechMs += durationMs
    }

    fun markHintPeeked() {
        activeItemId?.let(::markHintPeeked)
    }

    internal fun markHintPeeked(itemId: String) {
        if (finished != null) return
        val target = pacing.targets[itemId] ?: return
        if (target.stage == InCallItemStage.PENDING) return
        nextAttemptHints.add(target.skill.id)
        evidence.history(target.skill).exposed = true
    }

    fun requestWhisperHint(currentStep: Int): WhisperHint? =
        previewWhisperHint(currentStep)?.also { markHintPeeked(it.itemId) }

    internal fun previewWhisperHint(currentStep: Int): WhisperHint? {
        if (finished != null) return null
        val target = activeTarget() ?: return null
        if (target.stage == InCallItemStage.PENDING) return null
        val skill = target.skill
        val firstStep = currentStep <= 0
        val (cuePhonetic, cueScript) = if (firstStep) {
            firstStepCue(skill)
        } else {
            skill.sandhiPhonetic to skill.targetScript
        }
        return WhisperHint(
            itemId = skill.id,
            step = if (firstStep) 1 else 2,
            cuePhonetic = cuePhonetic,
            cueHanzi = cueScript,
            gloss = skill.glossFor(activeBridge),
            orthographyNote = if (firstStep) "" else skill.orthographyNote,
        )
    }

    private fun firstStepCue(skill: SkillItem): Pair<String, String> {
        val cleanedScript = skill.targetScript.trimStart('¿', '¡', ' ')
        val cleanedPhonetic = skill.sandhiPhonetic.trim().trimStart('¿', '¡', ' ')
        if (activeLanguage == TargetLanguage.MANDARIN) {
            val firstSyllable = phonetics.annotate(cleanedScript)
                .filterIsInstance<com.lix.app.phonetics.AnnotatedSegment.MandarinRun>()
                .flatMap { it.words }
                .flatMap { it.syllables }
                .firstOrNull()
            if (firstSyllable != null) {
                return "${firstSyllable.surfacePinyin} ..." to firstSyllable.hanzi
            }
        }
        val firstWord = cleanedPhonetic.substringBefore(' ')
        val phoneticCue = if (' ' in cleanedPhonetic) {
            "$firstWord ..."
        } else if (firstWord.length > 3) {
            "${firstWord.take(2)} ..."
        } else {
            "$firstWord ..."
        }
        return phoneticCue to cleanedScript.take(1)
    }

    fun currentHud(): DirectorHudSnapshot {
        val target = activeTarget()
        return DirectorHudSnapshot(
            episodeId = activeEpisode?.id,
            themeTitle = themeTitle,
            isFluencySession = isFluencySession,
            taperingStage = taperingStage,
            introducedNewCount = pacing.introCount,
            newItemBudget = newItemBudget,
            dueReviewCount = pacing.targets.values.count { it.isReview },
            activeTargetPhrase = target?.skill?.targetScript.orEmpty(),
            activeTargetPhonetic = target?.skill?.sandhiPhonetic.orEmpty(),
            activeTargetGloss = target?.skill?.glossFor(activeBridge).orEmpty(),
            activeTargetStage = target?.stage ?: InCallItemStage.PENDING,
            retrievalTurns = evidence.retrievalTurns,
            introTurns = pacing.introCount,
            auditorCatches = evidence.catches,
            coldRecallsPassed = evidence.coldCount,
            activeProp = liveProp,
        )
    }

    fun observeUserTurn(
        userTranscript: String,
        lastTutorTranscript: String = "",
        onsetMs: Int,
        nowMs: Long,
        hasTurnAudio: Boolean = false,
        userTranscriptEntryId: Long? = null,
        tutorContextReliable: Boolean = true,
    ): UserTurnObservation {
        val text = userTranscript.trim()
        if (finished != null || text.isEmpty() || (userTranscriptEntryId != null && !seenEntries.add(userTranscriptEntryId))) {
            return UserTurnObservation(hud = currentHud())
        }
        turn++
        sawUserTurn = true
        userAskedForHelp = matcher.isMetaOrHelpTurn(text, activeLanguage)
        val tutorText = lastTutorTranscript.trim()
        val observedOutput = tutorText.isNotEmpty() && tutorText == completedTutorText
        val reliable = tutorContextReliable && observedOutput
        val actual = if (reliable) opportunity else null
        if (reliable) opportunity = null
        val exposed = if (observedOutput) tutorExposures else findExposures(tutorText)
        if (!observedOutput) markExposures(exposed, fromCompletedTurn = false)
        if (userAskedForHelp) {
            reasonHelp = activeLanguage == TargetLanguage.MANDARIN && REASON_REQUEST.containsMatchIn(text)
            onTelemetry("[observe] turn=$turn result=help")
            return UserTurnObservation(hud = currentHud())
        }
        if (reliable && twistPresented) twistResponse = true
        reasonHelp = false
        pacing.checkWindows(nowMs)
        val gradedOnsetMs = if (reliable) onsetMs else 0
        if (gradedOnsetMs > 0) {
            onsetTotalMs += gradedOnsetMs
            knownOnsets++
        }
        val active = actual?.let { pacing.targets[it.intent.id] }
        val matched = matcher.matchedItems(text, practiceVocabulary, activeItemId, activeLanguage)
        val closing = reliable && CLOSING.containsMatchIn(tutorText)
        fun snapshot(skill: SkillItem): RecallAttempt {
            val target = pacing.targets[skill.id]
            val hinted = nextAttemptHints.remove(skill.id)
            return RecallAttempt(
                skill = skill,
                turn = turn,
                timeMs = nowMs,
                onsetMs = gradedOnsetMs,
                contextReliable = reliable,
                stage = target?.stage,
                eligible = target == null || pacing.eligible(target, nowMs, combined = matched.any { it.id != skill.id }, closing = closing),
                assisted = skill.id in exposed || hinted ||
                    actual?.intent?.let { it.id == skill.id && it.guided } == true || target?.stage == InCallItemStage.T0_MOTOR_ECHO,
                spontaneous = actual?.intent?.id != skill.id && !elicitationAddresses(tutorText, skill),
                beforeExposure = !evidence.history(skill).exposed,
            )
        }
        for (skill in matched) recordSuccess(snapshot(skill))

        val partial = if (active != null && matched.none { it.id == active.skill.id }) {
            matcher.evaluateTargetMatch(text, active.skill, activeLanguage) as? Tier1Match.PartialOmission
        } else {
            null
        }
        val slipped = if (reliable) matcher.detectKnownL1Slip(text, practiceVocabulary, activeLanguage, activeBridge) else null
        if (partial != null && active != null && slipped?.id != active.skill.id) {
            val attempt = snapshot(active.skill)
            evidence.history(active.skill).reserve(attempt)
            val pending = if (hasTurnAudio && asyncAuditsUsed < MAX_TIER2_AUDITS_PER_SESSION) {
                asyncAuditsUsed++
                PendingAsyncAudit(
                    itemId = active.skill.id,
                    expectedPhrase = active.skill.targetScript,
                    expectedPhonetic = active.skill.sandhiPhonetic,
                    learnerTranscript = text,
                    lastTutorTranscript = tutorText,
                    onsetMs = gradedOnsetMs,
                    transcriptEntryId = userTranscriptEntryId,
                    fallbackMissingElement = partial.missingPart,
                ).also { pendingAudits[it] = AuditAttempt(attempt, slipped?.let(::snapshot), matched) }
            } else {
                null
            }
            evidence.logAttempt(attempt, if (pending == null) "unverified_audio" else "audit_pending")
            if (pending != null || slipped == null) {
                nextAttemptHints.clear()
                return UserTurnObservation(
                    needsAsyncAudit = pending,
                    evaluatedItem = active.skill,
                    hud = currentHud(),
                    isOmission = matcher.isIsolatedPhraseMatch(text, active.skill, activeLanguage, allowDroppedSyllable = true),
                )
            }
        }

        if (slipped != null) {
            recordError(snapshot(slipped), RecallError.L1_SLIP, allowCorrection = true)
            nextAttemptHints.clear()
            return UserTurnObservation(evaluatedItem = slipped, hadErrorOrRetry = true, hud = currentHud())
        }
        val alternate = matched.singleOrNull()
        if (active != null && actual.elicited && !actual.supplied && !actual.intent.guided &&
            alternate != null && alternate.id != active.skill.id &&
            explicitlyTests(tutorText, active.skill) && !elicits(tutorText, alternate) &&
            matcher.isIsolatedPhraseMatch(text, alternate, activeLanguage)
        ) {
            recordError(snapshot(active.skill), RecallError.CONFUSION, allowCorrection = true)
            nextAttemptHints.clear()
            return UserTurnObservation(evaluatedItem = active.skill, hadErrorOrRetry = true, hud = currentHud())
        }
        nextAttemptHints.clear()
        return UserTurnObservation(
            evaluatedItem = matched.firstOrNull(),
            isContourComparable = alternate != null && matcher.isIsolatedPhraseMatch(text, alternate, activeLanguage),
            hud = currentHud(),
        )
    }

    @Suppress("UNUSED_PARAMETER") // The public event API carries arrival time, but grading uses speech time.
    fun onAsyncAuditResult(pending: PendingAsyncAudit, verdict: TurnAuditVerdict, nowMs: Long): AsyncAuditObservation {
        val audit = pendingAudits.remove(pending) ?: return AsyncAuditObservation(hud = currentHud())
        val attempt = audit.expected
        val heard = verdict.heardTranscript.trim()
        val current = attempt.turn == turn && sawUserTurn
        fun fallback() {
            audit.fallbackSlip?.let { recordError(it, RecallError.L1_SLIP, allowCorrection = current) }
        }
        if (!verdict.fromAudio || heard.isEmpty()) {
            evidence.logAttempt(attempt, "unverified_audio")
            fallback()
            return AsyncAuditObservation(hud = currentHud())
        }
        if (matcher.isMetaOrHelpTurn(heard, activeLanguage)) {
            evidence.logAttempt(attempt, "help")
            return AsyncAuditObservation(hud = currentHud())
        }
        return when (matcher.evaluateTargetMatch(heard, attempt.skill, activeLanguage)) {
            Tier1Match.Exact -> {
                recordSuccess(attempt)
                fallback()
                val healed = heard.takeIf { audit.otherMatches.all { matcher.matchesTarget(heard, it, activeLanguage) } }
                onTelemetry("[audit] turn=${attempt.turn} item=${attempt.skill.id} result=${if (healed != null) "healed" else "matched"}")
                AsyncAuditObservation(healedUserTranscript = healed, evaluatedItem = attempt.skill, hud = currentHud())
            }
            is Tier1Match.PartialOmission -> {
                recordError(attempt, RecallError.OMISSION, allowCorrection = current)
                AsyncAuditObservation(evaluatedItem = attempt.skill, hadErrorOrRetry = true, hud = currentHud())
            }
            Tier1Match.Ambiguous -> {
                evidence.logAttempt(attempt, "unverified_audio")
                fallback()
                AsyncAuditObservation(hud = currentHud())
            }
        }
    }

    fun onTutorTurnComplete(
        tutorTranscript: String,
        nowMs: Long,
        canSteer: Boolean = true,
        interruptedTranscript: String = "",
    ): TutorTurnSteeringOutcome {
        if (finished != null) return TutorTurnSteeringOutcome(hud = currentHud())
        val hadUser = sawUserTurn
        val helping = userAskedForHelp
        val helpingWithReason = reasonHelp
        sawUserTurn = false
        userAskedForHelp = false
        reasonHelp = false
        val text = tutorTranscript.trim()
        val interruptedPartial = interruptedTranscript.trim()
        if (hadUser && text.isNotEmpty()) pacing.completeExchange()
        val intended = pendingIntent
        pendingIntent = null
        val introCandidate = pacing.pendingIntroduction
        val introSource = text.ifEmpty { interruptedPartial }
        val introExposed = introCandidate != null && introSource.isNotEmpty() &&
            matcher.matchesTarget(introSource, introCandidate.skill, activeLanguage)
        val intro = if (text.isEmpty() && interruptedPartial.isNotEmpty() && !introExposed) {
            null
        } else {
            pacing.observeIntroduction(introExposed, nowMs)
        }
        if (intro != null) {
            practiceVocabulary.add(intro.skill)
            activeItemId = intro.skill.id
        }
        completedTutorText = text
        tutorExposures = findExposures(text)
        markExposures(tutorExposures, fromCompletedTurn = true)
        val correction = pendingFeedback
        val addressedCorrection = if (correction != null && !correction.breaker &&
            (correction.attempt.skill.id in tutorExposures || elicitationAddresses(text, correction.attempt.skill))
        ) {
            pendingFeedback = null
            Intent(correction.attempt.skill.id, guided = true)
        } else {
            null
        }
        observeOpportunity(text, intro, addressedCorrection ?: intended)
        val vocabularyRepair = if (activeLanguage == TargetLanguage.MANDARIN && text.isNotEmpty()) {
            val stats = coverage.evaluate(text, practiceVocabulary, activeBridge)
            onTelemetry("[coverage] covered=${stats.covered} total=${stats.total} unknown=${stats.unknown} gloss=${stats.gloss} exposed=${tutorExposures.size}")
            taperingStage == TaperingStage.STAGE_0_ZERO_BASE && stats.needsRepair
        } else {
            false
        }
        val unansweredReason = helpingWithReason && !REASON_REQUEST.containsMatchIn(text)
        val clarityNeeded = vocabularyRepair || unansweredReason
        if (text.isNotEmpty() && !clarityNeeded) clarityLastSteeredExchange = Int.MIN_VALUE
        val friction = activeEpisode?.frictionEvent
        if (!twistPresented && liveProp?.frictionTriggered == true && friction != null && showsTwist(text, friction)) {
            twistPresented = true
            onTelemetry("[episode] twist_presented episode=${activeEpisode?.id}")
        }
        pacing.checkWindows(nowMs, allowRelease = text.isNotEmpty())
        if (!canSteer || text.isEmpty()) return skip(if (canSteer) "no_output" else "busy")
        if (clarityNeeded) {
            if (clarityLastSteeredExchange != Int.MIN_VALUE && pacing.exchanges < clarityLastSteeredExchange + 2) {
                return skip("clarity_pending")
            }
            clarityLastSteeredExchange = pacing.exchanges
            return steer(
                kind = "stage0_guardrail",
                directive = "Answer any clarification first in ${activeBridge.displayName}. Stay in scene and replace the unfamiliar wording with a familiar reaction and one short, answerable question. If a new term is needed, explicitly state its meaning aloud in ${activeBridge.displayName}." +
                    if (helpingWithReason) " Stay with the reason they asked about rather than changing the scene." else "",
            )
        }
        if (helping || !hadUser) return skip(if (helping) "help" else "no_user_turn")
        if (addressedCorrection != null) return skip("correction_addressed")
        pendingFeedback?.let { feedback ->
            pendingFeedback = null
            val skill = feedback.attempt.skill
            if (feedback.breaker) {
                val target = pacing.targets[skill.id]
                if (target?.stage == InCallItemStage.T0_MOTOR_ECHO) {
                    target.stage = InCallItemStage.R1_DELAYED
                    target.releasedAtExchange = pacing.exchanges
                }
                if (target != null) target.resumeAfterExchange = pacing.exchanges + 2
                return steer("circuit_breaker", "Stop drilling '${skill.targetScript}'. Model it once in character, then pivot to a familiar, answerable exchange without asking for another repeat.", skill.id)
            }
            pendingIntent = Intent(skill.id, guided = true)
            val kind = feedback.error.name.lowercase()
            val directive = if (feedback.error == RecallError.OMISSION) {
                "Respond in character first. Give one short ${activeBridge.displayName} cue for the missing part of '${skill.targetScript}', then invite one relaxed retry."
            } else {
                "Respond in character first. With one brief ${activeBridge.displayName} cue, invite a relaxed retry for '${skill.glossFor(activeBridge)}' without supplying the answer first."
            }
            return steer(kind, directive, skill.id)
        }
        if (friction != null && evidence.r1Count >= friction.triggerAfterR1Count && liveProp?.frictionTriggered == false) {
            triggerTwist(friction)
            return steer("friction", "Respond to the learner first, then play this scene twist: ${friction.verbalCue} Briefly state the changed condition aloud in ${activeBridge.displayName}, so the learner can react without seeing the prop.")
        }
        val callback = pacing.callback(nowMs, opportunity?.intent?.id, hasCompanion = practiceVocabulary.size >= 2)
        if (callback != null) {
            pendingIntent = Intent(callback.skill.id)
            pacing.markCallback(callback)
            val extra = when (callback.stage) {
                InCallItemStage.R2_RECOMBINED -> " Invite a short answer that also uses one other familiar phrase."
                InCallItemStage.R3_COLD_EXIT -> " Make it part of closing this scene in character."
                else -> ""
            }
            return steer("callback", DirectorPromptBuilder.recallCue(callback.skill, activeBridge) + extra, callback.skill.id, callback.stage)
        }
        val newTarget = pacing.scheduleIntroduction(nowMs)
        if (newTarget != null) {
            val skill = newTarget.skill
            val setup = if (newTarget.introAttempts == 1) {
                "Introduce only"
            } else {
                "Model once, then pivot to familiar material if it does not fit:"
            }
            return steer("unlock", "$setup '${skill.targetScript}' (${skill.sandhiPhonetic}) naturally in character and explicitly say it means '${skill.glossFor(activeBridge)}' in ${activeBridge.displayName}. Leave room for one relaxed attempt.", skill.id)
        }
        return if (floorGuidanceDue()) steer("floor", "", allowFloor = true) else skip("none_due")
    }

    fun finishSession(sessionId: Long, nowMs: Long): FinishedDirectorReport {
        finished?.let { return it }
        pacing.checkWindows(nowMs)
        pacing.logSummary()
        for (audit in pendingAudits.values.sortedBy { it.expected.turn }) {
            evidence.logAttempt(audit.expected, "unverified_audio")
            audit.fallbackSlip?.let { recordError(it, RecallError.L1_SLIP, allowCorrection = false) }
        }
        pendingAudits.clear()
        val updated = mutableListOf<SkillItem>()
        val summaries = mutableListOf<SkillUpdateSummary>()
        var wins = 0
        var repairs = 0
        for (history in evidence.skills.values) {
            val attempt = history.gradedAttempt ?: continue
            val grade = history.grade ?: continue
            val skill = history.skill
            val win = SpokenFsrsScheduler.isColdWin(grade) && SpokenFsrsScheduler.isCrossSession(skill, attempt.timeMs)
            if (win) wins++
            if (history.repaired) repairs++
            val next = SpokenFsrsScheduler.scheduleReview(skill, grade, attempt.timeMs, attempt.onsetMs, history.hadSlip)
            updated.add(next)
            summaries.add(
                SkillUpdateSummary(skill.targetScript, skill.sandhiPhonetic, skill.glossFor(activeBridge), skill.masteryStage, next.masteryStage, next.stabilityDays, win),
            )
        }
        val share = floorShare()
        val complete = activeEpisode?.let { episode ->
            val event = episode.frictionEvent
            if (event != null) {
                evidence.r1Count >= event.triggerAfterR1Count && twistResponse
            } else {
                val count = episode.targetItemIds.distinct().size
                count > 0 && evidence.independentCount >= (count + 1) / 2
            }
        } ?: false
        val report = FinishedDirectorReport(
            updatedSkillItems = updated,
            skillUpdates = summaries,
            scorecard = SessionScorecard(
                sessionId = sessionId,
                newItemsCount = pacing.introCount,
                maxNewItemsBudget = newItemBudget,
                retrievalTurns = evidence.retrievalTurns,
                introTurns = pacing.introCount,
                userFloorShare = share,
                auditorCatches = evidence.catches,
                coldRecallsPassed = evidence.coldCount,
                avgOnsetMs = if (knownOnsets == 0) 0 else (onsetTotalMs / knownOnsets).toInt(),
                scoringVersion = 2,
                plannedTargetCount = pacing.targets.size,
                independentTargetCount = evidence.independentCount,
                assistedTurns = evidence.assistedTurns,
                outsidePlanReuseCount = evidence.outsideCount,
                crossSessionWins = wins,
            ),
            coldRecallsPassed = evidence.coldCount,
            crossSessionColdWins = wins,
            repairedErrors = repairs,
            episodeCompleted = complete,
            learnerSpeechMs = userSpeechMs,
        )
        finished = report
        return report
    }

    private fun recordSuccess(attempt: RecallAttempt) {
        evidence.record(attempt)
        val target = pacing.targets[attempt.skill.id]
        if (target != null) {
            if (attempt.turn >= target.lastPracticeTurn) {
                target.lastPracticeTurn = attempt.turn
                target.missedAttempts = 0
            }
            target.advance(attempt)
        }
        if (pendingFeedback?.let { it.attempt.skill.id == attempt.skill.id && it.attempt.turn <= attempt.turn } == true) {
            pendingFeedback = null
        }
    }

    private fun recordError(attempt: RecallAttempt, error: RecallError, allowCorrection: Boolean) {
        evidence.record(attempt, error)
        val target = pacing.targets[attempt.skill.id]
        val current = evidence.history(attempt.skill).latestSuccessTurn <= attempt.turn
        if (current && allowCorrection) {
            if (error == RecallError.OMISSION && target != null) target.missedAttempts++
            val breaker = target != null && target.missedAttempts >= MAX_MISSES_BEFORE_RECAST
            if (breaker) target.missedAttempts = 0
            val prior = pendingFeedback
            if (prior == null || prior.error != RecallError.OMISSION || error == RecallError.OMISSION) {
                pendingFeedback = Feedback(attempt, error, breaker)
            }
        }
    }

    private fun findExposures(text: String): Set<String> {
        if (text.isEmpty()) return emptySet()
        val result = mutableSetOf<String>()
        for (skill in practiceVocabulary) {
            if (matcher.matchesTarget(text, skill, activeLanguage)) result.add(skill.id)
        }
        return result
    }

    private fun markExposures(ids: Set<String>, fromCompletedTurn: Boolean) {
        if (ids.isEmpty()) return
        for (skill in practiceVocabulary) {
            if (skill.id !in ids) continue
            evidence.history(skill).exposed = true
            if (fromCompletedTurn) pacing.targets[skill.id]?.lastExposedExchange = pacing.exchanges
        }
    }

    private fun observeOpportunity(text: String, intro: RetrievalTarget?, intended: Intent?) {
        fun observe(intent: Intent, skill: SkillItem): Opportunity? {
            val supplied = skill.id in tutorExposures
            val elicited = elicitationAddresses(text, skill) ||
                (supplied && DIRECT_PROMPT.containsMatchIn(text)) ||
                (intent.guided && RETRY_PROMPT.containsMatchIn(text))
            if (!supplied && !elicited) return null
            return Opportunity(intent, supplied, elicited)
        }
        val target = intended?.let { pacing.targets[it.id] }
        val heard = when {
            intro != null -> Opportunity(Intent(intro.skill.id), supplied = true, elicited = false)
            intended != null -> {
                val skill = target?.skill ?: practiceVocabulary.firstOrNull { it.id == intended.id }
                skill?.let { observe(intended, it) }
            }
            else -> null
        }
        opportunity = heard?.takeIf { it.elicited || intro != null }
            ?: activeTarget()?.takeUnless { it.stage == InCallItemStage.PENDING }?.let {
                observe(Intent(it.skill.id), it.skill)?.takeIf(Opportunity::elicited)
            }
            ?: pacing.targets.values.firstNotNullOfOrNull { candidate ->
                if (candidate.stage == InCallItemStage.PENDING || candidate.skill.id == activeItemId) {
                    null
                } else {
                    observe(Intent(candidate.skill.id), candidate.skill)?.takeIf(Opportunity::elicited)
                }
            }
        val heardTargetId = opportunity?.intent?.id
        if (heardTargetId != null && heardTargetId in pacing.targets) activeItemId = heardTargetId
        if (heard != null && heard.intent.opening && heard.elicited && target != null) {
            target.lastCallbackStage = target.stage
        }
        val observed = heard ?: opportunity.takeIf { intended == null }
        val id = intended?.id ?: observed?.intent?.id
        if (id != null) {
            val result = when {
                observed == null -> "unconfirmed"
                observed.supplied -> "supplied"
                else -> "elicited"
            }
            onTelemetry("[opportunity] item=$id result=$result")
        }
    }

    private fun activeTarget(): RetrievalTarget? = activeItemId?.let(pacing.targets::get)

    private fun elicitationAddresses(text: String, skill: SkillItem): Boolean = when (DirectorPromptBuilder.recallRole(skill)) {
        "ask" -> ASK_WHY.containsMatchIn(text)
        "reason" -> WHY_QUESTION.containsMatchIn(text) || elicits(text, skill)
        else -> elicits(text, skill)
    }

    private fun elicits(text: String, skill: SkillItem): Boolean = testsGloss(text, skill, ELICITATION)

    private fun explicitlyTests(text: String, skill: SkillItem): Boolean = testsGloss(text, skill, EXPLICIT_TEST)

    private fun testsGloss(text: String, skill: SkillItem, prompt: Regex): Boolean {
        if (!prompt.containsMatchIn(text)) return false
        val gloss = normalizeGloss(skill.glossFor(activeBridge).trim().trimEnd('?', '.', '!'))
        if (gloss.isEmpty()) return false
        return SPOKEN_CLAUSE.findAll(text).any { clause ->
            if (!prompt.containsMatchIn(clause.value)) return@any false
            val normalized = normalizeGloss(clause.value)
            val index = normalized.indexOf(gloss)
            val literal = index >= 0 && normalized.getOrNull(index - 1)?.isLetter() != true &&
                normalized.getOrNull(index + gloss.length)?.isLetter() != true
            literal || (gloss == "are you okay" && WELL_BEING_PROMPT.containsMatchIn(normalized))
        }
    }

    private fun normalizeGloss(text: String): String =
        DIACRITIC.replace(Normalizer.normalize(text.lowercase().replace('’', '\''), Normalizer.Form.NFD), "")

    private fun triggerTwist(friction: FrictionEvent) {
        val current = liveProp ?: return
        val mutation = friction.propMutation
        val items = if (mutation == null) current.prop.items else current.prop.items.map { item ->
            if (item.id != mutation.itemId) item else item.copy(
                badge = mutation.badge.ifBlank { item.badge },
                available = mutation.available,
                detail = mutation.detailOverride ?: item.detail,
            )
        }
        liveProp = LivePropState(
            prop = current.prop.copy(items = items),
            frictionTriggered = true,
            frictionBanner = friction.bannerText,
            mutatedItemId = mutation?.itemId,
        )
    }

    private fun showsTwist(text: String, friction: FrictionEvent): Boolean {
        // Authored twists have a salient changed condition. The cue asks the actor to say it aloud.
        val match = TWIST_MARKERS[friction.propMutation?.badge]
        return match?.containsMatchIn(text) ?: text.contains(friction.bannerText, ignoreCase = true)
    }

    private fun floorShare(): Float? {
        val total = userSpeechMs + tutorSpeechMs
        return if (total > 0L) userSpeechMs.toFloat() / total else null
    }

    private fun floorGuidanceDue(): Boolean = pacing.exchanges - lastFloorGuidanceExchange >= 3 &&
        floorShare()?.let { it < 0.4f } == true

    private fun steer(
        kind: String,
        directive: String,
        itemId: String? = null,
        stage: InCallItemStage? = null,
        allowFloor: Boolean = kind == "callback",
    ): TutorTurnSteeringOutcome {
        val addFloor = allowFloor && floorGuidanceDue()
        val text = if (addFloor) {
            lastFloorGuidanceExchange = pacing.exchanges
            val guidance = "Give the learner room for one short response combining familiar phrases instead of another yes/no question."
            if (directive.isEmpty()) guidance else "$directive $guidance"
        } else {
            directive
        }
        onTelemetry(buildString {
            append("[steer] emit kind=$kind")
            if (itemId != null) append(" item=$itemId")
            if (stage != null) {
                append(" stage=$stage")
                itemId?.let(pacing.targets::get)?.skill?.let { append(" role=${DirectorPromptBuilder.recallRole(it)}") }
            }
            if (kind == "friction") append(" episode=${activeEpisode?.id}")
            if (addFloor) append(" floor=true exchange=${pacing.exchanges}")
        })
        return TutorTurnSteeringOutcome(silentDirective = text, hud = currentHud())
    }

    private fun skip(reason: String): TutorTurnSteeringOutcome {
        onTelemetry("[steer] skip reason=$reason")
        return TutorTurnSteeringOutcome(hud = currentHud())
    }

    private fun reset(nowMs: Long) {
        pacing = RetrievalPacing(nowMs, onTelemetry)
        evidence = RecallEvidence(onTelemetry)
        practiceVocabulary.clear()
        activeItemId = null
        pendingIntent = null
        opportunity = null
        completedTutorText = ""
        tutorExposures = emptySet()
        nextAttemptHints.clear()
        seenEntries.clear()
        pendingAudits.clear()
        asyncAuditsUsed = 0
        turn = 0
        sawUserTurn = false
        userAskedForHelp = false
        reasonHelp = false
        clarityLastSteeredExchange = Int.MIN_VALUE
        pendingFeedback = null
        twistPresented = false
        twistResponse = false
        userSpeechMs = 0L
        tutorSpeechMs = 0L
        onsetTotalMs = 0L
        knownOnsets = 0
        lastFloorGuidanceExchange = 0
        finished = null
    }

    companion object {
        private const val MAX_NEW_ITEM_SPOKEN_MS = 2_000
        private const val MAX_MISSES_BEFORE_RECAST = 3
        private const val MAX_TIER2_AUDITS_PER_SESSION = 8
        private const val MAX_ALSO_KNOWN_PROMPT_ITEMS = 20
        private val SPOKEN_CLAUSE = Regex("""[^.!?。！？\n]+[.!?。！？]?""")
        private val DIACRITIC = Regex("""\p{M}+""")
        private val WELL_BEING_PROMPT = Regex("""\b(?:if (?:i am|i'm) okay|how (?:i am|i'm) doing)\b""")
        private val REASON_REQUEST = Regex("""\b(?:because|parce que)\b|因为""", RegexOption.IGNORE_CASE)
        private val WHY_QUESTION = Regex("""(?:^|[.!?。！？]\s*)(?:\s*\b(?:why|pourquoi)\b|\s*为什么)[^.!。！]*[?？]""", RegexOption.IGNORE_CASE)
        private val DIRECT_PROMPT = Regex("""\b(?:repeat|say|try|your turn|dis|dites|répète[rz]?|essaie[rz]?)\b""", RegexOption.IGNORE_CASE)
        private val ELICITATION = Regex("""[?？]|\b(?:ask|say|tell|repeat|try|invite|demande[rz]?|dis|dites|répète[rz]?)\b""", RegexOption.IGNORE_CASE)
        private val EXPLICIT_TEST = Regex("""\b(?:how (?:would|do|can) you|ask me|tell me|say|comment (?:dirais|diriez|dites|dit|dis))\b""", RegexOption.IGNORE_CASE)
        private val ASK_WHY = Regex("""\b(?:ask (?:me )?why|demande[rz]?(?:-moi)? pourquoi)\b""", RegexOption.IGNORE_CASE)
        private val RETRY_PROMPT = Regex("""\b(?:try again|one more time|repeat|répète[rz]?|réessaie)\b""", RegexOption.IGNORE_CASE)
        private val CLOSING = Regex(
            """\b(?:before (?:we|you|i) (?:go|leave)|last (?:thing|question)|goodbye|avant (?:de partir|qu'on parte)|au revoir|antes de ir(?:nos|te|me)|hasta luego)\b|再见|最后一个问题|最後の質問|さようなら""",
            RegexOption.IGNORE_CASE,
        )
        private val TWIST_MARKERS = mapOf(
            "ICED ONLY" to "(?:only|just|plus que|seulement).*(?:iced|glacé)|(?:iced|glacé).*(?:only|seulement)|只有冰|只能喝冰",
            "SHARED" to "(?:here|take|have|voici|tiens).*(?:napkin|tissue|serviette|mouchoir)|给你.*纸巾",
            "RAINING" to "\\b(?:raining|pleut|rain (?:is |just )?(?:start|fall)|start(?:ed|s) (?:to )?rain)\\b|pluie (?:commence|tombe)|下雨",
            "BILLED ¥68!" to "\\b(?:68|sixty[- ]eight|soixante[- ]huit)\\b|六十八",
            "EXTRA SPICY!" to "extra (?:spicy|chili)|plus de piment|加辣|多放辣",
            "CLOSED" to "(?:exit|sortie)\\s*b.*(?:closed|fermée?)|B出口.*(?:关闭|关了)",
            "BLOCKED AHEAD" to "(?:truck|van|camion).*(?:block|bloqu)|货车.*堵",
            "QR ONLY" to "(?:only|seulement).*(?:qr)|(?:qr).*(?:only|seulement)|只能扫码",
            "FLOOR 8 NOW" to "(?:floor|étage)\\s*(?:8|eight|huit)|(?:eighth|huitième).*?(?:floor|étage)|八楼",
            "DAYTIME FORMULA" to "drowsy|sleepy|somnolence|不困|犯困",
            "OAT MILK ONLY" to "oat milk|lait d'avoine|leche de avena",
            "CHECK €22.50" to "(?:22[.,]50|extra olive|olives? en plus|aceitunas? (?:de más|extra))",
            "COLD ONLY" to "(?:hot.*(?:sold out|ran out|out)|only.*cold|(?:cold|iced) coffee|plus de café chaud|アイス.*だけ|ホット.*売り切れ|冷たい.*コーヒー)",
            "+¥5 EXTRA" to "(?:5\\s*(?:yen|円)|five yen|cinq yens?)",
        ).mapValues { (_, value) -> Regex(value, RegexOption.IGNORE_CASE) }
    }
}
