package com.artkashin.aiwalkingguide

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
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


/** Foreground-only experiment. No access to the OAuth adapter or its credentials. */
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

    private fun clearAttempt() {
        activeId = 0
        pendingKey?.fill('\u0000')
        pendingKey = null
        request?.cancel()
        request = null
        page.keepScreenOn = false
    }

    private fun askKey() {
        if (stopped || activeId != 0 || prompt != null) return
        val state = guide.state.value
        if (state.playing || state.busy || state.voice.enabled || state.automatic || state.replay) {
            page.evaluateJavascript("startDenied()", null)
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
            .setMessage("Только для этого запуска. После подтверждения гид запросит микрофон и начнёт платный сеанс до 5 минут.")
            .setView(android.widget.FrameLayout(this).apply {
                setPadding(pad, 0, pad, 0)
                addView(field)
            })
            .setNegativeButton("Отмена", null).setPositiveButton("Начать", null).create()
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
            pendingKey = key.toCharArray()
            activeId = ++sequence
            field.text.clear()
            dialog.dismiss()
            page.evaluateJavascript("beginWalk($activeId)", null)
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
                if (stopped || pending != null || request.origin.toString().trimEnd('/') != origin) {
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

        @JavascriptInterface fun requestStart() = runOnUiThread { askKey() }

        @JavascriptInterface fun offer(id: Int, sdp: String) {
            runOnUiThread {
                if (stopped || activeId != id || request != null) return@runOnUiThread
                val key = pendingKey ?: return@runOnUiThread
                pendingKey = null
                val call = try {
                    LiveSession.create(http, String(key), sdp)
                } catch (_: Exception) {
                    result(id, "", "Проверьте ключ проекта и доступ к микрофону.")
                    return@runOnUiThread
                } finally {
                    key.fill('\u0000')
                }
                request = call
                page.keepScreenOn = true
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
        }

        @JavascriptInterface fun done(id: Int) = runOnUiThread {
            if (id == activeId) clearAttempt()
        }
    }

    private fun result(id: Int, sdp: String, error: String) {
        if (!stopped && id == activeId) page.evaluateJavascript("answer($id, " + JSONObject.quote(sdp) + ", " + JSONObject.quote(error) + ")", null)
    }

    override fun onStop() {
        stopped = true
        pending?.deny()
        pending = null
        prompt?.dismiss()
        clearAttempt()
        page.evaluateJavascript("window.endWalk && endWalk()", null)
        page.keepScreenOn = false
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        page.removeJavascriptInterface("Walk")
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        page.destroy()
        super.onDestroy()
    }
}
