package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TaperingStage
import com.lix.app.domain.model.TargetLanguage

/**
 * Assembles the Voice Actor system instruction and opening kickoff turn for [PedagogicalDirector],
 * enforcing progressive item withholding, sycophancy ban, and stage-specific L1-to-L2 tapering.
 */
internal object DirectorPromptBuilder {

    fun buildActorSystemInstruction(
        language: TargetLanguage,
        bridge: BridgeLanguage,
        themeTitle: String,
        settingSummary: String,
        tapering: TaperingStage,
        isFluency: Boolean,
        reviews: List<SkillItem>,
        initiallyUnlockedNew: List<SkillItem>,
        alsoKnownSkills: List<SkillItem> = emptyList(),
        fallbackMemoryBlock: String?,
        episode: EpisodeDefinition? = null,
    ): String {
        val practiced = reviews + alsoKnownSkills
        val propContext = episode?.prop?.takeIf { it.items.isNotEmpty() }?.let { prop ->
            val itemsText = prop.items.joinToString(", ") { item ->
                val gloss = item.glossFor(bridge)
                if (practiced.any { it.targetScript == item.script }) "${item.script} ($gloss)" else gloss
            }
            " Props in this scene: $itemsText. Describe changes aloud in ${bridge.displayName} when needed. The learner must be able to follow with the screen locked."
        }.orEmpty()
        val npcIntro = episode?.npcName?.let { " Your character is $it." }.orEmpty()
        val unlockedBlock = buildString {
            if (reviews.isNotEmpty()) {
                appendLine("Practiced phrases available for this scene:")
                reviews.forEach { appendLine("- ${it.targetScript} (${it.sandhiPhonetic}) = ${it.glossFor(bridge)}") }
            }
            if (initiallyUnlockedNew.isNotEmpty()) {
                appendLine("Current focus phrase (wait for a [DIRECTOR] cue before introducing additional new phrases):")
                initiallyUnlockedNew.forEach { appendLine("- ${it.targetScript} (${it.sandhiPhonetic}) = ${it.glossFor(bridge)}") }
            }
            if (alsoKnownSkills.isNotEmpty()) {
                appendLine("Other phrases the learner already knows (understand and react naturally with these in ${language.displayName} without drilling them):")
                appendLine(alsoKnownSkills.joinToString(", ") { "${it.targetScript} (${it.glossFor(bridge)})" })
            }
        }.trim()

        val backchannels = when (language) {
            TargetLanguage.MANDARIN -> MandarinTutorCoverage.BACKCHANNELS.joinToString()
            TargetLanguage.JAPANESE -> "はい, わかりました, すみません, ありがとう"
            TargetLanguage.SPANISH -> "sí, claro, vale, perdón"
        }
        val turnStyle = if (tapering == TaperingStage.STAGE_0_ZERO_BASE) {
            "On a normal turn, use one familiar ${language.displayName} reaction and one short question. " +
                "Use at most 10 ${bridge.displayName} words. A brief explanation may replace the usual reaction when the learner needs help. " +
                "For ${language.displayName}, stick to practiced phrases, confirmed introductions and these complete standalone reactions: $backchannels."
        } else {
            "${tapering.guidance} Use at most 10 ${bridge.displayName} words on a normal turn."
        }
        val helpExamples = when (bridge) {
            BridgeLanguage.ENGLISH -> "'It means ...' or 'To say ..., say ...'"
            BridgeLanguage.FRENCH -> "'Ça veut dire ...' or 'Pour dire ..., on dit ...'"
        }

        val languagePhoneticsRule = when (language) {
            TargetLanguage.MANDARIN ->
                "Pronounce every Mandarin word in crisp Mainland Putonghua with zero ${bridge.displayName} accent bleed. Pause briefly before and after each Mandarin phrase so tones stay pure."
            TargetLanguage.JAPANESE ->
                "Speak natural Tokyo Japanese (polite desu/masu) with crisp moraic timing and pitch-accent downsteps."
            TargetLanguage.SPANISH ->
                "Speak natural everyday Spanish with clear rhythm and crisp vowels."
        }

        // Memory is generated prose, not evidence that an item has been practiced. Only
        // carry over a practice-again flag and render it using the canonical, allowed phrase.
        val memoryHint = practiceAgain(fallbackMemoryBlock, practiced)

        return """
            You are Lix, a warm, natural native-speaking Voice Actor running a live spoken immersion scene in ${language.displayName}.$npcIntro
            Scene: $themeTitle. $settingSummary$propContext
            Bridge language: ${bridge.displayName}.
            ${tapering.label} (${tapering.targetL2PercentRange} ${language.displayName} in normal conversation).
            ${if (isFluency) "FLUENCY CALL: Introduce no new curriculum. Recycle practiced phrases in the scene." else ""}
 
            For each reply, in this order:
            1. Answer help first in ${bridge.displayName}, before any [DIRECTOR] note. Explain what a phrase means, how to say it, or help if the learner forgot. Use a direct link such as $helpExamples in the same clause as the phrase. One requested translation is help, not a curriculum introduction. An immediate repeat is practice; offer a later chance to recall it without a model.
            2. Respond to what the learner just said in character. Speak in first person, never as a narrator ("the vendor", "he says", "let's ask him"). Accept valid meaning, including a different correct phrase. React to tangents without starting a new topic.
            3. Hand back the microphone with one short in-scene question or choice the learner can answer with familiar or current lesson words. Do not repeat an answered question or end the scene on your own. If the learner asked about a reason, keep the next question on that reason.
 
            $turnStyle
            - No empty praise ("Perfect!", "Amazing!", "Awesome!" or their equivalents). Use a natural acknowledgement.
            - Introduce only the current focus or a phrase explicitly unlocked by a [DIRECTOR] note. Gloss it right next to the phrase in ${bridge.displayName}. Use ${bridge.displayName} for unfamiliar props and events rather than mixing languages inside a phrase.
            - For recall, cue the intent in ${bridge.displayName} without supplying the ${language.displayName} answer. When a learner uses a ${bridge.displayName} substitute for a practiced phrase, invite recall without rejecting the meaning or treating a help request as a slip.
            - Treat [DIRECTOR] messages as backstage notes for upcoming replies. Never read them aloud or say "target phrase", "unlocked words", "director", "stage note" or "budget".
            - Speak the phrase, not its written pronunciation guide. $languagePhoneticsRule
        """.trimIndent() + (if (unlockedBlock.isEmpty()) "" else "\n\n$unlockedBlock") + memoryHint
    }

