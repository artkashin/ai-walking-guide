package com.artkashin.aiwalkingguide.group

import java.io.Closeable
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Single producer. Each consumer owns up to three frames. No history for late joins. */
internal class AudioBus {
    class Listener {
        val frames = ArrayBlockingQueue<ByteArray>(3)
        @Volatile var writingSince = 0L
    }
    private val listeners = mutableSetOf<Listener>()
    private var call = 0
    @Volatile var generation = 0
        private set
    @Volatile var lastFrame = 0L
        private set

    @Synchronized fun attach(id: Int, epoch: Int) {
        call = id
        generation = epoch
        lastFrame = 0L
        listeners.forEach { it.frames.clear() }
    }

    @Synchronized fun join(): Listener? = if (listeners.size >= 10) null else Listener().also { listeners.add(it) }
    @Synchronized fun leave(listener: Listener) { listeners.remove(listener) }
    @Synchronized fun count() = listeners.size

    @Synchronized fun publish(id: Int, epoch: Int, pcm: ByteArray, now: Long): Boolean {
        if (call == 0 || call != id || generation != epoch) return false
        // Kind 1 is the local PCM test tone. Kind 2 is a self-contained
        // variable-length 24 kHz frame shared unchanged by all sockets.
        val kind = when {
            pcm.size == 3200 -> 1
            pcm.size in 52..2402 && ByteBuffer.wrap(pcm).short.toInt() == pcm.size -> 2
            else -> return false
        }
        lastFrame = now
        val packet = packet(kind, now, pcm)
        listeners.forEach {
            if (!it.frames.offer(packet)) {
                it.frames.clear()
                it.frames.offer(packet)
            }
        }
        return true
    }

    fun packet(kind: Int, now: Long, data: ByteArray = byteArrayOf()): ByteArray =
        ByteBuffer.allocate(9 + data.size).put(kind.toByte()).putInt(generation).putInt(now.toInt()).put(data).array()
}

internal data class Hotspot(val name: String, val ip: Inet4Address, val prefix: Int) {
    fun contains(peer: InetAddress): Boolean {
        if (peer !is Inet4Address || prefix !in 8..30) return false
        val difference = ByteBuffer.wrap(peer.address).int xor ByteBuffer.wrap(ip.address).int
        return difference ushr (32 - prefix) == 0
    }
}

