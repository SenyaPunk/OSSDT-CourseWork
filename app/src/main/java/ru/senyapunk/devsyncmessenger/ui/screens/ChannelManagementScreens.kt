// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.domain.WorkspaceMember
import ru.senyapunk.devsyncmessenger.presentation.ChannelMembersState
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceState
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.presentation.validChannelName
import ru.senyapunk.devsyncmessenger.ui.components.Avatar
import ru.senyapunk.devsyncmessenger.ui.components.BodyText
import ru.senyapunk.devsyncmessenger.ui.components.DesignField
import ru.senyapunk.devsyncmessenger.ui.components.PageBody
import ru.senyapunk.devsyncmessenger.ui.components.PrimaryButton
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

internal fun workspaceRoleLabel(role: String): String =
    when (role) {
        "admin" -> "Admin"
        "lead" -> "Team Lead"
        else -> "Developer"
    }

@Composable
internal fun CreateChannelScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    var name by rememberSaveable { mutableStateOf("") }
    PageBody(modifier) {
        if (!state.isAdmin) {
            BodyText("A workspace administrator can create channels.")
        } else {
            BodyText(
                "Everyone in ${state.account?.workspace?.name.orEmpty()} can read and post in this channel."
            )
            DesignField(
                "Channel name",
                name,
                { name = it },
                "release-planning",
                maxLength = 40,
                enabled = !state.mutating,
            )
            Spacer(Modifier.height(8.dp))
            BodyText("Use 2–40 lowercase letters or digits. Separate words with hyphens.")
            Spacer(Modifier.height(20.dp))
            PrimaryButton(
                "Create channel",
                { model.createChannel(name) },
                cyan = true,
                enabled = validChannelName(name.trim()) && !state.mutating,
            )
        }
    }
}

@Composable
internal fun MembersScreen(state: WorkspaceState, model: WorkspaceViewModel, modifier: Modifier) {
    val currentUser = state.account?.user?.id
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        if (state.canChangeMemberRoles) BodyText("Roles apply across the workspace.")
        if (!state.loading && state.error == null && state.members.isEmpty())
            BodyText("No participants to show.")
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            items(state.members, key = { it.id }) { member ->
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    val isYou = member.id == currentUser
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Avatar(member.name.trim().firstOrNull()?.uppercase() ?: "?", member.avatar)
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (isYou) "${member.name} (you)" else member.name,
                                color = Palette.Text,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                            )
                            BodyText("@${member.handle} · ${workspaceRoleLabel(member.role)}")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isYou) {
                            TextButton(
                                onClick = { model.openDirect(member.id) },
                                enabled = !state.mutating,
                            ) {
                                Text("Message")
                            }
                        }
                        if (state.canChangeMemberRoles) {
                            TextButton(
                                onClick = { editingId = member.id },
                                enabled = !state.mutating,
                            ) {
                                Text("Change role")
                            }
                        }
                    }
                }
                HorizontalDivider(color = Palette.Card)
            }
        }
    }
    val editing = state.members.find { it.id == editingId }
    if (editing != null && state.canChangeMemberRoles) {
        key(editing.id) {
            RoleDialog(editing, { editingId = null }) { role ->
                editingId = null
                model.setRole(editing.id, role)
            }
        }
    }
}

