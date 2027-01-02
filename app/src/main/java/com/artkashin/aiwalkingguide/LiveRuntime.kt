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
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import android.webkit.*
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


/**
 * One main-thread Live session. Its window can disappear while the started
 * service continues to run the same recognition, media, GPS and group jobs.
 * Never put the key, media stream or state of an armed walk in a Bundle.
 */
internal class LiveRuntime(private val app: GuideApp, private val edition: Boolean = false) {
    private var video: LiveVideo? = null
    private var useVideo = false
    private var pickDevice = false
    private var broadcast = false
    private var waitingVideo = false

    private fun startVideo() {
        val host = screen ?: return stopLive("Откройте Live")
        video = LiveVideo(host,
            status = { page.evaluateJavascript("statusText(" + JSONObject.quote(it) + ")", null) },
            ready = {
                if (visible) openTurn(null) else waitingVideo = true
            },
            deliver = { image, done ->
                if (!visible || ending || activeId == 0 || interrupted || thermalLevel() >= 2) done()
                else {
                    page.evaluateJavascript("glassesFrame($activeId,'$image','{\"age\":0}');true") { done() }
                }
            },
            fail = { stopLive("$it · можно запустить Live без видео") })
        video?.start(pickDevice)
    }

    private val origin = "https://appassets.androidplatform.net"
    private val guide get() = app.guide
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(app.mainLooper)
    private var screen: LiveWalkActivity? = null
    private val webContext = MutableContextWrapper(app)
    internal lateinit var page: WebView
        private set
    private var disposed = false
    private var rendererGone = false
    private val closingWindow get() = screen?.isFinishing == true
    internal val callActive get() = activeId != 0
    private val retained get() = app.live.current === this
    private fun runOnUiThread(block: () -> Unit) {
        main.post { if (!disposed && !rendererGone) block() }
    }

    private val group by lazy {
        com.artkashin.aiwalkingguide.group.GroupHost(app, scope, { screen },
            evaluate = { if (!disposed && !rendererGone) page.evaluateJavascript(it,null) },
            allowed = { (!edition || (broadcast && readyAt != 0L)) && !(plan != null && (armed || askingMic || askingLocation)) && !(glassesMode && (armed || askingGlasses || deferredGlasses)) && visible && !stopped && !ending && !closingWindow && !keyBusy && prompt == null &&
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
                if (!edition && activeId != 0) standby("Личный разговор завершён. Группа услышит следующий.")
            },
            endPrivateCall = { standby("Личный разговор закрыт. Снова скажите «Гид».") },
            notifyChange = { app.live.refresh(this@LiveRuntime) },
            walk = edition, activeGuide = if (edition) ({ activeId }) else null)
    }
    internal val groupNotice get() = group.notice
    internal fun stopGroup() = group.stop()

    private var pending: PermissionRequest? = null
    private var askingLocation = false
    private var askingMic = false
    private var askingNotifications = false

