package com.lix.app.data

import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.SkillItem
import com.lix.app.pedagogy.SpokenFsrsScheduler

/**
 * Curated thematic combinatorial starter chunks (strictly avoiding taxonomic sets per Tinkham 1997).
 * Every chunk is <= 2.0 seconds spoken and combines across real-world micro-scenes.
 */
object StarterCurriculum {

    data class ThemeDefinition(
        val id: String,
        val languageCode: String,
        val title: String,
        val settingSummary: String,
    )

    val THEMES: List<ThemeDefinition> = listOf(
        ThemeDefinition(
            id = "zh_cafe",
            languageCode = "zh-CN",
            title = "Beijing Cafe Counter",
            settingSummary = "You walk up to Lin's neighborhood coffee counter in Beijing to order a drink.",
        ),
        ThemeDefinition(
            id = "zh_politeness",
            languageCode = "zh-CN",
            title = "Bumped Coffee Apology",
            settingSummary = "You accidentally bump someone's arm at a busy cafe table and exchange quick polite words.",
        ),
        ThemeDefinition(
            id = "zh_checkin",
            languageCode = "zh-CN",
            title = "Catching Up with a Friend",
            settingSummary = "You run into your friend Wei outside the subway after a long workday.",
        ),
        ThemeDefinition(
            id = "zh_bill",
            languageCode = "zh-CN",
            title = "Checking the Bill",
            settingSummary = "You ask for the price at a street stall, react to the cost, and pay.",
        ),
        ThemeDefinition(
            id = "zh_noodles",
            languageCode = "zh-CN",
            title = "Lanzhou Noodle Counter",
            settingSummary = "You order a fresh hand-pulled noodle bowl at a steaming counter and choose spice level.",
        ),
        ThemeDefinition(
            id = "zh_directions",
            languageCode = "zh-CN",
            title = "Finding the Subway Gate",
            settingSummary = "You ask a commuter at a busy Beijing intersection which way to turn for the subway station.",
        ),
        ThemeDefinition(
            id = "zh_taxi",
            languageCode = "zh-CN",
            title = "Late-Night Taxi Ride",
            settingSummary = "You ride in a Beijing taxi approaching your street, ask the driver to slow down, stop, and print a receipt.",
        ),
        ThemeDefinition(
            id = "zh_store",
            languageCode = "zh-CN",
            title = "Convenience Store Checkout",
            settingSummary = "You buy bottled water at a late-night convenience store, ask for a bag, and pay by QR scan.",
        ),
        ThemeDefinition(
            id = "zh_hotel",
            languageCode = "zh-CN",
            title = "Hotel Front Desk",
            settingSummary = "You check into a boutique hotel in Shanghai, hand over your passport, and ask about Wi-Fi and breakfast hours.",
        ),
        ThemeDefinition(
            id = "zh_pharmacy",
            languageCode = "zh-CN",
            title = "Neighborhood Pharmacy",
            settingSummary = "You stop by a neighborhood pharmacy counter for headache medicine and ask how often to take it.",
        ),
        ThemeDefinition(
            id = "ja_cafe",
            languageCode = "ja-JP",
            title = "Tokyo Coffee Counter",
            settingSummary = "You step up to a small coffee stand in Shibuya to greet the barista and order.",
        ),
        ThemeDefinition(
            id = "ja_konbini",
            languageCode = "ja-JP",
            title = "Konbini Checkout",
            settingSummary = "You pay for a cold drink at a Tokyo convenience store register and decide whether you need a bag.",
        ),
        ThemeDefinition(
            id = "es_cafe",
            languageCode = "es-ES",
            title = "Madrid Cafe Bar",
            settingSummary = "You step up to a busy morning cafe bar in Madrid to order coffee and chat briefly.",
        ),
        ThemeDefinition(
            id = "es_tapas",
            languageCode = "es-ES",
            title = "Tapas Terrace Bill",
            settingSummary = "You wave the waiter over on an evening terrace in Seville to check the bill and pay by card.",
        ),
    )

    fun seedItems(): List<SkillItem> = mandarinItems() + japaneseItems() + spanishItems()

