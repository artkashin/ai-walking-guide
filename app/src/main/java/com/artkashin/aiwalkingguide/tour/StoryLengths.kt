package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.audio.NarrationItem

// Keep the existing middle preference value on devices upgraded from older builds.
internal object StoryLengths {
    val all = listOf("Краткий", "Обычный", "Подробный")
    fun label(detail: String) = if (detail == "Обычный") "Средний" else detail
    fun id(place: String, detail: String) = "story:$detail:$place"
    fun minimum(detail: String) = when (detail) {
        "Краткий" -> 0
        "Подробный" -> 320
        else -> 210
    }
    fun target(detail: String) = when (detail) {
        "Краткий" -> "60–90 слов"
        "Подробный" -> "350–450 слов"
        else -> "230–290 слов"
    }
}

internal val NarrationItem.lengthChoice: String?
    get() = poi?.let { place -> StoryLengths.all.firstOrNull { id == StoryLengths.id(place.id, it) } }

internal fun Poi.matchesPlace(other: Poi) = id == other.id || id in other.aliases ||
    other.id in aliases || aliases.any(other.aliases::contains)

internal fun List<NarrationItem>.forPlace(place: Poi) = filter { item ->
    item.kind != "FOLLOW_UP" && item.poi?.matchesPlace(place) == true
}
