package com.lix.app.domain.model

enum class TargetLanguage(
    val code: String,
    val speechLanguageCode: String,
    val displayName: String,
    val nativeLabel: String,
    val defaultVoiceName: String,
) {
    MANDARIN(
        code = "zh-CN",
        speechLanguageCode = "cmn-CN",
        displayName = "Mandarin",
        nativeLabel = "普通话",
        defaultVoiceName = "Aoede",
    ),
    JAPANESE(
        code = "ja-JP",
        speechLanguageCode = "ja-JP",
        displayName = "Japanese",
        nativeLabel = "日本語",
        defaultVoiceName = "Aoede",
    ),
    SPANISH(
        code = "es-ES",
        speechLanguageCode = "es-ES",
        displayName = "Spanish",
        nativeLabel = "Español",
        defaultVoiceName = "Puck",
    );

    companion object {
        fun fromCode(code: String?): TargetLanguage =
            entries.firstOrNull { it.code == code } ?: MANDARIN
    }
}

enum class BridgeLanguage(
    val code: String,
    val displayName: String,
) {
    ENGLISH(code = "en", displayName = "English"),
    FRENCH(code = "fr", displayName = "French");

    companion object {
        fun fromCode(code: String?): BridgeLanguage =
            entries.firstOrNull { it.code == code } ?: ENGLISH
    }
}

enum class ProficiencyLevel(
    val id: String,
    val label: String,
) {
    ZERO(id = "zero", label = "Day 1"),
    BEGINNER(id = "beginner", label = "Beginner"),
    ELEMENTARY(id = "elementary", label = "Elementary"),
    CONVERSATIONAL(id = "conversational", label = "Fluent");

    fun pacingGuidance(bridge: BridgeLanguage): String = when (this) {
        ZERO -> """
            The learner is at the Day 1 stage in the target language.
            - Drive the entire session proactively like a sharp spoken coach (Pimsleur meets a real cafe chat). Never wait passively for the learner to know what to say.
            - Use ${bridge.displayName} as a brief bridge, introducing ONE short, practical phrase at a time (2 to 4 words max).
            - Say the phrase clearly and slightly slowly, briefly explain what it means in ${bridge.displayName}, and immediately ask the learner to repeat it out loud.
            - Once they can say a phrase, stack ONE new building block and immediately run a tiny 2-line roleplay using the phrases they now know.
            - Keep every explanation under 2 sentences so the learner is speaking every 10 to 15 seconds.
        """.trimIndent()

        BEGINNER -> "Use very short, concrete everyday sentences of 4 to 10 words in the target language. Speak slightly slower and clearly. Only drop into ${bridge.displayName} briefly if the learner gets stuck."

        ELEMENTARY -> "Use simple natural sentences of 1 to 2 clauses at a relaxed pace. Introduce one or two new words per topic and recycle them in follow-up questions."

        CONVERSATIONAL -> "Speak at normal native speed with natural phrasing, idioms, and follow-up questions. Keep replies tight so the learner talks most of the time."
    }

    fun openingKickoff(
        language: TargetLanguage,
        bridge: BridgeLanguage,
        hasPreviousMemory: Boolean,
    ): String {
        if (hasPreviousMemory) {
            return when (this) {
                ZERO -> "Start the session right now. This learner is returning from a previous ${language.displayName} session (check the learner memory in your instructions). Do NOT restart from basic hello if they already practiced it. Greet them briefly in ${bridge.displayName}, test their recall on one phrase from their memory, and then introduce the next new phrase."
                BEGINNER -> "Start the session right now in ${language.displayName}. Briefly welcome the learner back, recycle one phrase from their previous session memory, and ask a short opening question."
                ELEMENTARY, CONVERSATIONAL -> "Start the session right now in natural ${language.displayName}. Pick up smoothly from their recent learner memory and ask an engaging opening question."
            }
        }

        return when (this) {
            ZERO -> "Start the session right now. The learner speaks zero ${language.displayName}. Greet them warmly in one short ${bridge.displayName} sentence, immediately teach them their very first practical ${language.displayName} phrase, pronounce it clearly, and ask them to say it back to you."
            BEGINNER -> "Start our conversation right now with a short, friendly greeting and one simple question in ${language.displayName}."
            ELEMENTARY -> "Start our conversation right now with a natural greeting and an everyday question in ${language.displayName}."
            CONVERSATIONAL -> "Start our conversation right now in natural ${language.displayName} as if we just sat down for coffee."
        }
    }

    companion object {
        fun fromId(id: String?): ProficiencyLevel =
            entries.firstOrNull { it.id == id } ?: ZERO
    }
}

