package com.artkashin.aiwalkingguide.tour

import org.junit.Assert.*
import org.junit.Test

class InterestsTest {
    @Test fun coffeePhotosConflictsAndDeletion() {
        val church=Poi("c","Church",Position(55.4,10.4),"","")
        val yard=church.copy(id="y",title="Courtyard")
        val factory=church.copy(id="f",title="Old factory")
        val history=ProgramVersion("v1","p",1,null,"History","History",listOf(church))
        val pause=Observation(Evidence.DETOUR,"Coffee","User",church,uncertain=true)
        val photo=Observation(Evidence.PHOTO,"Gate","User",yard,confirmed=true)
        val first=WalkReview("1",history,listOf(yard),listOf(pause)+List(20){photo.copy(key="$it")})
        val second=WalkReview("2",null,listOf(yard),listOf(
            Observation(Evidence.QUESTION,"When?","User",yard),
            Observation(Evidence.SKIP,"Gate","Player",yard),
            Observation(Evidence.REQUEST,"Factory","User",factory)))
        val walks=listOf(first,second)
        val result=interests(walks,true,0,emptySet())
        assertEquals(listOf(4,3),result.map { it.score })
        assertEquals(listOf(yard,church,factory),mixedPlaces(result,history.stops))
        assertEquals(1,interests(listOf(first),true,0,emptySet()).single().score)
        assertEquals(factory,interests(walks,true,0,setOf("y")).single().place)
        assertTrue(interests(walks,false,0,emptySet()).isEmpty())
        assertTrue(interests(walks,true,Long.MAX_VALUE,emptySet()).isEmpty())
        assertEquals(listOf(church),history.stops)
    }
}
