package com.jiodialer.app.sip

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.model.WifiSipStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Native Android Wi-Fi & JioFiber Auto-Detector:
 * - Listens to Android ConnectivityManager for Wi-Fi network changes in real time.
 * - Directly probes jiofiber.local.html:5068 (TCP/TLS) right from the phone (no PC bridge needed!).
 * - Triggers automatic SIP field fill and Linphone registration when JioFiber Wi-Fi is detected.
 */
class JioWifiDetector(
    context: Context,
    private val scope: CoroutineScope,
    private val onJioFiberDetected: (host: String, port: Int) -> Unit
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _status = MutableStateFlow(WifiSipStatus())
    val status: StateFlow<WifiSipStatus> = _status.asStateFlow()

    private var callbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scanNow()
        }

        override fun onLost(network: Network) {
            scanNow()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            scanNow()
        }
    }

    fun startMonitoring() {
        if (!callbackRegistered) {
            try {
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                connectivityManager.registerNetworkCallback(request, networkCallback)
                callbackRegistered = true
            } catch (_: Exception) {
                // Fallback to on-demand scan
            }
        }
        scanNow()
    }

    fun stopMonitoring() {
        if (callbackRegistered) {
            runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
    }

    fun updateSipRegistrationState(regState: SipRegState, detail: String? = null) {
        val current = _status.value
        val msg = when (regState) {
            SipRegState.REGISTERED -> "JioFiber SIP Connected • TLS Ready"
            SipRegState.REGISTERING -> "Connecting to JioFiber SIP..."
            SipRegState.FAILED -> detail ?: "SIP Auth Failed • Check Credentials"
            SipRegState.IDLE -> when {
                current.jioFiberDetected -> "JioFiber Wi-Fi Detected • SIP Auto-Filled"
                current.isWifiConnected -> "Wi-Fi Connected • SIM (+91) Ready"
                else -> "Mobile / Offline • SIM (+91) Ready"
            }
        }
        _status.value = current.copy(sipRegState = regState, message = msg)
    }

    fun scanNow(host: String = DEFAULT_JIO_HOST, port: Int = DEFAULT_JIO_PORT) {
        scope.launch {
            val onWifi = isCurrentlyOnWifi()
            if (!onWifi) {
                _status.value = WifiSipStatus(
                    isWifiConnected = false,
                    jioFiberDetected = false,
                    routerHost = host,
                    sipRegState = SipRegState.IDLE,
                    message = "Not on Wi-Fi • Phone SIM (+91) Ready"
                )
                return@launch
            }

            _status.value = _status.value.copy(
                isWifiConnected = true,
                message = "Wi-Fi Detected • Checking $host:$port..."
            )

            val reachable = probeRouterPort(host, port)
            if (reachable) {
                _status.value = _status.value.copy(
                    isWifiConnected = true,
                    jioFiberDetected = true,
                    routerHost = host,
                    message = "JioFiber Wi-Fi Detected • SIP Auto-Filled"
                )
                onJioFiberDetected(host, port)
            } else {
                _status.value = _status.value.copy(
                    isWifiConnected = true,
                    jioFiberDetected = false,
                    routerHost = host,
                    message = "Wi-Fi Connected • SIM (+91) Ready (JioFiber ONT not found)"
                )
            }
        }
    }

    private fun isCurrentlyOnWifi(): Boolean {
        val active = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun probeRouterPort(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 1600)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val DEFAULT_JIO_HOST = "jiofiber.local.html"
        const val DEFAULT_JIO_PORT = 5068
        const val DEFAULT_JIO_DOMAIN = "ue.win.ims.jio.com"
    }
}
