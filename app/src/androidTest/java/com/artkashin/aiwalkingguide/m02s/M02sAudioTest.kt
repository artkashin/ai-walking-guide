package com.artkashin.aiwalkingguide.m02s

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M02sAudioTest {
    @Test fun androidDecodesFortyByteOpusFrames() {
        // libopus, 320 zero samples @ 16 kHz, mono VOIP, 16 kbit/s constant bitrate.
        val packet = "4b411e0be455c674d988".chunked(2).map { it.toInt(16).toByte() }
            .toByteArray().copyOf(40)
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            codec.configure(SpeechProbe.format(), null, null, 0)
            codec.start()
            val until = SystemClock.elapsedRealtime() + 5000
            val info = MediaCodec.BufferInfo()
            var queued = 0
            var gotPcm = false
            while (!gotPcm && SystemClock.elapsedRealtime() < until) {
                val slot = codec.dequeueInputBuffer(10000L)
                if (slot >= 0) {
                    val buf = codec.getInputBuffer(slot)!!
                    buf.clear()
                    buf.put(packet)
                    codec.queueInputBuffer(slot, 0, packet.size, queued++ * 20000L, 0)
                }
                val out = codec.dequeueOutputBuffer(info, 10000L)
                if (out >= 0) {
                    gotPcm = info.size > 0
                    codec.releaseOutputBuffer(out, false)
                }
            }
            assertTrue("No PCM from Android Opus decoder", gotPcm)
            assertEquals(1, codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        } finally {
            codec.release()
        }
    }
}
