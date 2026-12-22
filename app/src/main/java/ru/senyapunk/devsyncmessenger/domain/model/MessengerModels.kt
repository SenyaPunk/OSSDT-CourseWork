// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain.model

import ru.senyapunk.devsyncmessenger.domain.UserAvatar

data class Channel(
    val id: String,
    val name: String,
    val subtitle: String,
    val members: Int,
    val unread: Int,
    val pinned: Boolean,
    val direct: Boolean = false,
)

enum class MessageKind {
    TEXT,
    CODE,
    BUILD,
    FILE,
}

data class Message(
    val id: String,
    val channelId: String,
    val parentId: String? = null,
    val author: String,
    val initials: String,
    val time: String,
    val text: String,
    val kind: MessageKind = MessageKind.TEXT,
    val code: String? = null,
    val fileName: String? = null,
    val replies: Int = 0,
    val attachmentId: String? = null,
    val fileSize: Long? = null,
    val buildStatus: String = "passed",
    val delivery: String = "sent",
    val requestId: String? = null,
    val authorAvatar: UserAvatar? = null,
    val githubRunUrl: String? = null,
    val authorId: String? = null,
)

data class Conversation(val channelId: String, val parentId: String? = null) {
    val key: String
        get() = "$channelId/${parentId.orEmpty()}"
}

data class MessageDraft(val text: String = "", val isCode: Boolean = false) {
    val limit: Int
        get() = if (isCode) 40_000 else 4_000

    val isValid: Boolean
        get() = text.isNotBlank() && text.length <= limit
}

data class MessengerSnapshot(
    val channels: List<Channel>,
    val messages: List<Message>,
    val replies: List<Message>,
    val conversation: Conversation? = null,
    val offline: Boolean = false,
    val restoredDraft: MessageDraft? = null,
)

data class PendingAttachment(val name: String, val data: ByteArray)

internal fun List<Message>.withoutDeleted(message: Message): List<Message> =
    filterNot { it.id == message.id || it.parentId == message.id }
        .map { item ->
            if (item.id == message.parentId && item.channelId == message.channelId)
                item.copy(replies = (item.replies - 1).coerceAtLeast(0))
            else item
        }
