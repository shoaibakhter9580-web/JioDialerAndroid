package com.jiodialer.app.sip

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Xml
import com.jiodialer.app.model.SipConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.Inet4Address
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class JioProvisioningException(message: String) : Exception(message)

class JioAutoProvisioner(private val connectivity: ConnectivityManager) {
    class OtpSession internal constructor(
        val maskedPhone: String?,
        internal val network: Network,
        internal val gateway: String,
        internal val mac: String,
        internal val fingerprint: String,
        internal val cookie: String
    )

    private class Reply(val code: Int, val body: String, val maskedPhone: String?, val cookie: String)

    suspend fun sendOtp(macInput: String, fingerprintInput: String): OtpSession = withContext(Dispatchers.IO) {
        val mac = macInput.trim().lowercase()
        if (!mac.matches(Regex("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}"))) {
            throw JioProvisioningException("Enter the MAC address shown in Android settings for this Wi-Fi network.")
        }
        val fingerprint = fingerprintInput.replace(":", "").filterNot(Char::isWhitespace).lowercase()
        if (fingerprint.isNotEmpty() && !fingerprint.matches(Regex("[0-9a-f]{64}"))) {
            throw JioProvisioningException("Enter the router certificate’s 64-digit SHA-256 fingerprint.")
        }

        val wifi = connectedWifiNetwork(connectivity)
            ?: throw JioProvisioningException("Connect directly to your JioFiber or AirFiber Wi-Fi.")
        val gateway = connectivity.getLinkProperties(wifi)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
        if (gateway == null || !gateway.isSiteLocalAddress) {
            throw JioProvisioningException("Could not identify your Wi-Fi router’s local address.")
        }
        val host = gateway.hostAddress
            ?: throw JioProvisioningException("Could not identify your Wi-Fi router’s local address.")
        val reply = request(wifi, host, fingerprint, deviceQuery(mac, register = true))
        if (reply.code != 200 || (reply.maskedPhone.isNullOrBlank() && reply.cookie.isBlank())) {
            throw JioProvisioningException("The router did not start an OTP session. Check Jio voice activation in MyJio.")
        }
        OtpSession(reply.maskedPhone, wifi, host, mac, fingerprint, reply.cookie)
    }

    suspend fun verifyOtp(session: OtpSession, otp: String): SipConfig = withContext(Dispatchers.IO) {
        val code = otp.trim()
        if (!code.matches(Regex("[0-9]{4,10}"))) {
            throw JioProvisioningException("Enter the digits from the Jio OTP message.")
        }
        if (!isWifiNetwork(connectivity, session.network)) {
            throw JioProvisioningException("Wi-Fi changed. Reconnect to your Jio router and request a new OTP.")
        }
        val currentGateway = connectivity.getLinkProperties(session.network)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        if (currentGateway != session.gateway) {
            throw JioProvisioningException("Wi-Fi changed. Reconnect to your Jio router and request a new OTP.")
        }

        val verified = request(session.network, session.gateway, session.fingerprint, "OTP=$code", session.cookie)
        if (verified.code != 200) throw JioProvisioningException("Jio did not accept that OTP.")
        parseSip(verified.body, session.gateway)?.let { return@withContext it }

        // Some routers return the approved profile in a separate response after verification.
        val approved = request(
            session.network, session.gateway, session.fingerprint,
            deviceQuery(session.mac, register = false), verified.cookie.ifBlank { session.cookie }
        )
        if (approved.code != 200) throw JioProvisioningException("Jio did not release an approved SIP profile.")
        parseSip(approved.body, session.gateway)
            ?: throw JioProvisioningException("Jio did not return a complete SIP profile. Check the OTP or voice activation.")
    }

    private fun deviceQuery(mac: String, register: Boolean): String {
        val params = listOf(
            "terminal_sw_version" to "RCSAndrd",
            "terminal_vendor" to "JioDialerAndroid",
            "terminal_model" to "JioDialerAndroid",
            "SMS_port" to "0",
            "act_type" to "volatile",
            "IMSI" to "",
            "msisdn" to "",
            "IMEI" to "",
            "vers" to "0",
            "token" to "",
            "rcs_state" to "0",
            "rcs_version" to "5.1B",
            "rcs_profile" to "joyn_blackbird",
            "client_vendor" to "JUIC",
            "default_sms_app" to "2",
            "default_vvm_app" to "0",
            "device_type" to "vvm",
            "client_version" to "JSEAndrd-1.0",
            "mac_address" to mac,
            "alias" to "JioDialerAndroid",
            "nwk_intf" to "wifi"
        )
        val operation = if (register) params + ("op_type" to "add") else params
        return operation.joinToString("&", postfix = "&") { (key, value) -> "$key=${Uri.encode(value)}" }
    }

