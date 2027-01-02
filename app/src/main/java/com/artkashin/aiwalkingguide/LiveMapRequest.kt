package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Position
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.Request
import kotlin.math.round

/** Optional one-shot extension for a personal trial outside Odense. No raw fix or transcript. */
internal class LiveMapRequest(factory: Call.Factory, fix: Position) {
    private val center = Position(round(fix.lat * 1000) / 1000, round(fix.lon * 1000) / 1000)
    private val query = """[out:json][timeout:8];nwr(around:500,${center.lat},${center.lon})["name"][~"^(tourism|historic|building|amenity|leisure|man_made|place)$"~"."];out center 400;"""
    val call = factory.newCall(Request.Builder()
        .url("https://overpass-api.de/api/interpreter")
        .header("User-Agent","AIWalkingGuide/0.5.4 (https://github.com/artkashin/ai-walking-guide)")
        .post(FormBody.Builder().add("data",query).build()).build())

    fun run(): OsmPoints = call.execute().use { result ->
        check(result.isSuccessful)
        val body = result.peekBody(524289)
        check(body.contentLength() <= 524288)
        OsmPoints.overpass(body.string(),center)
    }
}
