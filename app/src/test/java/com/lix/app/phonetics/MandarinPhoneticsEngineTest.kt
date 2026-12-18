package com.lix.app.phonetics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MandarinPhoneticsEngineTest {

    private fun loadRealEngine(): MandarinPhoneticsEngine {
        val tsv = File("src/main/assets/lexicon/mandarin_pinyin.tsv")
        assertTrue("Expected bundled lexicon at ${tsv.absolutePath}", tsv.exists())
        return tsv.bufferedReader().use { MandarinPhoneticsEngine.fromReader(it) }
    }

    @Test
    fun `applies 3+3, bu, and yi sandhi plus half-third and Bassetti warnings accurately`() {
        val engine = loadRealEngine()

        // 你好 -> ní hǎo (T3 + T3 -> T2 + T3)
        val nihao = engine.annotate("你好").single() as AnnotatedSegment.MandarinRun
        assertEquals("ní hǎo", nihao.surfacePinyin)
        assertEquals(3, nihao.syllables[0].baseTone)
        assertEquals(2, nihao.syllables[0].surfaceTone)

        // 不客气 -> bú kè qi (不 before T4 -> T2)
        val bukeqi = engine.annotate("不客气").single() as AnnotatedSegment.MandarinRun
        assertEquals("bú", bukeqi.syllables[0].surfacePinyin)
        assertEquals(2, bukeqi.syllables[0].surfaceTone)

        // 一杯 -> yì bēi (一 before T1 -> T4)
        val yibei = engine.annotate("一杯").single() as AnnotatedSegment.MandarinRun
        assertEquals("yì", yibei.syllables[0].surfacePinyin)
        assertEquals(4, yibei.syllables[0].surfaceTone)

        // 对不起 -> Bassetti -ui omitted vowel warning on duì
        val duibuqi = engine.annotate("对不起").single() as AnnotatedSegment.MandarinRun
        assertTrue(duibuqi.warnings.any { it.contains("u-e-i") })
    }

    @Test
    fun `resolves word-level polyphones like hai vs huan and mixed English-Mandarin text`() {
        val engine = loadRealEngine()

        val areYouOk = engine.annotate("Ask: 你还好吗?").filterIsInstance<AnnotatedSegment.MandarinRun>().single()
        assertEquals("hái", areYouOk.syllables[1].surfacePinyin)
        assertTrue("Non-final T3 nǐ before T2 hái should be half-third", areYouOk.syllables[0].isHalfThird)

        val repay = engine.annotate("还钱").single() as AnnotatedSegment.MandarinRun
        assertEquals("huán", repay.syllables[0].surfacePinyin)

        val tired = engine.annotate("因为我累了").single() as AnnotatedSegment.MandarinRun
        assertEquals("lèi", tired.syllables[3].surfacePinyin)
        assertNotNull(tired.syllables[4].surfacePinyin)
        assertFalse(tired.syllables[4].isHalfThird)
    }

    @Test
    fun `matching units normalize marked or numbered Pinyin without losing clause boundaries`() {
        val engine = MandarinPhoneticsEngine(emptyMap())

        assertEquals(
            listOf("ni", "hao", "", "xi", "an", "lü", "lü", "lü", "", "我", "yao", "coffee"),
            engine.matchingUnits("NI\u030cHǍO，xi1an1 lǜ lv4 lu:4。我 yào coffee!"),
        )
        assertEquals(listOf("xi", "an"), engine.matchingUnits("Xī’ān"))
        assertEquals(listOf("xian"), engine.matchingUnits("xiān"))
        assertEquals(listOf("我", "", "要"), engine.matchingUnits("我。要"))
    }

    @Test
    fun `matching readings keep the written polyphone and the complete syllables`() {
        val engine = MandarinPhoneticsEngine(mapOf("还" to "huan2", "好" to "hao3"))

        assertEquals(listOf("hai", "hao"), engine.matchingReading("还好", "háihǎo"))
        assertEquals(listOf("ka", "fei"), engine.matchingReading("咖啡", "kāfēi"))
        assertTrue(engine.matchingReading("咖啡", "coffeekafei").isEmpty())
    }

    @Test
    fun `prefers conversational polyphones and attaches punctuation to word-level chunks`() {
        val engine = loadRealEngine()

        // Frequency-ranked CC-CEDICT fixes: 正好 -> zhèng hǎo (Tone 4, not lunar zhēng)
        val zhenghao = engine.annotate("正好").single() as AnnotatedSegment.MandarinRun
        assertEquals("zhèng hǎo", zhenghao.surfacePinyin)
        assertEquals(4, zhenghao.syllables[0].surfaceTone)

        val shaodeng = engine.annotate("稍等").single() as AnnotatedSegment.MandarinRun
        assertEquals("shāo děng", shaodeng.surfacePinyin)

        // Word-level segmentation with attached sentence-final punctuation
        val sentence = engine.annotate("记得用不要回答。").single() as AnnotatedSegment.MandarinRun
        assertTrue("Expected multi-word segmentation, got ${sentence.words}", sentence.words.size >= 3)
        assertEquals("回答", sentence.words.last().hanzi)
        assertEquals("。", sentence.words.last().trailingPunctuation)

        // Mixed English-Mandarin attaches punctuation to preceding Hanzi so PlainText has no leading orphan marks
        val mixed = engine.annotate("明白。 So, do you want 热的?")
        val runs = mixed.filterIsInstance<AnnotatedSegment.MandarinRun>()
        val plains = mixed.filterIsInstance<AnnotatedSegment.PlainText>()
        assertEquals(2, runs.size)
        assertEquals("明白", runs[0].words.last().hanzi)
        assertEquals("。", runs[0].words.last().trailingPunctuation)
        assertEquals("热的", runs[1].words.last().hanzi)
        assertEquals("?", runs[1].words.last().trailingPunctuation)
        assertEquals(1, plains.size)
        assertFalse("PlainText should not begin with orphaned punctuation", plains[0].text.startsWith("。"))

        // UI sanitizer strips quotes around Hanzi and redundant parenthetical Pinyin while keeping English quotes
        assertEquals(
            "Not both! To say you \"don't want\" iced, use 不要.",
            com.lix.app.ui.sanitizeMandarinDisplayText("Not both! To say you \"don't want\" iced, use \"不要\" (bú yào)."),
        )
        assertEquals(
            "Now tell me, do you want it 热的, meaning hot, or 冰的, meaning iced?",
            com.lix.app.ui.sanitizeMandarinDisplayText("Now tell me, do you want it \"热的\" (rè de), meaning hot, or \"冰的\" (bīng de), meaning iced?"),
        )
    }

    @Test
    fun `handles yi sandhi before neutral ge, keeps literal ordinals, and segments starter words and polyphones`() {
        val engine = loadRealEngine()

        val yige = engine.annotate("一个").single() as AnnotatedSegment.MandarinRun
        assertEquals("yí ge", yige.surfacePinyin)
        assertEquals(2, yige.syllables[0].surfaceTone)

        val firstDay = engine.annotate("第一天").single() as AnnotatedSegment.MandarinRun
        assertEquals("dì yī tiān", firstDay.surfacePinyin)
        assertEquals(1, firstDay.syllables[1].surfaceTone)

        val monday = engine.annotate("星期一见").single() as AnnotatedSegment.MandarinRun
        assertEquals(1, monday.syllables[2].surfaceTone)

        val music = engine.annotate("音乐").single() as AnnotatedSegment.MandarinRun
        assertEquals("yīn yuè", music.surfacePinyin)

        val bank = engine.annotate("银行").single() as AnnotatedSegment.MandarinRun
        assertEquals("yín háng", bank.surfacePinyin)

        for (word in listOf("面条", "发票", "袋子", "扫码", "房间", "头疼", "冷的")) {
            val run = engine.annotate(word).single() as AnnotatedSegment.MandarinRun
            assertEquals("Expected $word to stay a single segmented word", 1, run.words.size)
        }
    }
}
