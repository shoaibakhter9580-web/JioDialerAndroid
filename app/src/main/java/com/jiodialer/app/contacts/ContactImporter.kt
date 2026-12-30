package com.jiodialer.app.contacts

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.jiodialer.app.model.Contact
import com.jiodialer.app.utils.PhoneFormat
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Imports contacts from:
 * 1) Uploaded .vcf (vCard 2.1 / 3.0 / 4.0) files
 * 2) Uploaded .csv (Google Contacts or Name,Phone) files
 * 3) Native Android Phonebook (ContactsContract)
 * Every imported Indian number is automatically normalized to +91.
 */
object ContactImporter {

    fun importFromUri(context: Context, uri: Uri, fileName: String? = null): List<Contact> {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
            it.readText()
        } ?: return emptyList()

        val lowerName = fileName.orEmpty().lowercase()
        return when {
            lowerName.endsWith(".vcf") || lowerName.endsWith(".vcard") || text.contains("BEGIN:VCARD", ignoreCase = true) ->
                parseVcf(text)
            else ->
                parseCsv(text)
        }
    }

    fun readPhonebookContacts(context: Context): List<Contact> {
        val result = mutableListOf<Contact>()
        val seen = HashSet<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
        )

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
            val thumbnailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
            while (cursor.moveToNext()) {
                val rawName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                val rawNum = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                val normPhone = PhoneFormat.normalizeIndianNumber(rawNum)
                if (normPhone.isBlank()) continue
                val key = "${rawName.lowercase()}::${PhoneFormat.last10Digits(normPhone)}"
                val photoUri = (if (photoIdx >= 0) cursor.getString(photoIdx) else null)
                    ?: if (thumbnailIdx >= 0) cursor.getString(thumbnailIdx) else null
                if (seen.add(key)) {
                    result.add(
                        Contact(
                            id = "c-${UUID.randomUUID()}",
                            name = rawName.ifBlank { normPhone },
                            phone = normPhone,
                            favorite = false,
                            label = "Phone",
                            photoUri = photoUri
                        )
                    )
                }
            }
        }
        return result
    }

    fun parseVcf(rawText: String): List<Contact> {
        val unfolded = rawText.replace("\r\n", "\n").replace(Regex("\n[ \t]"), "")
        val cards = unfolded.split(Regex("BEGIN:VCARD", RegexOption.IGNORE_CASE)).drop(1)
        val contacts = mutableListOf<Contact>()

        for (card in cards) {
            var fullName = ""
            var structuredName = ""
            val phones = mutableListOf<String>()

            for (rawLine in card.split("\n")) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.equals("END:VCARD", ignoreCase = true)) continue
                val colon = line.indexOf(':')
                if (colon == -1) continue

                val header = line.substring(0, colon).uppercase()
                var value = line.substring(colon + 1).trim()
                if (header.contains("ENCODING=QUOTED-PRINTABLE")) {
                    value = decodeQuotedPrintable(value)
                }

                val key = header.substringBefore(';').replace(Regex("^ITEM\\d+\\."), "")
                when (key) {
                    "FN" -> if (value.isNotBlank()) fullName = value
                    "N" -> if (structuredName.isBlank() && value.isNotBlank()) {
                        val parts = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                        structuredName = if (parts.size >= 2) "${parts[1]} ${parts[0]}" else parts.joinToString(" ")
                    }
                    "TEL" -> {
                        val norm = PhoneFormat.normalizeIndianNumber(value)
                        if (norm.isNotBlank() && norm !in phones) {
                            phones.add(norm)
                        }
                    }
                }
            }

            val finalName = (fullName.ifBlank { structuredName }).trim()
            for (phone in phones) {
                contacts.add(
                    Contact(
                        id = "c-${UUID.randomUUID()}",
                        name = finalName.ifBlank { phone },
                        phone = phone,
                        favorite = false,
                        label = "Phone"
                    )
                )
            }
        }
        return contacts
    }

    fun parseCsv(rawText: String): List<Contact> {
        val lines = rawText.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()

        val firstRow = splitCsvRow(lines[0])
        val lowerHeaders = firstRow.map { it.lowercase() }
        val hasHeader = lowerHeaders.any { h ->
            listOf("name", "first name", "phone", "mobile", "number", "phone 1 - value").any { kw -> h.contains(kw) }
        }

        var nameIdx = -1
        var firstIdx = -1
        var lastIdx = -1
        val phoneCols = mutableListOf<Int>()

        if (hasHeader) {
            lowerHeaders.forEachIndexed { idx, h ->
                if (h == "name" || h == "full name" || h == "display name") nameIdx = idx
                if (h == "first name" || h == "given name") firstIdx = idx
                if (h == "last name" || h == "family name") lastIdx = idx
                if ((h.contains("phone") || h.contains("mobile") || h.contains("number") || h.contains("tel")) &&
                    !h.contains("type") && !h.contains("label")
                ) {
                    phoneCols.add(idx)
                }
            }
        } else {
            nameIdx = 0
            phoneCols.add(1)
        }

        val start = if (hasHeader) 1 else 0
        val contacts = mutableListOf<Contact>()

        for (i in start until lines.size) {
            val cols = splitCsvRow(lines[i])
            if (cols.size < 2) continue

            val name = when {
                nameIdx in cols.indices && cols[nameIdx].isNotBlank() -> cols[nameIdx]
                else -> {
                    val f = if (firstIdx in cols.indices) cols[firstIdx] else ""
                    val l = if (lastIdx in cols.indices) cols[lastIdx] else ""
                    "$f $l".trim()
                }
            }

            for (pIdx in phoneCols) {
                if (pIdx !in cols.indices) continue
                cols[pIdx].split(":::").forEach { rawNum ->
                    val norm = PhoneFormat.normalizeIndianNumber(rawNum)
                    if (norm.isNotBlank()) {
                        contacts.add(
                            Contact(
                                id = "c-${UUID.randomUUID()}",
                                name = name.ifBlank { norm },
                                phone = norm,
                                favorite = false,
                                label = "Phone"
                            )
                        )
                    }
                }
            }
        }
        return contacts
    }

    private fun splitCsvRow(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    out.add(sb.toString().trim())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }

    private fun decodeQuotedPrintable(input: String): String {
        val cleaned = input.replace(Regex("=\r?\n"), "")
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < cleaned.length) {
            if (cleaned[i] == '=' && i + 2 < cleaned.length) {
                val hex = cleaned.substring(i + 1, i + 3)
                val b = hex.toIntOrNull(16)
                if (b != null) {
                    out.write(b)
                    i += 3
                    continue
                }
            }
            out.write(cleaned[i].code)
            i++
        }
        return out.toString("UTF-8")
    }
}
