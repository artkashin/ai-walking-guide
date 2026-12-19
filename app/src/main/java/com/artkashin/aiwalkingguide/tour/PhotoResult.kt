package com.artkashin.aiwalkingguide.tour

import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

internal fun photoResult(raw: String, venue: String, zoo: Boolean, position: Position?): Pair<Poi?, String> {
    val json = JSONObject(raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
    val title = json.getString("title").trim()
    val facts = json.getString("facts").trim()
    require(title.isNotEmpty() && facts.isNotEmpty())
    val name = if (zoo) title else listOf(title, json.optString("artist").trim())
        .filter { it.isNotBlank() && !it.equals("неизвестно", true) && it != "null" }.joinToString(" — ").ifBlank { title }
    val confidence = json.optString("confidence").lowercase(Locale.ROOT)
    val level = when (confidence) {
        "high" -> "высокая"
        "medium" -> "средняя"
        else -> return null to "Не удалось уверенно определить объект.\n$facts\nСнимите табличку или попробуйте другой ракурс."
    }
    val identity = "$zoo|$venue|$name".lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    val evidence = StoryPrompts.evidence(facts, json.optString("observations"), json.optString("context"), confidence)
    val place = Poi((if (zoo) "art:zoo:" else "art:") + hash, name, position ?: Position(0.0, 0.0),
        evidence, "Фото пользователя, гипотеза ChatGPT. Сверьте с табличкой.")
    return place to "$name\nУверенность модели — $level. Сверьте с табличкой.\n$facts"
}