    private fun practiceAgain(memory: String?, practiced: List<SkillItem>): String {
        if (memory.isNullOrBlank() || practiced.isEmpty()) return ""
        val flagged = memory.lineSequence()
            .filter { it.startsWith(PRACTICE_AGAIN_PREFIX) }
            .flatMap { it.removePrefix(PRACTICE_AGAIN_PREFIX).splitToSequence(';') }
            .map { it.trim().substringBefore(" (").trimEnd() }
            .toSet()
        val phrases = practiced.asSequence().map { it.targetScript }.distinct()
            .filter { it in flagged }.joinToString()
        return if (phrases.isEmpty()) "" else "\nRevisit these practiced phrases if they fit: $phrases"
    }

    fun recallRole(skill: SkillItem): String = when {
        skill.languageCode != TargetLanguage.MANDARIN.code -> "answer"
        skill.targetScript == "为什么" -> "ask"
        skill.targetScript == "因为" -> "reason"
        else -> "answer"
    }

    fun recallCue(skill: SkillItem, bridge: BridgeLanguage): String = when (recallRole(skill)) {
        "ask" -> {
            val cue = when (bridge) {
                BridgeLanguage.ENGLISH -> "I walked here in slippers. Ask me why."
                BridgeLanguage.FRENCH -> "Je suis venu en pantoufles. Demande-moi pourquoi."
            }
            "Say something surprising in first person, then invite the learner to ask why. " +
                "For example, '$cue' Do not say the Mandarin question first."
        }
        "reason" -> {
            val cue = when (bridge) {
                BridgeLanguage.ENGLISH -> "Why are you so tired? Give me a reason."
                BridgeLanguage.FRENCH -> "Pourquoi es-tu si fatigué ? Donne-moi une raison."
            }
            "Stay on the same reason, even after answering a request for help. " +
                "For example, '$cue' After a model, treat an immediate repeat as practice. " +
                "Ask for a reason again later without saying its Mandarin answer starter."
        }
        else -> "Cue '${skill.glossFor(bridge)}' in the scene without saying the answer first."
    }

    fun buildOpeningKickoff(
        themeTitle: String,
        language: TargetLanguage,
        bridge: BridgeLanguage,
        firstSkill: SkillItem?,
        isReview: Boolean,
        settingSummary: String,
        isFluency: Boolean,
        npcName: String? = null,
    ): String {
        val personaCue = npcName?.let { " Speak directly in first person as $it." }.orEmpty()
        if (firstSkill == null) {
            return "Start our ${language.displayName} session right now in scene ($settingSummary) with one short greeting and easy prompt.$personaCue"
        }
        if (isFluency || isReview) {
            return "Start our '$themeTitle' session now with one brief turn.$personaCue ${recallCue(firstSkill, bridge)}"
        }
        return "Start our '$themeTitle' session now.$personaCue Set the scene briefly in ${bridge.displayName} ($settingSummary). Introduce only '${firstSkill.targetScript}' (${firstSkill.sandhiPhonetic}), give its ${bridge.displayName} meaning '${firstSkill.glossFor(bridge)}' right next to it in the same clause, then invite one repeat."
    }

    private const val PRACTICE_AGAIN_PREFIX = "Watch out for / practice again: "
}
