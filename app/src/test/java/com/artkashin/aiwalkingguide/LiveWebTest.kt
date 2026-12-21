package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.GuideState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class LiveWebTest {
    @Test fun oneAttemptPerQuestion() {
        repeat(8) {
            val turn = QuestionSearch()
            assertTrue(turn.claim())
            assertFalse(turn.claim())
        }
        assertTrue(LiveWeb.requested("Расскажи о Coworking Plus", false, false))
        assertTrue(LiveWeb.requested("Проверь в интернете", false, true))
        assertTrue(LiveWeb.requested("А сколько?", true, false))
        assertFalse(LiveWeb.requested("Да", false, false))
        assertFalse(LiveWeb.requested("", true, false))
    }

    @Test fun shortFollowUpCarriesOnlyTheNamedPlace() {
        val subject = LiveWeb.subject("Расскажи о Coworking Plus, где работает Adaptive", "", "")
        assertEquals("Coworking Plus", subject)
        assertEquals(subject, LiveWeb.subject("А когда там открыто?", "", subject))
        assertEquals("Оденсе", LiveWeb.subject("Расскажи об Оденсе", "Оденсе", subject))
        assertEquals("", LiveWeb.subject("Проверь погоду в Копенгагене", "", subject))
        assertTrue(LiveWeb.requested("Где найти расписание?", true, true))
    }

    @Test fun planBodyAndTerminalEvents() {
        assertNotNull(LiveWeb.planProblem(GuideState()))
        val req = LiveWeb.planRequest(LiveSession.client(), "test", "selected-model", "Что тут?", "").request()
        val body = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
        assertEquals("selected-model", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        assertFalse(body.has("max_tool_calls") || body.has("max_output_tokens"))
        assertEquals(1,body.getJSONArray("input").length())
        val result = """{"type":"response.completed","response":{"output":[{"type":"web_search_call","status":"completed"},{"content":[{"type":"output_text","text":"Ответ","annotations":[{"type":"url_citation","url":"https://example.org/"}]}]}]}}"""
        assertEquals("Ответ",LiveWeb.streamed(Buffer().writeUtf8("data: $result\n\n")).getString("text"))
        assertThrows(LiveWeb.Failure::class.java) {
            LiveWeb.streamed(Buffer().writeUtf8("data: {\"type\":\"response.failed\"}\n\n"))
        }
        assertThrows(LiveWeb.Failure::class.java) {
            LiveWeb.streamed(Buffer().writeUtf8("data: {\"type\":\"response.output_text.delta\"}\n\n"))
        }
    }
}
