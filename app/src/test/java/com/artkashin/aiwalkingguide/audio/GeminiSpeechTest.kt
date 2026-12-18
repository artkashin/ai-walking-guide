package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class GeminiSpeechTest {
    @Test fun noKeyOrConsentByDefault() {
        val provider = ExperimentalGemini()
        assertFalse(provider.enabled)
        assertThrows(IllegalArgumentException::class.java) { provider.enable("a".repeat(32), false) }
        assertThrows(IllegalArgumentException::class.java) { provider.enable("short", true) }
        assertFalse(provider.enabled)
        provider.enable("a".repeat(32), true)
        assertTrue(provider.enabled)
        provider.disable()
        assertFalse(provider.enabled)
    }
    @Test fun sendsOnlyVerbatimSpeechAndControls() {
        for (model in GeminiSpeech.models) for (voice in GeminiSpeech.voices) {
            val request = GeminiSpeech.request(SpeechChoice(SpeechSource.GEMINI, model, voice, Delivery.RELAXED), EXTENDED)
            assertFalse(request.getBoolean("store"))
            assertEquals(model, request.getString("model"))
            val content = request.getJSONArray("input").getJSONObject(0).getJSONArray("content")
            assertEquals(EXTENDED, content.getJSONObject(0).getString("text"))
            assertEquals(voice, request.getJSONObject("generation_config").getJSONArray("speech_config")
                .getJSONObject(0).getString("voice"))
            assertEquals(setOf("store","input","model","response_format","generation_config"), request.keys().asSequence().toSet())
        }
    }
    @Test fun acceptsOnlyCompletedAudio() {
        val wav = "RIFF0000WAVE".toByteArray() + ByteArray(100)
        fun response(bytes: ByteArray) = JSONObject("""{"status":"completed","steps":[{"type":"model_output",
            "content":[{"type":"audio","data":"${Base64.getEncoder().encodeToString(bytes)}"}]}]}""")
        assertArrayEquals(wav, GeminiSpeech.decode(response(wav)))
        assertThrows(IllegalArgumentException::class.java) { GeminiSpeech.decode(response(ByteArray(80))) }
        assertThrows(IllegalArgumentException::class.java) { GeminiSpeech.decode(response(wav).put("status","failed")) }
        assertThrows(ServiceFailure::class.java) { GeminiSpeech.decode(JSONObject("""{"status":"completed","steps":[]}""")) }
    }

    @Test fun dottedAuthKeysAreAcceptedWithoutAllowingTrailingPunctuationOrWhitespace() {
        val provider = ExperimentalGemini()
        val dotted = "AQ." + "test_7-".repeat(7)
        for (invalid in listOf("$dotted.", "AQ..$dotted", "$dotted other", "$dotted\r\nheader",
            "\"$dotted\"", "AQ." + "a".repeat(16), "AQ." + "a".repeat(254))) {
            assertThrows(IllegalArgumentException::class.java) { provider.enable(invalid, true) }
        }
        assertFalse(provider.enabled)
        for (key in listOf(dotted, "AQ." + "a".repeat(17), "AQ." + "a".repeat(253))) {
            provider.enable(key, true)
            assertTrue(provider.enabled)
            provider.disable()
        }
    }

    @Test fun rateLimitUsesStructuredDetailsAndNeverEchoesServerText() {
        val body = """{"error":{"message":"private","details":[{"violations":[{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}]},{"retryDelay":"3.1s"}]}}"""
        val minute = GeminiLimit.parse(body, null)
        assertTrue(minute.explanation.contains("минутный лимит запросов"))
        assertTrue(minute.explanation.contains("4 с"))
        assertFalse(minute.explanation.contains("private"))
        val day = GeminiLimit.parse(body.replace("RequestsPerMinute","TokensPerDay"), "23")
        assertTrue(day.explanation.contains("дневной лимит токенов"))
        assertTrue(day.explanation.contains("23 с"))
        assertTrue(GeminiLimit.parse("invalid",null).explanation.contains("не уточнил"))
    }
}
