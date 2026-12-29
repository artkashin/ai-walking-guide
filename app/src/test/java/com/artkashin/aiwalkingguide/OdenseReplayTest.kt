package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** The local catalog is the only source of candidates. Chapter names are withheld. */
class OdenseReplayTest {
    // The base revision consumes candidates immediately. In the ownership branch
    // LiveArrivals.confirm is a member and takes precedence over this adapter.
    // Simulate an accepted candidate here only, never infer speech from selection.
    @Suppress("EXTENSION_SHADOWED_BY_MEMBER", "UNUSED_PARAMETER")
    private fun LiveArrivals.confirm(place: Poi, now: Long) = !eligible(place, emptySet())

    @Test fun followsSyntheticGpsWithoutUserInput() {
        val track=JSONObject(File("../live/odense/track.json").readText()).getJSONArray("anchors")
        val sources=CitySources(File("src/main/assets/places/odense.json").readText()).catalogue().map { it.first }
        val points=List(track.length()) { track.getJSONObject(it) }
        val visits=mutableListOf<Pair<Int,String>>()
        val excluded=mutableSetOf<String>()
        val arrivals=LiveArrivals()
        var prior: Position?=null
        var packets=0
        for (t in 20..2562 step 5) {
            val j=points.indexOfFirst { it.getInt("t")>=t }.coerceAtLeast(1)
            val a=points[j-1]
            val b=points[j]
            val mix=(t-a.getInt("t")).toDouble()/(b.getInt("t")-a.getInt("t"))
            fun component(key:String)=a.getDouble(key)*(1-mix)+b.getDouble(key)*mix
            val now=t*1000L
            val point=Position(component("lat"),component("lon"),15f,now)
            assertNotNull(LiveGuide.position(true,point,prior,now))
            assertNull(LiveGuide.position(false,point,prior,now))
            packets++
            prior=point
            val next=arrivals.accept(point,now,emptyList(),sources,excluded) {
                if(it.extract.length>=100) 3 else 0
            } ?: continue
            assertTrue(arrivals.confirm(next, now))
            assertTrue(excluded.add(next.id))
            visits.add(t to next.title)
            println("candidate $t s | ${next.id} | ${next.title}")
        }
        println("GPS packets: $packets. Candidate count: ${visits.size}. No model or audio.")
        assertEquals(509,packets)
        assertTrue(visits.any { it.first in 130..300 && it.second.contains("Андерсен") })
        assertTrue(visits.any { it.first in 690..970 && it.second.contains("Кнуда") })
        assertTrue(visits.zipWithNext().all { (a,b) -> b.first-a.first>=30 })
    }
}
