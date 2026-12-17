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
    private val ready = CompletableDeferred<Unit>()
    private val jobs = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val tts = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) ready.complete(Unit)
        else ready.completeExceptionally(ServiceFailure("Синтез речи недоступен."))
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { jobs.remove(id)?.complete(Unit) }
            @Deprecated("Android compatibility")
            override fun onError(id: String?) {
                jobs.remove(id)?.completeExceptionally(ServiceFailure("Не удалось создать звук."))
            }
            override fun onStop(id: String?, interrupted: Boolean) { onError(id) }
        })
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
        installed().sortedBy { it.name }.map {
            SpeechChoice(SpeechSource.ANDROID, tts.defaultEngine, it.name, Delivery.NORMAL, it.locale.toLanguageTag())
        }
    } catch (_: ServiceFailure) { emptyList() }
      catch (_: TimeoutCancellationException) { emptyList() }

    suspend fun selected(): SpeechChoice? {
        val saved = choice ?: return null
        return options().find { it.model == saved.model && it.voice == saved.voice }?.copy(delivery = saved.delivery)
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