    private fun request(
        network: Network,
        host: String,
        fingerprint: String,
        query: String,
        cookie: String = ""
    ): Reply {
        val connection = try {
            network.openConnection(URL("https://$host:8443/?$query")) as HttpsURLConnection
        } catch (_: IOException) {
            throw JioProvisioningException("Router setup on port 8443 could not be reached over Wi-Fi.")
        }
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("Accept", "application/xml, text/plain")
            if (cookie.isNotBlank()) connection.setRequestProperty("Cookie", cookie)
            if (fingerprint.isNotEmpty()) {
                connection.sslSocketFactory = pinnedContext(fingerprint).socketFactory
                connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { name, _ -> name == host }
            }
            val status = connection.responseCode
            val body = if (status == 200) {
                connection.inputStream.bufferedReader().use { reader ->
                    val text = StringBuilder()
                    val chars = CharArray(1024)
                    while (true) {
                        val count = reader.read(chars)
                        if (count == -1) break
                        if (text.length + count > 131_072) throw JioProvisioningException("The router reply is too large.")
                        text.append(chars, 0, count)
                    }
                    text.toString()
                }
            } else {
                ""
            }
            return Reply(status, body, connection.getHeaderField("X-AMN"),
                connection.getHeaderField("Set-Cookie").orEmpty().substringBefore(';').trim())
        } catch (_: SSLHandshakeException) {
            throw JioProvisioningException("Android could not verify the router certificate. Use its verified SHA-256 fingerprint.")
        } catch (_: IOException) {
            throw JioProvisioningException("SIP calling and setup use separate ports. Router setup on port 8443 could not be reached.")
        } finally {
            connection.disconnect()
        }
    }

    private fun pinnedContext(fingerprint: String): SSLContext {
        val expected = fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val verifier = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are unsupported.")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val certificate = chain?.firstOrNull() ?: throw CertificateException("Missing router certificate.")
                val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                if (!MessageDigest.isEqual(expected, actual)) throw CertificateException("Router certificate does not match.")
                certificate.checkValidity()
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(verifier), null) }
    }

    private fun parseSip(xml: String, host: String): SipConfig? = runCatching {
        val fields = mutableMapOf<String, String>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(StringReader(xml))
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "parm") {
                val name = parser.getAttributeValue(null, "name").orEmpty().lowercase()
                val value = parser.getAttributeValue(null, "value").orEmpty().trim()
                if (name.isNotEmpty() && value.isNotEmpty()) fields[name] = value
            }
            parser.next()
        }
        val username = fields["username"].orEmpty().substringBefore('@')
        val password = fields["userpwd"].orEmpty()
        val domain = (fields["home_network_domain_name"] ?: fields["realm"]
            ?: JioWifiDetector.DEFAULT_JIO_DOMAIN).lowercase()
        require(username.matches(Regex("[+]?[0-9]{10,15}")))
        require(password.isNotBlank() && password.length <= 1024 && password.none { it.isISOControl() })
        require(domain in setOf(JioWifiDetector.DEFAULT_JIO_DOMAIN, "ue.win.ims.jio.com"))
        val uuid = fields["uuid_value"].orEmpty().removeSurrounding("<", ">").removePrefix("urn:uuid:")
        if (uuid.isNotEmpty()) require(UUID.fromString(uuid).toString().equals(uuid, ignoreCase = true))
        SipConfig(
            sipServer = JioWifiDetector.DEFAULT_JIO_DOMAIN,
            outboundProxy = "$host:${JioWifiDetector.DEFAULT_JIO_PORT}",
            username = username,
            password = password,
            uuid = uuid
        )
    }.getOrNull()
}

internal fun isWifiNetwork(manager: ConnectivityManager, network: Network): Boolean =
    manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

@Suppress("DEPRECATION")
internal fun connectedWifiNetwork(manager: ConnectivityManager): Network? =
    (listOfNotNull(manager.boundNetworkForProcess, manager.activeNetwork) + manager.allNetworks)
        .firstOrNull { isWifiNetwork(manager, it) }
