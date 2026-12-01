// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.R
import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.ui.components.Avatar
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun ChannelsScreen(
    modifier: Modifier,
    channels: List<Channel>,
    open: (Channel) -> Unit,
    workspace: () -> Unit = {},
    chats: () -> Unit = {},
    members: () -> Unit = {},
    create: (() -> Unit)? = null,
    workspaceName: String = "DevSync Engineering",
    setPinned: ((Channel, Boolean) -> Unit)? = null,
    delete: ((Channel) -> Unit)? = null,
    moderationEnabled: Boolean = true,
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .background(Palette.Card, RoundedCornerShape(16.dp))
                .clickable(onClick = workspace)
                .padding(14.dp)
        ) {
            Label("WORKSPACE", 9)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    workspaceName,
                    color = Palette.Text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Icon(Icons.Default.KeyboardArrowDown, null, tint = Palette.Muted)
            }
        }
        Spacer(Modifier.height(24.dp))
        Label("PINNED")
        channels
            .filter { it.pinned && !it.direct }
            .forEach { ChannelCard(it, open, setPinned, delete, moderationEnabled) }
        Spacer(Modifier.height(24.dp))
        if (create == null) Label("PROJECT CHANNELS")
        else
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label("PROJECT CHANNELS")
                TextButton(onClick = create) { Text("+ Create channel", color = Palette.Cyan) }
            }
        val unpinned = channels.filter { !it.pinned && !it.direct }
        unpinned.forEach { ChannelCard(it, open, setPinned, delete, moderationEnabled) }
        if (channels.none { !it.direct }) {
            Text("No project channels yet.", color = Palette.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))
        Label("DIRECT MESSAGES")
        channels.filter { it.direct }.forEach { ChannelCard(it, open) }
        TextButton(onClick = members) { Text("Workspace members", color = Palette.Cyan) }
        TextButton(onClick = chats) { Text("All chats", color = Palette.Cyan) }
    }
}

@Composable
internal fun Label(text: String, size: Int = 10) {
    Text(
        text,
        color = Palette.Muted,
        fontSize = size.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
internal fun ChannelCard(
    channel: Channel,
    open: (Channel) -> Unit,
    setPinned: ((Channel, Boolean) -> Unit)? = null,
    delete: ((Channel) -> Unit)? = null,
    moderationEnabled: Boolean = true,
) {
    Row(
        Modifier.padding(bottom = 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (channel.pinned) Palette.Card else Palette.Panel)
            .clickable { open(channel) }
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.tag_icon),
            null,
            tint = if (channel.pinned) Palette.Cyan else Palette.Muted,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(channel.name, color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(channel.subtitle, color = Palette.Muted, fontSize = 10.sp)
        }
        if (channel.pinned) Text("●", color = Palette.Green, fontSize = 12.sp)
        else if (channel.unread > 0)
            Box(
                Modifier.size(24.dp).background(Color(0xFFFFCC4D), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("${channel.unread}", color = Palette.Background, fontSize = 11.sp)
            }
        if (setPinned != null && delete != null) {
            var expanded by remember(channel.id) { mutableStateOf(false) }
            Box {
                IconButton(onClick = { expanded = true }, enabled = moderationEnabled) {
                    Icon(
                        Icons.Default.MoreVert,
                        "Options for ${channel.name}",
                        tint = Palette.Muted,
                    )
                }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(if (channel.pinned) "Unpin channel" else "Pin channel") },
                        onClick = {
                            expanded = false
                            setPinned(channel, !channel.pinned)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete channel") },
                        onClick = {
                            expanded = false
                            delete(channel)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PersonCard(
    name: String,
    initials: String,
    text: String,
    time: String,
    click: () -> Unit = {},
) {
    Row(
        Modifier.padding(bottom = 8.dp)
            .fillMaxWidth()
            .background(Palette.Card, RoundedCornerShape(14.dp))
            .clickable(onClick = click)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(initials)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(name, color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(time, color = Palette.Muted, fontSize = 10.sp)
            }
            Text(text, color = Palette.Muted, fontSize = 10.sp)
        }
    }
}
