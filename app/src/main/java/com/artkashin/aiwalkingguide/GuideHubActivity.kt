package com.artkashin.aiwalkingguide

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.*
import android.view.WindowManager
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.artkashin.aiwalkingguide.m02s.CaptureGate
import com.artkashin.aiwalkingguide.m02s.WalkCamera
import kotlinx.coroutines.*
import org.json.JSONObject

class GuideHubActivity : ComponentActivity() {
    private var runtime: HubRuntime?=null
    internal val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runtime?.answered()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream=android.media.AudioManager.STREAM_MUSIC
        val app=application as GuideApp
        val devices=intent.getBooleanExtra("glasses",false)
        val existing=if(devices) null else app.walk
        val resume=intent.getStringExtra("resume")
        if((resume!=null && existing?.ticket!=resume) ||
            (!devices && savedInstanceState!=null && existing==null)) {
            finish()
            return
        }
        runtime=(existing ?: HubRuntime(app,devices)).also { it.attach(this) }
    }
    override fun onResume() { super.onResume(); runtime?.resume(this) }
    override fun onPause() { runtime?.pause(this); super.onPause() }
    override fun onStop() { runtime?.stopWindow(this); super.onStop() }
    override fun onDestroy() { runtime?.detach(this); super.onDestroy() }
}