    private fun mandarinItems(): List<SkillItem> {
        val d = SpokenFsrsScheduler.defaultDifficulty("zh-CN")
        return listOf(
            // Theme 1: Beijing Cafe Counter (thematic mix: Frame + Noun + Modifier + Negation)
            SkillItem("zh-CN:wo_yao", "zh-CN", "我要", "wǒ yào", "wǒ yào", "I want", "Je veux", PartOfSpeech.FRAME, "zh_cafe", 750, difficulty = d),
            SkillItem("zh-CN:kafei", "zh-CN", "咖啡", "kāfēi", "kāfēi", "coffee", "café", PartOfSpeech.NOUN, "zh_cafe", 800, difficulty = d),
            SkillItem("zh-CN:re_de", "zh-CN", "热的", "rè de", "rè de", "hot one", "chaud", PartOfSpeech.MODIFIER, "zh_cafe", 750, difficulty = d),
            SkillItem("zh-CN:bu_yao", "zh-CN", "不要", "bù yào", "bú yào", "don't want", "ne veux pas", PartOfSpeech.FRAME, "zh_cafe", 800, difficulty = d),
            SkillItem("zh-CN:bing_de", "zh-CN", "冰的", "bīng de", "bīng de", "iced one", "glacé", PartOfSpeech.MODIFIER, "zh_cafe", 750, difficulty = d),
            SkillItem("zh-CN:yi_bei", "zh-CN", "一杯", "yī bēi", "yì bēi", "one cup", "une tasse", PartOfSpeech.MODIFIER, "zh_cafe", 800, difficulty = d),

            // Theme 2: Politeness & Repair
            SkillItem("zh-CN:duibuqi", "zh-CN", "对不起", "duìbuqǐ", "duìbuqǐ", "sorry", "désolé", PartOfSpeech.POLITENESS, "zh_politeness", 950, orthographyNote = "duì: pronounce the hidden 'e' glide (d-w-e-i)", difficulty = d),
            SkillItem("zh-CN:mei_guanxi", "zh-CN", "没关系", "méi guānxi", "méi guānxi", "it doesn't matter", "ce n'est pas grave", PartOfSpeech.POLITENESS, "zh_politeness", 1_050, difficulty = d),
            SkillItem("zh-CN:xiexie", "zh-CN", "谢谢", "xièxie", "xièxie", "thank you", "merci", PartOfSpeech.POLITENESS, "zh_politeness", 750, difficulty = d),
            SkillItem("zh-CN:bu_keqi", "zh-CN", "不客气", "bù kèqi", "bú kèqi", "you're welcome", "de rien", PartOfSpeech.POLITENESS, "zh_politeness", 950, difficulty = d),

            // Theme 3: Catching Up
            SkillItem("zh-CN:ni_hai_hao_ma", "zh-CN", "你还好吗", "nǐ hái hǎo ma", "nǐ hái hǎo ma", "are you okay", "ça va bien", PartOfSpeech.FRAME, "zh_checkin", 1_150, difficulty = d),
            SkillItem("zh-CN:wo_hen_lei", "zh-CN", "我很累", "wǒ hěn lèi", "wó hěn lèi", "I am very tired", "je suis très fatigué", PartOfSpeech.FRAME, "zh_checkin", 950, difficulty = d),
            SkillItem("zh-CN:weishenme", "zh-CN", "为什么", "wèishénme", "wèishénme", "why", "pourquoi", PartOfSpeech.FRAME, "zh_checkin", 900, difficulty = d),
            SkillItem("zh-CN:yinwei", "zh-CN", "因为", "yīnwèi", "yīnwèi", "because", "parce que", PartOfSpeech.FRAME, "zh_checkin", 800, difficulty = d),

            // Theme 4: Checking the Bill
            SkillItem("zh-CN:duoshao_qian", "zh-CN", "多少钱", "duōshao qián", "duōshao qián", "how much money", "combien ça coûte", PartOfSpeech.FRAME, "zh_bill", 1_050, difficulty = d),
            SkillItem("zh-CN:tai_gui_le", "zh-CN", "太贵了", "tài guì le", "tài guì le", "too expensive", "trop cher", PartOfSpeech.MODIFIER, "zh_bill", 950, orthographyNote = "guì: pronounce the hidden 'e' glide (g-w-e-i)", difficulty = d),
            SkillItem("zh-CN:zhege", "zh-CN", "这个", "zhège", "zhège", "this one", "celui-ci", PartOfSpeech.NOUN, "zh_bill", 700, difficulty = d),
            SkillItem("zh-CN:maidan", "zh-CN", "买单", "mǎidān", "mǎidān", "the bill please", "l'addition", PartOfSpeech.FRAME, "zh_bill", 850, difficulty = d),

            // Episode 5: Lanzhou Noodle Counter
            SkillItem("zh-CN:miantiao", "zh-CN", "面条", "miàntiáo", "miàntiáo", "noodles", "nouilles", PartOfSpeech.NOUN, "zh_noodles", 850, difficulty = d),
            SkillItem("zh-CN:bu_la", "zh-CN", "不辣", "bù là", "bú là", "not spicy", "pas épicé", PartOfSpeech.MODIFIER, "zh_noodles", 750, difficulty = d),
            SkillItem("zh-CN:yi_wan", "zh-CN", "一碗", "yī wǎn", "yì wǎn", "one bowl", "un bol", PartOfSpeech.MODIFIER, "zh_noodles", 800, difficulty = d),
            SkillItem("zh-CN:hen_haochi", "zh-CN", "很好吃", "hěn hǎochī", "hén hǎochī", "very delicious", "très délicieux", PartOfSpeech.MODIFIER, "zh_noodles", 1_050, difficulty = d),

            // Episode 6: Finding the Subway Gate
            SkillItem("zh-CN:zai_nali", "zh-CN", "在哪里", "zài nǎlǐ", "zài nálǐ", "where is it", "où est-ce", PartOfSpeech.FRAME, "zh_directions", 950, difficulty = d),
            SkillItem("zh-CN:ditiezhan", "zh-CN", "地铁站", "dìtiězhàn", "dìtiězhàn", "subway station", "station de métro", PartOfSpeech.NOUN, "zh_directions", 1_100, difficulty = d),
            SkillItem("zh-CN:wang_zuo", "zh-CN", "往左", "wǎng zuǒ", "wáng zuǒ", "go left", "à gauche", PartOfSpeech.FRAME, "zh_directions", 850, difficulty = d),
            SkillItem("zh-CN:wang_you", "zh-CN", "往右", "wǎng yòu", "wǎng yòu", "go right", "à droite", PartOfSpeech.FRAME, "zh_directions", 850, difficulty = d),

            // Episode 7: Late-Night Taxi Ride
            SkillItem("zh-CN:wo_qu", "zh-CN", "我去", "wǒ qù", "wǒ qù", "I am going to", "je vais à", PartOfSpeech.FRAME, "zh_taxi", 750, difficulty = d),
            SkillItem("zh-CN:ting_zheli", "zh-CN", "停这里", "tíng zhèlǐ", "tíng zhèlǐ", "stop here", "arrêtez ici", PartOfSpeech.FRAME, "zh_taxi", 950, difficulty = d),
            SkillItem("zh-CN:man_yidian", "zh-CN", "慢一点", "màn yīdiǎn", "màn yìdiǎn", "a bit slower", "un peu plus lentement", PartOfSpeech.MODIFIER, "zh_taxi", 1_000, difficulty = d),
            SkillItem("zh-CN:fapiao", "zh-CN", "发票", "fāpiào", "fāpiào", "receipt", "reçu", PartOfSpeech.NOUN, "zh_taxi", 850, difficulty = d),

            // Episode 8: Convenience Store Checkout
            SkillItem("zh-CN:shui", "zh-CN", "水", "shuǐ", "shuǐ", "water", "eau", PartOfSpeech.NOUN, "zh_store", 600, orthographyNote = "shuǐ: pronounce the hidden 'e' glide (sh-w-e-i)", difficulty = d),
            SkillItem("zh-CN:daizi", "zh-CN", "袋子", "dàizi", "dàizi", "bag", "sac", PartOfSpeech.NOUN, "zh_store", 800, difficulty = d),
            SkillItem("zh-CN:keyi_ma", "zh-CN", "可以吗", "kěyǐ ma", "kéyǐ ma", "is it okay", "est-ce possible", PartOfSpeech.FRAME, "zh_store", 950, difficulty = d),
            SkillItem("zh-CN:saoma", "zh-CN", "扫码", "sǎomǎ", "sáomǎ", "scan QR code", "scanner le QR", PartOfSpeech.FRAME, "zh_store", 850, difficulty = d),

            // Episode 9: Hotel Front Desk
            SkillItem("zh-CN:fangjian", "zh-CN", "房间", "fángjiān", "fángjiān", "room", "chambre", PartOfSpeech.NOUN, "zh_hotel", 900, difficulty = d),
            SkillItem("zh-CN:huzhao", "zh-CN", "护照", "hùzhào", "hùzhào", "passport", "passeport", PartOfSpeech.NOUN, "zh_hotel", 900, difficulty = d),
            SkillItem("zh-CN:wifi_mima", "zh-CN", "密码", "mìmǎ", "mìmǎ", "password", "mot de passe", PartOfSpeech.NOUN, "zh_hotel", 800, difficulty = d),
            SkillItem("zh-CN:jidian", "zh-CN", "几点", "jǐ diǎn", "jí diǎn", "what time", "à quelle heure", PartOfSpeech.FRAME, "zh_hotel", 800, difficulty = d),

            // Episode 10: Neighborhood Pharmacy
            SkillItem("zh-CN:touteng", "zh-CN", "头疼", "tóuténg", "tóuténg", "headache", "mal de tête", PartOfSpeech.NOUN, "zh_pharmacy", 900, difficulty = d),
            SkillItem("zh-CN:yao", "zh-CN", "药", "yào", "yào", "medicine", "médicament", PartOfSpeech.NOUN, "zh_pharmacy", 600, difficulty = d),
            SkillItem("zh-CN:duojiu", "zh-CN", "多久", "duōjiǔ", "duōjiǔ", "how long", "combien de temps", PartOfSpeech.FRAME, "zh_pharmacy", 850, orthographyNote = "jiǔ: pronounce the hidden 'o' glide (j-i-o-u)", difficulty = d),
            SkillItem("zh-CN:meishi", "zh-CN", "没事", "méishì", "méishì", "it's fine", "ça va aller", PartOfSpeech.POLITENESS, "zh_pharmacy", 800, difficulty = d),
        )
    }

