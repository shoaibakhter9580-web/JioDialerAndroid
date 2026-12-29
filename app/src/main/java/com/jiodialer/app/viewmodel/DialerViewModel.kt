package com.jiodialer.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jiodialer.app.calling.CallManager
import com.jiodialer.app.contacts.ContactExporter
import com.jiodialer.app.contacts.ContactImporter
import com.jiodialer.app.model.ActiveCallState
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.Contact
import com.jiodialer.app.model.DialerTab
import com.jiodialer.app.model.HomeFilter
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.model.WifiSipStatus
import com.jiodialer.app.sip.JioAutoProvisioner
import com.jiodialer.app.sip.JioWifiDetector
import com.jiodialer.app.sip.ProvisionResult
import com.jiodialer.app.sip.SipEngine
import com.jiodialer.app.storage.DialerStorage
import com.jiodialer.app.utils.PhoneFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class DialerViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = DialerStorage(application)

    private val _contacts = MutableStateFlow(storage.loadContacts())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _recents = MutableStateFlow(storage.loadRecents())
    val recents: StateFlow<List<CallLogItem>> = _recents.asStateFlow()

    private val _sipConfig = MutableStateFlow(storage.loadSipConfig())
    val sipConfig: StateFlow<SipConfig> = _sipConfig.asStateFlow()

    private val _activeTab = MutableStateFlow(DialerTab.HOME)
    val activeTab: StateFlow<DialerTab> = _activeTab.asStateFlow()

    private val _homeFilter = MutableStateFlow(HomeFilter.ALL)
    val homeFilter: StateFlow<HomeFilter> = _homeFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _favoritesExpanded = MutableStateFlow(true)
    val favoritesExpanded: StateFlow<Boolean> = _favoritesExpanded.asStateFlow()

    private val _dialedNumber = MutableStateFlow("")
    val dialedNumber: StateFlow<String> = _dialedNumber.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastMessage: SharedFlow<String> = _toastMessage.asSharedFlow()

    private lateinit var wifiDetector: JioWifiDetector

    val sipEngine: SipEngine = SipEngine(
        context = application,
        onRegistrationChanged = { regState, msg ->
            if (::wifiDetector.isInitialized) {
                wifiDetector.updateSipRegistrationState(regState, msg)
            }
        },
        onCallStatusChanged = { label, connected, ended ->
            callManager.handleSipCallEvent(label, connected, ended)
        }
    )

    val callManager: CallManager = CallManager(
        context = application,
        scope = viewModelScope,
        sipEngine = sipEngine,
        onCallLogged = { name, normalizedPhone, contactId ->
            addCallLog(name, normalizedPhone, contactId)
        },
        onToast = { emitToast(it) }
    )

    val activeCall: StateFlow<ActiveCallState?> = callManager.activeCall

    val wifiSipStatus: StateFlow<WifiSipStatus>

    init {
        sipEngine.initialize()
        wifiDetector = JioWifiDetector(
            context = application,
            scope = viewModelScope,
            onJioFiberDetected = { host, port ->
                autoFillJioFiberSip(host, port)
            }
        )
        wifiSipStatus = wifiDetector.status
        wifiDetector.startMonitoring()
    }

    private fun autoFillJioFiberSip(host: String, port: Int) {
        val current = _sipConfig.value
        val updated = current.copy(
            sipServer = "ue.wln.ims.jio.com",
            outboundProxy = "$host:$port",
            transport = "TLS",
            autoFilled = true
        )
        _sipConfig.value = updated
        storage.saveSipConfig(updated)

        if (updated.username.isNotBlank() && updated.password.isNotBlank()) {
            sipEngine.register(updated)
        } else {
            viewModelScope.launch {
                val result = JioAutoProvisioner.autoDetectAndFetch(getApplication())
                if (result is ProvisionResult.Success) {
                    val filled = _sipConfig.value.copy(
                        sipServer = result.sip.sipServer,
                        outboundProxy = result.sip.outboundProxy,
                        transport = "TLS",
                        username = result.sip.username,
                        password = result.sip.password,
                        uuid = result.sip.uuid,
                        autoFilled = true
                    )
                    _sipConfig.value = filled
                    storage.saveSipConfig(filled)
                    sipEngine.register(filled)
                    emitToast("Auto-filled JioFiber/AirFiber SIP")
                }
            }
        }
    }

    fun selectTab(tab: DialerTab) {
        _activeTab.value = tab
    }

    fun selectHomeFilter(filter: HomeFilter) {
        _homeFilter.value = filter
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleFavoritesExpanded() {
        _favoritesExpanded.value = !_favoritesExpanded.value
    }

    fun appendDialChar(ch: Char) {
        sipEngine.playKeypadTone(ch)
        _dialedNumber.value += ch
    }

    fun setDialedNumber(raw: String) {
        _dialedNumber.value = raw.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
    }

    fun backspaceDialed() {
        val cur = _dialedNumber.value
        if (cur.isNotEmpty()) {
            _dialedNumber.value = cur.dropLast(1)
        }
    }

    fun clearDialed() {
        _dialedNumber.value = ""
    }

    fun callContact(contact: Contact) {
        callManager.placeCall(
            rawPhone = contact.phone,
            displayName = contact.name,
            contactId = contact.id,
            sipConfig = _sipConfig.value
        )
    }

    fun callRecent(item: CallLogItem) {
        callManager.placeCall(
            rawPhone = item.phone,
            displayName = item.name,
            contactId = item.contactId,
            sipConfig = _sipConfig.value
        )
    }

    fun callDialedNumber() {
        val raw = _dialedNumber.value.trim()
        if (raw.isEmpty()) {
            val last = _recents.value.firstOrNull()
            if (last != null) {
                _dialedNumber.value = last.phone
            } else {
                emitToast("Enter a phone number")
            }
            return
        }
        val matched = findContactByPhone(raw)
        callManager.placeCall(
            rawPhone = raw,
            displayName = matched?.name.orEmpty(),
            contactId = matched?.id,
            sipConfig = _sipConfig.value
        )
    }

    fun findContactByPhone(phone: String): Contact? {
        val target = PhoneFormat.last10Digits(phone)
        if (target.isEmpty()) return null
        return _contacts.value.firstOrNull { PhoneFormat.last10Digits(it.phone) == target }
    }

    fun upsertContact(
        id: String?,
        name: String,
        phone: String,
        favorite: Boolean,
        spam: Boolean
    ) {
        val normalized = PhoneFormat.normalizeIndianNumber(phone)
        if (normalized.isBlank()) {
            emitToast("Please enter a valid phone number")
            return
        }
        val cleanName = name.trim().ifBlank { normalized }
        val current = _contacts.value.toMutableList()
        val existingIdx = if (id != null) current.indexOfFirst { it.id == id } else -1

        if (existingIdx >= 0) {
            current[existingIdx] = current[existingIdx].copy(
                name = cleanName,
                phone = normalized,
                favorite = favorite,
                spam = spam
            )
            emitToast("Contact updated")
        } else {
            current.add(
                Contact(
                    id = "c-${UUID.randomUUID()}",
                    name = cleanName,
                    phone = normalized,
                    favorite = favorite,
                    spam = spam
                )
            )
            emitToast("Saved $cleanName ($normalized)")
        }
        _contacts.value = current
        storage.saveContacts(current)
    }

    fun deleteContact(contactId: String) {
        val updated = _contacts.value.filterNot { it.id == contactId }
        _contacts.value = updated
        storage.saveContacts(updated)
        emitToast("Contact deleted")
    }

    fun toggleFavorite(contactId: String) {
        var added = false
        val updated = _contacts.value.map { c ->
            if (c.id == contactId) {
                added = !c.favorite
                c.copy(favorite = added)
            } else c
        }
        _contacts.value = updated
        storage.saveContacts(updated)
        emitToast(if (added) "Pinned to Home Favorites (1-tap call)" else "Removed from Favorites")
    }

    fun importContactsFromUri(uri: Uri, fileName: String?) {
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                ContactImporter.importFromUri(getApplication(), uri, fileName)
            }
            mergeImportedContacts(imported)
        }
    }

    fun syncAndroidPhonebook() {
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                ContactImporter.readPhonebookContacts(getApplication())
            }
            mergeImportedContacts(imported)
        }
    }

    private fun mergeImportedContacts(imported: List<Contact>) {
        if (imported.isEmpty()) {
            emitToast("No phone numbers found to import")
            return
        }
        val existing = _contacts.value.toMutableList()
        val keys = existing.map { "${it.name.lowercase()}::${PhoneFormat.last10Digits(it.phone)}" }.toMutableSet()
        var added = 0
        var skipped = 0

        for (c in imported) {
            val key = "${c.name.lowercase()}::${PhoneFormat.last10Digits(c.phone)}"
            if (keys.add(key)) {
                existing.add(c)
                added++
            } else {
                skipped++
            }
        }
        _contacts.value = existing
        storage.saveContacts(existing)
        emitToast(
            if (skipped > 0) "Imported $added contacts (+91 ready, $skipped duplicates skipped)"
            else "Imported $added contacts (+91 applied)"
        )
    }

    fun exportContactsToUri(uri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                ContactExporter.writeToUri(getApplication(), uri, _contacts.value)
            }
            emitToast(if (ok) "Contacts exported (.vcf)" else "Could not export contacts")
        }
    }

    fun clearCallHistory() {
        _recents.value = emptyList()
        storage.saveRecents(emptyList())
        emitToast("Call history cleared")
    }

    fun saveAndRegisterSip(config: SipConfig) {
        _sipConfig.value = config
        storage.saveSipConfig(config)
        if (config.username.isNotBlank() && config.password.isNotBlank()) {
            sipEngine.register(config)
            emitToast("SIP saved & registering over ${config.transport}...")
        } else {
            emitToast("SIP settings saved")
        }
    }

    fun rescanWifiNow() {
        val proxyParts = _sipConfig.value.outboundProxy.split(":")
        val host = proxyParts.getOrNull(0)?.ifBlank { JioWifiDetector.DEFAULT_JIO_HOST }
            ?: JioWifiDetector.DEFAULT_JIO_HOST
        val port = proxyParts.getOrNull(1)?.toIntOrNull() ?: JioWifiDetector.DEFAULT_JIO_PORT
        wifiDetector.scanNow(host, port)
        emitToast("Scanning Wi-Fi for JioFiber ONT...")
    }

    private fun addCallLog(name: String, normalizedPhone: String, contactId: String?) {
        val matched = contactId?.let { id -> _contacts.value.firstOrNull { it.id == id } }
            ?: findContactByPhone(normalizedPhone)
        val newEntry = CallLogItem(
            id = "r-${UUID.randomUUID()}",
            contactId = matched?.id,
            name = matched?.name ?: name,
            phone = normalizedPhone,
            direction = CallDirection.OUTGOING,
            timestamp = System.currentTimeMillis(),
            hd = true,
            spam = matched?.spam ?: false,
            label = matched?.label ?: "India"
        )
        val updated = listOf(newEntry) + _recents.value
        _recents.value = updated
        storage.saveRecents(updated)
    }

    private fun emitToast(msg: String) {
        _toastMessage.tryEmit(msg)
    }

    override fun onCleared() {
        super.onCleared()
        wifiDetector.stopMonitoring()
        sipEngine.destroy()
    }
}
