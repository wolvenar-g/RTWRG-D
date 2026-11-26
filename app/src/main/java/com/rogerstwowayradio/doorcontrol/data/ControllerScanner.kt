package com.rogerstwowayradio.doorcontrol.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

data class FoundController(
    val address: String,
    val relays: Int,
    val inputs: Int,
    /** Controller answered but asked for a password. */
    val needsPassword: Boolean,
)

sealed interface ScanResult {
    data object NoWifi : ScanResult
    data class Done(val found: List<FoundController>, val scannedRange: String) : ScanResult
}

/**
 * Finds ControlByWeb controllers on the phone's Wi-Fi network by asking every address
 * on the local /24 for /state.xml. Takes a few seconds and needs no configuration.
 */
class ControllerScanner(private val context: Context) {

    suspend fun scan(
        user: String,
        password: String,
        onProgress: (Float) -> Unit = {},
    ): ScanResult = coroutineScope {
        val (myIp, prefix) = localIpv4() ?: return@coroutineScope ScanResult.NoWifi
        // Never scan more than the phone's own /24 (254 addresses).
        val p = prefix.coerceIn(24, 30)
        val mask = -1 shl (32 - p)
        val network = myIp and mask
        val size = 1 shl (32 - p)
        val hosts = (1 until size - 1).map { network + it }.filter { it != myIp }
        val range = "${ipToString(network)}/$p"

        val gate = Semaphore(48)
        val done = AtomicInteger()
        val results = hosts.map { h ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val r = probe(ipToString(h), user, password)
                    onProgress(done.incrementAndGet().toFloat() / hosts.size)
                    r
                }
            }
        }.awaitAll().filterNotNull()

        ScanResult.Done(
            found = results.sortedWith(compareBy<FoundController> { it.needsPassword }.thenBy { lastOctet(it.address) }),
            scannedRange = range,
        )
    }

    /** Returns this phone's IPv4 address (as an Int) and prefix length on Wi-Fi/Ethernet, or null. */
    private fun localIpv4(): Pair<Int, Int>? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val net = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        val lan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!lan) return null
        val link = cm.getLinkProperties(net) ?: return null
        val la = link.linkAddresses.firstOrNull {
            it.address is Inet4Address && !it.address.isLoopbackAddress
        } ?: return null
        val b = la.address.address
        val ip = ((b[0].toInt() and 255) shl 24) or ((b[1].toInt() and 255) shl 16) or
            ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255)
        return ip to la.prefixLength
    }

    private fun probe(ip: String, user: String, password: String): FoundController? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("http://$ip/state.xml").openConnection() as HttpURLConnection).apply {
                connectTimeout = 700
                readTimeout = 1500
                useCaches = false
                instanceFollowRedirects = false
                if (password.isNotEmpty()) {
                    val token = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
                    setRequestProperty("Authorization", "Basic $token")
                }
            }
            when (conn.responseCode) {
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText().take(16_000) }
                    val st = DeviceState.parse(body) // throws if it isn't a ControlByWeb reply
                    if (st.relays.isEmpty()) null else FoundController(ip, st.relays.size, st.inputs.size, false)
                }
                401 -> {
                    val realm = conn.getHeaderField("WWW-Authenticate").orEmpty()
                    if (realm.contains("Basic", ignoreCase = true)) FoundController(ip, 0, 0, true) else null
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun ipToString(ip: Int) =
        "${(ip ushr 24) and 255}.${(ip ushr 16) and 255}.${(ip ushr 8) and 255}.${ip and 255}"

    private fun lastOctet(addr: String) = addr.substringAfterLast('.').toIntOrNull() ?: 0
}
