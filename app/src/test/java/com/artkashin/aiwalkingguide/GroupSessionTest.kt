package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.group.*
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import java.io.DataInputStream
import java.net.*
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class GroupSessionTest {
    @Test fun changingHeadphonesKeepsOnlyTheIsolatedWalkFeed() {
        assertFalse(pauseGroupOnRemoval(true,"guide"))
        assertTrue(pauseGroupOnRemoval(true,"mixed"))
        assertTrue(pauseGroupOnRemoval(false,"guide"))
        assertFalse(pauseGroupOnRemoval(true,"private"))
    }

    private val loop = Hotspot("loop",InetAddress.getByName("127.0.0.1") as Inet4Address,24)
    private val clock = AtomicLong(1000)
    private fun server() = GroupSession(loop,"guest".toByteArray(),clock::get).start()
    private val pcm = ByteArray(3200) { 7 }

    @Test fun wifiTetheringUsesActualDownstreamAndNeverTheInternetConnection() {
        fun link(name: String, ip: String) = Hotspot(name,InetAddress.getByName(ip) as Inet4Address,24)
        val hotspot = link("vendor_softap0","192.168.132.1")
        val wifi = link("wlan0","192.168.1.40")
        val mobile = link("rmnet_data0","10.1.2.3")
        val vpn = link("tun0","10.0.0.5")
        val addresses = listOf(wifi,mobile,vpn,hotspot,hotspot)
        val managed = addresses.map { it.name }.toSet()
        val upstream = setOf(wifi.name,mobile.name,vpn.name)
        fun select(names: Set<String>?) = HotspotPolicy.select(names,addresses,managed,upstream)
        assertTrue(select(null).isEmpty())
        assertTrue(select(emptySet()).isEmpty())
        assertEquals(listOf(hotspot),select(setOf(hotspot.name)))
        assertTrue(select(upstream).isEmpty())
        assertTrue(select(setOf("old")).isEmpty())
        val phone = hotspot.copy(name="wlan0")
        assertEquals(listOf(phone),HotspotPolicy.select(setOf("wlan0"),listOf(phone),setOf("wlan0"),setOf(mobile.name)))
        assertTrue(HotspotPolicy.select(emptySet(),listOf(phone),emptySet(),emptySet()).isEmpty())
        assertEquals(listOf(phone),HotspotPolicy.select(null,listOf(phone),emptySet(),emptySet()))
        assertTrue(HotspotPolicy.select(setOf("wlan0"),listOf(phone.copy(prefix=0),link("wlan0","203.0.113.1")),
            emptySet(),emptySet()).isEmpty())
    }

    @Test fun boundedQueuesDoNotDelayFastListeners() {
        val bus = AudioBus()
        val users = List(10) { bus.join()!! }
        assertNull(bus.join())
        bus.attach(1,1)
        assertFalse(bus.publish(1,1,ByteArray(20),1000))
        repeat(1000) { i ->
            assertTrue(bus.publish(1,1,pcm,1000L+i))
            val first = users.first().frames.remove()
            users.drop(1).dropLast(1).forEach { assertSame(first,it.frames.remove()) }
        }
        assertTrue(users.last().frames.size in 1..3)
        bus.leave(users.first())
        assertTrue(bus.join()!!.frames.isEmpty())
        bus.attach(0,2)
        assertTrue(users.last().frames.isEmpty())
        assertFalse(bus.publish(1,1,pcm,2000))
        assertFalse(bus.publish(0,2,pcm,2000))
        bus.attach(1,3)
        assertFalse(bus.publish(1,1,pcm,2000))
        assertTrue(bus.publish(1,3,pcm,2000))
    }

    @Test fun twoHourWalkWithSameListenersAndNoWakeAudio() {
        val arrivals = LiveArrivals()
        val bus = AudioBus()
        val listeners = List(2) { bus.join()!! }
        val here = Position(55.39604,10.39274,6f,10000L)
        val early = Poi("one","Музей",here,"Факт о музее","https://example.org",emptySet())
        val late = early.copy(id="two",title="Парк",position=here.copy(lat=55.40604))
        val heard = mutableListOf<String>()
        var call = 0
        var epoch = 0
        var ends = 0L
        for (now in 0L..7200000L step 3000L) {
            if (call != 0 && now >= ends) {
                call = 0
                bus.attach(0,++epoch)
                arrivals.resetFixes()
            }
            val location = when (now) {
                in 9000L..18000L, in 3600000L..3610000L -> here
                in 7100000L..7120000L -> late.position
                else -> here.copy(lat=55.4000)
            }
            val next = arrivals.accept(location.copy(fixElapsedRealtimeMs=now),now,emptyList(),listOf(early,late),emptySet())
            if (next != null) {
                assertTrue(arrivals.confirm(next,now))
                heard.add(next.id)
                call = heard.size
                bus.attach(call,++epoch)
                ends = now+30000
                assertTrue(bus.publish(call,epoch,pcm,now))
                listeners.forEach { assertEquals(3209,it.frames.remove().size) }
            } else if (call == 0) {
                assertFalse(bus.publish(heard.size,epoch-1,pcm,now))
                listeners.forEach { assertTrue(it.frames.isEmpty()) }
            }
        }
        assertEquals(listOf("one","two"),heard)
        assertEquals(2,bus.count())
        assertEquals(0,call)
    }

    private fun socket(uri: URI, path: String, extra: String = "", method: String = "GET"): Socket =
        Socket(loop.ip,uri.port).apply {
            soTimeout = 3000
            getOutputStream().write(("$method $path HTTP/1.1\r\nHost: ${uri.authority}\r\n$extra\r\n").toByteArray())
        }

    @Test fun readOnlyRoutesExpiryAndRevocation() {
        assertFalse(loop.contains(InetAddress.getByName("127.0.1.1")))
        val uri = server().use { session ->
            val uri = URI(session.url)
            fun get(path: String, extra: String = "", method: String = "GET") =
                socket(uri,path,extra,method).use { it.getInputStream().bufferedReader().readText() }
            assertTrue(get(uri.path).endsWith("\r\n\r\nguest"))
            for (bad in listOf("/","/abc/audio",uri.path+"../walk.html",uri.path+"audio?cmd=stop"))
                assertTrue(get(bad).startsWith("HTTP/1.1 404"))
            assertTrue(get(uri.path,"Origin: https://example.org\r\n").startsWith("HTTP/1.1 404"))
            assertTrue(get(uri.path,"Host: evil.test\r\n").startsWith("HTTP/1.1 404"))
            assertTrue(get(uri.path,"","POST").startsWith("HTTP/1.1 404"))
            clock.addAndGet(14400001L)
            assertFalse(session.audio.publish(1,1,pcm,clock.get()))
            assertTrue(runCatching { get(uri.path) }.getOrNull().isNullOrEmpty())
            uri
        }
        assertTrue(runCatching { Socket(loop.ip,uri.port).close() }.isFailure)
        server().use { assertNotEquals(uri.path,URI(it.url).path) }
    }

    @Test fun closingAnIdleGroupRevokesThePortBeforeReturning() {
        repeat(12) {
            val session = server()
            val uri = URI(session.url)
            session.use {
                socket(uri,uri.path).use { client ->
                    assertTrue(client.getInputStream().bufferedReader().readText().endsWith("guest"))
                }
            }
            session.close()
            assertTrue(runCatching { Socket(loop.ip,uri.port).close() }.isFailure)
        }
    }

    @Test fun sameUrlAfterOutageAndCompressedFramesAreShared() {
        server().use { session ->
            val uri = URI(session.url)
            socket(uri,uri.path+"audio").use { original ->
                val input = DataInputStream(original.getInputStream())
                val headers = StringBuilder()
                while (!headers.endsWith("\r\n\r\n")) headers.append(input.readUnsignedByte().toChar())
                input.readFully(ByteArray(9))
                assertEquals(1,session.audio.count())
                session.suspendNetwork()
                assertFalse(session.listening)
                assertEquals(0,session.audio.count())
                assertEquals(-1,input.read())
            }
            assertTrue(session.restore())
            assertEquals(uri.toString(),session.url)
            assertTrue(session.restore())
            socket(uri,uri.path).use { assertTrue(it.getInputStream().bufferedReader().readText().endsWith("guest")) }
            val bus = session.audio
            val listeners = List(10) { bus.join()!! }
            bus.attach(1,10)
            val silent = ByteArray(52)
            assertFalse(bus.publish(1,10,silent,1000))
            silent[1] = 52
            assertTrue(bus.publish(1,10,silent,1000))
            val block = listeners.first().frames.remove()
            assertEquals(2,block[0].toInt())
            assertEquals(61,block.size)
            listeners.drop(1).forEach { assertSame(block,it.frames.remove()) }
            session.suspendNetwork()
            clock.addAndGet(14400001L)
            assertFalse(session.restore())
        }
    }

    @Test fun fullGroupCanRejoinRepeatedlyWithNoOldAudio() {
        server().use { session ->
            val uri = URI(session.url)
            val block = ByteArray(52).also { it[1] = 52 }
            repeat(8) { cycle ->
                assertTrue(session.restore())
                assertEquals(uri.toString(),session.url)
                val clients = List(10) { socket(uri,uri.path+"audio") }
                try {
                    val readers = clients.map {
                        val input = DataInputStream(it.getInputStream().buffered())
                        val headers = StringBuilder()
                        while (!headers.endsWith("\r\n\r\n")) headers.append(input.readUnsignedByte().toChar())
                        assertTrue(headers.startsWith("HTTP/1.1 200"))
                        input.readFully(ByteArray(9))
                        input
                    }
                    assertEquals(10,session.audio.count())
                    session.audio.attach(1,cycle)
                    assertTrue(session.audio.publish(1,cycle,block,1000))
                    readers.forEach { input ->
                        var kind: Int
                        var generation: Int
                        do {
                            kind = input.readUnsignedByte()
                            generation = input.readInt()
                            input.readInt()
                        } while (kind == 0)
                        assertEquals(2,kind)
                        assertEquals(cycle,generation)
                        assertArrayEquals(block,ByteArray(52).also { input.readFully(it) })
                    }
                    session.suspendNetwork()
                    assertEquals(0,session.audio.count())
                } finally {
                    clients.forEach { it.close() }
                }
            }
        }
    }

    @Test fun streamFollowsTwoConversationsOverOneConnection() {
        server().use { session ->
            val uri = URI(session.url)
            socket(uri,uri.path+"audio").use { client ->
                val input = DataInputStream(client.getInputStream())
                val headers = StringBuilder()
                while (!headers.endsWith("\r\n\r\n")) headers.append(input.readUnsignedByte().toChar())
                assertTrue(headers.startsWith("HTTP/1.1 200"))
                fun packet(type: Int, generation: Int) {
                    assertEquals(type,input.readUnsignedByte())
                    assertEquals(generation,input.readInt())
                    input.readInt()
                    if (type == 1) assertArrayEquals(pcm,ByteArray(3200).also { input.readFully(it) })
                }
                packet(0,0)
                session.audio.attach(2,1)
                session.audio.publish(2,1,pcm,1000)
                packet(1,1)
                session.audio.attach(0,2)
                packet(0,2)
                session.audio.attach(3,3)
                session.audio.publish(3,3,pcm,1000)
                packet(1,3)
                session.close()
                assertEquals(-1,input.read())
            }
        }
    }
}
