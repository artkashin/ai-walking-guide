package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.GuideState
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.tour.isFresh
import kotlin.math.*
import com.artkashin.aiwalkingguide.voice.VoiceCommands
import org.json.JSONArray
import org.json.JSONObject

internal object LiveGuide {
    fun position(allowed: Boolean, fix: Position?, prior: Position?, now: Long): JSONObject? {
        if (!allowed || fix == null || fix.fixElapsedRealtimeMs == null ||
            !fix.isFresh(now) || fix.accuracy !in 0.1f..50f) return null
        val packet = JSONObject().put("latitude",round(fix.lat*1e5)/1e5).put("longitude",round(fix.lon*1e5)/1e5)
            .put("accuracy_m",ceil(fix.accuracy.toDouble()).toInt()).put("age_s",(now-fix.fixElapsedRealtimeMs)/1000)
        if (prior != null && prior.fixElapsedRealtimeMs != null &&
            fix.fixElapsedRealtimeMs-prior.fixElapsedRealtimeMs in 3000L..60000L &&
            prior.accuracy in 0.1f..50f && fix.distance(prior) in max(12.0,prior.accuracy.toDouble()+fix.accuracy)..180.0) {
            val a=Math.toRadians(prior.lat)
            val b=Math.toRadians(fix.lat)
            val d=Math.toRadians(fix.lon-prior.lon)
            val direction=atan2(sin(d)*cos(b),cos(a)*sin(b)-sin(a)*cos(b)*cos(d))
            packet.put("movement_degrees",(Math.toDegrees(direction).roundToInt()+360)%360)
        }
        return packet
    }

    private fun words(text: String) = VoiceCommands.normalize(text).split(" ")
        .filter { it.length >= 4 && it !in setOf("расскажи","покажи","найди","сейчас","рядом","этого","место","места","больше","подробнее","здание","музей","какой","какая","время","работы","где","есть","около","интернете") }
        .map { it.take(5) }.toSet()

    fun context(s: GuideState, catalogue: List<Pair<Poi,List<String>>>, known: List<Poi>,
                query: String, share: Boolean, now: Long, previous: String = ""): JSONObject {
        val fix = s.position?.takeIf { p -> share && s.active && !s.replay && !s.gpsUncertain &&
            p.accuracy in 0.1f..25f && p.isFresh(now) }
        val routeQuestion = query.contains("куда дальше",true) || query.contains("маршрут",true)
        val terms = words(query)
        val normalized = " " + VoiceCommands.normalize(query) + " "
        val followUp = LiveKnowledge.followUp(query, previous)
        fun score(title: String, names: List<String>): Int {
            val titles = names + title
            val exact = titles.map { VoiceCommands.normalize(it) }
                .filter { it.isNotBlank() && " $it " in normalized }.maxOfOrNull { it.length }
            if (exact != null) return 1000 + exact
            if (followUp.isNotBlank() && title.equals(followUp,true)) return 500
            return words(titles.joinToString(" ")).intersect(terms).size
        }
        val route = if (routeQuestion && share && !s.replay) s.goals.take(8).map { it.title.take(100) } else emptyList()
        val cards = if (share && !s.replay) s.cards else emptyList()
        val namesInQuestion = LiveKnowledge.names(query)
        val mentioned = if (namesInQuestion.isEmpty() || followUp.isNotBlank()) null else cards.singleOrNull { c ->
            val facts = c.russian()?.text.orEmpty()
            namesInQuestion.any { term -> facts.contains(term,ignoreCase = true) }
        }
        val candidates = catalogue + if (share && !s.replay)
            (listOfNotNull(s.current,s.selectedNarration?.poi) + s.goals + s.pois + known).map { it to emptyList<String>() }
            else emptyList()
        val knownKeys = candidates.flatMap { it.first.aliases + it.first.id }.toSet()
        val saved = cards.mapNotNull { card ->
            val tr = card.russian() ?: return@mapNotNull null
            val title = tr.title ?: return@mapNotNull null
            val facts = tr.text ?: return@mapNotNull null
            if (card.keys.any { it in knownKeys }) return@mapNotNull null
            val score = score(title,emptyList()).coerceAtLeast(if (mentioned?.id == card.id) 1 else 0)
            if (score == 0) return@mapNotNull null
            val obj = JSONObject().put("title",title).put("facts",LiveKnowledge.excerpt(facts,query,title)).put("matched",true).put("personal",true)
                .put("source",card.links.firstOrNull().orEmpty())
            Triple(score,Int.MAX_VALUE,obj)
        }
        val ranked = (saved + candidates.distinctBy { it.first.id }.mapNotNull { (p,names) ->
            val mentionedHere = mentioned != null && (p.id in mentioned.keys || p.aliases.any { it in mentioned.keys })
            val score = if (query.isBlank()) 0 else score(p.title,names).coerceAtLeast(if (mentionedHere) 1 else 0)
            val distance = fix?.distance(p.position)?.let { ceil(it).toInt() }
            // A selected story or destination is not proof of the listener's location.
            if (score == 0 && (distance == null || distance > 40) &&
                !(routeQuestion && share && !s.replay && s.goals.firstOrNull()?.id == p.id)) return@mapNotNull null
            val card = cards.linkedCard(p)
            val personal = card?.russian()?.text?.takeIf { it.isNotBlank() }
            val facts = LiveKnowledge.excerpt(personal ?: p.extract,query,p.title)
            val source = card?.links?.firstOrNull() ?: p.source
            val obj = JSONObject().put("title",p.title.take(110)).put("facts",facts)
                .put("source",source.takeIf { it.startsWith("https://") }?.take(250).orEmpty())
            if (personal != null) obj.put("personal",true)
            if (score > 0 && names.any { LiveKnowledge.generalStory(query,it) }) obj.put("story",true)
            if (distance!=null) obj.put("distance_m",distance)
            if (score>0) obj.put("matched",true)
            Triple(score, distance ?: Int.MAX_VALUE,obj)
        }).sortedWith(compareByDescending<Triple<Int,Int,JSONObject>> { it.first }.thenByDescending { it.third.optBoolean("personal") }.thenBy { it.second })
        return JSONObject().put("route",JSONArray(route)).put("places",JSONArray(ranked.take(4).map { it.third }))
    }

