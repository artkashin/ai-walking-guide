package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import okhttp3.FormBody
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job

class LiveToolCatalogTest {
    private val fix = Position(55.39835988,10.39037571,7f,10000L)
    private fun pack() = OsmPoints.odense(File("src/main/assets/places/osm-odense.json").readText())
    private fun input(): LiveToolCatalog.Input {
        val places = CitySources(File("src/main/assets/places/odense.json").readText()).catalogue()
        val local = LiveGuide.context(GuideState(position=fix,active=true,gpsUncertain=false),places,emptyList(),"",true,11000L)
        return LiveToolCatalog.Input(fix,local,11000L,8000L)
    }

    @Test fun odenseMatchesIndependentSources() {
        val tools = LiveToolCatalog(pack())
        val result = tools.read(input())
        assertEquals(4,result.length())
        assertEquals(3,result.getJSONObject("m02s").getInt("age_s"))
        assertEquals(7,result.getJSONObject("gps").getInt("accuracy_m"))
        assertTrue(result.getJSONObject("local").getInt("distance_m") <= 40)
        val rows = result.getJSONObject("osm").getJSONArray("places")
        assertEquals(4,rows.length())
        assertEquals("H.C. Andersens Hus",rows.getJSONObject(0).getString("name"))
        val distances = List(rows.length()) { rows.getJSONObject(it).getInt("distance_m") }
        assertEquals(distances.sorted(),distances)
        assertTrue(distances.all { it in 0..90 })
        assertEquals(1,tools.read(input(),setOf(LiveToolCatalog.Tool.GPS)).length())
    }

    @Test fun staleDataIsWithdrawnEvenWithCachedCard() {
        val tools = LiveToolCatalog(pack())
        val i = input()
        for (invalid in listOf(i.copy(fix=null),i.copy(fix=fix.copy(accuracy=26f)),i.copy(now=22001L),i.copy(now=9000L))) {
            val result = tools.read(invalid)
            assertTrue(result.isNull("gps") && result.isNull("local"))
            assertEquals("no_fix",result.getJSONObject("osm").getString("status"))
        }
        assertTrue(tools.read(i.copy(now=20100L)).isNull("m02s"))
        assertTrue(tools.read(i.copy(frameAt=11001L)).isNull("m02s"))
        assertEquals("unavailable",LiveToolCatalog(null).read(i).getJSONObject("osm").getString("status"))
    }

    @Test fun optionalMapUsesOnlyRoundedAreaAndIsBounded() {
        val other = fix.copy(lat=56.123456,lon=9.765432)
        val request = LiveMapRequest(LiveSession.client(),other).call.request()
        assertEquals("overpass-api.de",request.url.host)
        assertNull(request.header("Authorization"))
        val body = request.body as FormBody
        assertEquals(1,body.size)
        assertTrue(body.value(0).contains("around:500,56.123,9.765"))
        val tools = LiveToolCatalog(pack())
        val i = input().copy(fix=other,local=JSONObject("""{"places":[]}"""))
        fun map() = tools.read(i).getJSONObject("osm")
        assertEquals("outside",map().getString("status"))
        tools.loading()
        assertEquals("loading",map().getString("status"))
        tools.loaded(null)
        assertEquals("unavailable",map().getString("status"))
        tools.loaded(OsmPoints.overpass("""{"elements":[
          {"type":"way","id":13,"center":{"lat":56.12345,"lon":9.76543},"tags":{"name":"Museum","tourism":"museum"}},
          {"type":"node","id":14,"lat":56.1234,"lon":9.7654,"tags":{"name":"museum","tourism":"museum"}},
          {"type":"node","id":15,"lat":56.1249,"lon":9.7654,"tags":{"name":"Far","historic":"castle"}}
        ]}""",other))
        val rows = map().getJSONArray("places")
        assertEquals(1,rows.length())
        assertEquals("way/13",rows.getJSONObject(0).getString("id"))
    }

