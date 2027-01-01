package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.group.StoryPcm
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class StoryPcmTest {
    private fun wav(rate:Int, channels:Int, count:Int):ByteArray {
        val size=count*channels*2
        val b=ByteBuffer.allocate(44+size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36+size).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate*channels*2)
        b.putShort((channels*2).toShort()).putShort(16).put("data".toByteArray()).putInt(size)
        repeat(count) { b.putShort(1200); if(channels==2) b.putShort(-400) }
        return b.array()
    }

    @Test fun nativeVoiceUsesListenerWireFormatAndNoDrift() {
        for(rate in listOf(16000,22050,24000,44100,48000)) {
            val stream=StoryPcm(wav(rate,2,rate))
            repeat(20) {
                val frame=ByteBuffer.wrap(stream.block(it)!!)
                assertEquals(2402,frame.short.toInt())
                frame.order(ByteOrder.LITTLE_ENDIAN)
                repeat(1200) { assertEquals(400,frame.short.toInt()) }
            }
            assertNull(stream.block(20))
        }
    }
    @Test fun lastShortBlockIsPaddedAndInvalidInputRejected() {
        val bytes=wav(24000,1,1)
        val frame=ByteBuffer.wrap(StoryPcm(bytes).block(0)!!).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1200,frame.getShort(2).toInt())
        assertEquals(0,frame.getShort(4).toInt())
        assertThrows(IllegalArgumentException::class.java) { StoryPcm(bytes.copyOf(44)) }
        bytes[20]=3
        assertThrows(IllegalArgumentException::class.java) { StoryPcm(bytes) }
    }
}
