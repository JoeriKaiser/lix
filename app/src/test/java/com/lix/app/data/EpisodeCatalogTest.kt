package com.lix.app.data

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
        for (item in StarterCurriculum.seedItems()) {
            val theme = themesById[item.themeId]
            assertNotNull("Missing StarterCurriculum theme '${item.themeId}' for skill '${item.id}'", theme)
            assertEquals(item.languageCode, theme!!.languageCode)
        }
    }
}
