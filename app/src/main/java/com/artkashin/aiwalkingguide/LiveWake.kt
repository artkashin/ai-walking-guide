package com.artkashin.aiwalkingguide

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.artkashin.aiwalkingguide.voice.OfflineVoiceModel
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** CPU-local recognizer. Never create a peer or a network request on this path. */
internal class LiveWake(private val app: Context) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    suspend fun question(listening: suspend () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            GuideSpeech.body(com.artkashin.aiwalkingguide.voice.recordQuestion(app,listening,modelPath())).orEmpty()
        }
    }

    private fun modelPath(): File {
        val installed = OfflineVoiceModel(app)
        if (installed.ready()) return installed.path
        val name = "vosk-model-small-ru-0.22"
        val root = File(app.noBackupFilesDir, "live-wake-v1")
        val dir = File(root, name)
        val ready = File(root, "ready")
        if (ready.exists() && File(dir,"am/final.mdl").isFile) return dir
        root.deleteRecursively()
        root.mkdirs()
        val zip = File(root, "voice.zip")
        val hash = MessageDigest.getInstance("SHA-256")
        java.security.DigestInputStream(app.assets.open("live-ru.zip"), hash).use { input ->
            zip.outputStream().use { input.copyTo(it) }
        }
        check(hash.digest().joinToString("") { "%02x".format(it) } == OfflineVoiceModel.SHA)
        ZipInputStream(zip.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val out = File(root,entry.name)
                require(out.canonicalPath.startsWith(root.canonicalPath + File.separator))
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { input.copyTo(it) }
                }
            }
        }
        zip.delete()
        check(File(dir,"am/final.mdl").isFile)
        ready.writeText("ok")
        return dir
    }

    // WebView owns the only microphone during a call. Inspect one bounded
    // prefix per utterance. Only glasses modes submit a bounded follow-up
    // clip of an approved request for independent camera authorization.
    suspend fun classify(
        input: ReceiveChannel<AddressSample>,
        ready: CompletableDeferred<Unit>,
        photo: (Int, Boolean) -> Unit,
        reply: (Int, Boolean) -> Unit
    ) = withContext(Dispatchers.IO) {
        lock.withLock {
            LibVosk.vosk_set_log_level(-1)
            Model(modelPath().path).use { model ->
                ready.complete(Unit)
                for ((ticket, encoded, completeRequest) in input) {
                    ensureActive()
                    val pcm = java.util.Base64.getDecoder().decode(encoded)
                    if(completeRequest) {
                        val approved=Recognizer(model,16000f).use { decoder ->
                            decoder.setWords(true)
                            val end=decoder.acceptWaveForm(pcm,pcm.size)
                            val result=JSONObject(if(end) decoder.result else decoder.finalResult)
                            GuideSpeech.parse(result)?.body?.let(GuideSpeech::wantsPhoto)==true
                        }
                        withContext(Dispatchers.Main) { photo(ticket,approved) }
                        continue
                    }
                    check(pcm.size == GuideWord.samples*2)
                    val allowed = Recognizer(model,16000f,GuideWord.grammar).use { recognizer ->
                        recognizer.setWords(true)
                        val complete = recognizer.acceptWaveForm(pcm,pcm.size)
                        GuideWord.accepts(JSONObject(if (complete) recognizer.result else recognizer.finalResult))
                    }
                    withContext(Dispatchers.Main) { reply(ticket,allowed) }
                }
            }
        }
    }

    /** One local decoder for the whole walk. Retain at most 21 seconds in RAM.
     * Each endpoint resets the Vosk word clock by constructing a fresh recognizer.
     * Only the time range of a verified addressed question can leave the phone. */
    suspend fun monitor(ready: () -> Unit, prefix: (Boolean) -> Unit,
                        silence: (Boolean) -> Unit, acknowledge: () -> Unit, deliver: (String, ShortArray) -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            LibVosk.vosk_set_log_level(-1)
            Model(modelPath().path).use { model ->
                check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
                val min = AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                check(min>0)
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,
                    AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(64000,min*4))
                val echo = runCatching { android.media.audiofx.AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
                try {
                    runCatching { echo?.setEnabled(true) }
                    mic.startRecording()
                    check(mic.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                    withContext(Dispatchers.Main) { ready() }
                    val frame = ShortArray(1600)
                    var quietSamples=0
                    var silent=false
                    val ring = com.artkashin.aiwalkingguide.voice.PcmRing(21*16000)
                    while(isActive) {
                        ring.clear()
                        Recognizer(model,16000f).use { decoder ->
                            decoder.setWords(true)
                            decoder.setEndpointerMode(Recognizer.EndpointerMode.SHORT)
                            var total=0L
                            var matches=0
                            var holding=false
                            while(isActive) {
                                val n=mic.read(frame,0,frame.size)
                                check(n>0)
                                // Only report transitions. No waveform or transcript leaves this check.
                                val signal=(0 until n).any { frame[it].toInt() !in -32..32 }
                                quietSamples=if(signal) 0 else minOf(160000,quietSamples+n)
                                if(silent!=(quietSamples>=160000)) {
                                    silent=quietSamples>=160000
                                    withContext(Dispatchers.Main) { silence(silent) }
                                }
                                total+=n
                                ring.add(frame,n)
                                if(decoder.acceptWaveForm(frame,n)) {
                                    val result=JSONObject(decoder.result)
                                    val utterance=GuideSpeech.parse(result)
                                    if(GuideSpeech.standalone(result)) {
                                        withContext(Dispatchers.Main) { acknowledge() }
                                    } else if(utterance!=null) {
                                        val samples=ring.snapshot()
                                        val offset=total-samples.size
                                        val start=(utterance.start*16000).toLong()-offset
                                        val end=(utterance.end*16000).toLong()-offset
                                        if(start>=0 && end>start && end<=samples.size) {
                                            val pcm=samples.copyOfRange((start.toInt()-960).coerceAtLeast(0),
                                                (end.toInt()+1600).coerceAtMost(samples.size))
                                            withContext(Dispatchers.Main) { deliver(utterance.body,pcm) }
                                        }
                                    }
                                    if(holding) withContext(Dispatchers.Main) { prefix(false) }
                                    break
                                }
                                val partial=JSONObject(decoder.partialResult).optString("partial")
                                matches=if(partial.substringBefore(' ')==GuideSpeech.WORD) matches+1 else 0
                                if(matches==2 && !holding) {
                                    holding=true
                                    withContext(Dispatchers.Main) { prefix(true) }
                                }
                                if(holding && matches==0) {
                                    holding=false
                                    withContext(Dispatchers.Main) { prefix(false) }
                                }
                            }
                        }
                    }
                } finally {
                    runCatching { mic.stop() }
                    echo?.release()
                    mic.release()
                }
            }
        }
    }

    // Standby in the legacy Live screen opens a session only on a standalone address.
    suspend fun listen(ready: () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            LibVosk.vosk_set_log_level(-1)
            Model(modelPath().path).use { model ->
                Recognizer(model,16000f).use { recognizer ->
                    recognizer.setWords(true)
                    recognizer.setEndpointerMode(Recognizer.EndpointerMode.SHORT)
                    check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
                    val min = AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                    check(min>0)
                    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,
                        AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(32000,min*2))
                    try {
                        recorder.startRecording()
                        check(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                        withContext(Dispatchers.Main) { ready() }
                        val frame = ShortArray(960)
                        while (isActive) {
                            val count = recorder.read(frame,0,frame.size)
                            check(count>0)
                            if (recognizer.acceptWaveForm(frame,count)) {
                                val result=JSONObject(recognizer.result)
                                if(result.optString("text")==GuideSpeech.WORD &&
                                    (result.optJSONArray("result")?.optJSONObject(0)?.optDouble("conf",0.0) ?: 0.0)>=0.8) break
                            }
                        }
                        ensureActive()
                    } finally {
                        runCatching { recorder.stop() }
                        recorder.release()
                    }
                }
            }
        }
    }
}
