package com.rogerstwowayradio.doorcontrol.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale

/** Thrown when the controller could not be reached at all (nothing was sent). Safe to retry elsewhere. */
class ConnectFailedException(message: String, cause: Throwable?) : IOException(message, cause)

/** Thrown when the controller rejects the username/password. */
class AuthException : IOException("Controller rejected the username or password")

/** Snapshot of the relay board, parsed from state.xml. */
data class DeviceState(
    val relays: Map<Int, Boolean>,
    val inputs: Map<Int, Boolean>,
) {
    companion object {
        // Matches <relay1state>1</relay1state>, <relay1>1</relay1>, <input2state>0</input2state>, ...
        private val TAG = Regex("<(relay|input)(\\d+)(?:state)?>\\s*([0-9.]+)\\s*</", RegexOption.IGNORE_CASE)

        fun parse(xml: String): DeviceState {
            val relays = mutableMapOf<Int, Boolean>()
            val inputs = mutableMapOf<Int, Boolean>()
            for (m in TAG.findAll(xml)) {
                val n = m.groupValues[2].toIntOrNull() ?: continue
                val on = (m.groupValues[3].toDoubleOrNull() ?: 0.0) != 0.0
                if (m.groupValues[1].equals("relay", ignoreCase = true)) relays[n] = on else inputs[n] = on
            }
            if (relays.isEmpty() && inputs.isEmpty()) {
                throw IOException("Unexpected reply - is this a ControlByWeb controller?")
            }
            return DeviceState(relays, inputs)
        }
    }
}

/**
 * Talks to a ControlByWeb relay board (WebRelay-Quad / X-401 / X-410 family) using the same
 * HTTP commands the original CBW Mobile app used:
 *
 *   read : GET /state.xml
 *   pulse: GET /state.xml?relay{N}State=2&pulseTime{N}={seconds}
 *
 * Authentication is HTTP Basic (username "admin" by default).
 */
class CbwClient {

    suspend fun readState(baseUrl: String, user: String, password: String): DeviceState =
        request("$baseUrl/state.xml", user, password)

    suspend fun pulse(baseUrl: String, user: String, password: String, relay: Int, seconds: Float): DeviceState {
        val t = if (seconds % 1f == 0f) seconds.toInt().toString()
        else String.format(Locale.US, "%.1f", seconds)
        return request("$baseUrl/state.xml?relay${relay}State=2&pulseTime${relay}=$t", user, password)
    }

    private suspend fun request(url: String, user: String, password: String): DeviceState =
        withContext(Dispatchers.IO) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3_000
                readTimeout = 5_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache")
                if (password.isNotEmpty()) {
                    val token = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
                    setRequestProperty("Authorization", "Basic $token")
                }
            }
            try {
                try {
                    conn.connect()
                } catch (e: IOException) {
                    throw ConnectFailedException(friendly(e), e)
                }
                val code = conn.responseCode
                if (code == 401 || code == 403) throw AuthException()
                if (code !in 200..299) throw IOException("Controller returned HTTP $code")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                DeviceState.parse(body)
            } finally {
                conn.disconnect()
            }
        }

    companion object {
        fun friendly(e: Throwable): String = when (e) {
            is AuthException -> e.message ?: "Wrong password"
            is ConnectFailedException -> e.message ?: "Unreachable"
            is UnknownHostException -> "Address not found"
            is SocketTimeoutException -> "Timed out"
            is NoRouteToHostException -> "No route to controller (check Wi-Fi)"
            is ConnectException -> "Connection refused or unreachable"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
