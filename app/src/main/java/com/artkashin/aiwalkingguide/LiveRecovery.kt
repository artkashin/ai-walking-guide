package com.artkashin.aiwalkingguide

/** Main-thread policy. One automatic replacement per wake or automatic arrival, even on a flapping link. */
internal class LiveRecovery {
    var id = 0
        private set
    val waiting get() = id != 0
    var replacement = false
        private set
    private var automatic = false
    private var lostAt = 0L

    enum class Action { WAIT_NETWORK, WAIT_GRACE, MANUAL, CONNECT }

    fun reset() {
        id = 0
        replacement = false
        automatic = false
    }

    fun lost(call: Int, established: Boolean, now: Long) {
        id = call
        lostAt = now
        automatic = established && !replacement
    }

    /** Consume the ticket before the asynchronous key read. Late taps cannot open another call. */
    fun decide(ticket: Int, now: Long, online: Boolean, manual: Boolean): Action? {
        if (!waiting || ticket != id) return null
        val elapsed = now - lostAt
        if (elapsed >= 90_000L) automatic = false
        if (!automatic && !manual) return Action.MANUAL
        if (!online) return if (automatic) Action.WAIT_NETWORK else Action.MANUAL
        if (!manual && elapsed < 3_000L) return Action.WAIT_GRACE
        replacement = true
        automatic = false
        id = 0
        return Action.CONNECT
    }
}
