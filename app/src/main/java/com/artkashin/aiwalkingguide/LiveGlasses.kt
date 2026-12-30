package com.artkashin.aiwalkingguide

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import com.artkashin.aiwalkingguide.m02s.WalkCamera
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** A single foreground session. One in-flight JPEG, no queue, no disk or second audio owner. */
internal class LiveGlasses(
    private val scope: CoroutineScope,
    private val ready: () -> Unit,
    private val canCapture: () -> Boolean,
    private val nearby: () -> JSONObject?,
    private val deliver: (String, Long, JSONObject?) -> Unit,
    private val error: (String) -> Unit,
    private val singleShot: Boolean = false,
    private val compact: Boolean = false
) : WalkCamera.Host {
    private val camera = WalkCamera(this)
    private var running = false
    private var closed = false
    private var next: Job? = null
    private var card: JSONObject? = null
    private var shot = 0L

    fun choose(screen: LiveWalkActivity) = camera.choose(screen)
    fun watch(screen: android.content.Context) = camera.watch(screen)
    fun bind(screen: android.app.Activity) = camera.bind(screen)
    override fun linked() { if (!closed) ready() }

    // The owner starts a Live stream after session.started or explicitly requests one photo.
    fun start() {
        if (closed || running) return
        running = true
        capture()
    }

    private fun capture() {
        if (closed) return
        if (!canCapture()) return failed("Съёмка остановлена")
        // Bind the card to the view at shutter time, not the position after the BLE transfer.
        card = nearby()
        shot = SystemClock.elapsedRealtime()
        camera.take()
    }

    override fun frame(image: Bitmap, takenAt: Long) {
        if (closed || !running || !canCapture()) {
            image.recycle()
            if (!closed) failed("Кадр отклонён")
            return
        }
        next = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val encoded = try {
                withContext(Dispatchers.Default) { encode(image) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch failed("Не удалось подготовить кадр M02S")
            } finally { image.recycle() }
            val age = SystemClock.elapsedRealtime() - takenAt
            if (closed) return@launch
            if (age !in 0L..12000L || !canCapture()) return@launch failed("Нет свежего кадра M02S")
            val context = card
            card = null
            if (singleShot) running = false
            deliver(encoded, takenAt, context)
            if (singleShot || closed) return@launch
            delay((shot + 15000L - SystemClock.elapsedRealtime()).coerceAtLeast(3000L))
            capture()
        }
    }

    private fun encode(image: Bitmap): String {
        // A JPEG plus base64 and the JSON event must fit a 64 KiB SCTP message.
        val scale = (if (compact) 480.0 else 640.0) / maxOf(image.width, image.height)
        val copy = if (scale >= 1) image else Bitmap.createScaledBitmap(image,
            (image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1), true)
        return try {
            val bytes = ByteArrayOutputStream()
            val limit = if (compact) 46000 else 262144
            for (quality in intArrayOf(82,65,48,30,18)) {
                bytes.reset()
                check(copy.compress(Bitmap.CompressFormat.JPEG, quality, bytes))
                if (bytes.size() <= limit) break
            }
            check(bytes.size() in 1..limit)
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally { if (copy !== image) copy.recycle() }
    }

    override fun failed(reason: String) {
        if (closed) return
        close()
        error(reason)
    }

    fun close() {
        if (closed) return
        closed = true
        next?.cancel()
        card = null
        camera.close()
    }
}
