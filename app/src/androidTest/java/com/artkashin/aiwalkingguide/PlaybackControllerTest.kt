package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlaybackControllerTest {
    @Test fun schemaOneUpgradeKeepsTourMemoryAndRestoresLastManuallySelectedItem() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="player-migration-fixture.db";context.deleteDatabase(name)
        val path=context.getDatabasePath(name);path.parentFile?.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path,null).use { old ->
            old.execSQL("CREATE TABLE session(id TEXT PRIMARY KEY,active INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE memory(session TEXT NOT NULL,poi TEXT NOT NULL,state TEXT NOT NULL,title TEXT NOT NULL,PRIMARY KEY(session,poi))")
            old.execSQL("CREATE TABLE alias(name TEXT PRIMARY KEY,canonical TEXT NOT NULL)")
            old.execSQL("CREATE TABLE cache(poi TEXT PRIMARY KEY,payload TEXT NOT NULL)")
            old.execSQL("CREATE TABLE goal(session TEXT NOT NULL,poi TEXT NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(session,poi))")
            old.execSQL("INSERT INTO session VALUES('legacy',1)")
            old.execSQL("INSERT INTO memory VALUES('legacy','old','COMPLETED','Старый рассказ')")
            old.version=1
        }
        val poi=Poi("old","Старый рассказ",Position(55.75,37.62),"facts","https://example.org")
        val store=TourStore(context,name)
        try {
            assertEquals("legacy",store.session());assertFalse(store.reserve("legacy",poi))
            val first=NarrationItem("old",poi,"Первый сохранённый текст")
            val second=NarrationItem("other",poi.copy(id="other"),"Второй текст")
            store.saveNarration("legacy",first);store.saveNarration("legacy",second);store.saveNarration("legacy",first)
            assertEquals("old",store.lastNarration("legacy")?.id)
            assertEquals(listOf("old","other"),store.narrations("legacy").map{it.id})
            store.markListened("legacy","old");assertTrue(store.lastNarration("legacy")!!.listened)
        } finally { store.close();context.deleteDatabase(name) }
    }
    private class Audio(private val events: PlaybackCallbacks): NarrationAudio {
        var state=PlaybackState();var plays=0
        override suspend fun prepare(text: String)=listOf(File("fixture.wav"))
        override fun play(files: List<File>,id: String,title: String){plays++;state=PlaybackState(id,title,PlaybackPhase.PLAYING,0,5000);events.state(state)}
        override fun pause(){state=state.copy(phase=PlaybackPhase.PAUSED);events.state(state)}
        override fun resume(){state=state.copy(phase=PlaybackPhase.PLAYING);events.state(state)}
        override fun seekTo(position: Long){state=state.copy(positionMs=position.coerceIn(0,5000));events.state(state)}
        override fun stop(clear: Boolean){state=if(clear)PlaybackState() else state.copy(phase=PlaybackPhase.STOPPED,positionMs=0);events.state(state)}
        override fun clearCache()=stop(true)
        override fun release()=Unit
        fun lateFinish(id:String)=events.complete(id)
        fun finish(){state=state.copy(phase=PlaybackPhase.COMPLETED,positionMs=5000);events.state(state);events.complete(state.id)}
    }
    @Test fun manualPlaybackCannotStealLiveOutputOrResumeOverIt() {
        val runner=InstrumentationRegistry.getInstrumentation()
        runner.runOnMainSync {
            val store=TourStore(runner.targetContext,"live-lease.db")
            store.clear()
            lateinit var audio: Audio
            val guide=TourController(runner.targetContext,store) { events -> Audio(events).also { audio=it } }
            try {
                val item=NarrationItem("poem",null,"Проверка")
                guide.playNarrationItem(item)
                assertEquals(1,audio.plays)
                guide.liveAudio(true)
                assertEquals(PlaybackPhase.PAUSED,audio.state.phase)
                guide.resume()
                guide.playNarrationItem(item)
                assertEquals(PlaybackPhase.PAUSED,audio.state.phase)
                assertEquals(1,audio.plays)
                guide.liveAudio(false)
                assertEquals(PlaybackPhase.PLAYING,audio.state.phase)
                guide.liveAudio(true)
                guide.stopPlayback()
                guide.liveAudio(false)
                assertEquals(PlaybackPhase.STOPPED,audio.state.phase)
            } finally { guide.release() }
        }
    }

    @Test fun nestedPhotoAndQuestionRestorePausedCityAndIgnoreStaleCompletion() {
        val runner=InstrumentationRegistry.getInstrumentation()
        runner.runOnMainSync {
            val store=TourStore(runner.targetContext,"detour-replay.db")
            store.clear()
            val place=Poi("city","City",Position(55.4,10.4),"facts","local")
            val version=store.saveVersion("Odense","History",listOf(place))
            val walk=store.beginWalk(version.id)
            lateinit var audio:Audio
            val guide=TourController(runner.targetContext,store) { events -> Audio(events).also { audio=it } }
            try {
                @Suppress("UNCHECKED_CAST")
                val state=TourController::class.java.getDeclaredField("mutable").apply { isAccessible=true }
                    .get(guide) as kotlinx.coroutines.flow.MutableStateFlow<GuideState>
                state.value=state.value.copy(active=true,automatic=true)
                guide.playNarrationItem(NarrationItem("city",place,"city story"))
                guide.seekTo(2400)
                guide.pause()
                val old=audio.state.id
                guide.beginPhoto()
                guide.playNarrationItem(NarrationItem("museum",null,"painting","MUSEUM"))
                guide.openQuestion()
                guide.cancelQuestion()
                guide.leavePhoto()
                audio.lateFinish(old)
                assertEquals(PlaybackPhase.PAUSED,guide.state.value.playback.phase)
                assertEquals(2400L,guide.state.value.playback.positionMs)
                assertEquals("city",guide.state.value.selectedNarration?.id)
                assertEquals(walk,guide.review().id)
                assertEquals(version,guide.review().plan)
                assertEquals(listOf(place),guide.state.value.goals)
                assertTrue(guide.state.value.automatic)
                assertTrue(store.listened(walk).isEmpty())
                assertTrue(store.visits(walk).isEmpty())
                guide.finishWalk()
                assertFalse(guide.state.value.active)
                assertNull(guide.review().plan)
                assertEquals(version,store.source(walk))
            } finally { guide.release() }
        }
    }

    @Test fun completedAndSkippedNarrationsReplayOfflineWithoutResettingAutomaticMemory() {
        val instrumentation=InstrumentationRegistry.getInstrumentation();val context=instrumentation.targetContext
        val name="player-replay-fixture.db";context.deleteDatabase(name)
        val store=TourStore(context,name);val session=store.session()
        val poi=Poi("wd:fixture","Тестовый объект",Position(55.75,37.62),"Факты. ".repeat(40),"https://example.org")
        assertTrue(store.reserve(session,poi));store.state(session,poi,NarrationState.SKIPPED)
        store.saveNarration(session,NarrationItem(poi.id,poi,"Сохранённый рассказ для явного повтора."))
        lateinit var guide: TourController;lateinit var audio: Audio;var created=false
        try {
            instrumentation.runOnMainSync {
                guide=TourController(context,store){events->Audio(events).also{audio=it}}
                created=true
                assertEquals(PlaybackPhase.STOPPED,guide.state.value.playback.phase)
                guide.automatic(true)
                guide.resume();assertEquals(PlaybackPhase.PLAYING,guide.state.value.playback.phase)
                guide.pause();guide.seekTo(3500);assertEquals(PlaybackPhase.PAUSED,guide.state.value.playback.phase)
                assertEquals(3500L,guide.state.value.playback.positionMs)
                assertTrue(guide.state.value.automatic)
                guide.openQuestion();guide.editQuestion("Тестовый вопрос");guide.cancelQuestion()
                assertTrue(guide.state.value.automatic)
                assertFalse(guide.state.value.questionOpen)
                assertEquals("",guide.state.value.questionDraft)
                assertEquals(PlaybackPhase.PAUSED,guide.state.value.playback.phase)
                guide.resume();audio.finish()
                assertTrue(guide.state.value.automatic)
                assertTrue(guide.state.value.playback.listened)
                assertEquals(PlaybackPhase.COMPLETED,guide.state.value.playback.phase)
                assertTrue(store.history(session).any{it.second=="SKIPPED"})
                assertFalse(store.reserve(session,poi))
                assertNull(GuidePolicy.candidate(poi.position,listOf(poi),guide.state.value.excluded))
                guide.resume();assertEquals(2,audio.plays)
                guide.stopPlayback();assertEquals(PlaybackPhase.STOPPED,guide.state.value.playback.phase)
                assertTrue(guide.state.value.automaticHeld)
                guide.automatic(false)
                assertTrue(poi.id in guide.state.value.listened)
                guide.playNarrationItem(NarrationItem("answer:fixture",poi.copy(title="Ответ гида"),"Ответ на вопрос.","FOLLOW_UP"))
                assertEquals("FOLLOW_UP",guide.state.value.selectedNarration?.kind)
                assertEquals("Ответ гида",guide.state.value.playback.title)
                audio.finish();assertFalse(store.reserve(session,poi))
                assertFalse(guide.state.value.automatic)
            }
        } finally { instrumentation.runOnMainSync{if(created)guide.release()};context.deleteDatabase(name) }
    }

    @Test fun preferencesAreRestoredPerAccount() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val prefs=context.getSharedPreferences("process-recreation-fixture",android.content.Context.MODE_PRIVATE)
        val dbName="preferences-recreation-fixture.db"
        context.deleteDatabase(dbName)
        try {
            val first=GuidePreferences(prefs)
            first.autoMetres = 35
            first.saveModel("account-a","model-a")
            first.saveModel("account-b","model-b")
            val restored=GuidePreferences(context.getSharedPreferences("process-recreation-fixture",android.content.Context.MODE_PRIVATE))
            assertEquals(35, restored.autoMetres)
            assertEquals("model-a",restored.model("account-a"))
            assertEquals("model-b",restored.model("account-b"))
            assertNull(restored.model("account-c"))

            instrumentation.runOnMainSync {
                val realPreferences=GuidePreferences(context.getSharedPreferences("guide-settings",android.content.Context.MODE_PRIVATE))
                val previous=realPreferences.detail
                try {
                    TourController(context,TourStore(context,dbName),::Audio).let { guide ->
                        guide.detail("Краткий")
                        guide.release()
                    }
                    TourController(context,TourStore(context,dbName),::Audio).let { recreated ->
                        assertEquals("Краткий",recreated.state.value.detail)
                        recreated.release()
                    }
                } finally { realPreferences.detail=previous }
            }
        } finally { prefs.edit().clear().commit();context.deleteDatabase(dbName) }
    }

    @Test fun changingLengthReplaysOnlyThatVersionWithoutChangingDefaultOrForgettingPlace() {
        val runner = InstrumentationRegistry.getInstrumentation()
        runner.runOnMainSync {
            val store = TourStore(runner.targetContext, "length-fixture.db")
            store.clear()
            val place = Poi("art:one", "Картина", Position(0.0, 0.0), "описание", "фото")
            val session = store.session()
            store.reserve(session, place)
            store.state(session, place, NarrationState.COMPLETED)
            store.saveNarration(session, NarrationItem(place.id, place, "До обновления", "MUSEUM"))
            for (length in StoryLengths.all) {
                store.saveNarration(session, NarrationItem(StoryLengths.id(place.id, length), place, length, "MUSEUM"))
            }
            lateinit var audio: Audio
            val guide = TourController(runner.targetContext, store) { Audio(it).also { a -> audio = a } }
            try {
                val default = guide.state.value.detail
                for (length in listOf("Краткий", "Подробный", "Обычный", "Краткий")) {
                    guide.narrate(place, length = length)
                    assertEquals(length, guide.state.value.text)
                    assertEquals(default, guide.state.value.detail)
                    audio.finish()
                    assertTrue(place.id in guide.state.value.excluded)
                }
                guide.narrate(place, manual = false)
                assertEquals(4, audio.plays)
                assertEquals(3, store.narrations(session).count { it.listened })
                assertEquals("До обновления", store.narration(session, place.id)?.text)
            } finally { guide.release() }
        }
    }
}
