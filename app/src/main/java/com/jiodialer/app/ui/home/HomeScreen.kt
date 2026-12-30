package com.jiodialer.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallMade
import androidx.compose.material.icons.rounded.CallMissed
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.CallDirection
import com.jiodialer.app.model.CallLogItem
import com.jiodialer.app.model.Contact
import com.jiodialer.app.model.HomeFilter
import com.jiodialer.app.ui.components.ContactAvatar
import com.jiodialer.app.ui.components.groupedCardShape
import com.jiodialer.app.ui.theme.DialerColors
import com.jiodialer.app.utils.PhoneFormat

private data class GroupedCallLog(
    val item: CallLogItem,
    val bucket: String,
    val count: Int
)

@Composable
fun HomeScreen(
    contacts: List<Contact>,
    recents: List<CallLogItem>,
    selectedFilter: HomeFilter,
    searchQuery: String,
    favoritesExpanded: Boolean,
    onSelectFilter: (HomeFilter) -> Unit,
    onToggleFavoritesExpanded: () -> Unit,
    onOpenFavoritePicker: () -> Unit,
    onCallContact: (Contact) -> Unit,
    onCallRecent: (CallLogItem) -> Unit
) {
    val q = searchQuery.trim().lowercase()

    val contactsByNumber = remember(contacts) { contacts.associateBy { PhoneFormat.last10Digits(it.phone) } }
    val favorites = remember(contacts, q) {
        contacts.filter {
            it.favorite && (q.isEmpty() || it.name.lowercase().contains(q) || it.phone.contains(q))
        }
    }

    val groupedByBucket = remember(recents, contacts, selectedFilter, q) {
        val contactLast10 = contacts.map { PhoneFormat.last10Digits(it.phone) }.toSet()
        val filtered = recents.filter { r ->
            val filterMatch = when (selectedFilter) {
                HomeFilter.ALL -> true
                HomeFilter.MISSED -> r.direction == CallDirection.MISSED
                HomeFilter.CONTACTS -> r.contactId != null || PhoneFormat.last10Digits(r.phone) in contactLast10
                HomeFilter.NON_SPAM -> !r.spam
                HomeFilter.SPAM -> r.spam
            }
            val queryMatch = q.isEmpty() || r.name.lowercase().contains(q) || r.phone.contains(q)
            filterMatch && queryMatch
        }

        val collapsed = mutableListOf<GroupedCallLog>()
        for (item in filtered) {
            val bucket = PhoneFormat.getDateBucket(item.timestamp)
            val prev = collapsed.lastOrNull()
            if (prev != null &&
                prev.bucket == bucket &&
                PhoneFormat.last10Digits(prev.item.phone) == PhoneFormat.last10Digits(item.phone) &&
                prev.item.direction == item.direction
            ) {
                collapsed[collapsed.lastIndex] = prev.copy(count = prev.count + 1)
            } else {
                collapsed.add(GroupedCallLog(item, bucket, 1))
            }
        }

        listOf("Today", "Yesterday", "Older")
            .mapNotNull { bucket ->
                val list = collapsed.filter { it.bucket == bucket }
                if (list.isEmpty()) null else bucket to list
            }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        // 1. Filter Chips Row (All, Missed, Contacts, Non-spam, Spam)
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(HomeFilter.entries) { filter ->
                    val active = filter == selectedFilter
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) DialerColors.LavenderPill else Color.Transparent,
                        border = if (active) null else BorderStroke(1.dp, Color(0xFFD5D2DF)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectFilter(filter) }
                    ) {
                        Text(
                            text = filter.label,
                            fontSize = 14.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) DialerColors.LavenderText else DialerColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        // 2. Favorites Header with collapse & + Add button
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleFavoritesExpanded() }
                        .padding(vertical = 2.dp)
                ) {
                    Text(
                        text = "Favorites",
                        color = DialerColors.SectionPurple,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                    Icon(
                        imageVector = if (favoritesExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = DialerColors.SectionPurple,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = "+ Add",
                    color = DialerColors.SectionPurple,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenFavoritePicker() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // 3. Horizontal One-Tap Favorites Strip + Dedicated Add Favorite Circle
        if (favoritesExpanded) {
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    items(favorites, key = { it.id }) { fav ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(68.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onCallContact(fav) }
                                .padding(vertical = 2.dp)
                        ) {
                            Box(modifier = Modifier.size(58.dp)) {
                                ContactAvatar(name = fav.name, size = 58.dp, fontSize = 25, photoUri = fav.photoUri)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(23.dp)
                                        .shadow(2.dp, CircleShape)
                                        .clip(CircleShape)
                                        .background(Color.White),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Call,
                                        contentDescription = "Call ${fav.name}",
                                        tint = DialerColors.TextPrimary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = fav.name,
                                fontSize = 12.5.sp,
                                color = DialerColors.TextPrimary,
                                maxLines = 2,
                                lineHeight = 15.sp,
                                textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Add Favorite Circle Button
                    item {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(68.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onOpenFavoritePicker() }
                                .padding(vertical = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(CircleShape)
                                    .background(DialerColors.LavenderPill)
                                    .border(1.5.dp, DialerColors.SectionPurple.copy(alpha = 0.45f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Add Favorite",
                                    tint = DialerColors.LavenderText,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Add",
                                fontSize = 12.5.sp,
                                color = DialerColors.TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // 4. Grouped Call Logs (Today / Yesterday / Older)
        if (groupedByBucket.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("No calls yet", fontWeight = FontWeight.SemiBold, color = DialerColors.TextSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Tap any Favorite or open Keypad to make a +91 call",
                        fontSize = 13.sp,
                        color = DialerColors.TextMuted
                    )
                }
            }
        } else {
            groupedByBucket.forEach { (bucket, entries) ->
                item {
                    Text(
                        text = bucket,
                        color = DialerColors.SectionPurple,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 8.dp)
                    )
                }

                itemsIndexed(entries, key = { _, g -> g.item.id }) { idx, grouped ->
                    val log = grouped.item
                    val isMissed = log.direction == CallDirection.MISSED
                    val countSuffix = if (grouped.count > 1) " (${grouped.count})" else ""

                    Surface(
                        shape = groupedCardShape(idx, entries.size),
                        color = DialerColors.SurfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.5.dp)
                            .clickable { onCallRecent(log) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ContactAvatar(
                                name = log.name,
                                photoUri = contactsByNumber[PhoneFormat.last10Digits(log.phone)]?.photoUri
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${log.name}$countSuffix",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = DialerColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (log.hd) {
                                        Text(
                                            text = "HD",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DialerColors.TextSecondary,
                                            modifier = Modifier
                                                .border(1.dp, DialerColors.TextMuted, RoundedCornerShape(4.dp))
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (log.spam) {
                                        Text(
                                            text = "Spam",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DialerColors.MissedRed,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color(0xFFFDE8E8))
                                                .padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isMissed) Icons.Rounded.CallMissed else Icons.Rounded.CallMade,
                                        contentDescription = null,
                                        tint = if (isMissed) DialerColors.MissedRed else DialerColors.TextSecondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "${log.label} • ${PhoneFormat.formatRelativeTime(log.timestamp)}",
                                        fontSize = 13.5.sp,
                                        color = if (isMissed) DialerColors.MissedRed else DialerColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(onClick = { onCallRecent(log) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Call,
                                    contentDescription = "Call ${log.name}",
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
