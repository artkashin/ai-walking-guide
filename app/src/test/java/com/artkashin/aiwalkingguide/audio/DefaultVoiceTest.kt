package com.artkashin.aiwalkingguide.audio

import org.junit.Assert.*
import org.junit.Test

class DefaultVoiceTest {
    private val first = SpeechChoice(SpeechSource.ANDROID, "engine", "A", Delivery.NORMAL)
    private val second = first.copy(voice = "B", delivery = Delivery.RELAXED)
    @Test fun firstRunChoosesLocalRussianOnly() {
        val excluded = listOf(first.copy(locale = "en-US"), first.copy(source = SpeechSource.GEMINI))
        assertNull(offlineChoice(excluded, null))
        assertEquals(first, offlineChoice(excluded + first, null))
    }
    @Test fun keepsExplicitVoiceAndPaceAndRecoversAfterRemoval() {
        assertEquals(second, offlineChoice(listOf(first, second.copy(delivery = Delivery.NORMAL)), second))
        assertEquals(first.copy(delivery = Delivery.RELAXED), offlineChoice(listOf(first), second))
        assertNull(offlineChoice(emptyList(), second))
    }
}
