package com.jiodialer.app.sip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.utils.PhoneFormat
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.CallListenerStub
import org.linphone.core.CallParams
import org.linphone.core.CallStats
import org.linphone.core.LogLevel
import org.linphone.core.StreamType
import org.linphone.core.SupportLevel
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.Headers
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType
import java.net.Inet4Address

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
    private data class SipRetry(val destination: String, val codec: String? = null)

    private data class OutgoingAttempt(
        val number: String,
        val remainingCodecs: ArrayDeque<String>,
        var destination: String = number,
        var remoteAlerted: Boolean = false,
        var retryAfterRelease: SipRetry? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private data class IncomingSetup(
        val call: Call,
        val id: String?,
        val receivedAt: Long,
        val reliableRinging: Boolean,
        val requiresPreconditions: Boolean,
        val previousSupport: SupportLevel,
        var acknowledged: Boolean = false,
        var earlyUpdateReceived: Boolean = false,
        var lastProgress: Long = 0L,
        var answerRequestedAt: Long? = null,
        var answerSentAt: Long? = null,
        var finalAckReceived: Boolean = false,
        var streamsRunning: Boolean = false,
        var presentedAt: Long? = null
    )

    private var incomingSetup: IncomingSetup? = null
    private var ringPresentation: Runnable? = null
    private var ringTimeout: Runnable? = null
    private var pendingAnswer: Runnable? = null
    val isPreparingIncomingCall: Boolean
        get() = incomingSetup?.let { it.presentedAt == null } == true
    private val amrCodecs = listOf("AMR-WB", "AMR")
    private val preferredCodecs = listOf("EVS") + amrCodecs + listOf("PCMA", "PCMU")
    private val isJioAccount: Boolean
        get() = lastConfig?.sipServer?.trim()?.endsWith(".ims.jio.com", ignoreCase = true) == true
    private var outgoingAttempt: OutgoingAttempt? = null
    private var lastConfig: SipConfig? = null
    private var isRegistering = false
    private var registrationDenied = false
    private var speakerRequested = false
    private var previousOutput: AudioDevice? = null

    var onAudioCodecChanged: (String) -> Unit = {}
    var onReport: (String) -> Unit = {}
    var onIncomingCall: (number: String, name: String) -> Unit = { _, _ -> }
    var onMissedDuringSetup: (number: String, name: String) -> Unit = { _, _ -> }

    var isRegistered: Boolean = false
        private set

    private var audioInfo = "codec: none"
    private var maxDown = 0f
    private var maxUp = 0f
    private val logLines = ArrayDeque<String>()
    private var loggingStarted = false
    private val prackRequest = Regex("(?m)^[ \\t]*PRACK[ \\t]+\\S+[ \\t]+SIP/2\\.0[ \\t]*\\r?$")
    private val sipCallId = Regex("(?im)^[ \\t]*(?:Call-ID|i):[ \\t]*([^\\s]+)")
    private val rackInvite = Regex("(?im)^[ \\t]*RAck:[ \\t]*[0-9]+[ \\t]+[0-9]+[ \\t]+INVITE[ \\t]*\\r?$")

    /** Keeps the SIP and media lines of Linphone's log, without passwords, for a call report. */
    private fun startLogCapture() {
        if (loggingStarted) return
        loggingStarted = true
        val keys = Regex("^(SIP/2.0|INVITE |Warning:|BYE |ACK |PRACK |UPDATE |CANCEL |CSeq:|Require:|Supported:|RSeq:|RAck:|Content-Type:|Contact:|Reason:|Record-Route:|c=|m=audio|a=candidate|a=rtpmap|a=fmtp|a=ptime|a=maxptime|a=rtcp-mux|a=group:|a=sendrecv|a=sendonly|a=recvonly|a=inactive)|octet|AMR|msaaudio|AAudio|[Nn]o RTP")
        val logging = Factory.instance().loggingService
        logging.setLogLevel(LogLevel.Message)
        logging.addListener { _, _, _, message ->
            if (prackRequest.containsMatchIn(message)) {
                val id = sipCallId.find(message)?.groupValues?.get(1)
                if (id != null && rackInvite.containsMatchIn(message)) {
                    mainHandler.post {
                        incomingSetup?.takeIf { it.id == id && !it.acknowledged }?.let {
                            it.acknowledged = true
                            it.lastProgress = SystemClock.elapsedRealtime()
                            scheduleRinging(it)
                        }
                    }
                }
            }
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
        val incoming = incomingSetup?.let {
            "\nringing presented=" + (it.presentedAt != null) + ", ring delay=" +
                (it.presentedAt?.minus(it.receivedAt)?.let { delay -> "${delay}ms" } ?: "n/a") +
                ", PRACK received=" + it.acknowledged +
                ", early UPDATE=" + it.earlyUpdateReceived +
                ", final ACK=" + it.finalAckReceived +
                ", answer wait=" + (it.answerRequestedAt?.let { tap ->
                    it.answerSentAt?.minus(tap)?.let { delay -> "${delay}ms" } ?: "pending"
                } ?: "n/a")
        }.orEmpty()
        val rtpBound = core?.config?.getString("rtp", "bind_address", null)?.isNotBlank() == true
        val report = "code=$code\n$audioInfo$incoming\nRTP bound to Wi-Fi=$rtpBound\nmax received=${maxDown} kbit/s, max sent=${maxUp} kbit/s\n$lines"
        runCatching {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("call report", report))
        }
        runCatching { onReport(report) }
    }

    private val incomingAckListener = object : CallListenerStub() {
        override fun onAckProcessing(call: Call, ack: Headers, isReceived: Boolean) {
            if (!isReceived) return
            val setup = incomingSetup?.takeIf { it.call == call && it.answerSentAt != null } ?: return
            setup.finalAckReceived = true
            confirmIncomingConnection(setup)
        }
    }

    private fun confirmIncomingConnection(setup: IncomingSetup) {
        if (setup.finalAckReceived && setup.streamsRunning) {
            onCallStatusChanged("Connected", true, false)
        }
    }

    private val coreListener = object : CoreListenerStub() {
        override fun onCallStatsUpdated(core: Core, call: Call, stats: CallStats) {
            if (call == trackedCall && stats.type == StreamType.Audio) {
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
                    registrationDenied = false
                    isRegistering = false
                    isRegistered = true
                    onRegistrationChanged(SipRegState.REGISTERED, "Connected")
                }
                RegistrationState.Progress -> {
                    isRegistering = true
                    isRegistered = false
                    onRegistrationChanged(SipRegState.REGISTERING, "Registering...")
                }
                RegistrationState.Failed -> {
                    isRegistering = false
                    isRegistered = false
                    registrationDenied = isJioAccount &&
                        (account.errorInfo?.protocolCode == 403 || message.contains("whitelist", ignoreCase = true))
                    val detail = if (registrationDenied) {
                        "Jio denied registration. Verify voice service in MyJio or JioJoin, then reconnect."
                    } else {
                        message.ifBlank { "Registration failed" }
                    }
                    onRegistrationChanged(SipRegState.FAILED, detail)
                }
                else -> {
                    isRegistering = false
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
                if ((trackedCall != null && trackedCall != call) || outgoingAttempt != null) {
                    call.decline(Reason.Busy)
                    return
                }
                if (trackedCall == call) return
                trackedCall = call
                resetReport()
                beginIncomingSetup(core, call)
                return
            }
            if (state == Call.State.OutgoingInit && trackedCall == null) trackedCall = call
            // Ignore events from any other call, such as one rejected as busy
            if (trackedCall != call) return
            if (state == Call.State.EarlyUpdatedByRemote) {
                incomingSetup?.let {
                    it.earlyUpdateReceived = true
                    it.lastProgress = SystemClock.elapsedRealtime()
                    scheduleRinging(it)
                }
            }
            if (state == Call.State.OutgoingRinging || state == Call.State.OutgoingEarlyMedia ||
                state == Call.State.Connected || state == Call.State.StreamsRunning
            ) {
                outgoingAttempt?.remoteAlerted = true
            }
            if (state == Call.State.StreamsRunning) {
                if (speakerRequested) setSpeaker(true)
                call.currentParams.usedAudioPayloadType?.let {
                    audioInfo = "codec: ${it.mimeType}/${it.clockRate} fmtp=${it.recvFmtp}"
                    onAudioCodecChanged(when (val codec = it.mimeType.uppercase()) {
                        "AMR-WB" -> "AMR-WB · HD Voice"
                        "AMR" -> "AMR · Standard Voice"
                        "PCMA" -> "G.711 A-law"
                        "PCMU" -> "G.711 μ-law"
                        else -> codec
                    })
                }
            }
            when (state) {
                Call.State.OutgoingInit, Call.State.OutgoingProgress ->
                    onCallStatusChanged("Connecting via JioFiber SIP...", false, false)
                Call.State.OutgoingRinging ->
                    onCallStatusChanged("Ringing...", false, false)
                Call.State.Connected -> {
                    if (incomingSetup == null || !isJioAccount) {
                        onCallStatusChanged("Connected", true, false)
                    }
                }
                Call.State.StreamsRunning -> {
                    val setup = incomingSetup
                    if (setup != null && isJioAccount) {
                        setup.streamsRunning = true
                        confirmIncomingConnection(setup)
                    } else {
                        onCallStatusChanged("Connected", true, false)
                    }
                }
                Call.State.Paused ->
                    onCallStatusChanged("On hold", true, false)
                Call.State.Pausing ->
                    onCallStatusChanged("Holding...", true, false)
                Call.State.Resuming ->
                    onCallStatusChanged("Resuming...", true, false)
                Call.State.End, Call.State.Error -> {
                    val error = call.errorInfo
                    val code = error.protocolCode
                    audioInfo += "\nended: $state ${error.phrase} after ${call.duration}s, last message: $message"
                    val attempt = outgoingAttempt
                    if (attempt?.retryAfterRelease != null) return
                    val invalidSdp = listOf(message, error.phrase, error.warnings).any {
                        it.orEmpty().contains("invalid SDP", ignoreCase = true)
                    }
                    if (state == Call.State.Error && attempt != null && !attempt.remoteAlerted && isRegistered) {
                        val retry = when {
                            code == 484 -> PhoneFormat.indianNationalDialNumber(attempt.number)
                                ?.takeIf { it != attempt.destination }?.let { SipRetry(it) }
                            // A generic 487 can be cancellation. Retry only a media rejection.
                            invalidSdp || code == 488 -> attempt.remainingCodecs.removeFirstOrNull()
                                ?.let { SipRetry(attempt.destination, it) }
                            else -> null
                        }
                        if (retry != null) {
                            attempt.retryAfterRelease = retry
                            val status = retry.codec?.let { "Trying $it audio..." }
                                ?: "Trying the national number format..."
                            onCallStatusChanged(status, false, false)
                            return
                        }
                    }
                    copyReport(code)
                    val noAmr = core?.audioPayloadTypes?.none { it.mimeType.uppercase() in amrCodecs } == true
                    val label = when {
                        code == 488 && attempt != null && isJioAccount && noAmr ->
                            "Call failed: this APK has no AMR voice format, so Jio refuses the call. Install the APK from Build APK with AMR."
                        code == 403 && attempt != null && isJioAccount ->
                            "Call failed: Jio refused this call. Check device verification and voice registration."
                        code == 484 -> "Call failed: address incomplete. Check the full number and STD code."
                        attempt != null && code in listOf(486, 600) -> "Call failed: the person is busy"
                        attempt != null && code == 480 -> "Call failed: the person is temporarily unavailable"
                        attempt != null && code == 603 -> "Call failed: the person declined the call"
                        attempt == null && code == 486 -> "Call ended"
                        state == Call.State.Error || code >= 300 -> "Call failed: $code $message"
                        else -> "Call ended"
                    }
                    finishCall(label)
                }
                Call.State.Released -> {
                    val attempt = outgoingAttempt
                    trackedCall = null
                    val retry = attempt?.retryAfterRelease
                    if (attempt == null || retry == null) {
                        finishCall("Call ended")
                        return
                    }

                    // Let Linphone release the rejected SIP dialog before creating another.
                    mainHandler.post {
                        if (outgoingAttempt !== attempt) return@post
                        attempt.retryAfterRelease = null
                        attempt.destination = retry.destination
                        retry.codec?.let { configureAudioCodecs(core, listOf(it)) }
                        val started = isRegistered && invite(retry.destination)
                        if (!started && outgoingAttempt === attempt && attempt.retryAfterRelease == null) {
                            finishCall("Call failed: could not retry SIP audio setup")
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    private fun configureAudioCodecs(target: Core?, codecs: List<String>) {
        val c = target ?: return
        val priority = codecs.withIndex().associate { it.value to it.index }
        val ordered = c.audioPayloadTypes
            .sortedBy { priority[it.mimeType.uppercase()] ?: Int.MAX_VALUE }
        c.setAudioPayloadTypes(ordered.toTypedArray())
        c.audioPayloadTypes.forEach { payload ->
            payload.enable(payload.mimeType.uppercase() in priority)
        }
    }

    @Suppress("DEPRECATION")
    private fun outgoingCodecPriority(): List<String> {
        val wifi = appContext.getSystemService(WifiManager::class.java)
        val rssi = runCatching { wifi?.connectionInfo?.rssi }.getOrNull()
        return when (rssi ?: 0) {
            in -60..-1 -> preferredCodecs
            in -126..-75 -> listOf("AMR", "AMR-WB", "EVS", "PCMA", "PCMU")
            else -> amrCodecs + listOf("EVS", "PCMA", "PCMU")
        }
    }

    private fun finishCall(label: String) {
        cancelPendingAnswer()
        ringPresentation?.let { mainHandler.removeCallbacks(it) }
        ringTimeout?.let { mainHandler.removeCallbacks(it) }
        ringPresentation = null
        ringTimeout = null
        incomingSetup?.let {
            it.call.removeListener(incomingAckListener)
            core?.setTag100RelSupportLevel(it.previousSupport)
            if (it.presentedAt == null) {
                val address = it.call.remoteAddress
                onMissedDuringSetup(address.username.orEmpty(), address.displayName.orEmpty())
            }
        }
        incomingSetup = null
        trackedCall = null
        outgoingAttempt = null
        core?.let(::updateRtpBinding)
        configureAudioCodecs(core, preferredCodecs)
        resetAudioRoute()
        onCallStatusChanged(label, false, true)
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
            created.setAutoSendRingingEnabled(false)
            created.setIncTimeout(45) // Safety limit includes the pre-ringing setup window.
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
            updateRtpBinding(created)
            created.start()
            // Keep headroom for loud speech on both the microphone and playback.
            created.playbackGainDb = 0f
            created.micGainDb = 0f
            configureAudioCodecs(created, preferredCodecs)
            core = created
        } catch (_: Throwable) {
            core = null
        }

        toneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 75) }.getOrNull()
    }

    private fun wifiIpv4(): String? {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.boundNetworkForProcess ?: connectivity.activeNetwork ?: return null
        if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            return null
        }
        return connectivity.getLinkProperties(network)?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }
            ?.hostAddress
    }

    private fun updateRtpBinding(target: Core) {
        // The local SIP proxy is on Wi-Fi. Keep RTP listeners on that same interface.
        target.config.setString("rtp", "bind_address", if (isJioAccount) wifiIpv4() else null)
    }

    fun onWifiRouteChanged(hasWifi: Boolean) {
        val c = core ?: return
        if (!isJioAccount || trackedCall != null || outgoingAttempt != null || registrationDenied) return
        updateRtpBinding(c)
        c.setNetworkReachable(false)
        if (hasWifi) c.setNetworkReachable(true)
    }

    fun register(config: SipConfig, userInitiated: Boolean = false): Boolean {
        if (config.username.isBlank() || config.password.isBlank()) {
            onRegistrationChanged(SipRegState.IDLE, "Enter SIP username & password in menu")
            return false
        }

        // Never re-register during a call, or again when nothing changed
        if (trackedCall != null || outgoingAttempt != null) return true
        if (config == lastConfig) {
            if (registrationDenied && !userInitiated) return false
            if (isRegistered || isRegistering) return true
        }
        registrationDenied = false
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
            updateRtpBinding(c)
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
            if (isJioAccount) {
                // Jio can deliver the audio answer in a reliable 183, before the final 200 OK.
                c.setTag100RelSupportLevel(SupportLevel.Optional)
                c.setDownloadPtime(20)
                c.setUploadPtime(20)
                accountParams.setRtpBundleEnabled(false)
            }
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
            isRegistering = true
            c.addAccount(account)
            c.setDefaultAccount(account)
            if (isRegistering) {
                onRegistrationChanged(SipRegState.REGISTERING, "Registering over ${config.transport}...")
            }
            true
        } catch (e: Exception) {
            isRegistering = false
            isRegistered = false
            onRegistrationChanged(SipRegState.FAILED, e.message ?: "SIP setup error")
            false
        }
    }

    fun startCall(normalizedNumber: String): Boolean {
        val c = core ?: return false
        if (trackedCall != null || outgoingAttempt != null) return false

        val enabled = c.audioPayloadTypes.filter { it.enabled() }.map { it.mimeType.uppercase() }.toSet()
        val priority = if (isJioAccount) outgoingCodecPriority() else preferredCodecs
        val available = priority.filter { it in enabled }
        if (available.isEmpty()) return false
        updateRtpBinding(c)

        val imsCodecs = available.filter { it == "EVS" || it in amrCodecs }
        val firstOffer = if (isJioAccount && imsCodecs.isNotEmpty()) imsCodecs else available
        val fallbacks = available.filter { listOf(it) != firstOffer }
        val attempt = OutgoingAttempt(normalizedNumber, ArrayDeque(fallbacks))
        outgoingAttempt = attempt
        resetReport()
        // Shown at the top of the call report, so it is clear which voice formats this APK has
        audioInfo += "\nAPK voice formats: ${c.audioPayloadTypes.map { it.mimeType }.distinct().joinToString()}" +
            "\nInitial audio offer: ${firstOffer.joinToString()}"
        configureAudioCodecs(c, firstOffer)
        if (invite(normalizedNumber) || attempt.retryAfterRelease != null) return true
        outgoingAttempt = null
        configureAudioCodecs(c, preferredCodecs)
        resetAudioRoute()
        return false
    }

    private fun invite(number: String): Boolean {
        val c = core ?: return false
        return try {
            val remote = c.interpretUrl(number, false) ?: return false
            val params = c.createCallParams(null) ?: return false
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            c.isMicEnabled = true
            configureVoiceParams(params)
            c.inviteAddressWithParams(remote, params) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun beginIncomingSetup(core: Core, call: Call) {
        val now = SystemClock.elapsedRealtime()
        val remote = call.remoteParams
        val required = remote?.getCustomHeader("Require").orEmpty()
            .split(',').map { it.trim().lowercase() }
        val reliable = "100rel" in required
        val setup = IncomingSetup(
            call, call.callLog.callId,
            receivedAt = now,
            reliableRinging = reliable,
            requiresPreconditions = "precondition" in required,
            previousSupport = core.tag100RelSupportLevel
        )
        incomingSetup = setup
        call.addListener(incomingAckListener)
        if (reliable) core.setTag100RelSupportLevel(SupportLevel.Mandatory)
        call.notifyRinging()
        scheduleRinging(setup)
    }

    private fun scheduleRinging(setup: IncomingSetup) {
        if (incomingSetup !== setup || setup.presentedAt != null) return
        ringPresentation?.let { mainHandler.removeCallbacks(it) }
        val quietUntil = setup.lastProgress + 150L
        val show = Runnable {
            if (incomingSetup !== setup || trackedCall != setup.call) return@Runnable
            if (setup.call.state == Call.State.EarlyUpdatedByRemote || setup.call.state == Call.State.EarlyUpdating) {
                setup.lastProgress = SystemClock.elapsedRealtime()
                scheduleRinging(setup)
                return@Runnable
            }
            if (!isIncomingAnswerable(setup.call)) return@Runnable
            setup.presentedAt = SystemClock.elapsedRealtime()
            val timeout = Runnable {
                if (incomingSetup === setup && isIncomingAnswerable(setup.call)) {
                    setup.call.decline(Reason.NotAnswered)
                }
            }
            ringTimeout = timeout
            mainHandler.postDelayed(timeout, 35_000L)
            val address = setup.call.remoteAddress
            onIncomingCall(address.username ?: "", address.displayName ?: "")
        }
        ringPresentation = show
        mainHandler.postDelayed(show, (quietUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    private fun isIncomingAnswerable(call: Call): Boolean =
        call.state == Call.State.IncomingReceived || call.state == Call.State.IncomingEarlyMedia

    fun answer(onFailure: () -> Unit): Boolean {
        val setup = incomingSetup?.takeIf { it.presentedAt != null } ?: return false
        if (pendingAnswer != null) return true

        val requestedAt = SystemClock.elapsedRealtime()
        setup.answerRequestedAt = requestedAt
        val deadline = requestedAt + 9_000L
        val task = object : Runnable {
            override fun run() {
                if (incomingSetup !== setup || trackedCall != setup.call) {
                    pendingAnswer = null
                    return
                }
                val now = SystemClock.elapsedRealtime()
                val awaitingRequiredSignal = (setup.reliableRinging && !setup.acknowledged) ||
                    (setup.requiresPreconditions && !setup.earlyUpdateReceived)
                // A phone can receive the INVITE before Jio starts ringing the caller's leg.
                val hasRemoteProgress = setup.acknowledged || setup.earlyUpdateReceived
                val ringGrace = if (isJioAccount && !hasRemoteProgress) 5_000L else 450L
                val readyAt = maxOf(setup.receivedAt + ringGrace, setup.lastProgress + 450L)
                val ready = !awaitingRequiredSignal && isIncomingAnswerable(setup.call) && now >= readyAt
                if (!ready && now < deadline) {
                    mainHandler.postDelayed(this, 100L)
                    return
                }
                pendingAnswer = null
                if (!ready) {
                    onFailure()
                    return
                }
                setup.answerSentAt = now
                if (!acceptIncoming(setup.call)) {
                    setup.answerSentAt = null
                    onFailure()
                }
            }
        }
        pendingAnswer = task
        mainHandler.post(task)
        return true
    }

    private fun cancelPendingAnswer() {
        pendingAnswer?.let { mainHandler.removeCallbacks(it) }
        pendingAnswer = null
    }

    private fun acceptIncoming(call: Call): Boolean {
        val c = core ?: return false
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        c.isMicEnabled = true
        val params = c.createCallParams(call) ?: return false
        configureVoiceParams(params)
        val accepted = runCatching { call.acceptWithParams(params) == 0 }.getOrDefault(false)
        if (accepted) {
            ringTimeout?.let { mainHandler.removeCallbacks(it) }
            ringTimeout = null
        }
        return accepted
    }

    private fun configureVoiceParams(params: CallParams) {
        params.isVideoEnabled = false
        params.mediaEncryption = MediaEncryption.None
        if (isJioAccount) {
            // Keep the audio offer on plain RTP/AVP, as used by the Jio voice gateway.
            params.setAvpfEnabled(false)
            params.setCapabilityNegotiationsEnabled(false)
        }
    }

    fun declineIncoming(): Boolean {
        val call = trackedCall ?: return false
        if (call.state != Call.State.IncomingReceived && call.state != Call.State.IncomingEarlyMedia) {
            return false
        }
        cancelPendingAnswer()
        return runCatching { call.decline(Reason.Busy) == 0 }.getOrDefault(false)
    }

    fun setMuted(muted: Boolean) {
        core?.setMicEnabled(!muted)
    }

    @Suppress("DEPRECATION")
    fun setSpeaker(enabled: Boolean): Boolean {
        val c = core ?: return false
        val call = trackedCall ?: return false
        val current = call.outputAudioDevice
        if (enabled && current?.type != AudioDevice.Type.Speaker && previousOutput == null) {
            previousOutput = current
        }

        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val target = if (enabled) {
            c.audioDevices.firstOrNull { it.type == AudioDevice.Type.Speaker }
        } else {
            previousOutput ?: c.audioDevices.firstOrNull { it.type == AudioDevice.Type.Earpiece }
        }
        if (target != null && current?.type != target.type) call.outputAudioDevice = target

        val platformApplied = if (Build.VERSION.SDK_INT >= 31) {
            if (enabled) {
                audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let(audioManager::setCommunicationDevice) == true
            } else {
                audioManager.clearCommunicationDevice()
                true
            }
        } else {
            audioManager.isSpeakerphoneOn = enabled
            audioManager.isSpeakerphoneOn == enabled
        }

        val linphoneApplied = call.outputAudioDevice?.let {
            (it.type == AudioDevice.Type.Speaker) == enabled
        } ?: false
        val applied = platformApplied || linphoneApplied
        if (applied) speakerRequested = enabled
        if (!enabled) previousOutput = null
        return applied
    }

    @Suppress("DEPRECATION")
    private fun resetAudioRoute() {
        if (Build.VERSION.SDK_INT >= 31) {
            audioManager.clearCommunicationDevice()
        } else {
            audioManager.isSpeakerphoneOn = false
        }
        audioManager.mode = AudioManager.MODE_NORMAL
        speakerRequested = false
        previousOutput = null
    }

    fun setHold(hold: Boolean): Boolean {
        val call = trackedCall ?: return false
        // Linphone may clear its current-call pointer while this dialog is paused.
        return runCatching {
            if (hold) call.pause() == 0 else call.resume() == 0
        }.getOrDefault(false)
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
        cancelPendingAnswer()
        val retryPending = outgoingAttempt?.retryAfterRelease != null
        outgoingAttempt = null
        runCatching {
            val call = trackedCall
            if (retryPending) {
                trackedCall = null
            } else if (call?.state == Call.State.IncomingReceived || call?.state == Call.State.IncomingEarlyMedia) {
                declineIncoming()
            } else {
                call?.terminate()
            }
        }
        configureAudioCodecs(core, preferredCodecs)
        resetAudioRoute()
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
