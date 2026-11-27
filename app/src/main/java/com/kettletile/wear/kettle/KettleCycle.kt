package com.kettletile.wear.kettle

import kotlin.math.roundToInt

object KettleTemperature {
    const val MIN_C = 40
    const val MAX_C = 100
    fun celsiusToFahrenheit(value: Double): Int = (value * 9.0 / 5.0 + 32.0).roundToInt()
    fun fahrenheitToCelsius(value: Int): Double = (value - 32) * 5.0 / 9.0
}

enum class CycleAction { START, RESTART, MONITOR, COMPLETE, CANCELED, REJECT_OFF_BASE }

class CyclePlanner {
    private var sawHeating = false
    private var sawHolding = false

    fun decide(status: KettleStatus, desiredTarget: Int?, activeTarget: Int?): CycleAction {
        if (desiredTarget != null && !status.onBase) return CycleAction.REJECT_OFF_BASE
        if (desiredTarget != null && status.heating) return CycleAction.RESTART
        if (desiredTarget != null) return CycleAction.START
        if (status.heating) {
            sawHeating = true
            sawHolding = sawHolding || status.holding
            return CycleAction.MONITOR
        }
        if (!sawHeating || activeTarget == null) return CycleAction.MONITOR
        return if (sawHolding || status.temperatureF >= activeTarget - 3) CycleAction.COMPLETE else CycleAction.CANCELED
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 2_000L
        const val MIN_POLL_INTERVAL_MS = 500L

        fun pollIntervalMs(remainingF: Int): Long = when {
            remainingF <= 5 -> MIN_POLL_INTERVAL_MS
            remainingF <= 12 -> 900L
            remainingF <= 25 -> 1_400L
            else -> DEFAULT_POLL_INTERVAL_MS
        }
    }
}

object KettleRetryPolicy {
    const val MAX_ATTEMPTS = 3

    fun shouldRetry(attempt: Int, recoverable: Boolean): Boolean =
        recoverable && attempt < MAX_ATTEMPTS

    fun delayMs(attempt: Int): Long = 1_000L * attempt.coerceAtLeast(1)
}
