package com.artkashin.aiwalkingguide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class NearbyPlaceTest {
    private val a=NearbyPlace("node/1","Cafe Kræz","cafe",35)
    private val b=NearbyPlace("way/4","Froggys Cafe","cafe",40)
    private val scene=JSONObject().put("gps",JSONObject().put("latitude",55.399123))
        .put("osm",JSONObject().put("status","ok").put("places",JSONArray().put(a.summary()).put(b.summary())))
        .put("local",JSONObject().put("title","Моя заметка").put("personal",true).put("facts","Мой секрет"))
    @Test fun explicitRequestDoesNotEnableAutomaticCafeNarration() {
        val places=NearbyPlace.from(scene)
        assertEquals(a,NearbyPlace.matches("Расскажи про это кафе",places-b).single())
        val options=NearbyPlace.matches(GuideSpeech.body("Гид, расскажи про это кафе")!!,places)
        assertEquals(listOf(a,b),options)
        assertEquals(b,NearbyPlace.ordinal("второе кафе",options))
        assertEquals(b,NearbyPlace.matches("расскажи про Froggys Cafe",places).single())
        assertTrue(NearbyPlace.matches("кафе закрыто сегодня",places).isEmpty())
        assertNull(GuideSpeech.body("расскажи про кафе"))
        assertFalse(HubSight.kinds.containsKey("cafe"))
    }
    @Test fun toolsValidateTheFeatureNotTheIndex() {
        val tools=GuideTools(GuideMcp { scene })
        val list=tools.functions(true)!!
        assertTrue(list.toString().contains(NearbyPlace.TOOL))
        fun select(id:String)=tools.call(NearbyPlace.TOOL,JSONObject().put("id",id).toString())
        assertEquals("Cafe Kræz",select(a.key).getString("name"))
        scene.getJSONObject("osm").put("places",JSONArray().put(b.summary()).put(a.summary()))
        assertEquals("Cafe Kræz",select(a.key).getString("name"))
        scene.getJSONObject("osm").put("places",JSONArray().put(b.summary()))
        assertEquals("place_unavailable",select(a.key).getString("error"))
        assertEquals("invalid_request",tools.call(NearbyPlace.TOOL,"""{"id":"way/4","query":"x"}""").getString("error"))
        scene.remove("gps")
        assertTrue(NearbyPlace.from(scene).isEmpty())
        assertEquals("unavailable",select(b.key).getString("error"))
    }
    @Test fun webQueryIsForOnePublicPlaceOnly() {
        val rows=NearbyPlace.from(scene)
        val note=rows.first()
        assertTrue(note.personal)
        assertTrue(runCatching { NearbyPlace.searchQuestion(note) }.isFailure)
        val call=LiveWeb.planRequest(LiveSession.client(),"sample","test",
            NearbyPlace.searchQuestion(rows[1]),"Odense, Danmark","da")
        val text=Buffer().also { call.request().body!!.writeTo(it) }.readUtf8()
        assertTrue(text.contains("Cafe Kræz") && text.contains("Odense") && text.contains("web_search"))
        assertFalse(text.contains("Мой секрет") || text.contains("55.399123") || text.contains("Froggys"))
        val report=JSONObject().put("text","Материал")
        assertFalse(a.evidence(report).has("research"))
        report.put("urls",JSONArray().put("https://example.org"))
        assertEquals("Материал",a.evidence(report).getString("research"))
        assertFalse(note.evidence(report).has("research"))
    }
}
