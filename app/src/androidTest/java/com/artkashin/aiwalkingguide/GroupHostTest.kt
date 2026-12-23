package com.artkashin.aiwalkingguide

import android.app.AlertDialog
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import com.artkashin.aiwalkingguide.group.*
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class GroupHostTest {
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
            until { (choice.get(group) as? AlertDialog)?.isShowing == true }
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
