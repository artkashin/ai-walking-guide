package com.artkashin.aiwalkingguide.routes

import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import com.artkashin.aiwalkingguide.tour.*
import java.io.File
import java.net.InetAddress
import java.util.UUID

class RouteTest {
    @get:Rule val folder = TemporaryFolder()
    private val sample = File("src/main/assets/routes/paris.walk.json").readBytes()
    private val index = File("../docs/routes/v1/catalog.json").readBytes()
    private fun bad(block: () -> Unit) { assertThrows(Exception::class.java) { block() } }

    @Test fun matchingCatalogAndAsset() {
        val entry = RouteFormat.catalog(index).single()
        val route = RouteFormat.read(sample,"example",entry)
        assertEquals(2,route.stops.size)
        assertEquals("wd:Q243",route.stops.first().id)
        bad { RouteFormat.read(sample+" ".toByteArray(),"example",entry) }
        bad { RouteFormat.read(sample,"example",entry.copy(info=entry.info.copy(city="London"))) }
    }
    @Test fun malformedFiles() {
        for ((from,to) in listOf("48.85837" to "91", "48.85837" to "\"48\"", "palace" to "tower",
            "\"revision\": 1" to "\"revision\":1,\"revision\":1", "schemaVersion\": 1" to "schemaVersion\": 2",
            "https://" to "file://")) {
            val changed = sample.decodeToString().replace(from,to)
            assertNotEquals(sample.decodeToString(), changed)
            bad { RouteFormat.read(changed.toByteArray()) }
        }
        bad { RouteFormat.read("<html>".toByteArray()) }
        bad { RouteFormat.read(sample.decodeToString().replace("48.85837","1e999999999").toByteArray()) }
        bad { ByteArray(MAX_BYTES + 1).inputStream().routeBytes() }
    }
    @Test fun onlyExplicitFieldsLeaveTheDevice() {
        val stops = RouteFormat.read(sample).stops.map { it.copy(note="private",extract="private",source="private") }
        val plan = ProgramVersion("local",UUID.randomUUID().toString(),3,null,"Paris","private",stops)
        val data = RouteFormat.export(plan,"Paris",stops.take(1))
        assertFalse("private" in data.decodeToString())
        val filtered = RouteFormat.read(data)
        assertEquals(1,filtered.stops.size)
        assertNotEquals(plan.program,filtered.info.id)
        assertEquals(plan.program,RouteFormat.read(RouteFormat.export(plan,"Paris",stops)).info.id)
    }
    @Test fun catalogCacheSurvivesInvalidUpdatesAnd304() {
        var requests = 0
        val source = WebRoutes("https://example.org/v1/catalog.json",folder.root,Transport { url, tag ->
            when (++requests) {
                1 -> Reply(index,"one")
                2 -> { assertEquals("one",tag); null }
                3 -> Reply("{}".toByteArray(),null)
                else -> { assertEquals("/v1/paris.walk.json",url.encodedPath); Reply(sample,null) }
            }
        })
        val entries = source.refresh()
        assertEquals(entries,source.refresh())
        bad { source.refresh() }
        assertEquals(entries,source.list())
        assertEquals("Париж",source.fetch(entries.single()).info.city)
    }
    @Test fun rejectUnsafeLinks() {
        for (u in listOf("http://x.org", "https://127.0.0.1", "https://user@x.org","https://[::1]","https://host.local"))
            bad { publicUrl(u) }
        for (ip in listOf("192.168.10.1","127.0.0.1","169.254.169.254","::1","fc00::1","100.64.0.1"))
            assertFalse(publicAddress(InetAddress.getByName(ip)))
        for (path in listOf("../x","https://other.example/x","%2e%2e/x","/x"))
            bad { RouteFormat.catalog(index.decodeToString().replace("paris.walk.json",path).toByteArray()) }
    }
}
