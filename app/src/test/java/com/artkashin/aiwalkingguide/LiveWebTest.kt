package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.GuideState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class LiveWebTest {
    @Test fun oneInvestigationPerQuestion() {
        repeat(8) {
            val turn = QuestionSearch()
            assertTrue(turn.claim())
            assertFalse(turn.claim())
        }
        fun route(q:String, token:String = "") = QuestionSearch().route(q,token,null,true)
        assertEquals(LookupRoute.WEB,route("Расскажи о Coworking Plus"))
        assertEquals(LookupRoute.WEB,route("Проверь в интернете"))
        assertEquals(LookupRoute.WEB,route("А сколько?","request"))
        assertEquals(LookupRoute.NONE,route("Да"))
        assertEquals(LookupRoute.NONE,route("","request"))
    }

    @Test fun shortFollowUpCarriesOnlyTheNamedPlace() {
        val subject = LiveWeb.subject("Расскажи о Coworking Plus, где работает Adaptive", "", "")
        assertEquals("Coworking Plus", subject)
        assertEquals(subject, LiveWeb.subject("А когда там открыто?", "", subject))
        assertEquals("Оденсе", LiveWeb.subject("Расскажи об Оденсе", "Оденсе", subject))
        assertEquals("", LiveWeb.subject("Проверь погоду в Копенгагене", "", subject))
        assertEquals(LookupRoute.WEB,QuestionSearch().route("Где найти расписание?","request",null,true))
    }

    @Test fun russianQuestionUsesDanishSearchAndTransparentProvider() {
        val q = "Что находится в коворкинг плюс?"
        val poi = com.artkashin.aiwalkingguide.tour.Poi("local","Coworking Plus",
            com.artkashin.aiwalkingguide.tour.Position(55.403289,10.398307),"","https://coworkingplus.dk/om-os/")
        val catalogue = listOf(poi to listOf("Коворкинг Плюс"))
        val hit = LiveGuide.context(GuideState(),catalogue,emptyList(),q,false,0L)
            .getJSONArray("places").getJSONObject(0)
        assertTrue(hit.getBoolean("matched"))
        assertEquals(LookupRoute.WEB,QuestionSearch().route(q,"",hit,true)) // empty extract
        val hint = LiveWeb.hint(q,hit.getString("title"),catalogue)
        assertTrue(hint.contains("Coworking Plus, Kochsgade 31 B, Odense"))
        assertTrue(hint.contains("Hvilke virksomheder"))
        val client = LiveSession.client()
        val key = "sk-" + "synthetic-only-for-unit-testing"
        run {
            val call = LiveWeb.planRequest(client,"test","model",q,hint)
            val text = Buffer().also { call.request().body!!.writeTo(it) }.readUtf8()
            val body = JSONObject(text)
            val input = body.optJSONArray("input")?.getJSONObject(0)?.getString("content")
                ?: body.getString("input")
            val content = JSONObject(input)
            assertEquals(hint,content.getString("place_hint"))
            assertEquals(q,content.getString("question"))
            assertTrue(body.getString("instructions").contains("по-датски"))
            assertFalse(input.contains("55.403289"))
        }
        fun prompt(web:Boolean):String {
            val request = LiveSession.create(client,key,"v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",webEnabled=web).request()
            return JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                .getJSONObject("session").getString("instructions")
        }
        assertTrue(prompt(false).contains("Веб-поиск выключен"))
        assertTrue(prompt(true).contains("не проверены"))
        assertTrue(prompt(true).contains("неподтверждённые обвинения"))
        assertTrue(prompt(true).contains("через подписку ChatGPT"))
        assertFalse(prompt(true).contains("платный веб-поиск"))
    }

    @Test fun stopCommandIsLocalAndBlocksLateDelegation() {
        for (command in listOf("Останови поиск!", "Стоп, поиск", "Отмени исследование", "Хватит искать")) {
            assertTrue(LiveKnowledge.stopSearch(command))
            assertEquals(LookupRoute.NONE,QuestionSearch().route(command,"id",null,true))
        }
        assertFalse(LiveKnowledge.stopSearch("Как остановить поиск?"))
        val turn = QuestionSearch()
        turn.stop()
        assertFalse(turn.claim())
        assertEquals(LookupRoute.NONE,turn.route("Обнови информацию","late",null,true))
        assertTrue(QuestionSearch().claim())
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
