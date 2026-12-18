package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import java.io.File

class PiperTest {
    @Test fun bundledDmitriGeneratesRussianSpeechWithoutAndroidOrNetwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("dmitri", ".wav", context.cacheDir)
        try {
            runBlocking { PiperSpeech(context).synthesize(dmitri, "Это дом детства Андерсена. Мы в Оденсе.", file) }
            val bytes = file.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertTrue(bytes.size > 22050)
            assertTrue(bytes.drop(44).any { it.toInt() != 0 })
        } finally { file.delete() }
    }
}
