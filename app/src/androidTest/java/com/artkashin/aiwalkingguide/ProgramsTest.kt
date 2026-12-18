package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test
import com.artkashin.aiwalkingguide.routes.RouteFormat

class ProgramsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "programs-test.db"
    private val a = Poi("a","Hall",Position(55.0,10.0),"","")
    private val b = a.copy(id="b",position=Position(55.1,10.0))

    @Test fun atomicImportConflictsAndPinnedWalk() {
        context.deleteDatabase(name)
        val route = RouteFormat.read(context.assets.open("routes/paris.walk.json").use { it.readBytes() })
        val db = TourStore(context,name)
        try {
            val first = db.importRoute(route)
            val session = db.beginWalk(first.id)
            assertEquals(first.id,db.importRoute(route).id)
            val conflict = route.copy(hash="different")
            assertThrows(RouteConflict::class.java) { db.importRoute(conflict) }
            assertNotEquals(first.program,db.importRoute(conflict,true).program)
            val latest = db.importRoute(route.copy(info=route.info.copy(revision=2)))
            assertEquals(first.program,latest.program)
            assertEquals(first.id,db.source(session)?.id)
            assertEquals(3,db.versions().size)
            assertEquals(2,db.importedSummaries().size)
            db.clear()
            assertTrue(db.importedSummaries().isEmpty())
        } finally { db.close() }
    }

    @Test fun deviationRestartAndIndependentReplay() {
        context.deleteDatabase(name)
        var db = TourStore(context,name)
        val v1 = db.saveVersion("Odense","History",listOf(a,b))
        val first = db.beginWalk(v1.id)
        db.running(first,true)
        assertEquals(b,db.remaining(first,b.position).first())
        assertTrue(db.visits(first).isEmpty())
        db.running(first,false)
        db.close()
        db = TourStore(context,name)
        assertEquals(first,db.session())
        assertEquals(b,db.remaining(first,null).first())
        db.running(first,true)
        db.visit(first,b)
        assertEquals(listOf(a),db.goals(first))
        val second = db.beginWalk(v1.id)
        assertEquals(v1.stops,db.goals(second))
        val v2 = db.saveVersion("Odense","History",listOf(b),v1.id)
        assertEquals(v1.program,v2.program)
        assertThrows(IllegalStateException::class.java) { db.saveVersion("Conflict","",listOf(a),v1.id) }
        val fork=db.saveVersion("Separate","",listOf(a),v1.id,true)
        assertNotEquals(v1.program,fork.program)
        assertEquals(v1.id,fork.parent)
        assertEquals(v2,db.source(db.beginWalk(v2.id)))
        assertEquals(v1,db.source(first))
        assertEquals(v1,db.source(second))
        assertEquals(listOf(b),db.visits(first))
        assertNull(db.source(db.newSession()))
        db.close()
    }

    @Test fun migrateV3WithoutInventingPlan() {
        context.deleteDatabase(name)
        TourStore(context,name).let { db ->
            val id=db.session()
            db.goal(id,b,true)
            db.reserve(id,a)
            db.state(id,a,NarrationState.COMPLETED)
            listOf("track","journal","media","version","walk","visit").forEach { db.writableDatabase.execSQL("DROP TABLE $it") }
            db.writableDatabase.version=3
            db.close()
        }
        TourStore(context,name).let { db ->
            val id=db.session()
            assertNull(db.source(id))
            assertEquals(listOf(b),db.goals(id))
            assertFalse(db.reserve(id,db.resolve(a.copy(id="wd:1",aliases=setOf("a")))))
            db.close()
        }
    }

    @Test fun upgradeFromSixAndSaveDayWithoutLeakingTrackOrPhotoInExport() {
        context.deleteDatabase(name)
        var db = TourStore(context, name)
        val session = db.session()
        db.visit(session, a)
        db.writableDatabase.execSQL("DROP TABLE track")
        db.writableDatabase.version = 6
        db.close()
        db = TourStore(context, name)
        try {
            assertEquals(listOf(a), db.visits(session))
            db.appendFix(session, TrackPoint(a.position, true, 10))
            db.appendFix(session, TrackPoint(b.position, false, 20))
            assertEquals(listOf(10L,20L), db.track(session).map { it.time })
            assertTrue(db.track("other").isEmpty())
            val place = a.copy(photos = listOf(LocalPhoto(session, "private-photo")), note = "private-note")
            val plan = db.saveVersion("Walk", "", listOf(place))
            assertEquals(plan, db.versions().first())
            val exported = RouteFormat.export(plan, "Odense", plan.stops).decodeToString()
            assertFalse(exported.contains("private-"))
            assertFalse(exported.contains(session))
            db.clear()
            assertTrue(db.track(session).isEmpty())
        } finally { db.close() }
    }
}
