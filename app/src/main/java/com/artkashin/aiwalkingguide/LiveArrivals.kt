package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.GuidePolicy
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import org.json.JSONObject

/** Main-thread state for one armed excursion. Never reset on WebRTC idle. */
internal class LiveArrivals(
    private val radius: Int = 40,
    private val spacingMs: Long = 30000L,
    private val accuracyLimit: Float = 20f
) {
    private var previous: Position? = null
    private var lastStart: Long? = null
    private val seen = mutableSetOf<String>()
    private val visited = mutableListOf<Poi>()

    private var pending: Poi? = null
    fun resetFixes() { previous = null }
    fun abort(place: Poi? = null) {
        // A new stop may have just been selected when we archive the previous answer.
        if (place != null && pending != place) return
        pending = null
        resetFixes()
    }
    fun confirm(place: Poi, now: Long): Boolean {
        if(pending != place) return false
        pending = null
        seen.add(place.id)
        seen.addAll(place.aliases)
        visited.add(place)
        lastStart=now
        return true
    }

    fun eligible(p: Poi, excluded: Set<String>) = p.title.isNotBlank() && !GuidePolicy.administrative(p) &&
        p.id !in seen && p.id !in excluded && p.aliases.none { it in seen || it in excluded } &&
        visited.none { it.title.equals(p.title,true) && it.position.distance(p.position)<=60 }

    fun accept(point: Position?, now: Long, goals: List<Poi>, nearby: List<Poi>, excluded: Set<String>,
               rank: (Poi) -> Int = { if (it.extract.isNotBlank() || it in goals) 3 else 0 }): Poi? {
        if(pending != null) return null
        val stamp = point?.fixElapsedRealtimeMs
        if (point == null || stamp == null || now-stamp !in 0L..15000L || point.accuracy !in 0.1f..accuracyLimit) {
            resetFixes()
            return null
        }
        val before = previous
        val oldStamp = before?.fixElapsedRealtimeMs
        if (oldStamp != null && stamp <= oldStamp) return null
        if (oldStamp != null && stamp-oldStamp < 1500L) return null
        previous = point
        if (before == null || oldStamp == null || stamp-oldStamp !in 1500L..15000L) return null
        if (before.distance(point) > 4.0*(stamp-oldStamp)/1000 + before.accuracy + point.accuracy) return null
        if (lastStart?.let { now-it < spacingMs } == true) return null
        val candidates = (goals + nearby).distinctBy { it.id }
        val place = candidates.asSequence()
            .filter { eligible(it,excluded) && point.distance(it.position)<=radius && before.distance(it.position)<=radius }
            .filter { rank(it) >= 3 }
            .minWithOrNull(compareByDescending<Poi> { rank(it) }
                .thenBy { goals.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
                .thenBy { point.distance(it.position) }) ?: return null
        pending=place
        previous=null
        return place
    }

    companion object {
        fun card(p: Poi) = JSONObject().put("title",p.title.take(120)).put("facts",LiveKnowledge.excerpt(p.extract,""))
            .put("personal",p.source.startsWith("guide-pack:"))
            .put("source",p.source.takeIf { it.startsWith("https://") }?.take(240).orEmpty()).toString()
    }
}
