package com.artkashin.aiwalkingguide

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

    @Test fun walkOffersReturnAndDistance() {
        val p=Poi("1","Hall",Position(55.4,10.4),"","")
        compose.setContent {
            MaterialTheme {
                WalkScreen(GuideState(active=true,position=p.position,goals=listOf(p)),
                    {},{},{},{},{},{},{},{},{},null)
            }
        }
        compose.onNodeWithText("Следующая цель · Hall · 0 м · осталось 1").assertExists()
    }
}
