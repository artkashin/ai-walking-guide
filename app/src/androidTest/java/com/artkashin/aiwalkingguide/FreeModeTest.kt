package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FreeModeTest {
    @Test fun twoHoursWithNoFurtherInput() = replay(false)
    @Test fun temporaryAudioFailureStillReachesLastStop() = replay(true)
    private fun replay(failEarly: Boolean) {
        val runner=InstrumentationRegistry.getInstrumentation()
        runner.runOnMainSync {
            val store=TourStore(runner.targetContext,"free-replay.db")
            store.clear()
            var now=0L
            val spoken = mutableListOf<String>()
            val audible=mutableListOf<Pair<Long,String>>()
            val guide=TourController(runner.targetContext,store) { events ->
                object: NarrationAudio {
                    override suspend fun prepare(text:String): List<File> {
                        if(failEarly && text.contains("Hall")) throw java.io.IOException("timeout")
                        spoken.add(text)
                        return listOf(File("fixture"))
                    }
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
                    model="fixture",voiceReady=true)
                // Inject consent and fixes in the test APK only. No account or sensor is started.
                @Suppress("UNCHECKED_CAST")
                val state=TourController::class.java.getDeclaredField("mutable").apply { isAccessible=true }
                    .get(guide) as kotlinx.coroutines.flow.MutableStateFlow<GuideState>
                val fix=TourController::class.java.getDeclaredField("lastFix").apply { isAccessible=true }
                state.value=authorized
                for(minute in 0..120) {
                    now=minute*60000L
                    val places=when(minute) { 2 -> listOf(a); 90 -> if(failEarly) emptyList() else listOf(a); 118 -> listOf(b); else -> emptyList() }
                    fix.setLong(guide,android.os.SystemClock.elapsedRealtime())
                    state.value=state.value.copy(position=places.firstOrNull()?.position?:Position(55.45,10.4),
                        previousFix=places.firstOrNull()?.position,pois=places,excluded=guide.state.value.excluded)
                    state.value.dispatchNearby(now,now,false) { guide.narrate(it,false) }
                }
                assertFalse(state.value.automaticHeld)
                if (failEarly) {
                    assertEquals(listOf(7080000L to "Garden"),audible)
                    assertFalse(a.id in store.excluded(session))
                    assertTrue(guide.recordLiveArrival(session,a))
                    guide.finishLiveArrival(session,a,true)
                    assertTrue(a.id in guide.state.value.excluded)
                    assertFalse(guide.recordLiveArrival(session,a))
                    assertFalse(guide.recordLiveArrival("foreign",a.copy(id="other")))
                    guide.stopPlayback()
                    assertTrue(state.value.automaticHeld)
                    return@runOnMainSync
                }
                assertEquals(listOf("Это Hall.\n\n" + a.extract, "Это Garden.\n\n" + b.extract), spoken)
                assertEquals(listOf(120000L to "Hall",7080000L to "Garden"),audible)
            } finally { guide.release() }
        }
    }
}