@Composable
internal fun ChannelMembersPopup(
    state: ChannelMembersState?,
    currentUser: String?,
    busy: Boolean,
    dismiss: () -> Unit,
    retry: () -> Unit,
    changeRole: (String, String) -> Unit,
) {
    var lastVisibleState by remember { mutableStateOf<ChannelMembersState?>(null) }
    // Keep the menu's content until Material finishes its exit transition.
    SideEffect { if (state != null) lastVisibleState = state }
    val displayed = state ?: lastVisibleState ?: return
    val expanded = state != null
    val canManage = displayed.members.any { it.id == currentUser && it.role == "admin" }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = { if (expanded) dismiss() },
        modifier = Modifier.width(318.dp).heightIn(max = 320.dp),
    ) {
        var editingId by remember { mutableStateOf<String?>(null) }
        val editing = displayed.members.firstOrNull { it.id == editingId }.takeIf { canManage }
        val interactive = expanded && !busy
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (editing == null) "Channel members" else "Change role",
                modifier = Modifier.weight(1f),
                color = Palette.Text,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
            TextButton(enabled = expanded, onClick = dismiss) {
                Text("Close", color = Palette.Cyan)
            }
        }
        if (displayed.loading || busy)
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Cyan)
        displayed.error?.let { error ->
            Text(
                error,
                Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                color = Palette.Muted,
                fontSize = 12.sp,
            )
            if (displayed.members.isEmpty())
                TextButton(onClick = retry, enabled = interactive) { Text("Retry") }
        }
        AnimatedContent(
            targetState = editing,
            modifier = Modifier.width(318.dp),
            contentKey = { it?.id },
            transitionSpec = {
                val direction = if (targetState == null) -1 else 1
                val enter =
                    fadeIn(tween(170)) +
                        slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) {
                            direction * it / 16
                        }
                val exit =
                    fadeOut(tween(130)) +
                        slideOutHorizontally(tween(170, easing = FastOutSlowInEasing)) {
                            -direction * it / 16
                        }
                (enter togetherWith exit).using(
                    SizeTransform { _, _ -> tween(220, easing = FastOutSlowInEasing) }
                )
            },
            label = "Channel members and role editor",
        ) { member ->
            if (member != null) {
                ChannelRoleEditor(
                    member = member,
                    enabled = interactive && member.id == editing?.id,
                    cancel = { editingId = null },
                    save = { role ->
                        editingId = null
                        changeRole(member.id, role)
                    },
                )
            } else if (displayed.members.isNotEmpty()) {
                ChannelMemberList(
                    displayed.members,
                    currentUser,
                    canManage,
                    interactive && editing == null,
                    edit = { editingId = it },
                )
            } else if (!displayed.loading && displayed.error == null) {
                Text("No participants to show.", Modifier.padding(14.dp), color = Palette.Muted)
            }
        }
    }
}

@Composable
private fun ChannelRoleEditor(
    member: WorkspaceMember,
    enabled: Boolean,
    cancel: () -> Unit,
    save: (String) -> Unit,
) {
    var selected by remember(member.id, member.role) { mutableStateOf(member.role) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        Text(member.name, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Roles apply across the workspace.", color = Palette.Muted, fontSize = 12.sp)
        MemberRoleOptions(selected, enabled = enabled) { selected = it }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = cancel, enabled = enabled) { Text("Cancel") }
            TextButton(onClick = { save(selected) }, enabled = enabled && selected != member.role) {
                Text("Save role", color = Palette.Cyan)
            }
        }
    }
}

@Composable
private fun ChannelMemberList(
    members: List<WorkspaceMember>,
    currentUser: String?,
    canManage: Boolean,
    enabled: Boolean,
    edit: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        members.forEach { member ->
            key(member.id) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Avatar(member.name.trim().firstOrNull()?.uppercase() ?: "?", member.avatar)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (member.id == currentUser) "${member.name} (you)" else member.name,
                            color = Palette.Text,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            workspaceRoleLabel(member.role),
                            color = Palette.Muted,
                            fontSize = 11.sp,
                        )
                    }
                    if (canManage) {
                        TextButton(onClick = { edit(member.id) }, enabled = enabled) {
                            Text("Change role", color = Palette.Cyan, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleDialog(member: WorkspaceMember, dismiss: () -> Unit, save: (String) -> Unit) {
    var selected by rememberSaveable { mutableStateOf(member.role) }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = Palette.Card,
        title = { Text("Change role") },
        text = {
            Column {
                Text("Workspace role for ${member.name}", color = Palette.Muted)
                MemberRoleOptions(selected) { selected = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(selected) }, enabled = selected != member.role) {
                Text("Save role")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MemberRoleOptions(selected: String, enabled: Boolean = true, change: (String) -> Unit) {
    Column(Modifier.selectableGroup()) {
        for (role in listOf("developer", "lead", "admin")) {
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected == role,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { change(role) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected == role,
                    onClick = null,
                    enabled = enabled,
                    modifier = Modifier.padding(end = 12.dp),
                )
                Text(workspaceRoleLabel(role), color = Palette.Text)
            }
        }
    }
}
