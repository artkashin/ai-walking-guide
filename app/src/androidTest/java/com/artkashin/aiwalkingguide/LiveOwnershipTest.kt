package com.artkashin.aiwalkingguide

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.MutableContextWrapper
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.webkit.WebView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.m02s.CaptureGate
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Disposable emulator only. Never read a project key, send an offer or use a Bluetooth peer. */
class LiveOwnershipTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as GuideApp
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private fun field(name: String) = LiveRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    @Before fun emulator() {
        assumeTrue(Build.VERSION.SDK_INT >= 33 && (Build.HARDWARE.contains("ranchu") ||
            Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone")))
        assumeTrue(!LiveKeyStore.present(app))
        for (permission in listOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName,permission)
    }

    private fun waitFor(label: String, timeout: Long = 15000, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime()+timeout
        do {
            if (check()) return
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime()<deadline)
        fail("Timeout waiting for $label")
    }
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync { action() }
    private fun eval(web: WebView, script: String): String {
        val answer = LinkedBlockingQueue<String>()
        main { web.evaluateJavascript(script) { answer.offer(it ?: "null") } }
        return answer.poll(8,TimeUnit.SECONDS) ?: error("No WebView reply")
    }
    private fun stopAction(): PendingIntent? = notifications.activeNotifications.firstOrNull { it.id==47 }
        ?.notification?.actions?.firstOrNull { it.title == "Завершить Live" }?.actionIntent

    private fun start(scenario: ActivityScenario<LiveWalkActivity>, pocket: Boolean = true): LiveRuntime {
        lateinit var runtime: LiveRuntime
        scenario.onActivity { runtime = it.runtime }
        waitFor("packaged page") { eval(runtime.page,"typeof keyReady !== 'undefined' && keyReady") == "true" }
        scenario.onActivity {
            field("background").setBoolean(runtime,pocket)
            LiveRuntime::class.java.getDeclaredMethod("arm",Boolean::class.javaPrimitiveType)
                .apply { isAccessible=true }.invoke(runtime,false)
        }
        waitFor("local wake detector",45000) {
            eval(runtime.page,"by('status').textContent.includes('соединения нет')") == "true"
        }
        main {
            assertSame(if (pocket) runtime else null,app.live.current)
            assertFalse(runtime.callActive)
            assertFalse(CaptureGate.device.acquire(Any()))
        }
        if (pocket) waitFor("stop notification") { stopAction()!=null }
        return runtime
    }

    private fun released() {
        waitFor("service and notification shutdown") {
            var gone = false
            main { gone = app.live.current == null }
            gone && stopAction()==null
        }
        val glasses = Any()
        try {
            waitFor("M02S can acquire input") { CaptureGate.device.acquire(glasses) }
        } finally { CaptureGate.device.release(glasses) }
    }

    @Test fun standbySurvivesRecreationAndStaleActionCannotStopANewService() {
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            val runtime = start(scenario)
            val web = runtime.page
            val job = field("wakeJob").get(runtime) as Job
            val first = requireNotNull(stopAction())
            scenario.recreate()
            scenario.onActivity {
                assertSame(runtime,it.runtime)
                assertSame(it,(web.context as MutableContextWrapper).baseContext)
                assertSame(web,it.runtime.page)
                assertSame(job,field("wakeJob").get(it.runtime))
                assertTrue(job.isActive)
            }
            first.send()
            released()
            assertTrue(job.isCancelled)
            start(scenario)
            val second = requireNotNull(stopAction())
            assertNotEquals(first,second)
            first.send()
            Thread.sleep(600)
            main { assertSame(runtime,app.live.current) }
            assertEquals(second,stopAction())
            second.send()
            released()
        }
    }

    @Test fun foregroundOnlyClosesOnStop() {
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            val runtime = start(scenario,false)
            val job = field("wakeJob").get(runtime) as Job
            scenario.moveToState(Lifecycle.State.CREATED)
            assertTrue(job.isCancelled)
            released()
        }
    }

    @Test fun serviceLossClosesWakeAndNeverRearms() {
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            val runtime = start(scenario)
            val job = field("wakeJob").get(runtime) as Job
            assertTrue(app.stopService(Intent(app,LiveAudioService::class.java)))
            released()
            assertTrue(job.isCancelled)
            main { assertTrue(field("disposed").getBoolean(runtime)) }
        }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertNull(app.live.current)
                assertFalse(it.runtime.callActive)
                assertNull(field("wakeJob").get(it.runtime))
            }
        }
    }

    @Test fun webRtcSurvivesSleepRecreateAndDetachedNotificationStop() {
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            val runtime = start(scenario)
            val web = runtime.page
            // Stand in for the wake result. No pendingKey is installed, so the native
            // offer handler always rejects signaling. Pair the app's peer locally.
            val listen = field("wakeJob").get(runtime) as Job
            runBlocking { withTimeout(10000) { listen.cancelAndJoin() } }
            main {
                assertNull(field("pendingKey").get(runtime))
                field("lastSpeech").setLong(runtime,SystemClock.elapsedRealtime())
                field("activeId").setInt(runtime,7)
            }
            eval(web,LOCAL_PEER)
            waitFor("local media peers",24000) { eval(web,"!!current?.started")=="true" }
            fun packets(): List<Int> {
                eval(web,"window.sample=null; void samplePackets()")
                waitFor("RTP stats") { eval(web,"Array.isArray(window.sample)")=="true" }
                val rows = JSONArray(eval(web,"window.sample"))
                return listOf(rows.getInt(0),rows.getInt(1))
            }
            val power = app.getSystemService(PowerManager::class.java)
            val before: List<Int>
            val after: List<Int>
            try {
                shell("input keyevent KEYCODE_SLEEP")
                waitFor("screen off") { !power.isInteractive && eval(web,"hidden")=="true" }
                before=packets()
                Thread.sleep(2800)
                after=packets()
                assertFalse(power.isInteractive)
                assertTrue("Asleep RTP $before → $after",after[0]>before[0] && after[1]>before[1])
            } finally {
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
            }
            waitFor("window resumed") { eval(web,"!hidden")=="true" }
            scenario.recreate()
            scenario.onActivity {
                assertSame(runtime,it.runtime)
                assertSame(web,it.runtime.page)
                assertTrue(runtime.callActive)
                assertNull(field("request").get(runtime))
            }
            assertEquals("true",eval(web,"current.pc === window.originalPeer && current.id === 7 && !current.cam"))
            // Exercise a longer interval with no window than a normal recreation.
            scenario.moveToState(Lifecycle.State.CREATED)
            main {
                val host = field("screen").get(runtime) as LiveWalkActivity
                runtime.detach(host)
                assertNull(web.parent)
                assertSame(app,(web.context as MutableContextWrapper).baseContext)
                assertSame(runtime,app.live.current)
                assertFalse(CaptureGate.device.acquire(Any()))
            }
            val detached = packets()
            Thread.sleep(2000)
            val last = packets()
            assertTrue("Detached RTP $detached → $last",last[0]>detached[0] && last[1]>detached[1])
            android.util.Log.i("GuideLiveTest","WebRTC local RX/TX asleep $before -> $after, detached $detached -> $last")
            requireNotNull(stopAction()).send()
            released()
            main { assertTrue(field("disposed").getBoolean(runtime)) }
        }
    }

    private companion object {
        const val LOCAL_PEER = """
            void (async () => {
                await beginWalk(7,'','free');
                const s=current, p=window.originalPeer=s.pc;
                const other=window.localRemote=new RTCPeerConnection({iceServers:[]});
                const gathered=async pc=>{
                    if(pc.iceGatheringState==='complete')return;
                    await new Promise(resolve=>{
                        pc.onicegatheringstatechange=()=>{if(pc.iceGatheringState==='complete')resolve()};
                        setTimeout(resolve,2400);
                    });
                };
                other.ondatachannel=e=>{
                    window.localChannel=e.channel;
                    e.channel.send(JSON.stringify({type:'session.started'}));
                };
                other.addTrack(s.mic.getAudioTracks()[0],s.mic);
                window.samplePackets=async()=>{
                    let rx=0,tx=0;
                    (await p.getStats()).forEach(r=>{
                        if(r.kind==='audio' && r.type==='inbound-rtp')rx+=r.packetsReceived;
                        if(r.kind==='audio' && r.type==='outbound-rtp')tx+=r.packetsSent;
                    });
                    window.sample=[rx,tx];
                };
                await gathered(p);
                await other.setRemoteDescription(p.localDescription);
                await other.setLocalDescription(await other.createAnswer());
                await gathered(other);
                await p.setRemoteDescription(other.localDescription);
            })();
        """
    }
}
