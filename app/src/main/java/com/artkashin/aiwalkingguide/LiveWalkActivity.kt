package com.artkashin.aiwalkingguide

import android.Manifest
import com.artkashin.aiwalkingguide.m02s.CaptureGate
import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.Poi
import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.tour.isFresh
import com.artkashin.aiwalkingguide.tour.WalkingFixes
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import okhttp3.Call
import org.json.JSONObject


/** Live WebRTC stays attached while the foreground audio service owns the call. OAuth stays in the native client, outside the WebView. */
class LiveWalkActivity : ComponentActivity() {
    private val origin = "https://appassets.androidplatform.net"
    private val guide get() = (application as GuideApp).guide
    private lateinit var page: WebView
    private val group by lazy {
        com.artkashin.aiwalkingguide.group.GroupHost(this,
            evaluate = { if (!isDestroyed) page.evaluateJavascript(it,null) },
            allowed = { visible && !stopped && !ending && !isFinishing && !keyBusy && prompt == null &&
                starting?.isActive != true && (activeId == 0 || readyAt != 0L) },
            hot = { thermalLevel() >= 3 },
            prepareGroup = {
                selection.reset()
                lookup?.cancel()
                memory = WalkMemory()
                share = false
                if (sendGps && !autoTour) runCatching { tracker.stop() }
                sendGps = false
                cacheJob?.cancel()
                cached = emptyList()
                if (activeId != 0) standby("Личный разговор завершён. Группа услышит следующий.")
            },
            endPrivateCall = { standby("Личный разговор закрыт. Снова скажите «Окей, Лайв».") },
            notifyChange = { LiveAudioService.paid(activeId != 0) })
    }
    internal val groupNotice get() = group.notice
    internal fun stopGroup() = group.stop()

