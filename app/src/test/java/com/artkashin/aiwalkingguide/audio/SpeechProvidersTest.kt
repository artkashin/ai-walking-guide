package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SpeechProvidersTest {
    private class Fake : SpeechProvider {
        var calls = 0
        override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
            calls++
            output.writeText(approvedText)
        }
    }

    @Test fun requiresChoiceAndConsentAndNeverFallsBack() {
        val local = Fake()
        val remote = Fake()
        val providers = SpeechProviders(local, remote)
        val choice = SpeechChoice(SpeechSource.ANDROID, "engine", "voice", Delivery.RELAXED)
        val cloud = choice.copy(source = SpeechSource.GEMINI)
        assertThrows(ServiceFailure::class.java) { providers.select(null) }
        assertSame(local, providers.select(choice))
        assertThrows(ServiceFailure::class.java) { providers.select(cloud) }
        assertSame(remote, providers.select(cloud, true))
        assertThrows(ServiceFailure::class.java) {
            runBlocking { SpeechProviders(local).select(cloud, true).synthesize(cloud, SAMPLE, File("unused")) }
        }
        assertEquals(0, remote.calls)
        assertEquals(0, local.calls)
    }

    @Test fun delayedPreviewCannotPlayAfterCancellation() = runBlocking {
        val preview = Preview()
        val result = CompletableDeferred<List<File>>()
        var played = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            preview.start({ result.await() }) { played = true }
        }
        preview.cancel()
        result.complete(listOf(File("sample")))
        job.join()
        assertFalse(played)
    }
}
