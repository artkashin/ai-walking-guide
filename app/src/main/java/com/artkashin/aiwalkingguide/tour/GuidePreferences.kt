package com.artkashin.aiwalkingguide.tour

import android.content.SharedPreferences
import androidx.core.content.edit
import com.artkashin.aiwalkingguide.audio.PlaybackPhase

internal class GuidePreferences(private val preferences: SharedPreferences) {
    var autoMetres: Int
        get() = preferences.getInt("auto-metres", GuidePolicy.AUTO_METRES)
            .takeIf { it in GuidePolicy.autoRadii } ?: GuidePolicy.AUTO_METRES
        set(value) {
            require(value in GuidePolicy.autoRadii)
            preferences.edit { putInt("auto-metres", value) }
        }

    var detail: String
        get() = preferences.getString("narration-detail", "Обычный") ?: "Обычный"
        set(value) { preferences.edit { putString("narration-detail", value) } }

    fun model(account: String?): String? = account?.let { preferences.getString("model:$it", null) }

    fun saveModel(account: String?, model: String) {
        if (account != null && model.isNotBlank()) preferences.edit { putString("model:$account", model) }
    }
}

internal enum class InferenceBlocker { REPLAY, ACCOUNT, PLAN, MODEL_LOADING, MODEL, CREDITS }

internal val GuideState.inferenceBlocker: InferenceBlocker?
    get() = when {
        replay -> InferenceBlocker.REPLAY
        !connected || accountNeedsLogin -> InferenceBlocker.ACCOUNT
        !planEnabled -> InferenceBlocker.PLAN
        modelsLoading && model.isBlank() -> InferenceBlocker.MODEL_LOADING
        model.isBlank() -> InferenceBlocker.MODEL
        !creditsDisabled -> InferenceBlocker.CREDITS
        else -> null
    }

internal val GuideState.canAutoNarrate: Boolean
    get() = active && !detour && automatic && !automaticHeld && !questionOpen && !questionBusy &&
        current == null && inferenceBlocker == null && voiceReady != false &&
        playback.phase !in setOf(PlaybackPhase.GENERATING, PlaybackPhase.BUFFERING, PlaybackPhase.PLAYING, PlaybackPhase.PAUSED)

internal fun GuideState.canStartPrepared(poi: Poi, ageMs: Long): Boolean {
    val fix = position ?: return false
    return active && automatic && !automaticHeld && !questionOpen && !questionBusy &&
        inferenceBlocker == null && voiceReady == true && ageMs in 0L..12_000L &&
        current?.id == poi.id && playback.phase == PlaybackPhase.BUFFERING &&
        GuidePolicy.candidate(fix, listOf(poi), excluded - poi.id, radius = autoMetres.toDouble(), previous = previousFix) != null
}
