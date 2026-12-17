package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FreeModeTest {
    @Test fun twoHoursWithNoFurtherInput() {
        val runner=InstrumentationRegistry.getInstrumentation()
        runner.runOnMainSync {
            val store=TourStore(runner.targetContext,"free-replay.db")
            store.clear()
            var now=0L
            val audible=mutableListOf<Pair<Long,String>>()
            val guide=TourController(runner.targetContext,store) { events ->
                object: NarrationAudio {
                    override suspend fun prepare(text:String)=listOf(File("fixture"))
                    override fun play(files:List<File>,id:String,title:String) {
                        events.state(PlaybackState(id,title,PlaybackPhase.PLAYING,0,5000))
                        audible.add(now to title)
                        events.complete(id)
                    }
                    override fun pause()=Unit
                    override fun resume()=Unit
                    override fun seekTo(position:Long)=Unit
                    override fun stop(clear:Boolean)=Unit
                    override fun clearCache()=Unit
                    override fun release()=Unit
                }
            }
            try {
                val a=Poi("early","Hall",Position(55.4,10.4),"facts ".repeat(30),"fixture")
                val b=a.copy(id="late",title="Garden",position=Position(55.5,10.4))
                val session=store.session()
                for(p in listOf(a,b)) store.saveNarration(session,NarrationItem(p.id,p,p.extract))
                assertNull(store.source(session))
                assertFalse(guide.state.value.voice.enabled)
                val authorized=GuideState(active=true,automatic=true,connected=true,planEnabled=true,
                    creditsDisabled=true,model="fixture",voiceReady=true)
                for(minute in 0..120) {
                    now=minute*60000L
                    val places=when(minute) { 2,90 -> listOf(a); 118 -> listOf(b); else -> emptyList() }
                    authorized.copy(position=places.firstOrNull()?.position?:Position(55.45,10.4),
                        pois=places,excluded=guide.state.value.excluded)
                        .dispatchNearby(now,now,false) { guide.narrate(it,false) }
                }
                assertEquals(listOf(120000L to "Hall",7080000L to "Garden"),audible)
            } finally { guide.release() }
        }
    }
}
