package com.artkashin.aiwalkingguide.tour

import org.junit.Assert.*
import org.junit.Test

class StoryPromptsTest {
    private val place = Poi("wiki:en:1", "Мост", Position(48.856, 2.352), "Мост перестроили", "архив")

    @Test fun photographKeepsEvidenceButLimitsLocationAndUserInput() {
        val request = StoryPrompts.photo("Лувр" + " ".repeat(300) + "outside", "нет свежей позиции")
        assertTrue(request.contains("Лувр"))
        assertTrue(request.contains("нет свежей позиции"))
        assertFalse(request.contains("outside"))
        assertTrue(request.contains("этикетка"))
        assertTrue(request.contains("\"confidence\""))
        assertTrue(request.contains("\"facts\""))
    }

    @Test fun museumAndStreetUseDifferentEvidenceWithoutCoordinates() {
        val street = StoryPrompts.story(place, "Обычный")
        val photo = StoryPrompts.story(place.copy(id="art:1", extract="Рука касается ткани"), "Обычный")
        assertTrue(street.contains("Мост перестроили"))
        assertFalse(street.contains("экспонат"))
        assertTrue(photo.contains("Рука касается ткани"))
        assertTrue(photo.contains("гипотезой"))
        for (request in listOf(street, photo)) {
            assertFalse(request.contains("48.856"))
            assertTrue(request.contains("SILENCE"))
        }
    }

    @Test fun detailChangesDepthAndSourceIsBounded() {
        val source = place.copy(extract = "x".repeat(5500) + "outside")
        val prompts = listOf("Краткий", "Обычный", "Подробный").map { StoryPrompts.story(source, it) }
        assertEquals(3, prompts.distinct().size)
        assertTrue(prompts.none { it.contains("outside") })
    }
}
