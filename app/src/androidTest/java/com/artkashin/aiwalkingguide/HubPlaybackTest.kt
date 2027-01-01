package com.artkashin.aiwalkingguide

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HubPlaybackTest {
    @Test fun stuckPeerFallsBackToBundledVoiceAndActualPlayerProgress() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GuideApp
        val activity=ActivityScenario.launch(MainActivity::class.java)
        try {
            runBlocking(Dispatchers.Main) {
                val tour=HubTour()
                val poi=Poi("test:museum","Музей Карла Нильсена",Position(55.3995899,10.3919345),
                    "В музее звучат песни и симфонии композитора.","")
                val story=HubStory(poi,8)
                var starts=0
                var progress=0
                for(time in 0L..60000L step 3000L) {
                    val point=poi.position.copy(fixElapsedRealtimeMs=time)
                    tour.poll(point,time,emptySet()) { listOf(story) }
                    val req=tour.pending ?: continue
                    tour.waitForPause(req.ticket,time)
                    if(!req.due(time)) continue
                    assertEquals(12000L,time-req.started)
                    assertTrue(tour.beginLocal(req.ticket))
                    val files=app.guide.preparePlanSpeech(story.spoken())
                    assertTrue(files.isNotEmpty())
                    val bytes=files.first().readBytes()
                    assertTrue((44 until bytes.size).any { bytes[it].toInt()!=0 })
                    playHubStory(files,{tour.near(point,time)},{starts++},{
                        progress++
                        tour.finish(req.ticket,time,true,point)
                    })
                }
                assertEquals(1,starts)
                assertEquals(1,progress)
            }
        } finally { activity.close() }
    }
}
