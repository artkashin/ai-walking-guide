package com.artkashin.aiwalkingguide

import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlanModeTest {
    private val fake = "synthetic-oauth-test"
    private val sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"
    private val project = "sk-synthetic-only-for-unit-testing"

    @Test fun noUnknownModeOrPaidFallback() {
        for (mode in PlanMode.entries) {
            assertEquals(mode,PlanMode.from(mode.wire))
            assertFalse(PlanMode.isProjectMode(mode.wire))
            val flags = mutableListOf(false,false,false,true,mode.glasses,mode.glasses,false)
            fun accept() = mode.accepts(flags[0],flags[1],flags[2],flags[3],flags[4],flags[5],flags[6])
            assertTrue(accept())
            for (i in flags.indices) {
                flags[i] = !flags[i]
                assertFalse(accept())
                flags[i] = !flags[i]
            }
        }
        assertFalse(PlanMode.isProjectMode("plan_invalid"))
        assertNull(PlanMode.from("plan_invalid"))
        assertTrue(PlanMode.isProjectMode("catalog"))
        assertThrows(LiveFailure::class.java) { LiveSession.create(LiveSession.client(),project,sdp,plan=true) }
        assertThrows(LiveFailure::class.java) { LiveSession.create(LiveSession.client(),fake,sdp) }
        assertThrows(LiveFailure::class.java) { LiveSession.create(LiveSession.client(),fake,sdp,reconnect=true,plan=true) }
        assertThrows(LiveFailure::class.java) { LiveSession.create(LiveSession.client(),fake,sdp,group=true,plan=true) }
        assertThrows(IllegalArgumentException::class.java) { LiveWeb.turnRequest(LiveSession.client(),project,"m","q","",null,null) }
    }

    @Test fun oneLiveOfferWithNoCredentialInBodyOrError() {
        for (status in listOf(201,400,401,403,429,503)) {
            var sent = 0
            val client = LiveSession.client().newBuilder().addInterceptor { chain ->
                sent++
                val request = chain.request()
                assertEquals("https://api.openai.com/v1/live/sessions",request.url.toString())
                assertEquals("Bearer $fake",request.header("Authorization"))
                val raw = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                assertFalse(raw.contains(fake))
                assertEquals("gpt-live-1.2",JSONObject(raw).getJSONObject("session").getString("model"))
                val body = if (status==201) JSONObject().put("transport",JSONObject().put("sdp",sdp)).toString()
                    else """{"error":{"code":"subscription_sharing_route_not_supported","message":"$fake"}}"""
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("mock")
                    .code(status).body(body.toResponseBody()).build()
            }.build()
            val call = LiveSession.create(client,fake,sdp,plan=true)
            if (status == 201) assertEquals(sdp,LiveSession.exchange(call,plan=true))
            else {
                val e = assertThrows(LiveFailure::class.java) { LiveSession.exchange(call,plan=true) }
                assertTrue(e.message!!.contains("HTTP $status"))
                assertFalse(e.retryable || e.message!!.contains(fake))
            }
            assertEquals(1,sent)
        }
    }

    @Test fun oneStillAndTextWithoutRawGpsOrAudio() {
        val scene = JSONObject("""{"gps":{"latitude":55.1234},"local":{"title":"Музей"},"osm":{"places":["Замок"]}}""")
        for (image in listOf(null,"YWJj")) {
            val call = LiveWeb.turnRequest(LiveSession.client(),fake,"selected-model","Что здесь?","прошлый ответ",
                if(image==null) null else scene,image)
            val request=call.request()
            assertEquals("https://api.openai.com/v1/responses",request.url.toString())
            assertEquals("Bearer $fake",request.header("Authorization"))
            val body=Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertFalse(body.contains(fake) || body.contains("55.1234") || body.contains("input_audio"))
            val data=JSONObject(body)
            assertFalse(data.getBoolean("store"))
            assertTrue(data.getBoolean("stream"))
            assertEquals("selected-model",data.getString("model"))
            val content=data.getJSONArray("input").getJSONObject(0).getJSONArray("content")
            assertEquals(if(image==null) 1 else 2,content.length())
            if(image!=null) {
                assertTrue(body.contains("Музей") && body.contains("Замок"))
                assertEquals("data:image/jpeg;base64,$image",content.getJSONObject(1).getString("image_url"))
            }
        }
    }

    @Test fun noPartialSpeech() {
        val delta = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Привет\"}\n\n"
        assertThrows(LiveWeb.Failure::class.java) { LiveWeb.streamed(Buffer().writeUtf8(delta),plain=true) }
        val completed = "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"
        assertEquals("Привет",LiveWeb.streamed(Buffer().writeUtf8(delta+completed),plain=true).getString("text"))
    }
}
