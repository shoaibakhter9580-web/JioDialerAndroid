package com.jiodialer.app.storage

import android.content.Context
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.CallRouteMode
import com.jiodialer.app.model.Contact
import com.jiodialer.app.model.SipConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists Contacts, Favorites, Recents, and SIP Settings securely on-device using SharedPreferences + JSON.
 */
class DialerStorage(context: Context) {

    private val prefs = context.getSharedPreferences("jio_dialer_native_store_v1", Context.MODE_PRIVATE)

    fun loadContacts(): List<Contact> {
        val raw = prefs.getString(KEY_CONTACTS, null) ?: return defaultContacts()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        Contact(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            phone = o.optString("phone"),
                            favorite = o.optBoolean("favorite", false),
                            spam = o.optBoolean("spam", false),
                            label = o.optString("label", "Phone"),
                            photoUri = o.optString("photoUri", "").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultContacts()
        }
    }

    fun saveContacts(contacts: List<Contact>) {
        val arr = JSONArray()
        for (c in contacts) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("phone", c.phone)
                    put("favorite", c.favorite)
                    put("spam", c.spam)
                    put("label", c.label)
                    put("photoUri", c.photoUri.orEmpty())
                }
            )
        }
        prefs.edit().putString(KEY_CONTACTS, arr.toString()).apply()
    }

    fun loadRecents(): List<CallLogItem> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return defaultRecents()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CallLogItem(
                            id = o.optString("id"),
                            contactId = o.optString("contactId").ifBlank { null },
                            name = o.optString("name"),
                            phone = o.optString("phone"),
                            direction = runCatching {
                                CallDirection.valueOf(o.optString("direction", "OUTGOING"))
                            }.getOrDefault(CallDirection.OUTGOING),
                            timestamp = o.optLong("timestamp", System.currentTimeMillis()),
                            hd = o.optBoolean("hd", true),
                            spam = o.optBoolean("spam", false),
                            label = o.optString("label", "India")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultRecents()
        }
    }

    fun saveRecents(recents: List<CallLogItem>) {
        val arr = JSONArray()
        for (r in recents.take(200)) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("contactId", r.contactId ?: "")
                    put("name", r.name)
                    put("phone", r.phone)
                    put("direction", r.direction.name)
                    put("timestamp", r.timestamp)
                    put("hd", r.hd)
                    put("spam", r.spam)
                    put("label", r.label)
                }
            )
        }
        prefs.edit().putString(KEY_RECENTS, arr.toString()).apply()
    }

    fun loadSipConfig(): SipConfig {
        val defaults = SipConfig()
        val raw = prefs.getString(KEY_SIP_CONFIG, null) ?: return defaults
        return try {
            val o = JSONObject(raw)
            val server = o.optString("sipServer", defaults.sipServer)
            SipConfig(
                sipServer = if (server.equals("ue.win.ims.jio.com", ignoreCase = true)) defaults.sipServer else server,
                outboundProxy = o.optString("outboundProxy", "jiofiber.local:5068").replace("jiofiber.local.html", "jiofiber.local"),
                transport = o.optString("transport", "TLS"),
                username = o.optString("username", ""),
                password = o.optString("password", ""),
                displayName = o.optString("displayName", "JioFiber Phone"),
                callMode = runCatching {
                    CallRouteMode.valueOf(o.optString("callMode", "AUTO"))
                }.getOrDefault(CallRouteMode.AUTO),
                autoFilled = o.optBoolean("autoFilled", false),
                uuid = o.optString("uuid", "")
            )
        } catch (_: Exception) {
            SipConfig()
        }
    }

    fun saveSipConfig(config: SipConfig) {
        val o = JSONObject().apply {
            put("sipServer", config.sipServer)
            put("outboundProxy", config.outboundProxy)
            put("transport", config.transport)
            put("username", config.username)
            put("password", config.password)
            put("displayName", config.displayName)
            put("callMode", config.callMode.name)
            put("autoFilled", config.autoFilled)
            put("uuid", config.uuid)
        }
        prefs.edit().putString(KEY_SIP_CONFIG, o.toString()).apply()
    }

    private fun defaultContacts(): List<Contact> = emptyList()

    private fun defaultRecents(): List<CallLogItem> = emptyList()

    var historyClearedAt: Long
        get() = prefs.getLong("history_cleared_at", 0L)
        set(value) = prefs.edit().putLong("history_cleared_at", value).apply()

    /** Removes the sample entries that earlier versions saved. */
    fun removeDemoData() {
        if (prefs.getBoolean("demo_removed", false)) return
        val contactIds = (1..6).map { "c-$it" }.toSet()
        val recentIds = (1..4).map { "r-$it" }.toSet()
        saveContacts(loadContacts().filterNot { it.id in contactIds })
        saveRecents(loadRecents().filterNot { it.id in recentIds })
        prefs.edit().putBoolean("demo_removed", true).apply()
    }

    companion object {
        private const val KEY_CONTACTS = "contacts_json"
        private const val KEY_RECENTS = "recents_json"
        private const val KEY_SIP_CONFIG = "sip_config_json"
    }
}
