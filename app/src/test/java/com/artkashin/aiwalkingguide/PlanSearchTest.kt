package com.artkashin.aiwalkingguide

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlanSearchTest {
    private val languages = PlanSearch.languages("Coworking Plus, Odense, Danmark", null)
    private fun report(code: String) = JSONObject().put("text","fact $code")
        .put("urls",JSONArray(listOf("https://shared.example/","https://$code.example/")))

    @Test fun firstAnswerDoesNotWaitForOtherLanguages() = runBlocking {
        withTimeout(5000L) {
            assertEquals(listOf("da","en","ru"),languages)
            val requested = Channel<String>(3)
            val gates = languages.associateWith { CompletableDeferred<Unit>() }
            val updates = Channel<JSONObject>(4)
            val job = launch {
                PlanSearch.collect(languages,{ code, _ ->
                    requested.send(code)
                    gates.getValue(code).await()
                    report(code)
                },{ results, _ ->
                    assertEquals(listOf("en","da","ru"),results.map { it.getString("language") })
                    JSONObject().put("text","Итог").put("addition","Новые данные")
                },{ updates.trySend(it).getOrThrow() })
            }
            assertEquals(languages.toSet(), List(3) { requested.receive() }.toSet())
            gates.getValue("en").complete(Unit)
            val first = updates.receive()
            assertEquals("first",first.getString("phase"))
            assertEquals("fact en",first.getString("text"))
            gates.getValue("da").complete(Unit)
            assertEquals("evidence",updates.receive().getString("phase"))
            gates.getValue("ru").complete(Unit)
            assertEquals("evidence",updates.receive().getString("phase"))
            val result = updates.receive()
            assertEquals("addition",result.getString("phase"))
            assertEquals(4,result.getJSONArray("urls").length())
            job.join()
        }
    }

    @Test fun partialResultsKeepFirstAnswerAndRealSources() = runBlocking {
        for (one in listOf(true,false)) {
            val updates = mutableListOf<JSONObject>()
            var merges = 0
            PlanSearch.collect(languages,{ code, _ ->
                if (code=="ru" || one && code=="en") throw LiveWeb.failed(429)
                report(code)
            },{ _,_ -> merges++; error("unavailable") },{ updates.add(it) })
            assertEquals(0,merges)
            assertEquals("partial",updates.last().getString("phase"))
            assertEquals(updates.first().getString("text"),updates.last().getString("text"))
            assertEquals(if (one) 2 else 3,updates.last().getJSONArray("urls").length())
        }
    }

    @Test fun interruptCancelsOutstandingLanguagesAndSkipsSummary() = runBlocking {
        val started = Channel<String>(3)
        val stopped = mutableSetOf<String>()
        val job = launch {
            PlanSearch.collect(languages,{ code, _ ->
                started.send(code)
                try { awaitCancellation() } finally { stopped.add(code) }
            },{ _,_ -> error("no summary after cancellation") },{ error("stale update") })
        }
        withTimeout(5000L) { repeat(3) { started.receive() } }
        job.cancelAndJoin()
        assertEquals(languages.toSet(),stopped)
    }

    @Test fun eachSearchHasALanguageAndSynthesisHasNoSearchTool() {
        val client = LiveSession.client()
        fun body(call: okhttp3.Call) = JSONObject(Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
        for (code in languages) {
            val req = body(LiveWeb.planRequest(client,"test","model","Вопрос","Odense",code))
            val msg = req.getJSONArray("input").getJSONObject(0).getString("content")
            assertEquals(code, JSONObject(msg).getString("search_language"))
            assertTrue(req.has("tools"))
            assertTrue(req.getString("instructions").contains("до 200 слов"))
            assertTrue(req.getString("instructions").contains(LiveStoryStyle.narration))
        }
        val req = body(LiveWeb.synthesisRequest(client,"test","model","Вопрос",languages.map(::report),"",languages,"Odense"))
        assertTrue(req.getString("instructions").contains("до 300 слов"))
        assertTrue(req.getString("instructions").contains(LiveStoryStyle.narration))
        assertFalse(req.has("tools") || req.has("tool_choice") || req.getBoolean("store"))
        val event = """{"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"{\"summary\":\"Итог\",\"addition\":\"\"}"}]}]}}"""
        val result = LiveWeb.streamed(Buffer().writeUtf8("data: $event\n\n"),true)
        assertEquals("Итог", result.getString("text"))
        assertFalse(result.has("urls"))
    }

    @Test fun assessmentCanRefineTwiceAndStopWithoutRepeatingFacts() = runBlocking {
        val refinements = mutableListOf<String>()
        val updates = mutableListOf<JSONObject>()
        var round = 0
        PlanSearch.collect(languages,{ code, query ->
            if (query.isNotEmpty()) refinements.add("$code $query")
            report(code).put("text","fact $code $query")
        },{ results, previous ->
            assertEquals(if (round==0) 3 else 1,results.size)
            assertEquals(if (round==0) "" else "Сводка $round",previous)
            round++
            JSONObject().put("text","Сводка $round").put("addition","Новый факт")
                .put("next_query",listOf("архив","реестр","")[round-1]).put("next_language","da")
        },{ updates.add(it) })
        assertEquals(listOf("da архив","da реестр"),refinements)
        assertEquals(1,updates.count { it.getString("phase")=="addition" })
        assertEquals("Сводка 3",updates.last().getString("text"))
        assertFalse(updates.last().getBoolean("continuing"))
        assertTrue(updates.none { it.has("next_query") })
    }

    @Test fun repeatQueryOrNoNewEvidenceStopsLoop() = runBlocking {
        for (sameEvidence in listOf(true,false)) {
            var calls = 0
            var reviews = 0
            PlanSearch.collect(languages,{ code, query ->
                calls++
                check(calls<=4)
                report(if (sameEvidence) code else code+query)
            },{ _,_ ->
                reviews++
                JSONObject().put("text","Сводка").put("next_query","Проверить адрес").put("next_language","da")
            },{})
            assertEquals(4,calls)
            assertEquals(if (sameEvidence) 1 else 2,reviews)
        }
    }

    @Test fun cancellationDuringRefinementDoesNotPublishStaleAnswer() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val job = launch {
            PlanSearch.collect(languages,{ code, query ->
                if (query.isBlank()) report(code) else {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled = true }
                }
            },{ _,_ ->
                JSONObject().put("text","Сводка").put("next_query","новый источник").put("next_language","da")
            },{ assertTrue(it.getBoolean("continuing")) })
        }
        withTimeout(5000L) { started.await() }
        job.cancelAndJoin()
        assertTrue(cancelled)
    }

    @Test fun fullLengthRussianTextsReachLiveWithoutCharacterClipping() {
        val report = "достопримечательность ".repeat(199)+"конец"
        val summary = "достопримечательность ".repeat(299)+"итог"
        fun stream(output: String): Buffer {
            val citation = JSONObject().put("type","url_citation").put("url","https://example.org/")
            val part = JSONObject().put("type","output_text").put("text",output)
                .put("annotations",JSONArray().put(citation))
            val items = JSONArray().put(JSONObject().put("type","web_search_call").put("status","completed"))
                .put(JSONObject().put("content",JSONArray().put(part)))
            val event = JSONObject().put("type","response.completed").put("response",JSONObject().put("output",items))
            return Buffer().writeUtf8("data: $event\n\n")
        }
        assertEquals(report,LiveWeb.streamed(stream("$report лишнее")).getString("text"))
        val json = JSONObject().put("summary","$summary лишнее").put("addition","")
            .put("next_query","Odense arkiv").put("next_language","da")
        val merged = LiveWeb.streamed(stream(json.toString()),true)
        assertEquals(summary,merged.getString("text"))
        val request = LiveWeb.planRequest(LiveSession.client(),"test","selected","Место","Odense",
            merged.getString("next_language"),merged.getString("next_query")).request()
        val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        val content = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals("Odense arkiv",content.getString("refinement"))
        assertEquals("da",content.getString("search_language"))
    }
}
