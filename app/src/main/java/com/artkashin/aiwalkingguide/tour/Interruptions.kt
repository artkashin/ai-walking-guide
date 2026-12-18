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
