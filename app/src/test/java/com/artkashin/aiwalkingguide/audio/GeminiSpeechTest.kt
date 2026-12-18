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
        assertThrows(IllegalArgumentException::class.java) { provider.enable("a".repeat(32), true, false) }
        assertThrows(IllegalArgumentException::class.java) { provider.enable("a".repeat(32), false, true) }
        assertFalse(provider.enabled)
        provider.enable("a".repeat(32), true, true)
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
}
