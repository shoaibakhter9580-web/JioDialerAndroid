package com.jiodialer.app.utils

import androidx.compose.ui.graphics.Color

data class AvatarPalette(val background: Color, val foreground: Color)

object AvatarColors {
    private val PALETTE = listOf(
        AvatarPalette(Color(0xFFFBBC04), Color(0xFF3B2C00)), // Warm amber (P)
        AvatarPalette(Color(0xFFD7B9FF), Color(0xFF2B144D)), // Soft purple (K)
        AvatarPalette(Color(0xFFF7A6A6), Color(0xFF4C1414)), // Salmon rose (M, K)
        AvatarPalette(Color(0xFFF4A4E2), Color(0xFF4A1240)), // Soft pink (S, N)
        AvatarPalette(Color(0xFF1EC8F5), Color(0xFF003546)), // Bright cyan (A, 1)
        AvatarPalette(Color(0xFF59D872), Color(0xFF0A3D17)), // Fresh green (A)
        AvatarPalette(Color(0xFFA8C7FA), Color(0xFF062E6F)), // Material blue
        AvatarPalette(Color(0xFFF7C58E), Color(0xFF4A2900))  // Soft peach
    )

    fun forName(name: String): AvatarPalette {
        val seed = name.ifBlank { "U" }
        var hash = 0
        for (ch in seed) {
            hash = hash * 31 + ch.code
        }
        val idx = (hash and 0x7FFFFFFF) % PALETTE.size
        return PALETTE[idx]
    }

    fun initial(name: String): String {
        val trimmed = name.trim()
        val firstAlnum = trimmed.firstOrNull { it.isLetterOrDigit() }
        return firstAlnum?.uppercaseChar()?.toString() ?: ""
    }
}
