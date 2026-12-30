package com.artkashin.aiwalkingguide

import android.app.Activity
import android.os.SystemClock
import com.artkashin.aiwalkingguide.m02s.WalkCamera
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject

/** Camera link lifetime is independent of every voice peer. */
internal class HubCamera(private val host: android.content.Context, private val scope: CoroutineScope,
    private val scene: () -> JSONObject, private val frame: (PlanTurns.Shot?) -> Unit) {
    private var device: LiveGlasses? = null
    private val link = HubLink()
    private var nextPhoto = 0L
    private var binding = false
    private var canShoot = false
    private var last: PlanTurns.Shot? = null
    private var reason = ""
    var label = "Нет связи"
        private set
    val ready get() = link.ready
    private fun now() = SystemClock.elapsedRealtime()
    fun fresh() = last?.takeIf { ready && canShoot && now()-it.takenAt in 0..12000L }

    private fun forgetFrame() {
        if (last!=null) { last=null; frame(null) }
    }
    fun stop(message: String) {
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
        if (ready) {
            if (photo && now() >= nextPhoto) {
                nextPhoto=now()+15000
                device?.start()
            }
            return
        }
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
                    label="Подключены"
                    nextPhoto=0
                }
            },
            canCapture={link.generation==id && ready},
            nearby=scene,
            deliver={jpeg,at,data ->
                if (link.generation==id && ready && canShoot && data!=null) {
                    last=PlanTurns.Shot(jpeg,at,data)
                    frame(last)
                }
            },
            error={cause ->
                val blocked = cause.contains("датчику") || binding
                if (link.lost(id,now(),!blocked)) {
                    device=null
                    reason=cause.take(85)
                    label=if (blocked) cause else "Нет связи · $reason"
                    forgetFrame()
                }
            },singleShot=true,compact=true)
        device=next
        if (find) next.bind(host as Activity) else next.watch(host)
    }
}
