package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import com.artkashin.aiwalkingguide.tour.SpeechChunks
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest

internal data class SpeechDiagnostics(
    val preparationMs: Long = 0, val hits: Int = 0, val failures: Int = 0,
    val quotaFailures: Int = 0, val generatedMs: Long = 0, val inputCharacters: Long = 0,
    val reportedTokens: Long? = null
)

/** Main dispatcher only. Arrival transfers ownership of the running task to the player. */
internal class NextStory<T>(private val scope: CoroutineScope) {
    private var key: String? = null
    private var job: Deferred<Result<T>>? = null

    val activeKey get() = key?.takeIf { job?.isActive == true }

    fun offer(id: String, work: suspend () -> T) {
        if (key == id) return
        cancel()
        key = id
        job = scope.async {
            try { Result.success(work()) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }
    }

    fun claim(id: String): Deferred<Result<T>>? {
        if (id != key) return null
        key = null
        return job.also { job = null }
    }

    fun cancel() {
        key = null
        job?.cancel()
        job = null
    }
}

/** A single writer also serializes changes to Android TTS voice and speed. */
internal class SpeechPreparation(
    private val directory: File,
    private val duration: (File) -> Long,
    private val budget: Long = 100L * 1024 * 1024
) {
    private val writer = Mutex()
    var pinned: Set<File> = emptySet()
    var diagnostics = SpeechDiagnostics()
        private set

    private fun key(choice: SpeechChoice, version: Int, text: String): String {
        val fields = listOf(choice.source.name, choice.model, version.toString(), choice.voice, choice.locale,
            choice.delivery.name, choice.delivery.rate.toString(), "pitch1-v2", text)
        val data = fields.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    // A playback lookup can never invoke a provider, even for an incomplete recording.
    suspend fun cached(choice: SpeechChoice, version: Int, text: String): List<Pair<File, Long>>? =
        withContext(Dispatchers.IO) {
            writer.withLock {
                val chunks = SpeechChunks.split(text, 1800)
                if (chunks.isEmpty()) return@withLock null
                chunks.map { chunk ->
                    val file = File(directory, key(choice, version, chunk) + ".wav")
                    val ms = validate(file)
                    if (ms <= 0) return@withLock null
                    file to ms
                }
            }
        }

    suspend fun prepare(choice: SpeechChoice, version: Int, text: String, provider: SpeechProvider,
                        limit: Int = 1800): List<Pair<File, Long>> = writer.withLock {
        val started = System.nanoTime()
        val playlist = mutableListOf<Pair<File, Long>>()
        try {
            for (chunk in SpeechChunks.split(text, limit)) {
                currentCoroutineContext().ensureActive()
                val file = File(directory, key(choice, version, chunk) + ".wav")
                var ms = withContext(Dispatchers.IO) { validate(file) }
                if (ms > 0) {
                    diagnostics = diagnostics.copy(hits = diagnostics.hits + 1)
                } else {
                    file.delete()
                    val temp = File.createTempFile("tts-", ".part", directory)
                    try {
                        provider.synthesize(choice, chunk, temp)
                        ms = withContext(Dispatchers.IO) { validate(temp) }
                        currentCoroutineContext().ensureActive()
                        if (ms <= 0 || !temp.renameTo(file)) throw ServiceFailure("Запись повреждена. Повторите озвучку.")
                        diagnostics = diagnostics.copy(generatedMs = diagnostics.generatedMs + ms,
                            inputCharacters = diagnostics.inputCharacters + chunk.length)
                    } finally { temp.delete() }
                }
                file.setLastModified(System.currentTimeMillis())
                playlist.add(file to ms)
                trim(pinned + playlist.map { it.first })
            }
            if (playlist.isEmpty()) throw ServiceFailure("Нет текста для озвучки.")
            playlist
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val quota = (e as? ServiceFailure)?.httpStatus == 429
            diagnostics = diagnostics.copy(failures = diagnostics.failures + 1,
                quotaFailures = diagnostics.quotaFailures + if (quota) 1 else 0)
            trim(pinned)
            throw e
        } finally {
            diagnostics = diagnostics.copy(preparationMs = (System.nanoTime() - started) / 1_000_000)
        }
    }

    private fun validate(file: File): Long = if (file.length() < 64L) 0 else duration(file)

    private fun trim(keep: Set<File>) {
        val entries = directory.listFiles().orEmpty().filter { it.extension == "wav" }
        var size = entries.sumOf { it.length() }
        if (size <= budget) return
        for (f in entries.sortedBy { it.lastModified() }) {
            if (f in keep) continue
            val bytes = f.length()
            if (f.delete()) size -= bytes
            if (size <= budget) return
        }
        throw ServiceFailure("Недостаточно места для озвучки. Выберите более короткий рассказ.")
    }
}
