// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.components.*
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun SearchScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    open: (Message) -> Unit,
    modifier: Modifier,
) {
    PageBody(modifier) {
        Spacer(Modifier.height(15.dp))
        DesignField(
            "",
            state.query,
            { model.search(it) },
            "Search messages, code or author",
            maxLength = 200,
        )
        if (state.query.isNotEmpty())
            TextButton(onClick = { model.search("") }) {
                Text("Clear search", color = Palette.Cyan)
            }
        SectionLabel("FILTERS")
        ChoiceRow(listOf("All", "Code", "Files", "Author"), state.filter) {
            model.search(filter = it.lowercase())
        }
        SectionLabel("RESULTS · ${state.results.size}")
        when {
            state.query.isBlank() -> BodyText("Enter a query to search the workspace history.")
            !state.loading && state.error == null && state.results.isEmpty() ->
                BodyText("No matching messages.")
        }
        state.results.forEach { message -> ResultCard(message) { open(message) } }
        Spacer(Modifier.height(12.dp))
        BodyText(
            "Search includes message text, snippets and snippet file names. File attachments are included in the Files filter."
        )
    }
}

@Composable
private fun ResultCard(message: Message, click: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(bottom = 12.dp)
            .background(Palette.Card, RoundedCornerShape(16.dp))
            .clickable(onClick = click)
            .padding(15.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${message.fileName ?: "# ${message.channelId}"} · ${message.author}",
                color = Palette.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.Cyan)
        }
        Text(
            (message.code ?: message.text).take(220),
            color = Palette.Text,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            maxLines = 3,
            modifier = Modifier.padding(top = 8.dp, bottom = 14.dp),
        )
        Text(
            "${message.kind.name.lowercase()} · ${message.time}",
            color = Palette.Muted,
            fontSize = 10.sp,
        )
    }
}

@Composable
internal fun ChatsScreen(
    state: WorkspaceState,
    channels: List<Channel>,
    model: WorkspaceViewModel,
    open: (Channel) -> Unit,
    modifier: Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    val searchText = query.trim()
    val (pinnedChannels, recentChannels) =
        remember(channels, searchText, filter) {
            channels
                .filter { channel ->
                    channel.name.contains(searchText, ignoreCase = true) &&
                        (filter != "Direct" || channel.direct) &&
                        (filter != "Channels" || !channel.direct)
                }
                .partition { it.pinned }
        }
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
    ) {
        item(key = "chat-filters") {
            Column {
                Spacer(Modifier.height(12.dp))
                DesignField("", query, { query = it }, "Search chats", maxLength = 80)
                ChoiceRow(listOf("All", "Channels", "Direct"), filter) { filter = it }
            }
        }
        item(key = "recent-heading") { SectionLabel("RECENT") }
        items(recentChannels, key = { "channel:${it.id}" }, contentType = { "chat-card" }) { channel
            ->
            val latest = state.activity.firstOrNull { it.channelId == channel.id }
            InfoCard(
                if (channel.direct) channel.name else "# ${channel.name}",
                latest?.let { "${it.author}: ${it.text.take(70)}" } ?: "No messages yet",
                if (channel.direct) "@" else "#",
            ) {
                open(channel)
            }
        }
        if (filter != "Channels") {
            item(key = "direct-heading") { SectionLabel("DIRECT") }
            val otherMembers =
                state.members.filter { person ->
                    person.id != state.account?.user?.id &&
                        person.name.contains(searchText, ignoreCase = true)
                }
            items(otherMembers, key = { "member:${it.id}" }, contentType = { "chat-card" }) { person
                ->
                InfoCard(person.name, "@" + person.handle + " · " + person.role, "@") {
                    model.openDirect(person.id)
                }
            }
            if (state.members.size <= 1) {
                item(key = "invite-member") {
                    BodyText("Invite another member from Workspace to start a direct conversation.")
                }
            }
        }
        if (filter != "Direct") {
            item(key = "pinned-heading") { SectionLabel("PINNED") }
            items(pinnedChannels, key = { "channel:${it.id}" }, contentType = { "chat-card" }) {
                channel ->
                InfoCard("# ${channel.name}", channel.subtitle, "#") { open(channel) }
            }
        }
        if (recentChannels.isEmpty() && pinnedChannels.isEmpty() && filter == "Channels") {
            item(key = "no-channels") { BodyText("No matching channels.") }
        }
    }
}

@Composable
internal fun NotificationsScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    open: (Message) -> Unit,
    modifier: Modifier,
) {
    var filter by rememberSaveable { mutableStateOf("All") }
    PageBody(modifier) {
        ChoiceRow(listOf("All", "Mentions", "System"), filter) { filter = it }
        SectionLabel("WORKSPACE ACTIVITY")
        val messages =
            if (!state.preferences.notifications) emptyList()
            else
                state.activity.filter {
                    when (filter) {
                        "Mentions" ->
                            Regex(
                                    "(?i)(?<![A-Za-z0-9_])@" +
                                        Regex.escape(state.preferences.handle) +
                                        "(?![A-Za-z0-9_])"
                                )
                                .containsMatchIn(it.text)
                        "System" -> it.kind == MessageKind.BUILD
                        else -> true
                    }
                }
        messages.forEach { message ->
            InfoCard(
                if (message.kind == MessageKind.BUILD) "${message.author} · ${message.buildStatus}"
                else "${message.author} · ${message.channelId}",
                "${message.text.take(100)} · ${message.time}",
                if (message.kind == MessageKind.BUILD) "✓" else "@",
            ) {
                open(message)
            }
        }
        if (messages.isEmpty() && !state.loading)
            BodyText(
                if (state.preferences.notifications) "No matching activity."
                else "Activity display is disabled in Settings."
            )
        Spacer(Modifier.height(24.dp))
        LinkButton("Notification settings") { model.open(WorkspaceScreen.SETTINGS) }
        Spacer(Modifier.height(28.dp))
        BodyText(
            "This feed uses actual workspace history. Push delivery and per-user unread tracking are not connected."
        )
    }
}
