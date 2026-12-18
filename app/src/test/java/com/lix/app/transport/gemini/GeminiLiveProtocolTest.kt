package com.lix.app.transport.gemini

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GeminiLiveProtocolTest {

    @Test
    fun `encodeSetup normalizes model resource, configures VAD, and supports resumption handle`() {
        val freshConfig = VoiceSessionConfig(
            apiKey = "test-key",
            modelId = GeminiLiveConfig.DEFAULT_MODEL_ID,
            language = TargetLanguage.MANDARIN,
            bridgeLanguage = BridgeLanguage.ENGLISH,
            level = ProficiencyLevel.ZERO,
            systemInstruction = "Speak slow Mandarin.",
            voiceName = "Aoede",
        )

        val freshJson = GeminiLiveProtocol.encodeSetup(freshConfig)
        assertTrue(freshJson.contains("\"model\":\"models/gemini-4-live\""))
        assertTrue(freshJson.contains("\"responseModalities\":[\"AUDIO\"]"))
        assertTrue(freshJson.contains("\"languageCode\":\"cmn-CN\""))
        assertTrue(freshJson.contains("\"startOfSpeechSensitivity\":\"START_SENSITIVITY_LOW\""))
        assertTrue(freshJson.contains("\"endOfSpeechSensitivity\":\"END_SENSITIVITY_LOW\""))
        assertTrue(freshJson.contains("\"silenceDurationMs\":1400"))
        assertTrue(freshJson.contains("\"sessionResumption\":{}"))

        val stage3Json = GeminiLiveProtocol.encodeSetup(freshConfig.copy(vadSilenceDurationMs = 700))
        assertTrue(stage3Json.contains("\"silenceDurationMs\":700"))

        val resumedJson = GeminiLiveProtocol.encodeSetup(freshConfig.copy(resumptionHandle = "handle-abc"))
        assertTrue(resumedJson.contains("\"sessionResumption\":{\"handle\":\"handle-abc\"}"))
        assertEquals("""{"realtimeInput":{"audioStreamEnd":true}}""", GeminiLiveProtocol.encodeAudioStreamEnd())

        val directorJson = GeminiLiveProtocol.encodeSilentDirectorDirective("Prompt for 还.")
        assertTrue(directorJson.contains("[DIRECTOR] Prompt for 还."))
        assertTrue(directorJson.contains("\"turnComplete\":false"))
    }

    @Test
    fun `decodeServerMessage parses audio chunk, transcriptions, and barge-in order`() {
        val samplePcm = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val encodedPcm = Base64.getEncoder().encodeToString(samplePcm)
        val raw = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": { "text": "你好" },
                "outputTranscription": { "text": "你好，今天怎么样？" },
                "modelTurn": {
                  "parts": [
                    {
                      "inlineData": {
                        "mimeType": "audio/pcm;rate=24000",
                        "data": "$encodedPcm"
                      }
                    }
                  ]
                },
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.decodeServerMessage(raw)

        assertEquals(5, events.size)
        assertTrue(events[0] is TransportEvent.Interrupted)
        assertEquals(TransportEvent.InputTranscriptDelta("你好"), events[1])
        assertEquals(TransportEvent.OutputTranscriptDelta("你好，今天怎么样？"), events[2])
        val audioEvent = events[3] as TransportEvent.AudioChunk
        assertArrayEquals(samplePcm, audioEvent.pcm24kBytes)
        assertTrue(events[4] is TransportEvent.TurnComplete)
    }

    @Test
    fun `decodeServerMessage handles voiceActivity, sessionResumptionUpdate, goAway, and no-op frames`() {
        assertEquals(
            listOf(TransportEvent.VoiceActivity(speaking = true)),
            GeminiLiveProtocol.decodeServerMessage("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""),
        )
        assertEquals(
            listOf(TransportEvent.VoiceActivity(speaking = false)),
            GeminiLiveProtocol.decodeServerMessage("""{"voiceActivity":{"type":"ACTIVITY_END"}}"""),
        )
        assertEquals(
            listOf(TransportEvent.SessionResumptionUpdated("tok-9", true)),
            GeminiLiveProtocol.decodeServerMessage("""{"sessionResumptionUpdate":{"newHandle":"tok-9","resumable":true}}"""),
        )
        assertEquals(
            listOf(TransportEvent.GoAway("60s")),
            GeminiLiveProtocol.decodeServerMessage("""{"goAway":{"timeLeft":"60s"}}"""),
        )

        assertTrue(GeminiLiveProtocol.isBenignNoOpFrame("{}"))
        assertTrue(GeminiLiveProtocol.isBenignNoOpFrame("""{"serverContent":{}}"""))
        assertTrue(GeminiLiveProtocol.isBenignNoOpFrame("""{"serverContent":{"generationComplete":true}}"""))
        assertFalse(GeminiLiveProtocol.isBenignNoOpFrame("""{"unknownKey":1}"""))
    }

    @Test
    fun `decodeServerMessage ignores null fields and malformed audio base64 without throwing`() {
        val raw = """
            {
              "error": null,
              "voiceActivity": null,
              "serverContent": {
                "inputTranscription": null,
                "outputTranscription": { "text": "好的" },
                "modelTurn": {
                  "parts": [
                    null,
                    { "inlineData": { "mimeType": "audio/pcm;rate=24000", "data": "not valid base64!!!" } }
                  ]
                },
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.decodeServerMessage(raw)
        assertEquals(
            listOf(
                TransportEvent.OutputTranscriptDelta("好的"),
                TransportEvent.TurnComplete,
            ),
            events,
        )
        assertFalse(GeminiLiveProtocol.isBenignNoOpFrame("""{"serverContent":null}"""))
    }

    @Test
    fun `redactKeyFromMessage strips API key query parameters`() {
        val raw = "Failed to connect to wss://generativelanguage.googleapis.com/ws?key=AIzaFakeSecret123&alt=json"
        val redacted = GeminiLiveTransport.redactKeyFromMessage(raw)
        assertFalse(redacted.contains("AIzaFakeSecret123"))
        assertTrue(redacted.contains("?key=[REDACTED]&alt=json"))
    }

    @Test
    fun `extractCandidateJsonText skips thought parts and handles null structures`() {
        val client = GeminiRestClient()
        val withThought = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "thought": true, "text": "thinking..." },
                      { "text": "```json\n{\"ok\":true}\n```" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals("""{"ok":true}""", client.extractCandidateJsonText(withThought))
        assertEquals(null, client.extractCandidateJsonText("""{"candidates":null}"""))
    }
}
