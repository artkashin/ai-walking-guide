package com.artkashin.aiwalkingguide

import android.content.Context
import android.os.SystemClock
import com.artkashin.aiwalkingguide.tour.TourController
import kotlinx.coroutines.*
import okhttp3.Call
import org.json.JSONObject

/** The walk owns the voice link. A new peer can recover context but never replays audio. */
internal class HubVoice(
    private val context: Context, private val scope: CoroutineScope, private val guide: TourController,
    preference: GuideVoice, private val camera: HubCamera, private val surroundings: HubScene,
    private val tools: GuideTools, private val send: (String,JSONObject) -> Unit
) {
    private val tour=HubTour()
    private var narration: Job?=null
    private var waitingForWake=false
    private var remoteTicket:Int?=null
    private var localTicket:Int?=null
    private val startedAt=SystemClock.elapsedRealtime()
    var tourStatus=""
        private set
    private val policy=VoicePolicy(preference)
    private val link=HubLink()
    private val http=LiveSession.client()
    private var request: Call?=null
    private var work: Job?=null
    private var turns: PlanTurns?=null
    private var account=-1L
    private var since=0L
    private var reason=""
    private var notice=""
    private var lastAnswer=""
    private var usable=false
    private var offlineSince=0L
    private var lastScene=0L
    private var lastState=""
    private val wake=LiveWake(context)
    private val voice get()=policy.selected
    private val name get()=when(voice) {
        GuideVoice.REALTIME -> "Realtime 2.1"
        GuideVoice.LIVE -> "GPT Live"
        GuideVoice.TURNS -> "ChatGPT"
        else -> "Локально"
    }
    private fun now()=SystemClock.elapsedRealtime()
    private val id get()=link.generation
    val ready get()=link.ready && usable
    private var images=false
    val canSee get()=ready && authorized() && (voice==GuideVoice.TURNS || images)
    val streaming get()=ready && voice!=GuideVoice.TURNS
    var label="Ожидание"
        private set
    fun detail()=notice
    private fun authorized(): Boolean {
        val s=guide.state.value
        return s.connected && s.planEnabled && !s.accountNeedsLogin && !s.replay && account==guide.account.accountVersion
    }
    private fun valid(ticket: Int)=ticket==id && link.busy && usable && authorized()
    private fun post(event: String,data: JSONObject=JSONObject())=send(event,data.put("id",id))

    private fun closePeer() {
        waitingForWake=false
        remoteTicket?.let { tour.finish(it,now(),false,null,"Восстанавливаю связь") }
        remoteTicket=null
        request?.cancel()
        request=null
        work?.cancel()
        work=null
        turns?.close()
        turns=null
        send("close",JSONObject())
    }
    fun stop(text: String) {
        if(link.busy) closePeer()
        link.reset()
        usable=false
        label=text
    }
    fun lost(ticket: Int, message: String, code: Int=0, permanent: Boolean=false) {
        val change=policy.rejectedIfCurrent(ticket,code)
        val retry=change || !permanent && (code==0 || code==408 || code in 500..599)
        if (!link.lost(ticket,now(),retry)) return
        closePeer()
        reason=message.take(160)
        if(change) notice="Смена режима · $reason"
        label=reason
    }

    private fun VoicePolicy.rejectedIfCurrent(ticket: Int,code: Int) =
        ticket==id && link.busy && rejected(code)

    fun tick(online: Boolean, mic: Boolean) {
        if(narration?.isActive==true && !link.busy) return
        if (voice==GuideVoice.LOCAL) return stop("Только карта и база")
        if (account!=guide.account.accountVersion) {
            stop("Проверяю вход")
            lastAnswer=""
            account=guide.account.accountVersion
        }
        if(!authorized()) return stop("Нужен вход и разрешение подписки")
        if(link.phase==HubLink.Phase.BLOCKED) return
        if(!mic) return stop("Нет доступа к микрофону")
        if(!online) {
            if(offlineSince==0L) offlineSince=now()
            if(now()-offlineSince>=3000 || !link.ready) stop("Ожидаю интернет")
            return
        }
        offlineSince=0L
        usable=true
        if(link.ready) {
            if(streaming) publish(false)
            return
        }
        if(link.busy) {
            if(now()-since>42000) lost(id,"Истекло время подключения")
            return
        }
        if(link.phase==HubLink.Phase.BLOCKED) return
        if(voice==GuideVoice.TURNS && LiveWeb.planProblem(guide.state.value)!=null) {
            label="Выберите модель ChatGPT в настройках"
            return
        }
        val ticket=link.start(now())
        if(ticket==null) {
            label="$name · повтор через ${(link.next-now()+999)/1000} с · $reason"
            return
        }
        since=now()
        label="Подключаю $name"
        if(voice==GuideVoice.TURNS) startTurns(ticket)
        else post("open",JSONObject().put("live",voice==GuideVoice.LIVE))
    }
    private fun startTurns(ticket: Int) {
        val model=guide.state.value.model
        val session=PlanTurns(scope,guide,model,http,
            allowed={valid(ticket) && guide.state.value.model==model},listen=wake::question,take=null,
            update={state,done,_,answer,_ ->
                label=state
                if(answer.isNotEmpty()) post("reply",JSONObject().put("text",answer))
                if(done && valid(ticket)) listen(ticket)
            },surroundings=camera::fresh,context=surroundings::snapshot)
        turns=session
        link.connected(ticket,now())
        listen(ticket)
    }
    private fun listen(ticket: Int) {
        work=scope.launch {
            try {
                delay(400)
                wake.listen { if(valid(ticket)) {
                    waitingForWake=true
                    label="ChatGPT · скажите «Окей, Лайв»"
                } }
                waitingForWake=false
                if(valid(ticket)) turns?.ask(true)
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { lost(ticket,"Распознавание голоса недоступно") }
            catch(_:LinkageError) { lost(ticket,"Нет голосовой модели",permanent=true) }
        }
    }

    fun guideTick(enabled:Boolean, hot:Boolean) {
        val time=now()
        val state=guide.state.value
        val fix=surroundings.position(time)
        val paused=!enabled || hot || state.replay || state.questionBusy || state.voice.enabled ||
            voice==GuideVoice.LOCAL
        val pending=tour.pending
        if(pending!=null && (paused || !tour.near(fix,time) || time-pending.started>20000)) {
            if(remoteTicket!=null) post("withdraw",JSONObject().put("ticket",pending.ticket))
            remoteTicket=null
            tour.finish(pending.ticket,time,false,null,"Проверяю место заново")
            narration?.cancel()
        }
        if(paused) {
            narration?.cancel()
            tourStatus=if(!enabled || voice==GuideVoice.LOCAL) "Авторассказы выключены" else "Пауза"
            return
        }
        tourStatus=tour.status
        remoteTicket?.let { post("storyPulse",JSONObject().put("ticket",it)) }
        if(narration?.isActive==true || tour.pending!=null) return
        if(!streaming && (link.busy && !waitingForWake || time-startedAt<8000)) return
        val request=tour.poll(fix,time,state.excluded,surroundings::stories) ?: run {
            tourStatus=tour.status
            return
        }
        tourStatus=tour.status
        if(streaming) {
            remoteTicket=request.ticket
            post("arrive",JSONObject().put("ticket",request.ticket).put("place",request.story.card())
                .put("freshFrame",camera.fresh()!=null))
        } else playLocal(request)
    }

    fun storyResult(peer:Int,ticket:Int,result:String) {
        if(id!=peer || !streaming) return
        if(result=="interrupt" && localTicket==ticket) {
            narration?.cancel()
            return
        }
        if(remoteTicket!=ticket) return
        val req=tour.pending?.takeIf { it.ticket==ticket } ?: return
        val time=now()
        val fix=surroundings.position(time)
        remoteTicket=null
        if(result=="silent" && tour.near(fix,time)) {
            playLocal(req)
        } else tour.finish(ticket,time,result=="heard",fix)
    }

    private fun playLocal(request:HubTour.Request) {
        val ticket=request.ticket
        val peer=id
        val waiting=waitingForWake
        val listener=if(waiting) work else null
        waitingForWake=false
        localTicket=ticket
        val text=request.story.spoken()
        narration=scope.launch {
            var started=false
            try {
                listener?.cancelAndJoin()
                val files=guide.preparePlanSpeech(text)
                ensureActive()
                for(file in files) {
                    ensureActive()
                    if(!started && !tour.near(surroundings.position(now()),now())) break
                    val player=android.media.MediaPlayer()
                    try {
                        val done=CompletableDeferred<Unit>()
                        player.setDataSource(file.absolutePath)
                        player.setOnErrorListener { _,_,_ -> done.completeExceptionally(IllegalStateException()); true }
                        player.setOnPreparedListener {
                            if(!isActive || !started && !tour.near(surroundings.position(now()),now())) {
                                done.complete(Unit)
                            } else try {
                                player.start()
                                if(!started) {
                                    started=true
                                    tour.finish(ticket,now(),true,surroundings.position(now()))
                                    post("reply",JSONObject().put("text",text))
                                    if(streaming) post("memory",JSONObject().put("text",text))
                                }
                            } catch(e:Exception) { done.completeExceptionally(e) }
                        }
                        player.setOnCompletionListener { done.complete(Unit) }
                        player.prepareAsync()
                        done.await()
                    } finally { player.release() }
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { notice="Не удалось озвучить карточку на телефоне" }
            catch(_:LinkageError) { notice="Недоступен голос телефона" }
            finally {
                localTicket=null
                if(!started) tour.finish(ticket,now(),false,null,"Повторю после уточнения позиции")
                if(waiting && valid(peer) && scope.isActive) listen(peer)
                if(peer==id && streaming) post("localEnd",JSONObject().put("ticket",ticket))
            }
        }
    }

    fun offer(ticket: Int, sdp: String) {
        if (!valid(ticket) || link.ready || work!=null || sdp.length>65536) return
        work=scope.launch {
            try {
                val access=guide.account.access()
                if(!valid(ticket)) return@launch
                val answer=if(voice==GuideVoice.LIVE) {
                    val call=LiveSession.create(http,access,sdp,context=surroundings.snapshot().toString(),catalog=true,plan=true,hub=true)
                    request=call
                    withContext(Dispatchers.IO) { LiveSession.exchange(call,plan=true) }
                } else {
                    val mint=RealtimeSession.mint(http,access,false,guide.account.preferenceIdentity(),hub=true)
                    request=mint
                    val call=withContext(Dispatchers.IO) { RealtimeSession.negotiate(http,mint,sdp) }
                    if(!valid(ticket)) return@launch
                    request=call
                    withContext(Dispatchers.IO) { RealtimeSession.answer(call) }
                }
                if(valid(ticket)) post("answer",JSONObject().put("sdp",answer))
            } catch (e:CancellationException) { throw e }
            catch(e:LiveFailure) { lost(ticket,e.message.orEmpty(),e.httpCode,e.httpCode==0 && !e.retryable) }
            catch(_:java.io.IOException) { lost(ticket,"Сеть недоступна") }
            catch(_:Exception) { lost(ticket,"Проверьте вход ChatGPT",permanent=true) }
            finally { if(ticket==id) request=null }
        }
    }
    fun connected(ticket: Int, video: Boolean) {
        if(!valid(ticket) || !link.connected(ticket,now())) return
        images=video
        label="$name · слушаю"
        publish(true)
        if(lastAnswer.isNotBlank()) post("memory",JSONObject().put("text",lastAnswer))
    }
    fun remember(ticket: Int,text: String) {
        if(valid(ticket) && link.ready) lastAnswer=text.takeLast(800)
    }
    private fun publish(force: Boolean) {
        val available=tools.functions(force)
        if(available!=null) post("tools",JSONObject().put("list",available))
        val data=surroundings.snapshot()
        val key=listOf(data.has("gps"),data.optJSONObject("local")?.optString("title"),
            data.optJSONObject("osm")?.optString("status"),camera.ready).joinToString()
        if(force || lastState!=key || now()-lastScene>=15000) {
            lastScene=now()
            lastState=key
            post("position",data.put("camera",camera.ready))
        }
    }
    fun shot(value: PlanTurns.Shot?) {
        if(!streaming || !authorized()) return
        if(value==null) post("clear") else {
            publish(false)
            post("frame",JSONObject().put("jpeg",value.jpeg).put("scene",value.scene)
                .put("age",now()-value.takenAt))
        }
    }
    fun invoke(ticket: Int, call: String, tool: String, args: String) {
        if(!valid(ticket) || !streaming || !call.matches(Regex("[A-Za-z0-9_-]{1,160}"))) return
        val result=if (voice==GuideVoice.LIVE && tool=="delegate") {
            val available=tools.call("guide_status").getJSONArray("available")
            val data=JSONObject()
            for(i in 0 until available.length()) {
                val key=available.getString(i)
                data.put(key,tools.call(key).apply { remove("jpeg") })
            }
            data
        } else tools.call(tool,args)
        post("result",JSONObject().put("call",call).put("output",result))
    }
}
