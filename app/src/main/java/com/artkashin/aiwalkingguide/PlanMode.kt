package com.artkashin.aiwalkingguide

import org.json.JSONObject

/** A plan attempt never looks up a project key, retries, or changes transport. */
internal enum class PlanMode(val wire: String, val glasses: Boolean, val turns: Boolean) {
    REALTIME("realtime", false, false),
    REALTIME_CAMERA("realtime_camera", true, false),
    VOICE("plan_voice", false, false),
    LIVE_CAMERA("plan_camera", true, false),
    PHOTO("plan_photo", true, true),
    SPEECH("plan_speech", false, true);

    val realtime get() = this == REALTIME || this == REALTIME_CAMERA

    fun accepts(group: Boolean, background: Boolean, auto: Boolean, immediate: Boolean,
                gps: Boolean, share: Boolean, web: Boolean) =
        !group && !background && !auto && immediate && gps == glasses && share == glasses && !web

    companion object {
        fun from(name: String) = entries.firstOrNull { it.wire == name }
        fun isProjectMode(name: String) = name in setOf("live","local","free","m02s","catalog","catalog_online")
        fun validAccess(value: String) = value.isNotBlank() && !value.startsWith("sk-") &&
            value.length <= 32768 && value.all { it.code in 33..126 }

        fun rejection(status: Int, raw: String): String {
            val code = runCatching { JSONObject(raw).optJSONObject("error")?.optString("code") }.getOrNull()
            val reason = when (code) {
                "subscription_sharing_route_not_supported", "subscription_sharing_unsupported_capability" ->
                    "Этот режим недоступен через вход ChatGPT."
                "subscription_sharing_usage_limit_exceeded" -> "Исчерпан лимит подписки для приложения."
                "model_not_found" -> "Модель недоступна для аккаунта."
                else -> when (status) {
                    401 -> "Проверьте вход и разрешение подписки в настройках гида."
                    403 -> "Сервис отклонил доступ."
                    429 -> "Достигнут лимит запросов."
                    else -> "Не удалось выполнить запрос."
                }
            }
            return "ChatGPT OAuth · HTTP $status. $reason Ключ API не использован."
        }
    }
}
