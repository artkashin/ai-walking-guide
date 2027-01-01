package com.artkashin.aiwalkingguide

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import com.artkashin.aiwalkingguide.group.*
import android.app.AlertDialog
import java.net.*
import java.io.DataInputStream

class HubPlaybackTest {
    private fun receive(url: String): Int {
        val uri=URI(url)
        return Socket(uri.host,uri.port).use { client ->
            client.soTimeout=12000
            client.getOutputStream().write(("GET ${uri.path}audio HTTP/1.1\r\nHost: ${uri.authority}\r\n\r\n").toByteArray())
            val input=DataInputStream(client.getInputStream())
            val headers=StringBuilder()
            while(!headers.endsWith("\r\n\r\n")) headers.append(input.readUnsignedByte().toChar())
            assertTrue(headers.startsWith("HTTP/1.1 200"))
            var heard=0
            repeat(60) {
                val kind=input.readUnsignedByte()
                input.readInt()
                input.readInt()
                if(kind==0) return@repeat
                assertEquals(2,kind)
                assertEquals(2402,input.readUnsignedShort())
                val data=ByteArray(2400)
                input.readFully(data)
                if(data.any { it.toInt()!=0 }) heard++
                if(heard>=4) return@use heard
            }
            heard
        }
    }

    @Test fun twoGuestsReceiveNativeSpeechAndPrivatePauseClearsTheBus() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GuideApp
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var host: MainActivity
            activity.onActivity { host=it }
            runBlocking(Dispatchers.Main) {
                val loop=Hotspot("loop",InetAddress.getByName("127.0.0.1") as Inet4Address,24)
                val group=GroupHost(app,this,{host},{},{true},{false},{},{},{},{listOf(loop)},walk=true)
                try {
                    group.action("Start")
                    val field=GroupHost::class.java.getDeclaredField("dialog").apply { isAccessible=true }
                    val button=(field.get(group) as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE)
                    withTimeout(10000) { while(!button.isEnabled) delay(50) }
                    button.performClick()
                    withTimeout(10000) { while(!group.enabled) delay(50) }
                    val server=GroupHost::class.java.getDeclaredField("session").apply { isAccessible=true }.get(group) as GroupSession
                    val files=app.guide.preparePlanSpeech("Мы подошли к музею. Здесь можно услышать музыку композитора.")
                    val guests=List(2) { async(Dispatchers.IO) { receive(server.url) } }
                    withTimeout(10000) { while(server.count()<2) delay(50) }
                    group.attach(8)
                    playHubStory(files,{true},{},{},group)
                    guests.forEach { assertTrue(it.await()>=4) }
                    val gen=server.audio.generation
                    assertTrue(server.audio.publish(8,gen,ByteArray(3200),1L))
                    group.action("Pause")
                    assertFalse(server.audio.publish(8,gen,ByteArray(3200),2L))
                    assertNull(group.startStory(files.first()){0})
                    group.action("Pause")
                    assertFalse(server.audio.publish(8,server.audio.generation,ByteArray(3200),3L))
                    group.stop()
                    assertTrue(server.closed)
                } finally { group.stop() }
            }
        }
    }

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
