package com.lix.app.pedagogy

import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TaperingStage
import com.lix.app.domain.model.TargetLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DirectorPromptBuilderTest {
    private val language = TargetLanguage.MANDARIN
    private val skills = StarterCurriculum.seedItems().filter { it.languageCode == language.code }
    private val subway = AssetEpisodeCatalog.parseEpisodesJson(File("src/main/assets/episodes/zh-CN.json").readText())
        .single { it.id == "zh_ep03_subway_checkin" }
    private val why = skill("为什么")
    private val because = skill("因为")
    private val tired = skill("我很累")

    @Test
    fun `subway prompt withholds locked prop and memory vocabulary even when memory calls it known`() {
        val coffee = skill("咖啡").copy(masteryStage = MasteryStage.LEARNING)
        val memory = LearnerMemory(
            languageCode = language.code,
            knownPhrases = listOf(why.targetScript, because.phonetic),
            strugglePoints = listOf("${coffee.targetScript} (${coffee.phonetic})", because.targetScript),
            nextTopic = "Use ${because.targetScript} in a longer sentence",
        )
        val prompt = actor(BridgeLanguage.FRENCH, reviews = listOf(coffee), new = listOf(tired), memory = memory)

        assertTrue(prompt.contains("Wei"))
        assertTrue(prompt.contains("Sortie metro"))
        assertTrue(prompt.contains(coffee.targetScript))
        assertTrue(prompt.contains(tired.targetScript))
        assertFalse(prompt.contains("地铁站"))
        for (locked in listOf(why, because)) {
            assertFalse(prompt.contains(locked.targetScript))
            assertFalse(prompt.contains(locked.phonetic))
        }
        assertFalse(actor(BridgeLanguage.FRENCH, memory = memory).contains(coffee.targetScript))
    }

    @Test
    fun `why opens an answer-free question while because opens an answer-free reason`() {
        assertEquals("ask", DirectorPromptBuilder.recallRole(why))
        assertEquals("reason", DirectorPromptBuilder.recallRole(because))
        assertEquals("answer", DirectorPromptBuilder.recallRole(tired))

        for (bridge in BridgeLanguage.entries) {
            for (review in listOf(why, because, tired)) {
                val cue = DirectorPromptBuilder.recallCue(review, bridge)
                val kickoff = opening(review, bridge, isReview = true)
                assertFalse(cue.contains(review.targetScript))
                assertFalse(cue.contains(review.sandhiPhonetic))
                assertFalse(kickoff.contains(review.targetScript))
                assertFalse(kickoff.contains(review.sandhiPhonetic))
            }
        }
        assertTrue(opening(why, BridgeLanguage.FRENCH, isReview = true).contains("pourquoi"))
        assertTrue(opening(because, BridgeLanguage.FRENCH, isReview = true).contains("raison"))
        assertTrue(opening(why, BridgeLanguage.FRENCH, isReview = false).contains(why.targetScript))
    }

    @Test
    fun `the first instruction for a help request uses the selected bridge before scene work`() {
        for (bridge in BridgeLanguage.entries) {
            val prompt = actor(bridge)
            val help = prompt.indexOf("help first", ignoreCase = true)
            val persona = prompt.indexOf("first person")
            val handoff = prompt.indexOf("short in-scene question")

            assertTrue(help >= 0 && help < persona && persona < handoff)
            assertTrue(prompt.substring(help, persona).contains(bridge.displayName))
        }
    }

    private fun skill(script: String): SkillItem = skills.single { it.targetScript == script }

    private fun actor(
        bridge: BridgeLanguage,
        reviews: List<SkillItem> = emptyList(),
        new: List<SkillItem> = emptyList(),
        memory: LearnerMemory? = null,
    ) = DirectorPromptBuilder.buildActorSystemInstruction(
        language = language,
        bridge = bridge,
        themeTitle = subway.title,
        settingSummary = subway.settingSummary,
        tapering = TaperingStage.STAGE_0_ZERO_BASE,
        isFluency = false,
        reviews = reviews,
        initiallyUnlockedNew = new,
        fallbackMemoryBlock = memory?.formatForPrompt(),
        episode = subway,
    )

    private fun opening(skill: SkillItem, bridge: BridgeLanguage, isReview: Boolean) =
        DirectorPromptBuilder.buildOpeningKickoff(
            themeTitle = subway.title,
            language = language,
            bridge = bridge,
            firstSkill = skill,
            isReview = isReview,
            settingSummary = subway.settingSummary,
            isFluency = false,
            npcName = subway.npcName,
        )
}
