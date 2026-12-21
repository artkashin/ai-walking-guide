package com.artkashin.aiwalkingguide.pack

import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationPlaceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun savedAnswerBecomesOneNearbyPlaceOnlyWithConfirmedCoordinates() = runBlocking {
        val store = PackStore(folder.newFolder())
        val question = "Расскажи о Coworking Plus, где работает Adaptive как о достопримечательности"
        assertEquals("Coworking Plus", suggestedTitle(question))
        val draft = GuideCard(conversationId("answer:one"), locales = mapOf("ru" to
            Translation(suggestedTitle(question), "Здесь находилась велосипедная фабрика.")))
        val point = Position(55.39, 10.4)
        val state = GuideState(active = true, position = point, cards = store.addCard(draft))
        assertTrue(state.withLocalPlaces().isEmpty())
        val located = draft.copy(location = point)
        store.addCard(located)
        store.addCard(located)
        val walk = state.copy(cards = store.read())
        val place = walk.withLocalPlaces().single()
        assertEquals(place, GuidePolicy.candidate(point, listOf(place), emptySet()))
        assertEquals(draft.locales.getValue("ru").text, walk.localNarration(place)?.text)
        assertTrue(walk.copy(replay = true).withLocalPlaces().isEmpty())
        assertFalse(point.freshForPlace(100L))
        assertFalse(point.copy(fixElapsedRealtimeMs = 1L).freshForPlace(31000L))
        assertTrue(point.copy(fixElapsedRealtimeMs = 1L).freshForPlace(100L))
    }
}
