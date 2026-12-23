package com.artkashin.aiwalkingguide.group

import java.io.Closeable

internal object NativeSfu {
    init { System.loadLibrary("guide_sfu") }
    external fun open(ip: String): Long
    external fun close(handle: Long)
    external fun selectSource(handle: Long, epoch: Int, mixed: Boolean)
    external fun offer(handle: Long, ip: String, sdp: String): String
    external fun frame(handle: Long, epoch: Int, kind: Int, timestamp: Long, bytes: ByteArray): Boolean
    external fun stats(handle: Long): Long
}

/** One native handle per verified network lease. A stale offer cannot join its replacement. */
internal class OpusRelay(private val ip: String) : Closeable {
    @Volatile private var handle = 0L
    private var epoch = 0
    private var mixed = false
    private var call = 0
    @Volatile var lastFrame = 0L
        private set
    @Synchronized fun open() {
        val next = NativeSfu.open(ip)
        check(next != 0L)
        NativeSfu.selectSource(next, epoch, mixed)
        handle = next
    }
    @Synchronized override fun close() {
        val old = handle
        handle = 0L
        if (old != 0L) NativeSfu.close(old)
    }
    @Synchronized fun attach(source: Int, generation: Int, shareMic: Boolean) {
        call = source
        epoch = if (source != 0) generation else 0
        mixed = shareMic && source > 0
        lastFrame = 0L
        NativeSfu.selectSource(handle, epoch, mixed)
    }
    fun answer(ip: String, sdp: String) = NativeSfu.offer(handle, ip, sdp)
    @Synchronized fun send(source: Int, generation: Int, kind: Int, timestamp: Long, data: ByteArray, now: Long) {
        if (source != call || call == 0 || generation != epoch || kind != 0 && !(kind == 1 && mixed)) return
        if (NativeSfu.frame(handle, epoch, kind, timestamp, data)) lastFrame = now
    }
    // Packed count, worst most recent RTCP report loss (per mille) and jitter (ms).
    fun stats() = NativeSfu.stats(handle)
    fun count() = (stats() and 255).toInt()
}
