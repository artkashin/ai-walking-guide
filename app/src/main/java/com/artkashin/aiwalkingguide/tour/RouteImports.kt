package com.artkashin.aiwalkingguide.tour

import android.database.sqlite.SQLiteDatabase
import com.artkashin.aiwalkingguide.routes.*

internal fun SQLiteDatabase.installRoutes() {
    execSQL("""CREATE TABLE IF NOT EXISTS imported_route(
        origin TEXT, external TEXT, revision INTEGER, digest TEXT, version TEXT UNIQUE,
        city TEXT, language TEXT, minutes INTEGER, distance INTEGER,
        PRIMARY KEY(origin,external,revision))""")
}

internal fun TourStore.importedSummaries(): Map<String, Summary> {
    val versions = versions().associateBy { it.id }
    return readableDatabase.rawQuery("SELECT * FROM imported_route", null).use { c ->
        buildMap {
            while (c.moveToNext()) {
                val plan = versions[c.getString(4)] ?: continue
                put(plan.id, Summary(c.getString(1), c.getInt(2), plan.name, c.getString(5),
                    c.getString(6), c.getInt(7).takeIf { it > 0 }, c.getInt(8).takeIf { it > 0 }, plan.stops.size))
            }
        }
    }
}

internal class RouteConflict : Exception()
internal fun TourStore.importRoute(route: WalkFile, copy: Boolean = false): ProgramVersion = writableDatabase.atomic {
    val info = route.info
    if (copy) return@atomic saveVersion(info.title,route.description,route.stops)
    val latest = rawQuery("""SELECT revision,digest,version FROM imported_route
        WHERE origin=? AND external=? ORDER BY revision DESC""", arrayOf(route.origin, info.id)).use { c ->
        var last: String? = null
        while (c.moveToNext()) {
            if (c.getInt(0) == info.revision) {
                if (c.getString(1) != route.hash) throw RouteConflict()
                return@atomic versions().single { it.id == c.getString(2) }
            }
            if (last == null) {
                if (c.getInt(0) > info.revision) throw RouteConflict()
                last = c.getString(2)
            }
        }
        last
    }
    if (latest != null) {
        val all = versions()
        val previous = all.single { it.id == latest }
        if (all.first { it.program == previous.program }.id != latest) throw RouteConflict()
    }
    val version = saveVersion(info.title,route.description,route.stops,latest)
    execSQL("INSERT INTO imported_route VALUES(?,?,?,?,?,?,?,?,?)", arrayOf(route.origin,info.id,info.revision,
        route.hash,version.id,info.city,info.language,info.minutes,info.distanceM))
    version
}
