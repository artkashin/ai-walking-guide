package com.artkashin.aiwalkingguide.tour

enum class Change { ADD, DETAIL, REORDER, REVIEW_MISSED }
data class Suggestion(val change: Change, val place: Poi?, val evidence: Observation?, val reason: String)

fun WalkReview.proposals(): List<Suggestion> = buildList {
    val planned=plan?.stops.orEmpty()
    val present=actual.map { it.id }.toSet()
    for(p in planned) if(p.id !in present)
        add(Suggestion(Change.REVIEW_MISSED,p,null,"Нет отметки посещения в этой прогулке. Перенести в конец?"))
    for(e in events) {
        val place=e.place
        when {
            e.kind==Evidence.VISIT && e.confirmed && place!=null && planned.none { it.id==place.id } ->
                add(Suggestion(Change.ADD,place,e,"Подтверждённое посещение вне плана"))
            e.kind in setOf(Evidence.DETAIL,Evidence.PROPOSAL,Evidence.CORRECTION) ->
                add(Suggestion(Change.DETAIL,place,e,"Запись из журнала. Проверьте и привяжите к остановке."))
        }
    }
    if(actual.size>1 && planned.filter { it.id in present }.map { it.id }!=actual.map { it.id })
        add(Suggestion(Change.REORDER,null,null,"Порядок отмеченных посещений"))
}

fun WalkReview.preview(selected: List<Suggestion>): List<Poi> {
    val result=plan?.stops.orEmpty().toMutableList()
    selected.filter { it.change==Change.ADD }.mapNotNull { it.place }.forEach { p ->
        if(result.none { it.id==p.id })result.add(p)
    }
    if(selected.any { it.change==Change.REORDER }) {
        val order=actual.mapIndexed { i,p -> p.id to i }.toMap()
        result.sortBy { order[it.id]?:Int.MAX_VALUE }
    }
    for(change in selected) {
        val i=result.indexOfFirst { it.id==change.place?.id }
        if(i<0)continue
        when(change.change) {
            Change.REVIEW_MISSED -> result.add(result.removeAt(i))
            Change.DETAIL -> {
                val line=change.evidence?.text?.trim().orEmpty()
                val p=result[i]
                if(line.isNotEmpty() && line !in p.note.lines())result[i]=p.copy(note=(p.note+"\n"+line).trim())
            }
            else -> Unit
        }
    }
    return result
}
