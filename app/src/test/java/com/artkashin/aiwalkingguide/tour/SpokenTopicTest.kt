package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.audio.NarrationItem
import org.junit.Assert.*
import org.junit.Test

class SpokenTopicTest {
    private val boat = Poi("boat", "Бумажный кораблик", Position(55.395, 10.390), "Сталь", "")
    private val story = NarrationItem("legacy", boat, "Посмотрите на сгибы. Бумажный кораблик сделан из стали.")

    @Test fun archivedStoryGetsOneIntroductionWithoutChangingStoredText() {
        val audio = story.spokenText()
        assertEquals("Это Бумажный кораблик.\n\n" + story.text, audio)
        assertEquals(audio, story.copy(text = audio).spokenText())
        assertTrue(story.text.startsWith("Посмотрите"))
    }

    @Test fun naturalOpeningAndUnrelatedAnswersAreLeftAlone() {
        for (text in listOf("Скульптура «Бумажный кораблик» стоит на воде.", "SILENCE", "")) {
            assertEquals(text, story.copy(text = text).spokenText())
        }
        assertEquals(story.text, story.copy(kind = "FOLLOW_UP").spokenText())
        assertEquals(story.text, story.copy(poi = null).spokenText())
    }

    @Test fun photoIdentificationRemainsTentativeAndDoesNotRepeatArtist() {
        val item = story.copy(kind = "MUSEUM", poi = boat.copy(title = "Страшный суд — Якоб Йорданс"))
        assertTrue(item.spokenText().startsWith("На снимке, предположительно, Страшный суд."))
        val named = item.copy(text = "Вероятно, это «Страшный суд» Якоба Йорданса.")
        assertEquals(named.text, named.spokenText())
    }

    @Test fun everyDepthIntroducesTheSubject() {
        for (p in listOf(boat, boat.copy(id = "art:photo"))) for (length in StoryLengths.all) {
            assertTrue(StoryPrompts.story(p, length).contains("В первом коротком предложении назови объект"))
        }
    }
}
