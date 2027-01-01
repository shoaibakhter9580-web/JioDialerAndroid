package com.jiodialer.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jiodialer.app.calling.CallCenter
import com.jiodialer.app.calling.CallManager
import com.jiodialer.app.contacts.ContactExporter
import com.jiodialer.app.contacts.ContactImporter
import com.jiodialer.app.contacts.PhoneSync
import com.jiodialer.app.model.ActiveCallState
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.Contact
import com.jiodialer.app.model.DialerTab
import com.jiodialer.app.model.HomeFilter
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.model.WifiSipStatus
import com.jiodialer.app.sip.JioWifiDetector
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
import org.json.JSONObject

class DialerViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = DialerStorage(application)

    init {
        CallCenter.init(application)
    }

    private val _contacts = MutableStateFlow(storage.loadContacts())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _recents = CallCenter.recents
    val recents: StateFlow<List<CallLogItem>> = _recents.asStateFlow()

    private val _sipConfig = MutableStateFlow(storage.loadSipConfig())
    val sipConfig: StateFlow<SipConfig> = _sipConfig.asStateFlow()

    private val _suggestedSipUsername = MutableStateFlow<String?>(null)
    val suggestedSipUsername: StateFlow<String?> = _suggestedSipUsername.asStateFlow()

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

    val sipEngine: SipEngine = CallCenter.sipEngine

    val callManager: CallManager = CallCenter.callManager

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
        viewModelScope.launch {
            CallCenter.registration.collect { (state, msg) ->
                wifiDetector.updateSipRegistrationState(state, msg)
            }
        }
    }

    private fun autoFillJioFiberSip(host: String, port: Int) {
        val current = _sipConfig.value
        if (current.username.isNotBlank() && current.password.isNotBlank()) {
            if (!sipEngine.register(current)) {
                val (state, message) = CallCenter.registration.value
                wifiDetector.updateSipRegistrationState(state, message)
            }
            return
        }
        val defaults = SipConfig()
        val keepProxy = !current.autoFilled && current.outboundProxy.isNotBlank() &&
            current.outboundProxy != defaults.outboundProxy
        val updated = current.copy(
            sipServer = if (current.sipServer == defaults.sipServer || current.sipServer.isBlank()) {
                JioWifiDetector.DEFAULT_JIO_DOMAIN
            } else {
                current.sipServer
            },
            outboundProxy = if (keepProxy) current.outboundProxy else "$host:$port",
            transport = if (keepProxy) current.transport else "TLS",
            autoFilled = !keepProxy
        )
        if (updated != current) {
            _sipConfig.value = updated
            storage.saveSipConfig(updated)
        }
        wifiDetector.updateSipRegistrationState(
            SipRegState.IDLE,
            "Jio Wi-Fi detected • Verify with Jio to get your SIP credentials"
        )
        if (updated.username.isBlank() && updated.password.isBlank() && !keepProxy) {
            viewModelScope.launch {
                val line = wifiDetector.findVoiceLine(host) ?: return@launch
                if (_sipConfig.value == updated) _suggestedSipUsername.value = line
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
        val number = PhoneFormat.cleanDialInput(raw)
        if (number.isEmpty()) {
            emitToast("Clipboard has no phone number")
        } else {
            _dialedNumber.value = number
        }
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

    /** Runs each time the app comes to the screen. */
    fun syncFromPhone() {
        viewModelScope.launch {
            runCatching {
                val app = getApplication<Application>()
                val merged = withContext(Dispatchers.IO) { PhoneSync.contacts(app, _contacts.value) }
                _contacts.value = merged
                storage.saveContacts(merged)
                val history = withContext(Dispatchers.IO) {
                    PhoneSync.recents(app, _recents.value, merged, storage.historyClearedAt)
                }
                _recents.value = history
                storage.saveRecents(history)
            }
        }
    }

    fun syncAndroidPhonebook() {
        viewModelScope.launch {
            val current = _contacts.value
            val synced = withContext(Dispatchers.IO) { PhoneSync.contacts(getApplication(), current) }
            _contacts.value = synced
            storage.saveContacts(synced)
            emitToast("Phone contacts synced")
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
        storage.historyClearedAt = System.currentTimeMillis()
        _recents.value = emptyList()
        storage.saveRecents(emptyList())
        emitToast("Call history cleared")
    }

    fun saveAndRegisterSip(config: SipConfig) {
        _suggestedSipUsername.value = null
        _sipConfig.value = config
        storage.saveSipConfig(config)
        if (config.username.isNotBlank() && config.password.isNotBlank()) {
            if (sipEngine.register(config, userInitiated = true)) {
                emitToast("SIP saved & registering over ${config.transport}...")
            }
        } else {
            emitToast("SIP settings saved")
        }
    }

    fun importSipProfile(uri: Uri) {
        viewModelScope.launch {
            val profile = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val fields = resolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val text = StringBuilder()
                        val buffer = CharArray(1_024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count == -1) break
                            require(text.length + count <= 16_384)
                            text.append(buffer, 0, count)
                        }
                        JSONObject(text.toString())
                    } ?: error("SIP profile is empty")
                    val server = fields.getString("sipServer").trim().lowercase()
                    require(server == JioWifiDetector.DEFAULT_JIO_DOMAIN || server == "ue.win.ims.jio.com")
                    val proxy = fields.getString("outboundProxy").trim().lowercase()
                    val host = proxy.substringBeforeLast(':', "")
                    val port = proxy.substringAfterLast(':', "").toIntOrNull()
                    val ip = host.split('.').map { it.toIntOrNull() ?: -1 }
                    val localIp = ip.size == 4 && ip.all { it in 0..255 } &&
                        (ip[0] == 10 || (ip[0] == 192 && ip[1] == 168) || (ip[0] == 172 && ip[1] in 16..31))
                    require((host == JioWifiDetector.DEFAULT_JIO_HOST || localIp) && port != null && port in 1..65535)
                    val username = fields.getString("username").trim().substringBefore('@')
                    require(username.matches(Regex("[+]?[0-9]{10,15}")))
                    val password = fields.getString("password")
                    require(password.isNotBlank() && password.length <= 1024 && password.none { it.isISOControl() })
                    val uuid = fields.optString("uuid").trim()
                        .removePrefix("<").removeSuffix(">").removePrefix("urn:uuid:")
                    if (uuid.isNotEmpty()) require(UUID.fromString(uuid).toString().equals(uuid, ignoreCase = true))
                    SipConfig(
                        sipServer = JioWifiDetector.DEFAULT_JIO_DOMAIN,
                        outboundProxy = "$host:$port",
                        transport = "TLS",
                        username = username,
                        password = password,
                        uuid = uuid
                    )
                }.getOrNull()
            }
            if (profile == null) {
                emitToast("Choose a valid Jio AirFiber SIP profile with approved credentials")
                return@launch
            }
            saveAndRegisterSip(profile.copy(callMode = _sipConfig.value.callMode))
        }
    }

    fun refreshSipOnOpen() {
        val proxy = _sipConfig.value.outboundProxy
        val host = proxy.substringBeforeLast(':', proxy).ifBlank { JioWifiDetector.DEFAULT_JIO_HOST }
        val port = proxy.substringAfterLast(':', "").toIntOrNull() ?: JioWifiDetector.DEFAULT_JIO_PORT
        wifiDetector.scanNow(host, port)
    }

    suspend fun findAirFiberProxy(): String? = wifiDetector.findDefaultSipProxy()

    suspend fun findAirFiberVoiceLine(proxy: String): String? =
        wifiDetector.findVoiceLine(proxy.substringBeforeLast(':'))

    private fun emitToast(msg: String) {
        _toastMessage.tryEmit(msg)
    }

    override fun onCleared() {
        super.onCleared()
        wifiDetector.stopMonitoring()
    }
}
