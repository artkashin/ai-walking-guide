package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.m02s.CaptureGate
import com.artkashin.aiwalkingguide.net.ServiceFailure
import org.junit.Assert.*
import org.junit.Test

class WalkSessionPolicyTest {
    @Test fun oneRetryAndNoCrossPlaceOrCrossSessionSuppression() {
        val first=Poi("a","A",Position(55.4,10.4),"facts","local")
        val alias=first.copy(id="wd:Q1",aliases=setOf("a"))
        val policy=StoryFailures()
        policy.failed(first,10)
        assertTrue(policy.blocks(alias,100))
        assertFalse(policy.blocks(first.copy(id="b"),100))
        assertFalse(policy.blocks(alias,120010))
        policy.failed(alias,120011)
        assertTrue(policy.blocks(first,7200000))
        policy.clear()
        assertFalse(policy.blocks(first,7200001))
        assertFalse(policy.requiresUser(ServiceFailure("service",503)))
        assertFalse(policy.requiresUser(java.io.IOException()))
        for(code in listOf(401,403,429)) assertTrue(policy.requiresUser(ServiceFailure("account",code)))
    }

    @Test fun microphoneLeaseIsExclusiveAndStaleReleaseCannotDropANewOwner() {
        val gate=CaptureGate()
        val live=Any()
        val glasses=Any()
        assertTrue(gate.acquire(live))
        assertFalse(gate.acquire(glasses))
        gate.release(live)
        assertTrue(gate.acquire(glasses))
        gate.release(live)
        assertFalse(gate.acquire(live))
        gate.release(glasses)
        assertTrue(gate.acquire(live))
    }
}
