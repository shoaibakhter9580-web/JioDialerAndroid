package com.jiodialer.app.sip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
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
import org.linphone.core.CallParams
import org.linphone.core.CallStats
import org.linphone.core.LogLevel
import org.linphone.core.StreamType
import org.linphone.core.SupportLevel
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
    private data class SipRetry(val destination: String, val codec: String? = null)

    private data class OutgoingAttempt(
        val number: String,
        val remainingCodecs: ArrayDeque<String>,
        var destination: String = number,
        var remoteAlerted: Boolean = false,
        var retryAfterRelease: SipRetry? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var earliestIncomingAnswer = 0L
    private var pendingAnswer: Runnable? = null
    private val amrCodecs = listOf("AMR-WB", "AMR")
    private val preferredCodecs = amrCodecs + listOf("PCMA", "PCMU")
    private val isJioAccount: Boolean
        get() = lastConfig?.sipServer?.trim()?.endsWith(".ims.jio.com", ignoreCase = true) == true
    private var outgoingAttempt: OutgoingAttempt? = null
    private var lastConfig: SipConfig? = null
    private var isRegistering = false
    private var speakerRequested = false
    private var previousOutput: AudioDevice? = null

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
        val keys = Regex("^(SIP/2.0|INVITE |Warning:|BYE |ACK |PRACK |UPDATE |CANCEL |CSeq:|Require:|Supported:|RSeq:|RAck:|Content-Type:|Contact:|Reason:|Record-Route:|c=|m=audio|a=candidate|a=rtpmap|a=fmtp|a=ptime|a=maxptime|a=rtcp-mux|a=group:|a=sendrecv|a=sendonly|a=recvonly|a=inactive)|octet|AMR|msaaudio|AAudio|[Nn]o RTP")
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
                    onRegistrationChanged(SipRegState.FAILED, message.ifBlank { "Registration failed" })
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
                trackedCall = call
                resetReport()
                // Send SIP 180 before exposing Answer. Keep an instant tap queued while
                // the gateway establishes the early dialog.
                earliestIncomingAnswer = SystemClock.elapsedRealtime() + 2_000L
                call.notifyRinging()
                val address = call.remoteAddress
                onIncomingCall(address.username ?: "", address.displayName ?: "")
                return
            }
            if (state == Call.State.OutgoingInit && trackedCall == null) trackedCall = call
            // Ignore events from any other call, such as one rejected as busy
            if (trackedCall != call) return
            if (state == Call.State.OutgoingRinging || state == Call.State.OutgoingEarlyMedia ||
                state == Call.State.Connected || state == Call.State.StreamsRunning
            ) {
                outgoingAttempt?.remoteAlerted = true
            }
            if (state == Call.State.StreamsRunning) {
                if (speakerRequested) setSpeaker(true)
                call.currentParams.usedAudioPayloadType?.let {
                    audioInfo = "codec: ${it.mimeType}/${it.clockRate} fmtp=${it.recvFmtp}"
                }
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
                    val label = when {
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

    private fun configureAudioCodecs(target: Core?, codecs: Collection<String>) {
        target?.audioPayloadTypes?.forEach { payload ->
            payload.enable(payload.mimeType.uppercase() in codecs)
        }
    }

    private fun finishCall(label: String) {
        cancelPendingAnswer()
        trackedCall = null
        outgoingAttempt = null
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
            created.setIncTimeout(35)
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
            val priority = preferredCodecs.withIndex().associate { it.value to it.index }
            val orderedPayloads = created.audioPayloadTypes
                .sortedBy { priority[it.mimeType.uppercase()] ?: Int.MAX_VALUE }
            created.setAudioPayloadTypes(orderedPayloads.toTypedArray())
            configureAudioCodecs(created, preferredCodecs)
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
        if (trackedCall != null || outgoingAttempt != null) return true
        if (config == lastConfig && (isRegistered || isRegistering)) return true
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
        val available = preferredCodecs.filter { it in enabled }
        if (available.isEmpty()) return false

        val availableAmr = amrCodecs.filter { it in enabled }
        val firstOffer = if (isJioAccount && availableAmr.isNotEmpty()) availableAmr else available
        val fallbacks = available.filter { listOf(it) != firstOffer }
        val attempt = OutgoingAttempt(normalizedNumber, ArrayDeque(fallbacks))
        outgoingAttempt = attempt
        resetReport()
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

    fun answer(onFailure: () -> Unit): Boolean {
        val call = trackedCall ?: return false
        if (pendingAnswer != null) return true
        val delay = earliestIncomingAnswer - SystemClock.elapsedRealtime()
        if (delay <= 0) return acceptIncoming(call)

        val task = Runnable {
            pendingAnswer = null
            if (trackedCall == call && !acceptIncoming(call)) onFailure()
        }
        pendingAnswer = task
        mainHandler.postDelayed(task, delay)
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
        return runCatching { call.acceptWithParams(params) == 0 }.getOrDefault(false)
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
