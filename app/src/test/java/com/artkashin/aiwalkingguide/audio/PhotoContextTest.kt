package com.artkashin.aiwalkingguide.audio

import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test

class PhotoContextTest {
    @Test fun optInOnlyBoundedNamesWithoutCoordinatesOrNotes() {
        val poi = Poi("id", "Local", Position(55.42, 10.1), "private", "source")
        val plan = (1..4).map { poi.copy(title = "Goal$it") }
        val allowed = photoContext(true, 10, listOf(poi), plan, true)
        assertTrue("Local" in allowed && "Goal3" in allowed)
        assertFalse("Goal4" in allowed || "55.42" in allowed || "private" in allowed)
        assertFalse("Goal" in photoContext(true, 10, listOf(poi), plan, false))
        assertFalse("Local" in photoContext(true, 30001, listOf(poi), plan, true))
        assertFalse("Goal" in photoContext(false, 10, listOf(poi), plan, true))
    }
}
