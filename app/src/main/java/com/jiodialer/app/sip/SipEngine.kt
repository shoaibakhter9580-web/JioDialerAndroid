package com.jiodialer.app.sip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.model.SipRegState
import org.linphone.core.Account
import org.linphone.core.Call
import org.linphone.core.CallStats
import org.linphone.core.LogLevel
import org.linphone.core.StreamType
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType

/**
 * Real Native SIP-over-TLS + Audio Engine powered by Linphone SDK.
 * Connects directly from Android over Wi-Fi to JioFiber / AirFiber ONT (:5068).
 */
class SipEngine(
    context: Context,
    private val onRegistrationChanged: (SipRegState, String) -> Unit,
    private val onCallStatusChanged: (stateLabel: String, connected: Boolean, ended: Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var core: Core? = null
    private var toneGenerator: ToneGenerator? = null
    private var trackedCall: Call? = null
    private var lastConfig: SipConfig? = null

    var onReport: (String) -> Unit = {}
    var onIncomingCall: (number: String, name: String) -> Unit = { _, _ -> }

    var isRegistered: Boolean = false
        private set

    private var audioInfo = "codec: none"
    private var maxDown = 0f
    private var maxUp = 0f
    private val logLines = ArrayDeque<String>()
    private var loggingStarted = false

    /** Keeps the SIP and media lines of Linphone's log, without passwords, for a call report. */
    private fun startLogCapture() {
        if (loggingStarted) return
        loggingStarted = true
        val keys = Regex("^(SIP/2.0|INVITE |Warning:|BYE |ACK |CANCEL |Contact:|Reason:|Record-Route:|c=|m=audio|a=candidate|a=rtpmap|a=fmtp|a=sendrecv|a=sendonly|a=recvonly|a=inactive)|octet|AMR|msaaudio|AAudio|[Nn]o RTP")
        val logging = Factory.instance().loggingService
        logging.setLogLevel(LogLevel.Message)
        logging.addListener { _, _, _, message ->
            message.lineSequence().map { it.trim() }.filter { keys.containsMatchIn(it) }.forEach { line ->
                synchronized(logLines) {
                    logLines.addLast(line.take(200))
                    while (logLines.size > 200) logLines.removeFirst()
                }
            }
        }
    }

    private fun copyReport(code: Int) {
        val lines = synchronized(logLines) { logLines.joinToString("\n") }
        val report = "code=$code\n$audioInfo\nmax received=${maxDown} kbit/s, max sent=${maxUp} kbit/s\n$lines"
        runCatching {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("call report", report))
        }
        runCatching { onReport(report) }
    }

    private val coreListener = object : CoreListenerStub() {
        override fun onCallStatsUpdated(core: Core, call: Call, stats: CallStats) {
            if (stats.type == StreamType.Audio) {
                maxDown = maxOf(maxDown, stats.downloadBandwidth)
                maxUp = maxOf(maxUp, stats.uploadBandwidth)
            }
        }

        override fun onAccountRegistrationStateChanged(
            core: Core,
            account: Account,
            state: RegistrationState,
            message: String
        ) {
            when (state) {
                RegistrationState.Ok -> {
                    isRegistered = true
                    onRegistrationChanged(SipRegState.REGISTERED, "Connected")
                }
                RegistrationState.Progress -> {
                    isRegistered = false
                    onRegistrationChanged(SipRegState.REGISTERING, "Registering...")
                }
                RegistrationState.Failed -> {
                    isRegistered = false
                    onRegistrationChanged(SipRegState.FAILED, message.ifBlank { "Registration failed" })
                }
                else -> {
                    isRegistered = false
                    onRegistrationChanged(SipRegState.IDLE, message)
                }
            }
        }

        override fun onCallStateChanged(
            core: Core,
            call: Call,
            state: Call.State,
            message: String
        ) {
            if (state == Call.State.IncomingReceived) {
                if (trackedCall != null && trackedCall != call) {
                    call.decline(Reason.Busy)
                    return
                }
                trackedCall = call
                resetReport()
                val address = call.remoteAddress
                onIncomingCall(address.username ?: "", address.displayName ?: "")
                return
            }
            if (state == Call.State.OutgoingInit && trackedCall == null) trackedCall = call
            // Ignore events from any other call, such as one rejected as busy
            if (trackedCall != call) return
            if (state == Call.State.StreamsRunning) {
                call.currentParams.usedAudioPayloadType?.let {
                    audioInfo = "codec: ${it.mimeType}/${it.clockRate} fmtp=${it.recvFmtp}"
                }
            }
            if (state == Call.State.End || state == Call.State.Error) {
                audioInfo += "\nended: $state ${call.errorInfo.phrase} after ${call.duration}s, last message: $message"
                copyReport(call.errorInfo.protocolCode)
            }
            if (state == Call.State.End || state == Call.State.Error || state == Call.State.Released) {
                trackedCall = null
                audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_NORMAL
            }
            when (state) {
                Call.State.OutgoingInit, Call.State.OutgoingProgress ->
                    onCallStatusChanged("Connecting via JioFiber SIP...", false, false)
                Call.State.OutgoingRinging ->
                    onCallStatusChanged("Ringing...", false, false)
                Call.State.Connected, Call.State.StreamsRunning ->
                    onCallStatusChanged("Connected", true, false)
                Call.State.Paused ->
                    onCallStatusChanged("On hold", true, false)
                Call.State.End, Call.State.Error -> {
                    // Report the router's reason so a dropped call can be diagnosed
                    val code = call.errorInfo.protocolCode
                    android.util.Log.e("JioDialer", "call end $code $message warning=${call.errorInfo.warnings}")
                    val label = if (state == Call.State.Error || code >= 300) {
                        "Call failed: $code $message"
                    } else {
                        "Call ended"
                    }
                    onCallStatusChanged(label, false, true)
                }
                Call.State.Released ->
                    onCallStatusChanged("Call ended", false, true)
                else -> Unit
            }
        }
    }

    private fun resetReport() {
        audioInfo = "codec: none"
        maxDown = 0f
        maxUp = 0f
        synchronized(logLines) { logLines.clear() }
    }

    private var instanceId: String = ""

    fun initialize() {
        if (core != null) return
        try {
            val factory = Factory.instance()
            factory.setDebugMode(false, "JioDialer")
            startLogCapture()
            val created = factory.createCore(null, null, appContext)
            created.setUserAgent("JioJoin", "1.0")
            created.setMediaEncryption(MediaEncryption.None)
            // Required for local JioFiber / AirFiber ONT self-signed TLS certificates on port 5068
            created.verifyServerCertificates(false)
            created.verifyServerCn(false)
            // Identify as the same device the router approved during provisioning
            if (instanceId.isNotBlank()) created.config.setString("misc", "uuid", instanceId)
            created.addListener(coreListener)
            // The app's service plays the phone's own ringtone
            created.isNativeRingingEnabled = false
            created.ring = null
            created.isKeepAliveEnabled = true
            // Change voice bitrate and buffering to suit the network
            created.isAdaptiveRateControlEnabled = true
            created.isAudioAdaptiveJittcompEnabled = true
            // If the other side's hang-up never arrives, end the call once voice stops for 20 s
            created.nortpTimeout = 20
            // The router is reached over IPv4, so keep the voice stream on IPv4 too
            created.isIpv6Enabled = false
            created.start()
            // Louder voice: what you hear, and what the other person hears
            created.playbackGainDb = 6f
            created.micGainDb = 5f
            // Offer only the codecs a phone line normally uses. AMR exists only in the AMR build.
            val wanted = setOf("AMR-WB", "AMR", "PCMA", "PCMU")
            created.audioPayloadTypes.forEach { pt ->
                pt.enable(pt.mimeType.uppercase() in wanted)
                android.util.Log.i("JioDialer", "codec ${pt.mimeType}/${pt.clockRate} on=${pt.enabled()}")
            }
            core = created
        } catch (_: Throwable) {
            core = null
        }

        toneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 75) }.getOrNull()
    }

    fun register(config: SipConfig): Boolean {
        if (config.username.isBlank() || config.password.isBlank()) {
            onRegistrationChanged(SipRegState.IDLE, "Enter SIP username & password in menu")
            return false
        }

        // Never re-register during a call, or again when nothing changed
        if (trackedCall != null) return true
        if (config == lastConfig && isRegistered) return true
        lastConfig = config

        val id = config.uuid.trim().removePrefix("<").removeSuffix(">").removePrefix("urn:uuid:")
        if (id != instanceId) {
            // The ID is read when the core starts, so restart the core
            core?.removeListener(coreListener)
            core?.stop()
            core = null
            instanceId = id
        }
        if (core == null) initialize()
        val c = core ?: run {
            onRegistrationChanged(SipRegState.FAILED, "SIP engine unavailable on this device")
            return false
        }

        return try {
            c.clearAllAuthInfo()
            c.clearAccounts()

            val domain = config.sipServer.trim()
                .replace("ue.win.ims.jio.com", "ue.wln.ims.jio.com")
                .ifBlank { "ue.wln.ims.jio.com" }

            val proxyRaw = config.outboundProxy.trim().ifBlank {
                "${JioWifiDetector.DEFAULT_JIO_HOST}:${JioWifiDetector.DEFAULT_JIO_PORT}"
            }

            val transportType = when (config.transport.uppercase()) {
                "TCP" -> TransportType.Tcp
                "UDP" -> TransportType.Udp
                else -> TransportType.Tls
            }

            // Strip any @domain if pasted, then build JioFiber's required Login ID (no '+')
            val cleanUser = config.username.trim().substringBefore("@")
            val authLogin = "${cleanUser.removePrefix("+")}@$domain"

            val factory = Factory.instance()
            val authInfo = factory.createAuthInfo(
                cleanUser,
                authLogin,
                config.password.trim(),
                null,
                null,
                domain
            )
            c.addAuthInfo(authInfo)

            val accountParams = c.createAccountParams()
            val identity = factory.createAddress("sip:$cleanUser@$domain")
            val proxyAddr = factory.createAddress("sip:$proxyRaw")
            proxyAddr?.setTransport(transportType)

            if (identity != null) {
                identity.setDisplayName(config.displayName.ifBlank { "JioFiber Phone" })
                accountParams.setIdentityAddress(identity)
            }
            if (proxyAddr != null) {
                accountParams.setServerAddress(proxyAddr)
                accountParams.setRoutesAddresses(arrayOf(proxyAddr))
                accountParams.setOutboundProxyEnabled(true)
            }
            // Router expects <00000000-0000-1000-8000-0000XXXXXXXX>, without "urn:uuid:".
            // Linphone keeps this value instead of adding its own.
            if (instanceId.isNotBlank()) {
                accountParams.contactParameters = "+sip.instance=\"<$instanceId>\""
            }
            accountParams.setExpires(300)
            accountParams.setRegisterEnabled(true)

            val account = c.createAccount(accountParams)
            c.addAccount(account)
            c.setDefaultAccount(account)
            onRegistrationChanged(SipRegState.REGISTERING, "Registering over ${config.transport}...")
            true
        } catch (e: Exception) {
            onRegistrationChanged(SipRegState.FAILED, e.message ?: "SIP setup error")
            false
        }
    }

    fun startCall(normalizedNumber: String): Boolean {
        val c = core ?: return false
        return try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            resetReport()
            // Clear any call left over from before, which would make the new one fail
            trackedCall = null
            c.terminateAllCalls()
            core?.isMicEnabled = true
            val remote = c.interpretUrl(normalizedNumber) ?: return false
            val params = c.createCallParams(null) ?: return false
            params.isVideoEnabled = false
            params.mediaEncryption = MediaEncryption.None
            c.inviteAddressWithParams(remote, params) != null
        } catch (_: Exception) {
            false
        }
    }

    fun answer(): Boolean {
        val call = trackedCall ?: return false
        val c = core ?: return false
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        c.isMicEnabled = true
        val params = c.createCallParams(call) ?: return false
        params.isVideoEnabled = false
        params.mediaEncryption = MediaEncryption.None
        return call.acceptWithParams(params) == 0
    }

    fun setMuted(muted: Boolean) {
        core?.setMicEnabled(!muted)
    }

    fun setSpeaker(enabled: Boolean) {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = enabled
    }

    fun setHold(hold: Boolean) {
        val call = core?.getCurrentCall() ?: return
        if (hold) call.pause() else call.resume()
    }

    fun sendDtmf(digit: Char) {
        playKeypadTone(digit)
        core?.getCurrentCall()?.sendDtmf(digit)
    }

    fun playKeypadTone(digit: Char) {
        val tone = when (digit) {
            '0' -> ToneGenerator.TONE_DTMF_0
            '1' -> ToneGenerator.TONE_DTMF_1
            '2' -> ToneGenerator.TONE_DTMF_2
            '3' -> ToneGenerator.TONE_DTMF_3
            '4' -> ToneGenerator.TONE_DTMF_4
            '5' -> ToneGenerator.TONE_DTMF_5
            '6' -> ToneGenerator.TONE_DTMF_6
            '7' -> ToneGenerator.TONE_DTMF_7
            '8' -> ToneGenerator.TONE_DTMF_8
            '9' -> ToneGenerator.TONE_DTMF_9
            '*' -> ToneGenerator.TONE_DTMF_S
            '#' -> ToneGenerator.TONE_DTMF_P
            else -> return
        }
        runCatching { toneGenerator?.startTone(tone, 110) }
    }

    fun hangup() {
        runCatching {
            val call = trackedCall ?: core?.getCurrentCall()
            if (call?.state == Call.State.IncomingReceived) call.decline(Reason.Declined) else call?.terminate()
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    fun destroy() {
        runCatching {
            hangup()
            core?.removeListener(coreListener)
            core?.stop()
            core = null
            toneGenerator?.release()
            toneGenerator = null
        }
    }
}
