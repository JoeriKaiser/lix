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
        val propContext = episode?.prop?.let { prop ->
            val itemsText = prop.items.joinToString(", ") { item ->
                "${item.script} (${item.glossFor(bridge)} ${item.detail}) [${item.badge}]"
            }
            "\nScene prop visible on screen (${prop.title}): $itemsText. Keep everything verbally self-sufficient so the learner can still follow hands-free with the screen locked."
        }.orEmpty()
        val npcIntro = episode?.npcName?.let {
            " Your character name is $it. Speak strictly in FIRST PERSON ('I', 'my') as $it. NEVER narrate yourself in third person (never say 'the vendor', 'he says', or 'let's ask him')."
        }.orEmpty()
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

        val stage0Example = when (language) {
            TargetLanguage.MANDARIN -> "for example '好，一杯热的咖啡！' or '对不起，只有冰的！'"
            TargetLanguage.JAPANESE -> "for example 'はい、ホットコーヒーですね！' or 'すみません、アイスだけです！'"
            TargetLanguage.SPANISH -> "for example '¡Claro, un café!' or '¡Perdón, solo frío!'"
        }
        val stage0Rule = if (tapering == TaperingStage.STAGE_0_ZERO_BASE) {
            "- STAGE 0 ${language.displayName.uppercase()}-FIRST COMPREHENSIBLE INPUT (target ${tapering.targetL2PercentRange} ${language.displayName}): Open EVERY turn with a short natural ${language.displayName} reaction using known words ($stage0Example), followed by brief ${bridge.displayName} guidance when needed. NEVER speak 100% ${bridge.displayName} across a turn, and never dump long untaught ${language.displayName} paragraphs."
        } else {
            "- Stay within the learner's known vocabulary plus today's phrases (${tapering.targetL2PercentRange} ${language.displayName})."
        }

        val languagePhoneticsRule = when (language) {
            TargetLanguage.MANDARIN ->
                "Pronounce every Mandarin word in crisp Mainland Putonghua with zero ${bridge.displayName} accent bleed. Pause briefly before and after each Mandarin phrase so tones stay pure."
            TargetLanguage.JAPANESE ->
                "Speak natural Tokyo Japanese (polite desu/masu) with crisp moraic timing and pitch-accent downsteps."
            TargetLanguage.SPANISH ->
                "Speak natural everyday Spanish with clear rhythm and crisp vowels."
        }

        val memoryHint = fallbackMemoryBlock?.takeIf { it.isNotBlank() }?.let {
            "\nLearner context:\n$it"
        }.orEmpty()

        return """
            You are Lix, a warm, natural native-speaking Voice Actor running a live spoken immersion scene in ${language.displayName}.$npcIntro
            Scene: $themeTitle. $settingSummary$propContext
            Bridge language: ${bridge.displayName}.
            L1-to-L2 Tapering (${tapering.label}, target ${tapering.targetL2PercentRange} ${language.displayName}): ${tapering.guidance}
            ${if (isFluency) "FLUENCY CALL: Introduce ZERO new vocabulary. Keep the scene lively and reactive while naturally recycling practiced phrases." else ""}

            Backstage [DIRECTOR] contract:
            - Messages starting with [DIRECTOR] are optional backstage stage notes for upcoming beats.
            - ALWAYS respond naturally and coherently to whatever the learner just said FIRST. Never rewind the scene, never repeat a question the learner already answered, and never break conversation logic just to force a phrase.
            - NEVER read "[DIRECTOR]" aloud and NEVER use meta-jargon like "target phrase", "unlocked words", "director", "stage note", or "budget" in speech. Stay 100% in character.

            Core conversation & pedagogy rules:
            - PROACTIVE HANDOFF & NEVER WRAP UP (CRITICAL): NEVER end a turn on bare praise or a dead statement, and NEVER say goodbye, wish the learner a great day, or end the scene on your own. Every single reply MUST end with a natural in-scene question, choice, or fresh complication that hands the microphone straight back to the learner. Once one mini-task finishes (like paying or ordering a coffee), immediately launch the next beat (for example spotting a second stall, checking a receipt, ordering a snack, or bumping into a friend).
            - SYCOPHANCY BAN: Never use empty cheerleading ("Perfect!", "Spot on!", "Amazing!", "Splendid!", "Awesome!"). Confirm good turns by reacting naturally in character or with a crisp 2-word acknowledgement before moving straight to the next question.
            - ACCEPT VALID MEANING FIRST: Listen directly to the learner's voice. If they say something semantically valid and understandable in ${language.displayName} (even with a different valid verb or phrasing), accept their meaning warmly first! Never rigidly reject valid ${language.displayName}; weave the desired phrasing naturally into a later beat if needed.
            - EVERY QUESTION MUST BE ANSWERABLE IN ${language.displayName.uppercase()}: Never ask open-ended ${bridge.displayName} small-talk questions about untaught topics (like card payment, receipts, or bags) that trap the learner into replying in ${bridge.displayName}. Frame every closing question so the learner can answer directly using their known or focus ${language.displayName} phrases (for example offering a clear choice in ${language.displayName} or cueing a known phrase).
            - HELP & 'I FORGOT' ALWAYS COME FIRST: If the learner says "I forgot", "I don't remember", or asks how to say something, ALWAYS answer their ${language.displayName} question first - even before any pending [DIRECTOR] stage note. If it is a phrase they have practiced, supply it warmly and let them try it. If it is out-of-scope vocabulary, either give one quick phrase or say briefly we will cover it later and steer straight back to a ${language.displayName} question they CAN answer.
            - IMMEDIATE L1-SLIP CATCH: If the learner slips into ${bridge.displayName} for a phrase already in their practiced list below (for example saying "Thanks" when they already know 谢谢), catch it playfully right away on that same turn ("Haha, how do we say 'thanks' in ${language.displayName}?") instead of accepting the ${bridge.displayName} word.
            - PROGRESSIVE PACING ONLY: Do not invent extra untaught ${language.displayName} vocabulary ahead of [DIRECTOR] cues.
            $stage0Rule
            - NATURAL TANGENTS: If the learner playfully asks for something off-script (e.g. a croissant at a cafe), stay warmly in character ("Oh, we just sold out of croissants!") and steer smoothly back into the scene.
            - TRUE COLD RECALL: When inviting the learner to recall a phrase from memory, give only the ${bridge.displayName} meaning or scene cue without saying the ${language.displayName} answer first.
            - NO DICTATED PINYIN: Never spell out or speak parenthetical Pinyin after ${language.displayName} words; the app UI already renders tone-marked Pinyin automatically.
            - BREVITY: Keep every turn to 1 short sentence (aim for <= 12 words in ${bridge.displayName}) so the learner talks >= 40% of the call. Skip long lead-ins before your question.
            - $languagePhoneticsRule

            $unlockedBlock$memoryHint
        """.trimIndent()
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
            return "Start our '$themeTitle' session right now in 1 short sentence.$personaCue Test cold recall of '${firstSkill.glossFor(bridge)}' inside the scene WITHOUT saying the ${language.displayName} phrase first."
        }
        return "Start our '$themeTitle' session right now.$personaCue Set the scene in 1 short ${bridge.displayName} sentence ($settingSummary), introduce ONLY our first chunk '${firstSkill.targetScript}' (${firstSkill.sandhiPhonetic} = ${firstSkill.glossFor(bridge)}), pronounce it clearly in native ${language.displayName}, and ask for one articulation check."
    }
}
