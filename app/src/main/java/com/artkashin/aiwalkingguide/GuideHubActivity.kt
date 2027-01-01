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
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as GuideApp
        val setup=intent.getBooleanExtra("setup",false)
        val devices=intent.getBooleanExtra("glasses",false)
        val existing=if(setup || devices) null else app.walk
        val resume=intent.getStringExtra("resume")
        if((resume!=null && existing?.ticket!=resume) ||
            (!setup && !devices && savedInstanceState!=null && existing==null)) {
            finish()
            return
        }
        runtime=(existing ?: HubRuntime(app,setup,devices)).also { it.attach(this) }
    }
    override fun onResume() { super.onResume(); runtime?.resume(this) }
    override fun onPause() { runtime?.pause(this); super.onPause() }
    override fun onStop() { runtime?.stopWindow(this); super.onStop() }
    override fun onDestroy() { runtime?.detach(this); super.onDestroy() }
}

/** Service-owned while walking. The window can disappear without closing the peer. */
internal class HubRuntime(private val app: GuideApp, private val setup: Boolean, private val devices: Boolean) {
    val ticket=java.util.UUID.randomUUID().toString()
    private var screen: GuideHubActivity?=null
    private var service: GuideHubService?=null
    private val webContext=android.content.MutableContextWrapper(app)
    private var rendererGone=false
    private val main=Handler(Looper.getMainLooper())
    private val guide get()=app.guide
    private val prefs by lazy { app.getSharedPreferences("walk-hub",0) }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val origin="https://appassets.androidplatform.net"
    private val network by lazy { LiveNetwork(app) { if(running) tick() } }
    private val model by lazy { GuideVoice.valueOf(prefs.getString("model","AUTO")!!) }
    private val photos get()=prefs.getBoolean("photos",true)
    private val scene by lazy { HubScene(app,guide,scope,option("local"),option("map")) }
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
            allowed={ running && visible && !ended && !devices && !setup && model!=GuideVoice.LOCAL },
            hot={thermal()>=3},prepareGroup={voice.freshConversation()},
            endPrivateCall={voice.freshConversation()},notifyChange={ if(running) updateNotification() },walk=true)
    }
    private val voice: HubVoice by lazy { HubVoice(app,scope,guide,model,camera,scene,mcp,group,::send) }
    val broadcasting get()=group.enabled
    fun stopGroup()=group.stop()
    private fun updateNotification() {
        service?.update(listOfNotNull(
            group.notice.takeIf { it.isNotBlank() },
            if(micEnabled) (if(voice.ready) "Голос" else "Голос ждёт связи") else null,
            if(locating) "GPS" else null,
            if(bluetoothEnabled) (if(!camera.ready) "Поиск M02S" else if(voice.canSee && network.online(false)) "Автофото M02S" else "M02S") else null
        ).joinToString(" · ").ifEmpty { "Локальный гид" })
    }
    private lateinit var page: WebView
    private val token=Any()
    private var acquired=false
    private var running=false
    private var loaded=false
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
    private fun option(name: String)=prefs.getBoolean(name,true)
    private fun granted(name: String)=app.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED
    fun answered() {
        asking=false
        startIfReady()
    }
    private val blePermissions get()=if(Build.VERSION.SDK_INT>=31) listOf(BLUETOOTH_SCAN,BLUETOOTH_CONNECT)
        else listOf(ACCESS_FINE_LOCATION)
    val narrationEnabled get()=model!=GuideVoice.LOCAL && option("stories") && option("gps") && (option("local") || option("map"))
    val micEnabled get()=model!=GuideVoice.LOCAL && granted(RECORD_AUDIO)
    val gpsEnabled get()=option("gps") && (granted(ACCESS_FINE_LOCATION)||granted(ACCESS_COARSE_LOCATION)) &&
        LocationManagerCompat.isLocationEnabled(app.getSystemService(android.location.LocationManager::class.java))
    val bluetoothEnabled get()=photos && model!=GuideVoice.LOCAL && blePermissions.all(::granted)
    private fun send(name: String,data: JSONObject=JSONObject()) {
        if(loaded && !ended && !rendererGone) page.evaluateJavascript("hub("+JSONObject.quote(name)+","+JSONObject.quote(data.toString())+")",null)
    }

    fun attach(host: GuideHubActivity) {
        screen=host
        webContext.baseContext=host
        if(!::page.isInitialized) createPage()
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        host.setContentView(page)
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
                send("init",JSONObject().put("setup",setup).put("devices",devices).put("model",model.name)
                    .put("stories",option("stories")).put("photos",photos).put("gps",option("gps")).put("map",option("map")).put("local",option("local")))
                startIfReady()
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                loaded=false
                rendererGone=true
                end()
                return true
            }
        }
        page.webChromeClient=object:WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) {
                if(running && (visible || service!=null) && !devices && granted(RECORD_AUDIO) && r.origin.toString().trimEnd('/')==origin &&
                    r.resources.singleOrNull()==PermissionRequest.RESOURCE_AUDIO_CAPTURE) r.grant(r.resources)
                else r.deny()
            }
        }
        page.addJavascriptInterface(Bridge(),"Walk")
        page.loadUrl("$origin/hub.html")
    }
    private fun startIfReady() {
        if(!visible || !loaded || setup || ended || asking || running || acquired) return
        if(!asked) {
            asked=true
            val wanted=mutableSetOf<String>()
            if(!devices && Build.VERSION.SDK_INT>=33) wanted.add(POST_NOTIFICATIONS)
            if(!devices && model!=GuideVoice.LOCAL) wanted.add(RECORD_AUDIO)
            if(!devices && option("gps")) wanted.addAll(listOf(ACCESS_COARSE_LOCATION,ACCESS_FINE_LOCATION))
            if(devices || photos && model!=GuideVoice.LOCAL) wanted.addAll(blePermissions)
            if(wanted.any { !granted(it) }) {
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
            if(hot>=3) voice.stop("Пауза · телефон нагрелся")
            else voice.tick(online,granted(RECORD_AUDIO))
            voice.guideTick(narrationEnabled,hot>=3)
        }
        when {
            !devices && (!photos || model==GuideVoice.LOCAL) -> camera.stop("Выключены")
            !blePermissions.all(::granted) -> camera.stop("Нет разрешения Bluetooth")
            hot>=2 -> camera.stop("Пауза · нагрев")
            !runCatching { app.getSystemService(BluetoothManager::class.java).adapter?.isEnabled==true }.getOrDefault(false) ->
                camera.stop("Bluetooth выключен")
            else -> camera.tick(!devices && voice.canSee && online,bind)
        }
        bind=false
        val status=JSONObject().put("glasses",camera.label).put("paired",WalkCamera.remembered(app))
            .put("linked",camera.ready)
        if(!devices) {
            updateNotification()
            val data=scene.snapshot()
            status.put("scene",data).put("location",if(locating) scene.gpsMessage else "GPS недоступен")
                .put("localPlaying",voice.localPlaying).put("tour",voice.tourStatus).put("voice",voice.label).put("detail",voice.detail()).put("ready",voice.ready)
                .put("online",online).put("hasFrame",camera.fresh()!=null)
        }
        if(status.toString()!=lastState) { lastState=status.toString(); send("state",status) }
    }

    private fun ui(action: () -> Unit) {
        main.post { if(!ended && (visible || service!=null)) action() }
    }
    private inner class Bridge {
        @JavascriptInterface fun stop() = ui { end() }
        @JavascriptInterface fun save(key: String,value: String) = ui {
            if(setup && key=="model" && GuideVoice.entries.any { it.name==value }) prefs.edit().putString(key,value).apply()
            if(setup && key in setOf("stories","photos","gps","local","map")) prefs.edit().putBoolean(key,value=="true").apply()
        }
        @JavascriptInterface fun pair() = ui { if(running && devices) { bind=true; tick() } }
        @JavascriptInterface fun offer(id: Int,sdp: String)=ui { if(running && !devices) voice.offer(id,sdp) }
        @JavascriptInterface fun connected(id: Int, images: Boolean)=ui { if(running && !devices) voice.connected(id,images) }
        @JavascriptInterface fun lost(id: Int, code: String)=ui {
            if(running && !devices) voice.lost(id,when(code) {
                "mic" -> "Микрофон недоступен"
                "rejected" -> "Модель отклонила сеанс"
                else -> "Связь потеряна"
            },permanent=code=="rejected")
        }
        @JavascriptInterface fun groupAction(action:String)=ui {
            if(visible && running && !devices && action in setOf("Start","Invite","Voice","Pause","Stop"))
                group.action(action)
        }
        @JavascriptInterface fun groupFrame(id:Int,epoch:Int,data:String)=group.frame(id,epoch,data)
        @JavascriptInterface fun groupFailure(epoch:Int)=ui { group.failure(epoch) }
        @JavascriptInterface fun skipLocal()=ui { if(running && !devices) voice.skipLocal() }
        @JavascriptInterface fun story(id:Int,ticket:Int,result:String)=ui {
            if(running && !devices) voice.storyResult(id,ticket,result)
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
        if(running && !devices) group.hostResumed()
        if(running) tick()
    }
    fun pause(host: GuideHubActivity) {
        if(screen===host) { visible=false; if(running && !devices) group.hostPaused() }
    }
    fun stopWindow(host: GuideHubActivity) {
        if(screen===host && (host.isFinishing || (running && app.walk!==this))) end()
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
                group.stop()
                network.stop()
                voice.stop("")
                scene.stop()
                guide.liveAudio(false)
            }
            camera.stop("")
        }
        ended=true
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
