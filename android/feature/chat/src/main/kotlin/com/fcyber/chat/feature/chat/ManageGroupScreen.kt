package com.fcyber.chat.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One row in the current roster shown by [ManageGroupScreen]. [isBlocked]: this phone silences them. */
data class GroupMemberRow(val uuid: String, val name: String, val isAdmin: Boolean, val isSelf: Boolean, val isBlocked: Boolean = false)

/**
 * Manage-group screen (B.7 step 6). Shows the current roster of a group and -- only when the viewer
 * is the admin -- lets them remove a member or add contacts who are not in the group yet. This screen
 * is pure input/display: it never touches crypto or storage. The caller (MainActivity) runs
 * `ChatSession.addMembers` / `removeMembers`, which bump the epoch, re-sign the roster and re-announce
 * it. A non-admin sees the roster read-only (no add/remove controls). The admin cannot remove self
 * (no admin transfer in Phase-1), so that row shows no Remove button.
 *
 * [addable] are contacts not currently in the group (the ones that can be added). [onAdd] gets the
 * chosen uuids; [onRemove] gets the one member's uuid to drop.
 */
@Composable
fun ManageGroupScreen(
    groupName: String,
    isAdmin: Boolean,
    members: List<GroupMemberRow>,
    addable: List<GroupMemberOption>,
    lang: String,
    onAdd: (List<String>) -> Unit,
    onRemove: (uuid: String) -> Unit,
    onRename: (String) -> Unit = {},
    onDelete: () -> Unit = {},
    onLeave: () -> Unit = {},
    /** Owner 2026-11-28: block/unblock ONE member for this phone only (any viewer, not just admin).
     * Block silences everything that person sends, everywhere; they stay in the group. */
    onBlock: (uuid: String) -> Unit = {},
    onUnblock: (uuid: String) -> Unit = {},
) {
    fun t(key: ChatKey) = ChatStrings.t(lang, key)
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingLeave by remember { mutableStateOf(false) }
    var blockingMember by remember { mutableStateOf<GroupMemberRow?>(null) }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (isAdmin) {
            // Admin can rename the group. The name is part of the signed roster, so saving it bumps
            // the epoch and re-announces (handled by the caller's ChatSession.renameGroup).
            var nameDraft by remember(groupName) { mutableStateOf(groupName) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text(t(ChatKey.GROUP_NAME_HINT)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = nameDraft.isNotBlank() && nameDraft.trim() != groupName,
                    onClick = { onRename(nameDraft.trim()) },
                ) { Text(t(ChatKey.RENAME_BUTTON)) }
            }
        } else {
            Text(
                groupName,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
        }
        Text(
            t(ChatKey.GROUP_MEMBERS) + " (${members.size})",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(members, key = { it.uuid }) { m ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(m.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (m.isAdmin) {
                        Text("· " + t(ChatKey.GROUP_ADMIN_BADGE), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (m.isSelf) {
                        Text("· " + t(ChatKey.GROUP_YOU_BADGE), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (m.isBlocked) {
                        Text("· " + t(ChatKey.BLOCKED_BADGE), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    // Admin can remove any member (except self) from the group for everyone.
                    if (isAdmin && !m.isSelf) {
                        TextButton(onClick = { onRemove(m.uuid) }) { Text(t(ChatKey.REMOVE_MEMBER_BUTTON)) }
                    }
                    // Anyone can block/unblock any member (except self) just for their own phone.
                    if (!m.isSelf) {
                        if (m.isBlocked) {
                            TextButton(onClick = { onUnblock(m.uuid) }) { Text(t(ChatKey.UNBLOCK_BUTTON)) }
                        } else {
                            TextButton(onClick = { blockingMember = m }) {
                                Text(t(ChatKey.BLOCK_BUTTON), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        if (isAdmin) {
            Text(
                t(ChatKey.ADD_MEMBERS_TITLE),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
            )
            if (addable.isEmpty()) {
                Text(t(ChatKey.NO_MEMBERS_TO_ADD), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    items(addable, key = { it.uuid }) { c ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { selected[c.uuid] = !(selected[c.uuid] ?: false) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(checked = selected[c.uuid] ?: false, onCheckedChange = { selected[c.uuid] = it })
                            Text(c.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                val chosen = addable.map { it.uuid }.filter { selected[it] == true }
                Button(
                    enabled = chosen.isNotEmpty(),
                    onClick = { onAdd(chosen); for (u in chosen) selected[u] = false },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                ) {
                    Text(t(ChatKey.ADD_MEMBERS_BUTTON))
                }
            }
            // Destructive, admin-only: deletes the group for everyone. Behind a confirm dialog
            // because it is irreversible (ChatSession.deleteGroup revokes all members).
            Button(
                onClick = { confirmingDelete = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
            ) {
                Text(t(ChatKey.DELETE_GROUP_BUTTON))
            }
        }
        if (!isAdmin) {
            // A non-admin can leave the group (ChatSession.leaveGroup: tells the admin, deletes locally).
            // Behind a confirm dialog -- it removes the group from this phone.
            Button(
                onClick = { confirmingLeave = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 16.dp),
            ) {
                Text(t(ChatKey.LEAVE_GROUP_BUTTON))
            }
        }
    }

    blockingMember?.let { m ->
        AlertDialog(
            onDismissRequest = { blockingMember = null },
            title = { Text(t(ChatKey.BLOCK_BUTTON) + ": " + m.name) },
            text = { Text(t(ChatKey.BLOCK_MEMBER_CONFIRM_PROMPT)) },
            confirmButton = {
                TextButton(onClick = { blockingMember = null; onBlock(m.uuid) }) {
                    Text(t(ChatKey.BLOCK_CONFIRM_YES), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { blockingMember = null }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
            },
        )
    }

    if (confirmingLeave) {
        AlertDialog(
            onDismissRequest = { confirmingLeave = false },
            title = { Text(t(ChatKey.LEAVE_GROUP_BUTTON)) },
            text = { Text(t(ChatKey.LEAVE_GROUP_CONFIRM_PROMPT)) },
            confirmButton = {
                TextButton(onClick = { confirmingLeave = false; onLeave() }) {
                    Text(t(ChatKey.LEAVE_GROUP_CONFIRM_YES), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingLeave = false }) { Text(t(ChatKey.LEAVE_GROUP_CONFIRM_NO)) }
            },
        )
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(t(ChatKey.DELETE_GROUP_BUTTON)) },
            text = { Text(t(ChatKey.DELETE_GROUP_CONFIRM_PROMPT)) },
            confirmButton = {
                TextButton(onClick = { confirmingDelete = false; onDelete() }) {
                    Text(t(ChatKey.DELETE_GROUP_CONFIRM_YES), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text(t(ChatKey.DELETE_GROUP_CONFIRM_NO)) }
            },
        )
    }
}
