package com.kettletile.wear.kettle

import android.content.Context
import android.util.Log
import com.kettletile.wear.complication.requestKettleComplicationUpdate
import com.kettletile.wear.tile.requestKettleTileUpdate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class KettleUi(
    val hasKey: Boolean = false,
    val connected: Boolean = false,
    val busy: Boolean = false,
    val currentF: Int? = null,
    val targetF: Int? = null,
    val heating: Boolean = false,
    val holding: Boolean = false,
    val holdRemainingSec: Int = 0,
    val onBase: Boolean? = null,
    val error: String? = null,
    /** A start or stop the user asked for is on its way to the kettle. */
    val sending: String? = null,
)

/** Drives the COSORI kettle over BLE with the same client and protocol as Beanconqueror. */
object KettleController {
    /** The kettle's longest hold: 60 minutes. */
    const val HOLD_SECONDS = 3600
    private const val POLL_ATTEMPTS = 2
    private const val HOLD_POLL_MS = 2_000L
    private const val POLL_FAILURES_BEFORE_ERROR = 2
    private const val SURFACE_REFRESH_MIN_MS = 1_000L
    private const val UNREACHABLE = "Can't reach the kettle. Is it on its base, and is the phone app disconnected from it?"

    private lateinit var app: Context
    private lateinit var keys: KettleKeyStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var client: KettleBleClient? = null
    private var poller: Job? = null
    private var watchers = 0
    private var lastTileUpdateMs = 0L