    private fun japaneseItems(): List<SkillItem> {
        val d = SpokenFsrsScheduler.defaultDifficulty("ja-JP")
        return listOf(
            SkillItem("ja-JP:sumimasen", "ja-JP", "すみません", "sumimasen", "sumimasen", "excuse me / sorry", "excusez-moi", PartOfSpeech.POLITENESS, "ja_cafe", 1_000, difficulty = d),
            SkillItem("ja-JP:koohii", "ja-JP", "コーヒー", "kōhī", "kōhī", "coffee", "café", PartOfSpeech.NOUN, "ja_cafe", 800, difficulty = d),
            SkillItem("ja-JP:kudasai", "ja-JP", "ください", "kudasai", "kudasai", "please give me", "s'il vous plaît", PartOfSpeech.FRAME, "ja_cafe", 900, difficulty = d),
            SkillItem("ja-JP:atsui", "ja-JP", "あつい", "atsui", "atsui", "hot", "chaud", PartOfSpeech.MODIFIER, "ja_cafe", 750, difficulty = d),
            SkillItem("ja-JP:tsumetai", "ja-JP", "つめたい", "tsumetai", "tsumetai", "cold", "froid", PartOfSpeech.MODIFIER, "ja_cafe", 900, difficulty = d),
            SkillItem("ja-JP:ikura_desu_ka", "ja-JP", "いくらですか", "ikura desu ka", "ikura desu ka", "how much is it", "combien ça coûte", PartOfSpeech.FRAME, "ja_cafe", 1_100, difficulty = d),
            SkillItem("ja-JP:fukuro", "ja-JP", "ふくろ", "fukuro", "fukuro", "bag", "sac", PartOfSpeech.NOUN, "ja_konbini", 800, difficulty = d),
            SkillItem("ja-JP:arigatou", "ja-JP", "ありがとう", "arigatō", "arigatō", "thank you", "merci", PartOfSpeech.POLITENESS, "ja_konbini", 950, difficulty = d),
        )
    }

