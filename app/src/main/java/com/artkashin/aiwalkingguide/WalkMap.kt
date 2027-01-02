package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.Position
import kotlinx.coroutines.*
import java.io.File

/** Private cache of public POIs. Keys contain only the same rounded centre sent to Overpass. */
internal class WalkMapCache(private val dir:File) {
    companion object {
        const val RADIUS=300
        const val MAX_BYTES=2_097_152L
        const val TTL=7*86400000L
    }
    fun read(at:Position,now:Long):OsmPoints? {
        val files=dir.listFiles().orEmpty().mapNotNull { f ->
            val parts=f.name.removeSuffix(".json").split('_')
            if(!f.name.endsWith(".json") || parts.size!=2) return@mapNotNull null
            if(now-f.lastModified() !in 0L..TTL || f.length() !in 1L..MAX_BYTES) {
                f.delete()
                return@mapNotNull null
            }
            val center=Position(parts[0].toDoubleOrNull() ?: return@mapNotNull null,
                parts[1].toDoubleOrNull() ?: return@mapNotNull null)
            if(at.distance(center)>RADIUS-90) return@mapNotNull null
            f to center
        }.sortedBy { at.distance(it.second) }
        for((file,center) in files) {
            try { return OsmPoints.overpass(file.readText(),center,RADIUS) }
            catch(_:Exception) { file.delete() }
        }
        return null
    }
    fun save(center:Position,raw:String) {
        dir.mkdirs()
        val tmp=File.createTempFile("area",".tmp",dir)
        try {
            tmp.writeText(raw)
            check(tmp.length() in 1L..MAX_BYTES)
            check(tmp.renameTo(File(dir,"${center.lat}_${center.lon}.json")))
        } finally { tmp.delete() }
        dir.listFiles().orEmpty().filter { it.extension=="json" }.sortedByDescending { it.lastModified() }
            .drop(16).forEach { it.delete() }
    }
}

/** Driven by the walk's existing tick, including after connectivity returns. */
internal class WalkMap(private val cache:WalkMapCache,private val scope:CoroutineScope,
                       private val download:Boolean,
                       private val http:okhttp3.Call.Factory=LiveSession.client(),
                       private val clock:()->Long={ android.os.SystemClock.elapsedRealtime() },
                       private val changed:()->Unit) {
    private var work:Job?=null
    private var fetch:LiveMapRequest?=null
    private var retryAt=0L
    private var delayMs=15000L
    private var miss:Position?=null
    private var extra:OsmPoints?=null
    var status="Проверяю карту"
        private set
    private fun status(text:String) {
        if(status!=text) { status=text; changed() }
    }
    fun layer(point:Position)=extra?.takeIf { it.covers(point) }
    fun stop() {
        fetch?.call?.cancel()
        fetch=null
        work?.cancel()
        work=null
    }
    fun tick(p:Position?,online:Boolean,now:Long) {
        if(p==null) return
        if(layer(p)!=null) { status("Карта района"); return }
        if(work?.isActive==true) return
        val checkDisk=miss?.distance(p)?.let { it>=40 } ?: true
        if(!checkDisk) {
            if(!download) return status("Автозагрузка выключена")
            if(!online) return status("Для загрузки района нужен интернет")
            if(now<retryAt) return status("Карта пока недоступна · повтор через ${(retryAt-now+999)/1000} с")
        }
        status(if(checkDisk) "Проверяю сохранённые места" else "Загружаю места рядом…")
        work=scope.launch {
            if(checkDisk) {
                val hit=withContext(Dispatchers.IO) {
                    runCatching { cache.read(p,System.currentTimeMillis()) }.getOrNull()
                }
                if(hit!=null) {
                    extra=hit
                    miss=null
                    changed()
                } else miss=p
                // Recheck the fix and connection on the next tick before sending anything.
                return@launch
            }
            val request=LiveMapRequest(http,p,WalkMapCache.RADIUS)
            fetch=request
            try {
                extra=withContext(Dispatchers.IO) {
                    val raw=request.read(WalkMapCache.MAX_BYTES)
                    val result=OsmPoints.overpass(raw,request.center,WalkMapCache.RADIUS)
                    ensureActive()
                    runCatching { cache.save(request.center,raw) }
                    result
                }
                miss=null
                retryAt=now+10000
                delayMs=15000
                changed()
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) {
                retryAt=clock()+delayMs
                delayMs=minOf(300000L,delayMs*2)
                status("Не удалось загрузить район · повторю автоматически")
            } finally { if(fetch===request) fetch=null }
        }
    }
}