    private var pending: PermissionRequest? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pending ?: return@registerForActivityResult
        pending = null
        if (allowed && !isFinishing && !isDestroyed) request.grant(request.resources) else request.deny()
    }
    private val http = LiveSession.client()
    private val searchHttp = http.newBuilder()
        .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS).build()
    private var memory = WalkMemory()
    private val rememberWalk get() = share && !group.enabled
    private val lastSubject get() = if (rememberWalk) memory.subject else ""
    private var subject = ""
    private var prompt: AlertDialog? = null
    private var pendingKey: CharArray? = null
    private val recovery = LiveRecovery()
    private var immediate = false
    private var address = LiveAddress.LIVE
    private var addressJob: Job? = null
    private var addressInput: Channel<AddressSample>? = null
    private var interrupted = false
    private val network by lazy { LiveNetwork(this) { checkLink() } }
    internal val recovering get() = recovery.waiting
    private var recoveryHint = ""
    private var sequence = 0
    private var activeId = 0
    private var request: Call? = null
    private var stopped = false

    private var background = false
    private var promoted = false
    private var ending = false
    private var visible = false
    private var armed = false
    private var share = false
    private var internet = false
    internal var autoTour = false
        private set
    internal val needsLocation get() = sendGps || autoTour
    private var arrivals = LiveArrivals()
    private val selection = LiveSelection()
    private var reviewRequired = false
    private var arrivalCard: String? = null
    private var arrival: Poi? = null
    private var trackingWalk = false
    private var cacheJob: Job? = null
    private var cachedAround: Position? = null
    private var cached = emptyList<Poi>()
    private var starting: Job? = null
    private var readyAt = 0L
    private var lastHint = ""
    internal var sendGps = false
        private set
    private var latest: com.artkashin.aiwalkingguide.tour.Position? = null
    private var prior: com.artkashin.aiwalkingguide.tour.Position? = null
    private var sentGpsAt = 0L
    private var liveFixes = WalkingFixes()
    private var lastGpsStamp: Long? = null
    private val tracker by lazy {
        com.artkashin.aiwalkingguide.tour.PhoneLocation(applicationContext, { p ->
            if (armed && needsLocation) {
                val accepted = liveFixes.accept(p)
                if (accepted != null) {
                    if (accepted.startsSegment) prior = null
                    else if (prior == null || (prior?.distance(p) ?: 0.0) > 40) prior = latest
                    latest = p
                    if (sendGps || share) gpsUpdate()
                }
            }
        }, { latest=null; prior=null; if (sendGps || share) gpsUpdate() })
    }
    private fun hasLocation() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
    private val locationPermission=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        arm(requestLocation = false)
    }
    private fun freshPosition(): Position? {
        val state = guide.state.value
        if (state.replay || !hasLocation()) return null
        val walk = state.position?.takeIf { state.active && !state.gpsUncertain && (needsLocation || share) }
        return listOfNotNull(walk, latest?.takeIf { needsLocation })
            .filter { it.isFresh(now()) && it.accuracy in 0.1f..35f }
            .maxByOrNull { it.fixElapsedRealtimeMs!! }
    }

    private fun nearbyLandmarks(point: Position?): org.json.JSONArray {
        if (point == null || group.enabled || !share && !sendGps) return org.json.JSONArray()
        // With only GPS enabled, allow public landmarks but no saved places, notes or itinerary.
        val s = if (share) guide.state.value else com.artkashin.aiwalkingguide.tour.GuideState()
        val snapshot = s.copy(position=point,active=true,gpsUncertain=false)
        val known = if (share) s.cards.mapNotNull { it.walkPlace() } + cached else emptyList()
        return LiveGuide.landmarks(LiveGuide.context(snapshot,guide.liveCatalogue(),known,"",true,now()))
    }

    private fun gpsUpdate(force: Boolean = false) {
        if (readyAt == 0L || activeId == 0 || ending) return
        val point = freshPosition()
        val stamp = point?.fixElapsedRealtimeMs
        if (!force && sentGpsAt > 0 && (stamp == lastGpsStamp ||
            stamp != null && lastGpsStamp != null && now() - sentGpsAt < 5000L)) return
        lastGpsStamp = stamp
        sentGpsAt = now()
        val data = JSONObject().put("current_location", LiveGuide.position(sendGps, point,
            prior ?: guide.state.value.previousFix, now()) ?: JSONObject.NULL)
            .put("nearest", JSONObject.NULL)
        val landmarks = nearbyLandmarks(point)
        data.put("nearby",landmarks)
        landmarks.optJSONObject(0)?.let { place ->
            data.put("nearest",place.getString("title")).put("distance_m",place.getInt("distance_m"))
        }
        arrival?.let {
            if (point == null || point.distance(it.position) > 40) {
                arrival = null
                if (subject == it.title) subject = ""
            }
        }
        page.evaluateJavascript("gpsUpdate($activeId,"+JSONObject.quote(data.toString())+")",null)
    }
    private var wakeJob: Job? = null
    private val wake by lazy { LiveWake(applicationContext) }
    private var lookup: Job? = null
    private var search = QuestionSearch()
    private var pendingPlace: LivePlaceDraft? = null
    private var topic: LiveTopic? = null
    private var turnTime = 0L
    private var spokenQuestion = ""
    private var spokenAnswer = ""
    private var pendingArrival: Poi? = null
    private val captureToken = Any()
    private var ownsCapture = false
    private var linkedWalk: String? = null
    private var arrivalTicket = 0
    private var audible = false
    private var linkedPlayback = false

    private fun confirmArrival() {
        val place = pendingArrival ?: return
        if(!audible || spokenAnswer.isBlank() || spokenQuestion.isNotBlank()) return
        if(!arrivals.confirm(place,now())) return
        linkedPlayback = linkedWalk?.let { guide.recordLiveArrival(it,place) } == true
    }
    private fun settleArrival() {
        val place = pendingArrival ?: return
        if(linkedPlayback) linkedWalk?.let { walk ->
            guide.finishLiveArrival(walk,place,!interrupted && now()-lastSpeech >= 10000L)
        }
        linkedPlayback=false
        audible=false
        pendingArrival=null
        arrivals.abort(place)
    }
    private var lastTurn: DiscussionTurn? = null
    private var placeCommandHandled = false
    private var voicePlace = LivePlaceVoice()
    private val recentTurns = ArrayDeque<DiscussionTurn>()
    private var answerId = ""
    private var links = emptySet<String>()
    private var lastSpeech = 0L
    private var question = ""
    private var response = ""
    private var previousInput = false
    private var delegation = ""
    private var previousLookup = ""
    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && !stopped) arm() else page.evaluateJavascript("statusText('Разрешите микрофон для локальной команды.')", null)
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private var monitor: Job? = null
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (!stopped) {
            background = allowed && LiveAudioService.notificationsAvailable(this)
            askKey()
        }
    }

    private fun thermalLevel(): Int = if (Build.VERSION.SDK_INT >= 29)
        getSystemService(PowerManager::class.java).currentThermalStatus else 0

    private fun closeAddress() {
        addressInput?.cancel()
        addressInput = null
        addressJob?.cancel()
        addressJob = null
    }

    private fun endTurn() {
        closeAddress()
        group.attach(0)
        archiveTurn()
        arrivals.abort()
        voicePlace = LivePlaceVoice()
        recentTurns.clear()
        lastTurn = null
        topic = null
        pendingArrival = null
        if (!armed || !needsLocation) {
            if (needsLocation) runCatching { tracker.stop() }
            latest=null
            prior=null
            liveFixes=WalkingFixes()
        }
        arrival=null
        arrivalCard=null
        links=emptySet()
        placeCommandHandled=false
        interrupted=false
        readyAt=0L
        arrivals.resetFixes()
        sentGpsAt=0L
        lastGpsStamp=null
        if(ownsCapture) guide.liveAudio(false)
        lookup?.cancel()
        lookup = null
        request?.cancel()
        request = null
        pendingKey?.fill('\u0000')
        pendingKey = null
        activeId = 0
        subject = ""
        ending = false
        question = ""
        response = ""
        previousInput = false
        search = QuestionSearch()
        delegation = ""
        previousLookup = ""
    }

    private fun clearAttempt() {
        recovery.reset()
        network.stop()
        group.stop()
        armed = false
        selection.reset()
        starting?.cancel()
        starting=null
        cacheJob?.cancel()
        cacheJob=null
        cachedAround=null
        cached=emptyList()
        if(ownsCapture) guide.liveTour(false)
        wakeJob?.cancel()
        wakeJob = null
        endTurn()
        memory = WalkMemory()
        monitor?.cancel()
        monitor = null
        promoted = false
        LiveAudioService.release(this)
        linkedWalk=null
        ownsCapture=false
        CaptureGate.device.release(captureToken)
    }

    private var keyBusy = false
    private var saved = false

    private fun keyAction(error: String, action: () -> String?) {
        if (stopped || activeId != 0 || prompt != null || keyBusy) return
        keyBusy = true
        lifecycleScope.launch {
            val value = try {
                withContext(Dispatchers.IO) { action() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!stopped) page.evaluateJavascript("statusText(" + JSONObject.quote(error) + ")", null)
                null
            }
            saved = withContext(Dispatchers.IO) { LiveKeyStore.present(applicationContext) }
            keyBusy = false
            if (stopped || isFinishing || isDestroyed) return@launch
            val mode = LiveAddress.from(getPreferences(MODE_PRIVATE).getString("address",null)).mode
            page.evaluateJavascript("keyState($saved,'$mode')", null)
            if (value != null && !armed) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    mic.launch(Manifest.permission.RECORD_AUDIO)
                else arm()
            }
        }
    }

    private fun arm(requestLocation: Boolean = true) {
        if (armed || stopped || isFinishing) return
        if (needsLocation) {
            val enabled = androidx.core.location.LocationManagerCompat.isLocationEnabled(getSystemService(android.location.LocationManager::class.java))
            val precise = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            if (requestLocation && enabled && !precise) {
                locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
                return
            }
            if (!enabled || !precise) {
                if (autoTour) {
                    page.evaluateJavascript("statusText('Для автоэкскурсии нужен точный GPS. Разрешите геолокацию в Android или нажмите «Начать разговор».')",null)
                    return
                }
                sendGps = false
            }
        }
        page.evaluateJavascript("activeOptions($sendGps,$background)",null)
        if(!CaptureGate.device.acquire(captureToken)) {
            page.evaluateJavascript("startDenied();statusText('Микрофон занят другим режимом.')",null)
            return
        }
        ownsCapture=true
        arrivals=LiveArrivals()
        reviewRequired=guide.state.value.planEnabled
        trackingWalk=guide.state.value.active
        linkedWalk=if(trackingWalk) guide.sessionKey() else null
        armed = true
        page.evaluateJavascript("waiting('Запускаю голосовой режим…',false)", null)
        if (!background) audioReady() else try {
            LiveAudioService.start(this)
        } catch (_: Exception) {
            stopLive("Проверьте разрешения микрофона и уведомлений.")
        }
    }

    private fun waitForWake() {
        if (!armed || ending || activeId != 0) return
        recovery.reset()
        lastHint=""
        LiveAudioService.paid(false)
        page.evaluateJavascript("waiting('Готовлю микрофон…')", null)
        wakeJob = lifecycleScope.launch {
            try {
                wake.listen {
                    val text=if (autoTour) "Автоэкскурсия · соединения нет" else "Скажите «Окей, Лайв» · соединения нет"
                    page.evaluateJavascript("waiting("+JSONObject.quote(text)+")", null)
                }
                ensureActive()
                wakeJob = null
                openTurn(null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                stopLive("Локальная модель несовместима с устройством.")
            } catch (_: Exception) {
                stopLive("Не удалось запустить голосовой режим. Проверьте ключ и микрофон.")
            }
        }
    }

    private fun lostConnection(id: Int, transport: Boolean) {
        if (id == 0 || id != activeId) return
        if (!armed || ending || stopped || isFinishing) {
            clearAttempt()
            page.evaluateJavascript("disarmed('Разговор завершён')",null)
            return
        }
        // Keep the walk and the foreground service. Release everything owned by this connection.
        recovery.lost(id,transport && !group.privatePause,now(),readyAt)
        recoveryHint = ""
        selection.interrupt()
        endTurn()
        LiveAudioService.paid(false)
        retryConnection(id)
    }

    private fun retryConnection(id: Int, manual: Boolean = false) {
        if (!armed || !recovering || id != recovery.id || stopped || ending || isFinishing ||
            activeId != 0 || starting?.isActive == true) return
        val online = network.online(manual)
        val message = when (recovery.decide(id,now(),online,manual)) {
            null -> return
            LiveRecovery.Action.WAIT_NETWORK -> "Связь потеряна. Жду интернет для автоматического подключения."
            LiveRecovery.Action.WAIT_GRACE -> "Связь потеряна. Через несколько секунд подключусь снова."
            LiveRecovery.Action.MANUAL -> if (online) "Связь потеряна. Подключитесь снова, когда будете готовы."
                else "Нет подключения. Когда интернет вернётся, нажмите «Подключиться сейчас»."
            LiveRecovery.Action.CONNECT -> {
                openTurn(null)
                return
            }
        }
        if (manual || recoveryHint != message) {
            recoveryHint = message
            page.evaluateJavascript("recoveryStatus($id," + JSONObject.quote(message) + ")",null)
        }
    }

    private suspend fun prepareAddress() {
        val input = Channel<AddressSample>(1)
        val ready = CompletableDeferred<Unit>()
        addressInput = input
        addressJob = lifecycleScope.launch {
            try {
                wake.classify(input,ready) { ticket,accepted ->
                    if (input === addressInput && activeId != 0 && !ending && !stopped) {
                        page.evaluateJavascript("addressResult($activeId,$ticket,$accepted)",null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError) throw e
                if (input === addressInput) stopLive("Локальная проверка «Гид» недоступна. Передача остановлена.")
            } finally {
                ready.cancel()
            }
        }
        if (withTimeoutOrNull(20_000L) { ready.await() } == null)
            error("Local recognizer timeout")
    }

    private fun openTurn(place: Poi?) {
        if (!armed || stopped || activeId!=0 || ending || starting?.isActive==true) return
        if (thermalLevel()>=3) return stopLive("Сильный нагрев. Сеанс остановлен.")
        val selectedProfile = if (place != null) profile() else null
        selection.interrupt()
        val recognizer = wakeJob
        starting = lifecycleScope.launch {
            try {
                recognizer?.cancelAndJoin()
                wakeJob=null
                if (address == LiveAddress.LOCAL) {
                    page.evaluateJavascript("waiting('Готовлю проверку слова «Гид» на телефоне…',false)",null)
                    prepareAddress()
                }
                val secret = withContext(Dispatchers.IO) { LiveKeyStore.read(applicationContext) }
                ensureActive()
                if (!armed || stopped) return@launch
                if (place != null && (group.privatePause || selectedProfile != profile() ||
                    reviewRequired && (LiveWeb.planProblem(guide.state.value) != null || selection[place]?.automatic != true) ||
                    freshPosition()?.let { it.accuracy<=20 && it.distance(place.position)<=40 }!=true)) {
                    closeAddress()
                    arrivals.abort()
                    waitForWake()
                    return@launch
                }
                lastTurn = null
                if (place != null) stageArrival(place)
                arrival=place
                subject=place?.title ?: lastSubject
                activeId=++sequence
                pendingKey=secret.toCharArray()
                guide.liveAudio(true)
                LiveAudioService.paid(true)
                lastSpeech=now()
                val title=JSONObject.quote(place?.title?.take(120).orEmpty())
                page.evaluateJavascript("beginWalk($activeId,$title,'"+address.mode+"',$arrivalTicket)",null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                stopLive(if (address == LiveAddress.LOCAL) "Не удалось запустить Live с проверкой на телефоне. Микрофон отключён."
                    else "Не удалось открыть разговор. Проверьте ключ и разрешения.")
            }
        }
    }

    private fun stageArrival(place: Poi) {
        val prepared = selection[place]
        arrivalCard = prepared?.card(place) ?: LiveArrivals.card(place)
        arrivalTicket++
        audible=false
        pendingArrival = place
        links = prepared?.sources?.toSet().orEmpty() + listOfNotNull(place.source.takeIf { it.startsWith("https://") })
    }

    private fun profile() = LiveSelection.Profile(guide.account.accountVersion,guide.state.value.model,
        if (rememberWalk) memory.profile() else emptyList(),internet,group.enabled)

    private fun discussed(place: Poi) = (rememberWalk && memory.heard(place.title)) ||
        (spokenAnswer.isNotBlank() && subject.equals(place.title,true))

    private fun prepareStories(point: Position, candidates: List<Poi>, excluded: Set<String>) {
        val nearby = candidates.distinctBy { it.id }.filter {
            arrivals.eligible(it,excluded) && point.distance(it.position) <= 120 &&
                !discussed(it) && (it.extract.isNotBlank() || internet)
        }.sortedBy { point.distance(it.position) }.take(3)
        val settings = profile()
        selection.prepare(lifecycleScope,now(),settings,nearby) { place ->
            fun checkCurrent() {
                val fix = freshPosition()
                if (!armed || ending || !autoTour || group.privatePause || profile() != settings ||
                    LiveWeb.planProblem(guide.state.value) != null || fix == null || fix.accuracy > 20 ||
                    fix.distance(place.position) > 120) throw CancellationException("Walk changed")
            }
            checkCurrent()
            val walk = if (rememberWalk) memory.snapshot(place.title) else null
            val access = guide.account.access()
            val hint = LiveWeb.hint("",place.title,guide.liveCatalogue())
            val result = LiveEditor.assess(place,walk,internet,hint,searchHttp,access,settings.model,::checkCurrent)
            checkCurrent()
            result
        }
    }

    private fun detectArrival() {
        val state=guide.state.value
        if (trackingWalk && (!state.active || guide.sessionKey()!=linkedWalk) || state.replay || !hasLocation()) {
            stopLive("Прогулка остановлена или геолокация недоступна.")
            return
        }
        if (ending || group.privatePause || voicePlace.draft != null || starting?.isActive==true || state.playing || state.questionBusy || state.voice.enabled ||
            activeId!=0 && (readyAt==0L || now()-lastSpeech < 10000 || lookup?.isActive==true)) {
            selection.interrupt()
            arrivals.resetFixes()
            return
        }
        val point=freshPosition()
        val usable=point!=null && point.accuracy<=20 && now()-(point.fixElapsedRealtimeMs ?: 0L)<=15000
        if (share && usable && point!=null && cacheJob?.isActive!=true && (cachedAround?.distance(point) ?: 9999.0)>500) {
            cachedAround=point
            cacheJob=lifecycleScope.launch {
                cached=withContext(Dispatchers.IO) { runCatching { guide.cachedLivePlaces(point) }.getOrDefault(emptyList()) }
            }
        }
        val personal = if (share) state.cards.mapNotNull { it.walkPlace() } else emptyList()
        val catalogue = guide.liveCatalogue().map { it.first } +
            (if (!share) emptyList() else if (state.active) cached+state.pois else cached)
        val places = if (share) personal + catalogue.filter { state.cards.linkedCard(it)?.walkPlace() == null } else catalogue
        val goals=if (share) state.goals.map { state.cards.linkedCard(it)?.walkPlace() ?: it } else emptyList()
        val excluded = state.excluded + state.listened
        val review = LiveWeb.planProblem(state) == null
        if (review) reviewRequired = true
        if (!review) selection.reset()
        else if (usable && point != null) prepareStories(point,goals + places,excluded)
        else selection.interrupt()
        if (activeId==0) {
            val hint=if (!usable) "Жду точную позицию GPS" else {
                val nearest=(goals+places).minOfOrNull { it.position.distance(point!!) }
                if (reviewRequired && !review) LiveWeb.planProblem(state).orEmpty()
                else if (selection.unavailable(now())) "Не удалось оценить истории. Можно спросить гида голосом."
                else if (selection.preparing) "Выбираю историю через ChatGPT · без звонка Live"
                else if (nearest==null || nearest>2000) "Нет карточек рядом. Для поиска запустите «Что рядом?»." else
                    "GPS · ±"+point!!.accuracy.toInt()+" м · ищу в радиусе 40 м"
            }
            if (hint!=lastHint) {
                lastHint=hint
                page.evaluateJavascript("tourHint("+JSONObject.quote(hint)+")",null)
            }
        }
        val next=arrivals.accept(point,now(),goals,places,excluded) { place ->
            when {
                discussed(place) -> 0
                reviewRequired -> selection[place]?.score ?: 0
                place.extract.length >= 100 -> 3
                else -> 0
            }
        } ?: return
        selection.interrupt()
        if (activeId==0) openTurn(next) else {
            archiveTurn()
            question = ""
            response = ""
            previousInput = false
            search = QuestionSearch()
            placeCommandHandled = false
            stageArrival(next)
            arrival=next
            subject=next.title
            lastSpeech=now()
            page.evaluateJavascript("nextStop($activeId,"+JSONObject.quote(arrivalCard)+",$arrivalTicket)",null)
        }
    }

    private fun confirmForget() {
        if (stopped || activeId != 0 || prompt != null || keyBusy || !saved) return
        val dialog = AlertDialog.Builder(this).setTitle("Удалить ключ с телефона?")
            .setMessage("Для следующего разговора понадобится ключ. Привязка ChatGPT сохранится.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                prompt = null
                keyAction("Не удалось удалить ключ. Повторите попытку.") {
                    LiveKeyStore.forget(applicationContext)
                    null
                }
            }.create()
        prompt = dialog
        dialog.setOnDismissListener { if (prompt === dialog) prompt = null }
        dialog.show()
    }

    private fun askKey() {
        if (armed || stopped || activeId != 0 || prompt != null || keyBusy) return
        val state = guide.state.value
        if (state.voice.enabled || state.questionBusy || state.replay) {
            page.evaluateJavascript("startDenied()", null)
            return
        }
        if (saved) {
            keyAction("Не удалось прочитать ключ. Удалите его с телефона и введите снова.") {
                LiveKeyStore.read(applicationContext)
            }
            return
        }
        val field = EditText(this).apply {
            hint = "sk-…"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            filters = arrayOf(InputFilter.LengthFilter(600))
        }
        val pad = (24 * resources.displayMetrics.density).toInt()
        val dialog = AlertDialog.Builder(this).setTitle("Ключ проекта OpenAI")
            .setMessage("Ключ сохранится на телефоне в зашифрованном виде. На разблокированном телефоне его можно использовать без повторного ввода. " +
                if (immediate) "Платный разговор начнётся сразу." else "Ожидание работает локально. Разговор Live оплачивается отдельно.")
            .setView(android.widget.FrameLayout(this).apply {
                setPadding(pad, 0, pad, 0)
                addView(field)
            })
            .setNegativeButton("Отмена", null).setPositiveButton(if (immediate) "Сохранить и начать" else "Сохранить и слушать", null).create()
        prompt = dialog
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener {
            field.text.clear()
            prompt = null
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (stopped || activeId != 0) return@setOnClickListener
            val key = field.text.toString().trim()
            if (!LiveSession.valid(key)) {
                field.error = "Нужен секретный ключ проекта OpenAI с префиксом sk-"
                return@setOnClickListener
            }
            field.text.clear()
            prompt = null
            dialog.dismiss()
            keyAction("Не удалось сохранить ключ. Сеанс не начат.") {
                LiveKeyStore.save(applicationContext, key)
                key
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = WebView(this)
        page.isSaveEnabled = false
        page.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setContentView(page)
        ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        page.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        // Only a packaged document is ever loaded. No external scripts, frames or navigation.
        page.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url == "$origin/walk.html") keyAction("Не удалось проверить ключ.") { null }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.isForMainFrame && request.method == "GET" && request.url.toString() == "$origin/walk.html") {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), assets.open("live/walk.html"))
                }
                if (!request.isForMainFrame && request.method == "GET" && request.url.toString() in
                    setOf("$origin/group-processor.js","$origin/address.js","$origin/sfu-worker.js")) {
                    val file = request.url.lastPathSegment!!
                    return WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), assets.open("live/$file"))
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
                    java.io.ByteArrayInputStream(byteArrayOf()))
            }
        }
        page.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                val resource = request.resources.singleOrNull()
                val needed = when (resource) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                    else -> return request.deny()
                }
                if (stopped || (!visible && !(armed && promoted && activeId != 0 && needed == Manifest.permission.RECORD_AUDIO)) || pending != null || request.origin.toString().trimEnd('/') != origin) {
                    request.deny()
                } else if (checkSelfPermission(needed) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(request.resources)
                } else {
                    pending = request
                    permission.launch(needed)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pending == request) pending = null
            }
        }
        page.addJavascriptInterface(Bridge(), "Walk")
        page.loadUrl("$origin/walk.html")
    }

    private var probe: Job? = null

    private suspend fun searchSettings(): com.artkashin.aiwalkingguide.tour.GuideState {
        val state = guide.state.value
        if (state.model.isBlank() && state.planEnabled && state.connected && !state.accountNeedsLogin && !state.replay) {
            if (!state.modelsLoading) guide.loadModels()
            yield()
            withTimeoutOrNull(10000L) { guide.state.first { !it.modelsLoading } }
        }
        return guide.state.value.also { settings ->
            LiveWeb.planProblem(settings)?.let { throw LiveWeb.Failure(it,true) }
        }
    }

    private fun checkSearch() {
        if (!visible || stopped || armed || activeId != 0 || probe?.isActive == true) return
        probe = lifecycleScope.launch {
            val start = now()
            var model = ""
            fun show(message: String) {
                if (!visible || stopped || armed || !isActive) return
                val elapsed = (now()-start)/1000
                val label = listOf(model, "$elapsed с", message).filter { it.isNotBlank() }.joinToString(" · ")
                page.evaluateJavascript("webCheckDone(" + JSONObject.quote(label) + ")",null)
            }
            try {
                model = searchSettings().model
                val identity = guide.account.preferenceIdentity()
                fun verify() {
                    ensureActive()
                    if (identity != guide.account.preferenceIdentity() || guide.state.value.model != model ||
                        LiveWeb.planProblem(guide.state.value) != null)
                        throw LiveWeb.Failure("Настройки ChatGPT изменились. Повторите проверку.")
                }
                val access = guide.account.access()
                verify()
                val report = PlanSearch.execute(LiveWeb.planRequest(searchHttp,access,model,
                    "Найди на официальном сайте адрес зоопарка Оденсе. Ответь кратко, до 30 слов.",
                    "Odense ZOO, Danmark","da"))
                verify()
                val host = java.net.URI(report.getJSONArray("urls").getString(0)).host
                show("Поиск работает · $host · " + report.getString("text").take(260))
            } catch (e: Exception) {
                ensureActive()
                show(LiveWeb.problem(e).reason)
            }
        }
    }

    private fun cancelProbe() {
        if (probe?.isActive == true) {
            probe?.cancel()
            page.evaluateJavascript("webCheckDone('Проверка остановлена')",null)
        }
    }

    private inner class Bridge {
        @JavascriptInterface fun checkWeb() = runOnUiThread { checkSearch() }

        @JavascriptInterface fun group(action: String) = runOnUiThread {
            if (visible && !stopped && !ending) this@LiveWalkActivity.group.action(action)
        }

        @JavascriptInterface fun groupOpus(id: Int, epoch: Int, track: Int, timestamp: Double, data: String) =
            this@LiveWalkActivity.group.opus(id,epoch,track,timestamp.toLong(),data)

        @JavascriptInterface fun groupFrame(id: Int, epoch: Int, data: String) =
            this@LiveWalkActivity.group.frame(id,epoch,data)

        @JavascriptInterface fun groupFailure(epoch: Int) = runOnUiThread {
            this@LiveWalkActivity.group.failure(epoch)
        }

        @JavascriptInterface fun back() = runOnUiThread { finish() }

        @JavascriptInterface fun audibleArrival(id: Int, ticket: Int) = runOnUiThread {
            if(id == activeId && id != 0 && !ending && ticket == arrivalTicket && pendingArrival != null) {
                audible=true
                confirmArrival()
            }
        }

        @JavascriptInterface fun transcript(id: Int, user: Boolean, delta: String) = runOnUiThread {
            if (activeId == id && id != 0 && !ending) receive(user, delta.take(1600))
        }

        @JavascriptInterface fun stopSearch(id: Int) = runOnUiThread {
            if (activeId == id && id != 0 && !ending && search.attempted && lookup?.isActive == true)
                cancelResearch()
        }

        @JavascriptInterface fun delegate(id: Int, token: String) = runOnUiThread {
            if (activeId == id && id != 0 && !ending && !placeCommandHandled && !search.stopped && token.length in 1..160) {
                delegation = token
                scheduleLookup()
            }
        }

        @JavascriptInterface fun savePlace() = runOnUiThread {
            if (visible && !stopped && prompt == null) createPlace("")
        }

        @JavascriptInterface fun history() = runOnUiThread {
            if (visible && !stopped && !armed && prompt == null) showHistory(null, null)
        }

        @JavascriptInterface fun openSource(url: String) = runOnUiThread {
            if (visible && url in links && url.startsWith("https://"))
                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE)) }
            Unit
        }

        @JavascriptInterface fun disarm() = runOnUiThread { stopLive("Ожидание отключено") }

        @JavascriptInterface fun forgetKey() = runOnUiThread { confirmForget() }

        @JavascriptInterface fun requestStart(pocket: Boolean, places: Boolean, web: Boolean, location: Boolean, auto: Boolean, now: Boolean, mode: String) = runOnUiThread {
            if (armed || !visible || stopped || activeId != 0 || keyBusy || prompt != null) return@runOnUiThread
            if (thermalLevel() >= 3) {
                page.evaluateJavascript("statusText('Сильный нагрев. Дайте телефону остыть перед запуском.')", null)
                return@runOnUiThread
            }
            cancelProbe()
            address = LiveAddress.from(mode)
            getPreferences(MODE_PRIVATE).edit().putString("address",address.mode).apply()
            immediate = now && !auto
            autoTour = auto
            sendGps = location && !group.enabled
            share = places && !group.enabled
            internet = web
            background = pocket
            if (pocket && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (pocket && !LiveAudioService.notificationsAvailable(this@LiveWalkActivity)) {
                background = false
                askKey()
            } else askKey()
        }

        @JavascriptInterface fun addressSample(id: Int, ticket: Int, encoded: String) = runOnUiThread {
            if (address != LiveAddress.LOCAL || activeId != id || id == 0 || ending || stopped) return@runOnUiThread
            if (interrupted || encoded.length != 43692 ||
                addressInput?.trySend(AddressSample(ticket,encoded))?.isSuccess != true)
                page.evaluateJavascript("addressResult($id,$ticket,false)",null)
        }

        @JavascriptInterface fun talkNow() = runOnUiThread {
            if (visible && armed && !recovering && monitor?.isActive == true) openTurn(null)
        }

        @JavascriptInterface fun interrupted(id: Int, value: Boolean) = runOnUiThread {
            if (id == activeId && id != 0 && !ending) {
                this@LiveWalkActivity.interrupted = value
                if (!value) lastSpeech = now()
            }
        }

        @JavascriptInterface fun offer(id: Int, sdp: String) {
            runOnUiThread {
                if (!armed || stopped || activeId != id || request != null || ending || pendingKey == null) return@runOnUiThread
                connect(id, sdp)
            }
        }

        @JavascriptInterface fun connected(id: Int) = runOnUiThread {
            if (activeId==id && id!=0 && !ending) {
                group.attach(id)
                readyAt=now()
                lastSpeech=readyAt
                if (sendGps || share) gpsUpdate(true)
            }
        }

        @JavascriptInterface fun lost(id: Int, transport: Boolean) = runOnUiThread { lostConnection(id,transport) }

        @JavascriptInterface fun retry(id: Int) = runOnUiThread {
            if (visible) retryConnection(id,manual = true)
        }

        @JavascriptInterface fun done(id: Int, resume: Boolean) = runOnUiThread {
            if (id == activeId && id != 0) {
                if (armed && !ending && resume && !stopped) {
                    endTurn()
                    waitForWake()
                } else clearAttempt()
            }
        }
    }

    private fun checkLink(level: Int = thermalLevel()) {
        if (!armed || ending || stopped) return
        if (recovering) retryConnection(recovery.id)
        else if (activeId != 0) {
            val timeout = readyAt == 0L && now()-lastSpeech >= 40000
            page.evaluateJavascript("livePulse($level,$activeId," + network.online(true) + ",$timeout)", null)
        }
    }

    internal fun audioReady() {
        if (!armed || stopped) return stopLive("Откройте Live для запуска")
        if (monitor?.isActive == true) return
        promoted = background
        if (autoTour) guide.liveTour(true)
        if (needsLocation) tracker.start()
        network.start()
        if (immediate) openTurn(null) else waitForWake()
        monitor = lifecycleScope.launch {
            while (isActive) {
                val level=thermalLevel()
                if (level>=3) return@launch stopLive("Сильный нагрев. Сеанс остановлен. Дайте телефону остыть.")
                if (promoted && !LiveAudioService.notificationsAvailable(this@LiveWalkActivity))
                    return@launch stopLive("Уведомления отключены. Фоновый сеанс остановлен.")
                if (recovering) {
                    retryConnection(recovery.id)
                    delay(1000L)
                    continue
                }
                checkLink(level)
                if (autoTour && !interrupted) detectArrival()
                if (activeId != 0 && !ending && !interrupted) {
                    if (sendGps || share) gpsUpdate()
                    if (readyAt!=0L && now()-lastSpeech >= 30000 && lookup?.isActive != true) standby("Пауза 30 секунд")
                }
                delay(if (activeId == 0) 3500L else 1500L)
            }
        }
    }

    private fun standby(message: String) {
        val id = activeId
        if (!armed || id==0 || ending) return
        page.evaluateJavascript("returnToStandby(" + JSONObject.quote(message) + ")", null)
        lifecycleScope.launch {
            delay(3500)
            if (activeId == id) stopLive("Соединение остановлено")
        }
    }

    private fun contextFor(query: String, known: List<com.artkashin.aiwalkingguide.tour.Poi> = emptyList()): JSONObject {
        val s=guide.state.value
        val p=freshPosition()
        val snapshot=s.copy(position=p,active=p!=null,gpsUncertain=p==null)
        return LiveGuide.context(snapshot,guide.liveCatalogue(),known + (if (share) s.cards.mapNotNull { it.walkPlace() } else emptyList()),query,share,now(),if (query.isBlank()) "" else subject.ifBlank { lastSubject }).apply {
            if (rememberWalk) put("walk",memory.snapshot(subject.ifBlank { lastSubject }))
            if (sendGps) put("current_location",LiveGuide.position(true,p,prior ?: s.previousFix,now()) ?: JSONObject.NULL)
            if (sendGps || share) put("nearby",nearbyLandmarks(p))
        }
    }

    private fun archiveTurn() {
        if (answerId.isEmpty()) {
            settleArrival()
            return
        }
        val q = spokenQuestion.trim()
        val a = spokenAnswer.trim()
        val named = pendingArrival?.let { LiveTopic(it.title,it.id) }
            ?: LiveDiscussion.match(q, guide.liveCatalogue(), if (share) guide.state.value.cards else emptyList())
        val target = LiveDiscussion.topic(q, named, topic ?: lastSubject.takeIf { it.isNotBlank() }?.let { LiveTopic(it) })
        val control = placeCommandHandled || LiveDiscussion.command(q)
        val turn = DiscussionTurn(answerId, turnTime, target, q, a, search.result?.optString("text").orEmpty(), links, control)
        if (rememberWalk && (q.isNotBlank() || pendingArrival != null && audible))
            memory.remember(turn, named?.title ?: subject)
        if (!control && (q.isNotBlank() || pendingArrival != null)) {
            recentTurns.addFirst(turn)
            if (recentTurns.size > 24) recentTurns.removeLast()
            topic = target
            lastTurn = turn
        }
        if (q.isNotBlank() || a.isNotBlank()) {
            runCatching { guide.saveLive(turn) }.onFailure {
                android.widget.Toast.makeText(applicationContext,"Не удалось записать историю Live",android.widget.Toast.LENGTH_LONG).show()
            }
        }
        answerId = ""
        spokenQuestion = ""
        spokenAnswer = ""
        settleArrival()
    }

    private fun showHistory(target: LiveTopic?, fix: Position?) {
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) { runCatching { guide.liveHistory() }.getOrNull() }
            if (!visible || stopped || prompt != null) return@launch
            if (rows == null || rows.isEmpty()) {
                val note = if (rows == null) "Не удалось открыть историю Live" else "История Live пока пуста"
                page.evaluateJavascript("statusText(" + JSONObject.quote(note) + ")",null)
                return@launch
            }
            val dialog = historyDialog(guide, rows, target, fix, onClear = {
                links = emptySet()
                page.evaluateJavascript("clearHistoryView()",null)
            }) { showDraft(it) }
            prompt = dialog
            dialog.setOnDismissListener { if (prompt === dialog) prompt = null }
            dialog.show()
        }
    }

    private fun showDraft(item: LivePlaceDraft) {
        if (!visible || stopped) {
            pendingPlace = item
            return
        }
        val dialog = placeDialog(item, guide)
        prompt = dialog
        dialog.setOnDismissListener { if (prompt === dialog) prompt = null }
        dialog.show()
    }

    private fun createPlace(command: String) {
        if (ending || prompt != null) return
        val fix = freshPosition()
        archiveTurn()
        val target = LiveDiscussion.match(command, guide.liveCatalogue(), guide.state.value.cards) ?: lastTurn?.topic
        stopLive("Выбор фактов из разговора")
        pendingHistory = target to fix
        resumeHistory()
    }

    private var pendingHistory: Pair<LiveTopic?, Position?>? = null

    private fun resumeHistory() {
        if (!visible || stopped || prompt != null) return
        pendingPlace?.let { pendingPlace = null; showDraft(it); return }
        pendingHistory?.let { pendingHistory = null; showHistory(it.first,it.second) }
    }

    private fun cancelResearch() {
        selection.interrupt()
        search.stop()
        lookup?.cancel()
        delegation = ""
        if (activeId != 0 && !ending) page.evaluateJavascript("searchStopped($activeId)",null)
    }

    private fun receive(user: Boolean, delta: String) {
        if (delta.isEmpty() || user && search.attempted && delta.none { it.isLetterOrDigit() }) return
        selection.interrupt()
        val newInput = user && (!previousInput || placeCommandHandled || search.attempted || now()-lastSpeech > 3500)
        lastSpeech = now()
        if (newInput) {
            val searchingPrevious = search.attempted
            // A client delegation can precede the very first transcript delta.
            if (question.isNotBlank() || searchingPrevious || placeCommandHandled) delegation = ""
            archiveTurn()
            placeCommandHandled = false
            if (sendGps || share) gpsUpdate(true)
            search = QuestionSearch()
            links = emptySet()
            question = ""
            response = ""
            previousLookup = ""
            if (lookup?.isActive == true) {
                if (searchingPrevious && activeId != 0) page.evaluateJavascript("clearSearch($activeId)",null)
                lookup?.cancel()
            }
        }
        if (answerId.isEmpty()) {
            answerId = java.util.UUID.randomUUID().toString()
            turnTime = System.currentTimeMillis()
        }
        if (user) {
            spokenQuestion += delta
            question = spokenQuestion.takeLast(1200)
        } else {
            spokenAnswer += delta
            confirmArrival()
            response = spokenAnswer.takeLast(1600)
        }
        previousInput = user
        if (user && LiveKnowledge.stopSearch(question)) {
            placeCommandHandled = true
            cancelResearch()
            return
        }
        if (question.isNotBlank() && !placeCommandHandled && voicePlace.draft == null && !LiveDiscussion.command(question)) guide.liveTranscript(question,response)
        if (user) {
            if (com.artkashin.aiwalkingguide.voice.VoiceCommands.normalize(question) in
                setOf("стоп лайв","стоп лайф","лайв стоп","лайф стоп","стоп live","выключи лайв","выключи лайф")) {
                placeCommandHandled = true
                standby("Перехожу в ожидание")
            } else scheduleLookup()
        }
    }

    private suspend fun handlePlaceCommand(id: Int, text: String, token: String): Boolean {
        val editor = voicePlace
        val action = editor.action(text) ?: return false
        placeCommandHandled = true
        fun report(message: String) {
            if (activeId != id || ending || editor !== voicePlace) return
            lastSpeech = now()
            page.evaluateJavascript("placeReply($id," + JSONObject.quote(message) + "," + JSONObject.quote(token) + ")",null)
        }
        if (group.enabled) {
            report("Остановите трансляцию перед работой с личным черновиком.")
            return true
        }
        if (editor.saving) {
            report("Сохранение ещё идёт.")
            return true
        }
        when (action) {
            LivePlaceVoice.Action.CREATE -> {
                val catalogue = guide.liveCatalogue()
                val cards = if (share) guide.state.value.cards else emptyList()
                val named = LiveDiscussion.match(text,catalogue,cards)
                val target = named ?: lastTurn?.topic
                if (target == null || target.title.isBlank()) {
                    report("Сначала обсудим место. Назовите его и задайте вопрос.")
                    return true
                }
                val rows = if (share && named != null) withContext(Dispatchers.IO) {
                    runCatching { guide.liveHistory() }.getOrDefault(emptyList())
                } else recentTurns.toList()
                val turns = LivePlaceVoice.select(rows,target)
                if (turns.isEmpty()) {
                    report("В истории нет обсуждения «${target.title}». Сначала расскажите о месте.")
                    return true
                }
                val draft = LiveDiscussion.draft(turns,target,catalogue,cards,null)
                val brief = draft.answer.take(480).let { part ->
                    if (part.length == draft.answer.length) part
                    else part.substringBeforeLast('.',part.substringBeforeLast(' ')) + "."
                }
                report(editor.start(draft.copy(answer=brief)))
            }
            LivePlaceVoice.Action.SAVE -> editor.save(guide,::report)
            LivePlaceVoice.Action.REFINE -> {
                val draft = requireNotNull(editor.draft)
                if (LiveWeb.planProblem(guide.state.value) != null) {
                    report("Для отбора фактов нужна подключённая подписка ChatGPT. Можно продиктовать текст командой «Замени на».")
                } else try {
                    val facts = guide.extractFacts(draft,draft.title)
                    report(if (facts.isNullOrBlank()) "Дополнение не изменилось." else editor.start(draft.copy(answer=facts)))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { report("Не удалось выбрать новые факты. Черновик остался без изменений.") }
            }
            else -> report(editor.edit(action,text))
        }
        return true
    }

    private fun scheduleLookup() {
        val id = activeId
        if (search.stopped || search.attempted && lookup?.isActive == true) return
        lookup?.cancel()
        lookup = lifecycleScope.launch {
            delay(if (question.isBlank()) 2200L else 1050L)
            val text = question.trim()
            val token = delegation
            if (id!=activeId || ending || (token.isEmpty() && (text.isEmpty() || text==previousLookup))) return@launch
            if (placeCommandHandled) return@launch
            val reply = group.command(com.artkashin.aiwalkingguide.voice.VoiceCommands.normalize(text))
            if (reply != null) {
                delegation = ""
                placeCommandHandled = true
                page.evaluateJavascript("placeReply($id," + JSONObject.quote(reply) + "," + JSONObject.quote(token) + ")",null)
                return@launch
            }
            if (handlePlaceCommand(id,text,token)) {
                delegation = ""
                return@launch
            }
            if (rememberWalk) memory.observe(text)
            val known = if (share) withContext(Dispatchers.IO) { runCatching { guide.knownPlaces() }.getOrDefault(emptyList()) } else emptyList()
            ensureActive()
            previousLookup=text
            delegation = ""
            val context = contextFor(text,known)
            val item = context.getJSONArray("places").optJSONObject(0)
            val where = LiveGuide.asksWhere(text)
            val nearby = LiveGuide.nearby(context) ?: context.optJSONArray("nearby")?.optJSONObject(0)
            val turn = search
            val matched = item?.optBoolean("matched") == true
            val named = if (matched) item?.optString("title").orEmpty() else ""
            val previous = subject.ifBlank { lastSubject }
            val nextSubject = LiveWeb.subject(text, named, previous)
            val local = when {
                where -> nearby
                matched || text.contains("куда дальше",true) -> item
                nextSubject.isNotBlank() && nextSubject != subject -> null
                else -> nearby
            }
            if (where) subject = nearby?.optString("title").orEmpty()
            else if (text.isNotBlank()) subject = nextSubject.ifBlank {
                LiveKnowledge.followUp(text,previous).ifBlank { local?.optString("title").orEmpty() }
            }
            val route = turn.route(text,token,local,internet)
            val packet = JSONObject().put("token",token)
            if (local != null) packet.put("place",local)
            if (route == LookupRoute.CHECK_CARD) packet.put("checkCard",true)
            if (route == LookupRoute.NONE && token.isNotEmpty() && LiveKnowledge.localOnly(text))
                packet.put("notice","В локальной базе нет ответа. Поиск в сети не запускался.")
            if (where && nearby == null) packet.put("notice", when {
                freshPosition() == null -> "Нет свежей позиции. Не называй старое место. Проверьте геолокацию в Live."
                else -> "Рядом нет подтверждённого ориентира. Не угадывай здание по прошлым рассказам."
            })
            fun publish() {
                if (turn !== search || turn.stopped || id != activeId || ending || !isActive) return
                if (delegation.isNotEmpty()) {
                    packet.put("token",delegation)
                    delegation = ""
                }
                if (packet.length() == 1) return
                lastSpeech = now()
                val urls = packet.optJSONObject("web")?.optJSONArray("urls")
                links = buildSet {
                    packet.optJSONObject("place")?.optString("source")?.takeIf { it.startsWith("https://") }?.let { add(it) }
                    if (urls != null) for (i in 0 until urls.length()) add(urls.getString(i))
                }
                val sentToken = packet.optString("token")
                page.evaluateJavascript("guideResult($id,"+JSONObject.quote(packet.toString())+")") { delivered ->
                    if (delivered == "true" && turn === search && activeId == id &&
                        route == LookupRoute.CHECK_CARD && local != null) {
                        turn.offered(text,local,sentToken)
                    }
                }
            }
            if (route == LookupRoute.WEB && turn.claim()) {
                page.evaluateJavascript("searching($id,"+JSONObject.quote(token)+")",null)
                try {
                    val hint = LiveWeb.hint(text,subject,guide.liveCatalogue())
                    val state = searchSettings()
                    packet.put("model",state.model)
                    val identity = guide.account.preferenceIdentity()
                    fun checkPlan() {
                        val current = guide.state.value
                        LiveWeb.planProblem(current)?.let { throw LiveWeb.Failure(it,true) }
                        if (current.model != state.model || identity != guide.account.preferenceIdentity())
                            throw LiveWeb.Failure("Аккаунт или модель изменились. Задайте вопрос ещё раз.",true)
                    }
                    checkPlan()
                    val access = guide.account.access()
                    ensureActive()
                    val walk = if (rememberWalk) memory.snapshot(subject).apply {
                        val nearbyNames = context.optJSONArray("nearby")
                        if (nearbyNames != null && nearbyNames.length() > 0 && where)
                            put("landmarks",(0 until nearbyNames.length()).joinToString(" · ") {
                                WalkMemory.clean(nearbyNames.getJSONObject(it).getString("title"))
                            })
                    } else null
                    val languages = PlanSearch.languages(hint, freshPosition())
                    PlanSearch.collect(
                        languages,
                        search = { language, refinement ->
                            checkPlan()
                            PlanSearch.execute(LiveWeb.planRequest(searchHttp,access,state.model,text,hint,language,refinement,walk))
                        },
                        combine = { reports, previous ->
                            checkPlan()
                            PlanSearch.execute(LiveWeb.synthesisRequest(searchHttp,access,state.model,text,reports,
                                previous,languages,hint,walk),synthesis = true)
                        },
                        publish = { update ->
                            checkPlan()
                            turn.result = update
                            packet.put("web",update)
                            publish()
                        }
                    )
                    return@launch
                } catch (e: Exception) {
                    ensureActive()
                    turn.notice = LiveWeb.problem(e).reason
                }
            }
            ensureActive()
            turn.result?.let { cached ->
                // Repeated delegation may reuse the answer, but must not initiate another narration.
                packet.put("web", if (cached.has("phase")) JSONObject(cached.toString()).put("phase","cached") else cached)
            }
            turn.notice?.let {
                packet.remove("place")
                packet.remove("web")
                packet.put("webProblem",true).put("notice",it)
            }
            if (route == LookupRoute.DISABLED) packet.put("notice","Веб-поиск выключен. Используй только известные данные.")
            if (text.isEmpty() && token.isNotEmpty()) packet.put("notice","Не получен вопрос. Попроси повторить.")
            publish()
        }
    }

    private fun connect(id: Int, sdp: String) {
        val key = pendingKey ?: return
        pendingKey = null
        val call = try {
            LiveSession.create(http, String(key), sdp, contextFor("").toString(), arrivalCard, internet, group.enabled, recovery.replacement, address)
        } catch (_: Exception) {
            result(id, "", "Проверьте ключ проекта и доступ к микрофону.")
            return
        } finally {
            key.fill('\u0000')
        }
        request = call
        lifecycleScope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { LiveSession.exchange(call) }
                result(id, answer, "")
            } catch (e: LiveFailure) {
                result(id, "", e.message.orEmpty(),networkError = e.retryable)
            } catch (_: java.io.IOException) {
                if (isActive) result(id, "", "Нет ответа OpenAI.",networkError = true)
            } catch (_: Exception) {
                if (isActive) result(id, "", "Нет ответа OpenAI. Проверьте расход перед повтором.")
            } finally {
                if (request === call) request = null
            }
        }
    }

    internal fun stopLive(message: String) {
        selection.reset()
        group.stop()
        if (activeId == 0) {
            clearAttempt()
            if (!isDestroyed) page.evaluateJavascript("window.disarmed && disarmed("+JSONObject.quote(message)+")",null)
            return
        }
        if (ending) return
        ending = true
        lookup?.cancel()
        val id = activeId
        request?.cancel()
        page.evaluateJavascript("haltLive(" + JSONObject.quote(message) + ")", null)
        lifecycleScope.launch {
            delay(1800)
            if (id == activeId) {
                clearAttempt()
                if (prompt == null && pendingHistory == null && pendingPlace == null) finish()
            }
        }
    }

    private fun result(id: Int, sdp: String, error: String, networkError: Boolean = false) {
        if (!stopped && !ending && id == activeId) page.evaluateJavascript("answer($id, " + JSONObject.quote(sdp) + ", " + JSONObject.quote(error) + ",$networkError)", null)
    }

    override fun onResume() {
        super.onResume()
        stopped = false
        visible = true
        group.hostResumed()
        recoveryHint = ""
        resumeHistory()
        page.evaluateJavascript("window.setHidden && setHidden(false)", null)
    }

    override fun onPause() {
        visible = false
        group.hostPaused()
        page.evaluateJavascript("window.setHidden && setHidden(true)", null)
        super.onPause()
    }

    override fun onStop() {
        cancelProbe()
        if (!promoted || isFinishing) {
            group.stop()
            stopped = true
            pending?.deny()
            pending = null
            prompt?.dismiss()
            if (armed) stopLive("Разговор завершён")
        }
        super.onStop()
    }

    override fun onDestroy() {
        stopped = true
        clearAttempt()
        page.removeJavascriptInterface("Walk")
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        page.destroy()
        super.onDestroy()
    }
}
