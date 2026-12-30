package com.jiodialer.app.calling

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.jiodialer.app.model.ActiveCallState

/** Lets Android handle mute-ringer keys while the SIP app owns the call UI. */
class IncomingConnectionService : ConnectionService() {
    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val id = request.extras?.getString(CALL_ID)
        val call = CallCenter.callManager.activeCall.value
        if (id == null || call?.id != id || !call.isIncoming || !call.isRinging) {
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.CANCELED))
        }

        return IncomingConnection(id).apply {
            connection = this
            setConnectionProperties(Connection.PROPERTY_SELF_MANAGED)
            setAudioModeIsVoip(true)
            setAddress(request.address, TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(call.name, TelecomManager.PRESENTATION_ALLOWED)
            setRinging()
        }
    }

    private class IncomingConnection(val id: String) : Connection() {
        override fun onSilence() {
            val call = CallCenter.callManager.activeCall.value
            if (call?.id == id && call.isRinging) CallService.silence?.invoke()
        }

        override fun onAnswer() {
            if (CallCenter.callManager.activeCall.value?.id == id) CallCenter.callManager.answer()
        }

        override fun onAnswer(videoState: Int) = onAnswer()

        override fun onReject() {
            if (CallCenter.callManager.activeCall.value?.id == id) CallCenter.callManager.declineIncoming()
        }

        override fun onDisconnect() {
            if (CallCenter.callManager.activeCall.value?.id == id) CallCenter.callManager.endCall()
        }
    }

    companion object {
        private const val CALL_ID = "com.jiodialer.app.SIP_CALL_ID"
        private var reportedId: String? = null
        private var connection: IncomingConnection? = null

        fun sync(context: Context, call: ActiveCallState?) {
            if (Build.VERSION.SDK_INT < 29) return
            connection?.let { current ->
                when {
                    call?.id != current.id -> {
                        connection = null
                        current.setDisconnected(
                            DisconnectCause(if (current.state == Connection.STATE_RINGING) {
                                DisconnectCause.MISSED
                            } else {
                                DisconnectCause.LOCAL
                            })
                        )
                        current.destroy()
                    }
                    call.isOnHold -> current.setOnHold()
                    call.isConnected -> current.setActive()
                }
            }

            if (call == null || !call.isIncoming) {
                reportedId = null
                return
            }
            if (!call.isRinging || reportedId == call.id) return
            reportedId = call.id

            // The SIP notification still works on devices that decline Telecom registration.
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return
            val account = PhoneAccountHandle(
                ComponentName(context, IncomingConnectionService::class.java),
                "jio-sip"
            )
            runCatching {
                telecom.registerPhoneAccount(
                    PhoneAccount.builder(account, "JioFiber SIP")
                        .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                        .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                        .build()
                )
                telecom.addNewIncomingCall(account, Bundle().apply {
                    putString(CALL_ID, call.id)
                    putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Uri.fromParts("tel", call.phone, null))
                })
            }
        }
    }
}
