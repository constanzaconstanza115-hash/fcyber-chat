package com.fcyber.chat.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fcyber.chat.feature.messaging.Dir
import com.fcyber.chat.feature.messaging.ViewItem

/**
 * Conversation screen (PRODUCTION_PLAN.md A9). [items] comes from `Disappear.view(peer)` in
 * `:app`; this module never touches storage or the network. The fixed notice and the "tap to
 * open"/placeholder labels are the ONLY text shown for anything this screen did not itself just
 * reveal via [onOpenMessage] or an outgoing [onSend] -- see `Labels.kt` for why that is
 * structural, not just careful wiring.
 */
@Composable
fun ConversationScreen(
    items: List<ViewItem>,
    lang: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    quotingText: String?,
    onSetQuote: (mid: String) -> Unit,
    onCancelQuote: () -> Unit,
    onOpenMessage: (mid: String) -> Unit,
    onSend: () -> Unit,
    onDeleteChat: () -> Unit,
) {
    fun t(key: ChatKey) = ChatStrings.t(lang, key)
    var confirmingDelete by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            Text(t(ChatKey.FIXED_NOTICE), modifier = Modifier.weight(1f))
            if (!confirmingDelete) {
                TextButton(onClick = { confirmingDelete = true }) { Text(t(ChatKey.DELETE_CHAT_BUTTON)) }
            }
        }
        if (confirmingDelete) {
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(ChatKey.DELETE_CHAT_CONFIRM_PROMPT), modifier = Modifier.weight(1f))
                TextButton(onClick = { confirmingDelete = false; onDeleteChat() }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_YES)) }
                TextButton(onClick = { confirmingDelete = false }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(items) { item ->
                Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                    val placeholder = placeholderLabel(item, lang)
                    when {
                        placeholder != null -> Text(placeholder)
                        item is ViewItem.Msg && isUnopenedIncoming(item) ->
                            Text(tapToOpenLabel(lang), modifier = Modifier.clickable { onOpenMessage(item.mid) })
                        item is ViewItem.Msg -> {
                            Column(modifier = Modifier.clickable(enabled = item.dir == Dir.IN) { onSetQuote(item.mid) }) {
                                item.quote?.let { q -> Text(String(q, Charsets.UTF_8)) }
                                item.text?.let { b -> Text(String(b, Charsets.UTF_8)) }
                            }
                        }
                    }
                }
            }
        }

        if (quotingText != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Text(t(ChatKey.REPLYING_TO) + ": " + quotingText, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancelQuote) { Text(t(ChatKey.CANCEL_REPLY)) }
            }
        }

        Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                label = { Text(t(ChatKey.MESSAGE_HINT)) },
                modifier = Modifier.weight(1f),
            )
            Button(enabled = draft.isNotBlank(), onClick = onSend) { Text(t(ChatKey.SEND_BUTTON)) }
        }
    }
}
