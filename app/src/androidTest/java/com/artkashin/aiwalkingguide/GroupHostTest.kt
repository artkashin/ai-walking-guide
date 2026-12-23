package com.artkashin.aiwalkingguide

import android.app.AlertDialog
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import com.artkashin.aiwalkingguide.group.*
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class GroupHostTest {
    @Test fun runningPickerDetectsAddressAfterWifiSwitchAndRechecksOnReturn() {
        val loop = Hotspot("loop",InetAddress.getByName("127.0.0.1") as Inet4Address,24)
        val live = AtomicBoolean(false)
        val reads = AtomicInteger()
        val choice = GroupHost::class.java.getDeclaredField("dialog").apply { isAccessible = true }
        lateinit var group: GroupHost
        fun dialog() = choice.get(group) as? AlertDialog
        fun confirm() = dialog()?.getButton(AlertDialog.BUTTON_POSITIVE)
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            fun until(condition: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime()+10000
                while (true) {
                    var ok = false
                    scenario.onActivity { ok = condition() }
                    if (ok) return
                    assertTrue("Timeout",SystemClock.elapsedRealtime()<deadline)
                    Thread.sleep(100)
                }
            }
            scenario.onActivity {
                group = GroupHost(it,{}, { true },{ false },{}, {}, {}, {
                    reads.incrementAndGet()
                    if (live.get()) listOf(loop) else emptyList()
                })
                group.action("Start")
            }
            try {
                until { reads.get() > 0 && confirm()?.isEnabled == false }
                live.set(true)
                until { confirm()?.isEnabled == true }
                live.set(false)
                until { confirm()?.isEnabled == false }
                scenario.onActivity {
                    group.hostPaused()
                    assertNull(dialog())
                    group.stop()
                    live.set(true)
                    group.hostResumed()
                }
                until { confirm()?.isEnabled == true }
                scenario.onActivity {
                    assertFalse(group.enabled)
                    confirm()!!.performClick()
                }
                until { group.enabled }
                live.set(false)
                val field = GroupHost::class.java.getDeclaredField("session").apply { isAccessible = true }
                val session = field.get(group) as GroupSession
                val url = session.url
                until { group.enabled && !session.listening }
                live.set(true)
                until { group.enabled && session.listening }
                assertSame(session,field.get(group))
                assertEquals(url,session.url)
            } finally { scenario.onActivity { group.stop() } }
        }
    }

    @Test fun android16ReportsTetherStateWithoutStartingAServer() {
        if (android.os.Build.VERSION.SDK_INT < 36) return
        val names = HotspotDiscovery::class.java.getDeclaredField("reported").apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            lateinit var monitor: HotspotDiscovery
            scenario.onActivity {
                monitor = HotspotDiscovery(it)
                monitor.begin()
            }
            try {
                val deadline = SystemClock.elapsedRealtime()+8000
                while (names.get(monitor) == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
                assertNotNull("No Android Wi-Fi tethering callback",names.get(monitor))
                if ((names.get(monitor) as Set<*>).isEmpty()) assertTrue(monitor.read().choices.isEmpty())
            } finally {
                scenario.onActivity { monitor.close() }
            }
        }
    }


    @Test fun noKeyOrMicNeededForInvitePauseAndThermalShutdown() {
        val loop = Hotspot("loop",InetAddress.getByName("127.0.0.1") as Inet4Address,24)
        val hot = AtomicBoolean(false)
        lateinit var group: GroupHost
        val choice = GroupHost::class.java.getDeclaredField("dialog").apply { isAccessible = true }
        val server = GroupHost::class.java.getDeclaredField("session").apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            fun until(condition: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime()+10000
                while (true) {
                    var ok = false
                    scenario.onActivity { ok = condition() }
                    if (ok) return
                    assertTrue("Timeout",SystemClock.elapsedRealtime()<deadline)
                    Thread.sleep(100)
                }
            }
            scenario.onActivity {
                group = GroupHost(it,{}, { true },hot::get,{}, {}, {}, { listOf(loop) })
                assertFalse(group.enabled)
                group.action("Start")
            }
            until { (choice.get(group) as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
            scenario.onActivity {
                (choice.get(group) as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            until { group.enabled }
            val session = server.get(group) as GroupSession
            try {
                scenario.onActivity {
                    assertTrue(group.notice.contains("Только гид"))
                    assertTrue(group.command("сколько человек подключено")!!.contains("0"))
                    group.action("Test")
                }
                until { session.audio.lastFrame != 0L }
                scenario.onActivity {
                    group.command("приватный разговор")
                    assertTrue(group.privatePause)
                    assertTrue(group.notice.contains("Приватно"))
                    assertEquals(0L,session.audio.lastFrame)
                    group.command("вернись к группе")
                    assertTrue(group.notice.contains("Только гид"))
                }
                hot.set(true)
                until { !group.enabled }
                assertTrue(session.closed)
            } finally { scenario.onActivity { group.stop() } }
        }
    }
}
