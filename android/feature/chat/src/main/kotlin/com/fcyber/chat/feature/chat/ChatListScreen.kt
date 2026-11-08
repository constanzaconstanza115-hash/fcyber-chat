package com.fcyber.chat.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fcyber.chat.feature.messaging.Preview

data class ChatListItem(val peerUuid: String, val alias: String, val preview: Preview)

@Composable
fun ChatListScreen(items: List<ChatListItem>, lang: String, onOpenPeer: (String) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        items(items, key = { it.peerUuid }) { item ->
            Column(
                modifier = Modifier.fillMaxWidth().clickable { onOpenPeer(item.peerUuid) }.padding(16.dp),
            ) {
                Text(item.alias)
                val label = previewLabel(item.preview, lang)
                if (label.isNotEmpty()) Text(label)
            }
        }
    }
}
