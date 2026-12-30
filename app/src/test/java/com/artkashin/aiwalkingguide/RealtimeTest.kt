package com.artkashin.aiwalkingguide

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RealtimeTest {
    private val oauth = "test-oauth"
    private val sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n"
    private val issued = """{"value":"ek_test","expires_at":4102444800,"session":{"model":"gpt-realtime-2.1"}}"""
    private val requests = mutableListOf<Request>()
    private fun mock(reply: (Int) -> Pair<Int,String>) = LiveSession.client().newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (code,body) = reply(requests.size)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("mock")
                .code(code).body(body.toResponseBody()).build()
        }.build()
    private fun body(r: Request) = Buffer().also { r.body!!.writeTo(it) }.readUtf8()

    @Test fun secretAndSdpHaveSeparateCredentials() {
        val client = mock { if (it == 1) 200 to issued else 201 to sdp }
        val mint = RealtimeSession.mint(client,oauth,true,null)
        val call = RealtimeSession.negotiate(client,mint,sdp)
        assertEquals(sdp,RealtimeSession.answer(call))
        assertEquals(listOf("/v1/realtime/client_secrets","/v1/realtime/calls"),requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.url.host=="api.openai.com" && it.url.isHttps && it.method=="POST" })
        assertEquals(listOf("Bearer test-oauth","Bearer ek_test"),requests.map { it.header("Authorization") })
        assertEquals("application/sdp",requests.last().body!!.contentType().toString().substringBefore(";"))
        assertEquals(sdp,body(requests.last()))
        assertFalse(body(requests.first()).contains(oauth))
        val session = JSONObject(body(requests.first())).getJSONObject("session")
        assertEquals("gpt-realtime-2.1",session.getString("model"))
        val tools = session.getJSONArray("tools")
        assertEquals(4,tools.length())
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertEquals(setOf("get_location","search_local","find_nearby","take_photo"),names.toSet())
        for(name in names) assertEquals(name,LiveToolCatalog.resolve(name,"{ }")?.function)
        val voice = JSONObject(body(RealtimeSession.mint(client,oauth,false,null).request())).getJSONObject("session")
        assertFalse(voice.has("tools"))
    }

    @Test fun refusalIsFinalAtEitherStage() {
        for (stage in 1..2) {
            requests.clear()
            val client = mock { if (it == stage) 403 to """{"error":{"code":"subscription_sharing_route_not_supported","message":"ek_test"}}""" else 200 to issued }
            val error = assertThrows(LiveFailure::class.java) {
                val mint = RealtimeSession.mint(client,oauth,false,null)
                RealtimeSession.answer(RealtimeSession.negotiate(client,mint,sdp))
            }
            assertEquals(stage,requests.size)
            assertFalse(error.retryable || error.message!!.contains("ek_test"))
            assertTrue(error.message!!.contains("HTTP 403"))
            assertTrue(error.message!!.contains(if(stage==1) "доступ" else "WebRTC"))
        }
    }

    @Test fun rejectUnexpectedCredentialModelOrVideo() {
        val client = mock { 200 to issued }
        assertThrows(IllegalArgumentException::class.java) { RealtimeSession.mint(client,"sk-example",true,null) }
        val mint = RealtimeSession.mint(client,oauth,true,null)
        assertThrows(IllegalArgumentException::class.java) { RealtimeSession.negotiate(client,mint,sdp+"m=video 1") }
        assertTrue(requests.isEmpty())
        for (bad in listOf("{}",issued.replace("4102444800","1"),issued.replace("ek_test",oauth),
            issued.replace("ek_test","sk-other"),issued.replace("2.1","2"))) {
            val fake = mock { 200 to bad }
            assertThrows(LiveFailure::class.java) {
                RealtimeSession.negotiate(fake,RealtimeSession.mint(fake,oauth,true,null),sdp)
            }
        }
        assertTrue(requests.all { it.url.encodedPath.endsWith("client_secrets") })
    }

    @Test fun shutterIsBoundToOneCallAndOnlyKnownToolsRun() {
        var time=0L
        var photos=0
        val sent = mutableMapOf<String,String>()
        val tools = RealtimeCatalog({time},{JSONObject().put("key",it.key)},{photos++}) { id,data,image ->
            sent[id] = image ?: data.optString("key",data.optString("error"))
        }
        tools.invoke("a","take_photo","{}")
        tools.invoke("a","take_photo","{}")
        tools.invoke("b","take_photo","{}")
        tools.invoke("c","search_local","{}")
        tools.invoke("d","find_nearby","{}")
        tools.invoke("e","get_location","{}")
        tools.invoke("f","take_photo","""{"lat":42}""")
        tools.invoke("g","upload","{}")
        tools.invoke("bad id","take_photo","{}")
        assertEquals(1,photos)
        assertEquals(listOf("local","osm","gps"),listOf(sent["c"],sent["d"],sent["e"]))
        assertEquals("invalid_tool_or_arguments",sent["f"])
        assertEquals("invalid_tool_or_arguments",sent["g"])
        assertEquals("camera_busy_or_limit",sent["b"])
        tools.frame(JSONObject(),"jpeg")
        tools.frame(JSONObject(),"late")
        assertEquals("jpeg",sent["a"])
        time=4000
        tools.invoke("h","take_photo","{}")
        assertEquals(1,photos)
        repeat(15) {
            time+=6000
            tools.invoke("shot$it","take_photo","{}")
            tools.frame(JSONObject(),"photo")
        }
        assertEquals(12,photos)
    }
}
