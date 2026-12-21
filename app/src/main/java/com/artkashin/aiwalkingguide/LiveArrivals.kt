package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.GuidePolicy
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import org.json.JSONObject

/** Main-thread state for one armed excursion. Never reset on WebRTC idle. */
internal class LiveArrivals {
    private var previous: Position? = null
    private var lastStart: Long? = null
    private val seen = mutableSetOf<String>()
    private val visited = mutableListOf<Poi>()

    fun resetFixes() { previous = null }

    fun accept(point: Position?, now: Long, goals: List<Poi>, nearby: List<Poi>, excluded: Set<String>): Poi? {
        val stamp = point?.fixElapsedRealtimeMs
        if (point == null || stamp == null || now-stamp !in 0L..15000L || point.accuracy !in 0.1f..20f) {
            resetFixes()
            return null
        }
        val before = previous
        val oldStamp = before?.fixElapsedRealtimeMs
        if (oldStamp != null && stamp <= oldStamp) return null
        previous = point
        if (before == null || oldStamp == null || stamp-oldStamp !in 1500L..15000L) return null
        if (before.distance(point) > 4.0*(stamp-oldStamp)/1000 + before.accuracy + point.accuracy) return null
        if (lastStart?.let { now-it < 30000L } == true) return null
        fun eligible(p: Poi): Boolean {
            if (p.title.isBlank() || GuidePolicy.administrative(p) || p.id in seen || p.id in excluded ||
                p.aliases.any { it in seen || it in excluded }) return false
            if (point.distance(p.position)>40 || before.distance(p.position)>40) return false
            return visited.none { it.title.equals(p.title,true) && it.position.distance(p.position)<=60 }
        }
        val place = goals.firstOrNull(::eligible) ?: nearby.asSequence().filter { it.extract.isNotBlank() }
            .filter(::eligible).minByOrNull { it.position.distance(point) } ?: return null
        seen.add(place.id)
        seen.addAll(place.aliases)
        visited.add(place)
        lastStart=now
        previous=null
        return place
    }

    companion object {
        fun card(p: Poi) = JSONObject().put("title",p.title.take(120)).put("facts",LiveKnowledge.excerpt(p.extract,""))
            .put("personal",p.source.startsWith("guide-pack:"))
            .put("source",p.source.takeIf { it.startsWith("https://") }?.take(240).orEmpty()).toString()
    }
}
