package com.fcyber.chat.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fcyber.chat.feature.messaging.Preview

/** [isGroup] marks a group thread (B.7 step 5); the UI shows a badge and offers the groups/direct filter. */
data class ChatListItem(val peerUuid: String, val alias: String, val preview: Preview, val isGroup: Boolean = false)

private enum class ChatFilter { ALL, GROUPS, DIRECT }

/**
 * [onRenamePeer] is optional so a caller that doesn't support local nicknames yet (or a future
 * read-only view) can omit it. The search box filters [items] by [ChatListItem.alias] purely
 * in memory on the device -- nothing is sent anywhere, same as the alias itself already being
 * local-only (owner decision 2026-11-09: nicknames never leave the device). The All/Groups/Direct
 * filter is also purely local and only appears once there is at least one group to filter by.
 */
@Composable
fun ChatListScreen(
    items: List<ChatListItem>,
    lang: String,
    onOpenPeer: (String) -> Unit,
    onRenamePeer: ((String) -> Unit)? = null,
    /** Starts the create-group flow. Shown as a compact chip up by the filters (WhatsApp-style),
     * not a big floating button, so it does not crowd the add-contact FAB. Null hides it. */
    onNewGroup: (() -> Unit)? = null,
) {
    var busqueda by remember { mutableStateOf("") }
    var filtro by remember { mutableStateOf(ChatFilter.ALL) }

    val hasGroups = items.any { it.isGroup }
    val porTipo = when (filtro) {
        ChatFilter.ALL -> items
        ChatFilter.GROUPS -> items.filter { it.isGroup }
        ChatFilter.DIRECT -> items.filter { !it.isGroup }
    }
    val filtrados = if (busqueda.isBlank()) porTipo else porTipo.filter { it.alias.contains(busqueda, ignoreCase = true) }

    // Top bar: the All/Groups/Direct filter (only once there is a group to filter) on the left, and a
    // compact "New group" chip on the right -- always available, since you need it to make the first group.
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasGroups) {
            FilterChip(selected = filtro == ChatFilter.ALL, onClick = { filtro = ChatFilter.ALL }, label = { Text(ChatStrings.t(lang, ChatKey.FILTER_ALL)) })
            FilterChip(selected = filtro == ChatFilter.GROUPS, onClick = { filtro = ChatFilter.GROUPS }, label = { Text(ChatStrings.t(lang, ChatKey.FILTER_GROUPS)) })
            FilterChip(selected = filtro == ChatFilter.DIRECT, onClick = { filtro = ChatFilter.DIRECT }, label = { Text(ChatStrings.t(lang, ChatKey.FILTER_DIRECT)) })
        }
        if (onNewGroup != null) {
            if (hasGroups) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            AssistChip(onClick = onNewGroup, label = { Text("＋ " + ChatStrings.t(lang, ChatKey.NEW_GROUP_TITLE)) })
        }
    }

    if (items.size > 5) {
        OutlinedTextField(
            value = busqueda,
            onValueChange = { busqueda = it },
            placeholder = { Text(if (lang == "es") "Buscar" else "Search") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }

    LazyColumn(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        items(filtrados, key = { it.peerUuid }) { item ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f).clickable { onOpenPeer(item.peerUuid) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            // A group gets a rounded-square avatar in a secondary tint so it reads
                            // apart from the round, primary-tinted 1:1 avatars at a glance.
                            color = if (item.isGroup) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            shape = if (item.isGroup) RoundedCornerShape(10.dp) else CircleShape,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    item.alias.take(1).uppercase(),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                    color = if (item.isGroup) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onPrimary,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(item.alias, style = MaterialTheme.typography.titleSmall)
                                if (item.isGroup) {
                                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
                                        Text(
                                            ChatStrings.t(lang, ChatKey.GROUP_BADGE),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                            val label = previewLabel(item.preview, lang)
                            if (label.isNotEmpty()) {
                                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // A group has no local nickname to rename (owner decision: nicknames are a 1:1 concept).
                    if (onRenamePeer != null && !item.isGroup) {
                        TextButton(onClick = { onRenamePeer(item.peerUuid) }) { Text(ChatStrings.t(lang, ChatKey.RENAME_BUTTON)) }
                    }
                }
            }
        }
    }
}
