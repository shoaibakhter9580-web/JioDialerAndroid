package com.jiodialer.app.sip

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.model.WifiSipStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Inet4Address

/**
 * Native Android Wi-Fi & JioFiber Auto-Detector:
 * - Listens to Android ConnectivityManager for Wi-Fi network changes in real time.
 * - Checks the Jio hostname and the Wi-Fi gateway for the local SIP proxy.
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
    private var scanJob: Job? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scanNow()
        }

        override fun onLost(network: Network) {
            scanNow()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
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
        scanJob?.cancel()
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
            SipRegState.IDLE -> detail?.takeIf { it.isNotBlank() } ?: when {
                current.jioFiberDetected -> "Jio Wi-Fi detected • SIP account setup required"
                current.isWifiConnected -> "Wi-Fi Connected • SIM (+91) Ready"
                else -> "Mobile / Offline • SIM (+91) Ready"
            }
        }
        _status.value = current.copy(sipRegState = regState, message = msg)
    }

    fun scanNow(host: String = DEFAULT_JIO_HOST, port: Int = DEFAULT_JIO_PORT) {
        scope.launch {
            scanJob?.cancel()
            scanJob = launch scan@{
                val wifi = wifiNetwork()
                if (wifi == null) {
                    _status.value = WifiSipStatus(
                        routerHost = host,
                        message = "Not on Wi-Fi • Phone SIM (+91) Ready"
                    )
                    return@scan
                }

                val detected = findProxy(wifi, host, port)
                if (wifi != wifiNetwork()) return@scan
                val current = _status.value
                val message = when {
                    current.sipRegState != SipRegState.IDLE -> current.message
                    detected != null -> "Jio Wi-Fi detected • Checking SIP account"
                    else -> "Wi-Fi connected • Jio SIP proxy unavailable"
                }
                _status.value = current.copy(
                    isWifiConnected = true,
                    jioFiberDetected = detected != null,
                    routerHost = detected ?: host,
                    message = message
                )
                if (detected != null) onJioFiberDetected(detected, port)
            }
        }
    }

    suspend fun findDefaultSipProxy(): String? {
        val wifi = wifiNetwork() ?: return null
        val host = findProxy(wifi, DEFAULT_JIO_HOST, DEFAULT_JIO_PORT) ?: return null
        return if (wifi == wifiNetwork()) "$host:$DEFAULT_JIO_PORT" else null
    }

    @Suppress("DEPRECATION")
    private fun wifiNetwork(): Network? {
        val available = listOfNotNull(connectivityManager.boundNetworkForProcess, connectivityManager.activeNetwork) +
            connectivityManager.allNetworks
        return available.firstOrNull {
            connectivityManager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private suspend fun findProxy(wifi: Network, host: String, port: Int): String? =
        withContext(Dispatchers.IO) {
            val gateway = connectivityManager.getLinkProperties(wifi)?.routes.orEmpty()
                .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress
            listOfNotNull(host, gateway).distinct().firstOrNull { candidate ->
                runCatching {
                    val address = wifi.getByName(candidate)
                    wifi.socketFactory.createSocket().use { socket ->
                        socket.connect(InetSocketAddress(address, port), 1500)
                    }
                }.isSuccess
            }
        }

    companion object {
        const val DEFAULT_JIO_HOST = "jiofiber.local"
        const val DEFAULT_JIO_PORT = 5068
        const val DEFAULT_JIO_DOMAIN = "ue.wln.ims.jio.com"
    }
}
