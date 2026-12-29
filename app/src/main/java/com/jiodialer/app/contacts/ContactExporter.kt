package com.jiodialer.app.contacts

import android.content.Context
import android.net.Uri
import com.jiodialer.app.model.Contact
import com.jiodialer.app.utils.PhoneFormat

object ContactExporter {
    fun buildVcf(contacts: List<Contact>): String {
        return contacts.joinToString("\r\n") { c ->
            listOf(
                "BEGIN:VCARD",
                "VERSION:3.0",
                "FN:${c.name}",
                "TEL;TYPE=CELL:${PhoneFormat.normalizeIndianNumber(c.phone)}",
                "END:VCARD"
            ).joinToString("\r\n")
        }
    }

    fun writeToUri(context: Context, uri: Uri, contacts: List<Contact>): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(buildVcf(contacts))
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
