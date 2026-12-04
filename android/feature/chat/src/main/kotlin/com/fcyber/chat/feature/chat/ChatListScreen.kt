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
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
data class ChatListItem(
    val peerUuid: String,
    val alias: String,
    val preview: Preview,
    val isGroup: Boolean = false,
    // Owner 2026-12-02:
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archived: Boolean = false,
    val keyChanged: Boolean = false,
)

/** All/Groups/Direct filter for the chat list. The selected value is held by the caller
 * (MainActivity) so it can be chosen from the three-dot overflow menu in the top bar
 * (owner feedback 2026-11-23: the chip row distorted the screen; it lives in the ⋮ menu now,
 * WhatsApp-style). */
enum class ChatFilter { ALL, GROUPS, DIRECT }

/**
 * [onRenamePeer] is optional so a caller that doesn't support local nicknames yet (or a future
 * read-only view) can omit it. The search box filters [items] by [ChatListItem.alias] purely
 * in memory on the device -- nothing is sent anywhere, same as the alias itself already being
 * local-only (owner decision 2026-11-09: nicknames never leave the device). [filter] is the
 * current All/Groups/Direct selection, driven from the caller's three-dot overflow menu.
 */
@Composable
fun ChatListScreen(
    items: List<ChatListItem>,
    lang: String,
    onOpenPeer: (String) -> Unit,
    onRenamePeer: ((String) -> Unit)? = null,
    filter: ChatFilter = ChatFilter.ALL,
    // Owner 2026-12-02: per-chat pin / mute / archive.
    onTogglePin: (String) -> Unit = {},
    onToggleMute: (String) -> Unit = {},
    onToggleArchive: (String) -> Unit = {},
) {
    var busqueda by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }

    val porTipo = when (filter) {
        ChatFilter.ALL -> items
        ChatFilter.GROUPS -> items.filter { it.isGroup }
        ChatFilter.DIRECT -> items.filter { !it.isGroup }
    }
    val buscados = if (busqueda.isBlank()) porTipo else porTipo.filter { it.alias.contains(busqueda, ignoreCase = true) }
    // Archived chats live behind their own row; pinned ones float to the top (stable order otherwise).
    val archivedCount = buscados.count { it.archived }
    val filtrados = buscados.filter { it.archived == showArchived }.sortedByDescending { it.pinned }

    // Search box, always shown when there is at least one chat (owner 2026-11-30, WhatsApp-style:
    // it used to appear only past 5 contacts). Rounded "pill" with a magnifier, like WhatsApp. The
    // filtering is purely in memory on the device -- nothing is sent anywhere.
    if (items.isNotEmpty()) {
        // Owner's design 2026-12-02: a filled pill, no outline.
        androidx.compose.material3.TextField(
            value = busqueda,
            onValueChange = { busqueda = it },
            placeholder = { Text(if (lang == "es") "Buscar" else "Search") },
            singleLine = true,
            shape = CircleShape,
            colors = androidx.compose.material3.TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    LazyColumn(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        if (archivedCount > 0 || showArchived) {
            item(key = "__archived__") {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showArchived = !showArchived }.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (showArchived) "←" else "🗄", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 18.dp))
                    Text(
                        if (showArchived) (if (lang == "es") "Volver a los chats" else "Back to chats")
                        else (if (lang == "es") "Archivados ($archivedCount)" else "Archived ($archivedCount)"),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        items(filtrados, key = { it.peerUuid }) { item ->
            // Flat row, modern-messenger style (owner 2026-11-30: "que se vea moderno como WhatsApp").
            // No boxy card -- just avatar + name/preview + a hairline divider between rows.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenPeer(item.peerUuid) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    // Owner's design 2026-12-02: a dark (surfaceVariant) avatar with the initial in a
                    // per-contact color. A group keeps the rounded square so it reads apart.
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = if (item.isGroup) RoundedCornerShape(14.dp) else CircleShape,
                    modifier = Modifier.size(54.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                        Text(
                            item.alias.take(1).uppercase(),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                            color = avatarInitialColor(item.alias),
                            style = MaterialTheme.typography.headlineSmall,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(item.alias, style = MaterialTheme.typography.titleMedium)
                        if (item.keyChanged) Text("⚠️", style = MaterialTheme.typography.labelLarge)
                        if (item.pinned) Text("📌", style = MaterialTheme.typography.labelMedium)
                        if (item.muted) Text("🔕", style = MaterialTheme.typography.labelMedium)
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
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                // A group has no local nickname to rename (owner decision: nicknames are a 1:1 concept).
                // Rename lives inside a per-row three-dot menu (owner 2026-12-01: the visible
                // "Rename" button cluttered every row).
                run {
                    var menuAbierto by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuAbierto = true }) {
                            Text("⋮", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = menuAbierto, onDismissRequest = { menuAbierto = false }) {
                            if (onRenamePeer != null && !item.isGroup) {
                                DropdownMenuItem(
                                    text = { Text(ChatStrings.t(lang, ChatKey.RENAME_BUTTON)) },
                                    onClick = { menuAbierto = false; onRenamePeer(item.peerUuid) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(if (item.pinned) (if (lang == "es") "Desfijar" else "Unpin") else (if (lang == "es") "Fijar arriba" else "Pin")) },
                                leadingIcon = { Text("📌") },
                                onClick = { menuAbierto = false; onTogglePin(item.peerUuid) },
                            )
                            DropdownMenuItem(
                                text = { Text(if (item.muted) (if (lang == "es") "Quitar silencio" else "Unmute") else (if (lang == "es") "Silenciar" else "Mute")) },
                                leadingIcon = { Text("🔕") },
                                onClick = { menuAbierto = false; onToggleMute(item.peerUuid) },
                            )
                            DropdownMenuItem(
                                text = { Text(if (item.archived) (if (lang == "es") "Desarchivar" else "Unarchive") else (if (lang == "es") "Archivar" else "Archive")) },
                                leadingIcon = { Text("🗄") },
                                onClick = { menuAbierto = false; onToggleArchive(item.peerUuid) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Owner 2026-12-02: the initial's color comes from the LETTER, like a phone's contact list -- every
 * name starting with the same letter has the same color. Accents are folded (Á -> A, Ñ -> N); a digit
 * or symbol gets a neutral grey.
 */
private val LETTER_COLORS = listOf(
    androidx.compose.ui.graphics.Color(0xFF7FD3F0), // cyan
    androidx.compose.ui.graphics.Color(0xFFF2967E), // salmon
    androidx.compose.ui.graphics.Color(0xFF9BE3B0), // green
    androidx.compose.ui.graphics.Color(0xFFC6A8FF), // lilac
    androidx.compose.ui.graphics.Color(0xFFFFD27A), // amber
    androidx.compose.ui.graphics.Color(0xFF7FB0FF), // blue
    androidx.compose.ui.graphics.Color(0xFFFF9EC7), // pink
    androidx.compose.ui.graphics.Color(0xFF8FE3D8), // teal
)

private fun avatarInitialColor(name: String): androidx.compose.ui.graphics.Color {
    val c = java.text.Normalizer.normalize(name.trim().take(1), java.text.Normalizer.Form.NFD)
        .firstOrNull()?.uppercaseChar() ?: return androidx.compose.ui.graphics.Color(0xFF9AA8B6)
    if (c !in 'A'..'Z') return androidx.compose.ui.graphics.Color(0xFF9AA8B6)
    return LETTER_COLORS[(c - 'A') % LETTER_COLORS.size]
}
