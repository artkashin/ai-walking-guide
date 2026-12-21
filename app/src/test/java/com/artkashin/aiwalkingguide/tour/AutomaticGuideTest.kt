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

    @Test fun prepareWithinFiveHundredMetresButOnlyPlayOnArrival() {
        val p = Poi("one", "Дом", Position(55.0,10.0), "факты ".repeat(30), "fixture")
        fun at(m: Int): GuideState {
            val pos = p.position.copy(lat = p.position.lat + m / 111195.0)
            return ready.copy(pois = listOf(p), position = pos, previousFix = pos)
        }
        assertNull(at(501).preparationQueue(0, false).firstOrNull())
        val near = at(499)
        val closer = p.copy(id = "near", position = near.position!!)
        val many = near.copy(pois = listOf(p, closer, closer, p.copy(id = "admin", title = "Municipality")))
        assertEquals(listOf(closer, p), many.preparationQueue(0, false))
        assertTrue(many.copy(automatic = false).preparationQueue(0, false).isEmpty())
        assertEquals(p, near.preparationQueue(0, false).firstOrNull())
        assertEquals(p, near.copy(autoMetres = 15).preparationQueue(0, false).firstOrNull())
        assertNull(near.copy(automaticHeld = true).preparationQueue(0, false).firstOrNull())
        assertNull(near.copy(previousFix = null).preparationQueue(0, false).firstOrNull())
        assertNull(near.copy(excluded = setOf(p.id)).preparationQueue(0, false).firstOrNull())
        assertNull(near.preparationQueue(12001, false).firstOrNull())
        assertNull(near.preparationQueue(0, true).firstOrNull())
        near.dispatchNearby(1, 0, false) { fail("Premature playback") }
        var selected: Poi? = null
        at(19).dispatchNearby(1, 0, false) { selected = it }
        assertEquals(p, selected)
        assertFalse(ready.needsPreparationCpu)
        assertTrue(ready.copy(preparingAhead = "Дом").needsPreparationCpu)
        assertFalse(ready.copy(active = false, preparingAhead = "Дом").needsPreparationCpu)
        assertTrue(ready.copy(playback = PlaybackState(phase = PlaybackPhase.GENERATING)).needsPreparationCpu)
        assertFalse(ready.copy(playback = PlaybackState(phase = PlaybackPhase.PLAYING)).needsPreparationCpu)
    }
}
