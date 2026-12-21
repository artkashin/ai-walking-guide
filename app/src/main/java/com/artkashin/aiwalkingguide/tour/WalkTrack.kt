package com.artkashin.aiwalkingguide.tour

import android.database.sqlite.SQLiteDatabase

internal const val FIX_TTL_MS = 12_000L

internal fun Position.isFresh(now: Long): Boolean =
    fixElapsedRealtimeMs?.let { now - it in 0L..FIX_TTL_MS } == true

internal fun GuideState.expirePosition(now: Long): GuideState =
    if (!active || replay || position == null || position.isFresh(now)) this
    else copy(position = null, previousFix = null, gpsUncertain = true, pois = emptyList(),
        readyAhead = emptySet(), queueSize = 0, busy = false)

internal fun needsNearbyRefresh(point: Position, origin: Position?, elapsed: Long): Boolean {
    if (origin == null || elapsed >= 120_000L) return true
    val moved = origin.distance(point)
    return moved >= 150 || (elapsed >= 20_000L && moved >= 45)
}

internal data class TrackPoint(val position: Position, val startsSegment: Boolean, val time: Long)

/** Use elapsed time for travel checks. Wall time is only for the journal. */
internal class WalkingFixes {
    private val recent = ArrayDeque<Position>()
    private var pending: Position? = null
    var previous: Position? = null
        private set

    private fun plausible(a: Position, b: Position): Boolean {
        val elapsed = b.fixElapsedRealtimeMs!! - a.fixElapsedRealtimeMs!!
        val noise = (a.accuracy + b.accuracy).coerceAtMost(15f)
        return elapsed > 0 && a.distance(b) <= elapsed * 0.003 + noise
    }

    fun accept(p: Position): TrackPoint? {
        val now = p.fixElapsedRealtimeMs ?: return null
        if (!p.accuracy.isFinite() || p.accuracy <= 0 || p.accuracy > 35) return null
        val last = recent.lastOrNull()
        if (last != null && now <= last.fixElapsedRealtimeMs!!) return null
        var restart = last == null
        if (last != null) {
            val gap = now - last.fixElapsedRealtimeMs!!
            if (gap > FIX_TTL_MS || recent.any { !plausible(it, p) }) {
                // A second consistent fix is needed before reanchoring after a signal loss.
                val candidate = pending
                pending = p
                if (candidate == null || now - candidate.fixElapsedRealtimeMs!! !in 2000..12000 ||
                    !plausible(candidate, p) || gap <= FIX_TTL_MS) return null
                restart = true
                recent.clear()
            }
        }
        pending = null
        previous = recent.lastOrNull { now - it.fixElapsedRealtimeMs!! in 2000..12000 }
        recent.addLast(p)
        while (recent.size > 12 || now - recent.first().fixElapsedRealtimeMs!! > 20000) recent.removeFirst()
        return TrackPoint(p, restart, System.currentTimeMillis())
    }
}

internal fun SQLiteDatabase.installTrack() {
    execSQL("CREATE TABLE track(session TEXT NOT NULL, lat REAL, lon REAL, accuracy REAL, recorded INTEGER, segment INTEGER)")
    execSQL("CREATE INDEX track_session ON track(session)")
}

internal fun TourStore.appendFix(id: String, point: TrackPoint) {
    val p = point.position
    writableDatabase.execSQL("INSERT INTO track VALUES(?,?,?,?,?,?)",
        arrayOf(id, p.lat, p.lon, p.accuracy, point.time, if (point.startsSegment) 1 else 0))
}

internal fun TourStore.track(id: String): List<TrackPoint> =
    readableDatabase.rawQuery("SELECT lat,lon,accuracy,recorded,segment FROM track WHERE session=? ORDER BY rowid", arrayOf(id)).use { c ->
        buildList {
            while (c.moveToNext()) add(TrackPoint(Position(c.getDouble(0), c.getDouble(1), c.getFloat(2)), c.getInt(4) == 1, c.getLong(3)))
        }
    }
