package com.artkashin.aiwalkingguide.tour

import org.junit.Assert.*
import org.junit.Test
import com.artkashin.aiwalkingguide.net.WalkSource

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

    @Test fun expireDistancesAndRefreshAfterMoving() {
        val point = fix(0, 1000)
        val state = GuideState(active = true, position = point, pois = listOf(place(20)))
        assertSame(state, state.expirePosition(13000))
        val expired = state.expirePosition(13001)
        assertNull(expired.position)
        assertTrue(expired.pois.isEmpty())
        assertTrue(expired.gpsUncertain)
        assertTrue(needsNearbyRefresh(point, null, 0))
        assertFalse(needsNearbyRefresh(fix(20, 22000), point, 21000))
        assertTrue(needsNearbyRefresh(fix(50, 22000), point, 21000))
        assertTrue(needsNearbyRefresh(fix(900, 11000), point, 10000))
        val history = WalkingFixes()
        assertNotNull(history.accept(point))
        assertNull(history.accept(fix(900, 14000)))
        assertTrue(history.accept(fix(903, 17000))!!.startsSegment)
        assertNull(history.previous)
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

    @Test fun odensePrefersDanishAndKeepsLanguageAliases() {
        assertEquals(listOf("da", "ru", "en"), WalkSource.editions(Position(55.4, 10.4), "UTC"))
        val da = place(2).copy(source="https://da.wikipedia.org/wiki/Kirke", aliases=setOf("wiki:da:3"))
        val en = da.copy(source="https://en.wikipedia.org/wiki/Church", aliases=setOf("wiki:en:4"))
        val church = WalkSource.merge(listOf(da, en)).single()
        assertEquals("da" to "3", WalkSource.pageId(church))
        assertTrue("wiki:en:4" in church.aliases)
        val sections = "== Indbyggertal ==\n12345\n== Historie ==\nKirken blev opført"
        val story = WalkSource.select(sections, "")
        assertTrue(story.contains("Kirken"))
        assertFalse(story.contains("12345"))
    }

    @Test fun dayRouteCombinesWalksAndKeepsPhotosLocal() {
        val one = place(1)
        val two = place(2)
        val events = listOf(
            Observation(Evidence.HEARD, "Story", "Player", one, time=10),
            Observation(Evidence.VISIT, "Visit", "User", one, time=20),
            Observation(Evidence.PHOTO, "Detail", "User", time=30, key="p", hasMedia=true),
            Observation(Evidence.HEARD, "Tomorrow", "Player", two, time=90000000))
        val days = dayRoutes(listOf(WalkReview("a", null, emptyList(), events),
            WalkReview("b", null, emptyList(), listOf(Observation(Evidence.HEARD, "Story", "Player", two, time=15)))),
            java.time.ZoneOffset.UTC)
        assertEquals(2, days.size)
        val day = days.values.first()
        assertEquals(listOf(one, two), day.stops.map { it.place })
        assertTrue(day.stops.first().visited)
        val result = day.preview(day.stops.drop(1), mapOf(LocalPhoto("a","p") to two.id)).single()
        assertEquals(two.id, result.id)
        assertEquals(listOf(LocalPhoto("a","p")), result.photos)
        assertTrue(result.note.contains("Detail"))
    }
}
