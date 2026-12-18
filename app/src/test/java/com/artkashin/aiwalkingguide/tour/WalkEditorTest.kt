package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.net.WalkSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WalkEditorTest {
    private val stats = "Население города составляет 200 000 человек. Муниципалитет предлагает работу в школах."
    private val story = "В 1840 году жители спасли старую мельницу. Её колесо до сих пор видно с моста."
    private val place = Poi("wd:Q1", "Оденсе", Position(55.4,10.4), stats,
        "https://ru.wikipedia.org/wiki/Оденсе", setOf("wiki:ru:12"))
    private val other = place.copy(extract=story, source="https://en.wikipedia.org/wiki/Odense")

    @Test fun historyBeatsStatisticsAndForeignHostsAreIgnored() {
        val sections = "Город\n== Население ==\n123456\n== История ==\n$story\n== Экономика ==\nвакансии"
        val result = WalkSource.select(sections, "Город")
        assertTrue(result.contains(story))
        assertFalse(result.contains("123456"))
        assertFalse(result.contains("вакансии"))
        assertEquals("ru" to "12", WalkSource.pageId(place))
        assertNull(WalkSource.pageId(place.copy(source="https://example.org/wiki/test")))
        assertFalse(WalkEditor.reject(story))
        assertTrue(WalkEditor.reject(stats))
    }
    @Test fun thinFirstSourceCostsNoGeneration() = runBlocking {
        var calls = 0
        val chosen = WalkEditor.choose(place, { other }) { calls++; it.extract }
        assertEquals(other to story, chosen)
        assertEquals(1, calls)
    }
    @Test fun weakDraftGetsOnlyOneRetry() = runBlocking {
        var calls = 0
        val chosen = WalkEditor.choose(place.copy(extract="Старый город"), { other }) {
            calls++
            if (calls == 1) stats else "SILENCE"
        }
        assertEquals("SILENCE", chosen.second)
        assertEquals(2, calls)
    }
    @Test fun strongFirstDraftStopsImmediately() = runBlocking {
        val chosen = WalkEditor.choose(other, { error("Unexpected lookup") }) { story }
        assertEquals(story, chosen.second)
    }
}
