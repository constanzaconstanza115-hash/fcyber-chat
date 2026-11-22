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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One selectable contact in [CreateGroupScreen]. */
data class GroupMemberOption(val uuid: String, val name: String)

/**
 * Create-group form (B.7 step 5): a name plus a multi-select over the user's contacts. The caller
 * (MainActivity) is the admin; it signs the epoch-1 roster and saves it. This screen only collects
 * input -- it never touches crypto or storage. [onCreate] gets the trimmed name and the chosen uuids
 * (the admin adds themselves to the roster, so self is not offered here).
 */
@Composable
fun CreateGroupScreen(contacts: List<GroupMemberOption>, lang: String, onCreate: (String, List<String>) -> Unit) {
    if (contacts.isEmpty()) {
        Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
            Text(ChatStrings.t(lang, ChatKey.GROUP_NEEDS_CONTACTS))
        }
        return
    }

    var name by remember { mutableStateOf("") }
    val selected = remember { mutableStateMapOf<String, Boolean>() }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(ChatStrings.t(lang, ChatKey.GROUP_NAME_HINT)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
        Text(
            ChatStrings.t(lang, ChatKey.SELECT_MEMBERS),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(contacts, key = { it.uuid }) { c ->
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { selected[c.uuid] = !(selected[c.uuid] ?: false) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = selected[c.uuid] ?: false,
                        onCheckedChange = { selected[c.uuid] = it },
                    )
                    Text(c.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        val chosen = contacts.map { it.uuid }.filter { selected[it] == true }
        Button(
            enabled = name.isNotBlank() && chosen.isNotEmpty(),
            onClick = { onCreate(name.trim(), chosen) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        ) {
            Text(ChatStrings.t(lang, ChatKey.CREATE_GROUP_BUTTON))
        }
    }
}
