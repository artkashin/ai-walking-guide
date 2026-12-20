package com.artkashin.aiwalkingguide

import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSessionTest {
    private val fake = "sk-" + "synthetic-only-for-unit-testing"
    private val sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"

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
