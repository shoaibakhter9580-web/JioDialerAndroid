package com.jiodialer.app.ui.keypad

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Voicemail
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.Contact
import com.jiodialer.app.ui.components.ContactAvatar
import com.jiodialer.app.ui.components.groupedCardShape
import com.jiodialer.app.ui.theme.DialerColors
import com.jiodialer.app.utils.PhoneFormat

private data class DialKey(val digit: Char, val sub: String = "", val isVoicemail: Boolean = false)

private val DIAL_ROWS = listOf(
    listOf(DialKey('1', isVoicemail = true), DialKey('2', "ABC"), DialKey('3', "DEF")),
    listOf(DialKey('4', "GHI"), DialKey('5', "JKL"), DialKey('6', "MNO")),
    listOf(DialKey('7', "PQRS"), DialKey('8', "TUV"), DialKey('9', "WXYZ")),
    listOf(DialKey('*'), DialKey('0', "+"), DialKey('#'))
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeypadScreen(
    contacts: List<Contact>,
    dialedNumber: String,
    onAppendChar: (Char) -> Unit,
    onSetNumber: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onCallDialed: () -> Unit,
    onCallContact: (Contact) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var pasteMenuOpen by remember { mutableStateOf(false) }
    val suggested = remember(contacts, dialedNumber) {
        val qDigits = PhoneFormat.digitsOnly(dialedNumber)
        if (qDigits.isEmpty()) {
            contacts.sortedByDescending { it.favorite }.take(8)
        } else {
            contacts.filter { c ->
                PhoneFormat.digitsOnly(c.phone).contains(qDigits) ||
                    PhoneFormat.nameToT9(c.name).contains(qDigits)
            }.take(8)
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        // 1. Top "Suggested" contacts area matching Screenshot 1
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        ) {
            item {
                Text(
                    text = "Suggested",
                    color = DialerColors.SectionPurple,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
                )
            }

            if (suggested.isEmpty() && dialedNumber.isNotEmpty()) {
                val norm = PhoneFormat.normalizeIndianNumber(dialedNumber)
                item {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = DialerColors.SurfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCallDialed() }
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(DialerColors.LavenderPill),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("+", fontSize = 22.sp, color = DialerColors.LavenderText)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Call ${PhoneFormat.formatDisplayNumber(norm)}",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Default +91 applied automatically",
                                    fontSize = 13.sp,
                                    color = DialerColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(suggested, key = { _, c -> c.id }) { idx, c ->
                    Surface(
                        shape = groupedCardShape(idx, suggested.size),
                        color = DialerColors.SurfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.5.dp)
                            .clickable { onSetNumber(c.phone) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ContactAvatar(name = c.name, photoUri = c.photoUri)
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = c.name,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = DialerColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Phone ${PhoneFormat.formatDisplayNumber(c.phone)}",
                                    fontSize = 13.sp,
                                    color = DialerColors.TextSecondary
                                )
                            }
                            IconButton(onClick = { onCallContact(c) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Call,
                                    contentDescription = "Call ${c.name}",
                                    tint = DialerColors.TextPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Elevated Rounded Material You Keypad Sheet
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = DialerColors.BgSheet,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // Number display row with default +91 pill & backspace
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val showIndiaCode = !dialedNumber.startsWith("+") &&
                        !dialedNumber.startsWith("*") &&
                        !dialedNumber.startsWith("#")
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = DialerColors.LavenderPill
                    ) {
                        Text(
                            text = if (showIndiaCode) "+91" else "INTL",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DialerColors.LavenderText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .combinedClickable(
                                onClick = { pasteMenuOpen = true },
                                onLongClickLabel = "Paste phone number",
                                onLongClick = { pasteMenuOpen = true }
                            )
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = dialedNumber.ifEmpty { "Enter number" },
                            fontSize = if (dialedNumber.isEmpty()) 18.sp else 26.sp,
                            fontWeight = if (dialedNumber.isEmpty()) FontWeight.Normal else FontWeight.Medium,
                            color = if (dialedNumber.isEmpty()) DialerColors.TextMuted else DialerColors.TextPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        DropdownMenu(expanded = pasteMenuOpen, onDismissRequest = { pasteMenuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Paste") },
                                onClick = {
                                    pasteMenuOpen = false
                                    onSetNumber(clipboard.getText()?.text.orEmpty())
                                }
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                onClick = onBackspace,
                                onLongClick = onClear
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Backspace,
                            contentDescription = "Backspace",
                            tint = DialerColors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // 3x4 Pill Keypad Buttons
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (row in DIAL_ROWS) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            for (key in row) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = DialerColors.SurfaceCard,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(58.dp)
                                        .clip(RoundedCornerShape(50))
                                        .combinedClickable(
                                            onClick = { onAppendChar(key.digit) },
                                            onLongClick = {
                                                if (key.digit == '0') onAppendChar('+')
                                            }
                                        )
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = key.digit.toString(),
                                            fontSize = 26.sp,
                                            lineHeight = 28.sp,
                                            color = DialerColors.TextPrimary
                                        )
                                        if (key.isVoicemail) {
                                            Icon(
                                                imageVector = Icons.Rounded.Voicemail,
                                                contentDescription = null,
                                                tint = DialerColors.TextSecondary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        } else if (key.sub.isNotEmpty()) {
                                            Text(
                                                text = key.sub,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                letterSpacing = 1.sp,
                                                color = DialerColors.TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Green Pill Call Button matching Screenshot 1
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = onCallDialed,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DialerColors.CallGreen,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .height(54.dp)
                            .width(136.dp)
                    ) {
                        Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(21.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Call", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
