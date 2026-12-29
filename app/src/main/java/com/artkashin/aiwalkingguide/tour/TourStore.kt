package com.artkashin.aiwalkingguide.tour

import com.artkashin.aiwalkingguide.DiscussionTurn
import com.google.gson.Gson
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.artkashin.aiwalkingguide.audio.NarrationItem
import com.artkashin.aiwalkingguide.voice.VoiceTurn

/** SQLite transactions keep reservations and alias resolution atomic across process restart. */
class TourStore(context: Context,name: String="tours.db") : SQLiteOpenHelper(context, name, null, 9) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE session(id TEXT PRIMARY KEY, active INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE memory(session TEXT NOT NULL, poi TEXT NOT NULL, state TEXT NOT NULL, title TEXT NOT NULL, PRIMARY KEY(session,poi))")
        db.execSQL("CREATE TABLE alias(name TEXT PRIMARY KEY, canonical TEXT NOT NULL)")
        db.execSQL("CREATE TABLE cache(poi TEXT PRIMARY KEY, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE goal(session TEXT NOT NULL, poi TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(session,poi))")
        createNarrations(db)
        createVoiceTurns(db)
        createLiveHistory(db)
        db.installPrograms()
        db.installTrack()
        db.installJournal()
        db.installRoutes()
    }
    private fun createNarrations(db: SQLiteDatabase) { db.execSQL("CREATE TABLE narration(session TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, listened INTEGER NOT NULL DEFAULT 0, touched INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(session,id))") }
    private fun createVoiceTurns(db: SQLiteDatabase){db.execSQL("CREATE TABLE voice_turns(session TEXT PRIMARY KEY,payload TEXT NOT NULL)")}
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) { if(old<2)createNarrations(db);if(old<3)createVoiceTurns(db);if(old<4)db.installPrograms();if(old<5)db.installJournal();if(old<6)db.installRoutes();if(old<7)db.installTrack();if(old<8)createLiveHistory(db)
        if(old<9) {
            // v8 copied rows when a Wikidata ID became known. Fold legacy copies once.
            val duplicates = db.rawQuery("""SELECT DISTINCT a.name,a.canonical FROM alias a
                JOIN memory m ON m.poi=a.name WHERE a.name<>a.canonical""",null).use { rows ->
                buildList { while(rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) }
            }
            duplicates.forEach { (oldId,id) -> moveMemory(db,oldId,id) }
        }
    }

    private fun moveMemory(db: SQLiteDatabase, oldId: String, id: String) {
        if(oldId == id) return
        // One row per walk. Keep terminal evidence ahead of provisional reservations.
        fun priority(state: String) = "CASE $state WHEN 'COMPLETED' THEN 5 WHEN 'SKIPPED' THEN 4 WHEN 'PLAYING' THEN 3 WHEN 'PAUSED' THEN 2 ELSE 1 END"
        db.execSQL("""INSERT OR REPLACE INTO memory(session,poi,state,title)
            SELECT src.session,?,src.state,src.title FROM memory src
            LEFT JOIN memory dst ON dst.session=src.session AND dst.poi=?
            WHERE src.poi=? AND (dst.poi IS NULL OR ${priority("src.state")} > ${priority("dst.state")})""",
            arrayOf(id,id,oldId))
        db.execSQL("DELETE FROM memory WHERE poi=?",arrayOf(oldId))
    }
    private fun createLiveHistory(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS live_history(id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
    }

    @Synchronized internal fun saveLive(turn: DiscussionTurn) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO live_history VALUES(?,?)",
            arrayOf(turn.id, Gson().toJson(turn)))
    }

    @Synchronized internal fun liveHistory() =
        readableDatabase.rawQuery("SELECT payload FROM live_history ORDER BY rowid DESC", null).use {
            val gson = Gson()
            buildList { while (it.moveToNext()) add(gson.fromJson(it.getString(0), DiscussionTurn::class.java)) }
        }

    @Synchronized internal fun clearLiveHistory() { writableDatabase.delete("live_history", null, null) }

    @Synchronized fun saveNarration(session: String,item: NarrationItem) {
        val payload=JSONObject().put("id",item.id).put("poi",item.poi?.let{JSONObject(encode(it))}?:JSONObject.NULL).put("text",item.text).put("kind",item.kind).put("title",item.title).toString()
        writableDatabase.execSQL("INSERT OR IGNORE INTO narration(session,id,payload,listened) VALUES(?,?,?,?)",arrayOf(session,item.id,payload,if(item.listened)1 else 0))
        writableDatabase.execSQL("UPDATE narration SET payload=?,touched=(SELECT COALESCE(MAX(touched),0)+1 FROM narration WHERE session=?) WHERE session=? AND id=?",arrayOf(payload,session,session,item.id))
    }
    private fun decodeNarration(payload: String,listened: Boolean): NarrationItem {
        val j=JSONObject(payload);val poi=j.optJSONObject("poi")?.let{decode(it.toString())};return NarrationItem(j.getString("id"),poi,j.getString("text"),j.optString("kind","POI"),listened,j.optString("title",poi?.title?:"Ответ гида"))
    }
    @Synchronized fun narration(session: String,id: String): NarrationItem? {
        val key=canonical(id)
        return readableDatabase.rawQuery("SELECT payload,listened FROM narration WHERE session=? AND (id=? OR id IN (SELECT name FROM alias WHERE canonical=?)) ORDER BY touched DESC,rowid DESC LIMIT 1",arrayOf(session,key,key)).use {
            if(it.moveToFirst())decodeNarration(it.getString(0),it.getInt(1)==1) else null
        }
    }
    @Synchronized fun narrations(session: String): List<NarrationItem> = readableDatabase.rawQuery("SELECT payload,listened FROM narration WHERE session=? ORDER BY touched DESC,rowid DESC",arrayOf(session)).use {
        buildList { while(it.moveToNext())add(decodeNarration(it.getString(0),it.getInt(1)==1)) }
    }
    @Synchronized fun lastNarration(session: String): NarrationItem? = readableDatabase.rawQuery("SELECT payload,listened FROM narration WHERE session=? ORDER BY touched DESC,rowid DESC LIMIT 1",arrayOf(session)).use {
        if(it.moveToFirst())decodeNarration(it.getString(0),it.getInt(1)==1) else null
    }
    @Synchronized fun markListened(session: String,id: String) { writableDatabase.execSQL("UPDATE narration SET listened=1,touched=(SELECT COALESCE(MAX(touched),0)+1 FROM narration WHERE session=?) WHERE session=? AND id=?",arrayOf(session,session,id)) }
    @Synchronized fun listened(session: String, stories: List<NarrationItem> = narrations(session)): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT poi FROM memory WHERE session=? AND state='COMPLETED'", arrayOf(session)).use {
            while (it.moveToNext()) add(canonical(it.getString(0)))
        }
        stories.filter { it.listened }.forEach {
            add(canonical(if (it.kind == "FOLLOW_UP") it.id else it.poi?.id ?: it.id))
        }
    }
    @Synchronized fun heardTopics(session: String): List<NarrationItem> = readableDatabase.rawQuery("SELECT payload,listened FROM narration WHERE session=? AND listened=1 ORDER BY touched DESC",arrayOf(session)).use {
        buildList { while(size<3 && it.moveToNext()){val item=decodeNarration(it.getString(0),true);if(item.kind=="POI")add(item)} }
    }
    @Synchronized fun voiceTurns(session: String): List<VoiceTurn> = readableDatabase.rawQuery("SELECT payload FROM voice_turns WHERE session=?",arrayOf(session)).use { cursor ->
        if(!cursor.moveToFirst())emptyList() else {
            val a=JSONArray(cursor.getString(0));(0 until a.length()).map{i->val j=a.getJSONObject(i);val id=j.getString("id");VoiceTurn(j.getString("question"),id,j.getString("answer"),narration(session,id)?.listened==true)}
        }
    }
    @Synchronized fun addVoiceTurn(session: String,turn: VoiceTurn) {
        val turns=(voiceTurns(session)+turn).takeLast(6)
        val payload=JSONArray(turns.map{JSONObject().put("question",it.question).put("answer",it.answer).put("id",it.answerId)}).toString()
        writableDatabase.execSQL("INSERT OR REPLACE INTO voice_turns VALUES(?,?)",arrayOf(session,payload))
    }
    @Synchronized fun session(): String {
        readableDatabase.rawQuery("SELECT id FROM session WHERE active=1 LIMIT 1", null).use { if(it.moveToFirst()) return it.getString(0) }
        return writableDatabase.atomic {
            val id=UUID.randomUUID().toString()
            execSQL("INSERT INTO session VALUES(?,1)",arrayOf(id))
            execSQL("INSERT INTO walk VALUES(?,NULL,'SUSPENDED',NULL)",arrayOf(id))
            id
        }
    }
    @Synchronized fun newSession(): String = beginWalk()
    internal fun canonical(id: String): String = readableDatabase.rawQuery("SELECT canonical FROM alias WHERE name=?", arrayOf(id)).use {
        if(it.moveToFirst()) it.getString(0) else id
    }
    @Synchronized fun resolve(poi: Poi): Poi {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val names = (poi.aliases + poi.id).flatMap { listOf(it, canonical(it)) }.toSet()
            // Wikidata is provider-independent; otherwise retain an existing canonical identity.
            val target = names.firstOrNull { it.startsWith("wd:") } ?: names.firstOrNull { it != poi.id && !it.startsWith("wiki:") } ?: canonical(poi.id)
            for(name in names) {
                moveMemory(db,name,target)
                db.execSQL("UPDATE alias SET canonical=? WHERE canonical=?", arrayOf(target,name))
                db.execSQL("INSERT OR REPLACE INTO alias VALUES(?,?)", arrayOf(name,target))
            }
            db.setTransactionSuccessful()
            return poi.copy(id=target, aliases=names)
        } finally { db.endTransaction() }
    }
    @Synchronized fun excluded(session: String): Set<String> = readableDatabase.rawQuery("SELECT poi FROM memory WHERE session=?", arrayOf(session)).use {
        buildSet { while(it.moveToNext()) add(it.getString(0)) }
    }
    @Synchronized fun history(session: String): List<Pair<String,String>> = readableDatabase.rawQuery("SELECT title,state FROM memory WHERE session=? ORDER BY rowid DESC", arrayOf(session)).use {
        buildList { while(it.moveToNext()) add(it.getString(0) to it.getString(1)) }
    }
    @Synchronized fun reserve(session: String, poi: Poi): Boolean {
        val c=canonical(poi.id)
        return writableDatabase.insertWithOnConflict("memory",null,ContentValues().apply {
            put("session",session);put("poi",c);put("state","RESERVED");put("title",poi.title)
        },SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }
    @Synchronized fun heardLive(session: String, poi: Poi): Boolean = writableDatabase.atomic {
        val place = resolve(poi)
        if (!reserve(session,place)) return@atomic false
        state(session,place,NarrationState.PLAYING)
        true
    }

    @Synchronized fun releaseReservation(session: String, poi: Poi) {
        writableDatabase.delete("memory", "session=? AND poi=? AND state='RESERVED'", arrayOf(session, canonical(poi.id)))
    }
    @Synchronized fun reserved(session: String, poi: Poi): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM memory WHERE session=? AND poi=? AND state='RESERVED'",
            arrayOf(session, canonical(poi.id))).use { it.moveToFirst() }

    @Synchronized fun state(session: String, poi: Poi, state: NarrationState) {
        writableDatabase.execSQL("UPDATE memory SET state=? WHERE session=? AND poi=? AND state NOT IN ('COMPLETED','SKIPPED')", arrayOf(state.name,session,canonical(poi.id)))
    }
    @Synchronized fun recover(session: String, interrupted: Poi? = null) {
        if(interrupted!=null) {
            // Preserve a suspended city story without restarting it or inventing a skip.
            writableDatabase.execSQL("""UPDATE memory SET state=CASE WHEN poi=? THEN 'PAUSED' ELSE 'SKIPPED' END
                WHERE session=? AND state NOT IN ('COMPLETED','SKIPPED')""",arrayOf(canonical(interrupted.id),session))
            return
        }
        // Interrupted narration is never automatically started again after a process death.
        writableDatabase.execSQL("UPDATE memory SET state='SKIPPED' WHERE session=? AND state NOT IN ('COMPLETED','SKIPPED')", arrayOf(session))
    }
    fun encode(p: Poi) = JSONObject().put("id",p.id).put("title",p.title).put("lat",p.position.lat).put("lon",p.position.lon)
        .put("extract",p.extract).put("source",p.source).put("note",p.note)
        .put("photos", JSONArray(p.photos.map { JSONObject().put("walk", it.walk).put("key", it.key) }))
        .put("aliases",JSONArray(p.aliases.toList())).toString()
    fun decode(s: String): Poi {
        val j=JSONObject(s);val a=j.optJSONArray("aliases")?:JSONArray()
        val photos = j.optJSONArray("photos") ?: JSONArray()
        return Poi(j.getString("id"),j.getString("title"),Position(j.getDouble("lat"),j.getDouble("lon")),j.getString("extract"),j.getString("source"),(0 until a.length()).map{a.getString(it)}.toSet(),j.optString("note"),
            List(photos.length()) { i -> photos.getJSONObject(i).let { LocalPhoto(it.getString("walk"), it.getString("key")) } })
    }
    @Synchronized fun cache(pois: List<Poi>) = writableDatabase.atomic {
        pois.forEach { writableDatabase.execSQL("INSERT OR REPLACE INTO cache VALUES(?,?)",arrayOf(it.id,encode(it))) }
        writableDatabase.execSQL("DELETE FROM cache WHERE rowid NOT IN (SELECT rowid FROM cache ORDER BY rowid DESC LIMIT 2000)")
    }
    @Synchronized fun cached(position: Position): List<Poi> = readableDatabase.rawQuery("SELECT payload FROM cache",null).use {
        buildList { while(it.moveToNext()) { val p=decode(it.getString(0));if(position.distance(p.position)<2000) add(p) } }
    }
    @Synchronized fun goals(session: String): List<Poi> = readableDatabase.rawQuery("SELECT payload FROM goal WHERE session=? ORDER BY rowid",arrayOf(session)).use {
        buildList { while(it.moveToNext()) add(decode(it.getString(0))) }
    }
    @Synchronized fun goal(session: String,p: Poi,add: Boolean) {
        if(add) writableDatabase.execSQL("INSERT OR REPLACE INTO goal VALUES(?,?,?)",arrayOf(session,p.id,encode(p)))
        else writableDatabase.execSQL("DELETE FROM goal WHERE session=? AND poi=?",arrayOf(session,p.id))
    }
    @Synchronized fun clear() { writableDatabase.beginTransaction();try {
        listOf("track","imported_route","journal","media","version","walk","visit","memory","alias","cache","goal","narration","voice_turns","live_history","session").forEach { writableDatabase.delete(it,null,null) }
        writableDatabase.setTransactionSuccessful()
    } finally { writableDatabase.endTransaction() } }
}
