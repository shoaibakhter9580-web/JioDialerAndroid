package com.jiodialer.app.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.ActiveCallState
import com.jiodialer.app.ui.components.ContactAvatar
import com.jiodialer.app.ui.theme.DialerColors

@Composable
fun CallOverlayScreen(
    call: ActiveCallState,
    photoUri: String?,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleHold: () -> Unit,
    onSendDtmf: (Char) -> Unit,
    onDialSimFallback: () -> Unit,
    onEndCall: () -> Unit,
    onAnswer: () -> Unit
) {
    var showDtmf by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF1B2238), Color(0xFF111625)))
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top caller info
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.White.copy(alpha = 0.14f)
            ) {
                Text(
                    text = call.routeLabel,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                )
            }
            call.audioCodec?.let { codec ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = codec,
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.height(18.dp))
            ContactAvatar(name = call.name, size = 94.dp, fontSize = 38, photoUri = photoUri)
            Spacer(Modifier.height(14.dp))
            Text(
                text = call.name,
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = call.formattedPhone,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 16.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = call.statusText,
                color = Color(0xFF86EFAC),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Middle call controls or DTMF pad
        if (call.isIncoming && !call.isConnected) {
            Spacer(Modifier.height(1.dp))
        } else if (showDtmf) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                listOf("123", "456", "789", "*0#").forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { d ->
                            Box(
                                modifier = Modifier
                                    .size(width = 68.dp, height = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.15f))
                                    .clickable { onSendDtmf(d) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(d.toString(), color = Color.White, fontSize = 20.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Hide Keypad",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { showDtmf = false }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                CallControlCircle(
                    icon = if (call.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    label = "Mute",
                    active = call.isMuted,
                    onClick = onToggleMute
                )
                CallControlCircle(
                    icon = Icons.Rounded.Dialpad,
                    label = "Keypad",
                    active = showDtmf,
                    onClick = { showDtmf = true }
                )
                CallControlCircle(
                    icon = Icons.Rounded.VolumeUp,
                    label = "Speaker",
                    active = call.isSpeaker,
                    onClick = onToggleSpeaker
                )
                CallControlCircle(
                    icon = if (call.isOnHold) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    label = if (call.isOnHold) "Resume" else "Hold",
                    active = call.isOnHold,
                    enabled = call.isConnected && !call.isHoldChanging,
                    onClick = onToggleHold
                )
            }
        }

        if (call.isRinging) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                RingButton("Decline", DialerColors.DangerRed, onEndCall)
                RingButton("Answer", Color(0xFF16A34A), onAnswer)
            }
        } else {
        // Bottom actions (SIM Fallback + End Call)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (!call.isIncoming) Surface(
                shape = RoundedCornerShape(50),
                color = Color.White.copy(alpha = 0.14f),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onDialSimFallback() }
            ) {
                Text(
                    text = "Switch to Phone SIM (${call.formattedPhone})",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                )
            }

            Spacer(Modifier.height(18.dp))

            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(DialerColors.DangerRed)
                    .clickable { onEndCall() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.CallEnd,
                    contentDescription = "End Call",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp)
                )
            }
        }
        }
    }
}

@Composable
private fun RingButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(CircleShape)
            .background(color)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CallControlCircle(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Color(0xFF111625) else Color.White,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(text = label, color = Color.White, fontSize = 12.sp)
    }
}
