package com.artkashin.aiwalkingguide

import android.app.Activity
import android.os.SystemClock
import com.artkashin.aiwalkingguide.m02s.WalkCamera
import kotlinx.coroutines.*
import org.json.JSONObject

/** Camera link lifetime is independent of every voice peer. */
internal class HubCamera(private val host: android.content.Context, private val scope: CoroutineScope,
    private val scene: () -> JSONObject, private val frame: (PlanTurns.Shot?) -> Unit) {
    private var device: LiveGlasses? = null
    private val link = HubLink()
    private var pending:CompletableDeferred<Boolean>?=null
    private var binding = false
    private var canShoot = false
    private var last: PlanTurns.Shot? = null
    private var reason = ""
    var label = "Нет связи"
        private set
    val ready get() = link.ready
    private fun now() = SystemClock.elapsedRealtime()
    fun fresh() = last?.takeIf { ready && canShoot && now()-it.takenAt in 0..12000L }

    fun forgetFrame() {
        if (last!=null) { last=null; frame(null) }
    }
    fun cancelShot() {
        val old=pending
        pending=null
        if(old?.isActive==true && ready) {
            // Invalidate even a JPEG already in flight before accepting a new request.
            link.reset()
            device?.close()
            device=null
        }
        old?.complete(false)
        forgetFrame()
    }
    suspend fun look(command:String):Boolean {
        if(!GuideSpeech.wantsPhoto(command) || !canShoot || !ready || pending!=null) return false
        val camera=device ?: return false
        forgetFrame()
        val result=CompletableDeferred<Boolean>()
        pending=result
        label="Снимаю по запросу…"
        return try {
            camera.start()
            withTimeoutOrNull(12000) { result.await() } ?: false
        } finally {
            if(pending===result) {
                if(result.isActive) cancelShot() else pending=null
                if(ready) label="Подключены · видео при старте прогулки"
            }
        }
    }
    fun stop(message: String) {
        cancelShot()
        label = message
        link.reset()
        binding=false
        device?.close()
        device=null
        forgetFrame()
    }
    fun tick(photo: Boolean, find: Boolean=false) {
        canShoot=photo
        if (fresh()==null) forgetFrame()
        if (find) stop("Выбор очков")
        if (!canShoot) cancelShot()
        if (ready) return
        if (link.busy) return
        if (!find && link.phase==HubLink.Phase.BLOCKED) return
        val id = link.start(now())
        if (id==null) {
            label="$reason · поиск через ${(link.next-now()+999)/1000} с"
            return
        }
        binding=find
        label=if (find) "Выберите M02S" else "Ищу мои очки"
        val next = LiveGlasses(scope,
            ready={
                if (link.connected(id,now())) {
                    binding=false
                    label="Подключены · видео при старте прогулки"
                }
            },
            canCapture={link.generation==id && ready},
            nearby=scene,
            deliver={jpeg,at,data ->
                if (link.generation==id && ready && canShoot && pending?.isActive==true && data!=null) {
                    last=PlanTurns.Shot(jpeg,at,data)
                    frame(last)
                    pending?.complete(true)
                }
            },
            error={cause ->
                val blocked = cause.contains("датчику") || binding
                if (link.lost(id,now(),!blocked)) {
                    device=null
                    reason=cause.take(85)
                    label=if (blocked) cause else "Нет связи · $reason"
                    cancelShot()
                }
            },compact=true)
        device=next
        if (find) next.bind(host as Activity) else next.watch(host)
    }
}
