package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

internal object GeminiSpeech {
    // Only quota errors share a status with the guide. Authentication failures here
    // must not invalidate the independent ChatGPT account.
    fun failure(status: Int, limit: GeminiLimit? = null) = when (status) {
        400 -> ServiceFailure("Gemini отклонил запрос. Проверьте ключ и выбранную модель.")
        401, 403 -> ServiceFailure("Нет доступа к Gemini TTS. Проверьте разрешения ключа и проекта в AI Studio.")
        404 -> ServiceFailure("Эта модель Gemini недоступна. Выберите другую модель.")
        429 -> ServiceFailure((limit ?: GeminiLimit.parse("", null)).explanation, 429)
        in 500..599 -> ServiceFailure("Gemini временно недоступен. Повторите позже или выберите офлайн-голос.")
        else -> ServiceFailure("Ошибка Gemini TTS (HTTP $status).")
    }

    // Keep dotted auth keys intact for the x-goog-api-key header.
    val keyFormat = Regex("""(?=.{20,256}$)[A-Za-z0-9_-]+(?:[.][A-Za-z0-9_-]+)*""")
    val models = listOf("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts")
    val voices = listOf("Kore", "Puck", "Zephyr", "Charon", "Fenrir")

    fun request(choice: SpeechChoice, text: String): JSONObject {
        require(choice.source == SpeechSource.GEMINI && choice.model in models && choice.voice in voices)
        require(text.isNotBlank())
        val style = if (choice.delivery == Delivery.RELAXED) "slow, calm and friendly" else "natural, conversational"
        val annotation = JSONObject().put("type", "speech_metadata").put("style", style)
        val part = JSONObject().put("type", "text").put("text", text).put("annotations", JSONArray().put(annotation))
        val turn = JSONObject().put("type", "user_input").put("content", JSONArray().put(part))
        return JSONObject().put("model", choice.model).put("store", false)
            .put("input", JSONArray().put(turn))
            .put("response_format", JSONObject().put("type", "audio").put("mime_type", "audio/wav"))
            .put("generation_config", JSONObject().put("speech_config",
                JSONArray().put(JSONObject().put("voice", choice.voice))))
    }

    fun decode(response: JSONObject): ByteArray {
        require(response.optString("status") == "completed")
        val steps = response.getJSONArray("steps")
        for (i in steps.length()-1 downTo 0) {
            val step = steps.getJSONObject(i)
            if (step.optString("type") != "model_output") continue
            val parts = step.getJSONArray("content")
            for (j in parts.length()-1 downTo 0) {
                val part = parts.getJSONObject(j)
                if (part.optString("type") != "audio") continue
                val wav = Base64.getDecoder().decode(part.getString("data"))
                require(wav.size > 44 && String(wav,0,4,Charsets.US_ASCII) == "RIFF" &&
                    String(wav,8,4,Charsets.US_ASCII) == "WAVE")
                return wav
            }
        }
        throw ServiceFailure("Gemini не вернул звук.")
    }
}

internal class ExperimentalGemini : SpeechProvider {
    @Volatile private var credential: String? = null
    @Volatile private var pending: HttpsURLConnection? = null
    private val attempts = kotlinx.coroutines.flow.MutableStateFlow(0)
    val requests = attempts.asStateFlow()
    private val warning = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val restriction = warning.asStateFlow()
    @Volatile private var retryAt = 0L
    private val authorized = kotlinx.coroutines.flow.MutableStateFlow(false)
    val authorization = authorized.asStateFlow()
    val enabled get() = authorized.value

    fun enable(key: String, consent: Boolean) {
        require(consent && GeminiSpeech.keyFormat.matches(key))
        attempts.value = 0
        warning.value = null
        retryAt = 0L
        credential = key
        authorized.value = true
    }
    fun disable() {
        credential = null
        authorized.value = false
        cancel()
    }
    override fun cancel() { pending?.disconnect() }

    override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
        val key = credential ?: throw ServiceFailure("Gemini TTS выключен.")
        val remaining = retryAt - android.os.SystemClock.elapsedRealtime()
        if (remaining > 0) throw ServiceFailure("Gemini TTS временно ограничен. Повторите через ${(remaining + 999) / 1000} с.", 429)
        val payload = GeminiSpeech.request(choice, approvedText).toString().toByteArray()
        withContext(Dispatchers.IO) {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/interactions")
                .openConnection() as HttpsURLConnection
            pending = c
            try {
                c.instanceFollowRedirects = false
                c.useCaches = false
                c.connectTimeout = 12_000
                c.readTimeout = 60_000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setFixedLengthStreamingMode(payload.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                ensureActive()
                if (credential !== key) throw CancellationException()
                attempts.value += 1
                c.outputStream.use { it.write(payload) }
                val status = c.responseCode
                if (status == 429) {
                    val body = runCatching { c.errorStream?.bufferedReader()?.use { reader ->
                        val buffer = CharArray(16384)
                        var used = 0
                        while (used < buffer.size) {
                            val count = reader.read(buffer, used, buffer.size - used)
                            if (count <= 0) break
                            used += count
                        }
                        String(buffer, 0, used)
                    } }.getOrNull().orEmpty()
                    ensureActive()
                    if (credential !== key) throw CancellationException()
                    val limit = GeminiLimit.parse(body, c.getHeaderField("Retry-After"))
                    retryAt = android.os.SystemClock.elapsedRealtime() + (limit.seconds ?: 60) * 1000L
                    warning.value = limit.explanation
                    throw GeminiSpeech.failure(status, limit)
                }
                if (status !in 200..299) throw GeminiSpeech.failure(status)
                warning.value = null
                val bytes = ByteArrayOutputStream()
                c.inputStream.use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(bytes.size() + n <= 16 * 1024 * 1024)
                        bytes.write(buffer,0,n)
                    }
                }
                ensureActive()
                if (credential !== key) throw CancellationException()
                output.writeBytes(GeminiSpeech.decode(JSONObject(bytes.toString("UTF-8"))))
            } catch (e: CancellationException) { throw e }
            catch (e: ServiceFailure) { throw e }
            catch (_: Exception) { throw ServiceFailure("Не удалось получить звук Gemini. Проверьте сеть или выберите офлайн-голос.") }
            finally { pending = null; c.disconnect() }
        }
    }
}
