package kittoku.osc.remote

import kotlinx.coroutines.delay


// This file must not depend on Android so that it can be tested on a plain JVM.

internal enum class ShutdownOutcome {
    /** The server stopped answering after the scheduled time. */
    DOWN,

    /** The server still answers long after the scheduled time. */
    STILL_UP,

    /** The connection was lost for another reason, so the result is not known. */
    CONNECTION_LOST,
}

/** Watches a server whose "shutdown -h +1" has just been accepted. */
internal class ShutdownWatcher(
    private val isVpnUp: () -> Boolean,
    private val isPhoneOnline: () -> Boolean,
    private val isServerAnswering: suspend () -> Boolean,
    private val elapsedMillis: () -> Long,
    private val onCountdown: (seconds: Int) -> Unit,
) {
    suspend fun watch(): ShutdownOutcome {
        val start = elapsedMillis()
        var failures = 0

        while (true) {
            val passed = elapsedMillis() - start
            val hasReachedSchedule = passed >= SCHEDULE - MARGIN

            if (passed < SCHEDULE) onCountdown(((SCHEDULE - passed + 999) / 1000).toInt())

            if (!isVpnUp()) {
                // The VPN server may be running on the server which is being stopped.
                return if (hasReachedSchedule && isPhoneOnline()) {
                    ShutdownOutcome.DOWN
                } else {
                    ShutdownOutcome.CONNECTION_LOST
                }
            }

            if (passed >= SCHEDULE) {
                if (isServerAnswering()) {
                    failures = 0
                } else if (++failures >= REQUIRED_FAILURES) {
                    return if (isPhoneOnline()) ShutdownOutcome.DOWN else ShutdownOutcome.CONNECTION_LOST
                }
            }

            if (passed >= LIMIT) return ShutdownOutcome.STILL_UP

            delay(INTERVAL)
        }
    }

    companion object {
        const val SCHEDULE = 60_000L
        const val MARGIN = 5_000L
        const val LIMIT = 240_000L
        const val INTERVAL = 5_000L
        const val REQUIRED_FAILURES = 2
    }
}
