package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.auth.SecureAccount
import com.artkashin.aiwalkingguide.tour.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections

class TourStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun poi(id: String)=Poi(id,id,Position(55.75,37.62),"description","https://example.org")
    @Test fun terminalsPersistRecoverAndMergeAcrossProviderAliases() {
        var store=TourStore(context);store.clear();val session=store.session()
        val p=poi("wiki:ru:123")
        assertTrue(store.reserve(session,p));store.state(session,p,NarrationState.COMPLETED)
        store.close();store=TourStore(context)
        assertFalse(store.reserve(session,p))
        val canonical=store.resolve(p.copy(id="wd:Q123",aliases=setOf(p.id)))
        assertTrue(canonical.id in store.excluded(session));assertFalse(store.reserve(session,canonical))
        val interrupted=poi("interrupted");assertTrue(store.reserve(session,interrupted));store.recover(session)
        assertTrue(store.history(session).any{it.first==interrupted.title && it.second=="SKIPPED"})
        assertFalse(store.reserve(session,interrupted))
        store.state(session,canonical,NarrationState.PLAYING)
        assertTrue(store.history(session).any{it.second=="COMPLETED"})
        assertTrue(store.reserve(store.newSession(),canonical));store.clear();store.close()
    }
    @Test fun localLiveHistorySurvivesReopeningAndCanBeClearedIndependently() {
        val name = "live-history-test.db"
        fun reopen(test: (TourStore) -> Unit) {
            val store = TourStore(context,name)
            try { test(store) } finally { store.close() }
        }
        val turn = DiscussionTurn("a",1,LiveTopic("Coworking Plus"),"Вопрос","Текст".repeat(900),
            "Факт",setOf("https://example.org"))
        reopen { store ->
            store.clear()
            store.writableDatabase.execSQL("DROP TABLE live_history")
            store.writableDatabase.version = 7
        }
        reopen { store ->
            assertTrue(store.liveHistory().isEmpty())
            store.saveLive(turn)
        }
        reopen { store ->
            assertEquals(turn,store.liveHistory().single())
            val session = store.session()
            store.clearLiveHistory()
            assertTrue(store.liveHistory().isEmpty())
            assertEquals(session,store.session())
            store.saveLive(turn)
            store.clear()
            assertTrue(store.liveHistory().isEmpty())
        }
        context.deleteDatabase(name)
    }

    @Test fun releaseAfterRekeyDoesNotResurrectOldReservation() {
        TourStore(context,"alias-release.db").use { db ->
            db.clear()
            val walk = db.session()
            val original = db.resolve(poi("wiki:da:123"))
            assertTrue(db.reserve(walk,original))
            val canonical=db.resolve(original.copy(id="wd:Q456",aliases=setOf(original.id)))
            db.releaseReservation(walk,original)
            val again=db.resolve(canonical)
            assertTrue(db.excluded(walk).isEmpty())
            assertTrue(db.heardLive(walk,again))
            db.state(walk,again,NarrationState.COMPLETED)
            assertFalse(db.reserve(walk,original))
            assertEquals(listOf("COMPLETED"),db.history(walk).map { it.second })
        }
    }

    @Test fun legacyDuplicatesRetainTerminalEvidenceAndRemainWalkScoped() {
        val name = "alias-legacy.db"
        context.deleteDatabase(name)
        TourStore(context,name).use { store ->
            val db=store.writableDatabase
            db.execSQL("INSERT INTO alias VALUES('a','c')")
            for((walk,alias,target) in listOf(Triple("w1","COMPLETED","RESERVED"),Triple("w2","RESERVED","SKIPPED"))) {
                db.execSQL("INSERT INTO memory VALUES(?,'a',?,'title')",arrayOf(walk,alias))
                db.execSQL("INSERT INTO memory VALUES(?,'c',?,'title')",arrayOf(walk,target))
            }
            db.version=8
        }
        TourStore(context,name).use { db ->
            assertEquals(listOf("COMPLETED"),db.history("w1").map { it.second })
            assertEquals(listOf("SKIPPED"),db.history("w2").map { it.second })
            assertEquals(setOf("c"),db.excluded("w1"))
        }
        context.deleteDatabase(name)
    }

    @Test fun concurrentReservationsSelectOneNarration() {
        val store=TourStore(context);store.clear();val session=store.session()
        val results=Collections.synchronizedList(mutableListOf<Boolean>())
        val threads=(1..12).map{Thread{results.add(store.reserve(session,poi("one")))}}
        threads.forEach{it.start()};threads.forEach{it.join()}
        assertEquals(1,results.count{it});store.clear();store.close()
    }
    @Test fun credentialRoundTripUsesEncryptedNoBackupStorage() {
        val store=SecureAccount(context);store.clear();store.save(JSONObject().put("access_token","synthetic-test-only"))
        assertEquals("synthetic-test-only",store.load()?.getString("access_token"))
        val file=java.io.File(context.noBackupFilesDir,"chatgpt.enc")
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("synthetic-test-only"))
        store.clear();assertNull(store.load())
    }
}
