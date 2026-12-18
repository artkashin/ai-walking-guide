package com.artkashin.aiwalkingguide.audio

import org.json.JSONObject

/** Only allowlisted quota classifications and bounded delays leave the parser. */
internal data class GeminiLimit(val reason: String, val seconds: Int?) {
    val explanation: String
        get() = "Gemini TTS (429). $reason " +
            (seconds?.let { "Повторите через $it с." } ?: "Проверьте лимиты модели в AI Studio.") +
            " Можно выбрать офлайн-голос."

    companion object {
        fun parse(body: String, retryAfter: String?): GeminiLimit {
            var seconds = retryAfter?.toIntOrNull()?.takeIf { it in 1..86400 }
            val details = runCatching { JSONObject(body).optJSONObject("error")?.optJSONArray("details") }.getOrNull()
            val reasons = linkedSetOf<String>()
            for (i in 0 until (details?.length() ?: 0)) {
                val detail = details?.optJSONObject(i) ?: continue
                val delay = detail.optString("retryDelay").removeSuffix("s").toDoubleOrNull()
                if (seconds == null && delay != null && delay > 0 && delay <= 86400)
                    seconds = kotlin.math.ceil(delay).toInt()
                val violations = detail.optJSONArray("violations") ?: continue
                for (j in 0 until violations.length()) {
                    val v = violations.optJSONObject(j) ?: continue
                    val key = (v.optString("quotaId") + v.optString("quotaMetric")).lowercase().replace("_", "")
                    val unit = when {
                        "token" in key -> "токенов"
                        "request" in key -> "запросов"
                        else -> "использования"
                    }
                    when {
                        v.optString("quotaValue") == "0" -> reasons.add("Для этой модели квота равна нулю.")
                        "perday" in key -> reasons.add("Достигнут дневной лимит $unit.")
                        "perminute" in key -> reasons.add("Достигнут минутный лимит $unit.")
                    }
                }
            }
            return GeminiLimit(reasons.joinToString(" ").ifBlank { "Google не уточнил вид ограничения." }, seconds)
        }
    }
}
