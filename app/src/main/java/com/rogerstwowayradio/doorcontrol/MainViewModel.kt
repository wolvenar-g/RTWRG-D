package com.rogerstwowayradio.doorcontrol

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rogerstwowayradio.doorcontrol.data.AppSettings
import com.rogerstwowayradio.doorcontrol.data.CbwClient
import com.rogerstwowayradio.doorcontrol.data.ControllerScanner
import com.rogerstwowayradio.doorcontrol.data.DeviceState
import com.rogerstwowayradio.doorcontrol.data.DoorConfig
import com.rogerstwowayradio.doorcontrol.data.FoundController
import com.rogerstwowayradio.doorcontrol.data.LogEntry
import com.rogerstwowayradio.doorcontrol.data.ScanResult
import com.rogerstwowayradio.doorcontrol.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Conn {
    /** No address saved and auto-find didn't locate a controller. */
    data class NotConfigured(val reason: String) : Conn
    data object Searching : Conn
    data object Connecting : Conn
    data object Online : Conn
    data class Offline(val reason: String) : Conn
}

enum class DoorStatus(val label: String) {
    READY("Ready"), OPEN("Open"), CLOSED("Closed"), ACTIVE("Relay active"), OFFLINE("Offline")
}

data class UiState(
    val conn: Conn = Conn.Connecting,
    val device: DeviceState? = null,
    val busyRelays: Set<Int> = emptySet(),
    val lastUpdated: Long = 0L,
)

