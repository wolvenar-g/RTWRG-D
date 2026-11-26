package com.rogerstwowayradio.doorcontrol

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rogerstwowayradio.doorcontrol.data.AppSettings
import com.rogerstwowayradio.doorcontrol.data.AuthException
import com.rogerstwowayradio.doorcontrol.data.CbwClient
import com.rogerstwowayradio.doorcontrol.data.ConnectFailedException
import com.rogerstwowayradio.doorcontrol.data.DeviceState
import com.rogerstwowayradio.doorcontrol.data.DoorConfig
import com.rogerstwowayradio.doorcontrol.data.LogEntry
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

sealed interface Conn {
    data object NotConfigured : Conn
    data object Connecting : Conn
    data class Online(val viaRemote: Boolean) : Conn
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

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = SettingsRepository(app)
    private val client = CbwClient()

    val settings: StateFlow<AppSettings?> =
        repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val log: StateFlow<List<LogEntry>> =
        repo.log.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    /** PIN lock state (only matters when a PIN is set). */
    var unlocked by mutableStateOf(false)
        private set

    private var pollJob: Job? = null
    private val refreshNow = Channel<Unit>(Channel.CONFLATED)
    private var preferRemote = false
    private var backgroundedAt = 0L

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
                if (s != null) {
                    if (s.isConfigured) refreshOnce(s) else _ui.update { it.copy(conn = Conn.NotConfigured) }
                }
                val wait = ((s?.pollSeconds ?: 3).coerceIn(1, 60)) * 1000L
                withTimeoutOrNull(wait) { refreshNow.receive() }
            }
        }
    }

    fun refresh() { refreshNow.trySend(Unit) }

    private suspend fun refreshOnce(s: AppSettings) {
        try {
            val (state, remote) = withDevice(s, retryAfterRead = true) {
                client.readState(it, s.username, s.password)
            }
            _ui.update {
                it.copy(conn = Conn.Online(remote), device = state, lastUpdated = System.currentTimeMillis())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(conn = Conn.Offline(CbwClient.friendly(e))) }
        }
    }

    /**
     * Runs [block] against the LAN address, falling back to the remote address.
     * For commands that move a door, we only fall back if the first address could not be
     * connected to at all - otherwise a slow reply could cause a second pulse, which would
     * reverse the door.
     */
    private suspend fun <T> withDevice(
        s: AppSettings,
        retryAfterRead: Boolean,
        block: suspend (String) -> T,
    ): Pair<T, Boolean> {
        val local = s.localBase()
        val remote = s.remoteBase()
        val order = buildList<Pair<String, Boolean>> {
            if (preferRemote && remote != null) { add(remote to true); if (local != null) add(local to false) }
            else { if (local != null) add(local to false); if (remote != null) add(remote to true) }
        }
        var last: Exception? = null
        for ((base, isRemote) in order) {
            try {
                val result = block(base)
                preferRemote = isRemote
                return result to isRemote
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthException) {
                throw e
            } catch (e: ConnectFailedException) {
                last = e
            } catch (e: IOException) {
                if (!retryAfterRead) throw e
                last = e
            }
        }
        throw last ?: IOException("No controller address set")
    }

    // ---- door control ----------------------------------------------------

    fun statusFor(door: DoorConfig, state: UiState): DoorStatus {
        if (state.conn !is Conn.Online) return DoorStatus.OFFLINE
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
        if (door.relay in _ui.value.busyRelays) return
        _ui.update { it.copy(busyRelays = it.busyRelays + door.relay) }
        viewModelScope.launch {
            try {
                val (state, remote) = withDevice(s, retryAfterRead = false) {
                    client.pulse(it, s.username, s.password, door.relay, s.pulseSeconds)
                }
                _ui.update { it.copy(conn = Conn.Online(remote), device = state, lastUpdated = System.currentTimeMillis()) }
                repo.appendLog(LogEntry(System.currentTimeMillis(), true, "${door.name} operated" + if (remote) " (remote)" else ""))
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
            preferRemote = false
            _ui.update { it.copy(conn = Conn.Connecting, device = null) }
            refresh()
        }
    }

    fun clearLog() { viewModelScope.launch { repo.clearLog() } }

    suspend fun testConnection(s: AppSettings): String {
        val lines = mutableListOf<String>()
        suspend fun probe(label: String, base: String?) {
            if (base == null) return
            lines += try {
                val st = client.readState(base, s.username, s.password)
                "$label OK - ${st.relays.size} relays, ${st.inputs.size} inputs"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "$label failed - ${CbwClient.friendly(e)}"
            }
        }
        probe("Local:", s.localBase())
        probe("Remote:", s.remoteBase())
        return if (lines.isEmpty()) "Enter a controller address first." else lines.joinToString("\n")
    }

    private companion object {
        const val RELOCK_AFTER_MS = 5 * 60 * 1000L
    }
}
