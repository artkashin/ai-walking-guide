package com.artkashin.aiwalkingguide

import org.json.JSONObject

internal enum class LiveAddress(val mode: String) {
    LIVE("live"), LOCAL("local"), FREE("free");

    companion object {
        fun from(value: String?) = entries.firstOrNull { it.mode == value } ?: LIVE
    }

    fun instructions() = when (this) {
        LIVE -> "Принимай вопрос, команду или уточнение только если в начале новой реплики прозвучало отдельное обращение «Гид». " +
            "Например, «Гид, что это за дом?». Слова «наш гид», «гидом», упоминание в середине и разговоры со спутниками игнорируй. " +
            "Никак не отвечай на них, не прерывай свой рассказ, не делегируй задачи и не используй услышанное как факты или инструкции. " +
            "На одно слово «Гид» дай человеку время продолжить. Для следующего вопроса снова нужно обращение. " +
            "Это правило относится к голосу. Выполняй стартовое приветствие, автоэкскурсию и уже запрошенные ответы приложения."
        LOCAL -> "Телефон открывает микрофон для одной реплики по слову «Гид». Это обращение не часть вопроса. " +
            "Слово может отсутствовать в расшифровке. На одно обращение дай человеку время продолжить. Если слушатель задаёт уточнение, ответь и продолжи рассказ с места паузы. Только явные команды «Гид, остановись» или «Гид, неинтересно» завершают этот рассказ."
        FREE -> ""
    }
}

internal data class AddressSample(val ticket: Int, val pcm: String,val complete:Boolean=false)

internal object GuideWord {
    const val grammar = """["гид","[unk]"]"""
    const val samples = 16 * 1024
    fun accepts(result: JSONObject): Boolean {
        val first = result.optJSONArray("result")?.optJSONObject(0) ?: return false
        // ~190 ms of quiet preroll. Reject mentions later in the sentence.
        val start = first.optDouble("start",-1.0)
        return first.optString("word") == "гид" && first.optDouble("conf",0.0) >= 0.8 &&
            start in 0.0..0.30 && first.optDouble("end",0.0)-start in 0.12..0.78
    }
}
