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
                PlanSearch.collect(languages,{ code ->
                    requested.send(code)
                    gates.getValue(code).await()
                    report(code)
                },{ results ->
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
            PlanSearch.collect(languages,{ code ->
                if (code=="ru" || one && code=="en") throw LiveWeb.failed(429,true)
                report(code)
            },{ merges++; error("unavailable") },{ updates.add(it) })
            assertEquals(if (one) 0 else 1,merges)
            assertEquals("done",updates.last().getString("phase"))
            assertEquals(updates.first().getString("text"),updates.last().getString("text"))
            assertEquals(if (one) 2 else 3,updates.last().getJSONArray("urls").length())
        }
    }

    @Test fun interruptCancelsOutstandingLanguagesAndSkipsSummary() = runBlocking {
        val started = Channel<String>(3)
        val stopped = mutableSetOf<String>()
        val job = launch {
            PlanSearch.collect(languages,{ code ->
                started.send(code)
                try { awaitCancellation() } finally { stopped.add(code) }
            },{ error("no summary after cancellation") },{ error("stale update") })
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
        }
        val req = body(LiveWeb.synthesisRequest(client,"test","model","Вопрос",languages.map(::report)))
        assertFalse(req.has("tools") || req.has("tool_choice") || req.getBoolean("store"))
        val event = """{"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"{\"summary\":\"Итог\",\"addition\":\"\"}"}]}]}}"""
        val result = LiveWeb.streamed(Buffer().writeUtf8("data: $event\n\n"),true)
        assertEquals("Итог", result.getString("text"))
        assertFalse(result.has("urls"))
    }
}
