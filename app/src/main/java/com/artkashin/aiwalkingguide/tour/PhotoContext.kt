package com.artkashin.aiwalkingguide.tour

internal fun photoContext(active: Boolean, ageMs: Long, nearby: List<Poi>, goals: List<Poi>, includeRoute: Boolean): String {
    if (!active) return "нет активной прогулки"
    fun names(items: List<Poi>, limit: Int) = items.take(limit).joinToString { it.title.take(100) }
    val local = if (ageMs in 0L..30_000L) "Рядом: " + names(nearby, 5) else "нет свежей позиции"
    return if (includeRoute && goals.isNotEmpty()) "$local. Планируемые цели: " + names(goals, 3) else local
}
