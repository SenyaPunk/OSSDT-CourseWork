// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.presentation

import ru.senyapunk.devsyncmessenger.domain.model.*

enum class Screen {
    CHANNELS,
    CHAT,
    THREAD,
}

enum class Connection {
    CONNECTING,
    ONLINE,
    OFFLINE,
    DEMO,
}

data class MessengerUiState(
    val screen: Screen = Screen.CHAT,
    val conversation: Conversation = Conversation("backend-core"),
    val channels: List<Channel> = emptyList(),
    val messages: List<Message> = emptyList(),
    val replies: List<Message> = emptyList(),
    val connection: Connection = Connection.CONNECTING,
    val loading: Boolean = true,
    val sending: Boolean = false,
    val moderating: Boolean = false,
    val draft: MessageDraft = MessageDraft(),
    val notice: String? = null,
    val sentMessageId: String? = null,
    val focusMessageId: String? = null,
    val attachment: PendingAttachment? = null,
    val queueEnabled: Boolean = false,
    val document: ru.senyapunk.devsyncmessenger.domain.DownloadDocument? = null,
    val lastOpenedChannelId: String? = null,
) {
    val channel: Channel?
        get() = channels.find { it.id == conversation.channelId }

    val parent: Message?
        get() = messages.find { it.id == conversation.parentId }

    val lastOpenedChannel: Channel?
        get() = channels.find { it.id == lastOpenedChannelId }

    val canSend: Boolean
        get() =
            (connection == Connection.ONLINE || queueEnabled && connection == Connection.OFFLINE) &&
                !loading &&
                !sending &&
                !moderating &&
                conversation.channelId.isNotBlank() &&
                (draft.isValid || attachment != null && !draft.isCode && draft.text.length <= 4000)
}
