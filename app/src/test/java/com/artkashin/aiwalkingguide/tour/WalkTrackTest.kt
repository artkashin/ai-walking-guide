package com.artkashin.aiwalkingguide.tour

import org.junit.Assert.*
import org.junit.Test

class WalkTrackTest {
    private fun fix(metres: Int, time: Long) = Position(metres / 111195.0, 0.0, 5f, time)
    private fun place(n: Int) = Poi("p$n", "Place $n", fix(n, 0), "fact ".repeat(30), "source")

    @Test fun jumpDoesNotTriggerAndSignalLossBreaksTheLine() {
        val history = WalkingFixes()
        assertTrue(history.accept(fix(130, 0))!!.startsSegment)
        assertNull(history.accept(fix(0, 3000)))
        assertFalse(history.accept(fix(126, 6000))!!.startsSegment)
        assertNull(history.accept(fix(127, 5000)))
        assertNull(history.accept(fix(11, 50000)))
        assertTrue(history.accept(fix(9, 53000))!!.startsSegment)
        assertNull(history.previous)
        assertNotNull(history.accept(fix(6, 56000)))
        assertEquals(53000L, history.previous!!.fixElapsedRealtimeMs)
    }

    @Test fun requiresTwoNearAccurateFixes() {
        val p = place(0)
        fun candidate(a: Int, b: Int, accuracy: Float = 5f) = GuidePolicy.candidate(
            fix(b, 3000).copy(accuracy = accuracy), listOf(p), emptySet(), previous = fix(a, 0))
        assertNull(candidate(130, 130))
        assertNull(candidate(40, 15))
        assertNull(candidate(15, 23))
        assertNull(candidate(10, 5, 25f))
        assertEquals(p, candidate(19, 16))
    }

    @Test fun denseCentreAndSparseOutskirtsUseDifferentRadii() {
        val town = place(1).copy(title = "Odense Municipality")
        val hall = place(8).copy(title = "Odense City Hall")
        val origin = fix(0, 0)
        val dense = GuidePolicy.nearby(origin, (1..24).map(::place) + place(1100))
        assertEquals(24, dense.size)
        assertEquals(listOf(hall, place(1100), town), GuidePolicy.nearby(origin, listOf(town, hall, place(1100), place(2100))))
        assertEquals(hall, GuidePolicy.candidate(origin, listOf(town, hall), emptySet()))
    }
}
