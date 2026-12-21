package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.pack.GuideCard
import com.artkashin.aiwalkingguide.pack.GuidePack
import com.artkashin.aiwalkingguide.pack.Translation
import com.artkashin.aiwalkingguide.tour.GuideState
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveKnowledgeTest {
    private val id = "d2983074-bbda-5aaf-9ee1-c1f7f2b7c6d0"
    private val place = Poi("awg:$id","Coworking Plus",Position(55.403289,10.398307),
        "Бывшая фабрика.","https://coworkingplus.dk/om-os/")
    private val catalogue = listOf(place to listOf("Коворкинг Плюс"))
    private val card = GuideCard(id,place.position,locales=mapOf("ru" to Translation(place.title,
        "Заметка из разговора. Здесь упоминали датский офис Adaptive DK. Открыто с девяти. Билет стоит 10 крон.")))
    private val saved = GuideState(cards=listOf(card))
    private fun hit(query: String,previous: String="", share: Boolean=true, state: GuideState=saved): JSONObject? =
        LiveGuide.context(state,catalogue,emptyList(),query,share,1000L,previous)
            .getJSONArray("places").optJSONObject(0)

    @Test fun personalFactsWinForNameAliasAndFollowUpWithoutGps() {
        for (text in listOf("Что находится в Коворкинг Плюс?", "Расскажи о Coworking Plus",
            "А кто там работает?", "Какие компании?", "А часы работы?", "Сколько стоит билет?")) {
            val item = requireNotNull(hit(text,place.title))
            assertTrue(item.getBoolean("personal"))
            assertTrue(item.getString("facts").contains("Adaptive"))
            assertFalse(item.has("distance_m"))
            val turn = QuestionSearch()
            assertNotEquals(LookupRoute.WEB,turn.route(text,"",item,true))
            assertNotEquals(LookupRoute.WEB,turn.route(text,"first",item,true))
            assertFalse(turn.attempted)
        }
        assertEquals(place.title,hit("Где работает Adaptive?")?.getString("title"))
        assertEquals(place.title,hit("Где находится датский офис Adaptive DK?")?.getString("title"))
        assertNull(hit("Где я сейчас?",place.title))
        assertNull(hit("Расскажи о Лувре",place.title))
        assertNull(hit("Где работает Adaptive?",share=false))
        assertFalse(hit(place.title,share=false).toString().contains("Adaptive"))
        assertFalse(hit(place.title,state=saved.copy(replay=true)).toString().contains("Adaptive"))
    }

    @Test fun onlyANewDelegationAfterCardDeliveryCanRequestAMissingDetail() {
        val q = "Когда открылся Coworking Plus?"
        val item = requireNotNull(hit(q))
        val turn = QuestionSearch()
        assertEquals(LookupRoute.CHECK_CARD,turn.route(q,"",item,true))
        turn.offered(q,item,"")
        assertEquals(LookupRoute.CHECK_CARD,turn.route(q,"a",item,true))
        turn.offered(q,item,"a")
        assertEquals(LookupRoute.CHECK_CARD,turn.route(q,"a",item,true))
        assertEquals(LookupRoute.CHECK_CARD,turn.route("$q И почему?","b",item,true))
        assertEquals(LookupRoute.LOCAL,turn.route(q,"b",item,false))
        val revised = JSONObject(item.toString()).put("facts","Открылся в 2016 году.")
        assertEquals(LookupRoute.CHECK_CARD,turn.route(q,"b",revised,true))
        assertEquals(LookupRoute.WEB,turn.route(q,"b",item,true))
        assertTrue(turn.claim())
        assertFalse(turn.claim())
        assertEquals(LookupRoute.CHECK_CARD,QuestionSearch().route(q,"b",item,true))
    }

    @Test fun explicitRefreshHonoursWebSwitchAndLocalOnlyInstructions() {
        val item = requireNotNull(hit(place.title))
        val turn = QuestionSearch()
        for (q in listOf("Обнови информацию", "Проверь, что изменилось", "Поищи в интернете", "Посмотри на сайте")) {
            assertEquals(place.title,hit(q,place.title)?.getString("title"))
            assertEquals(LookupRoute.WEB,turn.route(q,"",item,true))
            assertEquals(LookupRoute.DISABLED,turn.route(q,"",item,false))
        }
        for (q in listOf("Не обновляй сведения", "Проверь в моей базе", "Без интернета, кто там работает?",
            "Где я сейчас?", "Сделай достопримечательность Coworking Plus", "Расскажи о Коворкинг Плюс")) {
            val p = hit(q,place.title) ?: item
            turn.offered(q,item,"old")
            assertEquals(q,LookupRoute.LOCAL,turn.route(q,"new",p,true))
        }
        assertEquals(LookupRoute.NONE,turn.route("Только по моей базе, кто там работает?", "id",null,true))
        assertEquals(LookupRoute.WEB,turn.route("Расскажи про неизвестную башню","",null,true))
    }

    @Test fun retellingsKeepTheirOriginThroughPackRoundTrip() {
        val first = LiveDiscussion.appendNote("Дом у реки.", "По воспоминаниям жильца, во дворе показывали кино.")
        val story = LiveDiscussion.appendNote(first,"Сосед помнит только спектакли.")
        val stored = card.copy(locales=mapOf("ru" to Translation("Дом",story)),links=setOf("https://example.org/house"))
        val restored = GuidePack.read(GuidePack.write(listOf(stored))).single()
        val text = restored.locales.getValue("ru").text!!
        assertEquals("Дом у реки.",text.substringBefore("\n\n"))
        assertEquals(2,text.split("\n\n").count { it.startsWith(LiveDiscussion.NOTE) })
        assertTrue(text.contains("кино") && text.contains("спектакли"))
        assertTrue(LiveArrivals.card(place.copy(source="guide-pack:$id",extract=text)).contains("Заметка из разговора"))
    }

    @Test fun usesMiddleOfLongCardAndShowsPersonalEndingOnArrival() {
        val text = "Старые сведения. ".repeat(110) + "Здесь работает Adaptive. " + "Другие факты. ".repeat(140) + "Моя заметка."
        assertTrue(LiveKnowledge.excerpt(text, "Где работает Adaptive?").contains("Adaptive"))
        assertTrue(LiveArrivals.card(place.copy(extract=text)).contains("Моя заметка"))
    }
}
