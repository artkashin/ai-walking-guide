package com.artkashin.aiwalkingguide.tour

import android.database.sqlite.SQLiteDatabase
import java.util.UUID

enum class Evidence { VISIT, DETOUR, REQUEST, QUESTION, HEARD, SKIP, PHOTO, DETAIL, PROPOSAL, CORRECTION }
data class Observation(
    val kind: Evidence, val text: String, val source: String,
    val place: Poi? = null, val uncertain: Boolean = false, val confirmed: Boolean = false,
    val key: String = UUID.randomUUID().toString(), val time: Long = System.currentTimeMillis(),
    val related: String? = null, val hasMedia: Boolean = false
)

internal fun SQLiteDatabase.installJournal() {
    execSQL("""CREATE TABLE journal(session TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL,
        description TEXT NOT NULL, source TEXT NOT NULL, place TEXT, uncertain INTEGER, confirmed INTEGER,
        recorded INTEGER NOT NULL, related TEXT, PRIMARY KEY(session,id))""")
    execSQL("CREATE TABLE media(session TEXT NOT NULL,id TEXT NOT NULL,jpeg BLOB NOT NULL,PRIMARY KEY(session,id))")
}

fun TourStore.record(walk: String, event: Observation, sanitizedJpeg: ByteArray? = null,
                     retainPhoto: Boolean = false) = writableDatabase.atomic {
    if(event.related!=null) require(journal(walk).any { it.key==event.related })
    execSQL("INSERT OR IGNORE INTO journal VALUES(?,?,?,?,?,?,?,?,?,?)",arrayOf(walk,event.key,
        event.kind.name,event.text,event.source,event.place?.let(::encode),if(event.uncertain)1 else 0,
        if(event.confirmed)1 else 0,event.time,event.related))
    if(retainPhoto && sanitizedJpeg!=null && event.kind==Evidence.PHOTO &&
        rawQuery("SELECT changes()",null).use { it.moveToFirst() && it.getInt(0)==1 })
        execSQL("INSERT INTO media VALUES(?,?,?)",arrayOf(walk,event.key,sanitizedJpeg))
}

fun TourStore.photo(walk: String, key: String): ByteArray? =
    readableDatabase.rawQuery("SELECT jpeg FROM media WHERE session=? AND id=?",arrayOf(walk,key)).use {
        if(it.moveToFirst())it.getBlob(0) else null
    }

fun TourStore.journal(walk: String): List<Observation> =
    readableDatabase.rawQuery("""SELECT j.*,m.id FROM journal j LEFT JOIN media m
        ON j.session=m.session AND j.id=m.id WHERE j.session=? ORDER BY j.recorded,j.rowid""",arrayOf(walk)).use { c ->
        buildList {
            while(c.moveToNext()) add(Observation(Evidence.valueOf(c.getString(2)),c.getString(3),
                c.getString(4),c.getString(5)?.let(::decode),c.getInt(6)==1,c.getInt(7)==1,
                c.getString(1),c.getLong(8),c.getString(9),!c.isNull(10)))
        }
    }

fun TourStore.removeEvent(walk: String, key: String, mergeInto: String? = null) = writableDatabase.atomic {
    val events = journal(walk)
    val item = events.find { it.key==key } ?: return@atomic
    val keys = mutableSetOf(key)
    while(keys.addAll(events.filter { it.related in keys }.map { it.key })) Unit
    if(mergeInto!=null) {
        require(mergeInto !in keys && events.any { it.key==mergeInto && it.kind==item.kind })
        execSQL("UPDATE journal SET related=? WHERE session=? AND related=?",arrayOf(mergeInto,walk,key))
        keys.retainAll(setOf(key))
    }
    for(id in keys) {
        delete("media","session=? AND id=?",arrayOf(walk,id))
        delete("journal","session=? AND id=?",arrayOf(walk,id))
    }
    if(item.kind==Evidence.VISIT && item.place!=null)
        delete("visit","session=? AND payload=?",arrayOf(walk,encode(item.place)))
}

data class WalkReview(val id: String, val plan: ProgramVersion?, val actual: List<Poi>, val events: List<Observation>)
fun TourStore.review(id: String) = WalkReview(id,source(id),visits(id),journal(id))

internal fun TourStore.updatePhotoDescription(walk: String, event: Observation) {
    require(event.kind == Evidence.PHOTO)
    val fields = android.content.ContentValues().apply {
        put("description", event.text)
        put("source", event.source)
        put("place", event.place?.let(::encode))
        put("uncertain", if (event.uncertain) 1 else 0)
    }
    val count = writableDatabase.update("journal", fields, "session=? AND id=? AND kind='PHOTO'", arrayOf(walk, event.key))
    if (count != 1) throw android.database.SQLException("Missing photo")
}
