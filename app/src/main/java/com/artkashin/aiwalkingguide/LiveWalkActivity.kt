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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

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
    private val http = OkHttpClient.Builder().callTimeout(18, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private var connecting = false
    private var stopped = false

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

        @JavascriptInterface fun offer(id: Int, pairing: String, sdp: String) {
            runOnUiThread {
                if (stopped || connecting) return@runOnUiThread
                val state = guide.state.value
                if (state.playing || state.busy || state.voice.enabled || state.automatic || state.replay) {
                    result(id, "", "Отключите автогид и голосовой режим, остановите воспроизведение или GPS-реплей.")
                    return@runOnUiThread
                }
                connecting = true
                page.keepScreenOn = true
                lifecycleScope.launch {
                    try {
                        val answer = withContext(Dispatchers.IO) { exchange(pairing, sdp) }
                        result(id, answer, "")
                    } catch (e: BrokerFailure) {
                        result(id, "", e.message.orEmpty())
                    } catch (e: Exception) {
                        if (isActive) result(id, "", "Нет ответа от сервера. Проверьте адрес и подключение. Повтора не будет.")
                    } finally {
                        connecting = false
                    }
                }
            }
        }

        @JavascriptInterface fun done() = runOnUiThread {
            http.dispatcher.cancelAll()
            page.keepScreenOn = false
        }
    }

    private fun result(id: Int, sdp: String, error: String) {
        if (!stopped) page.evaluateJavascript("answer($id, " + JSONObject.quote(sdp) + ", " + JSONObject.quote(error) + ")", null)
    }

    private class BrokerFailure(message: String) : Exception(message)

    private fun exchange(pairing: String, sdp: String): String {
        val code = pairing.substringAfter('#')
        val base = pairing.substringBefore('#', "http://127.0.0.1:8787").toHttpUrlOrNull()
        if (base == null || (!base.isHttps && base.toString() != "http://127.0.0.1:8787/") ||
            base.username.isNotEmpty() || base.password.isNotEmpty() || base.query != null ||
            base.encodedPath != "/" || !Regex("[A-Za-z0-9_-]{16,64}").matches(code) || code.startsWith("sk-")) {
            throw BrokerFailure("Вставьте код подключения гида. Не используйте ключ OpenAI.")
        }
        val payload = JSONObject().put("sdp", sdp).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(base.newBuilder().addPathSegment("session").build())
            .header("Authorization", "Bearer $code").post(payload).build()
        return http.newCall(request).execute().use { response ->
            if (response.code != 201) throw BrokerFailure(when (response.code) {
                401, 403 -> "Код неверный или уже использован. Запустите сервер ещё раз."
                429 -> "Достигнут лимит. Проверьте расходы в проекте OpenAI."
                else -> "Сервер отклонил запрос (HTTP " + response.code + "). Проверьте окно сервера."
            })
            val data = response.peekBody(65536).string()
            JSONObject(data).getString("sdp").also { require(it.startsWith("v=0")) }
        }
    }

    override fun onStop() {
        stopped = true
        pending?.deny()
        pending = null
        http.dispatcher.cancelAll()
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
