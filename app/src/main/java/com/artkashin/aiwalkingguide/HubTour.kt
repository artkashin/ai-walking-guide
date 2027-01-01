package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.tour.isFresh
import org.json.JSONObject

internal data class HubSight(val id:String,val name:String,val kind:String,val location:Position) {
    companion object {
        val kinds=mapOf("museum" to "музей","castle" to "замок","cathedral" to "собор",
            "theatre" to "театр","monument" to "памятник","memorial" to "мемориал",
            "artwork" to "произведение искусства","gallery" to "галерея","attraction" to "достопримечательность",
            "archaeological_site" to "археологический памятник","zoo" to "зоопарк","monastery" to "монастырь")
    }
}

internal data class HubStory(val place:Poi,val priority:Int,val kind:String="") {
    fun card()=JSONObject(LiveArrivals.card(place)).put("kind",kind).put("mapOnly",place.extract.isBlank())
    fun spoken():String {
        val start="Рядом ${if(kind.isBlank()) "" else "$kind "}${place.title}."
        if(place.extract.isBlank()) return start
        val facts=place.extract.trim().take(530)
        val end=facts.lastIndexOfAny(charArrayOf('.','!','?'))
        val text=if(end>60) facts.take(end+1) else facts
        return when {
            place.source.startsWith("guide-pack:") -> "$start По вашей заметке. $text"
            text.startsWith(place.title,true) -> text
            else -> "$start $text"
        }
    }

    companion object {
        private val punctuation=Regex("""[^\p{L}\p{N}]""")
        private fun key(title:String)=title.lowercase().replace(punctuation,"")
        fun near(point:Position, entries:List<Pair<Poi,List<String>>>, extras:List<Poi>, sights:List<HubSight>):List<HubStory> {
            val result=mutableListOf<HubStory>()
            val names=mutableMapOf<String,Poi>()
            for((place,aliases) in entries+extras.map { it to emptyList<String>() }) {
                if(place.extract.isBlank() || point.distance(place.position)>110) continue
                val titles=(aliases+place.title).map(::key)
                if(titles.any { names[it]?.position?.distance(place.position)?.let { d -> d<80 }==true }) continue
                titles.forEach { names[it]=place }
                val museum=place.title.contains("музей",true) || titles.any { it.contains("museum") }
                result.add(HubStory(place,when {
                    museum -> 8
                    aliases.isNotEmpty() || place.source.startsWith("guide-pack:") -> 6
                    else -> 4
                }))
            }
            for(sight in sights.sortedBy { point.distance(it.location) }) {
                val kind=HubSight.kinds[sight.kind] ?: continue
                if(key(sight.name) in names) continue
                val poi=Poi("osm:${sight.id}",sight.name,sight.location,"","https://www.openstreetmap.org/${sight.id}")
                names[key(sight.name)]=poi
                result.add(HubStory(poi,if(sight.kind=="museum") 7 else 3,kind))
            }
            return result
        }
    }
}

/** A visit belongs to the walk. Neither a camera shutter nor a new peer consumes it. */
internal class HubTour {
    private val arrivals=LiveArrivals(radius=65,spacingMs=60000,accuracyLimit=25f)
    private var stamp:Long?=null
    private var lastSpoken:Position?=null
    private var retryAt=0L
    private var next=0
    // Keep ownership across VAD and transport events. Only measured playback of a
    // different answer can postpone the deadline, never a repeated "busy" flag.
    class Request(val ticket:Int,val story:HubStory,val started:Long) {
        var local=false
            private set
        private var playingUntil=0L
        fun audibleConversation(now:Long) { playingUntil=now+2500L }
        fun due(now:Long)=!local && now-started>=12000L && now>=playingUntil
        fun takeLocal():Boolean {
            if(local) return false
            local=true
            return true
        }
    }
    private var failedAt:Position?=null
    fun waitForPause(ticket:Int,now:Long,conversation:Boolean=false) {
        val req=pending?.takeIf { it.ticket==ticket && !it.local } ?: return
        if(conversation) req.audibleConversation(now)
        status="Жду паузу · ${req.story.place.title}"
    }
    fun beginLocal(ticket:Int):Boolean {
        val req=pending?.takeIf { it.ticket==ticket } ?: return false
        if(!req.takeLocal()) return false
        status="Готовлю озвучку на телефоне · ${req.story.place.title}"
        return true
    }
    fun failed(ticket:Int,now:Long,position:Position?) {
        val req=pending?.takeIf { it.ticket==ticket } ?: return
        failedAt=position ?: req.story.place.position
        finish(ticket,now,false,null,"Не удалось воспроизвести рассказ · ${req.story.place.title}")
    }
    var pending:Request?=null
        private set
    var status="Жду точную позицию"
        private set
    fun near(fix:Position?,now:Long):Boolean {
        val req=pending ?: return false
        return fix!=null && fix.isFresh(now) && fix.accuracy in 0.1f..25f && fix.distance(req.story.place.position)<=75
    }
    fun poll(fix:Position?,now:Long,excluded:Set<String>,candidates:(Position)->List<HubStory>):Request? {
        if(pending!=null) return null
        if(fix==null || !fix.isFresh(now) || fix.accuracy !in 0.1f..25f) {
            arrivals.resetFixes()
            status="Жду точную позицию"
            return null
        }
        failedAt?.let {
            if(it.distance(fix)<35) return null
            failedAt=null
        }
        if(now<retryAt || stamp==fix.fixElapsedRealtimeMs) return null
        stamp=fix.fixElapsedRealtimeMs
        if(lastSpoken?.distance(fix)?.let { it<25 }==true) return null
        val stories=candidates(fix).associateBy { it.place.id }
        val place=arrivals.accept(fix,now,emptyList(),stories.values.map { it.place },excluded) {
            stories[it.id]?.priority ?: 0
        } ?: run { status="Ищу новое место в радиусе 65 м"; return null }
        status="Готовлю рассказ · ${place.title}"
        return Request(++next,stories.getValue(place.id),now).also { pending=it }
    }
    fun finish(ticket:Int,now:Long,heard:Boolean,position:Position?,message:String="Проверяю место заново") {
        val req=pending?.takeIf { it.ticket==ticket } ?: return
        pending=null
        if(heard) {
            arrivals.confirm(req.story.place,now)
            lastSpoken=position
            status="Рассказ · ${req.story.place.title}"
        } else {
            arrivals.abort(req.story.place)
            retryAt=now+3000
            status=message
        }
    }
}
