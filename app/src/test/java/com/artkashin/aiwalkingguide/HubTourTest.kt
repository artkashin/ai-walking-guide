package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File

class HubTourTest {
    private val catalog=CitySources(File("src/main/assets/places/odense.json").readText()).catalogue()
    private val layer=OsmPoints.odense(File("src/main/assets/places/osm-odense.json").readText())
    private fun stories(fix:Position)=HubStory.near(fix,catalog,emptyList(),layer.sights(fix))
    private fun step(tour:HubTour,point:Position,time:Long) =
        tour.poll(point.copy(fixElapsedRealtimeMs=time),time,emptySet(),::stories)

    @Test fun museumWithoutCameraOrQuestion() {
        for(name in listOf("Музей Карла Нильсена","Музей истории Оденсе TID","Музей Ханса Кристиана Андерсена",
            "Датский железнодорожный музей","Музейная лавка Kramboden","Музей повседневной жизни Tidens Samling")) {
            val p=catalog.single { it.first.title==name }.first.position
            val tour=HubTour()
            assertNull(step(tour,p,0))
            val req=step(tour,p,3000)!!
            assertEquals(name,req.story.place.title)
            assertFalse(req.story.card().getBoolean("mapOnly"))
            assertTrue(req.story.spoken().length>90)
            assertNull(step(tour,p,6000))
            tour.finish(req.ticket,7000,true,p)
            assertNull(step(tour,p,100000))
            assertNull(step(tour,p,103000))
        }
    }

    @Test fun busyOrDisconnectedIsNotHeard() {
        val p=Position(55.3995899,10.3919345,7f)
        val tour=HubTour()
        assertNull(step(tour,p,1000))
        val req=step(tour,p,4000)!!
        tour.finish(req.ticket,5000,false,p)
        assertNull(step(tour,p,8000))
        val second=step(tour,p,11000)!!
        assertEquals(req.story.place.id,second.story.place.id)
        tour.finish(req.ticket,12000,true,p)
        assertEquals(second,tour.pending)
        assertFalse(tour.near(null,12000))
        assertFalse(tour.near(p.copy(fixElapsedRealtimeMs=11000),24000))
        assertFalse(tour.near(p.copy(lat=p.lat+.001,fixElapsedRealtimeMs=11000),12000))
    }

    @Test fun museumBeyondFourCommercialNeighboursAndOutsideCardRadius() {
        val point=Position(55.3995899,10.3919345,8f,0)
        val rows=(1..5).map { """["node",$it,55.39959,10.39194,"Cafe $it","cafe"]""" }
        val museum="""["node",6,55.40005,10.39194,"Example Museum","museum"]"""
        val osm=OsmPoints.odense("""{"timestamp":"2026-12-30","points":[${(rows+museum).joinToString()}]}""")
        assertFalse(osm.near(point).toString().contains("Museum"))
        val tour=HubTour()
        fun fix(time:Long)=tour.poll(point.copy(fixElapsedRealtimeMs=time),time,emptySet()) {
            HubStory.near(it,emptyList(),emptyList(),osm.sights(it))
        }
        assertNull(fix(0))
        assertNull(fix(1000))
        val picked=fix(2000)!!
        assertTrue(picked.story.card().getBoolean("mapOnly"))
        assertEquals("Example Museum",picked.story.place.title)
    }

    @Test fun silenceOnStaleOrInaccurateFix() {
        val p=Position(55.3995899,10.3919345,8f,5000)
        val tour=HubTour()
        assertNull(step(tour,p,5000))
        assertNull(tour.poll(p,8000,emptySet(),::stories))
        assertNull(tour.poll(p,18000,emptySet(),::stories))
        assertNull(step(tour,p.copy(accuracy=30f),21000))
        assertNull(step(tour,p,24000))
        assertNotNull(step(tour,p,27000))
    }

    @Test fun silentWalkInOdense() {
        val anchors=JSONObject(File("../live/odense/track.json").readText()).getJSONArray("anchors")
        val track=List(anchors.length()) { anchors.getJSONObject(it) }
        val visits=mutableListOf<Pair<Long,String>>()
        val tour=HubTour()
        val fixes=WalkingFixes()
        for(t in 20..2562 step 5) {
            val j=track.indexOfFirst { it.getInt("t")>=t }.coerceAtLeast(1)
            val a=track[j-1]
            val b=track[j]
            val ratio=(t-a.getInt("t")).toDouble()/(b.getInt("t")-a.getInt("t"))
            fun coord(k:String)=a.getDouble(k)*(1-ratio)+b.getDouble(k)*ratio
            val time=t*1000L
            val fix=fixes.accept(Position(coord("lat"),coord("lon"),15f,time))?.position
            val req=tour.poll(fix,time,emptySet(),::stories) ?: continue
            visits.add(time to req.story.place.title)
            tour.finish(req.ticket,time,true,fix)
        }
        println("Synthetic GPS, assumed audio start: $visits")
        assertTrue(visits.any { it.second=="Музей Ханса Кристиана Андерсена" })
        assertTrue(visits.any { it.second=="Собор Святого Кнуда" })
        assertTrue(visits.zipWithNext().all { (a,b)->b.first-a.first>=60000 })
        assertEquals(visits.size,visits.distinctBy { it.second }.size)
    }
    @Test fun sixtySecondsOfStuckBusyProducesOneLocalStory() {
        val p=Position(55.3995899,10.3919345,7f)
        val tour=HubTour()
        var arrivals=0
        var starts=0
        for(time in 0L..60000L step 1000L) {
            val current=p.copy(fixElapsedRealtimeMs=time)
            if(step(tour,current,time)!=null) arrivals++
            val req=tour.pending ?: continue
            repeat(3) { tour.waitForPause(req.ticket,time) }
            if(req.due(time)) {
                assertEquals(12000L,time-req.started)
                assertTrue(tour.beginLocal(req.ticket))
                assertFalse(tour.beginLocal(req.ticket))
                tour.waitForPause(req.ticket,time)
                assertTrue(tour.status.contains("на телефоне"))
                starts++
                tour.finish(req.ticket,time,true,current)
            }
        }
        assertEquals(1,arrivals)
        assertEquals(1,starts)
        assertTrue(tour.status.contains("Рассказ"))
    }

    @Test fun genuineRemoteSoundDefersFallbackButMissingEventsCannotBlockIt() {
        val tour=HubTour()
        val p=Position(55.3995899,10.3919345,7f)
        step(tour,p,0)
        val req=step(tour,p,3000)!!
        assertFalse(req.due(14999))
        assertTrue(req.due(15000))
        tour.waitForPause(req.ticket,14900,true)
        assertFalse(req.due(15000))
        tour.waitForPause(req.ticket,17000)
        assertTrue(req.due(17400))
        assertTrue(tour.beginLocal(req.ticket))
        assertFalse(req.due(85000))
    }

    @Test fun localFailureDoesNotLoopOrMarkHeard() {
        val tour=HubTour()
        val p=Position(55.3995899,10.3919345,7f)
        step(tour,p,0)
        val req=step(tour,p,3000)!!
        assertTrue(tour.beginLocal(req.ticket))
        tour.failed(req.ticket,16000,p)
        for(t in 17000L..120000L step 3000L) assertNull(step(tour,p,t))
        assertTrue(tour.status.contains("Не удалось"))
        step(tour,p.copy(lat=p.lat+.001),145000)
        step(tour,p,180000)
        assertEquals(req.story.place.id,step(tour,p,183000)!!.story.place.id)
    }
}