    private val _state = MutableStateFlow(KettleUi())
    val state: StateFlow<KettleUi> = _state.asStateFlow()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        keys = KettleKeyStore(app)
        // One-time import over USB: a key file pushed into the app's private folder is moved into
        // the Keystore and the plain copy is deleted straight away.
        val drop = java.io.File(app.filesDir, "kettle_key_import.txt")
        if (drop.exists()) {
            try { keys.saveHex(drop.readText().trim()) } catch (e: Exception) { Log.w("Kettle", "key import failed", e) }
            drop.delete()
        }
        updateState(_state.value.copy(hasKey = keys.hasKey()), immediateTile = true)
    }

    fun saveKeyHex(hex: String): String? = try {
        keys.saveHex(hex)
        updateState(_state.value.copy(hasKey = true, error = null), immediateTile = true)
        null
    } catch (e: Exception) {
        e.message ?: "That key is not valid."
    }

    fun clearKey() {
        keys.clear()
        updateState(KettleUi(hasKey = false), immediateTile = true)
    }

    /** Call when the kettle screen opens; polling runs while any screen watches or the kettle heats. */
    fun watch() {
        if (simulated) return
        watchers++
        ensurePoller()
    }

    private fun ensurePoller() {
        if (poller?.isActive == true) return
        poller = scope.launch {
            while (isActive && (watchers > 0 || _state.value.heating)) {
                refreshOnce()
                val remaining = (_state.value.targetF ?: 0) - (_state.value.currentF ?: 0)
                val st = _state.value
                delay(when {
                    // At temperature the reading only drifts a degree or two; every 2 s shows that
                    // without keeping the radio busy for the whole hour-long hold.
                    st.holding -> HOLD_POLL_MS
                    st.heating -> CyclePlanner.pollIntervalMs(remaining)
                    else -> 4_000
                })
            }
            disconnect()
        }
    }

    fun unwatch() {
        watchers = (watchers - 1).coerceAtLeast(0)
        if (watchers == 0 && !_state.value.heating) {
            poller?.cancel()
            poller = null
            scope.launch { disconnect() }
        }
    }

    /** Trigger a single background status poll, releasing the BLE link right after when idle. */
    fun pollOnceAsync() {
        if (simulated || !::app.isInitialized || !_state.value.hasKey) return
        scope.launch {
            try {
                refreshOnce()
            } finally {
                if (watchers == 0 && !_state.value.heating) disconnect()
            }
        }
    }

    /** Heats and always holds, for the kettle's maximum of 60 minutes. */
    fun start(targetF: Int) {
        KettlePrefs.update { it.copy(lastTargetF = targetF.coerceIn(104, 212)) }
        if (simulated) simStart(targetF) else realStart(targetF)
    }

    fun stop() {
        if (simulated) simStop() else realStop()
    }

    // ---- debug builds only: a pretend kettle for trying screens without one ----
    @Volatile private var simulated = false
    private var simJob: Job? = null
    fun simulate() {
        simulated = true
        updateState(KettleUi(hasKey = true, connected = true, currentF = 72, onBase = true), immediateTile = true)
    }

    private fun simStart(targetF: Int) {
        simJob?.cancel()
        simJob = scope.launch {
            updateState(_state.value.copy(sending = "Heating"), immediateTile = true)
            delay(800)
            updateState(_state.value.copy(sending = null, heating = true, holding = false, targetF = targetF), immediateTile = true)
            while (isActive && (_state.value.currentF ?: 72) < targetF) {
                delay(1_000)
                updateState(_state.value.copy(currentF = minOf(targetF, (_state.value.currentF ?: 72) + 6)))
            }
            updateState(_state.value.copy(holding = true, holdRemainingSec = HOLD_SECONDS), immediateTile = true)
            // A real kettle drifts a degree or two around its target while it holds.
            val drift = intArrayOf(0, -1, -2, -1, 0, 1, 2, 1)
            var i = 0
            while (isActive) {
                delay(HOLD_POLL_MS)
                updateState(_state.value.copy(currentF = targetF + drift[i++ % drift.size]))
            }
        }
    }

    private fun simStop() {
        simJob?.cancel()
        updateState(_state.value.copy(heating = false, holding = false, sending = null), immediateTile = true)
    }

    private fun realStart(targetF: Int) = command("Heating") { c ->
        // Stop a running cycle, set the target, then start.
        // Sending only the start makes the kettle heat to the target it last stored.
        val target = targetF.coerceIn(104, 212)
        var s = c.poll()
        if (!s.onBase) throw KettleException("Put the kettle on its base.", false)
        if (s.heating) { c.stopHeating(); waitForIdle(c) }
        c.setTemperature(target)
        c.startHeating(target, HOLD_SECONDS)
        s = c.poll()
        if (s.setpointF != target) { Thread.sleep(700); s = c.poll() }
        if (s.setpointF != target) {
            // Never leave it heating to a temperature nobody asked for.
            c.stopHeating()
            throw KettleException("The kettle took ${s.setpointF}°F instead of $target°F, so it was stopped.", false)
        }
        updateState(
            _state.value.copy(
                connected = true, currentF = s.temperatureF, targetF = s.setpointF, heating = s.heating,
                holding = s.holding, holdRemainingSec = s.remainingHoldSeconds, onBase = s.onBase, error = null,
            ),
            immediateTile = true,
        )
    }

    private fun waitForIdle(c: KettleBleClient) {
        repeat(8) {
            Thread.sleep(500)
            if (!c.poll().heating) return
        }
        throw KettleException("The kettle did not confirm that it stopped.", false)
    }

    /**
     * Stops heating and holding, and confirms it with a status read. A stop whose acknowledgement
     * got lost still counts once the kettle reports it isn't heating; one it ignored is sent again.
     */
    private fun realStop() = command("Stopping") { c ->
        val ackError = try { c.stopHeating(); null } catch (e: KettleException) { e }
        // The kettle can take a moment to report the change.
        var s = c.poll()
        if (s.heating) { Thread.sleep(700); s = c.poll() }
        if (s.heating) throw ackError ?: KettleException("The kettle is still heating.")
        updateState(
            _state.value.copy(
                connected = true, currentF = s.temperatureF, heating = false, holding = false,
                holdRemainingSec = 0, onBase = s.onBase, error = null,
            ),
            immediateTile = true,
        )
    }

    @Volatile private var commandWaiting = 0
    /** The kettle's own reason for the last refused command, shown instead of the generic error. */
    @Volatile private var lastFailure: String? = null

    /** User commands jump ahead of status polls and get the full retry policy. */
    private fun command(label: String, block: (KettleBleClient) -> Unit) {
        commandWaiting++
        updateState(_state.value.copy(sending = label, error = null), immediateTile = true)
        scope.launch {
            val ok = try { withClient(KettleRetryPolicy.MAX_ATTEMPTS) { block(it) } } finally { commandWaiting-- }
            updateState(
                _state.value.copy(
                    sending = null,
                    error = if (ok) null else lastFailure
                        ?: "Couldn't reach the kettle to ${if (label == "Stopping") "stop" else "start"} it. Try again, or use its button.",
                ),
                immediateTile = true,
            )
            if (ok) refreshOnce()
            ensurePoller()
        }
    }

    /** Status checks in a row that couldn't reach the kettle. */
    private var pollFailures = 0

    private suspend fun refreshOnce() {
        if (commandWaiting > 0) return
        // A dropped link is normal (the kettle lets go of idle links); reconnect once straight away,
        // and only report the kettle as unreachable when that keeps failing.
        val ok = withClient(POLL_ATTEMPTS, reportFailure = false) { c ->
            val s = c.poll()
            val prev = _state.value
            val majorChange = prev.heating != s.heating || prev.holding != s.holding ||
                prev.targetF != s.setpointF || prev.onBase != s.onBase || prev.error != null
            updateState(
                prev.copy(
                    connected = true, currentF = s.temperatureF, targetF = s.setpointF,
                    heating = s.heating, holding = s.holding, holdRemainingSec = s.remainingHoldSeconds,
                    onBase = s.onBase, error = null,
                ),
                immediateTile = majorChange,
            )
        }
        if (ok) {
            pollFailures = 0
        } else if (++pollFailures >= POLL_FAILURES_BEFORE_ERROR) {
            updateState(_state.value.copy(connected = false, busy = false, error = UNREACHABLE), immediateTile = true)
        }
    }

    /** Runs [block] on a connected, authenticated client. Returns false if the kettle couldn't be reached. */
    private suspend fun withClient(
        maxAttempts: Int,
        reportFailure: Boolean = true,
        block: (KettleBleClient) -> Unit,
    ): Boolean = lock.withLock {
        val key = try { keys.load() } catch (e: Exception) { null }
        if (key == null) {
            updateState(_state.value.copy(hasKey = false, error = "Add the kettle key first."), immediateTile = true)
            return@withLock false
        }
        var attempt = 1
        var result: Boolean? = null
        lastFailure = null
        while (result == null) {
            try {
                // The kettle dropped the link since the last call: reconnect rather than write into it.
                if (client?.linkUp == false) { client?.close(); client = null }
                if (client == null) updateState(_state.value.copy(busy = true))
                // Store the client before connecting, so a connect that fails partway is closed below
                // instead of leaking a Bluetooth client (leaks lead to status 257 failures).
                val c = client ?: KettleBleClient(app).also { client = it; it.connectAndAuthenticate(key) }
                updateState(_state.value.copy(busy = false))
                block(c)
                result = true
            } catch (e: Exception) {
                Log.w("Kettle", "attempt $attempt failed", e)
                client?.close(); client = null
                val recoverable = (e as? KettleException)?.recoverable ?: true
                // A kettle that answered but refused gets its own message; a lost link keeps the generic one.
                if (e is KettleException && !e.recoverable) lastFailure = e.message
                if (attempt >= maxAttempts || !KettleRetryPolicy.shouldRetry(attempt, recoverable)) {
                    updateState(
                        if (reportFailure) {
                            _state.value.copy(connected = false, busy = false, error = UNREACHABLE)
                        } else {
                            _state.value.copy(busy = false)
                        },
                        immediateTile = reportFailure,
                    )
                    result = false
                } else {
                    Thread.sleep(KettleRetryPolicy.delayMs(attempt))
                    attempt++
                }
            }
        }
        result == true
    }

    private suspend fun disconnect() = lock.withLock {
        client?.close(); client = null
        updateState(_state.value.copy(connected = false))
    }

    private fun updateState(next: KettleUi, immediateTile: Boolean = false) {
        val prev = _state.value
        _state.value = next
        if (!::app.isInitialized) return
        val now = System.currentTimeMillis()
        val tempChanged = next.currentF != prev.currentF
        if (immediateTile || (tempChanged && now - lastTileUpdateMs >= SURFACE_REFRESH_MIN_MS)) {
            lastTileUpdateMs = now
            requestKettleTileUpdate(app)
            requestKettleComplicationUpdate(app)
        }
    }
}
