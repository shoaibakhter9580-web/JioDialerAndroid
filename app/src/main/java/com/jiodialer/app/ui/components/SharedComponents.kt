package com.jiodialer.app.ui.components

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.Contact
import com.jiodialer.app.ui.theme.DialerColors
import com.jiodialer.app.utils.AvatarColors
import com.jiodialer.app.utils.PhoneFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ContactAvatar(
    name: String,
    size: Dp = 44.dp,
    fontSize: Int = 20,
    photoUri: String? = null
) {
    val resolver = LocalContext.current.contentResolver
    val pixels = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val photo = key(photoUri, pixels) {
        produceState<ImageBitmap?>(null) {
            val uri = photoUri?.let(Uri::parse) ?: return@produceState
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val sample = (minOf(bounds.outWidth, bounds.outHeight) / pixels).coerceAtLeast(1)
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = Integer.highestOneBit(sample)
                    }
                    resolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, options)?.asImageBitmap()
                    }
                }.getOrNull()
            }
        }.value
    }
    if (photo != null) {
        Image(
            bitmap = photo,
            contentDescription = null,
            modifier = Modifier.size(size).clip(CircleShape),
            contentScale = ContentScale.Crop
        )
        return
    }

    val initial = AvatarColors.initial(name)
    if (initial.isEmpty()) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(Color(0xFFE5E3EC)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = DialerColors.TextSecondary,
                modifier = Modifier.size(size * 0.55f)
            )
        }
    } else {
        val palette = AvatarColors.forName(name)
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(palette.background),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = palette.foreground,
                fontSize = fontSize.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

fun groupedCardShape(index: Int, totalCount: Int): Shape {
    val top = if (index == 0) 18.dp else 5.dp
    val bottom = if (index == totalCount - 1) 18.dp else 5.dp
    return RoundedCornerShape(
        topStart = top,
        topEnd = top,
        bottomStart = bottom,
        bottomEnd = bottom
    )
}

@Composable
fun CreateEditContactDialog(
    initialContact: Contact?,
    defaultFavorite: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (id: String?, name: String, phone: String, favorite: Boolean, spam: Boolean) -> Unit,
    onDelete: ((String) -> Unit)? = null
) {
    val isEdit = initialContact != null
    var name by remember { mutableStateOf(initialContact?.name.orEmpty()) }
    var phone by remember {
        mutableStateOf(initialContact?.phone?.removePrefix("+91").orEmpty())
    }
    var favorite by remember { mutableStateOf(initialContact?.favorite ?: defaultFavorite) }
    var spam by remember { mutableStateOf(initialContact?.spam ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DialerColors.SurfaceCard,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = if (isEdit) "Edit Contact" else "Create New Contact",
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Phone Number (+91 default)") },
                    prefix = {
                        Text(
                            text = "+91 ",
                            color = DialerColors.SectionPurple,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { favorite = !favorite }
                ) {
                    Checkbox(checked = favorite, onCheckedChange = { favorite = it })
                    Text("Pin to Home Favorites (1-tap call)", fontSize = 14.sp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { spam = !spam }
                ) {
                    Checkbox(checked = spam, onCheckedChange = { spam = it })
                    Text("Mark as Spam", fontSize = 14.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(initialContact?.id, name, phone, favorite, spam)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = DialerColors.SectionPurple)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isEdit && initialContact != null && onDelete != null) {
                    TextButton(
                        onClick = {
                            onDelete(initialContact.id)
                            onDismiss()
                        }
                    ) {
                        Text("Delete", color = DialerColors.DangerRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}

@Composable
fun FavoritePickerDialog(
    contacts: List<Contact>,
    onToggleFavorite: (String) -> Unit,
    onCreateNewFavorite: () -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(contacts, query) {
        val q = query.trim().lowercase()
        contacts
            .filter { q.isEmpty() || it.name.lowercase().contains(q) || it.phone.contains(q) }
            .sortedWith(compareByDescending<Contact> { it.favorite }.thenBy { it.name.lowercase() })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DialerColors.SurfaceCard,
        shape = RoundedCornerShape(24.dp),
        title = { Text("Manage Favorites", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search contacts to pin...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.id }) { c ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = DialerColors.BgApp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleFavorite(c.id) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ContactAvatar(name = c.name, size = 38.dp, fontSize = 17, photoUri = c.photoUri)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = c.name,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = PhoneFormat.formatDisplayNumber(c.phone),
                                        fontSize = 12.sp,
                                        color = DialerColors.TextSecondary
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (c.favorite) DialerColors.LavenderPill else Color.White
                                ) {
                                    Text(
                                        text = if (c.favorite) "★ Added" else "+ Add",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (c.favorite) DialerColors.LavenderText else DialerColors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = DialerColors.SectionPurple)
            ) {
                Text("Done")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = {
                onDismiss()
                onCreateNewFavorite()
            }) {
                Text("+ New Contact")
            }
        }
    )
}
