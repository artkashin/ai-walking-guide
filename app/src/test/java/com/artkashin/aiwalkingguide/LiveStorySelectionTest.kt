package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import kotlinx.coroutines.*
import okio.Buffer
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveStorySelectionTest {
    @Test fun noAutomaticResearchForPrivateCardsOrWhenDisabled() = runBlocking {
        suspend fun review(personal:Boolean, enabled:Boolean) {
            var requests = 0
            val client = LiveSession.client().newBuilder().addInterceptor { chain ->
                requests++
                val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                check(!JSONObject(body).has("tools"))
                val rating = result(2,"on_request").put("needs_research",true)
                val part = JSONObject().put("type","output_text").put("text",rating.toString())
                val message = JSONObject().put("content",JSONArray().put(part))
                val event = JSONObject().put("type","response.completed")
                    .put("response",JSONObject().put("output",JSONArray().put(message)))
                okhttp3.Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).request(chain.request())
                    .message("test").code(200).body(("data: $event\n\n").toResponseBody()).build()
            }.build()
            val place = if (personal) house.copy(source="guide-pack:one") else house
            val decision = LiveEditor.assess(place,null,enabled,"",client,"fake","chosen") {}
            assertFalse(decision.automatic)
            assertEquals(1,requests)
        }
        review(true,true)
        review(false,false)
    }

    private val point = Position(55.39,10.39,6f,10000L)
    private val house = Poi("house","Дом Андерсена",point,"Местная история","https://example.org/")
    private val settings = LiveSelection.Profile(1L,"test",emptyList(),false,false)
    private fun result(score: Int, recommendation: String) = JSONObject()
        .put("score",score).put("recommendation",recommendation).put("reason","История")
        .put("relevance",4).put("narration","Дом Андерсена сохранился.")
        .put("sources",JSONArray(listOf(house.source,"https://fabricated.example/")))
        .put("topics",JSONArray(listOf("Детство")))

    @Test fun onlyPreparedValidStoriesStartAutomatically() {
        val actions = listOf("skip","on_request","brief","tell","priority")
        for (i in 1..5) {
            val review = LiveEditor.parse(result(i,actions[i-1]),setOf(house.source))
            assertEquals(i >= 3, review.automatic)
            assertEquals(listOf(house.source),review.sources)
            assertFalse(review.card(house).contains("fabricated"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LiveEditor.parse(result(2,"tell"),emptySet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            LiveEditor.parse(result(3,"brief").put("narration","слово ".repeat(46)),emptySet())
        }
        val card = JSONObject(LiveArrivals.card(house))
        assertEquals(LookupRoute.LOCAL,QuestionSearch().route("Расскажи о доме","id",card,false))
    }

    @Test fun reviewUsesSelectedPlanModelWithoutWebOrGps() {
        val req = LiveWeb.editorialRequest(LiveSession.client(),"test","chosen",
            JSONObject(LiveArrivals.card(house)),WalkMemory().snapshot(house.title)).request()
        val body = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
        assertFalse(body.has("tools"))
        assertTrue(body.getString("instructions").contains(LiveStoryStyle.narration))
        assertFalse(body.toString().contains("55.39"))
        assertEquals("chosen",body.getString("model"))
        val part = JSONObject().put("type","output_text").put("text",result(4,"tell").toString())
        val content = JSONObject().put("content",JSONArray().put(part))
        val event = JSONObject().put("type","response.completed")
            .put("response",JSONObject().put("output",JSONArray().put(content)))
        assertEquals(4,LiveWeb.streamed(Buffer().writeUtf8("data: $event\n\n"),editorial=true).getInt("score"))
    }

    @Test fun priorityBeforeDistanceAndNoDuplicateAfterPause() {
        val arrivals = LiveArrivals()
        val garden = house.copy(id="garden",title="Сад",position=point.copy(lat=55.3901))
        fun step(t:Long, score:Int) = arrivals.accept(point.copy(fixElapsedRealtimeMs=t),t,
            listOf(house),listOf(garden),emptySet()) { if (it == garden) score else 2 }
        assertNull(step(10000L,1))
        assertNull(step(14000L,2))
        assertEquals(garden,step(18000L,5))
        assertTrue(arrivals.confirm(garden,18000L))
        assertNull(step(51000L,5))
        assertNull(step(55000L,5))
        val fresh = LiveArrivals()
        for (t in listOf(10000L,14000L)) {
            val selected = fresh.accept(point.copy(fixElapsedRealtimeMs=t),t,listOf(house),listOf(garden),emptySet()) {
                if (it == garden) 5 else 4
            }
            if (t==14000L) assertEquals(garden,selected)
        }
    }

    @Test fun staleFailedAndStoppedReviewsCannotStartCalls() = runBlocking {
        val pool = LiveSelection()
        val story = LiveEditor.parse(result(4,"tell"),emptySet())
        val delayed = CompletableDeferred<LiveStory>()
        pool.prepare(this,0L,settings,listOf(house)) { delayed.await() }
        yield()
        pool.prepare(this,1000L,settings,emptyList()) { error("out of range") }
        delayed.complete(story)
        yield()
        assertNull(pool[house])
        pool.prepare(this,2000L,settings,listOf(house)) { throw LiveWeb.failed(429) }
        while (pool.preparing) yield()
        assertNull(pool[house])
        assertTrue(pool.unavailable(4000L))
        pool.prepare(this,5000L,settings.copy(account=2L),listOf(house)) { story }
        while (pool.preparing) yield()
        assertEquals(story,pool[house])
        assertNull(pool[house.copy(extract="Изменённая карточка")])
        pool.prepare(this,6000L,settings.copy(group=true),emptyList()) { story }
        assertNull(pool[house])
        pool.prepare(this,7000L,settings,listOf(house)) { delay(1000L); story }
        pool.reset()
        yield()
        assertNull(pool[house])
    }
}
