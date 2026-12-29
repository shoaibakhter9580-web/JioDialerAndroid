package com.jiodialer.app.sip

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class ProvisionedSip(
    val gatewayIp: String,
    val sipServer: String,
    val outboundProxy: String,
    val username: String,
    val password: String,
    val uuid: String
)

sealed class ProvisionResult {
    data class Success(val sip: ProvisionedSip) : ProvisionResult()
    data class OtpRequired(
        val gatewayIp: String,
        val maskedPhone: String,
        val sessionCookie: String,
        val deviceMac: String
    ) : ProvisionResult()
    data class Error(val message: String) : ProvisionResult()
}

/**
 * Auto-detects JioFiber / Jio AirFiber ONT routers on the local Wi-Fi network
 * and fetches SIP credentials + UUID from the router's Juice provisioning server (:8443).
 */
object JioAutoProvisioner {

    private const val PROVISION_PORT = 8443
    private const val SIP_TLS_PORT = 5068

    /**
     * Scans active Wi-Fi gateway + common JioFiber (192.168.29.1) and
     * AirFiber (192.168.31.1) router IPs to find an active Juice server.
     */
    suspend fun detectRouter(context: Context): String? = withContext(Dispatchers.IO) {
        val candidates = linkedSetOf<String>()
        getActiveWifiGateway(context)?.let { candidates.add(it) }
        candidates.add("192.168.29.1")
        candidates.add("192.168.31.1")
        candidates.add("jiofiber.local.html")

        for (host in candidates) {
            if (isPortOpen(host, PROVISION_PORT, 1500)) {
                return@withContext host
            }
        }
        null
    }

    /**
     * Step 1 of Auto-Fill: Detects AirFiber/JioFiber and requests SIP XML.
     * Returns Success if already whitelisted, or OtpRequired if the router sent an SMS OTP.
     */
    suspend fun autoDetectAndFetch(
        context: Context,
        customMac: String? = null
    ): ProvisionResult = withContext(Dispatchers.IO) {
        val gateway = detectRouter(context)
            ?: return@withContext ProvisionResult.Error(
                "No JioFiber or AirFiber router found on Wi-Fi (port 8443 unreachable)."
            )

        val mac = (customMac?.trim()?.takeIf { it.isNotEmpty() } ?: buildStableDeviceMac(context))
            .lowercase()

        val url = "https://$gateway:$PROVISION_PORT/" +
            "?IMEI=&rcs_profile=joyn_blackbird&rcs_version=5.1B&mac_address=$mac"

        try {
            val conn = openTrustAllConnection(url)
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "JioJoin/1.0")

            val code = conn.responseCode
            val cookie = conn.headerFields["Set-Cookie"]?.joinToString("; ") {
                it.substringBefore(";")
            }.orEmpty()
            val maskedPhone = conn.getHeaderField("x-amn").orEmpty()
            val body = runCatching {
                conn.inputStream.bufferedReader().use { it.readText() }
            }.getOrDefault("")
            conn.disconnect()

            if (code == 200 && body.contains("userpwd", ignoreCase = true)) {
                val parsed = parseProvisioningXml(body, gateway, mac)
                return@withContext if (parsed != null) {
                    ProvisionResult.Success(parsed)
                } else {
                    ProvisionResult.Error("Router replied, but SIP XML could not be parsed.")
                }
            }

            if (code == 200 && maskedPhone.isNotBlank()) {
                return@withContext ProvisionResult.OtpRequired(
                    gatewayIp = gateway,
                    maskedPhone = maskedPhone,
                    sessionCookie = cookie,
                    deviceMac = mac
                )
            }

            ProvisionResult.Error("Router ($gateway) returned HTTP $code. Check Jio Wi-Fi connection.")
        } catch (e: Exception) {
            ProvisionResult.Error("Provisioning error: ${e.message ?: "Connection failed"}")
        }
    }

    /**
     * Step 2 of Auto-Fill (only when OtpRequired): Submits the SMS OTP to whitelist
     * this device and retrieve the SIP XML config.
     */
    suspend fun submitOtp(
        gatewayIp: String,
        otp: String,
        sessionCookie: String,
        deviceMac: String
    ): ProvisionResult = withContext(Dispatchers.IO) {
        val cleanOtp = otp.trim()
        if (cleanOtp.isEmpty()) {
            return@withContext ProvisionResult.Error("Please enter the OTP sent to your Jio number.")
        }

        val url = "https://$gatewayIp:$PROVISION_PORT/?OTP=$cleanOtp"
        try {
            val conn = openTrustAllConnection(url)
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "JioJoin/1.0")
            if (sessionCookie.isNotBlank()) {
                conn.setRequestProperty("Cookie", sessionCookie)
            }

            val code = conn.responseCode
            val body = runCatching {
                conn.inputStream.bufferedReader().use { it.readText() }
            }.getOrDefault("")
            conn.disconnect()

            if (code == 200 && body.contains("userpwd", ignoreCase = true)) {
                val parsed = parseProvisioningXml(body, gatewayIp, deviceMac)
                return@withContext if (parsed != null) {
                    ProvisionResult.Success(parsed)
                } else {
                    ProvisionResult.Error("OTP accepted, but SIP config XML was incomplete.")
                }
            }

            ProvisionResult.Error("OTP verification failed (HTTP $code). Double-check the OTP.")
        } catch (e: Exception) {
            ProvisionResult.Error("OTP error: ${e.message ?: "Connection failed"}")
        }
    }

    private fun parseProvisioningXml(
        xml: String,
        gatewayIp: String,
        deviceMac: String
    ): ProvisionedSip? {
        var realm = ""
        var username = ""
        var password = ""
        var uuid = ""

        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("parm", ignoreCase = true)) {
                val name = parser.getAttributeValue(null, "name").orEmpty().lowercase()
                val value = parser.getAttributeValue(null, "value").orEmpty().trim()
                when (name) {
                    "realm" -> if (value.isNotEmpty()) realm = value
                    "username" -> if (value.isNotEmpty() && username.isEmpty()) username = value
                    "userpwd" -> if (value.isNotEmpty()) password = value
                    "uuid_value" -> if (value.isNotEmpty()) uuid = value
                }
            }
            event = parser.next()
        }

        if (username.isBlank() || password.isBlank()) return null

        val cleanServer = realm.ifBlank { "ue.wln.ims.jio.com" }
        val cleanUser = username.substringBefore("@")
            .let { if (it.startsWith("+")) it else "+$it" }
        val macHex = deviceMac.replace(":", "").uppercase()
        val finalUuid = uuid.ifBlank { "00000000-0000-1000-8000-$macHex" }

        // Use direct gateway IP so AdGuard Private DNS stays 100% compatible
        return ProvisionedSip(
            gatewayIp = gatewayIp,
            sipServer = cleanServer,
            outboundProxy = "$gatewayIp:$SIP_TLS_PORT",
            username = cleanUser,
            password = password,
            uuid = finalUuid
        )
    }

    private fun getActiveWifiGateway(context: Context): String? {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
            val props = cm.getLinkProperties(network) ?: return null
            props.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress
        }.getOrNull()
    }

    private fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    private fun buildStableDeviceMac(context: Context): String {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            .orEmpty()
            .filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            .padEnd(12, 'a')
            .take(12)
        return raw.chunked(2).joinToString(":")
    }

    private fun openTrustAllConnection(urlStr: String): HttpsURLConnection {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAll, SecureRandom())

        return (URL(urlStr).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = sslContext.socketFactory
            hostnameVerifier = HostnameVerifier { _, _ -> true }
            connectTimeout = 5000
            readTimeout = 5000
        }
    }
}
