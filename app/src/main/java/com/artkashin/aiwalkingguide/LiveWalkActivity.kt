package com.artkashin.aiwalkingguide

import android.Manifest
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
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import okhttp3.Call
import org.json.JSONObject


/** Live WebRTC stays attached while the foreground audio service owns the call. No access to the OAuth adapter or its credentials. */
class LiveWalkActivity : ComponentActivity() {
    private val origin = "https://appassets.androidplatform.net"
    private val guide get() = (application as GuideApp).guide
    private lateinit var page: WebView
    private var pending: PermissionRequest? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pending ?: return@registerForActivityResult
        pending = null
        if (allowed && !isFinishing && !isDestroyed) request.grant(request.resources) else request.deny()
    }
    private val http = LiveSession.client()
    private var prompt: AlertDialog? = null
    private var pendingKey: CharArray? = null
    private var sequence = 0
    private var activeId = 0
    private var request: Call? = null
    private var stopped = false

    private var background = false
    private var promoted = false
    private var ending = false
    private var visible = false
    private var deferredOffer: String? = null
    private var monitor: Job? = null
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && !stopped) askKey() else notificationHint()
    }

    private fun notificationHint() {
        page.evaluateJavascript("statusText('Разрешите уведомления для управления фоновым сеансом или снимите флажок фонового режима.')", null)
    }

    private fun thermalLevel(): Int = if (Build.VERSION.SDK_INT >= 29)
        getSystemService(PowerManager::class.java).currentThermalStatus else 0

    private fun clearAttempt() {
        monitor?.cancel()
        monitor = null
        promoted = false
        ending = false
        deferredOffer = null
        activeId = 0
        LiveAudioService.release(this)
        pendingKey?.fill('\u0000')
        pendingKey = null
        request?.cancel()
        request = null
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
            page.evaluateJavascript("keyState($saved)", null)
            if (value != null && visible) {
                pendingKey = value.toCharArray()
                activeId = ++sequence
                page.evaluateJavascript("beginWalk($activeId)", null)
                monitor = lifecycleScope.launch {
                    while (isActive) {
                        val level = thermalLevel()
                        if (level >= 3) {
                            stopLive("Сильный нагрев. Сеанс остановлен. Дайте телефону остыть.")
                            break
                        }
                        if (promoted && !LiveAudioService.notificationsAvailable(this@LiveWalkActivity)) {
                            stopLive("Уведомления отключены. Фоновый сеанс остановлен.")
                            break
                        }
                        page.evaluateJavascript("livePulse($level)", null)
                        delay(10_000)
                    }
                }
            }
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
        if (stopped || activeId != 0 || prompt != null || keyBusy) return
        val state = guide.state.value
        if (state.playing || state.busy || state.voice.enabled || state.automatic || state.replay) {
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
            .setMessage("Гид сохранит ключ на этом телефоне в зашифрованном виде и начнёт платный сеанс. На разблокированном телефоне ключ можно использовать без повторного ввода.")
            .setView(android.widget.FrameLayout(this).apply {
                setPadding(pad, 0, pad, 0)
                addView(field)
            })
            .setNegativeButton("Отмена", null).setPositiveButton("Сохранить и начать", null).create()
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
                if (stopped || !visible || pending != null || request.origin.toString().trimEnd('/') != origin) {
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

    private inner class Bridge {
        @JavascriptInterface fun back() = runOnUiThread { finish() }

        @JavascriptInterface fun nearby(): String {
            val state = guide.state.value
            val fix = state.position ?: return ""
            if (!state.active || state.gpsUncertain || state.replay) return ""
            val stamp = fix.fixElapsedRealtimeMs ?: return ""
            if (android.os.SystemClock.elapsedRealtime() - stamp !in 0L..30000L || fix.accuracy > 50f) return ""
            return (state.goals + state.pois).filter { it.id !in state.excluded }
                .minByOrNull { fix.distance(it.position) }
                ?.takeIf { fix.distance(it.position) <= 80 }
                ?.title?.take(100).orEmpty()
        }

        @JavascriptInterface fun forgetKey() = runOnUiThread { confirmForget() }

        @JavascriptInterface fun requestStart(pocket: Boolean, places: Boolean) = runOnUiThread {
            if (!visible || stopped || activeId != 0 || keyBusy || prompt != null) return@runOnUiThread
            if (thermalLevel() >= 3) {
                page.evaluateJavascript("statusText('Сильный нагрев. Дайте телефону остыть перед запуском.')", null)
                return@runOnUiThread
            }
            if (places && !guide.state.value.active) {
                page.evaluateJavascript("statusText('Сначала запустите прогулку через «Что рядом?» или снимите флажок мест рядом.')", null)
                return@runOnUiThread
            }
            background = pocket
            if (pocket && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (pocket && !LiveAudioService.notificationsAvailable(this@LiveWalkActivity)) {
                notificationHint()
            } else askKey()
        }

        @JavascriptInterface fun offer(id: Int, sdp: String) {
            runOnUiThread {
                if (stopped || activeId != id || request != null || ending || deferredOffer != null) return@runOnUiThread
                if (!visible || pendingKey == null) return@runOnUiThread stopLive("Откройте Live для подключения.")
                if (!background) return@runOnUiThread connect(id, sdp)
                deferredOffer = sdp
                try {
                    LiveAudioService.start(this@LiveWalkActivity)
                } catch (_: Exception) {
                    stopLive("Фоновый звук недоступен. Проверьте разрешения.")
                }
            }
        }

        @JavascriptInterface fun done(id: Int) = runOnUiThread {
            if (id == activeId) clearAttempt()
        }
    }

    internal fun audioReady() {
        val sdp = deferredOffer ?: return
        deferredOffer = null
        if (!visible || ending || stopped || activeId == 0) return stopLive("Запустите Live с открытым экраном.")
        promoted = true
        connect(activeId, sdp)
    }

    private fun connect(id: Int, sdp: String) {
        val key = pendingKey ?: return
        pendingKey = null
        val call = try {
            LiveSession.create(http, String(key), sdp)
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
                result(id, "", e.message.orEmpty())
            } catch (_: Exception) {
                if (isActive) result(id, "", "Нет ответа OpenAI. Проверьте расход перед повтором.")
            } finally {
                if (request === call) request = null
            }
        }
    }

    internal fun stopLive(message: String) {
        if (activeId == 0 || ending) return
        ending = true
        val id = activeId
        request?.cancel()
        page.evaluateJavascript("haltLive(" + JSONObject.quote(message) + ")", null)
        lifecycleScope.launch {
            delay(1800)
            if (id == activeId) {
                clearAttempt()
                finish()
            }
        }
    }

    private fun result(id: Int, sdp: String, error: String) {
        if (!stopped && !ending && id == activeId) page.evaluateJavascript("answer($id, " + JSONObject.quote(sdp) + ", " + JSONObject.quote(error) + ")", null)
    }

    override fun onResume() {
        super.onResume()
        stopped = false
        visible = true
        page.evaluateJavascript("window.setHidden && setHidden(false)", null)
    }

    override fun onPause() {
        visible = false
        page.evaluateJavascript("window.setHidden && setHidden(true)", null)
        super.onPause()
    }

    override fun onStop() {
        if (!promoted || isFinishing) {
            stopped = true
            pending?.deny()
            pending = null
            prompt?.dismiss()
            if (activeId != 0) stopLive("Разговор завершён")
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
