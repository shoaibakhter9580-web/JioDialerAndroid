package com.jiodialer.app.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.Contact
import com.jiodialer.app.utils.PhoneFormat
import kotlin.math.abs

object PhoneSync {
    private fun allowed(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** The phone's contacts, keeping favourites, spam marks and contacts made only in this app. */
    fun contacts(context: Context, current: List<Contact>): List<Contact> {
        if (!allowed(context, Manifest.permission.READ_CONTACTS)) return current
        val phone = ContactImporter.readPhonebookContacts(context)
            .distinctBy { PhoneFormat.last10Digits(it.phone) }
        val old = current.associateBy { PhoneFormat.last10Digits(it.phone) }
        val synced = phone.map {
            val key = PhoneFormat.last10Digits(it.phone)
            it.copy(id = "p-$key", favorite = old[key]?.favorite ?: false, spam = old[key]?.spam ?: false)
        }
        val keys = synced.map { PhoneFormat.last10Digits(it.phone) }.toSet()
        val own = current.filter { !it.id.startsWith("p-") && PhoneFormat.last10Digits(it.phone) !in keys }
        return synced + own
    }

    /** The phone's call history merged with the calls made or received in this app. */
    fun recents(
        context: Context,
        current: List<CallLogItem>,
        contacts: List<Contact>,
        clearedAt: Long
    ): List<CallLogItem> {
        if (!allowed(context, Manifest.permission.READ_CALL_LOG)) return current
        val names = contacts.associateBy { PhoneFormat.last10Digits(it.phone) }
        val system = mutableListOf<CallLogItem>()
        val columns = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI, columns, "${CallLog.Calls.DATE} > ?",
            arrayOf(clearedAt.toString()), "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            while (system.size < 200 && cursor.moveToNext()) {
                val number = PhoneFormat.normalizeIndianNumber(cursor.getString(1).orEmpty())
                if (number.isBlank()) continue
                val contact = names[PhoneFormat.last10Digits(number)]
                system.add(
                    CallLogItem(
                        id = "p-${cursor.getLong(0)}",
                        contactId = contact?.id,
                        name = contact?.name ?: PhoneFormat.formatDisplayNumber(number),
                        phone = number,
                        direction = when (cursor.getInt(2)) {
                            CallLog.Calls.OUTGOING_TYPE -> CallDirection.OUTGOING
                            CallLog.Calls.INCOMING_TYPE -> CallDirection.INCOMING
                            else -> CallDirection.MISSED
                        },
                        timestamp = cursor.getLong(3),
                        hd = false,
                        spam = contact?.spam ?: false,
                        label = contact?.label ?: "Phone"
                    )
                )
            }
        }
        // A SIM call started here is also in the phone's log, so show it once
        val own = current.filter { mine ->
            !mine.id.startsWith("p-") && system.none {
                abs(it.timestamp - mine.timestamp) < 60_000 &&
                    PhoneFormat.last10Digits(it.phone) == PhoneFormat.last10Digits(mine.phone)
            }
        }
        return (own + system).sortedByDescending { it.timestamp }.take(200)
    }
}
