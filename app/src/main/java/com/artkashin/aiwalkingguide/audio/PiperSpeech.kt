package com.artkashin.aiwalkingguide.audio

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.io.File

internal val dmitri = SpeechChoice(SpeechSource.PIPER, "ru_RU-dmitri-medium-int8-v1", "Дмитрий", Delivery.NORMAL)

/** A single application-wide native instance. eSpeak needs its own real data directory. */
internal class PiperSpeech(private val context: Context) : SpeechProvider {
    private val engine by lazy {
        val root = "vits-piper-ru_RU-dmitri-medium-int8"
        val target = File(context.noBackupFilesDir, dmitri.model)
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
        val model = OfflineTtsVitsModelConfig(model = "$root/ru_RU-dmitri-medium.onnx",
            tokens = "$root/tokens.txt", dataDir = target.absolutePath)
        OfflineTts(context.assets, OfflineTtsConfig(model = OfflineTtsModelConfig(vits = model, numThreads = 2)))
    }

    override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
        withContext(Dispatchers.Default) {
            val job = currentCoroutineContext().job
            val audio = engine.generateWithCallback(approvedText, speed = choice.delivery.rate) {
                if (job.isActive) 1 else 0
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