    private fun spanishItems(): List<SkillItem> {
        val d = SpokenFsrsScheduler.defaultDifficulty("es-ES")
        return listOf(
            SkillItem("es-ES:quiero", "es-ES", "Quiero", "Quiero", "Quiero", "I want", "Je veux", PartOfSpeech.FRAME, "es_cafe", 700, difficulty = d),
            SkillItem("es-ES:un_cafe", "es-ES", "un café", "un café", "un café", "a coffee", "un café", PartOfSpeech.NOUN, "es_cafe", 800, difficulty = d),
            SkillItem("es-ES:con_leche", "es-ES", "con leche", "con leche", "con leche", "with milk", "au lait", PartOfSpeech.MODIFIER, "es_cafe", 850, difficulty = d),
            SkillItem("es-ES:sin_azucar", "es-ES", "sin azúcar", "sin azúcar", "sin azúcar", "without sugar", "sans sucre", PartOfSpeech.MODIFIER, "es_cafe", 950, difficulty = d),
            SkillItem("es-ES:cuanto_es", "es-ES", "¿Cuánto es?", "¿Cuánto es?", "¿Cuánto es?", "how much is it", "combien ça fait", PartOfSpeech.FRAME, "es_cafe", 850, difficulty = d),
            SkillItem("es-ES:la_cuenta", "es-ES", "la cuenta, por favor", "la cuenta, por favor", "la cuenta, por favor", "the bill please", "l'addition s'il vous plaît", PartOfSpeech.POLITENESS, "es_cafe", 1_200, difficulty = d),
            SkillItem("es-ES:con_tarjeta", "es-ES", "con tarjeta", "con tarjeta", "con tarjeta", "by card", "par carte", PartOfSpeech.MODIFIER, "es_tapas", 900, difficulty = d),
            SkillItem("es-ES:muchas_gracias", "es-ES", "muchas gracias", "muchas gracias", "muchas gracias", "thank you very much", "merci beaucoup", PartOfSpeech.POLITENESS, "es_tapas", 1_000, difficulty = d),
        )
    }
}
