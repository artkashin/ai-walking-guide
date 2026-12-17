package com.artkashin.aiwalkingguide.tour

data class Signal(val walk: String, val version: String?, val observation: Observation, val weight: Int)
data class Interest(val place: Poi, val signals: List<Signal>) {
    val score get()=signals.sumOf { it.weight }
}

/** At most one contribution per encounter. Never infer intent from a pause or a skip. */
fun interests(walks: List<WalkReview>, enabled: Boolean, since: Long, ignored: Set<String>): List<Interest> {
    if(!enabled)return emptyList()
    val signals=walks.flatMap { walk ->
        walk.events.filter { e ->
            e.time>=since && e.place!=null && !e.uncertain && e.place.id !in ignored
        }.mapNotNull { e ->
            val weight=when(e.kind) {
                Evidence.REQUEST, Evidence.QUESTION -> 3
                Evidence.DETOUR, Evidence.DETAIL -> if(e.confirmed)3 else 0
                Evidence.VISIT -> if(!e.confirmed)0 else if(walk.plan?.stops?.none { it.id==e.place?.id }==true)2 else 1
                Evidence.PHOTO -> if(e.confirmed)1 else 0
                else -> 0
            }
            if(weight>0) Signal(walk.id,walk.plan?.id,e,weight) else null
        }
    }
    return signals.groupBy { requireNotNull(it.observation.place).id }.values.map { group ->
        Interest(requireNotNull(group.first().observation.place),group.groupBy { it.walk }.values.map { encounter ->
            encounter.maxBy { it.weight }
        })
    }.sortedWith(compareByDescending<Interest> { it.score }.thenBy { it.place.id })
}

fun mixedPlaces(ranked: List<Interest>, choices: List<Poi>): List<Poi> {
    val known=ranked.map { it.place }
    val fresh=choices.distinctBy { it.id }.filter { p -> known.none { it.id==p.id } }
    return (0 until maxOf(known.size,fresh.size)).flatMap { listOfNotNull(known.getOrNull(it),fresh.getOrNull(it)) }
}
