package com.jiodialer.app.model

enum class DialerTab(val label: String) {
    HOME("Home"),
    CONTACTS("Contacts"),
    KEYPAD("Keypad")
}

enum class HomeFilter(val label: String) {
    ALL("All"),
    MISSED("Missed"),
    CONTACTS("Contacts"),
    NON_SPAM("Non-spam"),
    SPAM("Spam")
}

enum class CallDirection {
    OUTGOING,
    INCOMING,
    MISSED
}

enum class CallRouteMode(val label: String) {
    AUTO("Auto (JioFiber SIP on Wi-Fi, SIM otherwise)"),
    SIP_ONLY("Force JioFiber SIP"),
    SIM_ONLY("Always Phone SIM (+91)")
}

enum class SipRegState {
    IDLE,
    REGISTERING,
    REGISTERED,
    FAILED
}

data class Contact(
    val id: String,
    val name: String,
    val phone: String,
    val favorite: Boolean = false,
    val spam: Boolean = false,
    val label: String = "Phone",
    val photoUri: String? = null
)

data class CallLogItem(
    val id: String,
    val contactId: String? = null,
    val name: String,
    val phone: String,
    val direction: CallDirection = CallDirection.OUTGOING,
    val timestamp: Long = System.currentTimeMillis(),
    val hd: Boolean = true,
    val spam: Boolean = false,
    val label: String = "India"
)

data class SipConfig(
    val sipServer: String = "ue.win.ims.jio.com",
    val outboundProxy: String = "jiofiber.local:5068",
    val transport: String = "TLS",
    val username: String = "",
    val password: String = "",
    val displayName: String = "JioFiber Phone",
    val callMode: CallRouteMode = CallRouteMode.AUTO,
    val autoFilled: Boolean = false,
    val uuid: String = ""
)

data class WifiSipStatus(
    val isWifiConnected: Boolean = false,
    val jioFiberDetected: Boolean = false,
    val routerHost: String = "jiofiber.local",
    val sipRegState: SipRegState = SipRegState.IDLE,
    val message: String = "Checking Wi-Fi & JioFiber SIP..."
)

data class ActiveCallState(
    val name: String,
    val phone: String,
    val formattedPhone: String,
    val routeLabel: String,
    val statusText: String = "Calling...",
    val isConnected: Boolean = false,
    val isMuted: Boolean = false,
    val isSpeaker: Boolean = false,
    val isOnHold: Boolean = false,
    val durationSeconds: Int = 0,
    val isIncoming: Boolean = false,
    val isRinging: Boolean = false,
    val isHoldChanging: Boolean = false,
    val id: String = java.util.UUID.randomUUID().toString(),
    val audioCodec: String? = null
)
