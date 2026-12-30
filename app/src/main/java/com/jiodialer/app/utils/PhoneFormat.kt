package com.jiodialer.app.utils

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object PhoneFormat {
    const val DEFAULT_COUNTRY_CODE = "+91"

    private val T9_MAP = mapOf(
        'a' to '2', 'b' to '2', 'c' to '2',
        'd' to '3', 'e' to '3', 'f' to '3',
        'g' to '4', 'h' to '4', 'i' to '4',
        'j' to '5', 'k' to '5', 'l' to '5',
        'm' to '6', 'n' to '6', 'o' to '6',
        'p' to '7', 'q' to '7', 'r' to '7', 's' to '7',
        't' to '8', 'u' to '8', 'v' to '8',
        'w' to '9', 'x' to '9', 'y' to '9', 'z' to '9'
    )

    /**
     * Ensures every clicked, typed, or imported Indian number automatically defaults to +91.
     */
    fun normalizeIndianNumber(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw.trim().replace(Regex("[;\\s().-]+"), "")

        // Preserve USSD / MMI codes like *123#
        if (Regex("^[*#][0-9*#]+$").matches(cleaned)) {
            return cleaned
        }

        val hasPlus = cleaned.startsWith("+")
        val digits = cleaned.filter { it.isDigit() }
        if (digits.isEmpty()) return ""

        if (hasPlus) {
            if (digits.startsWith("91") && digits.length == 12) {
                return "+$digits"
            }
            if (digits.length == 10 && digits[0] in '6'..'9') {
                return "$DEFAULT_COUNTRY_CODE$digits"
            }
            return "+$digits"
        }

        // Keep Indian toll-free (1800/1860) and short service codes untouched
        if (digits.startsWith("1800") || digits.startsWith("1860") || digits.length <= 6) {
            return digits
        }

        // 91XXXXXXXXXX -> +91XXXXXXXXXX
        if (digits.length == 12 && digits.startsWith("91")) {
            return "+$digits"
        }

        // 0XXXXXXXXXX -> +91XXXXXXXXXX
        if (digits.length == 11 && digits.startsWith("0")) {
            return "$DEFAULT_COUNTRY_CODE${digits.substring(1)}"
        }

        // Standard 10-digit Indian number -> +91XXXXXXXXXX
        if (digits.length == 10) {
            return "$DEFAULT_COUNTRY_CODE$digits"
        }

        return "$DEFAULT_COUNTRY_CODE$digits"
    }

    fun cleanDialInput(raw: String): String {
        val number = raw.trim().replaceFirst(Regex("^tel:", RegexOption.IGNORE_CASE), "")
            .substringBefore(';')
            .substringBefore(',')
            .replace(Regex("(?i)\\s*(?:ext\\.?|x)\\s*\\d+\\s*$"), "")
        val compact = buildString {
            for (character in number) {
                when {
                    character.isDigit() -> append(character.digitToInt())
                    character.isWhitespace() || character in "().-–‑" -> Unit
                    character in "+*#" -> append(character)
                    else -> return ""
                }
            }
        }.replaceFirst(Regex("^00(?=[1-9])"), "+")
        return compact.takeIf { Regex("^(\\+?[0-9]+|[*#][0-9*#]+)$").matches(it) }.orEmpty()
    }

    fun normalizeForDialing(raw: String): String? {
        val input = cleanDialInput(raw).replaceFirst(Regex("^\\+910(?=[1-9][0-9]{9}$)"), "+91")
        if (input.isEmpty()) return null
        val normalized = when {
            input.startsWith("+911800") || input.startsWith("+911860") -> input.drop(3)
            input.startsWith("+") -> input
            else -> normalizeIndianNumber(input)
        }
        return normalized.takeIf {
            when {
                it.startsWith("*") || it.startsWith("#") -> true
                it.startsWith("+91") -> Regex("^\\+91[1-9][0-9]{9}$").matches(it)
                it.startsWith("+") -> Regex("^\\+[1-9][0-9]{6,14}$").matches(it)
                it.startsWith("1800") || it.startsWith("1860") -> it.length in 10..13
                else -> it.length in 2..6
            }
        }
    }

    fun indianNationalDialNumber(normalized: String): String? =
        if (Regex("^\\+91[1-9][0-9]{9}$").matches(normalized)) "0" + normalized.drop(3) else null

    fun formatDisplayNumber(raw: String?): String {
        val norm = normalizeIndianNumber(raw)
        if (norm.isEmpty()) return ""
        if (norm.startsWith("+91") && norm.length == 13) {
            return "+91 ${norm.substring(3, 8)} ${norm.substring(8)}"
        }
        if (Regex("^1800\\d{7}$").matches(norm)) {
            return "${norm.substring(0, 4)} ${norm.substring(4, 7)} ${norm.substring(7)}"
        }
        return norm
    }

    fun digitsOnly(raw: String?): String {
        return raw.orEmpty().filter { it.isDigit() }
    }

    fun last10Digits(raw: String?): String {
        val d = digitsOnly(raw)
        return if (d.length > 10) d.takeLast(10) else d
    }

    fun nameToT9(name: String): String {
        val sb = StringBuilder()
        for (ch in name.lowercase(Locale.ROOT)) {
            T9_MAP[ch]?.let { sb.append(it) }
        }
        return sb.toString()
    }

    fun formatRelativeTime(timestamp: Long): String {
        val diffMin = ((System.currentTimeMillis() - timestamp).coerceAtLeast(0L) / 60_000L).toInt()
        if (diffMin < 1) return "Just now"
        if (diffMin < 60) return "$diffMin min ago"

        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return when (getDateBucket(timestamp)) {
            "Today" -> timeFmt.format(Date(timestamp))
            "Yesterday" -> "Yesterday • ${timeFmt.format(Date(timestamp))}"
            else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(timestamp))
        }
    }

    fun getDateBucket(timestamp: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val today = Calendar.getInstance()
        if (cal.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Today"
        }
        today.add(Calendar.DAY_OF_YEAR, -1)
        if (cal.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Yesterday"
        }
        return "Older"
    }

    fun formatDuration(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }
}
