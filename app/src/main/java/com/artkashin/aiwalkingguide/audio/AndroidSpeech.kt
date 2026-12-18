package com.artkashin.aiwalkingguide.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.artkashin.aiwalkingguide.net.ServiceFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class AndroidSpeech(private val context: Context) : SpeechProvider {
    private val prefs = context.getSharedPreferences("speech-settings", Context.MODE_PRIVATE)
    private var ready = CompletableDeferred<Unit>()
    private val jobs = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private var tts = connect(ready)
    private fun connect(signal: CompletableDeferred<Unit>) = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) signal.complete(Unit)
        else signal.completeExceptionally(ServiceFailure("Синтез речи недоступен."))
    }.apply {
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { jobs.remove(id)?.complete(Unit) }
            @Deprecated("Android compatibility")
            override fun onError(id: String?) {
                jobs.remove(id)?.completeExceptionally(ServiceFailure("Не удалось создать звук."))
            }
            override fun onStop(id: String?, interrupted: Boolean) { onError(id) }
        })
    }

    fun reconnect() {
        cancel()
        tts.shutdown()
        ready.cancel()
        ready = CompletableDeferred()
        tts = connect(ready)
    }

    var choice: SpeechChoice?
        get() {
            if (prefs.getString("source", null) != SpeechSource.ANDROID.name) return null
            val engine = prefs.getString("engine", null) ?: return null
            val voice = prefs.getString("voice", null) ?: return null
            val style = Delivery.entries.find { it.name == prefs.getString("delivery", null) } ?: return null
            return SpeechChoice(SpeechSource.ANDROID, engine, voice, style)
        }
        set(value) {
            require(value?.source == SpeechSource.ANDROID)
            prefs.edit().putString("source", value!!.source.name).putString("engine", value.model)
                .putString("voice", value.voice).putString("delivery", value.delivery.name).apply()
        }

    private fun installed() = tts.voices.orEmpty().filter {
        it.locale.language == "ru" && !it.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
    }

    suspend fun options(): List<SpeechChoice> = try {
        withTimeout(15_000) { ready.await() }
        val engine = tts.defaultEngine ?: throw ServiceFailure("Нет движка синтеза речи.")
        installed().sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale.country == "RU" }
            .thenByDescending { it.quality }.thenBy { it.latency }.thenBy { it.name }).map {
            SpeechChoice(SpeechSource.ANDROID, engine, it.name, Delivery.NORMAL, it.locale.toLanguageTag())
        }
    } catch (_: ServiceFailure) { emptyList() }
      catch (_: TimeoutCancellationException) { emptyList() }

    suspend fun selected(): SpeechChoice? {
        val available = options()
        val saved = choice
        val resolved = offlineChoice(available, saved) ?: return null
        if (saved != resolved) choice = resolved
        return resolved
    }

    fun version(engine: String): Int = try {
        context.packageManager.getPackageInfo(engine, 0).versionCode
    } catch (_: Exception) { 0 }

    override suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File) {
        val voice = installed().firstOrNull { it.name == choice.voice && it.locale.toLanguageTag() == choice.locale }
            ?: throw ServiceFailure("Установите выбранный русский голос.")
        if (tts.defaultEngine != choice.model || tts.setVoice(voice) != TextToSpeech.SUCCESS ||
            tts.voice?.name != voice.name || tts.voice?.isNetworkConnectionRequired != false ||
            tts.setSpeechRate(choice.delivery.rate) != TextToSpeech.SUCCESS || tts.setPitch(1f) != TextToSpeech.SUCCESS)
            throw ServiceFailure("Не удалось включить выбранный офлайн-голос.")
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        jobs[id] = done
        try {
            if (tts.synthesizeToFile(approvedText, Bundle(), output, id) != TextToSpeech.SUCCESS)
                throw ServiceFailure("Синтез речи не запустился.")
            withTimeout(90_000) { done.await() }
        } catch (_: TimeoutCancellationException) {
            throw ServiceFailure("Время ожидания озвучки истекло. Повторите рассказ.")
        } finally {
            jobs.remove(id)
            if (!done.isCompleted) tts.stop()
        }
    }

    override fun cancel() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        tts.stop()
    }

    fun release() = tts.shutdown()
}


// Only installed, offline Russian Android voices enter this ordered list.
internal fun offlineChoice(available: List<SpeechChoice>, saved: SpeechChoice?): SpeechChoice? {
    val local = available.filter { it.source == SpeechSource.ANDROID && it.locale.substringBefore('-') == "ru" }
    return (local.find { it.model == saved?.model && it.voice == saved.voice } ?: local.firstOrNull())
        ?.copy(delivery = saved?.delivery ?: Delivery.NORMAL)
}