/** State of a network scan, shared by the home screen (auto-find) and Settings (Find button). */
sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val progress: Float) : ScanState
    data class Finished(val found: List<FoundController>, val message: String) : ScanState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = SettingsRepository(app)
    private val client = CbwClient()
    private val scanner = ControllerScanner(app)

    val settings: StateFlow<AppSettings?> =
        repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val log: StateFlow<List<LogEntry>> =
        repo.log.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _scan = MutableStateFlow<ScanState>(ScanState.Idle)
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    var unlocked by mutableStateOf(false)
        private set

    private var pollJob: Job? = null
    private var scanJob: Job? = null
    private val refreshNow = Channel<Unit>(Channel.CONFLATED)
    private var backgroundedAt = 0L

    init {
        // First launch (no address saved yet): look for the controller automatically.
        viewModelScope.launch {
            val s = settings.filterNotNull().first()
            if (!s.isConfigured) autoFind()
        }
    }

    // ---- lifecycle -------------------------------------------------------

    fun onForeground() {
        if (backgroundedAt > 0 && System.currentTimeMillis() - backgroundedAt > RELOCK_AFTER_MS) {
            unlocked = false
        }
        backgroundedAt = 0
        startPolling()
    }

    fun onBackground() {
        backgroundedAt = System.currentTimeMillis()
        pollJob?.cancel()
        pollJob = null
    }

    fun tryUnlock(pin: String): Boolean {
        val ok = pin == settings.value?.pin
        if (ok) unlocked = true
        return ok
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                val s = settings.value
                if (s != null && s.isConfigured && _scan.value !is ScanState.Running) refreshOnce(s)
                val wait = ((s?.pollSeconds ?: 3).coerceIn(1, 60)) * 1000L
                withTimeoutOrNull(wait) { refreshNow.receive() }
            }
        }
    }

    fun refresh() { refreshNow.trySend(Unit) }

    private suspend fun refreshOnce(s: AppSettings) {
        val base = s.baseUrl() ?: return
        try {
            val state = client.readState(base, s.username, s.effectivePassword)
            _ui.update { it.copy(conn = Conn.Online, device = state, lastUpdated = System.currentTimeMillis()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(conn = Conn.Offline(CbwClient.friendly(e))) }
        }
    }

    // ---- auto-find -------------------------------------------------------

    /** Scans the Wi-Fi network; results go to [scan]. */
    fun scanNetwork(user: String, password: String, onDone: (ScanState.Finished) -> Unit = {}) {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            _scan.value = ScanState.Running(0f)
            val result = scanner.scan(user, password) { p -> _scan.value = ScanState.Running(p) }
            val finished = when (result) {
                ScanResult.NoWifi -> ScanState.Finished(emptyList(), "Connect the phone to the shop Wi-Fi, then search again.")
                is ScanResult.Done -> ScanState.Finished(
                    result.found,
                    when {
                        result.found.isEmpty() -> "No controller found on ${result.scannedRange}."
                        result.found.size == 1 -> "Found 1 controller."
                        else -> "Found ${result.found.size} controllers."
                    },
                )
            }
            _scan.value = finished
            onDone(finished)
        }
    }

    /** Scan and, if a controller answers, save it and connect - no setup needed. */
    fun autoFind() {
        val s = settings.value ?: AppSettings()
        _ui.update { it.copy(conn = Conn.Searching) }
        scanNetwork(s.username, s.effectivePassword) { result ->
            val pick = result.found.firstOrNull { !it.needsPassword }
            if (pick != null) {
                viewModelScope.launch {
                    repo.saveHost(pick.address)
                    repo.appendLog(LogEntry(System.currentTimeMillis(), true, "Controller found at ${pick.address}"))
                    _ui.update { it.copy(conn = Conn.Connecting) }
                    refresh()
                }
            } else {
                val reason = if (result.found.isNotEmpty()) {
                    "A controller at ${result.found.first().address} needs a password. Enter it in Settings."
                } else result.message
                _ui.update { it.copy(conn = Conn.NotConfigured(reason)) }
            }
        }
    }

    // ---- door control ----------------------------------------------------

    fun statusFor(door: DoorConfig, state: UiState): DoorStatus {
        if (state.conn != Conn.Online) return DoorStatus.OFFLINE
        val dev = state.device ?: return DoorStatus.READY
        if (door.sensorInput in 1..4) {
            val input = dev.inputs[door.sensorInput]
            if (input != null) {
                val closed = if (door.sensorOnMeansClosed) input else !input
                return if (closed) DoorStatus.CLOSED else DoorStatus.OPEN
            }
        }
        return if (dev.relays[door.relay] == true) DoorStatus.ACTIVE else DoorStatus.READY
    }

    fun activate(door: DoorConfig) {
        val s = settings.value ?: return
        val base = s.baseUrl() ?: return
        if (door.relay in _ui.value.busyRelays) return
        _ui.update { it.copy(busyRelays = it.busyRelays + door.relay) }
        viewModelScope.launch {
            try {
                val state = client.pulse(base, s.username, s.effectivePassword, door.relay, s.pulseSeconds)
                _ui.update { it.copy(conn = Conn.Online, device = state, lastUpdated = System.currentTimeMillis()) }
                repo.appendLog(LogEntry(System.currentTimeMillis(), true, "${door.name} operated"))
                // Keep the button locked while the relay is pulsing, so a second tap can't reverse the door.
                delay((s.pulseSeconds * 1000).toLong() + 750)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = CbwClient.friendly(e)
                repo.appendLog(LogEntry(System.currentTimeMillis(), false, "${door.name} FAILED: $why"))
                _messages.tryEmit("${door.name}: $why")
            } finally {
                _ui.update { it.copy(busyRelays = it.busyRelays - door.relay) }
            }
        }
    }

    // ---- settings --------------------------------------------------------

    fun save(s: AppSettings) {
        viewModelScope.launch {
            repo.save(s)
            if (s.isConfigured) {
                _ui.update { it.copy(conn = Conn.Connecting, device = null) }
                refresh()
            } else {
                autoFind()
            }
        }
    }

    fun clearLog() { viewModelScope.launch { repo.clearLog() } }

    suspend fun testConnection(s: AppSettings): String {
        val base = s.baseUrl() ?: return "Enter a controller address first."
        return try {
            val st = client.readState(base, s.username, s.effectivePassword)
            "Connected - ${st.relays.size} relays, ${st.inputs.size} inputs"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Failed - ${CbwClient.friendly(e)}"
        }
    }

    private companion object {
        const val RELOCK_AFTER_MS = 5 * 60 * 1000L
    }
}
