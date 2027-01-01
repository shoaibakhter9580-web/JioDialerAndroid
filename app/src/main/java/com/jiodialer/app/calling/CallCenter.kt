package com.jiodialer.app.calling

import android.app.Application
import android.widget.Toast
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.sip.SipEngine
import com.jiodialer.app.storage.DialerStorage
import com.jiodialer.app.utils.PhoneFormat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** Lives as long as the app process, so calls survive the screen being closed. */
object CallCenter {
    private var ready = false
    private lateinit var storage: DialerStorage

    lateinit var sipEngine: SipEngine
        private set
    lateinit var callManager: CallManager
        private set
    lateinit var recents: MutableStateFlow<List<CallLogItem>>
        private set

    val registration = MutableStateFlow(SipRegState.IDLE to "")

    fun init(app: Application) {
        if (ready) return
        ready = true
        storage = DialerStorage(app)
        storage.removeDemoData()
        recents = MutableStateFlow(storage.loadRecents())
        sipEngine = SipEngine(
            context = app,
            onRegistrationChanged = { state, msg -> registration.value = state to msg },
            onCallStatusChanged = { label, connected, ended ->
                callManager.handleSipCallEvent(label, connected, ended)
            }
        )
        callManager = CallManager(
            context = app,
            scope = MainScope(),
            sipEngine = sipEngine,
            onCallLogged = { name, phone, contactId, direction -> log(name, phone, contactId, direction) },
            onToast = { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
        )
        sipEngine.onAudioCodecChanged = callManager::handleSipCodec
        sipEngine.onIncomingCall = { number, name ->
            val normalized = PhoneFormat.normalizeIndianNumber(number)
            val contact = storage.loadContacts().firstOrNull {
                PhoneFormat.normalizeIndianNumber(it.phone) == normalized
            }
            callManager.handleIncoming(number, contact?.name ?: name)
        }
        sipEngine.onMissedDuringSetup = { number, name ->
            val phone = PhoneFormat.normalizeIndianNumber(number).ifBlank { number }
            log(name.ifBlank { PhoneFormat.formatDisplayNumber(phone) }, phone, null, CallDirection.MISSED)
        }
        sipEngine.onReport = { CallService.showReport(app, it) }
        sipEngine.initialize()
    }

    fun registerSaved() {
        val config = storage.loadSipConfig()
        if (config.username.isNotBlank() && config.password.isNotBlank()) sipEngine.register(config)
    }

    private fun log(name: String, phone: String, contactId: String?, direction: CallDirection) {
        val contact = storage.loadContacts().firstOrNull {
            it.id == contactId || PhoneFormat.normalizeIndianNumber(it.phone) == phone
        }
        val entry = CallLogItem(
            id = "r-${UUID.randomUUID()}",
            contactId = contact?.id,
            name = contact?.name ?: name,
            phone = phone,
            direction = direction,
            timestamp = System.currentTimeMillis(),
            hd = true,
            spam = contact?.spam ?: false,
            label = contact?.label ?: "India"
        )
        recents.value = listOf(entry) + recents.value
        storage.saveRecents(recents.value)
    }
}
