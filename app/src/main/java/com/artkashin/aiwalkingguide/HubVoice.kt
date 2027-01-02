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
    private val tools: GuideTools, private val group: com.artkashin.aiwalkingguide.group.GroupHost,
    private val send: (String,JSONObject) -> Unit
) {
    private val tour=HubTour()
    private var storyPeer=-1
    private var heldLast=false
    private fun syncHold() {
        val hold=held()
        if(hold!=heldLast && ready) {
            post("hold",JSONObject().put("held",hold))
            heldLast=hold
        }
    }
    private var listener:Job?=null
    private var retryMic=0L
    private var listening=false
    private var prefixUntil=0L
    private var manualPause=false
    private var question=0
    private var answering=false
    private var deadline=0L
    val hasStory get()=tour.pending!=null
    private fun held()=manualPause || answering || now()<prefixUntil
    fun skipStory() {
        val req=tour.pending ?: return
        tour.skip(req.ticket,now(),surroundings.position(now()))
        manualPause=false
        prefixUntil=0
        send("discard",JSONObject())
        stop("Рассказ пропущен")
        tourStatus=tour.status
    }
    private val startedAt=SystemClock.elapsedRealtime()
    var tourStatus=""
        private set
    private val voice=preference
    private val link=HubLink()
    private val http=LiveSession.client()
    private var request: Call?=null
    private var work: Job?=null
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
    private val name="Realtime 2.1"
    private fun now()=SystemClock.elapsedRealtime()
    private val id get()=link.generation
    val ready get()=link.ready && usable
    private var images=false
    val canSee get()=ready && authorized() && images
    val streaming get()=ready
    var label="Ожидание"
        private set
    fun detail()=if(listening) notice else notice.ifEmpty { "Голосовое обращение недоступно" }
    private fun authorized(): Boolean {
        val s=guide.state.value
        return s.connected && s.planEnabled && !s.accountNeedsLogin && !s.replay && account==guide.account.accountVersion
    }
    private fun valid(ticket: Int)=ticket==id && link.busy && usable && authorized()
    private fun post(event: String,data: JSONObject=JSONObject())=send(event,data.put("id",id))

    fun freshConversation() {
        lastAnswer=""
        send("discard",JSONObject())
        stop("Начинаю новый разговор")
        camera.forgetFrame()
    }

    private fun closePeer() {
        group.attach(0)
        answering=false
        request?.cancel()
        request=null
        work?.cancel()
        work=null
        heldLast=false
        storyPeer=-1
        send("close",JSONObject())
    }
    fun stop(text: String) {
        if(link.busy) closePeer()
        link.reset()
        usable=false
        label=text
    }
    fun lost(ticket: Int, message: String, code: Int=0, permanent: Boolean=false) {
        val retry=!permanent && (code==0 || code==408 || code in 500..599)
        if (!link.lost(ticket,now(),retry)) return
        closePeer()
        reason=message.take(160)
        label=reason
    }

    fun tick(online: Boolean, mic: Boolean) {
        microphone(mic && voice!=GuideVoice.LOCAL)
        if(answering && now()>deadline) {
            stop("Не дождался ответа · продолжаю прогулку")
        }
        syncHold()
        if(streaming && (answering || hasStory)) post("pulse")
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
        val ticket=link.start(now())
        if(ticket==null) {
            label="$name · повтор через ${(link.next-now()+999)/1000} с · $reason"
            return
        }
        since=now()
        label="Подключаю $name"
        post("open")
    }
    private fun microphone(enabled:Boolean) {
        if(!enabled) {
            listener?.cancel()
            listener=null
            prefixUntil=0
            listening=false
            return
        }
        if(listener?.isActive==true || now()<retryMic) return
        listener=scope.launch {
            try {
                wake.monitor(ready={
                    listening=true
                    notice=""
                }, prefix={ heard ->
                    prefixUntil=if(heard && !answering) now()+21000 else 0
                    syncHold()
                }, deliver=::addressed)
            } catch(e:CancellationException) { throw e }
            catch(_:LinkageError) { notice="Недоступна русская модель"; retryMic=now()+60000 }
            catch(_:Exception) { notice="Проверяю микрофон"; retryMic=now()+5000 }
            finally {
                if(listener===coroutineContext[Job]) { listening=false; prefixUntil=0 }
            }
        }
    }

    fun suspendMic()=microphone(false)

    private fun addressed(body:String,pcm:ShortArray) {
        if(!listening) return
        prefixUntil=0
        when(GuideSpeech.intent(body)) {
            GuideSpeech.Intent.SKIP -> {
                skipStory()
                if(answering) stop("Ответ остановлен")
            }
            GuideSpeech.Intent.PAUSE -> manualPause=tour.pending!=null
            GuideSpeech.Intent.RESUME -> manualPause=false
            GuideSpeech.Intent.QUESTION -> {
                if(!ready || !authorized()) { notice="Нет связи для ответа"; return }
                if(answering) return
                val current=tour.pending?.story?.place
                val topic=current?.title.orEmpty().take(120)
                val facts=if(current==null || current.source.startsWith("guide-pack:")) ""
                    else current.extract.take(530)
                val turn=++question
                answering=true
                deadline=now()+90000
                notice=""
                label="$name · уточнение"
                syncHold()
                val bytes=java.nio.ByteBuffer.allocate(pcm.size*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(pcm)
                post("question",JSONObject().put("question",turn)
                    .put("topic",topic).put("facts",facts)
                    .put("pcm",java.util.Base64.getEncoder().encodeToString(bytes.array())))
            }
        }
        syncHold()
    }

    fun answerDone(peer:Int,turn:Int) {
        if(peer!=id || turn!=question || !answering) return
        answering=false
        syncHold()
        label="$name · скажите «Гид, …»"
    }

    fun storyDone(peer:Int,ticket:Int) {
        if(!valid(peer) || peer!=storyPeer || ticket!=tour.pending?.ticket) return
        tour.finish(ticket,now(),true,surroundings.position(now()))
        storyPeer=-1
        manualPause=false
        tourStatus=tour.status
    }

    fun guideTick(enabled:Boolean, hot:Boolean) {
        val time=now()
        val state=guide.state.value
        if(!enabled || hot || state.replay || state.questionBusy || state.voice.enabled || voice==GuideVoice.LOCAL) {
            tourStatus=if(!enabled || voice==GuideVoice.LOCAL) "Авторассказы выключены" else "Пауза"
            return
        }
        if(!ready || !authorized()) {
            tourStatus=if(hasStory) "Рассказ на паузе · жду Realtime" else "Жду Realtime"
            return
        }
        val current=tour.pending
        tourStatus=when {
            manualPause -> "На паузе · «Гид, продолжай»"
            answering && current!=null -> "Уточнение · затем продолжу рассказ"
            current!=null && held() -> "Слушаю уточнение"
            current!=null -> "Рассказ · ${current.story.place.title}"
            else -> tour.status
        }
        if(held() || time-startedAt<8000) return
        // Once reserved, the same card survives GPS changes, questions and reconnections.
        val req=current ?: tour.poll(surroundings.position(time),time,state.excluded,surroundings::stories) ?: run {
            tourStatus=tour.status
            return
        }
        if(storyPeer==id) return
        storyPeer=id
        post("arrive",JSONObject().put("ticket",req.ticket).put("place",req.story.card())
            .put("freshFrame",camera.fresh()!=null))
    }

    fun offer(ticket: Int, sdp: String) {
        if (!valid(ticket) || link.ready || work!=null || sdp.length>65536) return
        work=scope.launch {
            try {
                val access=guide.account.access()
                if(!valid(ticket)) return@launch
                val answer=run {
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
        group.attach(ticket)
        images=video
        label="$name · скажите «Гид, …»"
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
        val result=tools.call(tool,args)
        post("result",JSONObject().put("call",call).put("output",result))
    }
}
