package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import java.io.File

class PiperTest {
    @Test fun bundledVoicesGenerateRussianSpeechWithoutAndroidOrNetwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("piper", ".wav", context.cacheDir)
        val provider = PiperSpeech(context)
        try {
            for (voice in listOf(dmitri, ruslan)) {
                file.delete()
                runBlocking { provider.synthesize(voice, "Это дом детства Андерсена. Мы в Оденсе.", file) }
                val bytes = file.readBytes()
                assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
                assertTrue(bytes.size > 22050)
                assertTrue((44 until bytes.size).any { bytes[it].toInt() != 0 })
            }
        } finally {
            provider.release()
            file.delete()
        }
    }

    @Test fun preparedStoryPlaysWithoutCredentialsAndNewTextStaysLocal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val speaker = requireNotNull((context.applicationContext as GuideApp).guide.speechSettings)
        val place = Poi("test:42", "Оденсе", Position(55.0, 10.0), "", "")
        val item = NarrationItem("test", place, "Старая улица.")
        val dir = File(context.noBackupFilesDir, "prepared-gemini")
        val fake = object : SpeechProvider {
            override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
                val piper = PiperSpeech(context)
                try { piper.synthesize(dmitri, approvedText, output) } finally { piper.release() }
            }
        }
        val files = SpeechPreparation(dir, { 1000L }).prepare(speaker.cloud, 1, item.spokenText(), fake)
        try {
            assertFalse(speaker.gemini.enabled)
            assertEquals(files.map { it.first }, speaker.prepareStory(item))
            val calls = speaker.gemini.requests.value
            val answer = speaker.prepareStory(item.copy(kind = "FOLLOW_UP"))
            assertTrue(answer.isNotEmpty() && answer.all { it.parentFile != dir })
            assertEquals(calls, speaker.gemini.requests.value)
        } finally { files.forEach { it.first.delete() } }
    }
}
