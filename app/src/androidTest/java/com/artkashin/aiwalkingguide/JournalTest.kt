package com.artkashin.aiwalkingguide

import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Test

class JournalTest {
    @Test fun odense() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        var db=TourStore(ctx,"journal-test.db")
        db.clear()
        val p=Poi("hall","Hall",Position(55.4,10.4),"","")
        val id=db.beginWalk(db.saveVersion("Odense","History",listOf(p)).id)
        val door=Observation(Evidence.DETAIL,"Door","User",p)
        val photo=Observation(Evidence.PHOTO,"Courtyard","Model",uncertain=true)
        db.record(id,door)
        db.record(id,door)
        db.record(id,door.copy(key="second",text="Carving"))
        db.record(id,photo,byteArrayOf(1))
        db.record(id,photo.copy(key="retained"),byteArrayOf(2),true)
        db.record(id,Observation(Evidence.DETOUR,"Coffee","User"))
        db.record(id,Observation(Evidence.SKIP,"Hall","Player",p))
        db.close()
        db=TourStore(ctx,"journal-test.db")
        assertEquals(6,db.journal(id).size)
        assertTrue(db.visits(id).isEmpty())
        assertNull(db.photo(id,photo.key))
        assertNotNull(db.photo(id,"retained"))
        db.updatePhotoDescription(id, photo.copy(key="retained",text="Giraffe",place=p))
        assertEquals("Giraffe",db.journal(id).single { it.key=="retained" }.text)
        assertArrayEquals(byteArrayOf(2),db.photo(id,"retained"))
        db.record(id,Observation(Evidence.CORRECTION,"Private gate","User",confirmed=true,related=photo.key))
        db.removeEvent(id,photo.key,"retained")
        assertTrue(db.journal(id).any { it.related=="retained" })
        db.removeEvent(id,"retained")
        assertNull(db.photo(id,"retained"))
        assertEquals(4,db.journal(id).size)
        db.close()
    }
}
