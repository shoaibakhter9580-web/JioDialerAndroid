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
                            label = o.optString("label", "Phone")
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
        val raw = prefs.getString(KEY_SIP_CONFIG, null) ?: return SipConfig()
        return try {
            val o = JSONObject(raw)
            SipConfig(
                sipServer = o.optString("sipServer", "ue.win.ims.jio.com"),
                outboundProxy = o.optString("outboundProxy", "jiofiber.local.html:5068"),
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

    private fun defaultContacts(): List<Contact> = listOf(
        Contact("c-1", "Papa", "+919876543210", favorite = true, label = "Phone"),
        Contact("c-2", "Aarav Home", "+919876543211", favorite = true, label = "India"),
        Contact("c-3", "Riya Didi", "+919876543212", favorite = true, label = "Phone"),
        Contact("c-4", "Karan Bro", "+919876543213", favorite = true, label = "Phone"),
        Contact("c-5", "Neha Office", "+919876543214", favorite = false, label = "India"),
        Contact("c-6", "JioFiber Support", "18008969999", favorite = false, label = "Toll-free")
    )

    private fun defaultRecents(): List<CallLogItem> {
        val now = System.currentTimeMillis()
        return listOf(
            CallLogItem("r-1", "c-1", "Papa", "+919876543210", CallDirection.OUTGOING, now - 11 * 60_000L, true, false, "Phone"),
            CallLogItem("r-2", "c-2", "Aarav Home", "+919876543211", CallDirection.OUTGOING, now - 15 * 60_000L, false, false, "India"),
            CallLogItem("r-3", "c-3", "Riya Didi", "+919876543212", CallDirection.MISSED, now - 59 * 60_000L, true, false, "India"),
            CallLogItem("r-4", "c-6", "1800 896 9999", "18008969999", CallDirection.OUTGOING, now - 150 * 60_000L, false, false, "India")
        )
    }

    companion object {
        private const val KEY_CONTACTS = "contacts_json"
        private const val KEY_RECENTS = "recents_json"
        private const val KEY_SIP_CONFIG = "sip_config_json"
    }
}
