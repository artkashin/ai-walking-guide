package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.voice.VoiceCommands
import org.json.JSONArray
import org.json.JSONObject

/** A selection is bound to the displayed feature, never to its changing row number. */
internal data class NearbyPlace(val key:String, val title:String, val kind:String, val distance:Int,
                                val facts:String="", val personal:Boolean=false, val source:String="", val city:String="") {
    val publicMap get()=mapKey.matches(key)
    fun summary()=JSONObject().put("id",key).put("name",title).put("kind",kind).put("distance_m",distance)
    fun evidence(report:JSONObject?):JSONObject {
        val data=summary().put("facts",facts).put("personal",personal)
        if(source.startsWith("https://")) data.put("source",source)
        if(publicMap && !personal && report!=null && (report.optJSONArray("urls")?.length() ?: 0)>0) {
            data.put("research",WalkMemory.clean(report.optString("text")).take(2600))
                .put("urls",report.getJSONArray("urls"))
        }
        return data
    }
    companion object {
        private val mapKey=Regex("(node|way|relation)/[0-9]+")
        const val TOOL="prepare_place_story"
        fun from(scene:JSONObject):List<NearbyPlace> {
            if(scene.optJSONObject("gps")==null) return emptyList()
            val local=scene.optJSONObject("local")
            val title=local?.optString("title").orEmpty()
            val rows=scene.optJSONObject("osm")?.optJSONArray("places") ?: JSONArray()
            return buildList {
                if(local!=null && title.isNotBlank()) add(NearbyPlace("local:$title",title,"local",
                    local.optInt("distance_m",0),local.optString("facts"),local.optBoolean("personal"),local.optString("source")))
                for(i in 0 until rows.length()) {
                    val r=rows.getJSONObject(i)
                    val name=r.optString("name")
                    val same=name.equals(title,true)
                    val entry=NearbyPlace(r.optString("id"),name,r.optString("kind"),r.optInt("distance_m",91),
                        if(same) local?.optString("facts").orEmpty() else "",
                        same && local?.optBoolean("personal")==true,city=r.optString("city"))
                    if(entry.publicMap && name.isNotBlank() && entry.distance in 0..90) add(entry)
                }
            }
        }

        // Keep specific questions and foreign names in the original audio. Only resolve
        // unambiguous story requests locally. Realtime can ask for clarification otherwise.
        fun matches(body:String,places:List<NearbyPlace>):List<NearbyPlace> {
            val text=VoiceCommands.normalize(body)
            val target=Regex("""^(?:расскажи(?:те)?(?: мне)?(?: историю)? (?:про|о|об)|что за|что это за|что ты знаешь (?:про|о|об)) (.+)$""")
                .matchEntire(text)?.groupValues?.get(1) ?: return emptyList()
            val wanted=target.replace(Regex("""^(это|этом|этот|эту|этой|этот самый) """),"")
            val kind=when(wanted) {
                "кафе","кофейню","кофейне","кофейня" -> "cafe"
                "ресторан","ресторане" -> "restaurant"
                "бар","баре" -> "bar"
                "отель","отеле","гостиницу","гостинице" -> "hotel"
                "музей","музее" -> "museum"
                "парк","парке" -> "park"
                else -> null
            }
            if(kind!=null) return places.filter { it.kind==kind }
            return places.filter { wanted.isNotEmpty() && VoiceCommands.normalize(it.title)==wanted }
                .distinctBy { it.title }
        }
        fun ordinal(body:String,options:List<NearbyPlace>):NearbyPlace? {
            val word=VoiceCommands.normalize(body).removePrefix("расскажи про ").removePrefix("про ").removeSuffix(" кафе")
            val index=when(word) {
                "первое","первый","первую","номер один" -> 0
                "второе","второй","вторую","номер два" -> 1
                "третье","третий","третью","номер три" -> 2
                "четвертое","четвертый","четвертую","номер четыре" -> 3
                else -> return null
            }
            return options.getOrNull(index)
        }
        fun argument(raw:String):String? {
            if(raw.length>160) return null
            val data=runCatching { JSONObject(raw) }.getOrNull() ?: return null
            return (data.opt("id") as? String)?.takeIf { data.length()==1 && it.isNotBlank() }
        }
        fun searchQuestion(place:NearbyPlace):String {
            require(place.publicMap && !place.personal)
            return "Проверь именно это место по идентификатору OpenStreetMap и названию. Найди одну интересную подтверждённую деталь о нём или его истории. " +
                "Проверь город и название по первоисточнику. Не подменяй заведение одноимённым или соседним. " +
                "Если совпадение не подтверждено, прямо скажи об этом. До 90 слов, без рекламы, отзывов и предположений. " +
                JSONObject().put("osm",place.key).put("city",WalkMemory.clean(place.city)).put("name",WalkMemory.clean(place.title)).put("type",place.kind)
        }
    }
}
