package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.LiveRecovery.Action.*
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveRecoveryTest {
    @Test fun backoffOnFlappingAndOnlyOnePendingCall() {
        val link = LiveRecovery()
        link.lost(7,true,1000L)
        assertEquals(WAIT_GRACE,link.decide(7,1500L,true,false))
        assertEquals(WAIT_NETWORK,link.decide(7,12000L,false,false))
        assertEquals(CONNECT,link.decide(7,13000L,true,false))
        assertNull(link.decide(7,13000L,true,true))
        link.lost(8,true,16000L)
        assertEquals(WAIT_GRACE,link.decide(8,21000L,true,false))
        assertNull(link.decide(7,23000L,true,true))
        assertEquals(CONNECT,link.decide(8,24000L,true,true))
        assertNull(link.decide(8,25000L,true,true))
    }

    @Test fun unconfirmedCallsTimeoutAndStopNeverReopenAutomatically() {
        val link = LiveRecovery()
        link.lost(1,false,0)
        assertEquals(MANUAL,link.decide(1,5000L,true,false))
        assertEquals(MANUAL,link.decide(1,6000L,false,true))
        assertEquals(CONNECT,link.decide(1,7000L,true,true))
        link.reset()
        link.lost(2,true,100)
        assertEquals(MANUAL,link.decide(2,180100L,true,false))
        link.reset()
        assertFalse(link.waiting)
        assertNull(link.decide(2,92000L,true,true))
        link.lost(3,true,93000L)
        assertEquals(CONNECT,link.decide(3,93100L,true,true))
        assertNull(link.decide(3,97000L,true,false))
    }

    @Test fun handshakeRetriesAreBoundedAndOnlyStableCallsRenewTheBudget() {
        val link = LiveRecovery()
        for (i in 0..2) {
            val t = 20_000L*i
            link.lost(i+1,true,t)
            val due = t+(3_000L shl i)
            assertEquals(WAIT_GRACE,link.decide(i+1,due-1,true,false))
            assertEquals(CONNECT,link.decide(i+1,due,true,false))
            assertFalse(link.replacement)
        }
        link.lost(4,true,61_000L,60_000L)
        assertTrue(link.replacement)
        assertEquals(MANUAL,link.decide(4,90_000L,true,false))
        link.lost(5,true,160_000L,99_000L)
        assertEquals(CONNECT,link.decide(5,163_000L,true,false))
    }

    @Test fun recoveryAcknowledgesWithoutRestartingTheLastStory() {
        val call = LiveSession.create(LiveSession.client(),"sk-synthetic-only-for-unit-testing",
            "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",context="walk-context",
            arrival="old-story",reconnect=true)
        val session = JSONObject(Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
            .getJSONObject("session").getJSONArray("input").toString()
        assertTrue("снова на связи" in session && "walk-context" in session)
        assertFalse("old-story" in session)
    }
}
