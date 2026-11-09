package com.fcyber.chat.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fcyber.chat.feature.messaging.Preview

data class ChatListItem(val peerUuid: String, val alias: String, val preview: Preview)

/** [onRenamePeer] is optional so a caller that doesn't support local nicknames yet (or a future read-only view) can omit it. */
@Composable
fun ChatListScreen(items: List<ChatListItem>, lang: String, onOpenPeer: (String) -> Unit, onRenamePeer: ((String) -> Unit)? = null) {
    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        items(items, key = { it.peerUuid }) { item ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.clickable { onOpenPeer(item.peerUuid) }) {
                    Text(item.alias)
                    val label = previewLabel(item.preview, lang)
                    if (label.isNotEmpty()) Text(label)
                }
                if (onRenamePeer != null) {
                    TextButton(onClick = { onRenamePeer(item.peerUuid) }) { Text(ChatStrings.t(lang, ChatKey.RENAME_BUTTON)) }
                }
            }
        }
    }
}
