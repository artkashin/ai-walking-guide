package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Position
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.Request
import kotlin.math.round

/** Bounded public POI request. No raw fix or transcript. */
internal class LiveMapRequest(factory: Call.Factory, fix: Position, radius:Int=500) {
    init { require(radius==500 || radius==WalkMapCache.RADIUS) }
    val center = Position(round(fix.lat * 1000) / 1000, round(fix.lon * 1000) / 1000)
    private val query = """[out:json][timeout:8];nwr(around:$radius,${center.lat},${center.lon})["name"][~"^(tourism|historic|building|amenity|leisure|man_made|place)$"~"."];out center ${if(radius==500) 400 else 1201};"""
    val call = factory.newCall(Request.Builder()
        .url("https://overpass-api.de/api/interpreter")
        .header("User-Agent","AIWalkingGuide/0.5.4 (https://github.com/artkashin/ai-walking-guide)")
        .post(FormBody.Builder().add("data",query).build()).build())

    fun run(): OsmPoints = OsmPoints.overpass(read(524288L),center)
    fun read(limit:Long): String = call.execute().use { result ->
        check(result.isSuccessful)
        val body = result.peekBody(limit+1)
        check(body.contentLength() <= limit)
        body.string()
    }
}
