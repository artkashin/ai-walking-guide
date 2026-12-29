package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.net.ServiceFailure

/** Main-thread policy. A bad item must not turn a walk into a manual session. */
internal class StoryFailures {
    private val until = mutableMapOf<String, Long>()
    fun clear() = until.clear()
    fun blocks(p: Poi, now: Long) = (p.aliases + p.id).any { (until[it] ?: 0L) > now }

    fun failed(p: Poi, now: Long) {
        // One retry per place per activation. Never retry a paid Live call here.
        val keys = p.aliases + p.id
        val deadline = if (keys.any(until::containsKey)) Long.MAX_VALUE else now + 120_000L
        keys.forEach { until[it] = deadline }
    }
    fun requiresUser(e: Exception) = (e as? ServiceFailure)?.httpStatus in setOf(400,401,403,404,429)
}
