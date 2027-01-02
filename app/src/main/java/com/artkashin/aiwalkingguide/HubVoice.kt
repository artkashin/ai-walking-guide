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
    private val signal: () -> Unit,
    private val send: (String,JSONObject) -> Unit,
    private val groupRequested:Boolean, private val videoRequested:Boolean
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
    private var acknowledging=false
    // Keep at most one independently addressed question until the short reply drains.
    private var afterAck:Pair<String,ShortArray>?=null
    private var micLevel=""
    private var quietSince=0L
    private var rejectedUntil=0L
    fun inputStatus()=if(listening) micLevel else ""
    private var research:Job?=null
    private var requested:NearbyPlace?=null
    private var choices=emptyList<NearbyPlace>()
    private var clarification=emptyList<NearbyPlace>()
    private var clarifyUntil=0L
    private val reports=linkedMapOf<String,JSONObject>()
    private fun placeStatus(message:String,source:String="",reset:Boolean=false,facts:String="") {
        send("placeStatus",JSONObject().put("message",message).put("source",source)
            .put("busy",requested!=null && answering).put("reset",reset).put("facts",facts))
    }
    private var deadline=0L
    val hasStory get()=tour.pending!=null
    private fun held()=manualPause || answering || now()<prefixUntil
    fun skipStory() {
        if(requested!=null) {
            requested=null
            placeStatus("Рассказ о месте остановлен",reset=true)
            stop("Возвращаюсь к прогулке")
            return
        }
        val req=tour.pending ?: return
        tour.skip(req.ticket,now())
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
    private val redial=LiveRedial()
    private val http=LiveSession.client()
    private var request: Call?=null
    private var work: Job?=null

    private var since=0L
    private var reason=""
    private var notice=""
    private var lastAnswer=""
    private var usable=false
    private var offlineSince=0L
    private var lastScene=0L
    private var lastState=""
    private val wake=LiveWake(context)
    private val name="GPT-Live 1.2"
    val peerId get()=id
    private var waitingSince=0L
    private var speaking=false
    fun output(ticket:Int,active:Boolean) {
        if(!valid(ticket) || !ready) return
        speaking=active
        if(active) waitingSince=0L
        label=if(active) "GPT-Live · отвечает" else "$name · скажите «Гид, …»"
    }
    private fun now()=SystemClock.elapsedRealtime()
    private val id get()=link.generation
    val ready get()=link.ready && usable
    val blocked get()=link.phase==HubLink.Phase.BLOCKED
    private var images=false
    val canSee get()=ready && authorized() && images
    val streaming get()=ready
    var label="Ожидание"
        private set
    private var heardUntil=0L
    fun detail()=when {
        !listening -> notice.ifEmpty { "Голосовое обращение недоступно" }
        now()<heardUntil -> notice.ifEmpty { "Слышу вас · начните вопрос со слова «Гид»" }
        quietSince!=0L && now()-quietSince>4500 -> "Нет сигнала микрофона · проверьте доступ к микрофону"
        now()<rejectedUntil && !answering && !hasStory -> "Речь есть · обращение не распознано"
        else -> ""
    }
    private fun authorized(): Boolean {
        val s=guide.state.value
        return !s.replay && LiveKeyStore.present(context)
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
        waitingSince=0L
        speaking=false
        group.attach(0)
        acknowledging=false
        afterAck=null
        answering=false
        clarification=emptyList()
        research?.cancel()
        camera.cancelShot()
        research=null
        if(requested!=null) placeStatus("Связь прервалась. Выберите место ещё раз.")
        requested=null
        choices=emptyList()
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
    fun lost(ticket: Int, message: String, code: Int=0, permanent: Boolean=false, transport:Boolean=false) {
        if(ticket!=id || !link.busy)return
        val retry=redial.allow(!permanent && code==0 && transport && request==null)
        if (!link.lost(ticket,now(),retry)) return
        closePeer()
        reason=message.take(160)
        label=reason
    }

    fun tick(online: Boolean, mic: Boolean) {
        microphone(mic && voice!=GuideVoice.LOCAL)
        if(answering && now()>deadline) {
            post("expire",JSONObject().put("question",question))
            answerDone(id,question,failed=true)
        }
        syncHold()
        if (voice==GuideVoice.LOCAL) return stop("Только карта и база")
        if(!authorized()) return stop("Нужен ключ GPT-Live · Настройки → ChatGPT")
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
            if(waitingSince>0L && !speaking) label="Жду ответ GPT-Live · ${(now()-waitingSince)/1000} с"
            post("pulse")
            publish(false)
            return
        }
        if(link.busy) {
            label="Подключаю $name · ${(now()-since)/1000} с"
            if(now()-since>25000) lost(id,"Истекло время подключения GPT-Live")
            return
        }
        val ticket=link.start(now())
        if(ticket==null) {
            label="$name · повтор через ${(link.next-now()+999)/1000} с · $reason"
            return
        }
        since=now()
        label="Подключаю $name"
        post("open",JSONObject().put("video",videoRequested).put("live",true))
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
                    quietSince=0L
                    micLevel="Проверяю микрофон"
                    listening=true
                    notice=""
                }, prefix={ heard ->
                    // A tentative wake prefix can come from the guide itself. Only a
                    // confirmed command can pause audio that is already playing.
                    prefixUntil=if(heard && !answering && !speaking && !hasStory) now()+21000 else 0
                    syncHold()
                }, meter={ db,standard ->
                    micLevel="Микрофон · ${if(standard) "MIC" else "распознавание"} · $db дБFS"
                    if(db > -60) quietSince=0L else if(quietSince==0L) quietSince=now()
                }, rejected={ rejectedUntil=now()+3500 },
                    acknowledge=::acknowledge, deliver=::addressed)
            } catch(e:CancellationException) { throw e }
            catch(_:LinkageError) { notice="Недоступна русская модель"; retryMic=now()+60000 }
            catch(_:Exception) { notice="Проверяю микрофон"; retryMic=now()+5000 }
            finally {
                if(listener===coroutineContext[Job]) { listening=false; prefixUntil=0 }
            }
        }
    }

    fun suspendMic()=microphone(false)

    private fun beginQuestion():Int {
        answering=true
        deadline=now()+120000
        notice=""
        waitingSince=now()
        label="$name · жду ответ"
        syncHold()
        return ++question
    }

    fun placeStory(key:String) {
        if(requested!=null) return
        if(answering) return placeStatus("Сначала закончу ответ. Затем выберите место.",reset=true)
        val place=NearbyPlace.from(surroundings.snapshot()).singleOrNull { it.key==key }
            ?: return placeStatus("Список обновился. Выберите место ещё раз.",reset=true)
        if(!ready || !authorized()) return placeStatus(place.title,
            if(voice==GuideVoice.LOCAL) "Только карта и база" else "Для рассказа нужно подключение к GPT-Live.",
            reset=true,facts=place.facts.ifBlank { "OpenStreetMap · ${place.distance} м" })
        startPlace(place,beginQuestion(),null)
    }

    private fun startPlace(place:NearbyPlace,turn:Int,call:String?) {
        val peer=id
        clarification=emptyList()
        requested=place
        label="Готовлю рассказ · ${place.title}"
        placeStatus(label,reset=true)
        research=scope.launch {
            val state=guide.state.value
            val report=reports[place.key] ?: if(place.publicMap && !place.personal && place.facts.isBlank() &&
                LiveWeb.planProblem(state)==null) {
                try {
                    withTimeoutOrNull(18000) {
                        val token=guide.account.access()
                        ensureActive()
                        if(!valid(peer) || state.model!=guide.state.value.model) return@withTimeoutOrNull null
                        val query=NearbyPlace.searchQuestion(place)
                        PlanSearch.execute(LiveWeb.planRequest(http,token,state.model,query,place.city.ifBlank { "OpenStreetMap ${place.key}" },if(place.city=="Odense, Danmark") "da" else "local"))
                    }
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) { null }
            } else null
            ensureActive()
            if(!valid(peer) || !answering || turn!=question) return@launch
            if(report!=null) {
                reports[place.key]=report
                if(reports.size>16) reports.remove(reports.keys.first())
            }
            val card=place.evidence(report)
            label="Рассказываю · ${place.title}"
            val source=when {
                card.has("research") -> report?.optJSONArray("urls")?.optString(0).orEmpty()
                place.facts.isNotBlank() -> if(place.personal) "Личная заметка" else "Карточка гида"
                else -> "Только данные OpenStreetMap"
            }
            placeStatus(label,source)
            if(call!=null) post("result",JSONObject().put("call",call).put("output",card))
            else post("question",JSONObject().put("question",turn).put("place",card)
                .put("style",LiveStoryStyle.narration))
        }
    }

    fun testReply() {
        if(!ready || !authorized() || answering || speaking) {
            heardUntil=now()+6500
            notice=if(answering || speaking) "Дождитесь конца озвучки" else "Для проверки ответа нужен GPT-Live"
            return
        }
        requestReply(false)
    }

    private fun acknowledge() {
        if(!listening) return
        rejectedUntil=0
        signal()
        prefixUntil=0
        heardUntil=now()+6500
        if(!ready || !authorized() || answering || speaking) {
            notice=when {
                !ready || !authorized() -> "Слышу «Гид» · голос пока недоступен"
                else -> "Слышу «Гид» · озвучка уже идёт"
            }
            syncHold()
            return
        }
        requestReply(true)
    }

    private fun requestReply(spoken:Boolean) {
        val turn=beginQuestion()
        acknowledging=true
        label=if(spoken) "Слышу «Гид»" else "Проверяю ответ GPT-Live"
        if(!spoken) heardUntil=0
        deadline=now()+15000
        post("question",JSONObject().put("question",turn).put("acknowledge",true))
    }

    private fun addressed(body:String,pcm:ShortArray) {
        if(!listening) return
        rejectedUntil=0
        prefixUntil=0
        when(GuideSpeech.intent(body)) {
            GuideSpeech.Intent.SKIP -> {
                skipStory()
                if(answering) stop("Ответ остановлен")
            }
            GuideSpeech.Intent.PAUSE -> manualPause=tour.pending!=null
            GuideSpeech.Intent.RESUME -> manualPause=false
            GuideSpeech.Intent.QUESTION -> {
                heardUntil=now()+6500
                if(!ready || !authorized()) { notice="Вопрос услышан · нет связи для ответа"; signal(); return }
                if(answering) {
                    if(acknowledging && afterAck==null) {
                        afterAck=body to pcm
                        notice="Вопрос услышан · отвечу после приветствия"
                    } else notice="Уже отвечаю · повторите вопрос после ответа"
                    return
                }
                choices=NearbyPlace.from(surroundings.snapshot())
                val turn=beginQuestion()
                val look=GuideSpeech.wantsPhoto(body)
                // The negotiated Live track supplies the view continuously.
                val matches=if(look) emptyList() else NearbyPlace.matches(body,choices)
                val previous=if(now()<clarifyUntil) NearbyPlace.ordinal(body,clarification) else null
                clarification=emptyList()
                if(previous!=null) return startPlace(previous,turn,null)
                if(matches.size==1) return startPlace(matches.single(),turn,null)
                if(matches.size>1) {
                    clarification=matches
                    clarifyUntil=now()+60000
                    post("question",JSONObject().put("question",turn)
                        .put("clarify",org.json.JSONArray(matches.map { it.title })))
                    return
                }
                val current=tour.pending?.story?.place
                val topic=current?.title.orEmpty().take(120)
                val facts=if(current==null || current.source.startsWith("guide-pack:")) ""
                    else current.extract.take(530)
                val bytes=java.nio.ByteBuffer.allocate(pcm.size*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(pcm)
                val data=JSONObject().put("question",turn)
                    .put("topic",topic).put("facts",facts)
                    .put("choices",org.json.JSONArray(choices.map { it.summary() }))
                    .put("pcm",java.util.Base64.getEncoder().encodeToString(bytes.array()))
                data.put("look",look)
                if(look && camera.ready && canSee) {
                    // BLE fallback only after Live video failed and on an explicit request.
                    val peer=id
                    research=scope.launch {
                        notice="Запрашиваю один снимок M02S…"
                        heardUntil=now()+12000
                        val ok=camera.look(body)
                        if(!valid(peer) || !answering || turn!=question)return@launch
                        notice=if(ok) "Снимок получен" else "Снимок недоступен"
                        heardUntil=now()+4000
                        post("question",data.put("snapshot",ok))
                    }
                } else post("question",data)
            }
        }
        syncHold()
    }

    fun answerDone(peer:Int,turn:Int,failed:Boolean=false) {
        if(peer!=id || turn!=question || !answering) return
        waitingSince=0L
        answering=false
        acknowledging=false
        val next=afterAck
        afterAck=null
        if(failed) {
            research?.cancel()
            clarification=emptyList()
            notice="Нет ответа · можно задать вопрос ещё раз"
            heardUntil=now()+8000
        }
        if(requested!=null) placeStatus(if(failed) "Не удалось озвучить место" else "Рассказ завершён · ${requested?.title}")
        requested=null
        choices=emptyList()
        research=null
        syncHold()
        label="$name · скажите «Гид, …»"
        if(next!=null && valid(peer)) addressed(next.first,next.second)
    }

    fun storyDone(peer:Int,ticket:Int,failed:Boolean=false) {
        if(!valid(peer) || peer!=storyPeer || ticket!=tour.pending?.ticket) return
        tour.finish(ticket,now(),!failed)
        if(failed) autoRetryAt=now()+15000
        storyPeer=-1
        manualPause=false
        tourStatus=tour.status
    }

    private var autoRetryAt=0L
    fun guideTick(enabled:Boolean, hot:Boolean) {
        val time=now()
        val state=guide.state.value
        if(!enabled || hot || state.replay || state.questionBusy || state.voice.enabled || voice==GuideVoice.LOCAL) {
            tourStatus=if(!enabled || voice==GuideVoice.LOCAL) "Авторассказы выключены" else "Пауза"
            return
        }
        if(!ready || !authorized()) {
            tourStatus=if(hasStory) "Рассказ на паузе · жду GPT-Live" else "Жду GPT-Live"
            return
        }
        if(time<autoRetryAt) {
            tourStatus="Нет звука от Live · вернусь к поиску через ${(autoRetryAt-time+999)/1000} с"
            return
        }
        val current=tour.pending
        tourStatus=when {
            manualPause -> "На паузе · «Гид, продолжай»"
            requested!=null -> if(current!=null) "Вернусь к рассказу · ${current.story.place.title}" else "По вашей просьбе"
            answering && current!=null -> "Уточнение · затем продолжу рассказ"
            current!=null && held() -> "Слушаю уточнение"
            current!=null -> "Рассказ · ${current.story.place.title}"
            else -> tour.status
        }
        if(held() || speaking || time-startedAt<8000) return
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
                val secret=withContext(Dispatchers.IO) { LiveKeyStore.read(context) }
                if(!valid(ticket)) return@launch
                val call=LiveSession.create(http,secret,sdp,group=groupRequested,
                    address=LiveAddress.LOCAL,hub=true)
                request=call
                val answer=withContext(Dispatchers.IO) { LiveSession.exchange(call) }
                if(valid(ticket)) post("answer",JSONObject().put("sdp",answer))
            } catch (e:CancellationException) { throw e }
            catch(e:LiveFailure) { lost(ticket,e.message.orEmpty(),e.httpCode,e.httpCode==0 && !e.retryable) }
            catch(_:java.io.IOException) { lost(ticket,"Сеть недоступна") }
            catch(_:Exception) { lost(ticket,"Проверьте ключ GPT-Live в настройках ChatGPT",permanent=true) }
            finally { if(ticket==id) request=null }
        }
    }
    fun connected(ticket: Int, video: Boolean) {
        if(!valid(ticket) || !link.connected(ticket,now())) return
        group.attach(ticket)
        images=video
        notice=""
        label="$name · подключён, скажите «Гид, …»"
        publish(true)
        if(lastAnswer.isNotBlank()) post("memory",JSONObject().put("text",lastAnswer))
    }
    fun remember(ticket: Int,text: String) {
        if(valid(ticket) && link.ready) lastAnswer=text.takeLast(800)
    }
    private fun publish(force: Boolean) {
        val data=surroundings.snapshot()
        val key=listOf(data.has("gps"),data.optJSONObject("gps")?.optInt("accuracy_m")?.let { it<=25 },data.optJSONObject("local")?.optString("title"),
            data.optJSONObject("osm")?.optString("status"),camera.ready).joinToString()
        if(force || lastState!=key || now()-lastScene>=8000) {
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
        if(tool==NearbyPlace.TOOL && !result.has("error")) {
            val place=choices.singleOrNull { it.key==result.optString("id") }
            if(answering && requested==null && place!=null) return startPlace(place,question,call)
            post("result",JSONObject().put("call",call).put("output",JSONObject().put("error","place_unavailable")))
            return
        }
        post("result",JSONObject().put("call",call).put("output",result))
    }
}
