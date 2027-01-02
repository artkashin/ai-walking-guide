package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class OdenseSourcesTest {
    @get:Rule val compose = createComposeRule()
    private val river = Position(55.396, 10.391)
    private fun catalog() = CitySources(InstrumentationRegistry.getInstrumentation().targetContext
        .assets.open("places/odense.json").bufferedReader().use { it.readText() })

    @Test fun bundledRiverWalkWithoutNetworkResults() {
        val catalog = catalog()
        val places = catalog.nearby(river, emptyList())
        val visible = GuidePolicy.nearby(river, places)
        val titles = mapOf("638984" to "Место стирки белья на реке Оденсе",
            "664944" to "Бывшая школа для бедных", "638996" to "Бумажный кораблик",
            "633857" to "Стойкий оловянный солдатик")
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WalkScreen(GuideState(position = river, pois = places),
                        {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, null)
                }
            }
        }
        for ((key, title) in titles) {
            val p = visible.single { it.title == title }
            assertEquals("odense:visit:$key", p.id)
            assertTrue(p.source.endsWith("gdk$key"))
            assertTrue(p.sourceLabel().startsWith("VisitOdense"))
            assertTrue(p.position.distance(river) < 150)
            assertFalse(WalkEditor.reject(p.extract))
            assertTrue(StoryPrompts.story(p, "Обычный").contains(p.extract))
            assertEquals(p, GuidePolicy.candidate(p.position, places, emptySet(), previous = p.position.copy(lat = p.position.lat + 0.00002)))
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        assertEquals(3, places.count { it.sourceLabel().startsWith("Wikivoyage") })
        assertTrue(catalog.nearby(Position(55.6761, 12.5683), emptyList()).isEmpty())
    }

    @Test fun nearbyAliasesAndSameWikidataIdCollapseButDistantNamesRemain() {
        val school = Poi("wiki:da:1", "Fattigskolen", Position(55.3965,10.39207), "", "")
        val other = school.copy(id = "wiki:da:2", position = Position(55.402,10.392))
        val church = Poi("wd:Q492584", "Domkirke", river, "Церковь на площади. ".repeat(10), "https://da.wikipedia.org/")
        val result = catalog().nearby(river, listOf(school, other, church))
        assertEquals(catalog().catalogue().size + 1, result.size)
        assertTrue(other in result)
        assertTrue(school.id in result.single { it.id == "odense:visit:664944" }.aliases)
        assertEquals(church, result.single { it.id == church.id })
    }

    @Test fun coworkingIsTheNearestLocalStopAtKochsgade() {
        val here = Position(55.403289, 10.398307, 7f, 6000L)
        val items = catalog().nearby(here, emptyList())
        assertEquals("Coworking Plus", GuidePolicy.nearby(here, items).first().title)
        assertEquals("Coworking Plus", GuidePolicy.candidate(here, items, emptySet())?.title)
    }

    @Test fun threeAndersenStopsHaveSeparateArrivalZones() {
        val places = catalog().nearby(river, emptyList())
        for ((id, fix) in mapOf("wd:Q490485" to Position(55.39836, 10.39038),
            "wd:Q1522203" to Position(55.39866, 10.3906),
            "odense:visit:631940" to Position(55.394565, 10.387407))) {
            assertEquals(id, GuidePolicy.candidate(fix, places, emptySet())?.id)
        }
    }
}
