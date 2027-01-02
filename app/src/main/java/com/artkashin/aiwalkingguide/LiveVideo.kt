package com.artkashin.aiwalkingguide

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import com.artkashin.aiwalkingguide.m02s.WalkCamera

/** One connection per walk. Frame delivery is backpressured by the WebView. */
internal class LiveVideo(
    private val host: android.content.Context,
    private val status: (String) -> Unit,
    private val ready: () -> Unit,
    private val deliver: (String, () -> Unit) -> Unit,
    private val fail: (String) -> Unit
) : WalkCamera.Host, WalkCamera.VideoHost {
    private val camera = WalkCamera(this)
    private var closed = false
    private var busy = false
    private var last = 0L
    var sending = false
    fun start() {
        status("Подключаю M02S по Bluetooth…")
        camera.watch(host)
    }
    override fun linked() {
        if (closed) return
        status("Запускаю видео по Wi-Fi Direct…")
        camera.stream(host.applicationContext, this)
    }
    private var recovering=false
    override fun progress(text: String) {
        if (closed) return
        if(last!=0L) recovering=true
        status(text)
    }
    override fun frame(image: Bitmap, takenAt: Long) = image.recycle()
    override fun failed(reason: String) { if (!closed) fail(reason) }
    override fun jpeg(bytes: ByteArray) {
        if (closed || bytes.size !in 1..260000) return
        val first = last == 0L || recovering
        last = SystemClock.elapsedRealtime()
        if (first) { recovering=false; ready() }
        if (closed || busy || !sending) return
        busy = true
        deliver(Base64.encodeToString(bytes, Base64.NO_WRAP)) { busy = false }
    }
    fun stale(now: Long) = last != 0L && now - last > 21000
    fun close() {
        closed = true
        camera.close()
    }
}
