package com.artkashin.aiwalkingguide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class GuideHubTest {
    @Test fun liveFixSurvivesNetworkNoiseButExpiresWithoutATriggerFromApproximateData() {
        val fixes=HubPositions()
        fun fix(m:Float,t:Long)=com.artkashin.aiwalkingguide.tour.Position(55.67,12.58,m,t)
        assertFalse(fixes.accept(fix(45f,1000),1000))
        assertNull(fixes.precise(1000))
        assertEquals(45f,fixes.context(1000)?.accuracy)
        assertTrue(fixes.accept(fix(9f,2000),2000))
        assertFalse(fixes.accept(fix(48f,5000),5000))
        assertFalse(fixes.accept(fix(800f,6000),6000))
        assertEquals(9f,fixes.context(6000)?.accuracy)
        assertNull(fixes.precise(14001))
        assertEquals(48f,fixes.context(14001)?.accuracy)
        assertNull(fixes.context(17001))
        assertFalse(fixes.accept(fix(4f,1000),18000))
    }

    @Test fun liveTransportLossAfterStartAllowsOneReplacementOnly() {
        val link=HubLink()
        val retry=LiveRedial()
        assertFalse(retry.allow(false))
        val first=link.start(0)!!
        assertTrue(link.connected(first,2000))
        assertTrue(link.lost(first,119000,retry.allow(true)))
        assertNull(link.start(121999))
        val next=link.start(122000)!!
        assertFalse(link.connected(first,122001))
        assertTrue(link.connected(next,122002))
        assertTrue(link.lost(next,125000,retry.allow(true)))
        assertEquals(HubLink.Phase.BLOCKED,link.phase)
    }

    @Test fun bareAddressIsLocalAndCannotSendPcmOrAuthorizeCamera() {
        val word=JSONObject("""{"text":"Гид!","result":[{"word":"гид","conf":0.93,"start":5.3,"end":5.7}]}""")
        assertTrue(GuideSpeech.standalone(word))
        assertNull(GuideSpeech.parse(word))
        assertFalse(GuideSpeech.wantsPhoto("Гид"))
        for(text in listOf("гиды","наш гид","гид посмотри","гид что рядом",""))
            assertFalse(GuideSpeech.standalone(word.put("text",text)))
        word.put("text","гид")
        val item=word.getJSONArray("result").getJSONObject(0)
        item.put("conf",0.6)
        assertFalse(GuideSpeech.standalone(word))
        item.put("conf",0.95).put("end",5.31)
        assertFalse(GuideSpeech.standalone(word))
    }

    @Test fun soundCheckBypassesPcmButNeverAcceptsUnaddressedSpeech() {
        val check=JSONObject("""{"text":"Гид, ты меня слышишь?","result":[{"word":"гид","conf":0.95}]}""")
        assertTrue(GuideSpeech.soundCheck(check))
        assertNull(GuideSpeech.parse(check))
        for(text in listOf("ты меня слышишь","наш гид ты меня слышишь","гид ты меня слышишь посмотри","гид сделай фото"))
            assertFalse(GuideSpeech.soundCheck(check.put("text",text)))
        check.put("text","гид ты меня слышишь")
        check.getJSONArray("result").getJSONObject(0).put("conf",0.4)
        assertFalse(GuideSpeech.soundCheck(check))
    }

    @Test fun onlyDirectCameraRequestsAuthorizeAShot() {
        fun shot(text:String)=GuideSpeech.body(text)?.let(GuideSpeech::wantsPhoto)==true
        for(line in listOf("Гид, посмотри, что это за дом", "Гид, пожалуйста, сделай фото",
            "Гид, сфотографируй эту вывеску","Гид, взгляни на здание")) assertTrue(line,shot(line))
        for(line in listOf("Посмотри на дом","Гид, не фотографируй", "Гид, что это?",
            "Гид, посмотри на карте","Гид, посмотри отзывы о кафе","Гид, расскажи про это кафе",
            "Гид, посмотри на фото","Наш гид, сделай снимок","Гид, расскажи, как сделать фото"))
            assertFalse(line,shot(line))
    }

    @Test fun cameraLossDoesNotCloseVoiceAndOldEventsCannotReconnect() {
        val camera=HubLink()
        val voice=HubLink()
        val first=camera.start(0)!!
        val call=voice.start(0)!!
        assertTrue(voice.connected(call,100))
        assertTrue(camera.connected(first,200))
        assertTrue(camera.lost(first,500))
        assertFalse(camera.ready)
        assertTrue(voice.ready)
        assertNull(camera.start(3499))
        val next=camera.start(3500)!!
        assertNull(camera.start(4000))
        assertFalse(camera.connected(first,4000))
        assertTrue(camera.connected(next,4100))
        assertFalse(camera.lost(first,4300))
        assertTrue(voice.lost(call,4800))
        assertTrue(camera.ready)
        camera.reset()
        assertFalse(camera.connected(next,5100))
    }

    @Test fun retriesAreBoundedAndRefusalsStayStopped() {
        val link=HubLink()
        var t=0L
        for (gap in listOf(3000,6000,12000,24000,48000,48000)) {
            link.lost(link.start(t)!!,t)
            assertEquals(t+gap,link.next)
            t=link.next
        }
        val id=link.start(t)!!
        link.connected(id,t)
        link.lost(id,t+30000)
        assertEquals(t+33000,link.next)
        link.lost(link.start(link.next)!!,t+35000,false)
        assertNull(link.start(t+9999999))
        link.reset()
        assertNotNull(link.start(t+9999999))
    }

    @Test fun dynamicListWithImmediateRevocationAndNoCoordinateInjection() {
        var scene=JSONObject()
        val tools=GuideTools(GuideMcp { scene })
        fun list():Set<String> {
            val a=tools.functions(false)!!
            return (0 until a.length()).map { a.getJSONObject(it).getString("name") }.toSet()
        }
        assertEquals(setOf("guide_status"),list())
        assertNull(tools.functions(false))
        scene=JSONObject("""{"gps":{"accuracy_m":9},"database":true,"local":{"title":"Дом"},"osm":{"status":"ok"}}""")
        assertEquals(setOf("get_location","guide_status","search_local","find_nearby","prepare_place_story"),list())
        assertEquals("Дом",tools.call("search_local").getString("title"))
        assertEquals("invalid_request",tools.call("get_location","{ \"latitude\": 0 }").getString("error"))
        assertEquals("invalid_request",tools.call("shell").getString("error"))
        assertFalse(tools.call("get_location").has("local"))
        scene.put("frame",JSONObject().put("age_ms",200)).put("jpeg","aGVsbG8=")
        assertTrue(list().contains("get_view"))
        assertEquals("aGVsbG8=",tools.call("get_view").getString("jpeg"))
        scene.remove("jpeg")
        // A pending model call must fail even before the next list refresh.
        assertEquals("unavailable",tools.call("get_view").getString("error"))
        assertFalse(list().contains("get_view"))
        scene.remove("gps")
        assertEquals(setOf("guide_status"),list())
        assertEquals("unavailable",tools.call("search_local").getString("error"))
        scene.put("gps",JSONObject()).put("osm",JSONObject().put("status","outside"))
        assertFalse(list().contains("find_nearby"))
        assertEquals("unavailable",tools.call("find_nearby").getString("error"))
    }

    @Test fun initializeAndChangeNotification() {
        val data=JSONObject()
        val server=GuideMcp { data }
        fun rpc(method:String)=server.handle(JSONObject().put("jsonrpc","2.0").put("method",method).put("id",1))
        assertTrue(rpc("initialize")!!.getJSONObject("result").getJSONObject("capabilities")
            .getJSONObject("tools").getBoolean("listChanged"))
        assertNull(rpc("notifications/initialized"))
        rpc("tools/list")
        assertNull(server.changes())
        data.put("gps",JSONObject())
        assertEquals("notifications/tools/list_changed",server.changes()!!.getString("method"))
        assertTrue(rpc("resources/list")!!.has("error"))
    }

    @Test fun subscriptionOnlyAndNoStaticCameraAtStartup() {
        for(old in listOf(null,"AUTO","LIVE","TURNS","REALTIME"))
            assertEquals(GuideVoice.REALTIME,GuideVoice.saved(old))
        assertEquals(GuideVoice.LOCAL,GuideVoice.saved("LOCAL"))
        val request=RealtimeSession.mint(LiveSession.client(),"test-token",false,null,hub=true).request()
        val json=JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).getJSONObject("session")
        assertEquals("gpt-realtime-2.1",json.getString("model"))
        assertFalse(json.getJSONObject("audio").getJSONObject("input").getJSONObject("turn_detection").getBoolean("interrupt_response"))
        assertFalse(json.has("tools"))
        assertTrue(json.getString("instructions").contains("get_view"))
    }

    @Test fun preparedTextUsesRealtimeAudioAndPreservesSamples() {
        val request=RealtimeReader.order("Карточка музея")
        assertEquals("response.create",request.getString("type"))
        val response=request.getJSONObject("response")
        assertEquals("audio",response.getJSONArray("output_modalities").getString(0))
        assertEquals("Карточка музея",response.getJSONArray("input").getJSONObject(0)
            .getJSONArray("content").getJSONObject(0).getString("text"))
        val pcm=ByteArray(48000) { (it%128).toByte() }
        val wav=RealtimeReader.wave(pcm)
        val header=java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(24000,header.getInt(24))
        assertEquals(pcm.size,header.getInt(40))
        assertArrayEquals(pcm,wav.copyOfRange(44,wav.size))
    }
}
