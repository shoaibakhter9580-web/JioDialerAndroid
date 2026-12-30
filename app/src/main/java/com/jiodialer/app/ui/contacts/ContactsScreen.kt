package com.jiodialer.app.ui.contacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.Contact
import com.jiodialer.app.ui.components.ContactAvatar
import com.jiodialer.app.ui.components.groupedCardShape
import com.jiodialer.app.ui.theme.DialerColors
import com.jiodialer.app.utils.PhoneFormat

@Composable
fun ContactsScreen(
    contacts: List<Contact>,
    searchQuery: String,
    onCreateContact: () -> Unit,
    onImportFile: () -> Unit,
    onSyncPhonebook: () -> Unit,
    onExportVcf: () -> Unit,
    onEditContact: (Contact) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCallContact: (Contact) -> Unit
) {
    val q = searchQuery.trim().lowercase()
    val grouped = remember(contacts, q) {
        val filtered = contacts
            .filter { q.isEmpty() || it.name.lowercase().contains(q) || it.phone.contains(q) }
            .sortedBy { it.name.lowercase() }

        val map = linkedMapOf<String, MutableList<Contact>>()
        for (c in filtered) {
            val first = c.name.trim().firstOrNull()?.uppercaseChar()
            val key = if (first != null && first in 'A'..'Z') first.toString() else "..."
            map.getOrPut(key) { mutableListOf() }.add(c)
        }
        map.entries.sortedWith(compareBy<Map.Entry<String, MutableList<Contact>>> {
            if (it.key == "...") " " else it.key
        })
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        // Lavender "Create new contact" pill matching Screenshot 2
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onCreateContact,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DialerColors.LavenderPill,
                        contentColor = DialerColors.LavenderText
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Create new contact", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }

                // Import (.vcf / .csv), Sync Phonebook, and Export buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onImportFile,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, DialerColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = DialerColors.SurfaceCard,
                            contentColor = DialerColors.TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .height(42.dp)
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import .vcf/.csv", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    OutlinedButton(
                        onClick = onSyncPhonebook,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, DialerColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = DialerColors.SurfaceCard,
                            contentColor = DialerColors.TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Phone", fontSize = 13.sp, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onExportVcf,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, DialerColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = DialerColors.SurfaceCard,
                            contentColor = DialerColors.TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(42.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = "Export .vcf", modifier = Modifier.size(17.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        if (grouped.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("No contacts found", fontWeight = FontWeight.SemiBold, color = DialerColors.TextSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import .vcf/.csv or tap Phone to sync your contacts (+91)",
                        fontSize = 13.sp,
                        color = DialerColors.TextMuted
                    )
                }
            }
        } else {
            grouped.forEach { (letter, list) ->
                item {
                    Text(
                        text = letter,
                        color = DialerColors.SectionPurple,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 8.dp)
                    )
                }

                itemsIndexed(list, key = { _, c -> c.id }) { idx, contact ->
                    Surface(
                        shape = groupedCardShape(idx, list.size),
                        color = DialerColors.SurfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.5.dp)
                            .clickable { onEditContact(contact) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ContactAvatar(name = contact.name, photoUri = contact.photoUri)
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = contact.name,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = DialerColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = PhoneFormat.formatDisplayNumber(contact.phone),
                                    fontSize = 13.sp,
                                    color = DialerColors.TextSecondary
                                )
                            }
                            IconButton(onClick = { onToggleFavorite(contact.id) }) {
                                Icon(
                                    imageVector = if (contact.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "Favorite",
                                    tint = if (contact.favorite) DialerColors.StarAmber else DialerColors.TextMuted
                                )
                            }
                            IconButton(onClick = { onCallContact(contact) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Call,
                                    contentDescription = "Call ${contact.name}",
                                    tint = DialerColors.TextPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