/** Service-owned while walking. The window can disappear without closing the peer. */
internal class HubRuntime(private val app: GuideApp, private val devices: Boolean) {
    val ticket=java.util.UUID.randomUUID().toString()
    private var screen: GuideHubActivity?=null
    private var service: GuideHubService?=null
    private val webContext=android.content.MutableContextWrapper(app)
    private var rendererGone=false
    private val main=Handler(Looper.getMainLooper())
    private val guide get()=app.guide
    private val options=WalkOptions.read(WalkOptions.store(app))
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val audio=HubAudio(app,devices || options.useGlasses)
    private val origin="https://appassets.androidplatform.net"
    private val network by lazy { LiveNetwork(app) { if(running) tick() } }
    private val model=options.model
    private val scene by lazy { HubScene(app,guide,scope,options.local,options.map,options.downloadMap) }
    private val camera by lazy { HubCamera(if(devices) requireNotNull(screen) else app,scope,scene::snapshot) { if(running && !devices) voice.shot(it) } }
    private val mcp by lazy { GuideTools(GuideMcp {
        scene.snapshot().put("glasses",camera.label).apply {
            camera.fresh()?.let { shot ->
                put("jpeg",shot.jpeg)
                put("frame",JSONObject().put("scene",shot.scene).put("age_ms",SystemClock.elapsedRealtime()-shot.takenAt))
            }
        }
    }) }
    private fun thermal()=if(Build.VERSION.SDK_INT>=29) app.getSystemService(PowerManager::class.java).currentThermalStatus else 0
    private val group: com.artkashin.aiwalkingguide.group.GroupHost by lazy {
        com.artkashin.aiwalkingguide.group.GroupHost(app,scope,{screen},
            evaluate={ if(loaded && !ended && !rendererGone) page.evaluateJavascript(it,null) },
            allowed={ running && visible && !ended && !devices && options.share },
            hot={thermal()>=3},prepareGroup={},
            endPrivateCall={voice.freshConversation()},notifyChange={ if(running) updateNotification() },walk=true,
            activeGuide={ if(voice.ready) voice.peerId else 0 })
    }
    private val voice: HubVoice by lazy { HubVoice(app,scope,guide,model,camera,scene,mcp,group,audio::signal,::send,options.share,options.useGlasses) }
    val broadcasting get()=group.enabled
    fun stopGroup()=group.stop()
    private fun updateNotification() {
        service?.update(listOfNotNull(
            group.notice.takeIf { it.isNotBlank() },
            if(micEnabled) (if(voice.ready) "Голос" else "Голос ждёт связи") else null,
            if(locating) "GPS" else null,
            if(bluetoothEnabled && videoReady) "M02S · видео" else null
        ).joinToString(" · ").ifEmpty { "Локальный гид" })
    }
    private lateinit var page: WebView
    private val token=Any()
    private var acquired=false
    private var running=false
    private var loaded=false
    private val created=SystemClock.elapsedRealtime()
    private var visible=false
    private var ended=false
    private var asked=false
    private var asking=false
    private var locating=false
    private var lastState=""
    private var nextPulse=0L
    var webPulses=0L
        private set
    private var bind=false
    private var keyDialog: android.app.AlertDialog?=null
    private var video: LiveVideo?=null
    private var videoAttempted=false
    private var videoReady=false
    private var photoAfter=0L
    private var videoLabel="Подключаю видео…"
    private val videoPermissions get()=blePermissions + when {
        Build.VERSION.SDK_INT>=33 -> listOf(NEARBY_WIFI_DEVICES)
        else -> listOf(ACCESS_FINE_LOCATION,ACCESS_COARSE_LOCATION)
    }
    private fun stopVideo(reason:String,allowPhoto:Boolean=false) {
        if(photoAfter!=0L) camera.stop("")
        photoAfter=if(allowPhoto) SystemClock.elapsedRealtime()+2500 else 0L
        video?.close()
        video=null
        videoReady=false
        videoLabel=reason
        if(loaded && !ended && !rendererGone) send("videoOff")
    }
    private fun videoTick(hot:Int) {
        if(!options.useGlasses || !visible) return
        if(hot>=2) { stopVideo("Пауза · телефон нагрелся"); return }
        if(!videoPermissions.all(::granted)) {
            stopVideo("Разрешите доступ к устройствам поблизости")
            return
        }
        if(video?.stale(SystemClock.elapsedRealtime())==true) stopVideo("Нет свежего видео · доступен повтор",allowPhoto=true)
        if(photoAfter!=0L && SystemClock.elapsedRealtime()>=photoAfter && voice.canSee) {
            camera.tick(true)
            return
        }
        if(videoAttempted) return
        videoAttempted=true
        video=LiveVideo(app,
            status={ videoLabel=it },
            ready={ videoReady=true; videoLabel="Получаю видео" },
            deliver={ image,done ->
                if(!visible || ended || !running || !voice.canSee || rendererGone) done()
                else page.evaluateJavascript("liveFrame(${voice.peerId},'$image');true") { done() }
            },
            fail={ reason -> stopVideo(reason,allowPhoto=reason.contains("RTSP") ||
                reason.contains("камере") || reason.contains("H.264") || reason.contains("Wi-Fi Direct") ||
                reason.contains("первого кадра") || reason.contains("Видео остановилось")) })
        video?.sending=true
        video?.start()
    }
    private fun granted(name: String)=app.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED
    fun answered() {
        asking=false
        startIfReady()
    }
    private val blePermissions get()=if(Build.VERSION.SDK_INT>=31) listOf(BLUETOOTH_SCAN,BLUETOOTH_CONNECT)
        else listOf(ACCESS_FINE_LOCATION)
    val narrationEnabled get()=model!=GuideVoice.LOCAL && options.stories && options.gps && (options.local || options.map)
    val micEnabled get()=model!=GuideVoice.LOCAL && granted(RECORD_AUDIO)
    val gpsEnabled get()=options.gps && (granted(ACCESS_FINE_LOCATION)||granted(ACCESS_COARSE_LOCATION)) &&
        LocationManagerCompat.isLocationEnabled(app.getSystemService(android.location.LocationManager::class.java))
    val bluetoothEnabled get()=options.useGlasses && blePermissions.all(::granted)
    private fun send(name: String,data: JSONObject=JSONObject()) {
        when(name) {
            "open" -> audio.bind(data.getInt("id"))
            "discard","close" -> audio.bind(0)
        }
        if(loaded && !ended && !rendererGone) page.evaluateJavascript("hub("+JSONObject.quote(name)+","+JSONObject.quote(data.toString())+")",null)
    }

