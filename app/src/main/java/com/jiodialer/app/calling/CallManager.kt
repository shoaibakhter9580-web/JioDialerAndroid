package com.jiodialer.app.calling

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.jiodialer.app.model.ActiveCallState
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallRouteMode
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.sip.SipEngine
import com.jiodialer.app.utils.PhoneFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Central Calling Function (separate module):
 * Every click from Favorites, Recents, Contacts, or Keypad goes through placeCall().
 * 1) Enforces +91 default country code.
 * 2) Routes through JioFiber SIP-TLS (Linphone SDK) when on JioFiber Wi-Fi & registered.
 * 3) Automatically falls back to native Android Phone SIM call when SIP isn't active.
 */
class CallManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sipEngine: SipEngine,
    private val onCallLogged: (name: String, normalizedPhone: String, contactId: String?, direction: CallDirection) -> Unit,
    private val onToast: (String) -> Unit
) {
    private val _activeCall = MutableStateFlow<ActiveCallState?>(null)
    val activeCall: StateFlow<ActiveCallState?> = _activeCall.asStateFlow()

    private var timerJob: Job? = null

    fun handleSipCallEvent(statusLabel: String, connected: Boolean, ended: Boolean) {
        if (ended) {
            if (statusLabel.startsWith("Call failed")) onToast(statusLabel)
            finish()
            return
        }
        val current = _activeCall.value ?: return
        val held = when (statusLabel) {
            "On hold" -> true
            "Connected" -> false
            else -> current.isOnHold
        }
        val changing = when (statusLabel) {
            "Holding...", "Resuming..." -> true
            "On hold", "Connected" -> false
            else -> current.isHoldChanging
        }
        _activeCall.value = current.copy(
            statusText = statusLabel,
            isConnected = connected,
            isRinging = current.isRinging && !connected,
            isOnHold = held,
            isHoldChanging = changing
        )
        if (connected && timerJob == null) {
            startTimer()
        }
    }

    fun handleSipCodec(codec: String) {
        val current = _activeCall.value ?: return
        _activeCall.value = current.copy(audioCodec = codec)
    }

    fun handleIncoming(rawNumber: String, name: String) {
        val number = PhoneFormat.normalizeIndianNumber(rawNumber).ifBlank { rawNumber }
        _activeCall.value = ActiveCallState(
            name = name.ifBlank { PhoneFormat.formatDisplayNumber(number) },
            phone = number,
            formattedPhone = PhoneFormat.formatDisplayNumber(number),
            routeLabel = "JioFiber SIP",
            statusText = "Incoming call...",
            isIncoming = true,
            isRinging = true
        )
    }

    fun answer() {
        val cur = _activeCall.value ?: return
        if (!cur.isRinging) return
        _activeCall.value = cur.copy(isRinging = false, statusText = "Connecting...")
        val restoreRinging = {
            val current = _activeCall.value
            if (current?.id == cur.id && !current.isConnected) {
                _activeCall.value = current.copy(isRinging = true, statusText = "Incoming call...")
                onToast("Could not answer the call")
            }
        }
        if (!sipEngine.answer(restoreRinging)) restoreRinging()
    }

    private fun finish() {
        stopTimer()
        val cur = _activeCall.value ?: return
        _activeCall.value = null
        if (cur.isIncoming) {
            val direction = if (cur.isConnected) CallDirection.INCOMING else CallDirection.MISSED
            onCallLogged(cur.name, cur.phone, null, direction)
        }
    }

    fun placeCall(
        rawPhone: String,
        displayName: String = "",
        contactId: String? = null,
        sipConfig: SipConfig
    ) {
        val normalized = PhoneFormat.normalizeForDialing(rawPhone)
        if (normalized == null) {
            onToast("Enter the full phone number, including the STD code for a landline")
            return
        }

        val finalName = displayName.ifBlank { PhoneFormat.formatDisplayNumber(normalized) }
        if (_activeCall.value != null || sipEngine.isPreparingIncomingCall) return
        onCallLogged(finalName, normalized, contactId, CallDirection.OUTGOING)

        val useSip = when (sipConfig.callMode) {
            CallRouteMode.SIP_ONLY -> true
            CallRouteMode.SIM_ONLY -> false
            CallRouteMode.AUTO -> sipEngine.isRegistered
        }

        if (useSip) {
            _activeCall.value = ActiveCallState(
                name = finalName,
                phone = normalized,
                formattedPhone = PhoneFormat.formatDisplayNumber(normalized),
                routeLabel = "JioFiber SIP • ${sipConfig.transport}",
                statusText = "Connecting via JioFiber SIP..."
            )
            // Linphone can deliver outgoing state changes inside startCall().
            if (sipEngine.startCall(normalized) || _activeCall.value == null) return
            finish()
            onToast("JioFiber SIP unavailable — calling via Phone SIM")
        }

        dialViaNativeSim(normalized)
    }

    fun dialViaNativeSim(rawPhone: String) {
        val normalized = PhoneFormat.normalizeForDialing(rawPhone) ?: return

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(normalized)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            onToast("No phone dialer found on this device")
        }
    }

    fun toggleMute() {
        val cur = _activeCall.value ?: return
        val next = !cur.isMuted
        sipEngine.setMuted(next)
        _activeCall.value = cur.copy(isMuted = next)
    }

    fun toggleSpeaker() {
        val cur = _activeCall.value ?: return
        val next = !cur.isSpeaker
        if (sipEngine.setSpeaker(next)) {
            _activeCall.value = cur.copy(isSpeaker = next)
        }
    }

    fun toggleHold() {
        val cur = _activeCall.value ?: return
        if (!cur.isConnected || cur.isHoldChanging) return
        val next = !cur.isOnHold
        _activeCall.value = cur.copy(
            isHoldChanging = true,
            statusText = if (next) "Holding..." else "Resuming..."
        )
        if (!sipEngine.setHold(next)) {
            _activeCall.value?.takeIf { it.id == cur.id }?.let {
                _activeCall.value = it.copy(isHoldChanging = false, statusText = cur.statusText)
            }
            onToast(if (next) "Could not hold the call" else "Could not resume the call")
        }
    }

    fun sendDtmf(digit: Char) {
        sipEngine.sendDtmf(digit)
    }

    fun declineIncoming() {
        if (_activeCall.value?.isRinging != true) return
        if (sipEngine.declineIncoming()) {
            finish()
        } else {
            onToast("Could not decline the incoming call")
        }
    }

    fun endCall() {
        val call = _activeCall.value ?: return
        if (call.isRinging) {
            declineIncoming()
            return
        }
        sipEngine.hangup()
        finish()
    }

    private fun startTimer() {
        stopTimer()
        timerJob = scope.launch {
            var secs = 0
            while (true) {
                delay(1000L)
                secs++
                val cur = _activeCall.value ?: break
                if (!cur.isOnHold && !cur.isHoldChanging) {
                    _activeCall.value = cur.copy(
                        durationSeconds = secs,
                        statusText = PhoneFormat.formatDuration(secs)
                    )
                }
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }
}
