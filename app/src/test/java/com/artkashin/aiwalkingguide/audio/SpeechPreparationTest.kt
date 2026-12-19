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

    @Test fun preparedPlaybackRequiresAllPartsAndNeverCallsGoogle() = runBlocking {
        val fake = Fake()
        val cloud = voice.copy(source = SpeechSource.GEMINI)
        val text = "Здесь стоял театр. ".repeat(120)
        assertNull(cache().cached(cloud, 1, text))
        val playlist = cache().prepare(cloud, 1, text, fake)
        assertEquals(2, playlist.size)
        assertEquals(playlist, cache().cached(cloud, 1, text))
        assertNull(cache().cached(cloud.copy(voice = "B"), 1, text))
        assertNull(cache().cached(cloud, 1, text + "Новый текст."))
        playlist.last().first.writeBytes(ByteArray(128))
        assertNull(cache().cached(cloud, 1, text))
        assertEquals(2, fake.requests)
        cache().prepare(cloud, 1, text, fake)
        assertEquals(3, fake.requests)
    }

    @Test fun liveVoiceFallsBackOnlyOnFailure() = runBlocking {
        assertEquals("Piper", offlinePlayback({ "Piper" }, { error("Unexpected fallback") }))
        assertEquals("Android", offlinePlayback({ throw UnsatisfiedLinkError() }, { "Android" }))
        assertEquals("Android", offlinePlayback({ error("Broken model") }, { "Android" }))
        try {
            offlinePlayback({ throw CancellationException() }, { fail("Unexpected fallback") })
            fail("Cancellation lost")
        } catch (_: CancellationException) { Unit }
    }

    @Test fun spontaneousContentCannotUsePreparedCloudRecordings() {
        val p = Poi("42", "Театр", Position(55.0, 10.0), "", "")
        val item = NarrationItem("42", p, "Текст")
        assertTrue(item.recordable)
        assertFalse(item.copy(kind = "FOLLOW_UP").recordable)
        assertFalse(item.copy(kind = "MUSEUM").recordable)
        assertFalse(item.copy(poi = p.copy(id = "art:42")).recordable)
    }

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
        val queue = NextStory<Unit>(this)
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

    @Test fun radiusControlsSelectionAndFinalCheckIndependentlyOfNearbyList() {
        val p = Poi("one", "story", Position(55.0, 10.0), "История места. ".repeat(12), "fixture")
        val fix = Position(55.00025, 10.0) // 28 m
        val s = GuideState(active = true, automatic = true, connected = true, planEnabled = true,
            creditsDisabled = true, model = "fixture", voiceReady = true, position = fix,
            previousFix = fix, pois = listOf(p))
        fun selected(state: GuideState) = buildList<Poi> {
            state.dispatchNearby(100, 100, false) { add(it) }
        }
        assertEquals(20, s.autoMetres)
        assertEquals(listOf(p), GuidePolicy.nearby(fix, s.pois))
        assertTrue(selected(s).isEmpty())
        val wider = s.copy(autoMetres = 30)
        assertEquals(listOf(p), selected(wider))
        assertTrue(selected(wider.copy(previousFix = Position(55.0004, 10.0))).isEmpty())
        assertTrue(selected(wider.copy(position = fix.copy(accuracy = 16f))).isEmpty())
        val buffered = wider.copy(current = p, excluded = setOf(p.id),
            playback = PlaybackState(phase = PlaybackPhase.BUFFERING))
        assertTrue(buffered.canStartPrepared(p, 0))
        assertFalse(buffered.copy(autoMetres = 15).canStartPrepared(p, 0))
    }

    @Test fun arrivalAdoptsInflightGenerationAndReusesAudio() = runBlocking {
        val queue = NextStory<String>(this)
        val cache = cache()
        val fake = Fake()
        val ready = CompletableDeferred<Unit>()
        var attempts = 0
        queue.offer("house") {
            attempts++
            ready.await()
            cache.prepare(voice, 1, SAMPLE, fake)
            SAMPLE
        }
        yield()
        queue.offer("house") { error("duplicate") }
        val pending = requireNotNull(queue.claim("house"))
        queue.cancel()
        ready.complete(Unit)
        cache.prepare(voice, 1, pending.await().getOrThrow(), fake)
        assertEquals(1, attempts)
        assertEquals(1, fake.requests)
    }
}
