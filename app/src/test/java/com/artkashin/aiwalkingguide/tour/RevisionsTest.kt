package com.artkashin.aiwalkingguide.tour

import org.junit.Assert.*
import org.junit.Test

class RevisionsTest {
    @Test fun freeAndPlannedWalks() {
        val hall=Poi("h","Town hall",Position(55.4,10.4),"","fixture")
        val yard=hall.copy(id="y",title="Courtyard")
        val visit=Observation(Evidence.VISIT,"yard","User",yard,confirmed=true)
        val door=Observation(Evidence.DETAIL,"Doorway","User",yard)
        val free=WalkReview("w",null,listOf(yard),listOf(visit,door))
        assertEquals(listOf(yard),free.preview(free.proposals().take(1)))
        val v1=ProgramVersion("v1","p",1,null,"Old town","History",listOf(hall))
        val walk=free.copy(plan=v1)
        val proposed=walk.proposals()
        assertEquals(v1.stops,walk.preview(emptyList()))
        val partial=proposed.filterNot { it.change==Change.REVIEW_MISSED }
        assertEquals(listOf(hall,yard.copy(note="Doorway")),walk.preview(partial+partial))
        assertEquals(hall,walk.preview(proposed).last())
        assertEquals(listOf(hall),v1.stops)
    }
}