/** Close-delimited HTTP with optional receive-only SDP. No framework, filesystem routes, DNS, access logs or remote controls. */
internal class GroupSession(
    private val network: Hotspot,
    private val page: ByteArray,
    private val clock: () -> Long,
    private val lifetime: Long = 4 * 3600_000L,
    val relay: OpusRelay? = null,
    private val comparison: (() -> java.io.InputStream)? = null
) : Closeable {
    val audio = AudioBus()
    fun count() = relay?.count() ?: audio.count()
    val lastFrame get() = relay?.lastFrame ?: audio.lastFrame
    @Volatile var restores = 0
        private set
    private val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) })
    @Volatile private var server: ServerSocket? = null
    private var acceptor: Thread? = null
    @Volatile private var port = 0
    val listening get() = server != null
    private val started = clock()
    private val address get() = "${network.ip.hostAddress}:$port"
    val url get() = "http://$address/$token/"
    private val workers = Executors.newFixedThreadPool(14)
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val sockets = mutableMapOf<Socket, AudioBus.Listener?>()
    @Volatile var closed = false
        private set

    // A group owns its address, token and expiry. A socket is disposable.
    // Bind only to the same verified downstream. Never listen on a wildcard.
    @Synchronized fun restore(): Boolean {
        if (expired()) return false
        if (listening) return true
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(network.ip, port), 12)
            relay?.open()
            if (port != 0) restores++
            port = socket.localPort
            server = socket
            acceptor = Thread({
                try {
                    while (server === socket) dispatch(socket, socket.accept())
                } catch (_: Exception) {
                    // Host checks the downstream again before reopening the port.
                } finally {
                    synchronized(this) { if (server === socket) detach() }
                }
            }, "group-accept").also { it.start() }
            return true
        } catch (e: Exception) {
            server = null
            relay?.close()
            socket.close()
            throw e
        }
    }

    fun suspendNetwork() = awaitRelease(detach())

    // Closing a socket wakes accept(), but the port can stay busy until it
    // returns. Wait outside the dispatch lock before rebinding the same port.
    private fun awaitRelease(thread: Thread?) {
        if (thread == null || Thread.currentThread() === thread) return
        try {
            thread.join(250L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    @Synchronized private fun detach(): Thread? {
        val old = server ?: return null
        server = null
        relay?.close()
        runCatching { old.close() }
        sockets.forEach { (socket, member) ->
            member?.let {
                audio.leave(it)
                // Wake idle writers immediately. Otherwise a ten-person
                // reconnect can exhaust the pool until the next heartbeat.
                it.frames.clear()
                it.frames.offer(ByteArray(0))
            }
            runCatching { socket.close() }
        }
        sockets.clear()
        return acceptor.also { acceptor = null }
    }

    fun start(): GroupSession {
        require(network.ip.isSiteLocalAddress || network.ip.isLoopbackAddress)
        try {
            check(restore())
            watchdog.scheduleAtFixedRate({
                if (expired()) close()
                else synchronized(this) {
                    sockets.forEach { (socket, member) ->
                        val since = member?.writingSince ?: 0L
                        if (since != 0L && clock() - since > 1500) runCatching { socket.close() }
                    }
                }
            }, 1, 1, TimeUnit.SECONDS)
            return this
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun expired() = closed || clock() - started >= lifetime

    @Synchronized private fun dispatch(source: ServerSocket, client: Socket) {
        if (server !== source || expired() || !network.contains(client.inetAddress) || sockets.size >= 14) {
            client.close()
            return
        }
        sockets[client] = null
        workers.execute {
            try {
                client.use { serve(it) }
            } catch (_: Exception) {
                // A failed request affects only its own socket.
            } finally {
                synchronized(this) { sockets.remove(client)?.let { audio.leave(it) } }
            }
        }
    }

    private fun serve(client: Socket) {
        client.tcpNoDelay = true
        client.sendBufferSize = 128 * 1024
        client.soTimeout = 2000
        val input = client.getInputStream().buffered()
        val deadline = clock() + 2000
        val request = StringBuilder()
        while (!request.endsWith("\r\n\r\n")) {
            if (request.length >= 4096 || clock() >= deadline) return
            val c = input.read()
            if (c < 0) return
            request.append(c.toChar())
        }
        val lines = request.toString().dropLast(4).split("\r\n")
        val headers = lines.drop(1).groupBy({ it.substringBefore(':').trim().lowercase() }, { it.substringAfter(':').trim() })
        val stream = relay == null && lines.first() == "GET /$token/audio HTTP/1.1"
        val lease = relay != null && lines.first() == "GET /$token/network HTTP/1.1"
        val compare = comparison != null && lines.first() == "GET /$token/compare HTTP/1.1"
        val offer = relay != null && lines.first() == "POST /$token/offer HTTP/1.1"
        val length = headers["content-length"]?.singleOrNull()?.toIntOrNull() ?: 0
        val bodyAllowed = if (offer) length in 1..16384 &&
            headers["origin"] == listOf("http://$address") && headers["content-type"] == listOf("application/sdp")
            else "content-length" !in headers
        val valid = bodyAllowed && (stream || compare || lease || offer || lines.first() == "GET /$token/ HTTP/1.1") &&
            headers["host"] == listOf(address) && headers["origin"]?.let { it == listOf("http://$address") } != false &&
            headers["sec-fetch-site"]?.contains("cross-site") != true &&
            "transfer-encoding" !in headers && !expired()
        val out = client.getOutputStream()
        fun reply(status: String, type: String = "text/plain") {
            out.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nConnection: close\r\n" +
                "X-Group-Lease: $restores\r\n" +
                "Cache-Control: no-store, no-transform\r\nReferrer-Policy: no-referrer\r\n" +
                "X-Content-Type-Options: nosniff\r\nCross-Origin-Resource-Policy: same-origin\r\n" +
                "Permissions-Policy: microphone=(), camera=(), geolocation=()\r\n" +
                "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
                "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n").toByteArray())
        }
        if (!valid) return reply("404 Not Found")
        if (lease) return reply("204 No Content")
        if (offer) {
            val data = ByteArray(length)
            var received = 0
            while (received < length) {
                val n = input.read(data,received,length-received)
                if (n <= 0 || clock() >= deadline) return
                received += n
            }
            if (data.any { it.toInt() !in 32..126 && it.toInt() !in listOf(10,13,9) }) return reply("400 Bad Request")
            if (synchronized(this) { expired() || client !in sockets }) return
            val answer = relay!!.answer(client.inetAddress.hostAddress!!,String(data,Charsets.US_ASCII))
            if (answer.isEmpty()) return reply("503 Busy")
            reply("200 OK","application/sdp")
            out.write(answer.toByteArray())
            return
        }
        if (!stream) {
            reply("200 OK", "text/html; charset=utf-8")
            if (compare) comparison!!.invoke().use { it.copyTo(out,65536) }
            else out.write(page)
            return
        }
        client.sendBufferSize = 2048
        val member = synchronized(this) {
            if (closed || client !in sockets) null else audio.join()?.also { sockets[client] = it }
        } ?: return reply("503 Busy")
        reply("200 OK", "application/octet-stream")
        out.write(audio.packet(0, clock()))
        while (!expired()) {
            val packet = member.frames.poll(1, TimeUnit.SECONDS) ?: audio.packet(0, clock())
            if (packet.isEmpty() || client.isClosed) return
            val header = ByteBuffer.wrap(packet)
            if (header.getInt(1) != audio.generation || clock().toInt() - header.getInt(5) > 200) continue
            member.writingSince = clock()
            out.write(packet)
            member.writingSince = 0
        }
    }

    override fun close() {
        val thread = synchronized(this) {
            if (closed) return
            closed = true
            audio.attach(0, -1)
            detach().also {
                workers.shutdownNow()
                watchdog.shutdownNow()
            }
        }
        awaitRelease(thread)
    }
}