    fun attach(host: GuideHubActivity) {
        screen=host
        webContext.baseContext=host
        if(!::page.isInitialized) createPage()
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        host.setContentView(page)
        if(!loaded) {
            val status=android.widget.TextView(host).apply {
                text=if(devices) "Проверяю очки…" else "Запускаю прогулку с GPT-Live…"
                textSize=19f
                setTextColor(android.graphics.Color.rgb(16,63,53))
                setBackgroundColor(android.graphics.Color.rgb(255,249,236))
                gravity=android.view.Gravity.CENTER
            }
            host.addContentView(status,android.view.ViewGroup.LayoutParams(-1,-1))
            fun checkPage() {
                if(ended || screen!==host) return
                if(loaded) { (status.parent as? android.view.ViewGroup)?.removeView(status); return }
                if(SystemClock.elapsedRealtime()-created>=8000) {
                    status.text="Экран не загрузился. Нажмите, чтобы вернуться. Проверьте Android System WebView."
                    status.setOnClickListener { end() }
                } else main.postDelayed({ checkPage() },100)
            }
            checkPage()
        }
        ViewCompat.setOnApplyWindowInsetsListener(page) { v,insets ->
            val b=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left,b.top,b.right,b.bottom)
            insets
        }
    }
    @SuppressLint("SetJavaScriptEnabled")
    private fun createPage() {
        page=WebView(webContext)
        page.isSaveEnabled=false
        page.settings.apply {
            javaScriptEnabled=true
            allowFileAccess=false
            allowContentAccess=false
            mediaPlaybackRequiresUserGesture=false
            setGeolocationEnabled(false)
        }
        page.webViewClient=object:WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView,request: WebResourceRequest)=true
            override fun shouldInterceptRequest(view: WebView,request: WebResourceRequest): WebResourceResponse {
                if(request.isForMainFrame && request.method=="GET" && request.url.toString()=="$origin/hub.html")
                    return WebResourceResponse("text/html","UTF-8",200,"OK",mapOf("Cache-Control" to "no-store"),app.assets.open("live/hub.html"))
                if(!request.isForMainFrame && request.method=="GET" && request.url.toString()=="$origin/group-processor.js")
                    return WebResourceResponse("application/javascript","UTF-8",app.assets.open("live/group-processor.js"))
                return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),java.io.ByteArrayInputStream(byteArrayOf()))
            }
            override fun onPageFinished(view: WebView,url: String) {
                if(ended || loaded || url!="$origin/hub.html") return
                loaded=true
                send("init",JSONObject().put("devices",devices).put("model",model.name)
                    .put("photos",options.useGlasses).put("group",options.share))
                startIfReady()
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                loaded=false
                rendererGone=true
                end()
                return true
            }
        }
        page.addJavascriptInterface(Bridge(),"Walk")
        page.loadUrl("$origin/hub.html")
    }
    private fun startIfReady() {
        if(!visible || !loaded || ended || asking || running || acquired) return
        if(!devices && model!=GuideVoice.LOCAL && !LiveKeyStore.present(app)) {
            if(keyDialog==null) {
                val host=screen ?: return
                send("issue",JSONObject().put("text","Нужен ключ GPT-Live"))
                keyDialog=askHubKey(host,scope) { ok ->
                    keyDialog=null
                    if(!ended) { if(ok) startIfReady() else end() }
                }
            }
            return
        }
        if(!asked) {
            asked=true
            val wanted=mutableSetOf<String>()
            if(!devices && Build.VERSION.SDK_INT>=33) wanted.add(POST_NOTIFICATIONS)
            if(!devices && model!=GuideVoice.LOCAL) wanted.add(RECORD_AUDIO)
            if(!devices && options.gps) wanted.addAll(listOf(ACCESS_COARSE_LOCATION,ACCESS_FINE_LOCATION))
            if(devices) wanted.addAll(blePermissions)
            else if(options.useGlasses) wanted.addAll(videoPermissions)
            if(wanted.any { !granted(it) }) {
                send("issue",JSONObject().put("text","Жду разрешения Android…"))
                asking=true
                screen?.permissions?.launch(wanted.toTypedArray())
                return
            }
        }
        val state=guide.state.value
        if(app.walk!=null || state.replay || app.live.current!=null || state.questionBusy || state.voice.enabled || !CaptureGate.device.acquire(token)) {
            send("issue",JSONObject().put("text","Завершите другой голосовой режим или GPS-реплей."))
            return
        }
        acquired=true
        if(devices) return begin()
        if(GuideHubService.allowed(app) && (micEnabled || gpsEnabled || bluetoothEnabled)) {
            app.walk=this
            try {
                checkNotNull(app.startForegroundService(GuideHubService.command(app,ticket)))
                return
            } catch(_:Exception) { app.walk=null }
        }
        foregroundOnly()
    }
    fun promoted(owner: GuideHubService) {
        service=owner
        send("background",JSONObject().put("active",true))
        begin()
    }
    fun foregroundOnly() {
        if(app.walk===this) app.walk=null
        if(!visible) return end()
        send("background",JSONObject().put("active",false))
        begin()
    }
    private fun begin() {
        running=true
        if(!devices) {
            guide.liveAudio(true)
            scene.start()
            network.start()
            if(options.share) group.startWithWalk()
            if(options.useGlasses && visible) screen?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        scope.launch { while(isActive && running) { tick(); delay(1000) } }
    }

    @SuppressLint("MissingPermission")
    private fun tick() {
        if(!running || (!visible && service==null)) return
        val hot=thermal()
        val online=!devices && network.online(false)
        if(!devices) {
            val now=SystemClock.elapsedRealtime()
            if(now>=nextPulse && service!=null) {
                nextPulse=now+5000
                page.evaluateJavascript("typeof hub === 'function' && !closed") {
                    if(it=="true" && running) webPulses++
                }
            }
            val gps=gpsEnabled
            if(gps!=locating) { locating=gps; scene.locate(gps) }
            scene.checkLocation()
            scene.updateMap(online && hot<3)
            if(hot>=3) { voice.suspendMic(); voice.stop("Пауза · телефон нагрелся") }
            else voice.tick(online,granted(RECORD_AUDIO))
            voice.guideTick(narrationEnabled,hot>=3)
        }
        if(!devices) videoTick(hot)
        else when {
            !blePermissions.all(::granted) -> camera.stop("Нет разрешения Bluetooth")
            hot>=2 -> camera.stop("Пауза · нагрев")
            !runCatching { app.getSystemService(BluetoothManager::class.java).adapter?.isEnabled==true }.getOrDefault(false) ->
                camera.stop("Bluetooth выключен")
            else -> camera.tick(!devices && voice.canSee && online,bind)
        }
        bind=false
        val status=JSONObject().put("glasses",camera.label).put("paired",WalkCamera.remembered(app))
            .put("linked",camera.ready).put("sound",audio.status())
        if(!devices) {
            val glasses=if(photoAfter!=0L && camera.ready) "$videoLabel · доступно фото по команде «Гид, посмотри»" else videoLabel
            status.put("glasses",glasses).put("linked",videoReady).put("retryVideo",options.useGlasses && video==null)
            updateNotification()
            val data=scene.snapshot()
            status.put("blocked",voice.blocked).put("input",voice.inputStatus()).put("scene",data).put("location",when {
                !options.gps -> "Выключен в настройках прогулки"
                !granted(ACCESS_FINE_LOCATION) && !granted(ACCESS_COARSE_LOCATION) -> "Разрешите геопозицию в Android"
                !locating -> "Включите геолокацию телефона"
                !granted(ACCESS_FINE_LOCATION) -> "В Android разрешена только примерная позиция"
                else -> scene.gpsMessage
            })
                .put("hasStory",voice.hasStory).put("tour",voice.tourStatus).put("voice",voice.label).put("detail",voice.detail()).put("ready",voice.ready)
                .put("online",online).put("hasFrame",videoReady)
        }
        if(status.toString()!=lastState) { lastState=status.toString(); send("state",status) }
    }

    private fun ui(action: () -> Unit) {
        main.post { if(!ended && (visible || service!=null)) action() }
    }
    private inner class Bridge {
        @JavascriptInterface fun playPcm(id:Int,rate:Int,seq:Int,data:String)=audio.offer(id,rate,seq,data)
        @JavascriptInterface fun audioReady(id:Int,seq:Int)=audio.ready(id,seq)
        @JavascriptInterface fun retryVoice()=ui {
            if(running && visible && !devices && micEnabled && voice.blocked) voice.stop("Переподключаю голос")
        }
        @JavascriptInterface fun output(id:Int,active:Boolean)=ui {
            if(running && !devices) voice.output(id,active)
        }
        @JavascriptInterface fun videoFailed(id:Int)=ui {
            if(running && !devices && voice.peerId==id) stopVideo("Не удалось передать видео · голос доступен",allowPhoto=true)
        }
        @JavascriptInterface fun retryVideo()=ui {
            if(running && !devices && visible && options.useGlasses && video==null) {
                if(photoAfter!=0L)stopVideo("Подключаю видео…")
                videoAttempted=false
                tick()
            }
        }
        @JavascriptInterface fun testReply()=ui { if(running && visible && !devices && micEnabled) voice.testReply() }
        @JavascriptInterface fun testSound()=ui { if(running) audio.test() }
        @JavascriptInterface fun stop() = ui { end() }
        @JavascriptInterface fun pair() = ui { if(running && devices) { bind=true; tick() } }
        @JavascriptInterface fun offer(id: Int,sdp: String)=ui { if(running && !devices) voice.offer(id,sdp) }
        @JavascriptInterface fun connected(id: Int, images: Boolean)=ui { if(running && !devices) {
                voice.connected(id,images)
                if(voice.peerId==id && options.useGlasses && !images) stopVideo("Live принял только голос")
            } }
        @JavascriptInterface fun lost(id: Int, code: String)=ui {
            if(running && !devices) voice.lost(id,when(code) {
                "mic" -> "Микрофон недоступен"
                "audio" -> "Нет воспроизведения · проверьте звук"
                "auth" -> "GPT-Live · не удалось открыть сеанс"
                "protocol" -> "Ошибка обработки голосового события"
                "closed" -> "GPT-Live завершил сеанс"
                "uplink" -> "WebRTC не отправляет звук"
                "channel" -> "Канал GPT-Live закрылся"
                else -> "Связь потеряна"
            },permanent=code=="auth" || code=="protocol",
                transport=code in setOf("network","channel","closed","uplink"))
        }
        @JavascriptInterface fun groupAction(action:String)=ui {
            if(options.share && visible && running && !devices && action in setOf("Start","Invite","Voice","Pause","Stop"))
                group.action(action)
        }
        @JavascriptInterface fun groupFrame(id:Int,epoch:Int,data:String)=group.frame(id,epoch,data)
        @JavascriptInterface fun groupFailure(epoch:Int)=ui { group.failure(epoch) }
        @JavascriptInterface fun placeStory(key:String)=ui {
            if(running && !devices && visible && key.length<=120) voice.placeStory(key)
        }
        @JavascriptInterface fun skipStory()=ui { if(running && !devices) voice.skipStory() }
        @JavascriptInterface fun storyDone(id:Int,ticket:Int)=ui {
            if(running && !devices) voice.storyDone(id,ticket)
        }
        @JavascriptInterface fun answerFailed(id:Int,turn:Int)=ui {
            if(running && !devices) voice.answerDone(id,turn,failed=true)
        }
        @JavascriptInterface fun storyFailed(id:Int,ticket:Int)=ui {
            if(running && !devices) voice.storyDone(id,ticket,failed=true)
        }
        @JavascriptInterface fun answerDone(id:Int,turn:Int)=ui {
            if(running && !devices) voice.answerDone(id,turn)
        }
        @JavascriptInterface fun remember(id: Int,text: String)=ui { if(running && !devices) voice.remember(id,text) }
        @JavascriptInterface fun tool(id: Int,call: String,name: String,args: String)=ui {
            if(running && !devices) voice.invoke(id,call,name,args)
        }
    }
    fun resume(host: GuideHubActivity) {
        if(screen!==host || ended) return
        visible=true
        startIfReady()
        if(running && !devices) {
            group.hostResumed()
            if(options.useGlasses) host.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if(running) tick()
    }
    fun pause(host: GuideHubActivity) {
        if(screen===host) {
            visible=false
            if(running && !devices) {
                if(photoAfter!=0L)camera.stop("")
                group.hostPaused()
            }
        }
    }
    fun stopWindow(host: GuideHubActivity) {
        if(screen!==host) return
        if(host.isFinishing || (running && app.walk!==this)) end()
        else if(running && !devices && options.useGlasses) {
            stopVideo("Видео на паузе")
            videoAttempted=false
        }
    }
    private fun removeWindow() {
        if(running && !devices) group.windowRemoved()
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        webContext.baseContext=app
        screen=null
        visible=false
    }
    fun detach(host: GuideHubActivity) {
        if(screen!==host) return
        removeWindow()
        if(app.walk!==this || host.isFinishing) end()
    }
    fun end() {
        if(ended) return
        if(running) {
            running=false
            if(!devices) {
                stopVideo("")
                group.stop()
                network.stop()
                voice.stop("")
                scene.stop()
                guide.liveAudio(false)
            }
            camera.stop("")
        }
        ended=true
        keyDialog?.dismiss()
        keyDialog=null
        audio.close()
        scope.cancel()
        if(acquired) scope.coroutineContext[Job]!!.invokeOnCompletion { CaptureGate.device.release(token) }
        if(app.walk===this) app.walk=null
        service?.retire()
        service=null
        main.removeCallbacksAndMessages(null)
        screen?.finish()
        removeWindow()
        if(!rendererGone) page.removeJavascriptInterface("Walk")
        page.destroy()
    }
}
