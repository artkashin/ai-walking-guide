package com.artkashin.aiwalkingguide.voice

import android.Manifest
import com.artkashin.aiwalkingguide.m02s.CaptureGate
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.Model
import org.vosk.Recognizer

internal fun Context.canRecord() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** One local utterance. Cancellation stops capture even if no audio arrives. */
internal suspend fun recognizeQuestion(context: Context, listening: suspend () -> Unit): String = withContext(Dispatchers.IO) {
    val token = Any()
    check(CaptureGate.device.acquire(token)) { "Микрофон занят" }
    try { com.artkashin.aiwalkingguide.GuideSpeech.body(recordQuestion(context, listening)).orEmpty() } finally { CaptureGate.device.release(token) }
}

// LiveRuntime already holds CaptureGate while using the bundled model.
internal suspend fun recordQuestion(context: Context, listening: suspend () -> Unit, bundled: java.io.File? = null): String = withContext(Dispatchers.IO) {
    val audio = context.getSystemService(AudioManager::class.java)
    val model = OfflineVoiceModel(context)
    check(context.canRecord() && (bundled != null || model.ready()))
    LibVosk.vosk_set_log_level(-1)
    Model((bundled ?: model.path).path).use { local ->
        Recognizer(local, 16000f).use { decoder ->
            ensureActive()
            val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0 && audio.mode == AudioManager.MODE_NORMAL)
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw SecurityException()
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(64000, min * 4))
            try {
                ensureActive()
                mic.startRecording()
                check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                withContext(Dispatchers.Main) { listening() }
                val end = SystemClock.elapsedRealtime() + 20000
                val frame = ShortArray(1600)
                while (SystemClock.elapsedRealtime() < end) {
                    ensureActive()
                    check(context.canRecord() && audio.mode == AudioManager.MODE_NORMAL)
                    val n = mic.read(frame, 0, frame.size, AudioRecord.READ_NON_BLOCKING)
                    check(n >= 0)
                    if (n == 0) delay(20)
                    else if (decoder.acceptWaveForm(frame, n)) {
                        val question = JSONObject(decoder.result).optString("text").trim()
                        if (question.isNotEmpty()) return@withContext question
                    }
                }
                JSONObject(decoder.finalResult).optString("text").trim()
            } finally {
                runCatching { mic.stop() }
                mic.release()
            }
        }
    }
}
