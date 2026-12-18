package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.net.ServiceFailure
import java.io.File

internal enum class SpeechSource { ANDROID, GEMINI, PIPER }
internal enum class Delivery(val rate: Float, val label: String) {
    NORMAL(1f, "Обычный"), RELAXED(.88f, "Спокойный")
}

internal data class SpeechChoice(
    val source: SpeechSource,
    val model: String,
    val voice: String,
    val delivery: Delivery,
    val locale: String = "ru-RU"
)

internal interface SpeechProvider {
    suspend fun synthesize(choice: SpeechChoice, approvedText: String, output: File)
    fun cancel() {}
}


internal class SpeechProviders(
    private val android: SpeechProvider,
    private val gemini: SpeechProvider = ExperimentalGemini(),
    private val piper: SpeechProvider? = null
) {
    fun select(choice: SpeechChoice?, consent: Boolean = false): SpeechProvider = when (choice?.source) {
        null -> throw ServiceFailure("Выберите голос в настройках гида.")
        SpeechSource.ANDROID -> android
        SpeechSource.PIPER -> piper ?: throw ServiceFailure("Локальная нейросеть недоступна.")
        SpeechSource.GEMINI -> if (consent) gemini else throw ServiceFailure("Нет согласия на облачную озвучку.")
    }
}

internal class Preview {
    private var generation = 0L
    suspend fun start(prepare: suspend () -> List<File>, play: (List<File>) -> Unit) {
        val token = ++generation
        val files = prepare()
        if (token == generation) play(files)
    }
    fun cancel() { generation++ }
}

internal const val SAMPLE = "Мы в Оденсе. Здесь, на острове Фюн, 2 апреля 1805 года родился Ханс Кристиан Андерсен."
internal const val EXTENDED = SAMPLE + " Давайте немного замедлим шаг. Присмотритесь к кирпичной кладке собора Святого Кнуда, по-датски Sankt Knuds Kirke. Заметили стрельчатые арки? А теперь переведите взгляд выше. В готической архитектуре вертикальные линии ведут взгляд от основания здания к сводам. Представьте, как меняется свет на красном кирпиче, когда из-за облаков выходит солнце. Если захотите сделать паузу, я подожду."

// A comparison changes only the draft. The narrator is updated by an explicit action.
internal data class VoiceDraft(val local: SpeechChoice?, val gemini: SpeechChoice?, val source: SpeechSource) {
    val current get() = if (source == SpeechSource.GEMINI) gemini else local

    fun pick(choice: SpeechChoice): VoiceDraft = when (choice.source) {
        SpeechSource.ANDROID, SpeechSource.PIPER -> copy(local = choice, source = choice.source)
        SpeechSource.GEMINI -> copy(gemini = choice, source = choice.source)
    }
}

internal fun SpeechChoice.description() =
    (when (source) { SpeechSource.ANDROID -> "Android"; SpeechSource.PIPER -> "Piper"; SpeechSource.GEMINI -> "Gemini" }) + " · $voice · ${delivery.label}"
