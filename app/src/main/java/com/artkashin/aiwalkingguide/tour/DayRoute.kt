package com.artkashin.aiwalkingguide.tour

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class LocalPhoto(val walk: String, val key: String)

internal data class DayStop(val place: Poi, val time: Long, val visited: Boolean, val included: Boolean = true)
internal data class DayPhoto(val ref: LocalPhoto, val event: Observation)
internal data class DayRoute(val stops: List<DayStop>, val photos: List<DayPhoto>) {
    fun preview(order: List<DayStop>, links: Map<LocalPhoto, String>): List<Poi> =
        order.filter { it.included }.map { stop ->
            val linked = photos.filter { links[it.ref] == stop.place.id }
            val captions = linked.map { "Фото · " + it.event.text.substringBefore('\n').take(150) }
            stop.place.copy(
                note = (stop.place.note.lines() + captions).filter(String::isNotBlank).distinct().joinToString("\n"),
                photos = (stop.place.photos + linked.filter { it.event.hasMedia }.map { it.ref }).distinct()
            )
        }
}

internal fun dayRoutes(walks: List<WalkReview>, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, DayRoute> {
    val events = walks.flatMap { walk -> walk.events.filter {
        it.kind in setOf(Evidence.VISIT, Evidence.HEARD, Evidence.PHOTO)
    }.map { walk.id to it } }.sortedBy { it.second.time }
    return events.groupBy { Instant.ofEpochMilli(it.second.time).atZone(zone).toLocalDate() }.mapValues { (_, rows) ->
        val stops = linkedMapOf<String, DayStop>()
        val photos = mutableListOf<DayPhoto>()
        for ((walk, event) in rows) {
            if (event.kind == Evidence.PHOTO) photos.add(DayPhoto(LocalPhoto(walk, event.key), event))
            val place = event.place ?: continue
            if (place.id.startsWith("art:") && place.position.lat == 0.0 && place.position.lon == 0.0) continue
            val visited = event.kind == Evidence.VISIT
            val old = stops[place.id]
            if (old == null) stops[place.id] = DayStop(place, event.time, visited)
            else if (visited) stops[place.id] = old.copy(visited = true)
        }
        DayRoute(stops.values.toList(), photos)
    }.filterValues { it.stops.isNotEmpty() || it.photos.isNotEmpty() }
}
