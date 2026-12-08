package com.lix.app.transport.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class GeminiPostSessionAnalyzerTest {

    @Test
    fun `parseGenerateContentResponse extracts structured learner memory and annotated notes`() {
        val analyzer = GeminiPostSessionAnalyzer()
        val rawResponse = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"knownPhrases\":[\"你好 (Nǐ hǎo) - hello\",\"你好 (Nǐ hǎo) - hello\",\"谢谢 (Xièxie) - thank you\"],\"strugglePoints\":[\"Use Xièxie instead of English thanks\"],\"nextTopic\":\"Ordering tea with 我要\",\"annotatedNotes\":\"你好 (Nǐ hǎo) - hello\\n谢谢 (Xièxie) - thank you\"}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = analyzer.parseGenerateContentResponse(
            rawBody = rawResponse,
            languageCode = "zh-CN",
            nowMs = 123456L,
        )

        assertNotNull(result)
        assertEquals(listOf("你好 (Nǐ hǎo) - hello", "谢谢 (Xièxie) - thank you"), result!!.updatedMemory.knownPhrases)
        assertEquals(listOf("Use Xièxie instead of English thanks"), result.updatedMemory.strugglePoints)
        assertEquals("Ordering tea with 我要", result.updatedMemory.nextTopic)
        assertEquals("你好 (Nǐ hǎo) - hello\n谢谢 (Xièxie) - thank you", result.annotatedNotes)
    }
}
