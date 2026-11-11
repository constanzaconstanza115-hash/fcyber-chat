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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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

data class ChatListItem(val peerUuid: String, val alias: String, val preview: Preview)

/**
 * [onRenamePeer] is optional so a caller that doesn't support local nicknames yet (or a future
 * read-only view) can omit it. The search box filters [items] by [ChatListItem.alias] purely
 * in memory on the device -- nothing is sent anywhere, same as the alias itself already being
 * local-only (owner decision 2026-11-09: nicknames never leave the device).
 */
@Composable
fun ChatListScreen(items: List<ChatListItem>, lang: String, onOpenPeer: (String) -> Unit, onRenamePeer: ((String) -> Unit)? = null) {
    var busqueda by remember { mutableStateOf("") }
    val filtrados = if (busqueda.isBlank()) items else items.filter { it.alias.contains(busqueda, ignoreCase = true) }

    if (items.size > 5) {
        OutlinedTextField(
            value = busqueda,
            onValueChange = { busqueda = it },
            placeholder = { Text(if (lang == "es") "Buscar contacto" else "Search contact") },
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
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape,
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
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                        Column {
                            Text(item.alias, style = MaterialTheme.typography.titleSmall)
                            val label = previewLabel(item.preview, lang)
                            if (label.isNotEmpty()) {
                                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (onRenamePeer != null) {
                        TextButton(onClick = { onRenamePeer(item.peerUuid) }) { Text(ChatStrings.t(lang, ChatKey.RENAME_BUTTON)) }
                    }
                }
            }
        }
    }
}
