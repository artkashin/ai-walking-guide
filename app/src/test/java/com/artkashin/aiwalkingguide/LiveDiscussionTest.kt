package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveDiscussionTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "d2983074-bbda-5aaf-9ee1-c1f7f2b7c6d0"
    private val poi = Poi("awg:$id","Coworking Plus",Position(55.403289,10.398307),
        "Бывшая фабрика.","https://coworkingplus.dk/om-os/")
    private val catalogue = listOf(poi to listOf("Коворкинг Плюс"))
    private val target = LiveTopic(poi.title,poi.id)
    private val first = DiscussionTurn("a",1,target,"Где находится Коворкинг Плюс?",
        "Бывшая фабрика. Есть общие завтраки.",links=setOf("https://example.org/a","file:///tmp/x"))
    private val second = DiscussionTurn("b",2,target,"Кто там работает?","Сейчас уточню.",
        "Здесь несколько компаний.",setOf("https://example.org/b"))

    @Test fun onlyExplicitUserCommandAndTopicContinuity() {
        assertTrue(LiveDiscussion.command("Сделай достопримечательность!"))
        val command = "Сделай достопримечательность «Коворкинг Плюс»"
        assertTrue(LiveDiscussion.command(command))
        assertFalse(LiveDiscussion.command("Расскажи о Coworking Plus как о достопримечательности"))
        assertFalse(LiveDiscussion.command("Не создавай достопримечательность"))
        assertEquals(target,LiveDiscussion.match(command,catalogue,emptyList()))
        assertEquals(target,LiveDiscussion.topic(second.question,null,target))
        assertNotEquals(target,LiveDiscussion.topic("Расскажи про Лувр",null,target))
    }

    @Test fun voiceEditingNeverChangesTheOriginalAndRequiresAnExplicitSave() {
        val voice = LivePlaceVoice()
        assertNull(voice.action("Сохрани"))
        assertEquals(LivePlaceVoice.Action.CREATE,voice.action("Сделай достопримечательность Coworking Plus"))
        val turns = LivePlaceVoice.select(listOf(second.copy(control=true),second,first,
            first.copy(topic=LiveTopic("Музей")),first.copy(time=-900000)),target)
        assertEquals(listOf(first,second),turns)
        val draft = LiveDiscussion.draft(turns,target,catalogue,emptyList(),null)
        voice.start(draft)
        fun say(text: String) = voice.edit(requireNotNull(voice.action(text)),text)
        say("Замени на «В основном безвредна»")
        assertEquals("В основном безвредна",voice.draft?.answer)
        say("Добавь ещё одну деталь.")
        assertTrue(say("Прочитай").contains("ещё одну деталь"))
        assertEquals(poi.extract,voice.draft?.base)
        assertEquals(LivePlaceVoice.Action.HELP,voice.action("Напомни, как сохранить"))
        assertEquals(LivePlaceVoice.Action.SAVE,voice.action("Сохрани."))
        say("Не сохраняй!")
        assertNull(voice.draft)
    }

    @Test fun previewCollectsDistinctNewFactsAndOnlySelectedTurnsGoToPlan() {
        val draft = LiveDiscussion.draft(listOf(first,second),target,catalogue,emptyList(),Position(1.0,2.0))
        assertEquals(id,draft.id)
        assertEquals(poi.position,draft.location)
        assertEquals("Есть общие завтраки. Здесь несколько компаний.",draft.answer)
        assertEquals(setOf(poi.source,"https://example.org/a","https://example.org/b"),draft.links)
        val selected = LiveDiscussion.draft(listOf(second),target,catalogue,emptyList(),Position(1.0,2.0))
        val req = LiveWeb.factsRequest(LiveSession.client(),"synthetic","model",selected,target.title).request()
        val body = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
        assertFalse(body.has("tools"))
        assertTrue(body.toString().contains(second.question))
        assertFalse(body.toString().contains(first.question))
        assertFalse(body.toString().contains("55.403289"))
    }

    @Test fun appendKeepsIdentityMetadataAndAudioAndUpdatesLive() = runBlocking {
        val store = PackStore(folder.newFolder())
        val old = GuideCard(id,poi.position,setOf("wd:Q123"),setOf(poi.source),mapOf(
            "ru" to Translation(poi.title,poi.extract,"media/test.mp3"), "da" to Translation("Kontor")))
        store.addCard(old)
        val draft = LiveDiscussion.draft(listOf(first,second),target,catalogue,store.read(),null)
        val next = GuideCard(draft.id,links=draft.links,locales=mapOf("ru" to
            Translation(draft.title,draft.base+"\n\n"+draft.answer)))
        val saved = store.addCard(next,draft.existing).single()
        assertEquals(old.location,saved.location)
        assertEquals(old.xrefs,saved.xrefs)
        assertEquals(old.files,saved.files)
        assertEquals(old.locales["da"],saved.locales["da"])
        assertTrue(runCatching { store.addCard(next,old) }.isFailure)
        assertEquals(saved,store.read().single())
        val state = GuideState(cards=store.read(),pois=listOf(poi))
        fun live(share:Boolean) = LiveGuide.context(state,catalogue,emptyList(),"Коворкинг Плюс",share,1)
            .getJSONArray("places")
        assertEquals(1,live(true).length())
        assertTrue(live(true).toString().contains("общие завтраки"))
        assertFalse(live(false).toString().contains("общие завтраки"))
    }

    @Test fun unlocatedSavedPlaceCanBeRecalledByNameButNeverBecomesLocation() {
        val card = GuideCard(id,locales=mapOf("ru" to Translation("Пример","Личная деталь")))
        val state = GuideState(cards=listOf(card))
        val result = LiveGuide.context(state,emptyList(),emptyList(),"Расскажи про Пример",true,1)
        assertTrue(result.toString().contains("Личная деталь"))
        assertNull(LiveGuide.nearby(result))
        assertFalse(LiveGuide.context(state,emptyList(),emptyList(),"Пример",false,1).toString().contains("Личная деталь"))
    }
}
