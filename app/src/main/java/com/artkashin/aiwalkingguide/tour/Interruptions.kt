package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.audio.*

internal data class Bookmark(val item: NarrationItem, val position: Long,
                             val manual: Boolean, val paused: Boolean)

internal class Interruptions {
    var saved: Bookmark? = null
        private set

    fun capture(state: GuideState, manual: Boolean) {
        if(saved!=null) return
        val item=state.selectedNarration ?: return
        val playback=state.playback
        if(playback.phase in setOf(PlaybackPhase.PLAYING,PlaybackPhase.PAUSED,PlaybackPhase.BUFFERING))
            saved=Bookmark(item,playback.positionMs,manual,playback.phase==PlaybackPhase.PAUSED)
    }

    fun hold() { saved=saved?.copy(paused=true) }
    fun take(): Bookmark? = saved.also { saved=null }
}

internal fun GuideState.dispatchNearby(now: Long, fix: Long, handlingCommand: Boolean, speak: (Poi)->Unit) {
    if(!canAutoNarrate || handlingCommand || now-fix !in 0L..12000L)return
    GuidePolicy.candidate(position?:return,pois,excluded,radius = autoMetres.toDouble(), previous = previousFix)?.let(speak)
}

internal fun GuideState.preparationQueue(ageMs: Long, handlingCommand: Boolean): List<Poi> {
    val fix = position ?: return emptyList()
    val playingStory = playback.phase == PlaybackPhase.PLAYING && selectedNarration?.kind == "POI"
    if (!active || !automatic || automaticHeld || detour || questionOpen || questionBusy ||
        inferenceBlocker != null || voiceReady != true || gpsUncertain || handlingCommand ||
        ageMs !in 0L..12_000L || !(canAutoNarrate || playingStory)) return emptyList()
    return pois.filter { place ->
        current?.matchesPlace(place) != true && GuidePolicy.candidate(fix, listOf(place), excluded,
            radius = GuidePolicy.PREPARE_RADIUS_METRES.toDouble(), previous = previousFix) != null
    }.distinctBy { it.id }.sortedBy { fix.distance(it.position) }
}
