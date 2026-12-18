package com.artkashin.aiwalkingguide.audio

import org.junit.Assert.*
import org.junit.Test

class VoiceDraftTest {
    private val offline = SpeechChoice(SpeechSource.ANDROID, "engine", "ru-1", Delivery.RELAXED)
    private val cloud = SpeechChoice(SpeechSource.GEMINI, GeminiSpeech.models.first(), "Kore", Delivery.NORMAL)

    @Test fun comparisonKeepsIndependentVoicesAndTempo() {
        val original = VoiceDraft(offline, cloud, SpeechSource.GEMINI)
        val trial = original.pick(cloud.copy(voice = "Puck")).copy(source = SpeechSource.ANDROID)
        assertEquals(offline, trial.current)
        assertEquals(Delivery.RELAXED, trial.current?.delivery)
        assertEquals("Puck", trial.copy(source = SpeechSource.GEMINI).current?.voice)
        assertEquals("Kore", original.current?.voice)
        assertNull(VoiceDraft(null, cloud, SpeechSource.ANDROID).current)
    }

    @Test fun cloudFailuresNeverInvalidateChatGptCredentials() {
        for (code in listOf(400, 401, 403, 404, 500)) assertNull(GeminiSpeech.failure(code).httpStatus)
        assertEquals(429, GeminiSpeech.failure(429).httpStatus)
    }
}
