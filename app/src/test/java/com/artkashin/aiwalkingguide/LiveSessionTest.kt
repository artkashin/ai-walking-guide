package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.tour.Poi
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSessionTest {
    @Test fun unpromptedOdenseLandmarksUseFreshFixEvenWithoutANarration() {
        val catalogue = com.artkashin.aiwalkingguide.tour.CitySources(
            java.io.File("src/main/assets/places/odense.json").readText()).catalogue()
        val home = catalogue.first { it.first.title == "Дом детства Андерсена" }.first
        val fix = Position(home.position.lat-0.00026,home.position.lon,8f,10000L)
        fun hints(position: Position, time: Long, allowed: Boolean = true): List<JSONObject> {
            val state = com.artkashin.aiwalkingguide.tour.GuideState(active=true,position=position,gpsUncertain=false)
            val rows = LiveGuide.landmarks(LiveGuide.context(state,catalogue,emptyList(),"",allowed,time))
            return List(rows.length()) { rows.getJSONObject(it) }
        }
        val place = hints(fix,11000).single { it.getString("title")==home.title }
        assertTrue(place.getInt("distance_m") in 28..31)
        assertEquals(2,place.length())
        assertTrue(hints(fix,24000).isEmpty())
        assertTrue(hints(fix.copy(accuracy=33f),11000).isEmpty())
        assertTrue(hints(fix,11000,false).isEmpty())
        val atMuseum = hints(Position(55.39835988,10.39037571,7f,10000L),11000)
        assertTrue(atMuseum.any { it.getString("title").contains("родился") })
        assertTrue(atMuseum.first().getString("title").contains("Музей"))
    }

    private val fake = "sk-" + "synthetic-only-for-unit-testing"
    private val sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"

    private val here = Position(55.39604,10.39274,6f,10000L)
    private val museum = Poi("one","Музей",here,"Из коллекции гида","https://example.org",setOf("alias"))
    private val park = museum.copy(id="two",title="Парк",aliases=emptySet(),position=here.copy(lat=here.lat+0.00015))

    @Test fun requiresDistinctAccurateNearbyFixes() {
        val arrivals=LiveArrivals()
        fun fix(p:Position, t:Long)=arrivals.accept(p,t,emptyList(),listOf(museum),emptySet())
        assertNull(fix(here,30000))
        assertNull(fix(here.copy(accuracy=30f),10000))
        assertNull(fix(here.copy(lat=here.lat+0.001),10000))
        val inside=here.copy(fixElapsedRealtimeMs=14000L)
        assertNull(fix(inside,14000))
        assertNull(fix(inside,17000))
        assertEquals(museum,fix(here.copy(fixElapsedRealtimeMs=18000L),18000))
    }

    @Test fun routeFirstThenSecondStopAfterStandbyWithoutDuplicates() {
        val a=LiveArrivals()
        fun step(t:Long)=a.accept(here.copy(fixElapsedRealtimeMs=t),t,listOf(park),
            listOf(museum,museum.copy(id="alias",title="Museum",aliases=emptySet())),emptySet())
        assertNull(step(10000))
        assertEquals(park,step(14000))
        assertTrue(a.confirm(park,14000))
        a.resetFixes()
        assertNull(step(18000))
        assertNull(step(22000))
        assertNull(step(46000))
        assertEquals(museum,step(50000))
        a.abort(park) // late archival of the preceding discussion
        assertTrue(a.confirm(museum,50000))
        assertNull(step(85000))
        assertNull(step(89000))
    }

    @Test fun failedOpeningDoesNotConsumePlaceOrCooldown() {
        val arrivals = LiveArrivals()
        fun step(t:Long) = arrivals.accept(here.copy(fixElapsedRealtimeMs=t),t,listOf(museum),emptyList(),emptySet())
        assertNull(step(10000))
        assertEquals(museum,step(14000))
        arrivals.abort()
        assertFalse(arrivals.confirm(museum,15000))
        assertNull(step(17000))
        assertEquals(museum,step(21000))
        assertTrue(arrivals.confirm(museum,22000))
        assertFalse(arrivals.eligible(museum, emptySet()))
        assertFalse(arrivals.confirm(museum,23000))
    }

    @Test fun excludedAliasesDoNotTrigger() {
        val a=LiveArrivals()
        for (t in listOf(10000L,14000L))
            assertNull(a.accept(here.copy(fixElapsedRealtimeMs=t),t,listOf(museum),emptyList(),setOf("alias")))
    }

    @Test fun liveHubStartsWithOneShortGreetingAndNoEmptyContext() {
        val body=LiveSession.create(LiveSession.client(),fake,sdp,group=true,address=LiveAddress.LOCAL,hub=true).request().body!!
        val data=JSONObject(Buffer().also { body.writeTo(it) }.readUtf8()).getJSONObject("session")
        val rules=data.getString("instructions")
        assertTrue(rules.length<1500 && rules.contains("Гид") && rules.contains("групповой режим"))
        val input=data.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0)
        assertEquals("Скажи «Слушаю» и дай человеку задать вопрос.",input.getString("text"))
    }

    @Test fun arrivalStartsStoryWithoutVoiceOrExactLocation() {
        val body=LiveSession.create(LiveSession.client(),fake,sdp,"",LiveArrivals.card(museum)).request().body!!
        val prompt=JSONObject(Buffer().also { body.writeTo(it) }.readUtf8()).getJSONObject("session")
            .getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(prompt.contains("Не жди вопроса") && prompt.contains(museum.extract))
        assertFalse(prompt.contains("55.39604") || prompt.contains("Скажи «Слушаю»"))
    }

    @Test fun guideOnlyInstructionsAndAcousticBoundary() {
        fun instructions(address: LiveAddress): String {
            val request = LiveSession.create(LiveSession.client(),"sk-synthetic-only-for-unit-testing",
                "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",address=address)
            return JSONObject(Buffer().also { request.request().body!!.writeTo(it) }.readUtf8())
                .getJSONObject("session").getString("instructions")
        }
        assertEquals(LiveAddress.LIVE,LiveAddress.from(null))
        assertTrue("начале новой реплики" in instructions(LiveAddress.LIVE))
        assertTrue("Телефон открывает" in instructions(LiveAddress.LOCAL))
        assertFalse("сам замечай" in instructions(LiveAddress.LIVE))
        assertTrue("сам замечай" in instructions(LiveAddress.FREE))
        fun heard(word:String,start:Double,confidence:Double): Boolean {
            val item = JSONObject().put("word",word).put("start",start).put("end",start+0.25).put("conf",confidence)
            return GuideWord.accepts(JSONObject().put("result",org.json.JSONArray().put(item)))
        }
        assertTrue(heard("гид",0.15,0.95))
        assertFalse(heard("гид",0.55,1.0))
        assertFalse(heard("гид",0.15,0.42))
        assertFalse(heard("гиды",0.15,1.0))
        assertFalse(GuideWord.accepts(JSONObject()))
    }

    @Test fun guideOnly() {
        for(line in listOf("Окей, Лайв", "там гид", "наш гид остановись", "гидра", "гид", "не интересно", "остановись", "гиды рядом", "шум"))
            assertNull(GuideSpeech.body(line))
        assertEquals("что это",GuideSpeech.body("Гид, что это?"))
        fun intent(question:String)=GuideSpeech.intent(requireNotNull(GuideSpeech.body(question)))
        for(order in listOf("Гид, не интересно", "Гид, мне неинтересно", "Гид, остановись, пожалуйста"))
            assertEquals(GuideSpeech.Intent.SKIP,intent(order))
        assertEquals(GuideSpeech.Intent.QUESTION,intent("Гид, почему он сказал остановись?"))
        assertEquals(GuideSpeech.Intent.PAUSE,intent("Гид, пауза"))
        assertEquals(GuideSpeech.Intent.RESUME,intent("Гид, продолжай"))
        fun decoded(a:Double,b:Double)=GuideSpeech.parse(JSONObject("""{"text":"гид остановись","result":[
          {"word":"гид","conf":$a,"start":1.1},{"word":"остановись","conf":$b,"end":2.5}]}"""))
        assertNull(decoded(0.65,1.0))
        assertNull(decoded(1.0,0.5))
        assertEquals("остановись",decoded(0.95,0.95)?.body)
    }

    @Test fun routeAndCatalogueWithoutCoordinates() {
        val p = com.artkashin.aiwalkingguide.tour.Position(55.39781,10.39201,10f,1000L)
        val poi=com.artkashin.aiwalkingguide.tour.Poi("test","Бумажный кораблик",p,"Факты гида","https://example.org")
        val s=com.artkashin.aiwalkingguide.tour.GuideState(active=true,position=p,goals=listOf(poi))
        val shared=LiveGuide.context(s,emptyList(),emptyList(),"",true,2000L).toString()
        assertTrue(shared.contains("Факты гида") && shared.contains("distance_m"))
        assertFalse(shared.contains("55.39781"))
        assertFalse(LiveGuide.context(s,emptyList(),emptyList(),"",true,41000L).toString().contains("distance_m"))
        assertFalse(LiveGuide.context(s,emptyList(),emptyList(),"",false,2000L).toString().contains("кораблик"))
        assertTrue(LiveGuide.context(s,listOf(poi to listOf("Paper Boat")),emptyList(),"расскажи про бумажный кораблик",false,2000L).toString().contains("Факты гида"))
    }

    @Test fun previousChurchDoesNotFollowTheVisitorToCoworking() {
        val office = Position(55.403289,10.398307,8f,20000L)
        val church = museum.copy(title="Sankt Albani Kirke",position=Position(55.395,10.392))
        val coworking = park.copy(title="Coworking Plus",position=office)
        val s = com.artkashin.aiwalkingguide.tour.GuideState(active=true,position=office,current=church,
            goals=listOf(church),pois=listOf(church))
        fun context(time:Long, q:String="", state:com.artkashin.aiwalkingguide.tour.GuideState=s) =
            LiveGuide.context(state,listOf(coworking to emptyList()),emptyList(),q,true,time)
        assertFalse(context(21000).toString().contains("Albani"))
        assertTrue(LiveGuide.asksWhere("Где я сейчас?"))
        assertEquals("Coworking Plus", LiveGuide.nearby(context(21000,"Где я сейчас?"))?.getString("title"))
        assertNull(LiveGuide.nearby(context(32001)))
        assertNull(LiveGuide.nearby(context(21000,state=s.copy(gpsUncertain=true))))
        assertNull(LiveGuide.nearby(context(21000,state=s.copy(replay=true))))
        assertNull(LiveGuide.nearby(context(21000,state=s.copy(position=office.copy(accuracy=33f)))))
        assertNull(LiveGuide.position(true,office,null,32001L))
        assertTrue(context(21000,"расскажи про Albani").toString().contains("Albani"))
        assertEquals("Coworking Plus",LiveGuide.nearby(context(21000,"расскажи про Albani"))?.getString("title"))
    }

    @Test fun locationIsOptInFreshAndDirectionIsConditional() {
        val p = com.artkashin.aiwalkingguide.tour.Position(55.39781,10.39201,6f,20000L)
        val before=p.copy(lon=p.lon-0.0005,fixElapsedRealtimeMs=4000L)
        assertNull(LiveGuide.position(false,p,before,21000L))
        assertNull(LiveGuide.position(true,p,before,51000L))
        assertNull(LiveGuide.position(true,p.copy(accuracy=70f),before,21000L))
        assertNull(LiveGuide.position(true,p,null,19000L))
        val fix=LiveGuide.position(true,p,before,21000L)!!
        assertEquals(90,fix.getInt("movement_degrees"))
        assertEquals(6,fix.getInt("accuracy_m"))
        assertFalse(LiveGuide.position(true,p,p.copy(fixElapsedRealtimeMs=3000L),21000L)!!.has("movement_degrees"))
    }

    @Test fun groundedSearch() {
        val result=JSONObject("""{"output":[{"type":"web_search_call","status":"completed"},{"type":"message","content":[{"type":"output_text","text":"Ответ","annotations":[{"type":"url_citation","url":"https://example.org"}]}]}]}""")
        assertEquals("Ответ",LiveGuide.parse(result).getString("text"))
        result.getJSONArray("output").remove(0)
        assertThrows(IllegalStateException::class.java) { LiveGuide.parse(result) }
    }

    @Test fun onlyProjectSecrets() {
        assertTrue(LiveSession.valid(fake))
        for (invalid in listOf("", "1234567890123456", "https://example.org#$fake", "$fake\nextra", "sk-admin-$fake"))
            assertFalse(LiveSession.valid(invalid))
    }

    @Test fun nativeRequestAndResponse() {
        val client = LiveSession.client()
        assertFalse(client.followRedirects)
        assertFalse(client.retryOnConnectionFailure)
        val call = LiveSession.create(client.newBuilder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("https://api.openai.com/v1/live/sessions", req.url.toString())
            assertEquals("POST", req.method)
            assertEquals("Bearer $fake", req.header("Authorization"))
            val body = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
            assertFalse(body.contains(fake))
            val obj = JSONObject(body)
            val session = obj.getJSONObject("session")
            assertEquals("gpt-live-1.2",session.getString("model"))
            assertTrue(session.getString("instructions").contains(LiveStoryStyle.narration))
            assertFalse(session.getBoolean("store"))
            assertEquals("client",session.getJSONObject("delegation").getString("type"))
            assertEquals("webrtc",obj.getJSONObject("transport").getString("type"))
            assertEquals(sdp,obj.getJSONObject("transport").getString("sdp"))
            Response.Builder().protocol(Protocol.HTTP_1_1).request(req).message("Created").code(201)
                .body(JSONObject().put("transport",JSONObject().put("sdp",sdp)).toString().toResponseBody()).build()
        }.build(), fake, sdp)
        assertEquals(sdp, LiveSession.exchange(call))
    }

    @Test fun providerErrorsAreRedacted() {
        for (status in listOf(201,302,400,401,403,429,500)) {
            val client = LiveSession.client().newBuilder().addInterceptor {
                Response.Builder().protocol(Protocol.HTTP_1_1).request(it.request()).message(fake).code(status)
                    .body(fake.toResponseBody()).build()
            }.build()
            val error = assertThrows(LiveFailure::class.java) {
                LiveSession.exchange(LiveSession.create(client,fake,sdp))
            }
            assertFalse(error.message!!.contains(fake))
        }
    }
}
