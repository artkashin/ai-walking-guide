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

internal object WakePhrase {
    // In the bundled Russian model the two spellings compete for the same
    // acoustics and split the confidence. Use one pronunciation and give the
    // decoder explicit alternatives for near misses. Only matches() can wake.
    const val grammar = """["окей лайф","окей лайк","окей ладно","окей давай","окей алиса","окей гугл","[unk]"]"""
    fun matches(result: JSONObject): Boolean {
        val words = result.optJSONArray("result") ?: return false
        // Vosk can include one leading/trailing noise token outdoors.
        val offset = if (words.optJSONObject(0)?.optString("word") == "[unk]") 1 else 0
        val end = words.length() - if (words.optJSONObject(words.length()-1)?.optString("word") == "[unk]") 1 else 0
        if (end-offset != 2) return false
        val first = words.optJSONObject(offset) ?: return false
        val second = words.optJSONObject(offset+1) ?: return false
        return first.optString("word") == "окей" && second.optString("word") in setOf("лайв","лайф") &&
            first.optDouble("conf",0.0) >= 0.75 && second.optDouble("conf",0.0) >= 0.68 &&
            second.optDouble("end",0.0) - first.optDouble("start",0.0) in 0.32..2.0
    }
}

/** CPU-local recognizer. Never create a peer or a network request on this path. */
internal class LiveWake(private val app: Context) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    suspend fun question(listening: suspend () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            com.artkashin.aiwalkingguide.voice.recordQuestion(app,listening,modelPath())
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
    // prefix per utterance on a worker thread, never the full conversation.
    suspend fun classify(
        input: ReceiveChannel<AddressSample>,
        ready: CompletableDeferred<Unit>,
        reply: (Int, Boolean) -> Unit
    ) = withContext(Dispatchers.IO) {
        lock.withLock {
            LibVosk.vosk_set_log_level(-1)
            Model(modelPath().path).use { model ->
                ready.complete(Unit)
                for ((ticket, encoded) in input) {
                    ensureActive()
                    val pcm = java.util.Base64.getDecoder().decode(encoded)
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

    suspend fun listen(ready: () -> Unit) = withContext(Dispatchers.IO) {
        lock.lock()
        try {
            LibVosk.vosk_set_log_level(-1)
            Model(modelPath().path).use { model ->
                Recognizer(model,16000f,WakePhrase.grammar).use { recognizer ->
                    recognizer.setWords(true)
                    recognizer.setEndpointerMode(Recognizer.EndpointerMode.SHORT)
                    ensureActive()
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
                            if (recognizer.acceptWaveForm(frame,count) && WakePhrase.matches(JSONObject(recognizer.result))) break
                        }
                        ensureActive()
                    } finally {
                        runCatching { recorder.stop() }
                        recorder.release()
                    }
                }
            }
        } finally { lock.unlock() }
    }
}
