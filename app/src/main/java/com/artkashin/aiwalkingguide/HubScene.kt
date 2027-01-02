package com.artkashin.aiwalkingguide

import android.content.Context
import android.os.SystemClock
import com.artkashin.aiwalkingguide.pack.walkPlace
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** Re-read the current fix on every request. Keep capture-time context separate from the current one. */
internal class HubScene(private val app: Context, private val guide: TourController, private val scope: CoroutineScope,
                        private val local: Boolean, private val map: Boolean, download:Boolean=true) {
    private var positions = HubPositions()
    private var lastUpdate=0L
    private var locating=false
    private var places = emptyList<Poi>()
    private var loaded: Position? = null
    private var loading: Job? = null
    private var layer: OsmPoints? = null
    private val areas=WalkMap(WalkMapCache(java.io.File(app.cacheDir,"walk-osm-v1")),scope,download) { revision++ }
    private var initialized=false
    private fun forFix(p:Position)=layer?.takeIf { it.covers(p) } ?: areas.layer(p)
    fun updateMap(online:Boolean) {
        if(!map || !initialized) return
        val time=now()
        val p=position(time) ?: return
        if(layer?.covers(p)!=true) areas.tick(p,online,time)
    }
    private var mapStatus = if (map) "Загрузка" else "Выключена"
    private var dbReady = false
    private var current = JSONObject()
    private var revision = 0
    private var stamp = -1L
    private var savedRevision = -1
    var gpsMessage = "Ищу позицию"
        private set
    private val tracker = PhoneLocation(app, { point ->
        lastUpdate=now()
        gpsMessage="Уточняю позицию · ±${kotlin.math.ceil(point.accuracy).toInt()} м"
        val accepted=positions.accept(point,lastUpdate)
        if (local && accepted && loading?.isActive != true && (loaded?.distance(point) ?: 1000.0)>180) {
            loading = scope.launch {
                val rows = withContext(Dispatchers.IO) { runCatching { guide.cachedLivePlaces(point) }.getOrNull() }
                places = rows.orEmpty()
                if (rows != null) loaded = point
                revision++
            }
        }
    }, { gpsMessage=it }, useFused=true)
    private fun now() = SystemClock.elapsedRealtime()

    fun start() {
        scope.launch {
            if (local) dbReady = withContext(Dispatchers.IO) { runCatching { guide.liveCatalogue(); true }.getOrDefault(false) }
            revision++
            if (map) {
                val layer = withContext(Dispatchers.IO) { runCatching {
                    app.assets.open("places/osm-odense.json").bufferedReader().use { OsmPoints.odense(it.readText()) }
                }.getOrNull() }
                this@HubScene.layer = layer
                initialized=true
                mapStatus = if (layer==null) "Нет карты" else "Готова"
                revision++
            }
        }
    }
    fun locate(enabled: Boolean) {
        if(!enabled) areas.stop()
        locating=enabled
        positions=HubPositions()
        lastUpdate=now()
        revision++
        gpsMessage=if (enabled) "Ищу позицию" else "Без GPS"
        if (enabled) tracker.start() else tracker.stop()
    }
    fun stop() { areas.stop(); runCatching { tracker.stop() }; locating=false; positions=HubPositions() }
    fun checkLocation() {
        if(locating && now()-lastUpdate>=20000) {
            lastUpdate=now()
            gpsMessage="Нет обновлений 20 с · повторяю поиск"
            tracker.start()
        }
    }

    fun position(now: Long) = positions.precise(now)
    fun stories(point: Position): List<HubStory> {
        val state = guide.state.value
        val entries = if (dbReady) guide.liveCatalogue() else emptyList()
        val extras = if (local) state.cards.mapNotNull { it.walkPlace() } + places else emptyList()
        return HubStory.near(point,entries,extras,forFix(point)?.sights(point).orEmpty())
    }

    fun snapshot(): JSONObject {
        val now = now()
        val p = position(now)
        val contextPoint=positions.context(now)
        val mark = p?.fixElapsedRealtimeMs ?: -1
        if (mark != stamp || savedRevision != revision) {
            stamp = mark
            savedRevision = revision
            val state = guide.state.value
            val value = if (p != null && dbReady) runCatching {
                LiveGuide.context(state.copy(position=p,active=true,gpsUncertain=false),guide.liveCatalogue(),
                    places+state.cards.mapNotNull { it.walkPlace() },"",true,now)
            }.getOrNull() else null
            val wanted = mutableSetOf<LiveToolCatalog.Tool>()
            if (value != null) wanted.add(LiveToolCatalog.Tool.LOCAL)
            if (map) wanted.add(LiveToolCatalog.Tool.OSM)
            val active=p?.let(::forFix)
            val label=if(initialized && p!=null && active==null) areas.status else mapStatus
            current = LiveToolCatalog(active).read(LiveToolCatalog.Input(p,value ?: JSONObject(),now),wanted)
                .put("database",dbReady && (p==null || value!=null)).put("map",label)
                .put("localEnabled",local)
        }
        // Detached value so that a later position cannot change a shutter's context.
        return JSONObject(current.toString()).put("gps",LiveGuide.position(true,contextPoint,if(p!=null) positions.previous else null,now))
    }
}


// A noisy network reading must not erase a fresh GPS fix or trigger a visit.
internal class HubPositions {
    private val fixes=WalkingFixes()
    private var precise:Position?=null
    private var approximate:Position?=null
    val previous get()=fixes.previous
    fun accept(point:Position,now:Long):Boolean {
        if(!point.isFresh(now) || point.accuracy !in 0.1f..50f) return false
        if(point.accuracy>25f) {
            approximate=point
            return false
        }
        val accepted=fixes.accept(point)?.position ?: return false
        precise=accepted
        approximate=null
        return true
    }
    fun precise(now:Long)=precise?.takeIf { it.isFresh(now) }
    fun context(now:Long)=precise(now) ?: approximate?.takeIf { it.isFresh(now) }
}