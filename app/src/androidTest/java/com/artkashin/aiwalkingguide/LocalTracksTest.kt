package com.artkashin.aiwalkingguide

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.LocalTracks
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalTracksTest {
    @Test fun recordingSurvivesRemovalOfOriginalAndInvalidReplacement() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "museum").apply { mkdirs() }
        val original = File.createTempFile("Жираф", ".wav", dir)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.photos", original)
        val bytes = ByteBuffer.allocate(16044).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(16036); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(16000)
        }.array()
        val tracks = LocalTracks(ctx)
        try {
            original.writeBytes(bytes)
            tracks.add(uri)
            original.writeText("broken")
            assertTrue(runCatching { tracks.add(uri) }.isFailure)
            original.delete()
            val reopened = LocalTracks(ctx)
            val item = reopened.items().single { it.id == original.name }
            assertArrayEquals(bytes, reopened.file(item).readBytes())
            assertTrue(runCatching { reopened.file(item.copy(id = "../other.wav")) }.isFailure)
        } finally {
            original.delete()
            tracks.items().filter { it.id == original.name }.forEach { tracks.file(it).delete() }
        }
        Unit
    }
}