    /** Positional hints are independent of story ranking. Only names and distances leave this method. */
    fun landmarks(context: JSONObject): JSONArray {
        val places = context.getJSONArray("places")
        val sorted = (0 until places.length()).map { places.getJSONObject(it) }
            .filter { it.optInt("distance_m",Int.MAX_VALUE) in 0..40 }
            .sortedBy { it.getInt("distance_m") }.distinctBy { it.getString("title") }
        return JSONArray(sorted.take(4).map { place ->
            JSONObject().put("title",place.getString("title").take(84)).put("distance_m",place.getInt("distance_m"))
        })
    }

    fun nearby(context: JSONObject): JSONObject? {
        val rows = context.optJSONArray("places") ?: return null
        return (0 until rows.length()).map { rows.getJSONObject(it) }
            .filter { it.optInt("distance_m", Int.MAX_VALUE) in 0..40 }
            .minByOrNull { it.getInt("distance_m") }
    }

    fun asksWhere(text: String) = Regex("""(?iu)\b(?:где (?:я|мы)|что (?:здесь|рядом|вокруг)|где (?:сейчас|именно) (?:я|мы)|мо[её] местоположение)\b""").containsMatchIn(text)

    fun parse(body: JSONObject): JSONObject {
        val output = body.getJSONArray("output")
        val links = linkedSetOf<String>()
        val sources = linkedSetOf<String>()
        fun addLink(target: MutableSet<String>, url: String) {
            if (url.length !in 10..2048 || !url.startsWith("https://")) return
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return
            if (uri.host != null && uri.userInfo == null) target.add(url)
        }
        val text = StringBuilder()
        var searched=false
        for(i in 0 until output.length()) {
            val item = output.getJSONObject(i)
            if (item.optString("type")=="web_search_call" && item.optString("status")=="completed") {
                searched=true
                item.optJSONObject("action")?.optJSONArray("sources")?.let { rows ->
                    for (n in 0 until rows.length()) addLink(sources,rows.optJSONObject(n)?.optString("url").orEmpty())
                }
            }
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part=content.getJSONObject(j)
                if (part.optString("type")!="output_text") continue
                text.append(part.optString("text"))
                val annotations=part.optJSONArray("annotations") ?: continue
                for (k in 0 until annotations.length()) {
                    val a=annotations.getJSONObject(k)
                    if(a.optString("type")=="url_citation") addLink(links,a.optString("url"))
                }
            }
        }
        if (!searched) throw LiveWeb.Failure("Модель ответила без подтверждённого веб-поиска.")
        if (text.isBlank()) throw LiveWeb.Failure("Веб-поиск завершён, но ChatGPT не вернул текст.")
        if (links.isEmpty()) links.addAll(sources)
        if (links.isEmpty()) throw LiveWeb.Failure("Веб-поиск завершён без проверяемых HTTPS-источников.")
        return JSONObject().put("text",LiveWeb.limitWords(text.toString(), LiveWeb.REPORT_WORDS)).put("urls",JSONArray(links.take(5)))
    }
}
