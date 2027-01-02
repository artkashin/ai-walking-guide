package com.artkashin.aiwalkingguide

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Android WebView media primitives and the packaged bridge, without a key, a call or hardware. */
class LiveGlassesTest {
    @Test fun nativeMediaConsumesVoiceAndRejectsLateAudio() {
        val ctx=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val output=HubAudio(ctx,true)
        try {
            output.bind(7)
            val pcm=Base64.encodeToString(ByteArray(4096) { (it%17).toByte() },Base64.NO_WRAP)
            assertFalse(output.offer(6,48000,1,pcm))
            repeat(14) { assertTrue(output.offer(7,48000,it+1,pcm)) }
            val until=SystemClock.elapsedRealtime()+6000
            while(!output.ready(7,14) && SystemClock.elapsedRealtime()<until) Thread.sleep(100)
            assertTrue(output.status(),output.ready(7,14))
            assertTrue(output.status(),output.status().contains("Realtime →"))
            output.bind(8)
            assertFalse(output.ready(8,14))
            assertFalse(output.offer(7,48000,15,pcm))
        } finally { output.close() }
    }

    @Test fun localFrameReachesLiveVideoTrackAndStops() {
        ActivityScenario.launch(LiveWalkActivity::class.java).use { screen ->
            fun eval(script: String): String {
                val answer = LinkedBlockingQueue<String>()
                screen.onActivity { it.runtime.page.evaluateJavascript(script) { result -> answer.offer(result ?: "null") } }
                return answer.poll(5, TimeUnit.SECONDS) ?: error("No WebView reply")
            }
            fun until(script: String) {
                val until = SystemClock.elapsedRealtime() + 15000L
                while (SystemClock.elapsedRealtime() < until) {
                    if (eval(script) == "true") return
                    Thread.sleep(100)
                }
                fail("Timed out waiting for " + script + " · " + eval("document.getElementById('status')?.textContent"))
            }
            until("typeof keyReady!=='undefined' && keyReady && !by('smart').disabled")
            val jpeg = ByteArrayOutputStream()
            Bitmap.createBitmap(512,384,Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
                compress(Bitmap.CompressFormat.JPEG,90,jpeg)
                recycle()
            }
            val encoded = Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP)
            assertEquals("true", eval("""
                (()=>{
                    if(current || hidden || !document.createElement('canvas').captureStream) return false;
                    const sample={id:71,smart:true,started:true,videoMs:0,cameraOK:true,
                      dc:{readyState:'open',send:()=>{}},
                      video:{sender:{replaceTrack:async t=>{window.testTrack=t}}}};
                    prepareGlasses(sample);
                    current=sample;
                    glassesFrame(71,'$encoded',JSON.stringify({age:3,card:{title:'Оденсе',distance_m:15}}));
                    return true;
                })()
            """.trimIndent()))
            until("window.testTrack?.readyState==='live' && by('source').textContent.includes('Оденсе')")
            assertEquals("true",eval("current.glass.ctx.getImageData(85,85,1,1).data[0]>225"))
            assertEquals("true",eval("disableCamera(current); current=null; testTrack.readyState==='ended' && by('preview').hidden"))
        }
    }
}
