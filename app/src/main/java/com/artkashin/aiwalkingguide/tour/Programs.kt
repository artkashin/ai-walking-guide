package com.artkashin.aiwalkingguide.tour

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.util.UUID

data class ProgramVersion(val id: String, val program: String, val number: Int,
    val parent: String?, val name: String, val theme: String, val stops: List<Poi>)

internal fun SQLiteDatabase.installPrograms() {
    execSQL("""CREATE TABLE version(id TEXT PRIMARY KEY, program TEXT NOT NULL, revision INTEGER NOT NULL,
        parent TEXT, name TEXT NOT NULL, theme TEXT NOT NULL, stops TEXT NOT NULL, UNIQUE(program,revision))""")
    execSQL("CREATE TABLE walk(session TEXT PRIMARY KEY, version TEXT, phase TEXT NOT NULL, target TEXT)")
    execSQL("INSERT INTO walk SELECT id,NULL,CASE active WHEN 1 THEN 'SUSPENDED' ELSE 'FINISHED' END,NULL FROM session")
    execSQL("CREATE TABLE visit(session TEXT NOT NULL, poi TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(session,poi))")
}

internal fun <T> SQLiteDatabase.atomic(action: SQLiteDatabase.()->T): T {
    beginTransaction()
    try {
        val result = action()
        setTransactionSuccessful()
        return result
    } finally { endTransaction() }
}

fun TourStore.versions(): List<ProgramVersion> =
    readableDatabase.rawQuery("SELECT * FROM version ORDER BY rowid DESC",null).use { c ->
        buildList {
            while(c.moveToNext()) {
                val stops = JSONArray(c.getString(6))
                add(ProgramVersion(c.getString(0), c.getString(1), c.getInt(2), c.getString(3),
                    c.getString(4), c.getString(5), List(stops.length()){decode(stops.getString(it))}))
            }
        }
    }

fun TourStore.saveVersion(name: String, theme: String, stops: List<Poi>, parent: String? = null,
                          branch: Boolean = false): ProgramVersion = writableDatabase.atomic {
    require(name.isNotBlank() && stops.isNotEmpty())
    require(stops.distinctBy { canonical(it.id) }.size == stops.size)
    val all = versions()
    val base = parent?.let { key -> all.single { it.id == key } }
    val continuing = base != null && !branch
    if(continuing) check(all.first { it.program == base!!.program }.id == parent) { "Stale version" }
    val program = if(continuing) base!!.program else UUID.randomUUID().toString()
    val number = if(continuing) base!!.number+1 else 1
    val id = UUID.randomUUID().toString()
    execSQL("INSERT INTO version VALUES(?,?,?,?,?,?,?)",arrayOf(id,program,number,parent,name,theme,JSONArray(stops.map(::encode)).toString()))
    ProgramVersion(id,program,number,parent,name,theme,stops.toList())
}

fun TourStore.source(session: String): ProgramVersion? =
    readableDatabase.rawQuery("SELECT version FROM walk WHERE session=?",arrayOf(session)).use { c ->
        if(c.moveToFirst() && !c.isNull(0)) versions().single { it.id==c.getString(0) } else null
    }

fun TourStore.beginWalk(version: String? = null): String = writableDatabase.atomic {
    val plan = version?.let { key -> versions().single { it.id==key } }
    execSQL("UPDATE walk SET phase='FINISHED' WHERE session IN (SELECT id FROM session WHERE active=1)")
    execSQL("UPDATE session SET active=0 WHERE active=1")
    val id = session()
    execSQL("UPDATE walk SET version=? WHERE session=?",arrayOf(version,id))
    plan?.stops?.forEach { goal(id,it,true) }
    id
}

fun TourStore.running(id: String, enabled: Boolean) {
    writableDatabase.execSQL("UPDATE walk SET phase=? WHERE session=? AND phase!='FINISHED'",
        arrayOf(if(enabled) "RUNNING" else "SUSPENDED",id))
}

fun TourStore.remaining(id: String, position: Position?): List<Poi> {
    val left = goals(id)
    val target = readableDatabase.rawQuery("SELECT target FROM walk WHERE session=?",arrayOf(id)).use {
        if(it.moveToFirst()) it.getString(0) else null
    }
    val ordered = if(position == null) left.sortedByDescending { it.id == target }
        else GuidePolicy.route(position,left,emptySet())
    if(ordered.firstOrNull()?.id != target) writableDatabase.execSQL(
        "UPDATE walk SET target=? WHERE session=?",arrayOf(ordered.firstOrNull()?.id,id))
    return ordered
}

fun TourStore.visit(id: String, place: Poi) = writableDatabase.atomic {
    check(id == session())
    val key = canonical(place.id)
    if(visits(id).none { canonical(it.id)==key })
        execSQL("INSERT INTO visit VALUES(?,?,?)",arrayOf(id,key,encode(place)))
    record(id,Observation(Evidence.VISIT,place.title,"User",place,confirmed=true,key="visit:$key"))
    goals(id).filter { canonical(it.id)==key }.forEach { goal(id,it,false) }
}

fun TourStore.visits(id: String): List<Poi> =
    readableDatabase.rawQuery("SELECT payload FROM visit WHERE session=? ORDER BY rowid",arrayOf(id)).use {
        buildList { while(it.moveToNext()) add(decode(it.getString(0))) }
    }
