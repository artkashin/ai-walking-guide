package com.artkashin.aiwalkingguide.audio

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.io.File

internal val dmitri = SpeechChoice(SpeechSource.PIPER, "ru_RU-dmitri-medium-int8-v1", "Дмитрий", Delivery.NORMAL)

internal val ruslan = SpeechChoice(SpeechSource.PIPER, "ru_RU-ruslan-medium-int8-v1", "Руслан", Delivery.NORMAL)
internal val bundledVoices = listOf(dmitri, ruslan)

/** A single application-wide native instance. eSpeak needs its own real data directory. */
internal class PiperSpeech(private val context: Context) : SpeechProvider {
    private var activeModel = ""
    private var engine: OfflineTts? = null

    @Synchronized fun release() {
        engine?.release()
        engine = null
    }

    private fun load(choice: SpeechChoice): OfflineTts {
        if (choice.model == activeModel) engine?.let { return it }
        release()
        val root = "vits-piper-ru_RU-dmitri-medium-int8"
        val target = File(context.noBackupFilesDir, "piper-v1/espeak-ng-data")
        target.parentFile!!.mkdirs()
        if (!target.isDirectory) {
            val temp = File(context.noBackupFilesDir, "piper-install")
            temp.deleteRecursively()
            fun copy(path: String, out: File) {
                val children = context.assets.list(path).orEmpty()
                if (children.isEmpty()) {
                    context.assets.open(path).use { input -> out.outputStream().use { input.copyTo(it) } }
                } else {
                    check(out.mkdirs())
                    children.forEach { copy("$path/$it", File(out, it)) }
                }
            }
            copy("$root/espeak-ng-data", temp)
            check(temp.renameTo(target))
        }
        val name = if (choice.model == ruslan.model) "ru_RU-ruslan-medium" else "ru_RU-dmitri-medium"
        val folder = "vits-piper-$name-int8"
        val model = OfflineTtsVitsModelConfig(model = "$folder/$name.onnx",
            tokens = "$folder/tokens.txt", dataDir = target.absolutePath)
        return OfflineTts(context.assets, OfflineTtsConfig(model = OfflineTtsModelConfig(vits = model, numThreads = 2))).also {
            activeModel = choice.model
            engine = it
        }
    }

    override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
        withContext(Dispatchers.Default) {
            val job = currentCoroutineContext().job
            val audio = synchronized(this@PiperSpeech) {
                job.ensureActive()
                // Avoid the JNI callback ABI (Kotlin lambdas may lack the expected boxed invoke method).
                // Cancellation is checked between the short chunks and before publishing the WAV.
                load(choice).generate(approvedText, speed = choice.delivery.rate)
            }
            ensureActive()
            check(audio.samples.isNotEmpty() && audio.save(output.absolutePath))
        }
    }
}

internal suspend fun <T> offlinePlayback(neural: suspend () -> T, system: suspend () -> T): T =
    try { neural() }
    catch (e: CancellationException) { throw e }
    catch (_: LinkageError) { system() }
    catch (_: Exception) { currentCoroutineContext().ensureActive(); system() }