    @Test fun copenhagenCacheFeedsMapAndStoriesAndExpires() {
        val p=fix.copy(lat=55.67912,lon=12.59021)
        val request=LiveMapRequest(LiveSession.client(),p,WalkMapCache.RADIUS)
        val data=(request.call.request().body as FormBody).value(0)
        assertTrue(data.contains("around:300,55.679,12.59"))
        assertFalse(data.contains("55.67912"))
        val raw="""{"elements":[{"type":"way","id":13,"center":{"lat":55.6791,"lon":12.5902},
            "tags":{"name":"Museum","tourism":"museum","addr:city":"København"}}]}"""
        val dir=java.nio.file.Files.createTempDirectory("walk-area").toFile()
        try {
            val cache=WalkMapCache(dir)
            cache.save(request.center,raw)
            val now=System.currentTimeMillis()
            val layer=requireNotNull(WalkMapCache(dir).read(p,now))
            assertEquals("way/13",layer.sights(p).single().id)
            val scene=LiveToolCatalog(layer).read(LiveToolCatalog.Input(p,JSONObject(),11000L))
            assertTrue(scene.isNull("local"))
            val place=NearbyPlace.from(scene).single()
            assertEquals("København",place.city)
            assertFalse(NearbyPlace.searchQuestion(place).contains("Оденсе"))
            assertNull(cache.read(p.copy(lat=55.682),now))
            assertNull(cache.read(fix,now))
            assertNull(cache.read(p,now+WalkMapCache.TTL+1000))
            cache.save(request.center,"bad")
            assertNull(cache.read(p,System.currentTimeMillis()))
            assertTrue(runCatching { OsmPoints.overpass("""{"remark":"timeout","elements":[]}""",p) }.isFailure)
            val empty=OsmPoints.overpass("""{"elements":[]}""",p,300)
            assertTrue(empty.covers(p))
            assertEquals(0,empty.near(p).length())
        } finally { dir.deleteRecursively() }
    }

    @Test fun walkLoadsOnceOnRecoveryAndRetriesAfterBackoff() = runBlocking {
        val dir=java.nio.file.Files.createTempDirectory("walk-loader").toFile()
        val p=fix.copy(lat=55.67912,lon=12.59021)
        var calls=0
        val client=LiveSession.client().newBuilder().addInterceptor { chain ->
            calls++
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if(calls==1) 503 else 200).message("fixture")
                .body("""{"elements":[]}""".toResponseBody()).build()
        }.build()
        val cache=WalkMapCache(dir)
        val areas=WalkMap(cache,this,true,client,{1000L}) {}
        suspend fun drain() { coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        try {
            areas.tick(null,true,0)
            areas.tick(p,false,0)
            drain()
            areas.tick(p,false,1000)
            assertEquals(0,calls)
            areas.tick(p,true,1000)
            areas.tick(p,true,1001)
            drain()
            assertEquals(1,calls)
            assertNull(areas.layer(p))
            areas.tick(p,true,15999)
            drain()
            assertEquals(1,calls)
            areas.tick(p,true,16000)
            drain()
            assertNotNull(areas.layer(p))
            assertNull(areas.layer(fix))
            areas.tick(p,true,90000)
            val offline=WalkMap(cache,this,false,client) {}
            offline.tick(p,false,90000)
            drain()
            assertNotNull(offline.layer(p))
            offline.tick(fix,true,91000)
            drain()
            offline.tick(fix,true,92000)
            drain()
            assertEquals(2,calls)
        } finally { areas.stop(); dir.deleteRecursively() }
    }

    @Test fun questionsAndInstructionsStayScoped() {
        assertTrue(LiveToolCatalog.sceneQuestion("Что видно на фото?"))
        assertTrue(LiveToolCatalog.sceneQuestion("Что рядом по карте?"))
        assertFalse(LiveToolCatalog.sceneQuestion("Когда родился Андерсен?"))
        fun prompt(mode: Boolean): String {
            val request = LiveSession.create(LiveSession.client(),"sk-synthetic-only-for-unit-testing",
                "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",catalog=mode).request()
            val out = okio.Buffer()
            request.body!!.writeTo(out)
            return JSONObject(out.readUtf8()).getJSONObject("session").getString("instructions")
        }
        assertFalse(prompt(false).contains(LiveToolCatalog.RULE))
        assertTrue(prompt(true).contains(LiveToolCatalog.RULE))
    }
}
