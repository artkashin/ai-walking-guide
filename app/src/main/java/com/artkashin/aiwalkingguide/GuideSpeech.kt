package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.voice.VoiceCommands
import org.json.JSONObject

/** All matches are anchored. Mentioning a command in a question never discards a story. */
internal object GuideSpeech {
    enum class Intent { SKIP, PAUSE, RESUME, QUESTION }
    const val WORD = "гид"
    fun body(text: String): String? {
        val normalized = VoiceCommands.normalize(text)
        return normalized.takeIf { it.startsWith("$WORD ") }?.substringAfter(' ')
    }

    // A question about a place, a photo already taken or a request to look up
    // opening times is not consent for a new exposure.
    private val cameraCommand=Regex("""^(?:(?:пожалуйста|давай|сейчас|можешь|можете) )*(?:посмотри(?:те)?|взгляни(?:те)?|сфотографируй(?:те)?|сфоткай(?:те)?|сделай(?:те)? (?:один |новый )?(?:фото|снимок|кадр|фотографию))(?: |$)""")
    private val lookup=Regex("""(?:^| )(?:на карте|на картах|в карте|по карте|на часах|сколько времени|который час|в гугле|в расписании|в телефон|на фото|на снимке|в интернете|в сети|в базе|на сайте|отзывы|рейтинг|расписание|погоду|часы работы|цены|новости|маршрут|не снимай|не фотографируй|без фото|без камеры)(?: |$)""")
    fun wantsPhoto(body:String):Boolean {
        val text=VoiceCommands.normalize(body)
        return cameraCommand.containsMatchIn(text) && !lookup.containsMatchIn(text)
    }

    fun intent(body:String) = when(VoiceCommands.normalize(body).removePrefix("пожалуйста ").removeSuffix(" пожалуйста")) {
        "не интересно", "неинтересно", "мне не интересно", "мне неинтересно",
        "остановись", "останови рассказ", "пропусти", "пропусти рассказ", "стоп" -> Intent.SKIP
        "пауза", "подожди", "поставь на паузу" -> Intent.PAUSE
        "продолжай", "продолжи", "продолжай рассказ", "продолжи рассказ" -> Intent.RESUME
        else -> Intent.QUESTION
    }

    // Separate from questions. An isolated call never authorizes forwarding audio.
    fun standalone(result:JSONObject):Boolean {
        if(VoiceCommands.normalize(result.optString("text"))!=WORD) return false
        val words=result.optJSONArray("result") ?: return false
        if(words.length()!=1) return false
        val word=words.optJSONObject(0) ?: return false
        val start=word.optDouble("start",-1.0)
        return word.optString("word")==WORD && word.optDouble("conf",0.0) in 0.8..1.0 &&
            start>=0 && word.optDouble("end",-1.0)-start in 0.12..1.2
    }

    // A check only sends a fixed response request, never the input clip.
    // It does not depend on usable PCM word offsets or the general question gate.
    fun soundCheck(result:JSONObject):Boolean {
        if(standalone(result)) return true
        val words=result.optJSONArray("result") ?: return false
        val text=VoiceCommands.normalize(result.optString("text"))
        if(text !in setOf("гид ты меня слышишь","гид меня слышишь","гид слышишь меня")) return false
        val first=words.optJSONObject(0) ?: return false
        return first.optString("word")==WORD && first.optDouble("conf",0.0) in 0.8..1.0
    }

    data class Utterance(val body:String, val start:Double, val end:Double)
    fun parse(result:JSONObject): Utterance? {
        val body = body(result.optString("text")) ?: return null
        val words = result.optJSONArray("result") ?: return null
        val first = words.optJSONObject(0) ?: return null
        if(words.length()<2 || first.optString("word")!=WORD || first.optDouble("conf",0.0) !in 0.80..1.0) return null
        val start = first.optDouble("start")
        val end = words.optJSONObject(words.length()-1)?.optDouble("end") ?: return null
        if(!start.isFinite() || start<0 || end-start !in 0.15..19.5) return null
        val min = if(intent(body)==Intent.QUESTION) 0.45 else 0.80
        val confidence = (1 until words.length()).map { words.optJSONObject(it)?.optDouble("conf",0.0) ?: 0.0 }
        if(confidence.average() !in min..1.0 || (intent(body)!=Intent.QUESTION && confidence.any { it<0.65 })) return null
        return Utterance(body,start,end)
    }
}