    internal fun mediaPermission(host: LiveWalkActivity, allowed: Boolean) {
        if (screen !== host) return
        val request = pending ?: return
        pending = null
        if (allowed && armed && !ending && !closingWindow && !disposed &&
            (visible || request.resources.singleOrNull() == PermissionRequest.RESOURCE_AUDIO_CAPTURE && promoted))
            request.grant(request.resources)
        else request.deny()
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
    private var glassesMode = false
    private var catalogMode = false
    private var plan: PlanMode? = null
    private var planVersion = 0L
    private var turns: PlanTurns? = null
    private fun samePlan(): Boolean {
        val state = guide.state.value
        return guide.account.accountVersion == planVersion && state.connected && state.planEnabled &&
            !state.accountNeedsLogin && !state.replay
    }
    private var allowMapRequest = false
    private var catalog: LiveToolCatalog? = null
    private var realtimeCatalog: RealtimeCatalog? = null
    private var mapRequest: LiveMapRequest? = null
    private var lastFrameAt: Long? = null
    private var glasses: LiveGlasses? = null
    private var askingGlasses = false
    private var deferredGlasses = false
    private var glassesDeadline = 0L
    private var immediate = false
    private var address = LiveAddress.LOCAL
    private var shutterTicket = -1
    private var shutterPermit: CompletableDeferred<Boolean>?=null
    private var shutterExpires=0L
    private var addressJob: Job? = null
    private var addressInput: Channel<AddressSample>? = null
    private var interrupted = false
    private val network by lazy { LiveNetwork(app) { checkLink() } }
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
        com.artkashin.aiwalkingguide.tour.PhoneLocation(app, { p ->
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
    private fun hasLocation() = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
        app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
    internal fun locationPermission(host: LiveWalkActivity) {
        if (host !== screen || !askingLocation) return
        askingLocation = false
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
        if (plan?.realtime == true) {
            if (glassesMode) freshPosition()?.let(::loadNearby)
            return
        }
        if (turns != null || readyAt == 0L || activeId == 0 || ending) return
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
    private val wake by lazy { LiveWake(app) }
    private var lookup: Job? = null
    private var search = QuestionSearch()
    private var pendingPlace: LivePlaceDraft? = null
    private var topic: LiveTopic? = null
    private var turnTime = 0L
    private var spokenQuestion = ""
    private var spokenAnswer = ""
    private var pendingArrival: Poi? = null
    private var captureToken: Any? = null
    private val ownsCapture get() = captureToken != null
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
    internal fun micPermission(host: LiveWalkActivity, allowed: Boolean) {
        if (host !== screen || !askingMic) return
        askingMic = false
        if (allowed && !stopped) arm() else page.evaluateJavascript("statusText('Разрешите микрофон для локальной команды.')", null)
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private var monitor: Job? = null
    internal fun notificationPermission(host: LiveWalkActivity, allowed: Boolean) {
        if (host !== screen || !askingNotifications) return
        askingNotifications = false
        if (!stopped) {
            background = allowed && LiveAudioService.notificationsAvailable(app)
            askKey()
        }
    }

    private fun thermalLevel(): Int = if (Build.VERSION.SDK_INT >= 29)
        app.getSystemService(PowerManager::class.java).currentThermalStatus else 0

    private fun closeAddress() {
        shutterPermit?.complete(false)
        shutterPermit=null
        addressInput?.cancel()
        addressInput = null
        addressJob?.cancel()
        addressJob = null
    }

    private fun closeGlasses() {
        waitingVideo = false
        video?.close()
        video = null
        mapRequest?.call?.cancel()
        mapRequest = null
        lastFrameAt = null
        catalog = null
        realtimeCatalog = null
        glasses?.close()
        glasses = null
        glassesDeadline = 0L
        screen?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun endTurn() {
        if (glassesMode || edition) closeGlasses()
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
        if (disposed) return
        recovery.reset()
        deferredGlasses = false
        askingGlasses = false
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
        val recorder = turns?.close() ?: wakeJob
        turns = null
        plan = null
        recorder?.cancel()
        wakeJob = null
        endTurn()
        glassesMode = false
        catalogMode = false
        allowMapRequest = false
        memory = WalkMemory()
        monitor?.cancel()
        monitor = null
        promoted = false
        app.live.release(this)
        linkedWalk=null
        // Vosk releases AudioRecord on its worker after the last blocking read.
        // Another owner must not change the Bluetooth route before that point.
        captureToken?.let { token ->
            captureToken = null
            if (recorder == null) CaptureGate.device.release(token)
            else recorder.invokeOnCompletion { CaptureGate.device.release(token) }
        }
        if (screen == null) dispose()
    }

    private var keyBusy = false
    private var saved = false

    private fun keyAction(error: String, action: () -> String?) {
        if (stopped || activeId != 0 || prompt != null || keyBusy) return
        keyBusy = true
        scope.launch {
            val value = try {
                withContext(Dispatchers.IO) { action() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!stopped) page.evaluateJavascript("statusText(" + JSONObject.quote(error) + ")", null)
                null
            }
            saved = withContext(Dispatchers.IO) { LiveKeyStore.present(app) }
            keyBusy = false
            if (screen==null || stopped || closingWindow || disposed) return@launch
            val mode = LiveAddress.LOCAL.mode
            page.evaluateJavascript("keyState($saved,'$mode')", null)
            if (value != null && !armed && plan == null) requestMic()
        }
    }

    private fun requestMic() {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askingMic = true
            screen?.mic?.launch(Manifest.permission.RECORD_AUDIO)
        } else arm()
    }

    private fun arm(requestLocation: Boolean = true) {
        if (armed || stopped || closingWindow || screen == null) return
        if (plan != null && (!samePlan() || group.enabled))
            return stopLive("Проверьте вход в ChatGPT и отключите группу.")
        if (needsLocation) {
            val enabled = androidx.core.location.LocationManagerCompat.isLocationEnabled(app.getSystemService(android.location.LocationManager::class.java))
            val precise = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            if (requestLocation && enabled && !precise) {
                askingLocation = true
                screen?.locationPermission?.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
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
        if (edition && useVideo) {
            if (!visible) { deferredGlasses = true; return }
            if (thermalLevel() >= 2) return stopLive("Дайте телефону остыть")
            val permissions = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 31) permissions.addAll(listOf(
                Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
            if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            else permissions.addAll(listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            val missing = permissions.filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                askingGlasses = true
                screen?.glassesPermission?.launch(missing.toTypedArray())
                return
            }
        }
        if (glassesMode) {
            val host = screen ?: return
            if (group.enabled || !share || !sendGps || thermalLevel() >= 2) {
                page.evaluateJavascript("statusText('Нужны точный GPS, данные прогулки и личный режим. При нагреве дайте телефону остыть.')", null)
                return
            }
            if (!visible) { deferredGlasses = true; return }
            if (Build.VERSION.SDK_INT >= 31) {
                val missing = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                    .filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isNotEmpty()) {
                    askingGlasses = true
                    host.glassesPermission.launch(missing.toTypedArray())
                    return
                }
            }
        }
        page.evaluateJavascript("activeOptions($sendGps,$background)",null)
        val token = Any()
        if(!CaptureGate.device.acquire(token)) {
            page.evaluateJavascript("startDenied();statusText('Микрофон занят другим режимом.')",null)
            return
        }
        captureToken = token
        arrivals=LiveArrivals()
        reviewRequired=guide.state.value.planEnabled
        trackingWalk=guide.state.value.active
        linkedWalk=if(trackingWalk) guide.sessionKey() else null
        armed = true
        page.evaluateJavascript("waiting('Запускаю голосовой режим…',false)", null)
        if (!background) audioReady() else try {
            app.live.start(app,this)
        } catch (_: Exception) {
            stopLive("Проверьте разрешения микрофона и уведомлений.")
        }
    }

    internal fun glassesPermission(host: LiveWalkActivity, allowed: Boolean) {
        if (host !== screen || !askingGlasses) return
        askingGlasses = false
        if (allowed && !stopped && (glassesMode || edition)) arm(false)
        else page.evaluateJavascript("statusText('Для M02S нужен доступ к устройствам поблизости.')",null)
    }

    private fun glassesAllowed() = glassesMode && armed && !ending && !stopped && visible &&
        !closingWindow && !interrupted && !group.enabled && share && sendGps && hasLocation() &&
        thermalLevel() < 2 && readyAt != 0L && activeId != 0 && now() < glassesDeadline

    // Called at shutter time. The BLE transfer never changes this position or its candidates.
    private fun shutterContext(selection: Set<LiveToolCatalog.Tool> = LiveToolCatalog.Tool.entries.toSet()): JSONObject? {
        val point = freshPosition()
        if (point != null) loadNearby(point)
        val local = if (LiveToolCatalog.Tool.LOCAL in selection) contextFor("",cached) else JSONObject()
        val tools = catalog ?: return LiveGuide.nearby(local)
        val input = LiveToolCatalog.Input(point,local,now())
        val result = tools.read(input,selection)
        if (allowMapRequest && point != null && glassesAllowed() &&
            result.getJSONObject("osm").optString("status") == "outside") {
            allowMapRequest = false
            val fetch = LiveMapRequest(http,point)
            mapRequest = fetch
            tools.loading()
            scope.launch {
                val data = withContext(Dispatchers.IO) { runCatching { fetch.run() }.getOrNull() }
                if (mapRequest === fetch && catalog === tools && glassesAllowed()) {
                    mapRequest = null
                    tools.loaded(data)
                }
            }
            return tools.read(input)
        }
        return result
    }

    private fun chooseGlasses() {
        val host = screen ?: return stopLive("Откройте Live")
        page.evaluateJavascript(if (plan != null) "waiting('Подключаю M02S · ChatGPT OAuth',false)"
            else "waiting('Подключаю M02S. Платный разговор ещё не начат.',false)",null)
        glasses = LiveGlasses(scope,
            ready = {
                if (armed && visible && !ending && !stopped && !group.enabled && thermalLevel() < 2) openTurn(null)
                else stopLive("Запуск M02S отменён")
            },
            canCapture = { glassesAllowed() },
            nearby = { shutterContext() },
            deliver = { image, takenAt, card ->
                if (glassesAllowed()) {
                    val stamp = now()
                    val packet = JSONObject().put("age",(stamp-takenAt) / 1000)
                    val tools = catalog
                    if (tools != null && card != null) {
                        lastFrameAt = takenAt
                        val frame = tools.read(LiveToolCatalog.Input(null,JSONObject(),stamp,lastFrameAt),
                            setOf(LiveToolCatalog.Tool.CAMERA))
                        card.put("m02s",frame.get("m02s"))
                        packet.put("scene",card).put("card",card.opt("local") ?: JSONObject.NULL)
                    } else packet.put("card",card ?: JSONObject.NULL)
                    if (plan == PlanMode.REALTIME_CAMERA) {
                        if (samePlan() && card != null) realtimeCatalog?.frame(card,image)
                        else stopLive("Realtime · снимок отменён")
                    } else if (plan == PlanMode.PHOTO) {
                        if (card != null) turns?.frame(PlanTurns.Shot(image,takenAt,card))
                    } else page.evaluateJavascript("glassesFrame($activeId,'$image'," + JSONObject.quote(packet.toString()) + ")",null)
                }
            },
            error = { stopLive("M02S · " + it) },
            compact = plan == PlanMode.REALTIME_CAMERA
        )
        glasses?.choose(host)
    }

    private fun waitForWake() {
        if (!armed || ending || activeId != 0) return
        recovery.reset()
        lastHint=""
        app.live.refresh(this@LiveRuntime)
        page.evaluateJavascript("waiting('Готовлю микрофон…')", null)
        wakeJob = scope.launch {
            try {
                wake.listen {
                    val text=if (autoTour) "Автоэкскурсия · соединения нет" else "Скажите «Гид» · соединения нет"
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
        if (plan != null || glassesMode || !armed || ending || stopped || closingWindow) {
            clearAttempt()
            if (!disposed) page.evaluateJavascript("disarmed('Разговор завершён')",null)
            return
        }
        // Keep the walk and the foreground service. Release everything owned by this connection.
        recovery.lost(id,transport && !group.privatePause,now(),readyAt)
        recoveryHint = ""
        selection.interrupt()
        endTurn()
        app.live.refresh(this@LiveRuntime)
        retryConnection(id)
    }

    private fun retryConnection(id: Int, manual: Boolean = false) {
        if (!armed || !recovering || id != recovery.id || stopped || ending || closingWindow ||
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
        addressJob = scope.launch {
            try {
                wake.classify(input,ready,photo={ ticket,allowed ->
                    if(input===addressInput && ticket==shutterTicket && glassesAllowed()) {
                        val permit=shutterPermit
                        if(permit!=null && permit.complete(allowed) && allowed && plan!=PlanMode.REALTIME_CAMERA)
                            glasses?.start()
                    }
                }) { ticket,accepted ->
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

    private fun startTurns(model: String) {
        val id = activeId
        val photos = glassesMode
        readyAt = now()
        glassesDeadline = readyAt + 180000L
        screen?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.evaluateJavascript("startTurns($id,$photos," + JSONObject.quote(model) + ")",null)
        val session = PlanTurns(scope,guide,model,searchHttp,
            allowed = { activeId == id && visible && armed && !ending && !stopped && !group.enabled &&
                samePlan() && guide.state.value.model == model && now() < glassesDeadline &&
                (!photos || glassesAllowed()) },
            listen = wake::question,
            take = if (photos) ({ glasses?.start(); Unit }) else null,
            update = { status, ready, question, answer, shot ->
                val data = JSONObject().put("status",status).put("ready",ready).put("question",question)
                    .put("answer",answer).put("jpeg",shot?.jpeg).put("osm",shot?.scene?.optJSONObject("osm"))
                page.evaluateJavascript("turnStatus($id," + JSONObject.quote(data.toString()) + ")",null)
            })
        turns = session
        if(!photos) session.ask(voice=true)
    }

    private fun openTurn(place: Poi?) {
        if (!armed || stopped || activeId!=0 || ending || starting?.isActive==true) return
        if (thermalLevel()>=3) return stopLive("Сильный нагрев. Сеанс остановлен.")
        val selectedProfile = if (place != null) profile() else null
        selection.interrupt()
        val recognizer = wakeJob
        starting = scope.launch {
            try {
                recognizer?.cancelAndJoin()
                wakeJob=null
                if (edition && address != LiveAddress.LOCAL) {
                    page.evaluateJavascript("waiting('Подключаю GPT-Live…',false)",null)
                } else if (plan?.turns != true) {
                    page.evaluateJavascript("waiting('Готовлю проверку слова «Гид» на телефоне…',false)",null)
                    prepareAddress()
                }
                if (catalogMode) {
                    val layer = withContext(Dispatchers.IO) {
                        runCatching { app.assets.open("places/osm-odense.json").bufferedReader().use {
                            OsmPoints.odense(it.readText())
                        } }.getOrNull()
                    }
                    ensureActive()
                    if (!armed || stopped || ending || !visible) return@launch stopLive("Запуск каталога отменён")
                    catalog = LiveToolCatalog(layer)
                }
                val route = plan
                val model = if (route?.turns == true) searchSettings().model else ""
                val secret = when {
                    route == null -> withContext(Dispatchers.IO) { LiveKeyStore.read(app) }
                    route.turns -> null
                    else -> guide.account.access()
                }
                ensureActive()
                if (!armed || stopped) return@launch
                if (route != null && (!samePlan() || plan != route || !visible || group.enabled))
                    return@launch stopLive("Проверка ChatGPT отменена.")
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
                pendingKey=secret?.toCharArray()
                guide.liveAudio(true)
                app.live.refresh(this@LiveRuntime)
                lastSpeech=now()
                if (route?.turns == true) return@launch startTurns(model)
                val title=JSONObject.quote(place?.title?.take(120).orEmpty())
                page.evaluateJavascript("beginWalk($activeId,$title,'"+address.mode+"',$arrivalTicket,${glassesMode || useVideo},$catalogMode,${route != null},${route?.realtime == true})",null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stopLive(if (plan != null) LiveWeb.problem(e).reason
                    else if (address == LiveAddress.LOCAL) "Не удалось запустить Live с проверкой на телефоне. Микрофон отключён."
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
        selection.prepare(scope,now(),settings,nearby) { place ->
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

    private fun loadNearby(point: Position) {
        if (share && cacheJob?.isActive!=true && (cachedAround?.distance(point) ?: 9999.0)>500) {
            cachedAround=point
            cacheJob=scope.launch {
                cached=withContext(Dispatchers.IO) { runCatching { guide.cachedLivePlaces(point) }.getOrDefault(emptyList()) }
            }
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
        if (share && usable && point != null) loadNearby(point)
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
        val host = screen ?: return
        val dialog = AlertDialog.Builder(host).setTitle("Удалить ключ с телефона?")
            .setMessage("Для следующего разговора понадобится ключ. Привязка ChatGPT сохранится.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                prompt = null
                keyAction("Не удалось удалить ключ. Повторите попытку.") {
                    LiveKeyStore.forget(app)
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
        if (plan != null) {
            if (!samePlan()) return stopLive("В настройках гида войдите в ChatGPT и разрешите использование подписки.")
            requestMic()
            return
        }
        if (saved) {
            keyAction("Не удалось прочитать ключ. Удалите его с телефона и введите снова.") {
                LiveKeyStore.read(app)
            }
            return
        }
        val host = screen ?: return
        val field = EditText(host).apply {
            hint = "sk-…"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            filters = arrayOf(InputFilter.LengthFilter(600))
        }
        val pad = (24 * app.resources.displayMetrics.density).toInt()
        val dialog = AlertDialog.Builder(host).setTitle("Ключ проекта OpenAI")
            .setMessage("Ключ сохранится на телефоне в зашифрованном виде. На разблокированном телефоне его можно использовать без повторного ввода. " +
                if (glassesMode || useVideo) "Платный разговор начнётся после подключения выбранных очков." else if (immediate) "Платный разговор начнётся сразу." else "Ожидание работает локально. Разговор Live оплачивается отдельно.")
            .setView(android.widget.FrameLayout(host).apply {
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
                LiveKeyStore.save(app, key)
                key
            }
        }
    }

    internal fun attach(host: LiveWalkActivity) {
        check(!disposed)
        screen?.takeIf { it !== host }?.let { old ->
            pause(old)
            removeWindow()
        }
        screen = host
        webContext.baseContext = host
        if (!::page.isInitialized) createPage()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPage() {
        page = WebView(webContext)
        page.isSaveEnabled = false
        page.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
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
                if (url == "$origin/walk.html") {
                    if (edition) page.evaluateJavascript("liveEdition(" + JSONObject.quote(app.packageManager.getPackageInfo(app.packageName,0).versionName.orEmpty()) + "," +
                        app.getSharedPreferences("live-edition",0).getBoolean("group",false) + ")",null)
                    keyAction("Не удалось проверить ключ.") { null }
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                rendererGone = true
                screen?.finish()
                clearAttempt()
                dispose()
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.isForMainFrame && request.method == "GET" && request.url.toString() == "$origin/walk.html") {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), app.assets.open("live/walk.html"))
                }
                if (!request.isForMainFrame && request.method == "GET" && request.url.toString() in
                    setOf("$origin/group-processor.js","$origin/address.js","$origin/sfu-worker.js")) {
                    val file = request.url.lastPathSegment!!
                    return WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), app.assets.open("live/$file"))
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
                if (stopped || !armed || ending || activeId == 0 || (!visible && !(promoted && needed == Manifest.permission.RECORD_AUDIO)) || pending != null || request.origin.toString().trimEnd('/') != origin) {
                    request.deny()
                } else if (app.checkSelfPermission(needed) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(request.resources)
                } else {
                    val host = screen ?: return request.deny()
                    if (!visible) return request.deny()
                    pending = request
                    host.permission.launch(needed)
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
        probe = scope.launch {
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
            if (visible && !stopped && !ending && (!edition || broadcast && action in setOf("Start","Invite","Stop")))
                this@LiveRuntime.group.action(action)
        }

        @JavascriptInterface fun groupOpus(id: Int, epoch: Int, track: Int, timestamp: Double, data: String) =
            this@LiveRuntime.group.opus(id,epoch,track,timestamp.toLong(),data)

        @JavascriptInterface fun groupFrame(id: Int, epoch: Int, data: String) =
            this@LiveRuntime.group.frame(id,epoch,data)

        @JavascriptInterface fun groupFailure(epoch: Int) = runOnUiThread {
            this@LiveRuntime.group.failure(epoch)
        }

        @JavascriptInterface fun back() = runOnUiThread { screen?.finish() }

        @JavascriptInterface fun audibleArrival(id: Int, ticket: Int) = runOnUiThread {
            if(id == activeId && id != 0 && !ending && ticket == arrivalTicket && pendingArrival != null) {
                audible=true
                confirmArrival()
            }
        }

        @JavascriptInterface fun transcript(id: Int, user: Boolean, delta: String) = runOnUiThread {
            if (activeId == id && id != 0 && !ending) receive(user, delta.take(1600))
        }

        // Stop new shutters immediately, without waiting for the server to confirm session.close.
        @JavascriptInterface fun stopGlasses(id: Int) = runOnUiThread {
            if ((glassesMode || edition) && id != 0 && id == activeId) closeGlasses()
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
                runCatching { screen?.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE)) }
            Unit
        }

        @JavascriptInterface fun disarm() = runOnUiThread { stopLive("Ожидание отключено") }

        @JavascriptInterface fun forgetKey() = runOnUiThread { confirmForget() }

        @JavascriptInterface fun startEdition(camera: Boolean, choose: Boolean, groupAudio: Boolean, local: Boolean) = runOnUiThread {
            if (!edition || armed || stopped || !visible || keyBusy || prompt != null || askingMic || askingGlasses || deferredGlasses || activeId != 0) return@runOnUiThread
            useVideo = camera
            pickDevice = choose
            broadcast = groupAudio
            app.getSharedPreferences("live-edition",0).edit().putBoolean("group",broadcast).apply()
            address = if (local) LiveAddress.LOCAL else LiveAddress.LIVE
            immediate = true
            background = false
            sendGps = false
            share = false
            internet = false
            askKey()
        }

        @JavascriptInterface fun requestStart(pocket: Boolean, places: Boolean, web: Boolean, location: Boolean, auto: Boolean, now: Boolean, mode: String) = runOnUiThread {
            if (edition || armed || !visible || stopped || activeId != 0 || keyBusy || prompt != null || askingMic || askingNotifications || askingLocation || askingGlasses || deferredGlasses) return@runOnUiThread
            if (thermalLevel() >= 3) {
                page.evaluateJavascript("statusText('Сильный нагрев. Дайте телефону остыть перед запуском.')", null)
                return@runOnUiThread
            }
            cancelProbe()
            val selected = PlanMode.from(mode)
            if (selected == null && !PlanMode.isProjectMode(mode)) return@runOnUiThread
            if (selected != null && !selected.accepts(group.enabled,pocket,auto,now,location,places,web))
                return@runOnUiThread
            plan = selected
            planVersion = guide.account.accountVersion
            catalogMode = mode == "catalog" || mode == "catalog_online" || selected?.glasses == true
            allowMapRequest = mode == "catalog_online"
            glassesMode = mode == "m02s" || catalogMode
            if (glassesMode && (group.enabled || !places || !location || !now || auto || pocket)) {
                page.evaluateJavascript("statusText('Остановите группу и включите GPS и данные прогулки в настройках Live.')",null)
                return@runOnUiThread
            }
            if(screen==null) return@runOnUiThread
            immediate = now && !auto
            autoTour = auto
            sendGps = location && !group.enabled
            share = places && !group.enabled
            internet = web
            background = pocket
            if (pocket && Build.VERSION.SDK_INT >= 33 &&
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                askingNotifications = true
                screen?.notifications?.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (pocket && !LiveAudioService.notificationsAvailable(app)) {
                background = false
                askKey()
            } else askKey()
        }

        @JavascriptInterface fun addressSample(id: Int, ticket: Int, encoded: String) = runOnUiThread {
            if (address != LiveAddress.LOCAL || activeId != id || id == 0 || ending || stopped) return@runOnUiThread
            if(glassesMode) {
                shutterPermit?.complete(false)
                shutterPermit=CompletableDeferred()
                shutterTicket=ticket
                shutterExpires=now()+14000
            }
            if (interrupted || encoded.length != 43692 ||
                addressInput?.trySend(AddressSample(ticket,encoded))?.isSuccess != true)
                page.evaluateJavascript("addressResult($id,$ticket,false)",null)
        }

        @JavascriptInterface fun photoCommand(id:Int,ticket:Int,encoded:String)=runOnUiThread {
            if(id==activeId && id!=0 && glassesAllowed() && ticket==shutterTicket &&
                encoded.length in 43692..409600 && now()<shutterExpires)
                addressInput?.trySend(AddressSample(ticket,encoded,true))
            Unit
        }

        @JavascriptInterface fun nextTurn(id: Int, voice: Boolean) = runOnUiThread {
            if (id == activeId && id != 0 && plan?.turns == true) turns?.ask(voice)
            Unit
        }

        @JavascriptInterface fun talkNow() = runOnUiThread {
            if (!edition && plan == null && !glassesMode && visible && armed && !recovering && monitor?.isActive == true) openTurn(null)
        }

        @JavascriptInterface fun interrupted(id: Int, value: Boolean) = runOnUiThread {
            if (id == activeId && id != 0 && !ending) {
                this@LiveRuntime.interrupted = value
                if (!value) lastSpeech = now()
            }
        }

        @JavascriptInterface fun realtimeTool(id: Int, callId: String, name: String, args: String) = runOnUiThread {
            if (activeId != id || id == 0 || plan != PlanMode.REALTIME_CAMERA || !glassesAllowed() || !samePlan())
                return@runOnUiThread
            val controller=realtimeCatalog ?: return@runOnUiThread
            if(name!="take_photo") return@runOnUiThread controller.invoke(callId,name,args)
            val permit=shutterPermit
            scope.launch {
                val allowed=permit!=null && withTimeoutOrNull(4500) { permit.await() }==true
                if(controller===realtimeCatalog && activeId==id && glassesAllowed() && samePlan()) {
                    if(allowed && permit===shutterPermit && now()<shutterExpires) {
                        shutterPermit=null
                        controller.invoke(callId,name,args)
                    } else controller.invoke(callId,"denied",args)
                }
            }
            Unit
        }

        @JavascriptInterface fun offer(id: Int, sdp: String) {
            runOnUiThread {
                if (!armed || stopped || activeId != id || request != null || ending || pendingKey == null) return@runOnUiThread
                connect(id, sdp)
            }
        }

        @JavascriptInterface fun connected(id: Int) = runOnUiThread {
            if (activeId==id && id!=0 && !ending && readyAt == 0L) {
                group.attach(id)
                readyAt=now()
                lastSpeech=readyAt
                if (edition) {
                    screen?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    video?.sending = true
                    if (broadcast) group.startWithWalk()
                }
                if (glassesMode) {
                    glassesDeadline = readyAt + 180000L
                    screen?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (!glassesAllowed()) return@runOnUiThread stopLive("Камера M02S недоступна")
                    if (plan == PlanMode.REALTIME_CAMERA) {
                        realtimeCatalog = RealtimeCatalog(::now,
                            read = { tool -> shutterContext(setOf(tool)) ?: JSONObject().put("error","no_catalog") },
                            capture = { glasses?.start() },
                            result = { callId, data, image ->
                                if (activeId == id && glassesAllowed() && samePlan()) {
                                    val json = JSONObject().put("callId",callId).put("output",data).put("jpeg",image)
                                    page.evaluateJavascript("realtimeResult($id," + JSONObject.quote(json.toString()) + ")",null)
                                }
                            })
                    }
                }
                if (sendGps || share) gpsUpdate(true)
            }
        }

        @JavascriptInterface fun lost(id: Int, transport: Boolean) = runOnUiThread { lostConnection(id,transport) }

        @JavascriptInterface fun retry(id: Int) = runOnUiThread {
            if (visible) retryConnection(id,manual = true)
        }

        @JavascriptInterface fun done(id: Int, resume: Boolean) = runOnUiThread {
            if (id == activeId && id != 0) {
                if (!edition && plan == null && armed && !ending && resume && !stopped && !glassesMode) {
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
        if (useVideo) startVideo() else if (glassesMode) chooseGlasses() else if (immediate) openTurn(null) else waitForWake()
        if (!armed) return
        monitor = scope.launch {
            while (isActive) {
                val level=thermalLevel()
                if (level>=3) return@launch stopLive("Сильный нагрев. Сеанс остановлен. Дайте телефону остыть.")
                if (promoted && !LiveAudioService.notificationsAvailable(app))
                    return@launch stopLive("Уведомления отключены. Фоновый сеанс остановлен.")
                if (recovering) {
                    retryConnection(recovery.id)
                    delay(1000L)
                    continue
                }
                if (plan != null && !ending) {
                    if (!samePlan() || group.enabled || !visible) return@launch stopLive("Проверка ChatGPT завершена.")
                    if (readyAt != 0L && !glassesMode && turns == null && now() - readyAt >= 30000L)
                        return@launch stopLive("Проверка голоса · 30 секунд завершены")
                    if (turns != null && (now() >= glassesDeadline || turns?.model != guide.state.value.model))
                        return@launch stopLive("Сеанс по подписке завершён.")
                }
                if (glassesMode && !ending) {
                    if (level >= 2 || interrupted || !visible || !hasLocation() || group.enabled)
                        return@launch stopLive("Проверка M02S остановлена · проверьте связь, GPS и нагрев")
                    if (glassesDeadline != 0L && now() >= glassesDeadline)
                        return@launch stopLive("Три минуты с M02S завершены")
                }
                if (video != null && !ending) {
                    if (level >= 2) return@launch stopLive("Телефон нагрелся · Live остановлен")
                    if (video?.stale(now()) == true) return@launch stopLive("Нет свежего видео M02S")
                }
                checkLink(level)
                if (autoTour && !interrupted) detectArrival()
                if (activeId != 0 && !ending && !interrupted) {
                    if (sendGps || share) gpsUpdate()
                    if (!edition && plan == null && !glassesMode && readyAt!=0L && now()-lastSpeech >= 30000 && lookup?.isActive != true) standby("Пауза 30 секунд")
                }
                delay(if (activeId == 0) 3500L else 1500L)
            }
        }
    }

    private fun standby(message: String) {
        val id = activeId
        if (!armed || id==0 || ending) return
        page.evaluateJavascript("returnToStandby(" + JSONObject.quote(message) + ")", null)
        scope.launch {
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
                android.widget.Toast.makeText(app,"Не удалось записать историю Live",android.widget.Toast.LENGTH_LONG).show()
            }
        }
        answerId = ""
        spokenQuestion = ""
        spokenAnswer = ""
        settleArrival()
    }

    private fun showHistory(target: LiveTopic?, fix: Position?) {
        scope.launch {
            val rows = withContext(Dispatchers.IO) { runCatching { guide.liveHistory() }.getOrNull() }
            if (!visible || stopped || prompt != null) return@launch
            if (rows == null || rows.isEmpty()) {
                val note = if (rows == null) "Не удалось открыть историю Live" else "История Live пока пуста"
                page.evaluateJavascript("statusText(" + JSONObject.quote(note) + ")",null)
                return@launch
            }
            val dialog = screen?.historyDialog(guide, rows, target, fix, onClear = {
                links = emptySet()
                page.evaluateJavascript("clearHistoryView()",null)
            }) { showDraft(it) } ?: return@launch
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
        val dialog = screen?.placeDialog(item, guide) ?: return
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
                if (edition) stopLive("Live остановлен") else standby("Перехожу в ожидание")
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
        lookup = scope.launch {
            delay(if (question.isBlank()) 2200L else 1050L)
            val text = question.trim()
            val token = delegation
            if (id!=activeId || ending || (token.isEmpty() && (text.isEmpty() || text==previousLookup))) return@launch
            if (placeCommandHandled) return@launch
            val reply = if (edition) null else group.command(com.artkashin.aiwalkingguide.voice.VoiceCommands.normalize(text))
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
            val scene = catalog?.takeIf {
                glassesAllowed() && !LiveKnowledge.localOnly(text) && LiveToolCatalog.sceneQuestion(text)
            }?.read(LiveToolCatalog.Input(freshPosition(),context,now(),lastFrameAt))
            val route = if (scene != null && !LiveKnowledge.refreshRequested(text)) LookupRoute.LOCAL
                else turn.route(text,token,local,internet)
            val packet = JSONObject().put("token",token)
            if (scene != null) packet.put("scene",scene)
            val selected = if (scene == null || matched && !where) local else scene.optJSONObject("local")
            if (selected != null) packet.put("place",selected)
            if (route == LookupRoute.CHECK_CARD) packet.put("checkCard",true)
            if (route == LookupRoute.NONE && token.isNotEmpty() && LiveKnowledge.localOnly(text))
                packet.put("notice","В локальной базе нет ответа. Поиск в сети не запускался.")
            if (where && nearby == null && scene == null) packet.put("notice", when {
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
        val oauth = plan != null
        if (oauth && (!samePlan() || !visible || group.enabled || plan?.turns == true)) {
            key.fill('\u0000')
            return stopLive("Проверка ChatGPT отменена.")
        }
        if (plan?.realtime == true) {
            try { connectRealtime(id,String(key),sdp) } finally { key.fill('\u0000') }
            return
        }
        val call = try {
            LiveSession.create(http, String(key), sdp, if (oauth) "{}" else contextFor("").toString(),
                arrivalCard, internet, group.enabled || broadcast, recovery.replacement, address, catalogMode, plan=oauth)
        } catch (_: Exception) {
            result(id, "", if (oauth) "Ошибка подготовки ChatGPT OAuth. Ключ API не использован." else "Проверьте ключ проекта и доступ к микрофону.")
            return
        } finally {
            key.fill('\u0000')
        }
        request = call
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { LiveSession.exchange(call,plan=oauth) }
                result(id, answer, "")
            } catch (e: LiveFailure) {
                result(id, "", e.message.orEmpty(),networkError = !oauth && e.retryable)
            } catch (_: java.io.IOException) {
                if (isActive) result(id, "", "Нет ответа OpenAI.",networkError = !oauth)
            } catch (_: Exception) {
                if (isActive) result(id, "", if (oauth) "Нет подтверждения ChatGPT OAuth." else "Нет ответа OpenAI. Проверьте расход перед повтором.")
            } finally {
                if (request === call) request = null
            }
        }
    }

    private fun connectRealtime(id: Int, access: String, offer: String) {
        val mode = plan
        fun valid() = id == activeId && plan == mode && samePlan() && armed && visible &&
            !group.enabled && !stopped && !ending
        scope.launch {
            var stage = "доступ"
            try {
                if (!valid()) return@launch
                val mint = RealtimeSession.mint(http,access,mode == PlanMode.REALTIME_CAMERA,guide.account.preferenceIdentity())
                request = mint
                val call = withContext(Dispatchers.IO) { RealtimeSession.negotiate(http,mint,offer) }
                if (!valid() || request !== mint) return@launch
                stage = "WebRTC"
                request = call
                val sdp = withContext(Dispatchers.IO) { RealtimeSession.answer(call) }
                if (valid() && request === call) result(id,sdp,"")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (valid()) result(id,"",(e as? LiveFailure)?.message ?: "Realtime · $stage · нет подтверждения соединения.")
            } finally {
                if (id == activeId) request = null
            }
        }
    }

    internal fun stopLive(message: String) {
        if (disposed) return
        if (turns != null) {
            screen?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            clearAttempt()
            if (!disposed && !rendererGone) page.evaluateJavascript("endTurns(" + JSONObject.quote(message) + ")",null)
            return
        }
        if (glassesMode || edition) closeGlasses()
        selection.reset()
        group.stop()
        if (activeId == 0) {
            clearAttempt()
            if (!disposed && !rendererGone) page.evaluateJavascript("window.disarmed && disarmed("+JSONObject.quote(message)+")",null)
            return
        }
        if (ending) return
        ending = true
        lookup?.cancel()
        val id = activeId
        request?.cancel()
        page.evaluateJavascript("haltLive(" + JSONObject.quote(message) + ")", null)
        scope.launch {
            delay(1800)
            if (id == activeId) {
                // No confirmation from the renderer. Tear down the peer before
                // offering the microphone to a new walk or M02S.
                serviceLost()
            }
        }
    }

    private fun result(id: Int, sdp: String, error: String, networkError: Boolean = false) {
        if (!stopped && !ending && id == activeId) page.evaluateJavascript("answer($id, " + JSONObject.quote(sdp) + ", " + JSONObject.quote(error) + ",$networkError)", null)
    }

    internal fun resume(host: LiveWalkActivity) {
        if (screen !== host || disposed) return
        stopped = false
        visible = true
        if (deferredGlasses) {
            deferredGlasses = false
            if (glassesMode || edition) arm(false)
        }
        if (waitingVideo && armed && video != null) {
            waitingVideo = false
            openTurn(null)
        }
        group.hostResumed()
        recoveryHint = ""
        resumeHistory()
        page.evaluateJavascript("window.setHidden && setHidden(false)", null)
    }

    internal fun pause(host: LiveWalkActivity) {
        if (screen !== host || disposed) return
        visible = false
        if ((plan != null || glassesMode || edition && (activeId != 0 || starting?.isActive == true)) && armed) stopLive("Экран закрыт · сеанс завершён")
        group.hostPaused()
        page.evaluateJavascript("window.setHidden && setHidden(true)", null)
    }

    internal fun stopWindow(host: LiveWalkActivity) {
        if (screen !== host || disposed) return
        cancelProbe()
        // Handle both the short startForegroundService handoff and a promoted call.
        if (!retained || host.isFinishing) {
            stopped = true
            group.stop()
            cancelPermissions()
            prompt?.dismiss()
            if (armed) stopLive("Разговор завершён")
        }
    }

    private fun cancelPermissions() {
        askingGlasses = false
        deferredGlasses = false
        askingLocation = false
        askingNotifications = false
        askingMic = false
        val request = pending
        pending = null
        if (!rendererGone) request?.deny()
    }

    private fun removeWindow() {
        visible = false
        cancelPermissions()
        prompt?.dismiss()
        prompt = null
        group.windowRemoved()
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        webContext.baseContext = app
        screen = null
    }

    internal fun detach(host: LiveWalkActivity) {
        if (screen !== host) return
        removeWindow()
        if (!retained || host.isFinishing) clearAttempt()
    }

    internal fun serviceLost() {
        if (disposed) return
        // Unexpected destruction is terminal. Do not retry or fall back to a
        // foreground-only microphone. Destroy the peer even if JS is frozen.
        screen?.finish()
        clearAttempt()
        dispose()
    }

    private fun dispose() {
        if (disposed) return
        stopped = true
        disposed = true
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        if (screen != null) removeWindow()
        if (!rendererGone) page.removeJavascriptInterface("Walk")
        page.destroy()
    }
}
