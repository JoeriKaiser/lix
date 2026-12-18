package com.lix.app.data

import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EpisodeCatalogTest {

    @Test
    fun `all 14 bundled survival episodes parse cleanly and reference valid seed skill items`() {
        val seedById = StarterCurriculum.seedItems().associateBy { it.id }

        val expectations = mapOf(
            "zh-CN" to 10,
            "ja-JP" to 2,
            "es-ES" to 2,
        )

        var totalEpisodes = 0
        for ((langCode, expectedCount) in expectations) {
            val file = File("src/main/assets/episodes/$langCode.json")
            assertTrue("Missing episode asset: ${file.absolutePath}", file.exists())
            val episodes = AssetEpisodeCatalog.parseEpisodesJson(file.readText())
            assertEquals("Unexpected episode count for $langCode", expectedCount, episodes.size)
            totalEpisodes += episodes.size

            episodes.forEach { ep ->
                assertEquals(langCode, ep.languageCode)
                assertTrue("Episode ${ep.id} needs >= 3 target items", ep.targetItemIds.size >= 3)
                assertTrue("Episode ${ep.id} needs prop items", ep.prop.items.isNotEmpty())

                ep.targetItemIds.forEach { itemId ->
                    val skill = seedById[itemId]
                    assertNotNull("Episode ${ep.id} references missing seed skill '$itemId'", skill)
                    assertTrue(
                        "Skill $itemId exceeds 2000ms spoken budget (${skill!!.spokenDurationMs}ms)",
                        skill.spokenDurationMs <= 2_000,
                    )
                }

                ep.frictionEvent?.propMutation?.let { mutation ->
                    assertTrue(
                        "Friction mutation in ${ep.id} targets unknown prop item '${mutation.itemId}'",
                        ep.prop.items.any { it.id == mutation.itemId },
                    )
                }
            }
        }
        assertEquals(14, totalEpisodes)
    }

    @Test
    fun `every seed skill themeId resolves to a StarterCurriculum theme in the same language`() {
        val themesById = StarterCurriculum.THEMES.associateBy { it.id }
        val seenIds = mutableSetOf<String>()
        for (item in StarterCurriculum.seedItems()) {
            assertTrue("Duplicate seed skill ID: '${item.id}'", seenIds.add(item.id))
            assertTrue("Blank targetScript on skill '${item.id}'", item.targetScript.isNotBlank())
            assertTrue("Blank glossEn on skill '${item.id}'", item.glossEn.isNotBlank())
            assertTrue("Blank glossFr on skill '${item.id}'", item.glossFr.isNotBlank())
            val theme = themesById[item.themeId]
            assertNotNull("Missing StarterCurriculum theme '${item.themeId}' for skill '${item.id}'", theme)
            assertEquals(item.languageCode, theme!!.languageCode)
        }
    }

    @Test
    fun `every Mandarin starter skill aligns with the offline lexicon and valid Pinyin`() {
        val lexiconFile = File("src/main/assets/lexicon/mandarin_pinyin.tsv")
        assertTrue("Missing Mandarin lexicon asset: ${lexiconFile.absolutePath}", lexiconFile.exists())
        val phonetics = lexiconFile.bufferedReader().use { MandarinPhoneticsEngine.fromReader(it) }

        val mandarinSkills = StarterCurriculum.seedItems()
            .filter { it.languageCode == TargetLanguage.MANDARIN.code }
        assertTrue("Expected Mandarin starter skills", mandarinSkills.isNotEmpty())

        val failures = mutableListOf<String>()
        for (skill in mandarinSkills) {
            val hanzi = phonetics.extractHanziOnly(skill.targetScript)
            if (hanzi.isEmpty()) {
                failures.add("${skill.id}: targetScript '${skill.targetScript}' has no Hanzi")
                continue
            }
            if (!phonetics.isPinyinText(skill.phonetic)) {
                failures.add("${skill.id}: phonetic '${skill.phonetic}' does not syllabify as valid Pinyin")
            }
            if (!phonetics.isPinyinText(skill.sandhiPhonetic)) {
                failures.add("${skill.id}: sandhiPhonetic '${skill.sandhiPhonetic}' does not syllabify as valid Pinyin")
            }
            val reading = phonetics.matchingReading(hanzi, skill.phonetic)
            if (reading.size != hanzi.length) {
                failures.add("${skill.id}: Hanzi '$hanzi' (${hanzi.length} chars) did not align with '${skill.phonetic}' (got $reading)")
            }
        }

        assertTrue(
            "Mandarin starter curriculum <-> lexicon mismatches:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun `episode IDs are unique and every prop item has non-blank script and glosses`() {
        val seenEpisodeIds = mutableSetOf<String>()
        for (langCode in listOf("zh-CN", "ja-JP", "es-ES")) {
            val episodes = AssetEpisodeCatalog.parseEpisodesJson(
                File("src/main/assets/episodes/$langCode.json").readText(),
            )
            for (ep in episodes) {
                assertTrue("Duplicate episode ID: '${ep.id}'", seenEpisodeIds.add(ep.id))
                val seenPropIds = mutableSetOf<String>()
                for (propItem in ep.prop.items) {
                    assertTrue("Duplicate prop item ID '${propItem.id}' in ${ep.id}", seenPropIds.add(propItem.id))
                    assertTrue("Blank script on prop item '${propItem.id}' in ${ep.id}", propItem.script.isNotBlank())
                    assertTrue("Blank glossEn on prop item '${propItem.id}' in ${ep.id}", propItem.glossEn.isNotBlank())
                }
            }
        }
    }
}