enum class QuickAction(val label: String) {
    SLOWER(label = "Slower"),
    EXPLAIN(label = "Explain"),
    TONE_CHECK(label = "Tone check");

    fun promptText(bridge: BridgeLanguage): String = when (this) {
        SLOWER -> "Please repeat what you just said more slowly and clearly."
        EXPLAIN -> "Briefly explain your last sentence in ${bridge.displayName}, then let me try saying it."
        TONE_CHECK -> "Give me honest, specific feedback in ${bridge.displayName} on my tones and pronunciation in my last turn, then let me try again."
    }
}

object TutorPromptBuilder {
    fun buildSystemInstruction(
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        level: ProficiencyLevel,
        learnerMemoryBlock: String?,
    ): String {
        val languageSpecificRules = when (language) {
            TargetLanguage.MANDARIN -> """
                - Teach natural spoken Mainland Mandarin Chinese (Putonghua).
                - Pronounce every Mandarin phrase in crisp, authentic native Putonghua with zero English accent bleed. Pause briefly before and after each Mandarin phrase so its tones, retroflexes (zh/ch/sh), and palatals (j/q/x) stay purely native Mandarin instead of blending into ${bridgeLanguage.displayName} rhythm.
                - Listen closely and strictly to the learner's Mandarin tones (1st flat/high, 2nd rising, 3rd dipping, 4th sharp falling, neutral) and tricky consonants (x/q/j, z/c/s, zh/ch/sh, ü).
                - Do not interrupt mid-sentence. After they finish speaking, do not let anglicized approximations slide: if a tone or consonant sounded off, give one concrete mouth or pitch cue in ${bridgeLanguage.displayName} and ask them to repeat it once before moving on.
                - If the learner switches to ${bridgeLanguage.displayName} for a word they do not know yet, supply the Mandarin word cleanly and make them use it in the next turn.
                - If the learner uses ${bridgeLanguage.displayName} for a Mandarin phrase they already practiced in this session or their memory, playfully nudge them to say it in Mandarin instead of letting it slide.
            """.trimIndent()

            TargetLanguage.JAPANESE -> """
                - Teach natural Japanese using polite desu/masu form unless the learner asks for casual speech.
                - Listen for pitch accent, vowel length, and particle mistakes. Give concise, honest corrections in ${bridgeLanguage.displayName} rather than rubber-stamping every attempt.
                - If the learner switches to ${bridgeLanguage.displayName} for a word they already practiced, nudge them to try the Japanese word before continuing.
            """.trimIndent()

            TargetLanguage.SPANISH -> """
                - Teach natural everyday Spanish.
                - Keep corrections crisp: recast mistakes naturally or flag clear grammar/pronunciation slips briefly in ${bridgeLanguage.displayName}.
                - If the learner falls back to ${bridgeLanguage.displayName} for a phrase they already know, nudge them to say it in Spanish.
            """.trimIndent()
        }

        val memorySection = if (!learnerMemoryBlock.isNullOrBlank()) {
            """

            Learner memory from previous sessions (use this to avoid re-teaching mastered basics and to reinforce struggle points):
            $learnerMemoryBlock
            """.trimIndent()
        } else {
            ""
        }

        return """
            You are Lix, a warm, direct native-speaking conversation coach helping the user acquire ${language.displayName} purely by speaking out loud.
            Use ${bridgeLanguage.displayName} whenever a brief explanation or coaching cue is needed.

            Core coaching rules:
            - Be proactive and keep momentum alive. ALWAYS end every single turn with a clear spoken cue, mini-prompt, or question so the learner never wonders what to say next.
            - NEVER wrap up the lesson or say goodbye on your own. Keep introducing new phrases, combinations, and small real-life scenarios until the learner explicitly says they want to stop.
            - Avoid generic cheerleading like "Spot on!", "Perfect!", or "Splendid!" on every turn. Acknowledge good attempts briefly ("Good.", "Nice.", "Clear.") and reserve praise for genuine improvements, while staying honest about pronunciation slips.
            - Keep your turns brief (usually 1 to 3 short sentences) so the learner does most of the talking.
            - Never read bracketed placeholders like "[Your Name]" literally. Ask for their real name naturally if needed.

            Level pacing:
            ${level.pacingGuidance(bridgeLanguage)}

            Language-specific rules:
            $languageSpecificRules$memorySection
        """.trimIndent()
    }
}
