package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetTurnMatcherTest {
    private val matcher = TargetTurnMatcher(MandarinPhoneticsEngine(emptyMap()))
    private val mandarin = TargetLanguage.MANDARIN
    private val want = item("我要", "wǒ yào", "I want")
    private val oneCup = item("一杯", "yī bēi", "one cup")
    private val coffee = item("咖啡", "kāfēi", "coffee", "cafe")

    @Test
    fun `distinct nonoverlapping skills survive in one sentence in Hanzi or compact Pinyin`() {
        val items = listOf(want, oneCup, coffee)
        for (transcript in listOf("我要一杯咖啡。", "wǒyàoyìbēikāfēi", "我要 yi4bei1 咖啡")) {
            assertEquals(items, matcher.matchedItems(transcript, items, want.id, mandarin))
        }
    }

    @Test
    fun `longest occurrence wins even over an active shorter skill and repeats do not free its parts`() {
        val greeting = item("你好", "nǐ hǎo")
        val checkIn = item("你好吗", "nǐ hǎo ma")
        val items = listOf(greeting, checkIn, coffee, checkIn.copy())

        assertEquals(
            listOf(checkIn, coffee),
            matcher.matchedItems("你好吗？ nǐhǎoma。咖啡。", items, greeting.id, mandarin),
        )
        assertEquals(listOf(checkIn, greeting), matcher.matchedItems("nihaoma，nihao", items, greeting.id, mandarin))
    }

    @Test
    fun `active skill breaks only ties between overlapping spans`() {
        val greeting = item("你好", "nǐ hǎo")
        val checkIn = item("好吗", "hǎo ma")
        val items = listOf(greeting, checkIn)

        assertEquals(listOf(greeting), matcher.matchedItems("你好吗？", items, null, mandarin))
        assertEquals(listOf(checkIn), matcher.matchedItems("你好吗？", items, checkIn.id, mandarin))
        assertEquals(listOf(checkIn, greeting), matcher.matchedItems("你好，好吗？", items, checkIn.id, mandarin))
    }

    @Test
    fun `Hanzi is literal and a phrase cannot bridge punctuation or a foreign word`() {
        val medicine = item("药", "yào")
        assertEquals(listOf(want), matcher.matchedItems("我要", listOf(medicine, want), medicine.id, mandarin))
        assertFalse(matcher.matchesTarget("我！要", want, mandarin))
        assertFalse(matcher.matchesTarget("我 coffee 要", want, mandarin))
        assertTrue(matcher.matchesTarget("我 yào", want, mandarin))
    }

    @Test
    fun `Pinyin credits complete syllables and rejects substrings and foreign-word suffixes`() {
        val west = item("西", "xī")
        val xian = item("西安", "xī'ān")
        assertFalse(matcher.matchesTarget("xian", west, mandarin))
        assertFalse(matcher.matchesTarget("xian", xian, mandarin))
        assertTrue(matcher.matchesTarget("Xī’ān", xian, mandarin))
        assertTrue(matcher.matchesTarget("xi1an1", xian, mandarin))
        assertFalse(matcher.matchesTarget("woyaoxyz", want, mandarin))
    }

    @Test
    fun `quoted help is not confused with an in-language question or a code-switched order`() {
        assertTrue(matcher.isMetaOrHelpTurn("How do I say 我要? Thank you.", mandarin))
        assertTrue(matcher.isMetaOrHelpTurn("Ça veut dire quoi, « 为什么 » ?", mandarin))
        assertTrue(matcher.isMetaOrHelpTurn("« 为什么 » means what?", mandarin))
        assertTrue(matcher.isMetaOrHelpTurn("I have no clue.", mandarin))
        assertFalse(matcher.isMetaOrHelpTurn("为什么？", mandarin))
        assertFalse(matcher.isMetaOrHelpTurn("Nǐ hái hǎo ma?", mandarin))
        assertFalse(matcher.isMetaOrHelpTurn("我要 coffee?", mandarin))
    }

    @Test
    fun `a known bridge slip is attributed only to the slipped item`() {
        val items = listOf(want, coffee)
        val english = BridgeLanguage.ENGLISH
        assertEquals(coffee, matcher.detectKnownL1Slip("我要coffee", items, mandarin, english))
        assertEquals(listOf(want), matcher.matchedItems("我要coffee", items, want.id, mandarin))
        assertEquals(coffee, matcher.detectKnownL1Slip("我要 un café", items, mandarin, BridgeLanguage.FRENCH))
        assertNull(matcher.detectKnownL1Slip("我要 coffeehouse", items, mandarin, english))
        assertNull(matcher.detectKnownL1Slip("我要咖啡, coffee", items, mandarin, english))
    }

    @Test
    fun `a bridge synonym flags a slip but a Mandarin paraphrase is not a contour match`() {
        val thanks = item("谢谢", "xièxie", "thank you")
        val notSpicy = item("不辣", "bù là", "not spicy")
        val dontWant = item("不要", "bù yào", "don't want")
        assertEquals(thanks, matcher.detectKnownL1Slip("我要咖啡, thanks", listOf(thanks), mandarin, BridgeLanguage.ENGLISH))
        assertEquals(listOf(dontWant), matcher.matchedItems("不要辣。", listOf(notSpicy, dontWant), notSpicy.id, mandarin))
        assertEquals(Tier1Match.Ambiguous, matcher.evaluateTargetMatch("不要辣。", notSpicy, mandarin))
        assertFalse(matcher.isIsolatedPhraseMatch("不要辣。", dontWant, mandarin, allowDroppedSyllable = true))
    }

    @Test
    fun `one ordered dropped syllable is replayable but not contour comparable`() {
        val tired = item("我很累", "wǒ hěn lèi")
        assertEquals(Tier1Match.Exact, matcher.evaluateTargetMatch("我很累。", tired, mandarin))
        for (transcript in listOf("我累。", "wǒlèi", "我 lei4")) {
            assertEquals(Tier1Match.PartialOmission("很"), matcher.evaluateTargetMatch(transcript, tired, mandarin))
            assertTrue(matcher.isIsolatedPhraseMatch(transcript, tired, mandarin, allowDroppedSyllable = true))
            assertFalse(matcher.isIsolatedPhraseMatch(transcript, tired, mandarin))
        }
        assertEquals(
            Tier1Match.PartialOmission("看"),
            matcher.evaluateTargetMatch("看我", item("看看我", "kànkan wǒ"), mandarin),
        )
        assertEquals(Tier1Match.PartialOmission("很"), matcher.evaluateTargetMatch("我累。咖啡。", tired, mandarin))
        assertFalse(matcher.isIsolatedPhraseMatch("我累。咖啡。", tired, mandarin, allowDroppedSyllable = true))
        for (transcript in listOf("累我", "我多累", "我，累", "我", "我累咖啡")) {
            assertEquals(Tier1Match.Ambiguous, matcher.evaluateTargetMatch(transcript, tired, mandarin))
        }
    }

    @Test
    fun `Japanese kana and romaji and Spanish accented words keep matching`() {
        val japanese = TargetLanguage.JAPANESE
        val spanish = TargetLanguage.SPANISH
        val price = item("いくらですか", "ikura desu ka", language = japanese)
        val latte = item("un café", "un café", language = spanish)
        val milk = item("con leche", "con leche", language = spanish)

        assertTrue(matcher.isIsolatedPhraseMatch("いくらですか？", price, japanese))
        assertTrue(matcher.isIsolatedPhraseMatch("IKURADESUKA?", price, japanese))
        assertTrue(matcher.matchesTarget("ikura desu ka?", price, japanese))
        assertFalse(matcher.isMetaOrHelpTurn("いくらですか？", japanese))
        assertEquals(listOf(latte, milk), matcher.matchedItems("Un café, con leche.", listOf(latte, milk), null, spanish))
        assertFalse(matcher.isMetaOrHelpTurn("¿Cuánto es?", spanish))

        // Japanese Kanji variants and ASCII Romaji without macrons.
        val hot = item("あつい", "atsui", language = japanese)
        val cold = item("つめたい", "tsumetai", language = japanese)
        val coffee = item("コーヒー", "kōhī", language = japanese)
        val thanks = item("ありがとう", "arigatō", language = japanese)
        val excuse = item("すみません", "sumimasen", glossEn = "excuse me / sorry", language = japanese)
        assertTrue(matcher.matchesTarget("熱いコーヒー下さい", hot, japanese))
        assertTrue(matcher.matchesTarget("冷たいお茶", cold, japanese))
        assertTrue(matcher.matchesTarget("koohii kudasai", coffee, japanese))
        assertTrue(matcher.matchesTarget("arigatou", thanks, japanese))
        assertEquals(excuse, matcher.detectKnownL1Slip("Excuse me, one coffee", listOf(excuse), japanese, BridgeLanguage.ENGLISH))

        // Spanish unaccented ASR output.
        val howMuch = item("¿Cuánto es?", "¿Cuánto es?", language = spanish)
        assertTrue(matcher.matchesTarget("un cafe por favor", latte, spanish))
        assertTrue(matcher.matchesTarget("Cuanto es?", howMuch, spanish))
    }

    private fun item(
        script: String,
        reading: String,
        glossEn: String = "",
        glossFr: String = "",
        language: TargetLanguage = mandarin,
    ): SkillItem = SkillItem(
        id = "${language.code}:$script",
        languageCode = language.code,
        targetScript = script,
        phonetic = reading,
        sandhiPhonetic = reading,
        glossEn = glossEn,
        glossFr = glossFr,
        partOfSpeech = PartOfSpeech.FRAME,
        themeId = "test",
        spokenDurationMs = 900,
    )
}
