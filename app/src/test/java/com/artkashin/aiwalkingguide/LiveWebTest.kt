package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.GuideState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class LiveWebTest {
    @Test fun streamedSourcesCanArriveBeforeTheTerminalSnapshot() {
        val events = listOf(
            """{"type":"response.output_item.done","item":{"type":"web_search_call","status":"completed","action":{"sources":[{"url":"http://bad.example"},{"url":"https://example.org/zoo"}]}}}""",
            """{"type":"response.output_text.delta","delta":"Оденсе"}""",
            """{"type":"response.completed","response":{"status":"completed","output":[]}}"""
        )
        fun parse(lines:List<String>) = LiveWeb.streamed(Buffer().writeUtf8(lines.joinToString("\r\n\r\n") { "data: $it" }))
        val result = parse(events)
        assertEquals("Оденсе",result.getString("text"))
        assertEquals("https://example.org/zoo",result.getJSONArray("urls").getString(0))
        assertThrows(LiveWeb.Failure::class.java) { parse(events.dropLast(1)) }
        val citation = """{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"https://example.org/cited"}}"""
        val completed = """{"type":"response.web_search_call.completed"}"""
        assertEquals("https://example.org/cited",parse(listOf(completed,citation)+events.drop(1)).getJSONArray("urls").getString(0))
        assertThrows(LiveWeb.Failure::class.java) { parse(listOf(citation)+events.drop(1)) }
        assertThrows(LiveWeb.Failure::class.java) { parse(listOf(completed)+events.drop(1)) }
    }

    @Test fun diagnosticsNeverEchoProviderMessages() {
        val failure=LiveWeb.failed(403,JSONObject().put("code","subscription_sharing_unsupported_capability")
            .put("message","private-detail").put("param","private-detail"))
        assertTrue(failure.reason.contains("403"))
        assertTrue(failure.reason.contains("модели"))
        assertFalse(failure.reason.contains("private-detail"))
        assertTrue(LiveWeb.problem(java.net.SocketTimeoutException()).reason.contains("не успел"))
        val place=JSONObject().put("title","Музей")
        fun route(text:String)=QuestionSearch().route(text,"id",place,true)
        assertEquals(LookupRoute.WEB,route("Поищи в интернете, что здесь было раньше"))
        assertEquals(LookupRoute.WEB,route("Запусти веб-поиск"))
        assertEquals(LookupRoute.NONE,route("Где я сейчас?"))
        assertEquals(LookupRoute.NONE,route("Без интернета, что здесь?"))
    }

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
        assertEquals("web_search_call.action.sources",body.getJSONArray("include").getString(0))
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
