package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SpeechPreparationTest {
    @get:Rule val folder = TemporaryFolder()
    private val voice = SpeechChoice(SpeechSource.ANDROID, "engine", "A", Delivery.NORMAL)
    private class Fake : SpeechProvider {
        var requests = 0
        var failure: Exception? = null
        override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
            requests++
            yield()
            failure?.let { throw it }
            output.writeBytes(ByteArray(128) { 1 })
        }
    }

    private fun cache() = SpeechPreparation(folder.root, { if (it.readBytes().first().toInt() == 1) 500L else 0L })

    @Test fun concurrentWorkOfflineHitsCorruptionAndSelection() = runBlocking {
        val fake = Fake()
        val cache = cache()
        val a = async { cache.prepare(voice, 1, SAMPLE, fake) }
        val b = async { cache.prepare(voice, 1, SAMPLE, fake) }
        assertEquals(a.await(), b.await())
        assertEquals(1, fake.requests)
        fake.failure = IOException()
        val file = cache.prepare(voice, 1, SAMPLE, fake).single().first
        assertEquals(1, fake.requests)
        fake.failure = null
        file.writeBytes(ByteArray(128))
        cache.prepare(voice, 1, SAMPLE, fake)
        cache.prepare(voice.copy(voice = "B"), 1, SAMPLE, fake)
        cache.prepare(voice.copy(source = SpeechSource.GEMINI), 1, SAMPLE, fake)
        cache.prepare(voice.copy(delivery = Delivery.RELAXED), 1, SAMPLE, fake)
        assertEquals(5, fake.requests)
        assertTrue(cache.prepare(voice, 1, EXTENDED, fake, 80).size > 4)
    }

    @Test fun offlineAndQuotaLeaveNoPartialFiles() = runBlocking {
        val fake = Fake()
        val cache = cache()
        for (error in listOf(IOException(), ServiceFailure("quota", 429))) {
            fake.failure = error
            val result = runCatching { cache.prepare(voice, 1, SAMPLE, fake) }
            assertTrue(result.isFailure)
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
        assertEquals(1, cache.diagnostics.quotaFailures)
        assertEquals(2, fake.requests)
        assertEquals(0L, cache.diagnostics.generatedMs)
    }

    @Test fun priorityCancelsOnePredictionAndFencesLateWrites() = runBlocking {
        val cache = cache()
        val queue = NextStory(this)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : SpeechProvider {
            override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
                entered.complete(Unit)
                withContext(NonCancellable) {
                    release.await()
                    output.writeBytes(ByteArray(128) { 1 })
                }
            }
        }
        queue.offer("first") { cache.prepare(voice, 1, SAMPLE, slow) }
        entered.await()
        queue.offer("first") { fail("duplicate") }
        queue.cancel()
        release.complete(Unit)
        val files = cache.prepare(voice, 1, "question", Fake())
        assertEquals(files.single().first, folder.root.listFiles()!!.single())
    }

    @Test fun staleOrDistantFixAndLostConsentBlockAutoplay() {
        val p = Poi("one", "story", Position(55.0, 10.0), EXTENDED, "fixture")
        val ready = GuideState(active = true, automatic = true, connected = true, planEnabled = true,
            creditsDisabled = true, model = "fixture", voiceReady = true, current = p, position = p.position, previousFix = p.position,
            playback = PlaybackState(phase = PlaybackPhase.BUFFERING), excluded = setOf(p.id))
        assertTrue(ready.canStartPrepared(p, 0))
        assertFalse(ready.canStartPrepared(p, 30_001))
        assertFalse(ready.copy(position = Position(56.0, 10.0)).canStartPrepared(p, 0))
        assertFalse(ready.copy(creditsDisabled = false).canStartPrepared(p, 0))
        assertFalse(ready.copy(active = false).canStartPrepared(p, 0))
    }
}
