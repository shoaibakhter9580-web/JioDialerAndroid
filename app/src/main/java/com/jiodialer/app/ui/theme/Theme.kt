package com.jiodialer.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object DialerColors {
    val BgApp = Color(0xFFF3F2F7)
    val BgSheet = Color(0xFFECEBF0)
    val SurfaceCard = Color(0xFFFFFFFF)
    val BorderSubtle = Color(0xFFE5E3EC)

    val TextPrimary = Color(0xFF1B1B1F)
    val TextSecondary = Color(0xFF5A5966)
    val TextMuted = Color(0xFF7B7988)

    val LavenderPill = Color(0xFFE7E0F8)
    val LavenderText = Color(0xFF2A2152)
    val SectionPurple = Color(0xFF5B4D96)

    val CallGreen = Color(0xFF14833B)
    val DangerRed = Color(0xFFD93025)
    val MissedRed = Color(0xFFC5221F)
    val StarAmber = Color(0xFFF59E0B)
    val OnlineGreen = Color(0xFF16A34A)
    val WarnAmber = Color(0xFFF59E0B)
}

private val LightColors = lightColorScheme(
    primary = DialerColors.SectionPurple,
    onPrimary = Color.White,
    secondaryContainer = DialerColors.LavenderPill,
    onSecondaryContainer = DialerColors.LavenderText,
    background = DialerColors.BgApp,
    onBackground = DialerColors.TextPrimary,
    surface = DialerColors.SurfaceCard,
    onSurface = DialerColors.TextPrimary,
    surfaceVariant = DialerColors.BgSheet,
    onSurfaceVariant = DialerColors.TextSecondary,
    error = DialerColors.DangerRed
)

@Composable
fun JioDialerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        content = content
    )
}
