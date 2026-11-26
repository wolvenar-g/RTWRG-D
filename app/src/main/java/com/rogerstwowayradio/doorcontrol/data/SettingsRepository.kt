package com.rogerstwowayradio.doorcontrol.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "door_settings")

/** One garage door, wired to one relay (and optionally one input used as an open/closed sensor). */
data class DoorConfig(
    val relay: Int,
    val name: String,
    val enabled: Boolean = true,
    /** 0 = no sensor, 1..4 = controller input used as a door-position sensor. */
    val sensorInput: Int = 0,
    /** true = input ON means the door is CLOSED (typical for a closed-contact reed switch). */
    val sensorOnMeansClosed: Boolean = true,
)

val DEFAULT_DOORS = listOf(
    DoorConfig(1, "Door 1"),
    DoorConfig(2, "Door 2"),
    DoorConfig(3, "Door 3"),
    DoorConfig(4, "Outback Door"),
)

data class AppSettings(
    /** LAN address of the controller, e.g. 192.168.1.50 or 192.168.1.50:8080 */
    val host: String = "",
    val useHttps: Boolean = false,
    /** Off = controller has no password (current shop setup). */
    val authEnabled: Boolean = false,
    val username: String = "admin",
    val password: String = "",
    val pulseSeconds: Float = 1f,
    val holdToActivate: Boolean = true,
    val pollSeconds: Int = 3,
    /** Empty = no PIN lock. */
    val pin: String = "",
    /** Shows the activity log and controller address on the main screen. */
    val debug: Boolean = false,
    val doors: List<DoorConfig> = DEFAULT_DOORS,
) {
    val isConfigured: Boolean get() = host.isNotBlank()
    /** Password actually sent to the controller ("" = no authentication). */
    val effectivePassword: String get() = if (authEnabled) password else ""

    fun baseUrl(): String? {
        val t = host.trim().trimEnd('/')
        if (t.isEmpty()) return null
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        return (if (useHttps) "https://" else "http://") + t
    }
}

data class LogEntry(val time: Long, val ok: Boolean, val text: String)

class SettingsRepository(private val context: Context) {

    private object K {
        val host = stringPreferencesKey("host")
        val https = booleanPreferencesKey("https")
        val auth = booleanPreferencesKey("auth_enabled")
        val debug = booleanPreferencesKey("debug")
        val user = stringPreferencesKey("user")
        val pass = stringPreferencesKey("pass")
        val pulse = floatPreferencesKey("pulse_seconds")
        val hold = booleanPreferencesKey("hold_to_activate")
        val poll = intPreferencesKey("poll_seconds")
        val pin = stringPreferencesKey("pin")
        val log = stringPreferencesKey("activity_log")
        fun name(i: Int) = stringPreferencesKey("door${i}_name")
        fun enabled(i: Int) = booleanPreferencesKey("door${i}_enabled")
        fun sensor(i: Int) = intPreferencesKey("door${i}_sensor")
        fun onClosed(i: Int) = booleanPreferencesKey("door${i}_on_closed")
    }

    private val prefs: Flow<Preferences> = context.dataStore.data.catch { emit(emptyPreferences()) }

    val settings: Flow<AppSettings> = prefs.map { p ->
        val d = AppSettings()
        AppSettings(
            host = p[K.host] ?: d.host,
            useHttps = p[K.https] ?: d.useHttps,
            authEnabled = p[K.auth] ?: d.authEnabled,
            debug = p[K.debug] ?: d.debug,
            username = p[K.user] ?: d.username,
            password = p[K.pass] ?: d.password,
            pulseSeconds = p[K.pulse] ?: d.pulseSeconds,
            holdToActivate = p[K.hold] ?: d.holdToActivate,
            pollSeconds = p[K.poll] ?: d.pollSeconds,
            pin = p[K.pin] ?: d.pin,
            doors = DEFAULT_DOORS.map { def ->
                val i = def.relay
                DoorConfig(
                    relay = i,
                    name = p[K.name(i)] ?: def.name,
                    enabled = p[K.enabled(i)] ?: def.enabled,
                    sensorInput = p[K.sensor(i)] ?: def.sensorInput,
                    sensorOnMeansClosed = p[K.onClosed(i)] ?: def.sensorOnMeansClosed,
                )
            },
        )
    }

    val log: Flow<List<LogEntry>> = prefs.map { p ->
        (p[K.log] ?: "").lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) null
            else LogEntry(parts[0].toLongOrNull() ?: return@mapNotNull null, parts[1] == "1", parts[2])
        }.toList()
    }

    suspend fun save(s: AppSettings) {
        context.dataStore.edit { p ->
            p[K.host] = s.host.trim()
            p[K.https] = s.useHttps
            p[K.auth] = s.authEnabled
            p[K.debug] = s.debug
            p[K.user] = s.username.trim()
            p[K.pass] = s.password
            p[K.pulse] = s.pulseSeconds
            p[K.hold] = s.holdToActivate
            p[K.poll] = s.pollSeconds
            p[K.pin] = s.pin
            s.doors.forEach { d ->
                p[K.name(d.relay)] = d.name.trim().ifEmpty { "Door ${d.relay}" }
                p[K.enabled(d.relay)] = d.enabled
                p[K.sensor(d.relay)] = d.sensorInput
                p[K.onClosed(d.relay)] = d.sensorOnMeansClosed
            }
        }
    }

    suspend fun saveHost(host: String) {
        context.dataStore.edit { it[K.host] = host }
    }

    suspend fun appendLog(entry: LogEntry) {
        context.dataStore.edit { p ->
            val line = "${entry.time}\t${if (entry.ok) 1 else 0}\t${entry.text.replace('\n', ' ').replace('\t', ' ')}"
            val existing = (p[K.log] ?: "").lineSequence().filter { it.isNotBlank() }.take(MAX_LOG - 1)
            p[K.log] = (sequenceOf(line) + existing).joinToString("\n")
        }
    }

    suspend fun clearLog() {
        context.dataStore.edit { it.remove(K.log) }
    }

    private companion object {
        const val MAX_LOG = 100
    }
}
