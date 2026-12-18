package com.artkashin.aiwalkingguide

import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DetourTest {
    @get:Rule val compose=createComposeRule()
    @Test fun nestedQuestionDoesNotReplaceParent() {
        val parent=Interruptions()
        val child=Interruptions()
        val item=NarrationItem("city",null,"City")
        val city=GuideState(active=true,automatic=true,selectedNarration=item,
            playback=PlaybackState("1","City",PlaybackPhase.PAUSED,3600,5000))
        parent.capture(city,false)
        val museum=city.copy(detour=true,selectedNarration=item.copy(id="museum"))
        child.capture(museum,true)
        assertFalse(museum.canAutoNarrate)
        assertEquals("museum",child.take()?.item?.id)
        assertEquals(Bookmark(item,3600,false,true),parent.take())
        assertNull(parent.take())
    }

    @Test fun processRestoresStoppedParentWithoutInventingSkip() {
        val ctx=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db=TourStore(ctx,"photo-restart.db")
        db.clear()
        val p=Poi("city","Hall",Position(55.4,10.4),"","")
        val version=db.saveVersion("Odense","History",listOf(p))
        val id=db.beginWalk(version.id)
        db.reserve(id,p)
        db.state(id,p,NarrationState.PLAYING)
        db.saveNarration(id,NarrationItem(p.id,p,"City"))
        db.saveNarration(id,NarrationItem("museum",null,"Museum"))
        db.close()
        ctx.getSharedPreferences("guide-settings",0).edit().putString("photo-walk",id)
            .putString("photo-item",p.id).putLong("photo-position",2400L).apply()
        compose.runOnIdle {
            val reopened=TourStore(ctx,"photo-restart.db")
            val guide=TourController(ctx,reopened)
            try {
                assertFalse(guide.state.value.active)
                assertFalse(guide.state.value.voice.enabled)
                assertEquals(PlaybackPhase.STOPPED,guide.state.value.playback.phase)
                assertEquals(2400L,guide.state.value.playback.positionMs)
                assertEquals(p,guide.state.value.selectedNarration?.poi)
                assertEquals(listOf("Hall" to "PAUSED"),reopened.history(id))
                assertEquals(version,guide.review().plan)
                assertEquals(listOf(p),guide.state.value.goals)
            } finally { guide.release() }
        }
    }

    @Test fun walkOffersReturnAndDistance() {
        val p=Poi("1","Hall",Position(55.4,10.4),"","")
        var destination: Poi? = null
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    WalkScreen(GuideState(active=true,position=p.position,goals=listOf(p)),
                        {},{},{},{},{ destination = it },{ _, _ -> },{},{},{},{},null)
                }
            }
        }
        compose.onNodeWithText("Следующая цель · Hall · осталось 1").assertExists()
        compose.onNodeWithText("0 м по прямой · Маршрут пешком").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(p, destination) }
    }

    @Test fun listenedNearbyPlaceStillOffersThreeLengthsAndDirections() {
        val place = Poi("wd:one","Мост",Position(55.40117,10.4),"","")
        val version = NarrationItem(StoryLengths.id(place.id, "Краткий"), place, "Текст", listened = true)
        val choices = mutableListOf<String?>()
        var destination: Poi? = null
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    WalkScreen(GuideState(position = Position(55.4,10.4), pois = listOf(place),
                        savedNarrations = listOf(version), listened = setOf(place.id), excluded = setOf(place.id)),
                        {}, {}, {}, {}, { destination = it }, { _, length -> choices.add(length) }, {}, {}, {}, {}, null)
                }
            }
        }
        compose.onNodeWithText("130 м по прямой · Маршрут пешком").performScrollTo().performClick()
        for (label in listOf("Подробный", "Средний", "Краткий ✓")) {
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        compose.runOnIdle {
            assertEquals(place, destination)
            assertEquals(listOf("Подробный", "Обычный", "Краткий"), choices)
        }
    }

    @Test fun radiusChangesOnlyOnApplyAndSupportsReset() {
        val radius = androidx.compose.runtime.mutableIntStateOf(20)
        compose.setContent {
            MaterialTheme { AutoRadiusButton(radius.intValue) { radius.intValue = it } }
        }
        compose.onNodeWithText("Радиус автостарта · 20 м").performClick()
        compose.onNodeWithText("−5 м").performClick()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Радиус автостарта · 20 м").performClick()
        compose.onNodeWithText("+5 м").performClick()
        compose.onNodeWithText("Применить").performClick()
        compose.onNodeWithText("Радиус автостарта · 25 м").performClick()
        compose.onNodeWithText("По умолчанию · 20 м").performScrollTo().performClick()
        compose.onNodeWithText("Применить").performClick()
        compose.onNodeWithText("Радиус автостарта · 20 м").assertIsDisplayed()
    }

    @Test fun requestedLengthWinsOverSavedShortStoryOnlyForItsPlace() {
        val place = Poi("wiki:da:1", "Мост", Position(55.4,10.4), "", "")
        val resolved = place.copy(id = "wd:Q1", aliases = setOf(place.id))
        val short = NarrationItem(StoryLengths.id(place.id, "Краткий"), place, "Короткий текст")
        val medium = NarrationItem(StoryLengths.id(resolved.id, "Обычный"), resolved, "Новый текст")
        val state = androidx.compose.runtime.mutableStateOf(GuideState(detail = "Краткий", savedNarrations = listOf(short)))
        compose.setContent {
            MaterialTheme {
                StoryButtons(place, state.value) { _, length ->
                    state.value = state.value.copy(current = resolved, requestedLength = length,
                        playback = PlaybackState(phase = PlaybackPhase.GENERATING))
                }
            }
        }
        compose.onNodeWithText("Краткий ✓").assertIsSelected()
        compose.onNodeWithText("Средний").performClick()
        compose.onNodeWithText("Средний").assertIsSelected().assertIsNotEnabled()
        compose.onNodeWithText("Краткий ✓").assertIsNotSelected()
        compose.onNodeWithText("Готовим рассказ · Средний · 230–290 слов").assertExists()
        compose.runOnIdle {
            state.value = state.value.copy(selectedNarration = medium, savedNarrations = listOf(short, medium),
                playback = PlaybackState(phase = PlaybackPhase.PLAYING))
        }
        compose.onNodeWithText("Средний ✓").assertIsSelected()
        compose.runOnIdle {
            state.value = state.value.copy(current = place.copy(id = "other"), selectedNarration = null,
                playback = PlaybackState(phase = PlaybackPhase.GENERATING))
        }
        compose.onNodeWithText("Краткий ✓").assertIsSelected()
    }
}
