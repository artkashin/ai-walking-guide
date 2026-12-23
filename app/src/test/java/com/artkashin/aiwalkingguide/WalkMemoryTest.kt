package com.artkashin.aiwalkingguide

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WalkMemoryTest {
    @Test fun afterStandbyOnlySpokenExcerptsAndPreferencesSurvive() {
        val walk = WalkMemory()
        fun add(q:String, a:String, control:Boolean=false) =
            walk.remember(DiscussionTurn("1",0L,LiveTopic("Дом"),q,a,"UNREAD",control=control),"Дом")
        add("Мне интересны сказки", "Гадалка")
        repeat(5) { add("Дальше?", "Продолжение $it") }
        add("Останови поиск","CANCEL")
        add("Черновик","SECRET",true)
        val packet = walk.snapshot(walk.subject)
        assertEquals("Дом",LiveKnowledge.followUp("А что было дальше?",walk.subject))
        assertEquals("",LiveKnowledge.followUp("Где я сейчас?",walk.subject))
        assertEquals(4,packet.getJSONArray("recent").length())
        assertTrue(packet.toString().contains("сказки"))
        for (word in listOf("UNREAD","CANCEL","SECRET","Гадалка")) assertFalse(word in packet.toString())
        assertEquals("",WalkMemory().subject)
    }

    @Test fun webAndSynthesisGetSameBoundedContextWithoutCredentials() {
        val walk = WalkMemory()
        walk.remember(DiscussionTurn("2",1,LiveTopic("Дом"),"Ключ sk-synthetic-test","AQ.synthetic"),"Дом")
        val packet = walk.snapshot(walk.subject)
        val http = LiveSession.client()
        val calls = listOf(
            LiveWeb.planRequest(http,"test","model","Дальше?","Дом",walk=packet),
            LiveWeb.synthesisRequest(http,"test","model","Дальше?",listOf(JSONObject()),"",listOf("da"),"Дом",packet))
        for (call in calls) {
            val text = Buffer().also { call.request().body!!.writeTo(it) }.readUtf8()
            assertFalse(text.contains("synthetic"))
            val input = JSONObject(text).getJSONArray("input").getJSONObject(0).getString("content")
            assertEquals("Дом",JSONObject(input).getJSONObject("walk").getString("subject"))
        }
    }
}
