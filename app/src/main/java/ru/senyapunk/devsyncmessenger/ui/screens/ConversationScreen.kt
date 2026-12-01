// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.presentation.ChannelMembersState
import ru.senyapunk.devsyncmessenger.presentation.MessengerUiState
import ru.senyapunk.devsyncmessenger.presentation.Screen
import ru.senyapunk.devsyncmessenger.ui.components.MessageComposer
import ru.senyapunk.devsyncmessenger.ui.components.MessageRow
import ru.senyapunk.devsyncmessenger.ui.components.PendingAttachmentCard
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun ConversationScreen(
    state: MessengerUiState,
    modifier: Modifier = Modifier,
    onThread: (Message) -> Unit,
    onDraftChange: (String) -> Unit,
    onInputFocus: (Boolean) -> Unit = {},
    onToggleCode: () -> Unit,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    compact: Boolean = false,
    typing: Boolean = false,
    channelScroll: LazyListState? = null,
    preparingAttachment: Boolean = false,
    onDownload: (Message) -> Unit = {},
    loadPreview: suspend (Message) -> android.graphics.Bitmap? = { null },
    onRemoveAttachment: () -> Unit = {},
    onRetry: (Message) -> Unit = {},
    onDiscard: (Message) -> Unit = {},
    workspaceRole: String? = null,
    onMembers: ((String) -> Unit)? = null,
    channelMembers: ChannelMembersState? = null,
    onDismissMembers: () -> Unit = {},
    onMemberRoleChange: (String, String) -> Unit = { _, _ -> },
    membersBusy: Boolean = false,
    currentUserId: String? = null,
    onDeleteMessage: ((Message) -> Unit)? = null,
) {
    val thread = state.screen == Screen.THREAD
    val channel = state.channel
    Column(modifier) {
        Column(
            Modifier.fillMaxWidth()
                .background(Palette.Card)
                .padding(horizontal = 18.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (channel?.direct == true) "@ " else "# ",
                    color = Palette.Cyan,
                    fontSize = 22.sp,
                )
                Text(
                    channel?.name ?: state.conversation.channelId,
                    color = if (thread) Palette.Cyan else Palette.Text,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!thread && channel != null) {
                    val count =
                        "${channel.members} ${if (channel.members == 1) "member" else "members"}"
                    val role = workspaceRole?.let { " · ${workspaceRoleLabel(it)}" }.orEmpty()
                    val popup = channelMembers?.takeIf { it.channelId == channel.id }
                    Box {
                        Row(
                            Modifier.then(
                                    if (onMembers == null) Modifier
                                    else
                                        Modifier.clickable(
                                            role = Role.Button,
                                            onClickLabel =
                                                if (popup == null) "Show channel members"
                                                else "Close channel members",
                                        ) {
                                            if (popup == null) onMembers(channel.id)
                                            else onDismissMembers()
                                        }
                                )
                                .heightIn(min = 48.dp)
                                .padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                count + role,
                                color = if (onMembers == null) Palette.Muted else Palette.Cyan,
                                fontSize = 11.sp,
                            )
                            if (onMembers != null) {
                                val rotation by
                                    animateFloatAsState(
                                        targetValue = if (popup == null) 0f else 180f,
                                        animationSpec = tween(180, easing = FastOutSlowInEasing),
                                        label = "Channel members indicator",
                                    )
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    null,
                                    tint = Palette.Cyan,
                                    modifier =
                                        Modifier.size(20.dp).graphicsLayer { rotationZ = rotation },
                                )
                            }
                        }
                        if (onMembers != null) {
                            key(channel.id, currentUserId) {
                                ChannelMembersPopup(
                                    state = popup,
                                    currentUser = currentUserId,
                                    busy = membersBusy,
                                    dismiss = onDismissMembers,
                                    retry = { onMembers(channel.id) },
                                    changeRole = onMemberRoleChange,
                                )
                            }
                        }
                    }
                }
            }
            if (thread)
                Text(
                    "Replying to ${state.parent?.author ?: "message"}",
                    color = Palette.Muted,
                    fontSize = 11.sp,
                )
        }
        key(state.conversation.key) {
            val listState = channelScroll.takeUnless { thread } ?: rememberLazyListState()
            val itemCount = if (thread) state.replies.size + 2 else state.messages.size
            LaunchedEffect(itemCount) {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                if (lastVisible >= (itemCount - 3).coerceAtLeast(0) && itemCount > 0) {
                    snapshotFlow { listState.layoutInfo.totalItemsCount }
                        .filter { it >= itemCount }
                        .collectLatest {
                            delay(150)
                            listState.scrollToItem(itemCount - 1)
                        }
                }
            }
            LaunchedEffect(state.focusMessageId, state.loading) {
                if (!state.loading && state.focusMessageId != null) {
                    val messages = if (thread) state.replies else state.messages
                    val index = messages.indexOfFirst { it.id == state.focusMessageId }
                    if (index >= 0) listState.scrollToItem(index + if (thread) 2 else 0)
                }
            }
            LaunchedEffect(state.sentMessageId) {
                if (state.sentMessageId != null) {
                    val index =
                        if (thread) state.replies.size + 1
                        else (state.messages.size - 1).coerceAtLeast(0)
                    // The new item must be measured before scrolling; a previous layout can
                    // otherwise clamp the target to the old last item while the IME is open.
                    snapshotFlow {
                            listState.layoutInfo.totalItemsCount to
                                listState.layoutInfo.viewportSize
                        }
                        .filter { (count, _) -> count == index + 1 }
                        .collectLatest {
                            // IME animation can resize the list after the first measurement.
                            // Re-anchor only for item-count/viewport changes, not user scrolling.
                            delay(100)
                            listState.scrollToItem(index)
                        }
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(18.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 20.dp),
            ) {
                if (thread) {
                    item {
                        state.parent?.let { parent ->
                            MessageRow(
                                parent,
                                false,
                                download = { onDownload(parent) },
                                loadPreview = loadPreview,
                                delete = onDeleteMessage?.let { action -> { action(parent) } },
                                moderationEnabled = !state.moderating && !state.sending,
                            ) {}
                        }
                    }
                    item {
                        HorizontalDivider(color = Palette.Card)
                        Text(
                            "${state.replies.size} replies",
                            color = Palette.Cyan,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                    items(state.replies, key = { it.id }) {
                        MessageRow(
                            it,
                            false,
                            download = { onDownload(it) },
                            loadPreview = loadPreview,
                            retry = { onRetry(it) },
                            discard = { onDiscard(it) },
                            delete = onDeleteMessage?.let { action -> { action(it) } },
                            moderationEnabled = !state.moderating && !state.sending,
                        ) {}
                    }
                } else {
                    if (state.messages.isEmpty() && !state.loading) {
                        item {
                            Text("No messages yet. Start the conversation.", color = Palette.Muted)
                        }
                    }
                    items(state.messages, key = { it.id }) { message ->
                        MessageRow(
                            message,
                            true,
                            download = { onDownload(message) },
                            loadPreview = loadPreview,
                            retry = { onRetry(message) },
                            discard = { onDiscard(message) },
                            delete = onDeleteMessage?.let { action -> { action(message) } },
                            moderationEnabled = !state.moderating && !state.sending,
                        ) {
                            onThread(message)
                        }
                    }
                }
            }
        }
        if (preparingAttachment) {
            Text(
                "Preparing attachment…",
                color = Palette.Muted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
        state.attachment?.let { file ->
            PendingAttachmentCard(file, !state.sending && !preparingAttachment, onRemoveAttachment)
        }
        MessageComposer(
            value = state.draft.text,
            change = onDraftChange,
            onInputFocus = onInputFocus,
            hint =
                if (state.draft.isCode) "Paste code…"
                else if (thread) "Reply in thread…"
                else if (channel?.direct == true) "Message ${channel.name}…"
                else "Message # ${channel?.name ?: state.conversation.channelId}…",
            thread = thread,
            sending = state.sending,
            typing = typing,
            canAttach = !preparingAttachment && !state.moderating,
            codeMode = state.draft.isCode,
            canSend = state.canSend && !preparingAttachment,
            code = onToggleCode,
            attach = onAttach,
            send = onSend,
        )
    }
}
