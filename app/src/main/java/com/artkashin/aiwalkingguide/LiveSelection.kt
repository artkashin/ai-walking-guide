package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Poi
import kotlinx.coroutines.*

/** Main-thread cache for a single armed excursion. A failed review never opens a paid call. */
internal class LiveSelection {
    data class Profile(val account: Long, val model: String, val preferences: List<String>,
                       val web: Boolean, val group: Boolean)
    private var profile: Profile? = null
    private val cache = linkedMapOf<Poi,LiveStory>()
    private var job: Job? = null
    private var reviewing: Poi? = null
    private var retryAt = 0L
    val preparing get() = job?.isActive == true
    fun unavailable(now: Long) = now < retryAt
    operator fun get(place: Poi) = cache[place]

    fun interrupt() {
        job?.cancel()
        job = null
        reviewing = null
    }

    fun reset() {
        interrupt()
        cache.clear()
        profile = null
        retryAt = 0L
    }

    fun prepare(scope: CoroutineScope, now: Long, settings: Profile, nearby: List<Poi>,
                assess: suspend (Poi) -> LiveStory) {
        if (settings != profile) {
            reset()
            profile = settings
        }
        if (reviewing?.let { it !in nearby } == true) interrupt()
        if (preparing || unavailable(now)) return
        val next = nearby.firstOrNull { it !in cache } ?: return
        reviewing = next
        job = scope.launch {
            try {
                val result = withTimeoutOrNull(45_000L) { assess(next) }
                ensureActive()
                if (result == null) retryAt = now + 90_000L
                else {
                    cache[next] = result
                    if (cache.size > 64) cache.remove(cache.keys.first())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                retryAt = now + 90_000L
            }
        }
    }
}
