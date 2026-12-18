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
        val chosen = WalkEditor.choose(place, { other }) { p, _ -> calls++; p.extract }
        assertEquals(other to story, chosen)
        assertEquals(1, calls)
    }
    @Test fun weakDraftGetsOnlyOneRetry() = runBlocking {
        var calls = 0
        val chosen = WalkEditor.choose(place.copy(extract="Старый город"), { other }) { _, _ ->
            calls++
            if (calls == 1) stats else "SILENCE"
        }
        assertEquals("SILENCE", chosen.second)
        assertEquals(2, calls)
    }
    @Test fun strongFirstDraftStopsImmediately() = runBlocking {
        val chosen = WalkEditor.choose(other, { error("Unexpected lookup") }, "Краткий") { _, _ -> story }
        assertEquals(story, chosen.second)
    }

    @Test fun fullArticleWithoutSectionsIsKept() {
        assertEquals(story, WalkSource.select(story, "Мельница"))
    }

    @Test fun shortMuseumAndStreetDraftsGetOneRewriteWithoutInventingSources() = runBlocking {
        for (id in listOf("art:1", "wd:Q1")) {
            val material = other.copy(id = id, extract = story.repeat(14))
            val attempts = mutableListOf<Boolean>()
            val result = WalkEditor.choose(material, { check(id != "art:1"); null }) { _, rewrite ->
                attempts.add(rewrite)
                if (rewrite) story.repeat(16) else story
            }
            assertEquals(listOf(false, true), attempts)
            assertEquals(material to story.repeat(16), result)
        }
    }

    @Test fun richerSourceCanReplaceAOneFactDraft() = runBlocking {
        val rich = other.copy(extract = story.repeat(16))
        val selected = WalkEditor.choose(place.copy(extract = story), { rich }, "Подробный") { p, _ -> p.extract }
        assertEquals(rich, selected.first)
    }
}
