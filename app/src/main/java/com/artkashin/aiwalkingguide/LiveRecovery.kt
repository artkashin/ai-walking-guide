package com.artkashin.aiwalkingguide

/** Main-thread policy. Bounded backoff across failed handshakes and rapidly flapping sessions. */
internal class LiveRecovery {
    var id = 0
        private set
    val waiting get() = id != 0
    var replacement = false
        private set
    private var attempts = 0
    private var automatic = false
    private var lostAt = 0L

    enum class Action { WAIT_NETWORK, WAIT_GRACE, MANUAL, CONNECT }

    fun reset() {
        id = 0
        attempts = 0
        replacement = false
        automatic = false
    }

    fun lost(call: Int, retryable: Boolean, now: Long, readyAt: Long = 0L) {
        id = call
        lostAt = now
        if (readyAt > 0L && now-readyAt >= 60_000L) attempts = 0
        replacement = replacement || readyAt > 0L
        automatic = retryable && attempts < 3
    }

    /** Consume the ticket before the asynchronous key read. Late taps cannot open another call. */
    fun decide(ticket: Int, now: Long, online: Boolean, manual: Boolean): Action? {
        if (!waiting || ticket != id) return null
        val elapsed = now - lostAt
        if (elapsed >= 180_000L) automatic = false
        if (!automatic && !manual) return Action.MANUAL
        if (!online) return if (automatic) Action.WAIT_NETWORK else Action.MANUAL
        if (!manual && elapsed < (3_000L shl attempts)) return Action.WAIT_GRACE
        if (manual) attempts = 0 else attempts++
        automatic = false
        id = 0
        return Action.CONNECT
    }
}
