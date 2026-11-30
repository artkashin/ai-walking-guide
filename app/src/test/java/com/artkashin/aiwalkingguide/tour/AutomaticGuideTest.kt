package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.audio.PlaybackPhase
import com.artkashin.aiwalkingguide.audio.PlaybackState
import org.junit.Assert.*
import org.junit.Test

class AutomaticGuideTest {
    private val ready = GuideState(active = true, automatic = true, connected = true, planEnabled = true,
        creditsDisabled = true, model = "fixture", voiceReady = true)

    @Test fun pausedAudioAndPendingQuestionsSuspendWithoutChangingIntent() {
        val paused = ready.copy(playback = PlaybackState(phase = PlaybackPhase.PAUSED))
        assertTrue(paused.automatic)
        assertFalse(paused.canAutoNarrate)
        assertTrue(paused.copy(playback = PlaybackState(phase = PlaybackPhase.COMPLETED)).canAutoNarrate)
        val composing = ready.copy(questionOpen = true, questionDraft = "Можно подробнее?")
        assertFalse(composing.canAutoNarrate)
        assertTrue(composing.copy(questionOpen = false).canAutoNarrate)
        assertFalse(composing.copy(automatic = false, questionOpen = false).canAutoNarrate)
        assertFalse(ready.copy(questionBusy = true).canAutoNarrate)
    }

    @Test fun replaySuspendsUntilFinishedAndStopWaitsForExplicitContinuation() {
        val playing = ready.copy(playback = PlaybackState(phase = PlaybackPhase.PLAYING))
        assertFalse(playing.canAutoNarrate)
        assertTrue(playing.copy(playback = PlaybackState(phase = PlaybackPhase.COMPLETED)).canAutoNarrate)
        assertFalse(playing.copy(automaticHeld = true, playback = PlaybackState(phase = PlaybackPhase.STOPPED)).canAutoNarrate)
        assertFalse(ready.copy(replay = true).canAutoNarrate)
    }

    @Test fun freshProcessRequiresBillingConfirmationEvenWithRestoredAccess() {
        val restored = GuideState(connected = true, planEnabled = true, model = "fixture")
        assertEquals(InferenceBlocker.CREDITS, restored.inferenceBlocker)
        assertFalse(ready.copy(creditsDisabled = false).canAutoNarrate)
        assertEquals(InferenceBlocker.ACCOUNT, ready.copy(accountNeedsLogin = true).inferenceBlocker)
        assertEquals(InferenceBlocker.PLAN, ready.copy(planEnabled = false).inferenceBlocker)
        assertEquals(InferenceBlocker.MODEL, ready.copy(model = "").inferenceBlocker)
        assertFalse(ready.copy(voiceReady = false).canAutoNarrate)
        assertNull(ready.inferenceBlocker)
    }
}
